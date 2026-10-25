"""LIMAIL_DEMO=1: a test server inside the app with invented people and mails (newsletter with tracking pixel, invoice,
a conversation, attachments, a question that waits for an answer). Nothing here is real; real data is never touched."""

import email.utils
import time
from datetime import datetime, timedelta

from fakeserver import FakeMailServer, mail

def _png(width=96, height=64):
    """A small lake (sky over water) – built here, because a hand-typed PNG was broken (card ea59b5d4, Richard 08.10.)."""
    import struct
    import zlib
    rows = b"".join(b"\0" + bytes((150, 200, 240) if y < height // 2 else (40, 110, 170)) * width for y in range(height))
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def _pdf(lines):
    """A one-page PDF with an invented invoice – real objects and xref, so the preview can draw it (card ea59b5d4)."""
    text = "BT /F1 14 Tf 60 780 Td 18 TL " + " ".join(f"({line}) '" for line in lines) + " ET"
    objects = ["<< /Type /Catalog /Pages 2 0 R >>",
               "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
               "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> "
               "/Contents 5 0 R >>",
               "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
               f"<< /Length {len(text.encode('cp1252'))} >>\nstream\n{text}\nendstream"]
    out, offsets = "%PDF-1.4\n", []
    for n, body in enumerate(objects, 1):
        offsets.append(len(out))
        out += f"{n} 0 obj\n{body}\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n" + "".join(f"{o:010d} 00000 n \n" for o in offsets)
    out += f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    return out.encode("cp1252")   # WinAnsi: umlauts and €


PNG = _png()
PDF = _pdf(["Stadtwerke Musterstadt", "Rechnung September 2026 (erfunden)", "", "Rechnungsbetrag: 48,20 €",
            "Abbuchung am 15.10."])   # the same as the mail it comes with (Richard 08.10.)


def _date(days=0, hours=0, minutes=0):
    at = datetime.now() - timedelta(days=days, hours=hours, minutes=minutes)
    return email.utils.format_datetime(at.astimezone())


NEWSLETTER = """<html><body style="margin:0;background:#f4efe6">
<table width="100%" bgcolor="#f4efe6"><tr><td align="center">
<table width="560" style="background:#ffffff;border-radius:12px;font-family:Georgia,serif;color:#3b2f22">
<tr><td style="padding:28px 32px 8px"><h1 style="margin:0;font-size:26px;color:#8a4b14">Herbstfest im Gartenverein</h1>
<p style="color:#7a6a58">Samstag, 18. Oktober · ab 14 Uhr · Vereinsheim</p></td></tr>
<tr><td style="padding:0 32px"><img src="https://bilder.gartenverein-beispiel.de/herbst.jpg" width="496" alt="Kürbisse und Laub"></td></tr>
<tr><td style="padding:16px 32px 28px;font-size:15px;line-height:1.5">Liebe Mitglieder,<br><br>
es gibt Kürbissuppe, Zwiebelkuchen und Most von unseren eigenen Bäumen. Für die Kinder bauen wir wieder die Strohburg auf.
<br><br><a href="https://gartenverein-beispiel.de/herbstfest?utm_source=newsletter&utm_medium=email&fbclid=xyz"
style="background:#8a4b14;color:#fff;padding:10px 18px;border-radius:8px;text-decoration:none">Programm ansehen</a>
<br><br>Herzliche Grüße<br>Ihr Vorstand</td></tr></table>
<img src="https://list-manage.com/track/open.php?u=demo" width="1" height="1" alt="">
</td></tr></table></body></html>"""


def start_demo():
    from limail.backend import Backend
    from limail.mail.discovery import PLAIN, Server
    from limail.store import MailStore
    from limail.vault import MemoryVault

    server = FakeMailServer().__enter__()
    world = server.world
    world.add_user("erika@limail.test", "demo")
    world.add_user("bernd@limail.test", "demo")
    world.add_user("erna@limail.test", "demo")
    inbox = world.box("erika@limail.test")
    sent = world.box("erika@limail.test", "Sent")
    a = "Erika Beispiel <erika@limail.test>"

    inbox.add(mail("Gartenverein Grünau <info@gartenverein-beispiel.de>", a, "Einladung zum Herbstfest am 18. Oktober",
                   "Herbstfest im Gartenverein – Samstag, 18. Oktober ab 14 Uhr.", html=NEWSLETTER, date=_date(hours=1),
                   extra="List-Unsubscribe: <https://gartenverein-beispiel.de/abmelden>\nList-Unsubscribe-Post: List-Unsubscribe=One-Click"),
              ())
    inbox.add(mail("Bernd Beispiel <bernd@limail.test>", a, "Fotos vom Wochenende",
                   "Hallo Erika,\n\nhier die Bilder vom Ausflug an den See. Das zweite ist mein Liebling!\n\nViele Grüße\nBernd",
                   date=_date(hours=3), message_id="<fotos@limail.test>",
                   attachment=("see.png", PNG, "image/png")), ())
    inbox.add(mail("Stadtwerke Musterstadt <noreply@stadtwerke-beispiel.de>", a, "Ihre Rechnung für September",
                   "Guten Tag Frau Beispiel,\n\nanbei Ihre Rechnung über 48,20 €. Der Betrag wird am 15.10. abgebucht.",
                   date=_date(days=1, hours=2), attachment=("Rechnung-2026-09.pdf", PDF, "application/pdf")),
              ("\\Seen",))
    inbox.add(mail("Erna Muster <erna@limail.test>", a, "Kaffee am Donnerstag?",
                   "Liebe Erika,\n\nhast du Donnerstag um drei Zeit für einen Kaffee? Ich bringe Kuchen mit.\n\nErna",
                   date=_date(hours=6), message_id="<kaffee@limail.test>"), ())
    inbox.add(mail("Buchladen am Markt <news@buchladen-beispiel.de>", a, "Nur heute: 20 % auf alle Krimis",
                   "Stöbern Sie in unseren Neuerscheinungen – nur heute 20 % Rabatt.", date=_date(days=2),
                   extra="List-Unsubscribe: <mailto:abmelden@buchladen-beispiel.de?subject=unsubscribe>"), ("\\Seen",))
    inbox.add(mail("Paketdienst <noreply@paket-beispiel.de>", a, "Ihr Paket ist unterwegs",
                   "Ihre Sendung wird morgen zwischen 10 und 14 Uhr zugestellt.", date=_date(days=2, hours=5),
                   extra="Auto-Submitted: auto-generated"), ("\\Seen",))
    # A conversation: Erika asked, Bernd answered.
    inbox.add(mail("Bernd Beispiel <bernd@limail.test>", a, "Re: Grillabend",
                   "Klar, ich bringe Würstchen und den Kartoffelsalat mit!\n\nAm 3.10.2026 um 18:20 schrieb Erika Beispiel:\n> Kommst du Samstag?",
                   date=_date(days=3), message_id="<grill2@limail.test>",
                   extra="In-Reply-To: <grill1@limail.test>\nReferences: <grill1@limail.test>"), ("\\Seen", "\\Answered"))
    sent.add(mail(a, "Bernd Beispiel <bernd@limail.test>", "Grillabend", "Hallo Bernd,\n\nkommst du Samstag zum Grillen?\n\nAnna",
                  date=_date(days=3, hours=2), message_id="<grill1@limail.test>"), ("\\Seen",))
    # A question that is still waiting for an answer (Nachfassen after three days).
    sent.add(mail(a, "Hausverwaltung Beispiel <verwaltung@haus-beispiel.de>", "Heizung im Bad",
                  "Guten Tag,\n\nkönnten Sie bitte jemanden schicken, der sich die Heizung im Bad ansieht? Passt Ihnen nächste Woche?\n\nAnna Beispiel",
                  date=_date(days=4), message_id="<heizung@limail.test>"), ("\\Seen",))
    flagged = inbox.add(mail("Praxis Dr. Sonne <praxis@sonne-beispiel.de>", a, "Terminbestätigung",
                             "Ihr Termin am 14.10. um 9:30 Uhr ist bestätigt. Bitte bringen Sie Ihre Karte mit.", date=_date(days=5)),
                        ("\\Seen", "\\Flagged", "$MailFlagBit2"))
    del flagged

    vault = MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    imap = Server("127.0.0.1", server.imap_port, PLAIN, "erika@limail.test")
    smtp = Server("127.0.0.1", server.smtp_port, PLAIN, "erika@limail.test")
    account = store.add_account("Erika Beispiel", "erika@limail.test", imap, smtp)
    vault.set_password(account, "demo")
    store.set_vip("bernd@limail.test", "Bernd Beispiel", True)
    store.set_setting("senden_widerrufen", "10")
    backend = Backend(store, vault)
    backend.demo_server = server
    return store, backend, vault
