#!/usr/bin/env python3
"""Lizenzseite (Michelle 07.10., card 91b79ccc; SQLCipher verlangt sie „in an about or licensing screen“): baut
shared/lizenzen/lizenzen.json – LiMail selbst und jede mitgelieferte Bibliothek mit Version, Lizenz und vollständigem
Lizenztext. Android zeigt sie unter Einstellungen › Lizenzen, Ubuntu im Info-Dialog unter „Rechtliches“.

    python3 tools/lizenzen.py

Die Texte kommen aus den Paketen selbst (Gradle-Cache: META-INF/LICENSE, Bouncy Castles LICENSE-Klasse), aus
/usr/share/common-licenses (Apache-2.0, GPL-3) und – für SQLCipher, das keinen mitbringt – aus dessen eigenem
Repository (texte/sqlcipher.txt, ebenso texte/protobuf.txt). Neue Bibliothek: unten eintragen, Skript laufen lassen, Datei committen."""

import json
import re
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "shared" / "lizenzen" / "lizenzen.json"
TEXTS = ROOT / "shared" / "lizenzen" / "texte"
CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"

MIT_BC = """Copyright (c) 2000-2023 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
"""

MIT_SLF4J = """Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)
All rights reserved.

Permission is hereby granted, free  of charge, to any person obtaining a  copy  of this  software  and  associated  documentation files  (the "Software"), to  deal in  the Software without  restriction, including without limitation  the rights to  use, copy, modify,  merge, publish, distribute,  sublicense, and/or sell  copies of  the Software,  and to permit persons to whom the Software  is furnished to do so, subject to the following conditions:

The  above  copyright  notice  and  this permission  notice  shall  be included in all copies or substantial portions of the Software.

THE  SOFTWARE IS  PROVIDED  "AS  IS", WITHOUT  WARRANTY  OF ANY  KIND, EXPRESS OR  IMPLIED, INCLUDING  BUT NOT LIMITED  TO THE  WARRANTIES OF MERCHANTABILITY,    FITNESS    FOR    A   PARTICULAR    PURPOSE    AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
"""


def from_jar(group_path, name, member):
    jar = next((p for p in (CACHE / group_path).rglob(f"{name}*.jar") if "sources" not in p.name), None)
    if jar is None:
        raise SystemExit(f"{name} nicht im Gradle-Cache – einmal bauen")
    with zipfile.ZipFile(jar) as z:
        return z.read(member).decode("utf-8")


def common(name):
    return Path("/usr/share/common-licenses", name).read_text(encoding="utf-8")


# (name, version, licence shown, text key, where it is used)
ANDROID = [
    ("SQLCipher for Android", "4.6.1", "BSD (Zetetic LLC)", "SQLCipher", "verschlüsselte Datenbank auf dem Gerät"),
    ("Angus Mail / Jakarta Mail", "2.0.3 / 2.1.3", "EDL-1.0 / EPL-2.0 / GPL-2.0 WITH Classpath-exception-2.0", "AngusMail", "IMAP und SMTP"),
    ("Angus Activation / Jakarta Activation", "2.0.2 / 2.1.3", "EDL-1.0", "AngusMail", "MIME-Typen"),
    ("Bouncy Castle (bcprov, bcpkix, bcpg, bcutil)", "1.82", "MIT (Bouncy Castle)", "BouncyCastle", "S/MIME und OpenPGP"),
    ("PGPainless", "1.7.7", "Apache-2.0", "Apache-2.0", "OpenPGP"),
    ("dnsjava", "3.6.3", "BSD-3-Clause", "dnsjava", "Server finden (MX/SRV) über das DNS des Geräts"),
    ("jsoup", "1.18.3", "MIT", "jsoup", "E-Mails sicher aufbereiten"),
    ("Compose Rich Editor", "1.0.0-rc13", "Apache-2.0", "Apache-2.0", "Formatieren beim Verfassen"),
    ("Ksoup", "0.5.0", "Apache-2.0", "Apache-2.0", "HTML im Editor"),
    ("JetBrains Markdown", "0.7.3", "Apache-2.0", "Apache-2.0", "vom Editor genutzt"),
    ("Kotlin, kotlinx.coroutines, JetBrains Compose", "2.1.21 / 1.8.0 / 1.8.2", "Apache-2.0", "Apache-2.0", "Programmiersprache und Oberfläche"),
    ("Android Jetpack (androidx.*, Compose, Glance, WorkManager …)", "BOM 2025.06.00", "Apache-2.0", "Apache-2.0", "Oberfläche, Widget, Hintergrundarbeit"),
    ("Protocol Buffers (in Glance)", "1.1.1", "BSD-3-Clause", "Protobuf", "Widget"),
    ("JSpecify, JSR-305, JetBrains Annotations, Guava ListenableFuture", "1.0.0 / 3.0.2 / 23.0.0 / 1.0", "Apache-2.0", "Apache-2.0", "nur Anmerkungen im Code"),
    ("SLF4J API", "1.7.36", "MIT", "SLF4J", "von PGPainless genutzt"),
]
UBUNTU = [
    ("GTK 4, libadwaita, GLib, Pango, GdkPixbuf", "Ubuntu", "LGPL-2.1-or-later", "", "Oberfläche (Ubuntu-Pakete, nicht mitgeliefert)"),
    ("WebKitGTK", "Ubuntu", "LGPL-2.0 / BSD", "", "E-Mails anzeigen (Ubuntu-Paket)"),
    ("libsecret", "Ubuntu", "LGPL-2.1-or-later", "", "Schlüsselbund (Ubuntu-Paket)"),
    ("PyGObject", "Ubuntu", "LGPL-2.1-or-later", "", "Python-Anbindung (Ubuntu-Paket)"),
    ("python3-cryptography", "Ubuntu", "Apache-2.0 / BSD", "Apache-2.0", "verschlüsselte Datenbank (Ubuntu-Paket)"),
    ("Graphene", "Ubuntu", "MIT", "", "Grafik der Oberfläche (Ubuntu-Paket)"),
    ("Python 3", "Ubuntu", "PSF-2.0", "", "Programmiersprache (Ubuntu-Paket)"),
    ("GnuPG, OpenSSL, poppler-utils", "Ubuntu", "GPL-3.0 / Apache-2.0 / GPL-2.0", "", "OpenPGP, S/MIME, PDF-Vorschau (als Programme aufgerufen)"),
]


def reflow(text):
    """Calm paragraphs like iOS „Rechtliches“ (Richard 08.10., Michelle 486dbb6a): hard line breaks inside a paragraph
    become spaces, indentation goes, separator lines (----) are dropped; headings (ALL CAPS or centred) and list
    items start their own line, the lines below an item join it."""
    out, para = [], []
    def flush():
        if para:
            out.append(" ".join(para))
            para.clear()
    def blank():
        flush()
        if out and out[-1]:
            out.append("")
    for line in text.splitlines():
        stripped = line.strip()
        indent = len(line) - len(line.lstrip())
        letters = [c for c in stripped if c.isalpha()]
        if not stripped:
            blank()
        elif re.match(r"^#{1,6}\s", stripped):
            blank(); out.append(stripped.lstrip("#").strip()); out.append("")   # Markdown heading, without the #
        elif len(stripped) >= 3 and not set(stripped) - set("-=_*~ "):
            blank()                                   # ---------- separator
        elif (letters and all(c.isupper() for c in letters) and len(stripped) <= 80) or (indent >= 8 and len(stripped) <= 60 and not para):
            blank(); out.append(stripped); out.append("")   # heading
        elif re.match(r"^([-*•]|\(?[0-9]{1,2}[.)]|\([a-z]{1,3}\))\s", stripped):
            flush(); para.append(stripped)            # list item: own line, following lines join it
        else:
            para.append(stripped)
    flush()
    while out and not out[-1]:
        out.pop()
    text = "\n".join(out)
    return re.sub(r"\n{3,}", "\n\n", text).strip() + "\n"


def main():
    protobuf = (TEXTS / "protobuf.txt").read_text(encoding="utf-8")   # the jar brings none – from the project itself
    texts = {
        "GPL-3": common("GPL-3"),
        "Apache-2.0": common("Apache-2.0"),
        "SQLCipher": (TEXTS / "sqlcipher.txt").read_text(encoding="utf-8"),
        "AngusMail": from_jar("org.eclipse.angus/angus-mail", "angus-mail", "META-INF/NOTICE.md") + "\n\n" +
                     from_jar("org.eclipse.angus/angus-mail", "angus-mail", "META-INF/LICENSE.md"),
        "BouncyCastle": MIT_BC,
        "dnsjava": from_jar("dnsjava/dnsjava", "dnsjava", "META-INF/LICENSE"),
        "jsoup": from_jar("org.jsoup/jsoup", "jsoup", "META-INF/LICENSE"),
        "Protobuf": protobuf,
        "SLF4J": MIT_SLF4J,
    }
    texts = {name: reflow(text) for name, text in texts.items()}
    data = {
        "app": {"name": "LiMail", "license": "GPL-3.0-or-later", "text": "GPL-3",
                "copyright": "© 2026 LiSoftware"},
        "android": [dict(zip(("name", "version", "license", "text", "use"), entry)) for entry in ANDROID],
        "ubuntu": [dict(zip(("name", "version", "license", "text", "use"), entry)) for entry in UBUNTU],
        "texts": texts,
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(ANDROID)} Android, {len(UBUNTU)} Ubuntu, {len(texts)} Lizenztexte, {OUT.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
