#!/usr/bin/env python3
"""Testmails an den LiMail-Testserver (Pi), ohne Zugangsdaten: über den Eingang für fremde Server (SMTP 1025, nur LAN),
so wie ein anderer Mailserver Post für limail.test abliefert. Nur erfundene Absender und Inhalte.

    python3 tools/testmail.py [--an erika@limail.test] [--von "Name <adresse>"] [--betreff …] [--text …] [--anzahl N]
                              [--abmelden-mailto ADRESSE] [--abmelden-https URL]

Beispiele:
    tools/testmail.py --von "Socken-Versand <news@socken.test>" --betreff "Herbstangebote" --abmelden-mailto erika@limail.test
        Liste mit Abmelde-Adresse: „Abmelden“ in LiMail schickt eine Mail dorthin (hier an erika selbst – sichtbar im Eingang).
    tools/testmail.py --von "Socken-Versand <news@socken.test>" --abmelden-https https://…/zaehler
        One-Click nach RFC 8058 (List-Unsubscribe-Post) – die App schickt genau einen POST an die https-Adresse.
    tools/testmail.py --von "Werbung <werbung@beispiel.test>" --anzahl 3
        Mails eines Absenders, z. B. nachdem er in LiMail blockiert wurde (sie müssen sofort im Papierkorb landen).
    tools/testmail.py --von "Erna <erna@beispiel.test>" --betreff "Grillfest" ; tools/testmail.py --antwort-auf "Grillfest"
        Eine Konversation: die zweite Mail antwortet auf die erste (In-Reply-To/References). Das Werkzeug merkt sich die
        Message-IDs seiner Mails in ~/.cache/limail-testmail.json – ganz ohne Zugang zum Postfach.
        --in-reply-to "<id@…>" antwortet auf eine beliebige bekannte Message-ID.
    tools/testmail.py --betreff "Newsletter" --html-datei shared/newsletter/beispiel-familie.html --anhang foto.heic
        HTML-Mail (mit Text als Alternative) und beliebige Anhänge (Typ nach Dateiendung).
"""

import argparse
import json
import mimetypes
import re
from pathlib import Path
import smtplib
import time
import uuid
from email.message import EmailMessage
from email.utils import formatdate

SERVER, PORT = "192.0.2.20", 1025
MEMORY = Path.home() / ".cache" / "limail-testmail.json"   # subject → [message ids], for --antwort-auf


def remembered():
    try:
        return json.loads(MEMORY.read_text())
    except (OSError, ValueError):
        return {}


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--an", default="erika@limail.test")
    p.add_argument("--von", default="Bernd Beispiel <bernd@beispiel.test>")
    p.add_argument("--betreff", default="Testmail")
    p.add_argument("--text", default="Hallo Erika,\n\ndas ist eine erfundene Testmail.\n\nViele Grüße")
    p.add_argument("--anzahl", type=int, default=1)
    p.add_argument("--abmelden-mailto", metavar="ADRESSE")
    p.add_argument("--abmelden-https", metavar="URL")
    p.add_argument("--html-datei", metavar="DATEI", help="HTML-Teil aus dieser Datei (Text bleibt als Alternative)")
    p.add_argument("--anhang", metavar="DATEI", action="append", default=[], help="Datei anhängen (mehrfach möglich)")
    p.add_argument("--list-id", metavar="ID", help="List-Id der Testliste (Vorgabe: aus der Absender-Domain)")
    p.add_argument("--antwort-auf", metavar="BETREFF", help="in die Konversation einer früher hiermit geschickten Mail antworten")
    p.add_argument("--in-reply-to", metavar="MESSAGE-ID", help="auf diese Message-ID antworten")
    a = p.parse_args()
    memory = remembered()
    thread = []   # the conversation's Message-IDs so far, oldest first
    if a.antwort_auf:
        key = a.antwort_auf.removeprefix("Re: ").strip()
        thread = memory.get(key, [])
        if not thread:
            p.error(f"keine früher geschickte Mail mit dem Betreff „{key}“ bekannt (siehe {MEMORY})")
        if a.betreff == "Testmail":
            a.betreff = "Re: " + key
    elif a.in_reply_to:
        thread = [a.in_reply_to if a.in_reply_to.startswith("<") else f"<{a.in_reply_to}>"]
    if a.abmelden_https and not a.abmelden_https.startswith("https://"):
        p.error("--abmelden-https braucht eine https://-Adresse (RFC 8058)")
    if not a.an.lower().endswith("@limail.test"):
        p.error("nur an Testkonten @limail.test")
    smtp = smtplib.SMTP(SERVER, PORT, timeout=20)
    try:
        for i in range(a.anzahl):
            m = EmailMessage()
            m["From"], m["To"], m["Date"] = a.von, a.an, formatdate(localtime=True)
            m["Subject"] = a.betreff if a.anzahl == 1 else f"{a.betreff} ({i + 1}/{a.anzahl})"
            m["Message-ID"] = f"<{uuid.uuid4().hex}@testmail.limail.test>"
            if thread:
                m["In-Reply-To"] = thread[-1]
                # Shortened like real mail programs (RFC 5322 3.6.4): the first ID stays – it names the conversation. Only
                # the last ten cut a 20-mail chain apart after the 11th (Michelle 08.10., card d863895f).
                m["References"] = " ".join(thread if len(thread) <= 10 else thread[:1] + thread[-9:])
            links = []
            if a.abmelden_https:
                links.append(f"<{a.abmelden_https}>")
            if a.abmelden_mailto:
                links.append(f"<mailto:{a.abmelden_mailto}?subject=unsubscribe>")
            if links:
                m["List-Unsubscribe"] = ", ".join(links)
                domain = re.search(r"@([^>\s]+)", a.von)
                m["List-Id"] = a.list_id or f"Testliste <liste.{domain.group(1) if domain else 'limail.test'}>"
                if a.abmelden_https:
                    m["List-Unsubscribe-Post"] = "List-Unsubscribe=One-Click"
            m.set_content(a.text)
            if a.html_datei:
                m.add_alternative(Path(a.html_datei).read_text(encoding="utf-8"), subtype="html")
            for f in a.anhang:
                data = Path(f).read_bytes()
                kind = (mimetypes.guess_type(f)[0] or "application/octet-stream").split("/", 1)
                m.add_attachment(data, maintype=kind[0], subtype=kind[1], filename=Path(f).name)
            for attempt in range(8):
                try:
                    smtp.send_message(m)
                    break
                except (smtplib.SMTPResponseException, smtplib.SMTPServerDisconnected) as error:
                    # The test server takes about 10 mails per connection, then says "Rate limit exceeded": a fresh
                    # connection, a little later.
                    print(f"  Server bremst ({getattr(error, 'smtp_code', '–')}), neuer Versuch …")
                    try:
                        smtp.quit()
                    except smtplib.SMTPException:
                        pass
                    time.sleep(min(60, 5 * (attempt + 1)))
                    smtp = smtplib.SMTP(SERVER, PORT, timeout=20)
            else:
                raise SystemExit("Der Testserver nimmt gerade nichts an – später noch einmal.")
            key = str(m["Subject"]).removeprefix("Re: ").strip()
            memory[key] = (thread or memory.get(key, []))[-20:] + [m["Message-ID"]]
            thread = memory[key] if thread else thread
            MEMORY.parent.mkdir(parents=True, exist_ok=True)
            MEMORY.write_text(json.dumps(memory, ensure_ascii=False, indent=1))
            print(f"zugestellt: {m['Subject']} – von {a.von} an {a.an}" + (f" – Abmelden: {m['List-Unsubscribe']}" if links else ""))
            time.sleep(0.3)
    finally:
        try:
            smtp.quit()
        except smtplib.SMTPException:
            pass


if __name__ == "__main__":
    main()
