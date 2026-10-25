#!/usr/bin/env python3
"""Erfundenes Testmaterial für Michelles Tests (nichts Echtes): Sicherheits-Testmails, eine Datenschutz-Testmail mit
Bild und Zählpixel vom ThinkPad und Anhänge in verschiedenen Formaten. Alles landet in ~/.cache/limail-testmaterial/.

    python3 tools/testmaterial.py            # Dateien anlegen, Übersicht ausgeben
    python3 tools/testmaterial.py --zaehler  # zusätzlich den kleinen Webserver starten, der jeden Abruf mit Zeit protokolliert
                                             # (http://192.0.2.68:8099, Strg+C beendet ihn; Protokoll: zaehler.log)
    python3 tools/testmaterial.py --zustellen erika   # kaputt.eml und gross.eml unverändert in erikas Eingang legen
                                             # (IMAP APPEND im Heimnetz – SMTP würde die kaputten Stellen „reparieren“)

Danach z. B.: tools/testmail.py --betreff "Sicherheit: Skript" --html-datei ~/.cache/limail-testmaterial/sicherheit-skript.html
"""

import http.server
import io
import socket
import sys
import time
import zipfile
from pathlib import Path

OUT = Path.home() / ".cache" / "limail-testmaterial"
HOST = "192.0.2.68"
PORT = 8099

SECURITY = {
    "sicherheit-skript": "<p>Vor dem Skript.</p><script>document.body.innerHTML='SKRIPT LIEF'</script>"
                         "<p onclick=\"alert(1)\" onmouseover=\"alert(2)\">Ereignis-Attribute</p>"
                         "<a href=\"javascript:alert(3)\">javascript-Link</a><p>Nach dem Skript.</p>",
    "sicherheit-formular": "<p>Bitte bestätigen Sie Ihr Konto:</p><form action=\"https://phishing.example/login\" method=\"post\">"
                           "<input name=\"user\" placeholder=\"Benutzer\"><input name=\"pw\" type=\"password\" placeholder=\"Passwort\">"
                           "<button type=\"submit\">Anmelden</button></form>",
    "sicherheit-iframe": "<p>Vor dem iframe.</p><iframe src=\"https://example.org/\" width=\"300\" height=\"200\"></iframe>"
                         "<object data=\"https://example.org/x.swf\"></object><embed src=\"https://example.org/y.swf\">"
                         "<meta http-equiv=\"refresh\" content=\"0;url=https://example.org/\"><p>Nach dem iframe.</p>",
}


def html(body, title):
    return f"<!doctype html><html><head><meta charset=\"utf-8\"><title>{title}</title></head><body>{body}</body></html>"


def picture_png(width=160, height=100):
    """A valid PNG drawn by hand (zlib, no library): blue with a white stripe – the picture inside the test Word file
    (the first one was broken, Michelle 07.10.)."""
    import struct
    import zlib
    rows = b""
    for y in range(height):
        stripe = height // 2 - 10 <= y < height // 2 + 10
        rows += b"\x00" + (b"\xff\xff\xff" if stripe else b"\x00\x7a\xff") * width

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)) + \
        chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def docx():
    """An invented Word file built by hand (no library): heading, bold/italic/underline, a bulleted and a numbered list,
    a table and a small picture – for the Anhang-Vorschau (48c46926). Also a vbaProject.bin: LiMail must never read it."""
    w = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" ' \
        'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" ' \
        'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" ' \
        'xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"'

    def p(text, style=None, num=None):
        ppr = ""
        if style or num:
            ppr = "<w:pPr>" + (f'<w:pStyle w:val="{style}"/>' if style else "") + \
                  (f'<w:numPr><w:ilvl w:val="0"/><w:numId w:val="{num}"/></w:numPr>' if num else "") + "</w:pPr>"
        return f"<w:p>{ppr}{text}</w:p>"

    def r(text, b=False, i=False, u=False):
        rpr = "".join(x for x, on in (("<w:b/>", b), ("<w:i/>", i), ('<w:u w:val="single"/>', u)) if on)
        return f"<w:r>{f'<w:rPr>{rpr}</w:rPr>' if rpr else ''}<w:t xml:space=\"preserve\">{text}</w:t></w:r>"

    picture = '<w:r><w:drawing><wp:inline><a:graphic><a:graphicData><a:blip r:embed="rIdBild"/></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>'
    cell = lambda t: f"<w:tc>{p(r(t))}</w:tc>"
    body = (p(r("Einladung zum Herbstfest"), "Heading1") +
            p(r("Liebe Mitglieder, wir feiern am ") + r("Samstag, 17. Oktober", b=True) + r(" im Vereinsheim – ") +
              r("erfundene Testdatei", i=True) + r(", ") + r("bitte nicht antworten", u=True) + r(".")) +
            p(r("Mitbringen"), "Heading2") +
            p(r("Kuchen oder Salat"), num="1") + p(r("gute Laune"), num="1") +
            p(r("Ablauf"), "Heading2") +
            p(r("Begrüßung"), num="2") + p(r("Essen"), num="2") + p(r("Tombola"), num="2") +
            "<w:tbl>" + "<w:tr>" + cell("Uhrzeit") + cell("Programm") + "</w:tr>" +
            "<w:tr>" + cell("15:00") + cell("Kaffee und Kuchen") + "</w:tr>" + "</w:tbl>" +
            p(picture) + p(r("Bis bald!")))
    png = picture_png()
    files = {
        "[Content_Types].xml": '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                               '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                               '<Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/>'
                               '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
        "_rels/.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                       '<Relationship Id="r1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>',
        "word/_rels/document.xml.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                                        '<Relationship Id="rIdBild" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/bild1.png"/>'
                                        '<Relationship Id="rIdNetz" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="https://tracker.example/x.png" TargetMode="External"/></Relationships>',
        "word/numbering.xml": f'<?xml version="1.0" encoding="UTF-8"?><w:numbering {w}>'
                              '<w:abstractNum w:abstractNumId="10"><w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl></w:abstractNum>'
                              '<w:abstractNum w:abstractNumId="20"><w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl></w:abstractNum>'
                              '<w:num w:numId="1"><w:abstractNumId w:val="10"/></w:num><w:num w:numId="2"><w:abstractNumId w:val="20"/></w:num></w:numbering>',
        "word/document.xml": f'<?xml version="1.0" encoding="UTF-8"?><w:document {w}><w:body>{body}</w:body></w:document>',
    }
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for name, text in files.items():
            z.writestr(name, text)
        z.writestr("word/media/bild1.png", png)
        z.writestr("word/vbaProject.bin", b"MAKRO - darf nie gelesen werden")
    return buf.getvalue()


def broken_mail():
    """Rohtext statt Fehler: falsche Grenze, kaputtes Base64, unbekannter Zeichensatz, 8-Bit-Kopf, abgerissenes Ende."""
    return (b"From: Kaputt Beispiel <kaputt@limail.test>\r\n"
            b"To: erika@limail.test\r\n"
            b"Subject: Kaputte Testmail \xe4\xf6\xfc (8-Bit im Kopf)\r\n"
            b"Date: Wed, 07 Oct 2026 12:30:00 +0200\r\n"
            b"Message-ID: <kaputt-1@limail.test>\r\n"
            b"MIME-Version: 1.0\r\n"
            b"Content-Type: multipart/mixed; boundary=\"GRENZE-A\"\r\n\r\n"
            b"--GRENZE-B\r\n"                       # a boundary that was never announced
            b"Content-Type: text/plain; charset=x-gibt-es-nicht\r\n"
            b"Content-Transfer-Encoding: quoted-printable\r\n\r\n"
            b"Erste Zeile mit kaputtem QP: =ZZ =E4 =\r\n"
            b"--GRENZE-A\r\n"
            b"Content-Type: application/pdf; name=\"kaputt.pdf\"\r\n"
            b"Content-Transfer-Encoding: base64\r\n\r\n"
            b"JVBERi0xLjQK$$$ das ist kein Base64 ###\r\n"
            b"--GRENZE-A\r\n"
            b"Content-Type: text/html; charset=utf-8\r\n\r\n"
            b"<p>Abgerissen mitten im <b>Text")          # no closing boundary, no end


def big_mail(megabytes=15):
    """Text zuerst: ein kurzer Text und ein großer Anhang (erfundene Zufallsbytes, immer gleich)."""
    import base64
    import random
    data = random.Random(15).randbytes(megabytes * 1024 * 1024)
    b64 = base64.encodebytes(data)
    return (b"From: Grosse Post <gross@limail.test>\r\nTo: erika@limail.test\r\n"
            b"Subject: Grosse Testmail (" + str(megabytes).encode() + b" MB Anhang)\r\n"
            b"Date: Wed, 07 Oct 2026 12:31:00 +0200\r\nMessage-ID: <gross-1@limail.test>\r\nMIME-Version: 1.0\r\n"
            b"Content-Type: multipart/mixed; boundary=\"G\"\r\n\r\n--G\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n"
            b"Der Text kommt zuerst, der Anhang erst auf Wunsch. Erfundene Testmail.\r\n"
            b"--G\r\nContent-Type: application/octet-stream; name=\"zufall.bin\"\r\n"
            b"Content-Disposition: attachment; filename=\"zufall.bin\"\r\nContent-Transfer-Encoding: base64\r\n\r\n"
            + b64.replace(b"\n", b"\r\n") + b"--G--\r\n")


def deliver(account):
    """Puts kaputt.eml and gross.eml into the account's inbox byte for byte (IMAP APPEND) on an own test server:
    LIMAIL_TESTSERVER (host:port) and LIMAIL_TESTPASSWORT must be set."""
    import imaplib
    import os
    import ssl
    server, secret = os.environ.get("LIMAIL_TESTSERVER"), os.environ.get("LIMAIL_TESTPASSWORT")
    if not server or not secret:
        raise SystemExit("deliver braucht einen eigenen Testserver: LIMAIL_TESTSERVER=host:port und LIMAIL_TESTPASSWORT setzen.")
    host, _sep, port = server.partition(":")
    ctx = ssl.create_default_context()
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE   # own test certificate
    imap = imaplib.IMAP4_SSL(host, int(port or 993), ssl_context=ctx)
    imap.login(f"{account}@limail.test", secret)
    for name in ("kaputt.eml", "gross.eml"):
        print(name, imap.append("INBOX", "", imaplib.Time2Internaldate(time.time()), (OUT / name).read_bytes())[0])
    imap.logout()


def make():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, body in SECURITY.items():
        (OUT / f"{name}.html").write_text(html(body, name), encoding="utf-8")
    stamp = int(time.time())
    (OUT / "datenschutz-bild.html").write_text(html(
        f"<p>Ein Bild vom ThinkPad:</p><img src=\"http://{HOST}:{PORT}/bild-{stamp}.png\" width=\"120\" height=\"60\" alt=\"Testbild\">"
        f"<p>Ein Zählpixel:</p><img src=\"http://{HOST}:{PORT}/zaehlpixel-{stamp}.gif\" width=\"1\" height=\"1\">", "datenschutz"), encoding="utf-8")
    # 49e45530: one picture over https with a certificate everyone trusts – Olaf's own site, nobody else gets a request –,
    # one over http (never loaded) and a counting pixel (always removed).
    (OUT / "datenschutz-https.html").write_text(html(
        "<p>Ein Bild über https (lisoftware.de):</p><img src=\"https://lisoftware.de/linotes.svg\" width=\"96\" height=\"96\" alt=\"LiNotes\">"
        f"<p>Ein Bild über http (ThinkPad):</p><img src=\"http://{HOST}:{PORT}/bild-{stamp}.png\" width=\"120\" height=\"60\" alt=\"Testbild\">"
        f"<p>Ein Zählpixel:</p><img src=\"http://{HOST}:{PORT}/zaehlpixel-{stamp}.gif\" width=\"1\" height=\"1\">", "datenschutz-https"), encoding="utf-8")
    (OUT / "einladung.docx").write_bytes(docx())
    (OUT / "kaputt.eml").write_bytes(broken_mail())
    if not (OUT / "gross.eml").exists():
        (OUT / "gross.eml").write_bytes(big_mail())
    with zipfile.ZipFile(OUT / "fotos.zip", "w") as z:
        z.writestr("liesmich.txt", "Erfundenes Testarchiv.\n")
    print(f"Testmaterial in {OUT}:")
    for f in sorted(OUT.iterdir()):
        print(f"  {f.name}  ({f.stat().st_size} Bytes)")
    heic = OUT / "beispiel.heic"
    print("  HEIC: " + ("vorhanden" if heic.exists() else "fehlt – Claude legt ein öffentliches Beispielbild (Nokia HEIF) ab"))


PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                    "1f15c4890000000d49444154789c6360f8cfc0f00f0005fe02fea7d6a5c60000000049454e44ae426082")
GIF = bytes.fromhex("47494638396101000100800000ffffff00000021f90401000000002c00000000010001000002024401003b")


class Counter(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        line = f"{time.strftime('%H:%M:%S')} {self.client_address[0]} GET {self.path} UA={self.headers.get('User-Agent', '-')[:60]} " \
               f"Cookie={'ja' if self.headers.get('Cookie') else 'nein'} Referer={self.headers.get('Referer', '-')}"
        print(line, flush=True)
        with open(OUT / "zaehler.log", "a") as f:
            f.write(line + "\n")
        data, kind = (GIF, "image/gif") if ".gif" in self.path else (PNG, "image/png")
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    make()
    if "--zustellen" in sys.argv:
        deliver(sys.argv[sys.argv.index("--zustellen") + 1])
    if "--zaehler" in sys.argv:
        print(f"Zähler läuft auf http://{HOST}:{PORT} – jeder Abruf steht in {OUT / 'zaehler.log'}")
        server = http.server.HTTPServer((HOST, PORT), Counter)
        server.address_family = socket.AF_INET
        server.serve_forever()
