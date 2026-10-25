#!/usr/bin/env python3
"""Rohdaten für den Transparenzbericht (Wertekompass, „Transparenz“): was LiMail darf, womit es gebaut ist, wohin es
sich verbinden kann. Michelle prüft und schreibt den Bericht; dieses Skript sammelt nur, ohne zu bewerten.

    python3 tools/transparenz.py [--ohne-gradle] > bericht-rohdaten.md

Android: gemergtes Release-Manifest (Berechtigungen, Dienste, Empfänger, Provider, meta-data) und alle Bibliotheken
der Release-Laufzeit mit Lizenz aus ihrer POM. Ubuntu: eingebundene Module außerhalb der Python-Standardbibliothek mit
Paket und Lizenz. Beide: jede Netzadresse, die im Quelltext steht (Datei:Zeile).
Gradle läuft gedrosselt mit höchstens 3 Arbeitern (ThinkPad-Regel)."""

import ast
import importlib.metadata as md
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
LINUX = ROOT / "linux" / "limail"
NS = "{http://schemas.android.com/apk/res/android}"


def gradle(*tasks):
    cmd = ["nice", "-n", "10", "./gradlew", "--max-workers=3", "-q", *tasks]
    return subprocess.run(cmd, cwd=ANDROID, capture_output=True, text=True, timeout=1200)


def android_manifest(run):
    if run:
        gradle(":app:processReleaseMainManifest")
    found = sorted(ANDROID.glob("app/build/intermediates/merged_manifest/release/**/AndroidManifest.xml"))
    if not found:
        return ["(gemergtes Release-Manifest nicht gefunden – einmal ohne --ohne-gradle laufen lassen)"]
    root = ET.parse(found[0]).getroot()
    out = [f"Quelle: `{found[0].relative_to(ROOT)}`", "", "**Berechtigungen**", ""]
    out += [f"- `{e.get(NS + 'name')}`" for e in root.iter("uses-permission")] or ["- keine"]
    app = root.find("application")
    out += ["", "**Anwendung**", "",
            f"- allowBackup: `{app.get(NS + 'allowBackup')}`, usesCleartextTraffic: `{app.get(NS + 'usesCleartextTraffic')}`"]
    for kind in ("activity", "service", "receiver", "provider"):
        items = app.findall(kind)
        if items:
            out += ["", f"**{kind}**", ""]
            out += [f"- `{e.get(NS + 'name')}` exported={e.get(NS + 'exported')}" for e in items]
    metas = app.findall("meta-data")
    if metas:
        out += ["", "**meta-data**", ""] + [f"- `{e.get(NS + 'name')}` = `{e.get(NS + 'value')}`" for e in metas]
    return out


def pom_license(group, artifact, version):
    cache = Path.home() / ".gradle/caches/modules-2/files-2.1" / group / artifact / version
    for pom in cache.glob("*/*.pom"):
        text = pom.read_text(errors="replace")
        # name inside each <license> block only, else its url – a block without <name> must not pick up a
        # later <name> of the POM (sqlcipher-android: „Zetetic Support“, Hinweis Richard 08.10.)
        names = []
        for block in re.findall(r"<license>(.*?)</license>", text, re.S):
            found = re.search(r"<name>\s*(.*?)\s*</name>", block, re.S) or re.search(r"<url>\s*(.*?)\s*</url>", block, re.S)
            if found:
                names.append(found.group(1))
        if names:
            return ", ".join(dict.fromkeys(names))
        parent = re.search(r"<parent>.*?<groupId>(.*?)</groupId>.*?<artifactId>(.*?)</artifactId>.*?<version>(.*?)</version>", text, re.S)
        if parent:
            return pom_license(*parent.groups()) or ""
    return ""


def android_libraries(run):
    if not run:
        return ["(nur mit Gradle)"]
    r = gradle(":app:dependencies", "--configuration", "releaseRuntimeClasspath")
    coords = sorted(set(re.findall(r"[+\\]--- ([\w.\-]+):([\w.\-]+):(?:[\w.\-]+ -> )?([\w.\-]+)", r.stdout)))
    out = ["| Bibliothek | Version | Lizenz (aus POM) |", "|---|---|---|"]
    for g, a, v in coords:
        out.append(f"| `{g}:{a}` | {v} | {pom_license(g, a, v) or 'unbekannt – bitte prüfen'} |")
    return out


def linux_modules():
    stdlib = set(sys.stdlib_module_names)
    used = set()
    for f in LINUX.rglob("*.py"):
        for node in ast.walk(ast.parse(f.read_text())):
            if isinstance(node, ast.Import):
                used |= {n.name.split(".")[0] for n in node.names}
            elif isinstance(node, ast.ImportFrom) and node.module and node.level == 0:
                used.add(node.module.split(".")[0])
    third = sorted(m for m in used - stdlib if m != "limail")
    dists = md.packages_distributions()
    out = ["| Modul | Paket | Version | Lizenz |", "|---|---|---|---|"]
    for m in third:
        if (ROOT / "linux" / "tests" / f"{m}.py").exists():
            out.append(f"| `{m}` | LiMail-Testdaten (nur Demo-Modus, LIMAIL_DEMO=1) | – | wie LiMail |")
            continue
        for d in dists.get(m, [None]):
            if d is None:
                out.append(f"| `{m}` | {debian_package(m)} |")
                continue
            meta = md.metadata(d)
            lic = meta.get("License-Expression") or meta.get("License") or ", ".join(
                c.split("::")[-1].strip() for c in meta.get_all("Classifier") or [] if c.startswith("License"))
            out.append(f"| `{m}` | {d} | {md.version(d)} | {(lic or 'unbekannt').splitlines()[0][:80]} |")
    # The libraries PyGObject brings in (GTK, Adwaita, WebKit, keyring …): their Ubuntu packages and licences.
    namespaces = set()
    for f in LINUX.rglob("*.py"):
        namespaces |= set(re.findall(r'require_version\("([A-Za-z]+)", *"([0-9.]+)"\)', f.read_text()))
    for ns, ver in sorted(namespaces):
        typelib = next(Path("/usr/lib").glob(f"*/girepository-1.0/{ns}-{ver}.typelib"), None)
        out.append(f"| `gi:{ns} {ver}` | " + (debian_file(str(typelib)) if typelib else "(nicht gefunden) | – | bitte prüfen") + " |")
    return out


def debian_file(path):
    try:
        pkg = subprocess.run(["dpkg", "-S", path], capture_output=True, text=True).stdout.split(":")[0].strip()
        version = subprocess.run(["dpkg-query", "-W", "-f=${Version}", pkg], capture_output=True, text=True).stdout.strip()
        text = Path(f"/usr/share/doc/{pkg}/copyright").read_text(errors="replace")
        licences = ", ".join(dict.fromkeys(re.findall(r"^License:\s*(\S[^\n]*)", text, re.M))) or "siehe /usr/share/doc/" + pkg
        return f"{pkg} (Ubuntu) | {version} | {licences[:80]}"
    except Exception:
        return "(Systempaket) | – | bitte prüfen"


def debian_package(module):
    """A module from the system (Ubuntu's own package): package, version and the licences its copyright file names."""
    try:
        spec = __import__(module).__file__
        pkg = subprocess.run(["dpkg", "-S", spec], capture_output=True, text=True).stdout.split(":")[0].strip()
        version = subprocess.run(["dpkg-query", "-W", "-f=${Version}", pkg], capture_output=True, text=True).stdout.strip()
        text = Path(f"/usr/share/doc/{pkg}/copyright").read_text(errors="replace")
        licences = ", ".join(dict.fromkeys(re.findall(r"^License:\s*(\S[^\n]*)", text, re.M))) or "siehe /usr/share/doc/" + pkg
        return f"{pkg} (Ubuntu) | {version} | {licences[:80]}"
    except Exception:
        return "(Systempaket) | – | bitte prüfen"


def network_targets():
    out = []
    pattern = re.compile(r"\b(?:https?|wss?)://[^\s\"'<>)\\]+")
    for base, globs in ((ANDROID / "app/src/main", ("**/*.kt", "**/*.xml")), (LINUX, ("**/*.py", "**/*.json"))):
        for g in globs:
            for f in sorted(base.glob(g)):
                for i, line in enumerate(f.read_text(errors="replace").splitlines(), 1):
                    for url in pattern.findall(line):
                        if "schemas.android.com" in url or "www.w3.org" in url:
                            continue
                        out.append(f"- `{url}` – {f.relative_to(ROOT)}:{i}")
    return out or ["- keine"]


def main():
    run = "--ohne-gradle" not in sys.argv
    sections = [("Android: gemergtes Release-Manifest", android_manifest(run)),
                ("Android: Bibliotheken (Release-Laufzeit)", android_libraries(run)),
                ("Ubuntu: Module außerhalb der Standardbibliothek", linux_modules()),
                ("Netzadressen im Quelltext (beide Plattformen)", network_targets())]
    print("# LiMail – Rohdaten für den Transparenzbericht\n")
    for title, lines in sections:
        print(f"## {title}\n")
        print("\n".join(lines) + "\n")
    if run:
        gradle("--stop")


if __name__ == "__main__":
    main()
