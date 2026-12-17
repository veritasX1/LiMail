"""The mail core against the in-process test server (tests/fakeserver.py) – invented mails only, nothing leaves 127.0.0.1."""

import email
import os
import socket
import sys
import tempfile
import time
from dataclasses import replace
from pathlib import Path

os.environ["LIMAIL_LANGUAGE"] = "de"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402

import fakeserver  # noqa: E402
from fakeserver import Box, FakeMailServer, mail  # noqa: E402
from limail import backend as backend_module  # noqa: E402
from limail import rules  # noqa: E402
from limail import spam  # noqa: E402
from limail.mail import body, category, draft, imapwire, safehtml  # noqa: E402
from limail.mail.client import INBOX, JUNK, SENT, TRASH, Header, LoginFailed, MailClient, NoConnection, role  # noqa: E402
from limail.mail.discovery import PLAIN, Discovery, Server, parse_autoconfig  # noqa: E402
from limail import model as model_module  # noqa: E402
from limail.model import Model  # noqa: E402
from limail.store import MailStore  # noqa: E402
from limail.vault import MemoryVault  # noqa: E402


@pytest.fixture
def server():
    with FakeMailServer() as s:
        s.world.add_user("erika@limail.test", "geheim-erika")
        s.world.add_user("bernd@limail.test", "geheim-bernd")
        yield s


def servers(s, user="erika@limail.test"):
    return Server("127.0.0.1", s.imap_port, PLAIN, user), Server("127.0.0.1", s.smtp_port, PLAIN, user)


def client(s, user="erika@limail.test", password="geheim-erika"):
    imap, smtp = servers(s, user)
    return MailClient(imap, smtp, password)


def setup_app(s, persist_folder=None):
    vault = MemoryVault()
    store = MailStore(vault.database_key(), folder=persist_folder, persist=persist_folder is not None)
    imap, smtp = servers(s)
    account = store.add_account("Erika Beispiel", "erika@limail.test", imap, smtp)
    vault.set_password(account, "geheim-erika")
    back = backend_module.Backend(store, vault)
    return store, back, Model(store, back), account


# ---------- pure functions ----------

def test_utf7_round_trip():
    for name in ("Entwürfe", "Gelöschte Objekte", "A&B", "Привет"):
        assert imapwire.decode_utf7(imapwire.encode_utf7(name)) == name
    assert imapwire.encode_utf7("Entwürfe") == "Entw&APw-rfe"


def test_roles():
    assert role("INBOX") == INBOX
    assert role("Gesendet") == SENT
    assert role("whatever", ["\\Junk"]) == JUNK
    assert role("INBOX.Papierkorb") == TRASH


def test_categories_like_android():
    s = category.Signs(list_unsubscribe=True)
    assert category.of("news@shop.de", "50 % auf alles", s) == category.PROMOTIONS
    assert category.of("bernd@limail.test", "Bin unterwegs") == category.PRIMARY
    assert category.of("bernd@limail.test", "Ihre Rechnung 4711") == category.TRANSACTIONS
    assert category.of("noreply@bank.de", "Ihr Sicherheitscode") == category.PRIMARY
    assert category.of("noreply@post.de", "Ihr Paket kommt") == category.TRANSACTIONS
    assert category.of("info@verein.de", "Neues vom Verein", s) == category.UPDATES
    # Michelle 07.10.: a parcel service without list headers or a no-reply address.
    assert category.of("paketdienst@beispiel.test", "Ihre Sendung ist unterwegs") == category.TRANSACTIONS
    assert category.of("karl@beispiel.test", "Bin unterwegs, Paket bringe ich mit") == category.PRIMARY


def test_safe_html_blocks_and_cleans():
    html = ('<html><body bgcolor="#fff"><script>alert(1)</script><p onclick="x()">Hallo</p>'
            '<img src="https://bilder.example/a.png"><img src="https://list-manage.com/track/open.php?u=1" width="1" height="1">'
            '<a href="https://example.org/?utm_source=nl&id=7&fbclid=abc">Link</a><a href="javascript:alert(1)">böse</a>'
            '<iframe src="https://x"></iframe><style>@import url(https://x/y.css); .a{background:url(https://t/b.png)}</style>'
            '<form action="https://x"><input name="p">Text</form></body></html>')
    p = safehtml.prepare(html)
    assert "<script" not in p.html and "alert(1)" not in p.html.replace("javascript", "")
    assert "onclick" not in p.html and "<iframe" not in p.html and "<input" not in p.html and "<form" not in p.html
    assert 'href="https://example.org/?id=7"' in p.html
    assert "javascript:" not in p.html
    assert "@import" not in p.html and "https://t/b.png" not in p.html
    assert p.trackers == 1 and p.blocked >= 2 and p.cleaned_links == 1 and p.own_colors
    assert 'data-limail-src="https://bilder.example/a.png"' in p.html
    assert "Content-Security-Policy" in p.html and "img-src data:;" in p.html
    loaded = safehtml.prepare(html, load_remote=True)
    assert 'src="https://bilder.example/a.png"' in loaded.html and loaded.trackers == 1


def test_safe_html_http_images_over_https():
    """Olaf 07.10.: after „Laden“, http pictures are asked for over https – never plain text; CSP allows https only."""
    html = ('<p>Hallo</p><img src="http://bilder.beispiel.test/a.png" width="200" height="100">'
            '<table background="http://bilder.beispiel.test/hg.png"><tr><td style="background:url(\'http://bilder.beispiel.test/x.png\')">x</td>'
            '</tr></table><img src="https://sicher.beispiel.test/b.png" width="200" height="100">')
    p = safehtml.prepare(html, load_remote=True)
    assert "http://" not in p.html
    assert p.upgraded == {"https://bilder.beispiel.test/a.png", "https://bilder.beispiel.test/hg.png", "https://bilder.beispiel.test/x.png"}
    assert "https://sicher.beispiel.test/b.png" in p.html and "img-src data: https:;" in p.html


def test_safe_html_failed_images_left_out():
    """Michelle 07.10.: a picture that did not come over https is left out on the second showing – no broken sign."""
    again = safehtml.prepare('<img src="http://alt.beispiel.test/a.png">', load_remote=True, failed=frozenset({"https://alt.beispiel.test/a.png"}))
    assert 'src="https://alt.beispiel.test/a.png"' not in again.html and again.upgraded == {"https://alt.beispiel.test/a.png"}
    # Richard 07.10. (card d2d6e332): an https picture whose host does not answer is left out just the same.
    shown = safehtml.prepare('<p>Herbstfest</p><img src="https://bild.beispiel.test/fest.png" alt="Fest">', load_remote=True,
                             failed=frozenset({"https://bild.beispiel.test/fest.png"}))
    assert "bild.beispiel.test" not in shown.html and "Herbstfest" in shown.html, shown.html


def test_eight_bit_headers():
    """Raw 8-bit in a header (Michelle's broken test mail): UTF-8 if it is, else Windows-1252 – never „���“."""
    from email import message_from_bytes, policy
    from limail.mail.client import text_of

    def subject(raw):
        return text_of(message_from_bytes(b"Subject: " + raw + b"\r\n\r\n", policy=policy.compat32)["Subject"])
    assert subject(b"Kaputte Testmail \xe4\xf6\xfc") == "Kaputte Testmail äöü"
    assert subject("Grüße aus Köln".encode()) == "Grüße aus Köln"
    assert subject(b"=?utf-8?q?Gr=C3=BC=C3=9Fe?= aus Bonn") == "Grüße aus Bonn"


def test_lost_part_shows_raw_text():
    """Card 9e95bde2: a part behind a boundary that was never announced must not vanish – the raw text is shown, the readable
    attachments stay; a normal preamble („This is a multi-part message …“) changes nothing."""
    raw = (b"Content-Type: multipart/mixed; boundary=\"A\"\r\n\r\n--B\r\nContent-Type: text/plain\r\n\r\nVerlorener Text\r\n"
           b"--A\r\nContent-Type: application/pdf; name=\"x.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERg==\r\n--A--\r\n")
    b = body.parse(raw)
    assert b.raw and "Verlorener Text" in b.text and [a.name for a in b.attachments] == ["x.pdf"]
    ok = body.parse(b"Content-Type: multipart/alternative; boundary=\"X\"\r\n\r\nThis is a multi-part message in MIME format.\r\n"
                    b"--X\r\nContent-Type: text/plain\r\n\r\nHallo\r\n--X--\r\n")
    assert not ok.raw and ok.text.strip() == "Hallo"


def test_safe_html_inline_cid():
    p = safehtml.prepare('<img src="cid:bild1@x">', cid=lambda c: ("image/png", b"PNG") if c == "bild1@x" else None)
    assert 'src="data:image/png;base64,UE5H"' in p.html


def test_autoconfig():
    xml = """<clientConfig><emailProvider id="x"><incomingServer type="imap"><hostname>imap.%EMAILDOMAIN%</hostname>
    <port>993</port><socketType>SSL</socketType><username>%EMAILADDRESS%</username></incomingServer>
    <outgoingServer type="smtp"><hostname>smtp.beispiel.de</hostname><port>587</port><socketType>STARTTLS</socketType>
    <username>%EMAILLOCALPART%</username></outgoingServer></emailProvider></clientConfig>"""
    s = parse_autoconfig(xml, "erna@beispiel.de")
    assert s.imap.host == "imap.beispiel.de" and s.imap.username == "erna@beispiel.de"
    assert s.smtp.port == 587 and s.smtp.security == "STARTTLS" and s.smtp.username == "erna"
    assert parse_autoconfig('<!DOCTYPE x [<!ENTITY a "b">]><x/>', "a@b.de") is None


def test_discovery_built_in_asks_nobody():
    asked = []
    d = Discovery(fetch=lambda u: asked.append(u), mx=lambda d: asked.append(d) or [], srv=lambda n: asked.append(n) or [])
    assert d.find("max@gmx.de").imap.host == "imap.gmx.net"
    assert asked == []
    d2 = Discovery(fetch=lambda u: None, mx=lambda d: ["mx00.kundenserver.de."], srv=lambda n: [])
    assert d2.find("max@eigene-firma.de").imap.host == "imap.ionos.de"


def test_reply_and_forward_subjects():
    assert draft.reply_subject("AW: Hallo") == "AW: Hallo"
    assert draft.reply_subject("Hallo") == "Re: Hallo"
    assert draft.forward_subject("WG: x") == "WG: x"
    m = draft.parse_mailto("mailto:a@b.de,c@d.de?cc=e@f.de&subject=Gr%C3%BC%C3%9Fe&body=Zeile%0D%0Azwei")
    assert m.to == "a@b.de, c@d.de" and m.cc == "e@f.de" and m.subject == "Grüße" and m.body == "Zeile\nzwei"
    with pytest.raises(draft.BadAddress):
        draft.Draft(1, to="keine adresse").recipients()


def test_draft_json_matches_android_keys():
    d = draft.Draft(3, to="a@b.de", subject="S", text="T", in_reply_to="<x@y>", references=("<x@y>",),
                    answers=draft.Ref(3, "INBOX", 7, "<x@y>"), files=(draft.Attached("id1", "a.pdf", "application/pdf", 5),))
    text = draft.encode(d)
    assert '"konto": 3' in text and '"betreff": "S"' in text and '"postfach": "INBOX"' in text
    assert draft.decode(text) == d


def test_message_id_tells_nothing():
    """Like the phone's PrivateMimeMessage: a random UUID at the sender's domain – no time, process number or computer name
    (make_msgid() gave „<179136644292.170165.…@limail.test>“, found with tests/echt_gegenprobe.py)."""
    import os
    import re
    import socket
    msg = draft.build(draft.Draft(1, to="bernd@limail.test", subject="S", text="T"), "Erika", "erika@limail.test")
    mid = msg["Message-ID"]
    assert re.fullmatch(r"<[0-9A-F]{8}-[0-9A-F]{4}-4[0-9A-F]{3}-[0-9A-F]{4}-[0-9A-F]{12}@limail\.test>", mid), mid
    assert str(os.getpid()) not in mid and socket.gethostname() not in mid


def test_rules_json_and_matching():
    r = rules.Rule("1", "Verein", True, [rules.Condition("FROM", "CONTAINS", "verein"), rules.Condition("UNREAD")],
                   [rules.Action("MOVE", "Verein")])
    assert rules.decode(rules.encode([r])) == [r]
    assert rules.asks_question("Kommst du morgen?\n\nAm 1.10. schrieb x:\n> egal?") is True
    assert rules.asks_question("Siehe https://x.de/?a=1") is False
    assert rules.mentions("Liebe Erna, wie geht's?", "Erna Muster")
    assert rules.has_deadline("Bitte bis Freitag", "")
    # Only whole words / word starts (card 2a849691) – a greeting or an English word is no deadline.
    assert not rules.has_deadline("Schön war's", "Bis zum nächsten Mal!") and not rules.has_deadline("Report", "Please determine the cause.")
    assert rules.has_deadline("", "Bitte bis zum 15.10. zurück") and rules.has_deadline("Fristende Freitag", "")


def test_body_parts_and_preview():
    raw = mail("Bernd <bernd@limail.test>", "erika@limail.test", "Bilder", "Hier die Fotos.\n\nAm 1.10.2026 um 10:00 schrieb Erika:\n> alt",
               html="<p>Hier <b>die</b> Fotos.</p>", attachment=("urlaub.pdf", b"%PDF-1.4 test", "application/pdf"))
    b = body.parse(raw)
    assert b.text.startswith("Hier die Fotos.") and "<b>die</b>" in b.html
    assert [a.name for a in b.attachments] == ["urlaub.pdf"] and b.bytes(0) == b"%PDF-1.4 test"
    assert b.preview() == "Hier die Fotos."


# ---------- against the test server ----------

def test_login_and_mailboxes(server):
    boxes = {b.name: b.role for b in client(server).mailboxes()}
    assert boxes["INBOX"] == INBOX and boxes["Sent"] == SENT and boxes["Trash"] == TRASH
    with pytest.raises(LoginFailed):
        client(server, password="falsch").mailboxes()


def test_no_connection():
    c = MailClient(Server("127.0.0.1", 1, PLAIN, "x"), Server("127.0.0.1", 1, PLAIN, "x"), "y")
    with pytest.raises(NoConnection):
        c.mailboxes()


def test_headers_flags_move_delete(server):
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Bernd Beispiel <bernd@limail.test>", "erika@limail.test", "=?utf-8?q?Gr=C3=BC=C3=9Fe?=", extra="Cc: erna@limail.test"))
    inbox.add(mail("Shop <news@shop.example>", "erika@limail.test", "Sonderangebot 30 %", extra="List-Unsubscribe: <https://shop.example/u>",
                   attachment=("rabatt.pdf", b"%PDF", "application/pdf")))
    c = client(server)
    headers = c.headers("INBOX")
    assert len(headers) == 2
    first = next(h for h in headers if h.sender_address == "bernd@limail.test")
    shop = next(h for h in headers if h.sender_address == "news@shop.example")
    assert first.subject == "Grüße" and first.sender == "Bernd Beispiel" and first.cc == ["erna@limail.test"] and not first.seen
    assert shop.attachments and not first.attachments and shop.category == category.PROMOTIONS
    raw = c.raw("INBOX", first.uid)
    assert b"Hallo" in raw
    assert "\\Seen" not in inbox.messages[0].flags   # reading never marks read by itself (PEEK)
    c.set_flag_color("INBOX", first.uid, 4)
    assert {"\\Flagged", "$MailFlagBit2"} <= inbox.messages[0].flags and "$MailFlagBit0" not in inbox.messages[0].flags
    assert next(h for h in c.headers("INBOX") if h.uid == first.uid).flag_color == 4
    c.set_flag("INBOX", first.uid, "\\Flagged", False)   # unflagged: the colour goes too (card 97fb02dd)
    assert not {"\\Flagged", "$MailFlagBit0", "$MailFlagBit1", "$MailFlagBit2"} & inbox.messages[0].flags
    c.move("INBOX", first.uid, "Trash")
    assert len(inbox.messages) == 1 and len(server.world.box("erika@limail.test", "Trash").messages) == 1
    trash_uid = server.world.box("erika@limail.test", "Trash").messages[0].uid
    c.delete("Trash", trash_uid)
    assert server.world.box("erika@limail.test", "Trash").messages == []


def test_umlaut_mailbox(server):
    c = client(server)
    c.create_mailbox("Verein Grün")
    assert "Verein Grün" in {b.name for b in c.mailboxes()}
    assert "Verein Gr&APw-n" in server.world.accounts["erika@limail.test"].boxes   # on the wire in modified UTF-7
    # Postfach umbenennen / löschen (card 7592e633): lands on the server, mails move along.
    server.world.box("erika@limail.test", "Verein Gr&APw-n").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Mitglieder", "Liste"))
    assert c.rename_mailbox("Verein Grün", "Verein Süd") == "Verein Süd"
    boxes = server.world.accounts["erika@limail.test"].boxes
    assert "Verein Gr&APw-n" not in boxes and len(boxes["Verein S&APw-d"].messages) == 1
    c.delete_mailbox("Verein Süd")
    assert "Verein S&APw-d" not in server.world.accounts["erika@limail.test"].boxes
    assert "Verein Süd" not in {b.name for b in c.mailboxes()}


def test_search_word_with_slash_is_a_phrase(server):
    """Card f6474aa1: „100/100“ finds the one „Hundert (100/100)“, not every mail with a 100 in it; a top hit is not listed twice."""
    store, back, model, account = setup_app(server)
    hs = [Header(uid=i, message_id=f"<h{i}@x>", sender="Hundert", sender_address="h@x", to=[], subject=f"Hundert ({i}/100)", date=i,
                 seen=True, flagged=False, answered=False, size=1) for i in range(95, 101)]
    store.put_headers(account, "INBOX", hs)
    assert [m.header.subject for m in store.search("100/100")] == ["Hundert (100/100)"]
    assert len(store.search("hundert")) == 6
    model.search = model_module.Search(text="hundert")
    rows = model.search_rows()
    headings = [kind for _m, _l, kind in rows if kind.startswith("heading:")]
    mails = [m for m, _l, kind in rows if kind == "mail"]
    assert headings == ["heading:Top-Treffer", "heading:Weitere Ergebnisse"], headings
    assert len(mails) == 6 == len({m.header.uid for m in mails})   # top three, then the other three – nothing twice


def test_sync_store_and_search(server):
    inbox = server.world.box("erika@limail.test")
    for i in range(5):
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Rechnung Nummer {i}", f"Text {i}"))
    store, back, model, account = setup_app(server)
    assert back.sync() is None
    listed = store.list([(account, "INBOX")])
    assert len(listed) == 5 and all(m.preview.startswith("Text") for m in listed)
    assert all(store.has_raw(account, "INBOX", m.header.uid) for m in listed)
    assert len(store.search("rechn")) == 5 and len(store.search("Nummer 3")) >= 1
    # deleted elsewhere → gone here too
    inbox.messages.pop(0)
    logins = server.world.logins
    back.sync()
    assert len(store.list([(account, "INBOX")])) == 4
    assert server.world.logins - logins == 0   # not one sign-in per mailbox and command (07.10.) – none: the line stays open (card 761bc242)


def test_notifications_go_when_read_elsewhere(server):
    """Karte 4b9e04a4: a notification is withdrawn once its mails are read – also when that happened on the phone –
    and the notifications from before (nothing remembered them) go once, for every read inbox mail."""
    from limail.dock import Notes
    inbox = server.world.box("erika@limail.test")
    for i in range(3):
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Gruß {i}", "Hallo."))
    inbox.messages[2].flags.add("\\Seen")
    store, back, model, account = setup_app(server)
    assert back.sync() is None
    notes = Notes(store)
    old = notes.leftovers(model.inboxes())
    uids = [m.header.uid for m in store.list([(account, "INBOX")]) if m.header.seen]
    assert "neu" in old and [f"mail-{account}-{u}" for u in uids] == [i for i in old if i != "neu"]
    assert notes.leftovers(model.inboxes()) == []          # only once
    unread = sorted((m for m in store.list([(account, "INBOX")]) if not m.header.seen), key=lambda m: m.header.uid)
    notes.add("mail-a", [unread[0]])
    notes.add("neu", unread)
    assert notes.read_ones() == []
    inbox.messages[0].flags.add("\\Seen")                  # read on the phone
    back.sync()
    assert notes.read_ones() == ["mail-a"]
    inbox.messages.pop(1)                                   # the other one deleted elsewhere
    back.sync()
    assert notes.read_ones() == ["neu"] and notes.read_ones() == []
    assert sum(store.unread(a, b) for a, b in model.inboxes()) == 0


def test_sync_fetches_only_new_headers_inbox_first(server):
    """Card 4da1fc23 (twin of SyncTest.onlyNewHeadersAndInboxFirst): known mails bring only their flags, whole headers
    come for new ones only, and the inbox is through before the server is asked for its mailboxes."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Eins", "Kurz."))
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Zwei", "Kurz."))
    store, back, model, account = setup_app(server)
    assert back.sync() is None
    server.world.commands.clear()
    back.sync()
    assert not [c for c in server.world.commands if "HEADER.FIELDS" in c], "known mails were fetched whole again"
    inbox.messages[0].flags.add("\\Seen")
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Drei", "Kurz."))
    server.world.commands.clear()
    seen = {}
    from limail.sync import Sync
    # Card 761bc242: LIST and STATUS come first (one round trip on Android), then the inbox before any other mailbox.
    result = Sync(store, back.client, back.open).account(
        store.account(account), on_inbox=lambda: seen.setdefault("others_before", any(
            c.split(" ")[0] in ("SELECT", "EXAMINE") and "INBOX" not in c for c in server.world.commands)))
    assert result.new_mails == 1 and [m.header.subject for m in result.new_in_inbox] == ["Drei"]
    assert seen == {"others_before": False}, "the inbox waited for other mailboxes"
    assert len([c for c in server.world.commands if "HEADER.FIELDS" in c]) == 1
    by = {m.header.subject: m for m in store.list([(account, "INBOX")])}
    assert by["Eins"].header.seen and by["Drei"].preview.startswith("Kurz")


def test_sync_skips_unchanged_mailboxes(server):
    """Card 761bc242 (twin of Sync.box): one STATUS per mailbox – one whose counts have not changed is not opened. A flag changed elsewhere comes by CHANGEDSINCE: in the inbox at once, in the other mailboxes
    on the next sweep (every 10 min). A new mail comes through."""
    inbox = server.world.box("erika@limail.test")
    archive = server.world.box("erika@limail.test", "Archive")
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Eins", "Kurz."))
    archive.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Alt", "Kurz."))
    store, back, model, account = setup_app(server)
    assert back.sync() is None

    def opened():
        return [c for c in server.world.commands if c.split(" ")[0] in ("SELECT", "EXAMINE")]
    server.world.commands.clear()
    assert back.sync() is None
    assert not opened(), f"unchanged mailboxes were opened: {opened()}"
    assert len([c for c in server.world.commands if c.startswith("STATUS")]) == len(server.world.accounts["erika@limail.test"].boxes)

    inbox.messages[0].flags.add("\\Flagged")   # elsewhere
    archive.messages[0].flags.add("\\Flagged")
    server.world.commands.clear()
    back.sync()
    assert len(opened()) == 1 and "INBOX" in opened()[0], opened()
    assert any("CHANGEDSINCE" in c for c in server.world.commands), "the whole inbox was fetched for one flag"
    assert store.list([(account, "INBOX")])[0].header.flagged
    assert not store.list([(account, "Archive")])[0].header.flagged   # until the next sweep

    store.set_setting(f"rundgang_{account}", "0")   # ten minutes later
    back.sync()
    assert store.list([(account, "Archive")])[0].header.flagged

    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Zwei", "Neu."))
    inbox.messages[0].flags.add("\\Seen")   # „Eins“ read elsewhere at the same time: comes after the new row
    server.world.commands.clear()
    seen = {}

    def at_inbox():   # the row is there before its text was fetched (Michelle 24.10.: show it as soon as the header is)
        two = [m for m in store.list([(account, "INBOX")]) if m.header.subject == "Zwei"]
        seen.setdefault("text_before", bool(two) and store.has_raw(account, "INBOX", two[0].header.uid))
    from limail.sync import Sync
    Sync(store, back.client, back.open).account(store.account(account), on_inbox=at_inbox)
    assert {m.header.subject for m in store.list([(account, "INBOX")])} == {"Eins", "Zwei"}
    assert seen == {"text_before": False}, seen
    assert next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Eins").header.seen
    assert not [c for c in server.world.commands if c.startswith("FETCH ")], "only additions, yet all flags were fetched"


def test_pull_does_inbox_first_others_after(server):
    """Card 761bc242 (Michelle 24.10., 0.1g: 42 s with a new mail): in the open app pulling brings the inbox only; the
    other mailboxes come right after, before the texts, in backfill. Gmail's views (\\All …) only on a sweep."""
    acct = server.world.accounts["erika@limail.test"]
    acct.boxes["Alle Nachrichten"] = Box("Alle Nachrichten", "\\All")
    store, back, model, account = setup_app(server)
    back.inbox_first = True
    assert back.sync() is None
    while back.backfill():
        pass
    server.world.box("erika@limail.test").add(mail("Erna <erna@limail.test>", "erika@limail.test", "Neu", "Hallo."))
    server.world.box("erika@limail.test", "Sent").add(mail("erika@limail.test", "Erna <erna@limail.test>", "Gesendet", "Ja."))
    acct.boxes["Alle Nachrichten"].add(mail("Erna <erna@limail.test>", "erika@limail.test", "Neu", "Hallo."))

    def opened():
        return [c.split(" ", 1)[1] for c in server.world.commands if c.split(" ")[0] in ("SELECT", "EXAMINE")]
    server.world.commands.clear()
    back.sync()
    assert [m.header.subject for m in store.list([(account, "INBOX")])] == ["Neu"]
    assert all("INBOX" in o for o in opened()), opened()
    server.world.commands.clear()
    assert back.backfill() is True   # the others first
    assert any("Sent" in o for o in opened()) and not any("Alle" in o for o in opened()), opened()
    assert [m.header.subject for m in store.list([(account, "Sent")])] == ["Gesendet"]
    store.set_setting(f"rundgang_{account}", "0")   # ten minutes later
    back.sync()
    server.world.commands.clear()
    back.backfill()
    assert any("Alle" in o for o in opened()), opened()


def test_sync_keeps_new_texts_first_then_backfill(server):
    """Card 0762c67c (twin of SyncTest.newTextsFirstThenBackfill): the sync fetches only the new mails whole – older ones
    still without text come afterwards by backfill, a few at a time, the inbox before the other mailboxes."""
    inbox = server.world.box("erika@limail.test")
    archive = server.world.box("erika@limail.test", "Archive")
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Alt im Eingang", "Kurz."))
    for n in range(3):
        archive.add(mail("Erna <erna@limail.test>", "erika@limail.test", f"Alt {n}", "Kurz."))
    store, back, model, account = setup_app(server)
    a = store.account(account)
    client = back.client(a)
    # Known without their text – as after a sync that left them for later.
    store.put_headers(account, "INBOX", client.headers("INBOX"))
    store.put_headers(account, "Archive", client.headers("Archive"))
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Neu", "Gleich lesbar."))
    assert back.sync() is None
    uid = {m.header.subject: m.header.uid for m in store.list([(account, "INBOX")])}
    assert store.raw_uids(account, "INBOX") == {uid["Neu"]}, "the sync fetched more than the new mail whole"
    assert not store.raw_uids(account, "Archive")
    # Opening mails not here yet: one sign-in for both – the reading line stays open (card 0762c67c).
    logins = server.world.logins
    for m in store.list([(account, "Archive")])[:2]:
        assert "Kurz" in back.body(m).text
    assert server.world.logins == logins + 1, "every mail signed in anew"
    from limail.sync import Sync
    syncer = Sync(store, back.client, back.open)
    with client.connected():
        assert syncer.backfill(a, client, limit=2) == 1 and len(store.raw_uids(account, "INBOX")) == 2
        assert len(store.raw_uids(account, "Archive")) == 2, "the inbox comes first"
        assert syncer.backfill(a, client, limit=2) == 1   # the two opened ones are kept already
        assert syncer.backfill(a, client, limit=2) == 0
    assert len(store.raw_uids(account, "Archive")) == 3
    assert back.backfill() is False


def test_account_description_and_sender(server):
    """Cards 52d5c104 and b5693086 (twin of AccountChoiceTest): two accounts with the same sender's name are told apart by
    their „Beschreibung“ (default: the provider, else the address); a new mail comes from the selected mailbox's account."""
    from limail.store import Server
    store, back, model, account = setup_app(server)
    gmail = Server("imap.gmail.com", 993, "ssl", "erika.beispiel@gmail.com")
    second = store.add_account("Erika Beispiel", "erika.beispiel@gmail.com", gmail, gmail)
    by = {a.id: a for a in store.accounts()}
    assert by[second].label == "Gmail" and by[account].label == "erika@limail.test" and by[second].name == by[account].name
    store.set_description(account, "  Verein ")
    assert store.account(account).label == "Verein"
    store.set_description(account, "")
    assert store.account(account).label == "erika@limail.test"
    assert model.default_account(source=model_module.Source("Gmail", ((second, "INBOX"),), key="g")).id == second
    assert model.default_account(source=model_module.Source("Erika", ((account, "INBOX"),), key="a")).id == account


def test_send_reply_answered_and_sent_copy(server):
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Treffen?", "Kommst du?",
                                                  message_id="<frage@limail.test>"))
    store, back, model, account = setup_app(server)
    back.sync()
    original = store.list([(account, "INBOX")])[0]
    d = model.reply_draft(original, back.body(original))
    assert d.to == "bernd@limail.test" and d.subject == "Re: Treffen?" and "> Kommst du?" in d.text
    assert back.send(d.with_(text="Ja!" + d.text)) is None
    sender, rcpts, data = server.sent[-1]
    assert rcpts == ["bernd@limail.test"] and b"In-Reply-To: <frage@limail.test>" in data
    bernd = server.world.box("bernd@limail.test").messages
    assert len(bernd) == 1 and b"Ja!" in bernd[0].raw
    assert "\\Answered" in server.world.box("erika@limail.test").messages[0].flags
    sent = server.world.box("erika@limail.test", "Sent").messages
    assert len(sent) == 1 and "\\Seen" in sent[0].flags


def test_forwarded_mail_marked_like_apple(server):
    """Card ba83cec1: a forwarded mail gets the forward arrow in the list – the keyword $Forwarded on the server, as Apple
    Mail and Thunderbird set and read it; a mail forwarded elsewhere shows it too. Answered and forwarded live side by side."""
    box = server.world.box("erika@limail.test")
    box.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Fotos vom Fest", "Anbei.", message_id="<fest@limail.test>"))
    box.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Kuchen", "Rezept?", message_id="<kuchen@limail.test>"))
    box.messages[1].flags.add("$Forwarded")                  # forwarded on the Mac
    store, back, model, account = setup_app(server)
    back.sync()
    by = {m.header.subject: m for m in store.list([(account, "INBOX")])}
    assert by["Kuchen"].header.forwarded and not by["Kuchen"].header.answered
    fest = by["Fotos vom Fest"]
    assert not fest.header.forwarded
    d = model.forward_draft(fest, back.body(fest))
    assert back.send(d.with_(to="bernd@limail.test")) is None
    assert "$Forwarded" in box.messages[0].flags and "\\Answered" not in box.messages[0].flags
    fest = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Fotos vom Fest")
    assert fest.header.forwarded and not fest.header.answered
    d = model.reply_draft(fest, back.body(fest))
    assert back.send(d.with_(text="Danke!")) is None
    back.sync()                                              # the server's flags again: both stay
    fest = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Fotos vom Fest")
    assert fest.header.forwarded and fest.header.answered
    assert draft.decode(draft.encode(d.with_(forwards=d.answers, answers=None))).forwards == d.answers


def test_list_shows_every_mail_page_by_page(server):
    """Card ba83cec1 (50 000 mails): the list showed only the newest 20 000 – older ones here could not be reached. Now
    it shows LIST_PAGE at a time and the next ones when the end is reached, like Apple; then the server's older ones."""
    from limail import model as model_module
    box = server.world.box("erika@limail.test")
    for i in range(7):
        box.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Nachricht {i}", "Hallo."))
    store, back, model, account = setup_app(server)
    back.sync()
    store.set_setting(f"vollstaendig_{account}_INBOX", "1")   # nothing older on the server
    source = model_module.Source("Eingang", ((account, "INBOX"),), key="eingang")
    page, model_module.LIST_PAGE = model_module.LIST_PAGE, 3
    try:
        def subjects():
            return sorted(m.header.subject for m, _n, _k in model.rows(source))
        assert len(subjects()) == 3
        model.load_older(source)                 # the end of the list: the next ones already here
        assert len(subjects()) == 6
        model.load_older(source)
        assert subjects() == [f"Nachricht {i}" for i in range(7)]
        model.load_older(source)                 # all here and the server has no more: stays
        assert len(subjects()) == 7
    finally:
        model_module.LIST_PAGE = page


def test_bcc_not_on_the_wire_but_in_sent_copy(server):
    store, back, model, account = setup_app(server)
    back.sync()
    assert back.send(draft.Draft(account, to="bernd@limail.test", bcc="erna@extern.example", subject="Geheim", text="x")) is None
    _s, rcpts, data = server.sent[-1]
    assert "erna@extern.example" in rcpts and b"erna@extern.example" not in data
    assert b"Bcc: erna@extern.example" in server.world.box("erika@limail.test", "Sent").messages[0].raw


def test_outbox_when_offline(server):
    store, back, model, account = setup_app(server)
    back.sync()
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email), smtp=Server("127.0.0.1", 1, PLAIN, a.email))
    model.store.set_setting("senden_widerrufen", "0")
    assert model.send("w1", draft.Draft(account, to="bernd@limail.test", subject="Später", text="x")) is None
    assert len(store.outbox()) == 1 and "Postausgang" in model.notice
    store.update_account(account, imap=a.imap, smtp=a.smtp)
    model.flush_outbox()
    assert store.outbox() == [] and len(server.world.box("bernd@limail.test").messages) == 1


def test_suggestions_by_word_start(server):
    """Card 8d63ae6d: like Apple, a typed word must begin a word of the name or address."""
    store, back, model, account = setup_app(server)
    for i, (name, address) in enumerate((("Bernd Beispiel", "bernd@limail.test"), ("Erika Beispiel", "erika@limail.test"),
                                         ("Erna Beispiel", "erna@limail.test"))):
        store.put_headers(account, "INBOX", [Header(uid=i + 1, message_id=f"<s{i}@x>", sender=name, sender_address=address, to=[],
                                                    subject="Hallo", date=0, seen=True, flagged=False, answered=False, size=1)])
    names = lambda typed: [p.name for p in store.suggestions(typed)]
    assert names("e") == ["Erna Beispiel"] and names("er") == ["Erna Beispiel"]
    assert names("be")[0] == "Bernd Beispiel" and set(names("be")) == {"Bernd Beispiel", "Erika Beispiel", "Erna Beispiel"}
    assert names("erna bei") == ["Erna Beispiel"] and names("rn") == []
    assert names("limail")   # a word of the address counts too
    # Card 0912e71e: a recipient clicked in the header – its name, VIP and blocking go by that address alone.
    assert store.name_of("ERNA@limail.test") == "Erna Beispiel" and store.name_of("niemand@limail.test") == ""
    model.toggle_vip_address("erna@limail.test", "Erna Beispiel")
    assert model.is_vip_address("erna@limail.test") and not model.is_vip_address("bernd@limail.test")
    model.set_blocked_address("bernd@limail.test", "", True)
    assert model.is_blocked_address("Bernd@limail.test") and not model.is_blocked_address("erna@limail.test")


def test_unsubscribe_once_and_remembered(server):
    """Card d26956c4: asked with its target first; afterwards the banner says so, nothing offered twice."""
    server.world.box("erika@limail.test").add(mail("Socken-Versand <news@socken.test>", "erika@limail.test", "Herbstangebote",
                                                  extra="List-Unsubscribe: <mailto:abmelden@socken.test?subject=unsubscribe>"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    body = back.body(m)
    assert "abmelden@socken.test" in model.unsubscribe_what(body) and not model.is_unsubscribed(m)
    model.store.set_setting("senden_widerrufen", "0")
    model.unsubscribe(m, body, lambda _url: None)
    assert model.is_unsubscribed(m)
    model.flush_outbox()
    assert [rcpts for _s, rcpts, _d in server.sent if "abmelden@socken.test" in rcpts] == [["abmelden@socken.test"]]   # exactly one


def test_move_many_at_once_and_own_mailboxes_synced(server):
    """Card 060c36a4: 114 mails moved one by one took minutes – now one connection per mailbox; own mailboxes sync too."""
    inbox = server.world.box("erika@limail.test")
    for i in range(5):
        inbox.add(mail("Hundert <hundert@beispiel.test>", "erika@limail.test", f"Hundert ({i + 1}/5)"))
    server.world.accounts["erika@limail.test"].boxes.setdefault("Rezepte", Box("Rezepte"))
    store, back, model, account = setup_app(server)
    back.sync()
    mails = store.list([(account, "INBOX")])
    logins = server.world.logins
    assert back.move_many(mails[:2], "Rezepte") is None
    assert server.world.logins - logins == 1   # one connection for both, not one each
    for m in mails[:2]:
        store.remove_mail(m.account, m.mailbox, m.header.uid)
    model.move_to(mails[2:], "Rezepte")        # the app's way: gone here at once, one job, then a sync
    assert len(server.world.box("erika@limail.test", "Rezepte").messages) == 5 and inbox.messages == []
    assert len(store.list([(account, "Rezepte")])) == 5   # an own mailbox is synced like the standard ones


def test_expand_keeps_own_copy_in_this_mailbox(server):
    """Card 060c36a4: a mail sent to oneself is in Inbox and Sent with one Message-ID – acting on the inbox row takes the
    inbox copy (it was missed, a mail stayed behind in „Rezepte“)."""
    store, back, model, account = setup_app(server)
    h = Header(uid=7, message_id="<selbst@x>", sender="Erika", sender_address="erika@limail.test", to=["erika@limail.test"],
               subject="Push-Messung", date=2, seen=True, flagged=False, answered=False, size=1, thread="<selbst@x>")
    store.put_headers(account, "Sent", [replace(h, uid=3, date=1)])
    store.put_headers(account, "INBOX", [h, replace(h, uid=8, message_id="<antwort@x>", date=3)])
    row = next(m for m in store.list([(account, "INBOX")]) if m.header.uid == 8)   # the conversation's row: the newest
    assert sorted((m.mailbox, m.header.uid) for m in model.expand([row])) == [("INBOX", 7), ("INBOX", 8)]


def test_known_mails_take_the_server_date(server):
    """Card 152271eb: rows stored before the switch to INTERNALDATE held the Date header's time – the next sync gives
    them the server's date, so „90“ (arrived a second later) no longer stands under „89“."""
    store, back, model, account = setup_app(server)
    h = Header(uid=264, message_id="<h90@x>", sender="Hundert", sender_address="h@x", to=[], subject="Hundert (90/100)", date=32,
               seen=True, flagged=False, answered=False, size=1)
    store.put_headers(account, "INBOX", [h, replace(h, uid=267, message_id="<h89@x>", subject="Hundert (89/100)", date=32)])
    store.put_headers(account, "INBOX", [replace(h, date=33)])
    assert [m.header.subject for m in store.list([(account, "INBOX")])] == ["Hundert (90/100)", "Hundert (89/100)"]


def test_forward_header_has_the_date():
    """Card bf1c20d0: like Apple the forward header says Von / Betreff / Datum / An."""
    from datetime import datetime
    when = int(datetime(2026, 10, 7, 11, 22).timestamp() * 1000)
    h = Header(uid=1, message_id="<f@x>", sender="Erna Beispiel", sender_address="erna@limail.test", to=["erika@limail.test"],
               subject="Bild und PDF (Test)", date=when, seen=True, flagged=False, answered=False, size=1)
    assert "Von: Erna Beispiel <erna@limail.test>\nBetreff: Bild und PDF (Test)\nDatum: 07.10.2026 um 11:22\nAn: erika@limail.test" \
        in draft.forward(1, h, "Hier ein Testbild.").text


def test_event_spans():
    """Card 2217fdc9: „zwischen 10 und 14 Uhr“ is 10:00–14:00, not 14:00 plus one hour (twin of HandoverTest.spans)."""
    from datetime import datetime
    from limail import handover
    now = datetime(2026, 10, 6, 15, 0)

    def span(text):
        start, _all_day = handover.find_when(text, now)
        return start, handover.find_end(text, start)
    assert span("Zustellung heute zwischen 10 und 14 Uhr") == (datetime(2026, 10, 6, 10), datetime(2026, 10, 6, 14))
    assert span("morgen von 10 bis 14 Uhr") == (datetime(2026, 10, 7, 10), datetime(2026, 10, 7, 14))
    assert span("Morgen 10–14 Uhr") == (datetime(2026, 10, 7, 10), datetime(2026, 10, 7, 14))
    assert span("morgen 9:30-11 Uhr") == (datetime(2026, 10, 7, 9, 30), datetime(2026, 10, 7, 11))
    assert span("Freitag von 10 bis 2 Uhr") == (datetime(2026, 10, 9, 10), datetime(2026, 10, 9, 14))
    assert span("Samstag ab 18 Uhr") == (datetime(2026, 10, 10, 18), None)
    assert "DTEND:20261006T140000" in handover.ics("Paket", "x", datetime(2026, 10, 6, 10), False, end=datetime(2026, 10, 6, 14))


def test_privacy_switch(server):
    """Card 49e45530: „Entfernte Inhalte blockieren“ is on from the start; off, every mail may load its pictures."""
    store, back, model, account = setup_app(server)
    h = Header(uid=1, message_id="<r@x>", sender="Laden", sender_address="laden@x", to=[], subject="Bilder", date=1, seen=True,
               flagged=False, answered=False, size=1)
    store.put_headers(account, "INBOX", [h])
    mail = store.list([(account, "INBOX")])[0]
    assert model.block_remote() and not model.remote_allowed(mail)
    model.set_bool("entfernte_blockieren", False)
    assert not model.block_remote() and model.remote_allowed(mail)


def test_docx_reader():
    """Card 48c46926: Word read by LiMail itself – structure kept, pictures inside only, never the network, never a macro;
    hostile files (DOCTYPE/entities, not a ZIP, ZIP bomb) are refused calmly."""
    import io
    import zipfile
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
    import testmaterial
    from limail.mail import docx
    html = docx.to_html(testmaterial.docx())
    for part in ("<h1>Einladung zum Herbstfest</h1>", "<b>Samstag, 17. Oktober</b>", "<i>erfundene Testdatei</i>", "<u>bitte nicht antworten</u>",
                 "<ul>", "<ol>", "<li>Tombola</li>", "<table>", "<td><p>15:00</p></td>", 'src="data:image/png;base64,'):
        assert part in html, part
    assert "tracker.example" not in html and "MAKRO" not in html
    assert "default-src 'none'" in docx.page(html, "Hinweis")

    def zipped(name, data):
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr(name, data)
        return buf.getvalue()
    for bad in (b"kein zip", zipped("word/document.xml", '<!DOCTYPE x [<!ENTITY a "aaaa">]><x>&a;</x>'),
                zipped("word/document.xml", "<" + "a" * (docx.MAX_XML + 10) + "/>"), zipped("andere.xml", "<x/>")):
        try:
            docx.to_html(bad)
            raise AssertionError("angenommen")
        except docx.NotReadable:
            pass


def test_watched_conversation_notifies(server):
    """Card 8224053e: „Benachrichtige mich“ – with „nur VIPs“ a reply in a watched conversation still notifies; watching
    ends a mute and the other way round."""
    store, back, model, account = setup_app(server)
    h = Header(uid=1, message_id="<w@x>", sender="Bernd", sender_address="bernd@x", to=[], subject="Grillfest", date=1, seen=False,
               flagged=False, answered=False, size=1, thread="<w@x>")
    store.put_headers(account, "INBOX", [h])
    mail = store.list([(account, "INBOX")])[0]
    store.set_setting("mitteilungen_vip", "1")
    assert model.notifiable([mail]) == []
    model.toggle_mute(mail)
    model.toggle_watch(mail)
    assert model.is_watched(mail) and not model.is_muted(mail)
    assert [m.header.uid for m in model.notifiable([mail])] == [1]
    model.toggle_mute(mail)
    assert model.is_muted(mail) and not model.is_watched(mail) and model.notifiable([mail]) == []


def test_load_older_mails(server):
    """Card c26feba4: the sync keeps the newest 200; scrolling to the end brings the next ones – here the last 50 – and
    then the mailbox counts as complete."""
    inbox = server.world.box("erika@limail.test")
    for i in range(250):
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Nr. {i:03d}", date=f"Wed, 1 Jan 2025 00:{i // 60:02d}:{i % 60:02d} +0000"))
    store, back, model, account = setup_app(server)
    back.sync()
    assert len(store.list([(account, "INBOX")], limit=10 ** 9)) == 200
    source = next(s for s in [model_module.Source("Eingang", ((account, "INBOX"),))])
    assert model.can_load_older(source)
    model.load_older(source)
    subjects = {m.header.subject for m in store.list([(account, "INBOX")], limit=10 ** 9)}
    assert len(subjects) == 250 and "Nr. 000" in subjects
    assert not model.can_load_older(source)
    back.sync()   # the next sync leaves the older ones alone
    assert len(store.list([(account, "INBOX")], limit=10 ** 9)) == 250


def test_archive_creates_archive_like_apple(server):
    """Michelle 07.10. (card 8d6cb793): a server without an archive mailbox – Archivieren is offered anyway and creates one."""
    server.world.accounts["erika@limail.test"].boxes.pop("Archive", None)
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Erledigt"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    assert model.can_archive(m)
    model.archive([m])
    assert len(server.world.box("erika@limail.test", "Archive").messages) == 1
    assert server.world.box("erika@limail.test").messages == []
    assert [x.header.subject for x in store.list([(account, "Archive")])] == ["Erledigt"]
    # „Archivieren statt löschen“: the Papierkorb button archives for this account.
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Auch erledigt"))
    back.sync()
    model.set_discards_to_archive(account, True)
    model.trash(store.list([(account, "INBOX")]))
    assert len(server.world.box("erika@limail.test", "Archive").messages) == 2 and server.world.box("erika@limail.test", "Trash").messages == []


def test_important_conversation_shown_once(server):
    """Michelle 07.10. (card 0e0e5931): an answer to an unread wichtig mail – the conversation stays one row, under Wichtig."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Frist für Ihre Unterlagen", "Bitte bis Freitag.",
                   message_id="<frist@limail.test>"))
    store, back, model, account = setup_app(server)
    back.sync()
    source = model_module.Source("Eingang", ((account, "INBOX"),))
    assert [(m.header.subject, k) for m, _n, k in model.rows(source)] == [("Frist für Ihre Unterlagen", "important")]
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Re: Frist für Ihre Unterlagen", "Ich auch?",
                   extra="In-Reply-To: <frist@limail.test>\nReferences: <frist@limail.test>"))
    back.sync()
    rows = model.rows(source)
    assert len(rows) == 1 and rows[0][2] == "important" and rows[0][1] == 2, [(m.header.subject, n, k) for m, n, k in rows]


def test_conversation_settings(server):
    """Card e12171df: „Neueste E-Mail oben“ (the Mac: on) turns the conversation round; „Gelesene E-Mails reduzieren“
    (Apple: on) is a switch of its own – the same keys as on the phone."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Wanderung", "Wer kommt mit?",
                   message_id="<wandern@limail.test>", date="Wed, 1 Jan 2025 08:00:00 +0000"))
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Re: Wanderung", "Ich!", date="Wed, 1 Jan 2025 09:00:00 +0000",
                   extra="In-Reply-To: <wandern@limail.test>\nReferences: <wandern@limail.test>"))
    store, back, model, account = setup_app(server)
    back.sync()
    answer = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Re: Wanderung")
    assert model.newest_on_top() and model.collapse_read()
    assert [m.header.subject for m in model.conversation(answer)] == ["Re: Wanderung", "Wanderung"]
    model.set_bool("neueste_oben", False)
    assert [m.header.subject for m in model.conversation(answer)] == ["Wanderung", "Re: Wanderung"]
    model.set_bool("gelesene_reduzieren", False)
    assert not model.collapse_read() and store.setting("gelesene_reduzieren") == "0"


def test_conversation_with_cut_references(server):
    """Michelle 08.10. (card d863895f): a 20-mail chain whose References keep only the last ten IDs fell apart after the
    11th mail – now any known reference counts, and conversations that began apart join (answer before its mail too)."""
    inbox = server.world.box("erika@limail.test")
    ids = [f"<kette{i}@limail.test>" for i in range(20)]
    for i in range(20):
        extra = "" if i == 0 else f"In-Reply-To: {ids[i - 1]}\nReferences: {' '.join(ids[:i][-10:])}"
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Kette" if i == 0 else "Re: Kette", f"Beitrag {i + 1}",
                       message_id=ids[i], date=f"Wed, 1 Jan 2025 08:{i:02d}:00 +0000", extra=extra))
    # Elsewhere an answer comes before the mail it answers (sent later into the box).
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Re: Frage", "Antwort zuerst", date="Wed, 1 Jan 2025 10:00:00 +0000",
                   extra="In-Reply-To: <frage-mitte@limail.test>\nReferences: <frage-mitte@limail.test>"))
    store, back, model, account = setup_app(server)
    back.sync()
    inbox.add(mail("Karl <karl@limail.test>", "erika@limail.test", "Re: Frage", "Die Frage selbst", message_id="<frage-mitte@limail.test>",
                   date="Wed, 1 Jan 2025 09:00:00 +0000", extra="In-Reply-To: <frage-anfang@limail.test>\nReferences: <frage-anfang@limail.test>"))
    back.sync()
    source = model_module.Source("Eingang", ((account, "INBOX"),))
    rows = {m.header.subject: n for m, n, _k in model.rows(source)}
    assert rows == {"Re: Kette": 20, "Re: Frage": 2}, rows


def test_demo_attachments_are_real_files(server):
    """Card ea59b5d4 (Richard 08.10.): the demo's see.png and Rechnung-2026-09.pdf were broken, so no preview showed."""
    import shutil
    import subprocess
    import tempfile
    import demo_data
    from gi.repository import Gdk, GLib
    texture = Gdk.Texture.new_from_bytes(GLib.Bytes.new(demo_data.PNG))
    assert (texture.get_width(), texture.get_height()) == (96, 64)
    if shutil.which("pdftoppm"):
        folder = Path(tempfile.mkdtemp())
        (folder / "r.pdf").write_bytes(demo_data.PDF)
        subprocess.run(["pdftoppm", "-png", "-r", "20", str(folder / "r.pdf"), str(folder / "s")], check=True,
                       capture_output=True)
        assert list(folder.glob("s*.png")), "pdftoppm drew no page"
        shutil.rmtree(folder)


def test_attachment_copies_go_after_use(server):
    """Michelle 08.10. (card 303374c9): plain copies of attachments only as long as needed – the preview's goes when it
    closes, one handed to another app when LiMail is in front again; at start everything left, folders too."""
    import tempfile
    os.environ["XDG_RUNTIME_DIR"] = tempfile.mkdtemp()
    from limail import reader
    def copy(name):
        folder = Path(tempfile.mkdtemp(dir=reader.private_dir()))
        (folder / name).write_bytes(b"%PDF-1.4 erfunden")
        return folder / name
    shown = copy("rechnung.pdf")
    reader.release(shown)
    assert not shown.parent.exists()
    given = copy("foto.jpg")
    reader.hand_out(given)
    reader.release(given)            # the preview closes, but another app has it: stays …
    assert given.exists()
    reader.handed_back()             # Richard 08.10.: the window is active again right after "Open with" chose an
    assert given.exists()            # app, before that app read the file – a fresh copy stays …
    real_now = reader._now
    reader._now = lambda: real_now() + reader.GRACE_SECONDS
    try:
        reader.handed_back()         # … LiMail in front again later: now it goes
    finally:
        reader._now = real_now
    assert not given.parent.exists()
    left = copy("alt.txt")
    reader.clear_private_dir()       # at start: folders too (only files went before)
    assert not left.parent.exists() and list(reader.private_dir().iterdir()) == []
    outside = Path(tempfile.mkdtemp()) / "fremd.txt"
    outside.write_text("bleibt")
    reader.release(outside)          # nothing outside LiMail's own folder is touched
    assert outside.exists()


def test_read_important_mail_keeps_its_place(server):
    """Card 84671f71 (Michelle 08.10., like Apple Mail): a Wichtig mail that is read stays at the top until the mailbox is
    left or the user fetches anew – before, it jumped away at once (and Alt+↓ seemed to skip a row)."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Frist für Ihre Unterlagen", "Bitte bis Freitag."))
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Kuchen", "Am Sonntag?"))
    store, back, model, account = setup_app(server)
    back.sync()
    source = model_module.Source("Eingang", ((account, "INBOX"),), key="eingang")
    kinds = lambda: [(m.header.subject, k) for m, _n, k in model.rows(source)]
    assert kinds()[0] == ("Frist für Ihre Unterlagen", "important")
    frist = next(m for m in store.list([(account, "INBOX")]) if m.header.subject.startswith("Frist"))
    store.set_seen(account, "INBOX", frist.header.uid, True)
    assert kinds()[0] == ("Frist für Ihre Unterlagen", "important")      # read – still in its place
    model.rows(model_module.Source("Gesendet", ((account, "Sent"),), key="gesendet"))   # another mailbox …
    assert ("Frist für Ihre Unterlagen", "important") not in kinds()      # … and back: now it is an ordinary row
    store.set_seen(account, "INBOX", frist.header.uid, False)
    assert kinds()[0][1] == "important"
    store.set_seen(account, "INBOX", frist.header.uid, True)
    model.forget_kept_important()                                         # the user fetches anew
    assert ("Frist für Ihre Unterlagen", "important") not in kinds()


def test_suche_und_oder_nicht_kopfzeilen_datum(server):
    """Card f9219d89, Apple „Suchen von E-Mails“: UND/ODER/NICHT (auch „-wort“), „von:“/„an:“/„betreff:“, Wörter in
    Anführungszeichen als Ganzes, Datumsbereich „TT.MM.JJ bis TT.MM.JJ“; ohne all das sucht der Index wie bisher."""
    from datetime import datetime
    from limail.mail.client import Mailbox
    store, back, model, account = setup_app(server)
    store.set_mailboxes(account, [Mailbox("INBOX", INBOX, 0, 0)])
    day = lambda d, m: int(datetime(2023, m, d).timestamp() * 1000)
    rows = [("Anne Riemann", "anne@x", ["user@x"], "Yosemite und Yellowstone", day(5, 4)),
            ("Anne Riemann", "anne@x", ["user@x"], "Yosemite Yellowstone Teton", day(6, 4)),
            ("Bernd Beispiel", "bernd@x", ["anne@x"], "Yosemite Fotos", day(1, 5)),
            ("Carla Probe", "carla@x", ["user@x"], "Herbst fest im Verein", day(20, 4))]
    store.put_headers(account, "INBOX", [Header(uid=i + 1, message_id=f"<s{i}@x>", sender=n, sender_address=a, to=t, subject=sub,
                                                date=d, seen=True, flagged=False, answered=False, size=1)
                                         for i, (n, a, t, sub, d) in enumerate(rows)])

    def found(text):
        model.search = model_module.Search(text=text)
        return sorted(m.header.subject for m in model.results(model.search))
    assert found("yosemite UND yellowstone NICHT teton") == ["Yosemite und Yellowstone"]
    assert found("yosemite yellowstone -teton") == ["Yosemite und Yellowstone"]
    assert found("teton ODER fotos") == ["Yosemite Fotos", "Yosemite Yellowstone Teton"]
    assert found("von: „Anne Riemann“ NICHT teton") == ["Yosemite und Yellowstone"]
    assert found("an: anne") == ["Yosemite Fotos"]
    assert found('betreff:"herbst fest"') == ["Herbst fest im Verein"]
    assert found("02.04.23 bis 19.04.23") == ["Yosemite Yellowstone Teton", "Yosemite und Yellowstone"]
    assert found("yosemite 02.04.23 bis 19.04.23 NICHT teton") == ["Yosemite und Yellowstone"]
    assert found("yosemite") == ["Yosemite Fotos", "Yosemite Yellowstone Teton", "Yosemite und Yellowstone"]   # wie bisher
    model.search = model_module.Search(text="yosemite NICHT teton")
    assert model.search_words() == ["yosemite"]   # hervorgehoben wird nur Gesuchtes, nicht Operatoren und Verneintes


def test_filter_ungelesen_behaelt_die_geoeffnete(server):
    """Fehler fb4d3996 (Olaf): im Filter „Ungelesen“ blieb eine geöffnete Mail nicht stehen. Wie am Mac bleibt sie, bis eine
    andere geöffnet wird oder Filter bzw. Postfach wechseln."""
    from limail.mail.client import Mailbox
    store, back, model, account = setup_app(server)
    store.set_mailboxes(account, [Mailbox("INBOX", INBOX, 0, 0), Mailbox("Ablage", "OTHER", 0, 0)])
    store.set_setting("konversationen", "0")
    store.put_headers(account, "INBOX", [Header(uid=i, message_id=f"<u{i}@x>", sender=f"S{i}", sender_address=f"s{i}@x", to=[],
                                                subject=f"Neu {i}", date=i, seen=False, flagged=False, answered=False, size=1)
                                         for i in (1, 2)])
    inbox = model_module.Source("Eingang", ((account, "INBOX"),), key="eingang")
    other = model_module.Source("Ablage", ((account, "Ablage"),), key="ablage")
    subjects = lambda: [m.header.subject for m, _n, kind in model.rows(inbox) if kind == "mail"]
    model.toggle_filter()
    assert subjects() == ["Neu 2", "Neu 1"]
    first = store.list([(account, "INBOX")])[0]
    model.mark_read_on_open(first)
    assert subjects() == ["Neu 2", "Neu 1"]                 # gelesen, aber offen: bleibt
    second = next(m for m in store.list([(account, "INBOX")]) if m.key != first.key)
    model.mark_read_on_open(second)
    assert subjects() == [second.header.subject]            # die nächste geöffnet: die erste geht
    model.rows(other)
    assert subjects() == []                                 # Postfach gewechselt: auch die zweite geht


def test_alle_gelesen_regeln_anwenden_duplizieren(server):
    """Card f9219d89, Mac: „Alle als gelesen markieren“ im Postfach (auch am Server), „Regeln anwenden“ auf vorhandene
    E-Mails, Regel „Duplizieren“ (Kopie direkt darunter)."""
    inbox = server.world.box("erika@limail.test")
    server.world.accounts["erika@limail.test"].boxes["Verein"] = fakeserver.Box("Verein")
    for subject in ("Mitgliederversammlung", "Kuchenliste", "Rechnung"):
        inbox.add(mail("Verein <verein@limail.test>" if subject != "Rechnung" else "Laden <laden@limail.test>", "erika@limail.test", subject))
    store, back, model, account = setup_app(server)
    back.sync()
    model.mark_all_read([(account, "INBOX")])
    assert store.unread(account, "INBOX") == 0
    assert all("\\Seen" in m.flags for m in inbox.messages)
    rule = rules.Rule.new("Verein")
    rule.conditions = [rules.Condition("FROM", "CONTAINS", "verein@")]
    rule.actions = [rules.Action("MOVE", "Verein")]
    model.save_rule(rule)
    model.apply_rules(store.list([(account, "INBOX")]))
    verein = server.world.box("erika@limail.test", "Verein")
    assert sorted(b"Kuchenliste" in m.raw or b"Mitglieder" in m.raw for m in verein.messages) == [True, True]
    assert len(inbox.messages) == 1
    copy = model.duplicate_rule(rule)
    assert [r.name for r in model.rules()] == ["Verein", "Verein Kopie"] and copy.id != rule.id
    assert model.rules()[1].actions[0].value == "Verein"


def test_umleiten(server):
    """Card f9219d89, Mac „Umleiten“: die E-Mail geht unverändert weiter, der Absender bleibt; Resent-Zeilen davor."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Carla <carla@limail.test>", "erika@limail.test", "Einladung", text="Bitte weitergeben"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    assert back.redirect(m, "nichts") == "Bitte gib mindestens eine E-Mail-Adresse ein."
    assert back.redirect(m, "Bernd B. <bernd@limail.test>") is None
    sender, rcpts, data = server.sent[-1]
    assert sender == "erika@limail.test" and rcpts == ["bernd@limail.test"]
    assert data.startswith(b"Resent-From: Erika Beispiel <erika@limail.test>\r\nResent-To: bernd@limail.test")
    assert b"From: Carla <carla@limail.test>" in data and b"Bitte weitergeben" in data


def test_stumm_wegraeumen_und_suchumfang(server):
    """Card f9219d89, Mac „Allgemein“: neue E-Mails stumm geschalteter Konversationen gehen ins Archiv; „Alle Postfächer“
    durchsucht Papierkorb und Spam nur auf Wunsch."""
    inbox = server.world.box("erika@limail.test")
    archive = server.world.box("erika@limail.test", "Archive")
    trash = server.world.box("erika@limail.test", "Trash")
    inbox.add(mail("Verein <verein@limail.test>", "erika@limail.test", "Grillfest", message_id="<grill@x>"))
    trash.add(mail("Laden <laden@limail.test>", "erika@limail.test", "Grillkohle Angebot"))
    store, back, model, account = setup_app(server)
    back.sync({account: ["Trash"]})
    first = store.list([(account, "INBOX")])[0]
    model.toggle_mute(first)
    store.set_setting("stumm_wegraeumen", "1")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Re: Grillfest", extra="In-Reply-To: <grill@x>\nReferences: <grill@x>"))
    back.sync()
    assert [b"Re: Grillfest" in m.raw for m in archive.messages] == [True] and len(inbox.messages) == 1
    model.search = model_module.Search(text="grillkohle")
    assert model.results(model.search) == []
    store.set_setting("suche_papierkorb", "1")
    assert [m.header.subject for m in model.results(model.search)] == ["Grillkohle Angebot"]


def test_postfach_exportieren_und_importieren(server):
    """Card f9219d89, Mac „Postfach exportieren“ / „Postfächer importieren“: mbox mit allen E-Mails vom Server, ältere zuerst;
    der Import legt „Import – <Datei>“ an und behält das Datum jeder E-Mail."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Eins", text="From the start\nHallo"))
    inbox.add(mail("Carla <carla@limail.test>", "erika@limail.test", "Zwei", date="Tue, 03 Mar 2020 10:00:00 +0100"))
    store, back, model, account = setup_app(server)
    back.sync()
    folder = tempfile.mkdtemp()
    path = os.path.join(folder, "Eingang.mbox")
    count, problem = back.export_mbox(account, "INBOX", path)
    assert (count, problem) == (2, None)
    data = open(path, "rb").read()
    assert data.startswith(b"From ") and data.count(b"\nFrom ") == 1 and b">From the start" in data   # mboxrd-Maskierung
    count, problem = back.import_mbox(account, path, "Import – Eingang")
    assert (count, problem) == (2, None)
    imported = server.world.box("erika@limail.test", "Import &IBM- Eingang")   # IMAP-UTF-7 auf dem Draht
    assert len(imported.messages) == 2 and b"From the start" in imported.messages[0].raw
    assert time.gmtime(imported.messages[1].internal).tm_year == 2020


def test_umleiten_verraet_keine_blindkopie(server):
    """Michelle 25.10.: eine eigene gesendete E-Mail trägt in „Gesendet“ eine Bcc-Zeile – beim Umleiten (und überhaupt bei
    send_raw) darf sie nie über die Leitung, auch nicht gefaltet."""
    from limail.mail.client import without_bcc
    raw = (b"From: Erika <erika@limail.test>\r\nTo: carla@limail.test\r\nBcc: geheim@limail.test,\r\n noch.geheimer@limail.test\r\n"
           b"Resent-Bcc: auch@limail.test\r\nBCC : alt@limail.test\r\nSubject: Treffen\r\n\r\nBcc: im Text bleibt\r\n")
    assert without_bcc(raw) == (b"From: Erika <erika@limail.test>\r\nTo: carla@limail.test\r\nSubject: Treffen\r\n\r\n"
                                b"Bcc: im Text bleibt\r\n")
    sent = server.world.box("erika@limail.test", "Sent")
    sent.add(mail("Erika <erika@limail.test>", "carla@limail.test", "Treffen", extra="Bcc: geheim@limail.test"))
    store, back, model, account = setup_app(server)
    back.sync({account: ["Sent"]})
    m = store.list([(account, "Sent")])[0]
    assert back.redirect(m, "bernd@limail.test") is None
    assert b"geheim@limail.test" not in server.sent[-1][2]


def test_rechtschreibung():
    """Card f9219d89, Mac „Rechtschreibung prüfen“: Enchant mit den Wörterbüchern des Systems; Adressen, Links und
    Abkürzungen in Großbuchstaben bleiben ungeprüft. Ohne Enchant/Wörterbuch prüft LiMail einfach nicht."""
    from limail import spelling
    checker = spelling.Checker("de")
    if not checker.available:
        return
    text = "Liebe Erika, ein Tset mit www.beispiel.de, erika@beispiel.de und der GmbH."
    assert [text[a:b] for a, b in spelling.mistakes(checker, text)] == ["Tset"]
    assert "Test" in checker.suggest("Tset")


def test_darstellung_gelesen_verhalten_und_zugehoerige(server):
    """Card f9219d89, Mac „Darstellung“: „Verhalten beim Markieren als gelesen“ (Standard/Alle/Nie) und „Zugehörige
    E-Mails einbeziehen“ (aus = nur die Konversation in diesem Postfach)."""
    inbox = server.world.box("erika@limail.test")
    sent = server.world.box("erika@limail.test", "Sent")
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Ausflug", message_id="<a1@x>"))
    sent.add(mail("Erika <erika@limail.test>", "bernd@limail.test", "Re: Ausflug", message_id="<a2@x>", extra="In-Reply-To: <a1@x>\nReferences: <a1@x>"))
    inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Re: Ausflug", message_id="<a3@x>",
                   extra="In-Reply-To: <a2@x>\nReferences: <a1@x> <a2@x>"))
    store, back, model, account = setup_app(server)
    back.sync({account: ["Sent"]})
    store._exec("UPDATE mails SET gelesen = 0")
    newest = max(store.list([(account, "INBOX")]), key=lambda m: m.header.date)
    assert len(model.conversation(newest)) == 3
    store.set_setting("zugehoerige", "0")
    assert {m.mailbox for m in model.conversation(newest)} == {"INBOX"}
    store.set_setting("zugehoerige", "1")
    store.set_setting("gelesen_verhalten", "nie")
    model.mark_read_on_open(newest)
    assert store.unread(account, "INBOX") == 2
    store.set_setting("gelesen_verhalten", "alle")
    model.mark_read_on_open(newest)
    assert store.unread(account, "INBOX") == 0 and store.unread(account, "Sent") == 0


def test_sortieren_nach(server):
    """Card f9219d89, Mac „Darstellung › Sortieren nach“: Spalte und Richtung, gleiche Werte bleiben neueste zuerst."""
    from limail.mail.client import Mailbox
    store, back, model, account = setup_app(server)
    store.set_mailboxes(account, [Mailbox("INBOX", INBOX, 0, 0)])
    store.set_setting("konversationen", "0")
    rows = [("Carla", "Re: Apfel", 300, True, False), ("Anne", "Birne", 100, False, True), ("Bernd", "Zitrone", 200, True, True)]
    store.put_headers(account, "INBOX", [Header(uid=i + 1, message_id=f"<o{i}@x>", sender=n, sender_address=f"{n.lower()}@x", to=[],
                                                subject=sub, date=1000 * (i + 1), seen=seen, flagged=flag, answered=False, size=size)
                                         for i, (n, sub, size, seen, flag) in enumerate(rows)])
    source = model_module.Source("Eingang", ((account, "INBOX"),), key="eingang")
    names = lambda: [m.header.sender for m, _n, kind in model.rows(source) if kind == "mail"]
    assert names() == ["Bernd", "Anne", "Carla"]          # ab Werk: Datum, neueste oben
    model.set_sort("von", ascending=True)
    assert names() == ["Anne", "Bernd", "Carla"]
    model.set_sort("betreff")                              # „Re:“ zählt nicht
    assert names() == ["Carla", "Anne", "Bernd"]
    model.set_sort("groesse", ascending=False)
    assert names() == ["Carla", "Bernd", "Anne"]
    model.set_sort("ungelesen", ascending=True)
    assert names() == ["Anne", "Bernd", "Carla"]           # die ungelesene zuerst, dann neueste zuerst
    model.set_sort("datum", ascending=True)
    assert names() == ["Carla", "Anne", "Bernd"]


def test_search_on_server_finds_older(server):
    """Card c26feba4: an old mail beyond the newest 200 is not here – „Auf dem Server suchen“ brings it (umlauts too)."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Erna <erna@limail.test>", "erika@limail.test", "Vogelhäuschen", "Der Zebrafink ist zurück.",
                   date="Wed, 1 Jan 2020 08:00:00 +0000"))
    for i in range(210):
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Nr. {i}", date=f"Wed, 1 Jan 2025 00:{i // 60:02d}:{i % 60:02d} +0000"))
    store, back, model, account = setup_app(server)
    back.sync()
    assert not store.search("Zebrafink")
    model.search.text = "zebrafink zurück"
    model.search.everywhere = True
    model.search_here = None
    came = []
    model.search_server(came.append)
    assert came == [1]
    assert [m.header.subject for m in model.results(model.search)] == ["Vogelhäuschen"]
    assert store.raw(account, "INBOX", model.results(model.search)[0].header.uid)   # fetched whole – readable offline


def test_same_time_newest_arrival_first(server):
    """Michelle 07.10. (card 152271eb): mails with the same date keep the order they arrived in – newest UID on top."""
    store, back, model, account = setup_app(server)
    h = Header(uid=0, message_id=None, sender="Hundert", sender_address="h@x", to=[], subject="", date=5, seen=True,
               flagged=False, answered=False, size=1)
    store.put_headers(account, "INBOX", [replace(h, uid=u, message_id=f"<{u}@x>", subject=f"Hundert {u}") for u in (95, 98, 96, 97)])
    assert [m.header.uid for m in store.list([(account, "INBOX")])] == [98, 97, 96, 95]


def test_always_bcc_myself(server):
    """Card 2aa72fd5: „Immer Blindkopie an mich“ puts one's own address in Blindkopie – new mails and replies, once."""
    store, back, model, account = setup_app(server)
    assert model.new_draft().bcc == ""
    store.set_setting("blindkopie_an_mich", "1")
    assert model.new_draft().bcc == "erika@limail.test"
    assert model.signed(model.new_draft()).bcc == "erika@limail.test"   # not twice
    # „Kennzeichnung An/Kopie“: „An“ for a direct recipient, „Kopie“ in Cc, nothing when off.
    h = Header(uid=1, message_id="<k@x>", sender="B", sender_address="b@x", to=["Erika@limail.test"], subject="s", date=1,
               seen=True, flagged=False, answered=False, size=1)
    store.put_headers(account, "INBOX", [h, replace(h, uid=2, message_id="<k2@x>", to=["x@y"], cc=["erika@limail.test"])])
    one, two = sorted(store.list([(account, "INBOX")]), key=lambda m: m.header.uid)
    assert model.to_cc_mark(one) is None
    store.set_setting("kennzeichnung_an_kopie", "1")
    assert (model.to_cc_mark(one), model.to_cc_mark(two)) == ("An", "Kopie")
    # „Zitatebene erhöhen“ (on by default): the reply quotes with „>“; off – the original as it is.
    store.set_preview(account, "INBOX", 1, "Hallo Erika")
    one = next(m for m in store.list([(account, "INBOX")]) if m.header.uid == 1)
    assert "> " in model.reply_draft(one, None).text
    store.set_setting("zitatebene", "0")
    assert "> " not in model.reply_draft(one, None).text
    # „Adressen markieren“: with own domains listed, others count as outside; nothing listed – nothing marked.
    assert not model.outside_domains("bernd@fremd.example")
    store.set_setting("adressen_markieren", "limail.test, @firma.de")
    assert model.outside_domains("Bernd <bernd@fremd.example>") and not model.outside_domains("erna@limail.test")
    assert not model.outside_domains("chef@mail.firma.de") and not model.outside_domains("noch ohne at")


def test_ehlo_without_computer_name(server):
    """Card e87da5a5: the SMTP greeting never names this computer (servers write it into every mail's Received line)."""
    import socket
    store, back, model, account = setup_app(server)
    model.store.set_setting("senden_widerrufen", "0")
    assert model.send("e1", draft.Draft(account, to="bernd@limail.test", subject="Gruß", text="x")) is None
    names = getattr(server.smtp, "ehlo_names", [])
    assert names and all(n == "[127.0.0.1]" for n in names), names
    assert socket.gethostname() not in " ".join(names)


def test_list_in_arrival_order_like_apple(server):
    """Michelle 07.10. (card 152271eb): the list follows when the server received a mail (INTERNALDATE), like Apple Mail –
    not a sender's Date header (a wrong clock, a slow queue)."""
    inbox = server.world.box("erika@limail.test")
    early = inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Früh angekommen", date="Mon, 1 Jan 2035 08:00:00 +0000"))
    late = inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Später angekommen", date="Mon, 1 Jan 2001 08:00:00 +0000"))
    early.internal, late.internal = time.time() - 60, time.time()   # arrival against the Date headers
    store, back, model, account = setup_app(server)
    back.sync()
    assert [m.header.subject for m in store.list([(account, "INBOX")])] == ["Später angekommen", "Früh angekommen"]


def test_offline_actions_replayed(server):
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Weg damit"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email))
    model.trash([m])
    assert store.list([(account, "INBOX")]) == [] and len(store.pending(account)) == 1
    # Card 0817df06: in the trash at once (a stand-in, readable offline); back again offline the pending move is undone.
    stand_in = store.list([(account, "Trash")])[0]
    assert stand_in.header.uid < 0 and back.body(stand_in).text   # read from its kept text, no server asked
    model.move_to([stand_in], "INBOX")
    assert store.pending(account) == [] and store.list([(account, "Trash")]) == []
    assert [x.header.uid for x in store.list([(account, "INBOX")])] == [m.header.uid]
    model.trash(store.list([(account, "INBOX")]))
    store.update_account(account, imap=a.imap)
    back.sync()
    assert server.world.box("erika@limail.test").messages == [] and len(server.world.box("erika@limail.test", "Trash").messages) == 1
    assert store.pending(account) == []
    trashed = store.list([(account, "Trash")])
    assert len(trashed) == 1 and trashed[0].header.uid > 0 and store.list([(account, "INBOX")]) == []


def test_undo_move_archive_and_trash(server):
    """Card 2b1e434b (Richard, Michelle 07.10.): Strg+Z after archiving brought nothing back – like ⌘Z on the Mac the last
    move is undone, on the server too; several mails of one action come back together."""
    box = lambda name="INBOX": server.world.box("erika@limail.test", name)
    for n in range(2):
        box().add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Kuchen {n}"))
    box().add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Re: Kuchen 0", extra="In-Reply-To: <x@y>"))
    store, back, model, account = setup_app(server)
    back.sync()
    assert model.undo_title() is None and model.undo_move() is False   # nothing done yet
    first = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Kuchen 0")
    model.archive([first])
    assert len(box("Archive").messages) == 1 and model.undo_title() == "Archiviert"
    assert model.undo_move() is True
    assert box("Archive").messages == [] and len(box().messages) == 3
    back_home = [m for m in store.list([(account, "INBOX")]) if m.header.subject == "Kuchen 0"]
    assert len(back_home) == 1 and back_home[0].header.uid != first.header.uid   # at once in the list, with its new UID
    assert model.undo_move() is False   # undone once, like Apple
    two = [m for m in store.list([(account, "INBOX")]) if m.header.subject.startswith("Kuchen")]
    model.trash(two)
    assert len(box("Trash").messages) == 2 and model.undo_title() == "2 E-Mails in den Papierkorb gelegt"
    model.undo_move()
    assert box("Trash").messages == [] and len(store.list([(account, "INBOX")])) == 3
    assert {m.header.subject for m in store.list([(account, "INBOX")])} == {"Kuchen 0", "Kuchen 1", "Re: Kuchen 0"}


def test_move_list_in_sidebar_order(server):
    """Richard 07.10. (card 2b1e434b): without history the Bewegen list went by the server's names (Archive, Drafts, Junk …)
    – like Apple it follows the sidebar: Eingang, Entwürfe, Gesendet, Werbung, Papierkorb, Archiv, then own mailboxes."""
    store, back, model, account = setup_app(server)
    from limail.mail.client import Mailbox as Box_
    store.set_mailboxes(account, [Box_(n, r, 0, 0) for n, r in (("Archive", "ARCHIVE"), ("Drafts", "DRAFTS"), ("Junk", "JUNK"),
                                                                 ("Sent", "SENT"), ("Trash", "TRASH"), ("INBOX", "INBOX"),
                                                                 ("Rezepte", "OTHER"))])
    h = Header(uid=1, message_id="<r@x>", sender="Bernd", sender_address="bernd@limail.test", to=[], subject="Kuchen", date=0,
               seen=True, flagged=False, answered=False, size=1)
    store.put_headers(account, "Rezepte", [h])
    m = store.list([(account, "Rezepte")])[0]
    assert [b.name for b in model.move_targets(m)] == ["INBOX", "Drafts", "Sent", "Junk", "Trash", "Archive"]
    model.remember_target("Trash")
    assert [b.name for b in model.move_targets(m)][:2] == ["Trash", "INBOX"]   # used last stays on top


def test_undo_move_when_search_lags(server):
    """Michelle 08.10. (card 2b1e434b, Stalwart): „Widerrufen“ 1 s after deleting said „nicht mehr dort“ – the server's search
    index did not have the moved mail yet. The new UID comes from the server's COPYUID answer instead."""
    server.world.search_lags = True
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Entity-Test 2"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    model.trash([m])
    assert len(server.world.box("erika@limail.test", "Trash").messages) == 1
    model.undo_move()
    assert model.problem is None, model.problem
    assert server.world.box("erika@limail.test", "Trash").messages == []
    assert [x.header.subject for x in store.list([(account, "INBOX")])] == ["Entity-Test 2"]


def test_undo_move_while_offline(server):
    """Card 2b1e434b: moved without a connection – undoing simply takes the waiting move back, nothing goes to the server."""
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Doch behalten"))
    store, back, model, account = setup_app(server)
    back.sync()
    m = store.list([(account, "INBOX")])[0]
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email))
    model.trash([m])
    assert len(store.pending(account)) == 1 and store.list([(account, "Trash")])
    model.undo_move()
    assert store.pending(account) == [] and store.list([(account, "Trash")]) == []
    assert [x.header.uid for x in store.list([(account, "INBOX")])] == [m.header.uid]


def test_offline_actions_replayed_with_one_login(server):
    for n in range(3):
        server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Weg {n}"))
    store, back, model, account = setup_app(server)
    back.sync()
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email))
    model.trash(store.list([(account, "INBOX")]))
    assert len(store.pending(account)) == 3
    store.update_account(account, imap=a.imap)
    logins = server.world.logins
    back._replay(store.account(account))
    assert server.world.logins - logins == 1   # one sign-in for all three, not one per action (07.10.)
    assert store.pending(account) == [] and len(server.world.box("erika@limail.test", "Trash").messages) == 3


def test_replay_and_sync_share_one_login(server):
    for n in range(2):
        server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Weg {n}"))
    store, back, model, account = setup_app(server)
    back.sync()
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email))
    model.trash(store.list([(account, "INBOX")]))
    store.update_account(account, imap=a.imap)
    logins = server.world.logins
    assert back.sync() is None
    assert server.world.logins - logins == 1   # replay and sync on one connection, not one each (card e6cda92e)
    assert store.pending(account) == [] and len(server.world.box("erika@limail.test", "Trash").messages) == 2


def test_offline_actions_kept_on_wrong_password(server):
    # Card e6cda92e: a wrong password used to fail each action alone – not "later", so each was dropped as done.
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Bleibt"))
    store, back, model, account = setup_app(server)
    back.sync()
    a = store.account(account)
    store.update_account(account, imap=Server("127.0.0.1", 1, PLAIN, a.email))
    model.trash(store.list([(account, "INBOX")]))
    store.update_account(account, imap=a.imap)
    back.vault.set_password(account, "falsch")
    with pytest.raises(LoginFailed):
        back._replay(store.account(account))
    assert len(store.pending(account)) == 1 and len(server.world.box("erika@limail.test").messages) == 1


def test_connected_signs_in_once_more_after_a_drop(server):
    store, back, model, account = setup_app(server)
    client = back.client(store.account(account))
    logins = server.world.logins
    with client.connected():
        client.mailboxes()
        client._shared.sock.shutdown(socket.SHUT_RDWR)   # the line drops mid-sync
        with pytest.raises(Exception):
            client.mailboxes()
        for _ in range(3):
            client.mailboxes()
    assert server.world.logins - logins == 2   # once more after the drop, not once per command (card e6cda92e)


def test_rules_move_new_mail(server):
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Alt <alt@limail.test>", "erika@limail.test", "schon da"))
    store, back, model, account = setup_app(server)
    model.save_rule(rules.Rule("r1", "Verein", True, [rules.Condition("FROM", "CONTAINS", "verein")], [rules.Action("MOVE", "Archive")]))
    back.sync()   # first sync: rules leave the old inbox alone
    inbox.add(mail("Verein <info@verein.example>", "erika@limail.test", "Sommerfest"))
    back.sync()
    assert [m.header.subject for m in store.list([(account, "INBOX")])] == ["schon da"]
    assert len(server.world.box("erika@limail.test", "Archive").messages) == 1


def test_blocked_sender_goes_to_trash(server):
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Alt <alt@limail.test>", "erika@limail.test", "schon da"))
    store, back, model, account = setup_app(server)
    back.sync()
    store.set_blocked("nerv@spam.example", True)
    inbox.add(mail("Nerv <nerv@spam.example>", "erika@limail.test", "Kauf!"))
    back.sync()
    assert back.arrived == [] and len(server.world.box("erika@limail.test", "Trash").messages) == 1
    # Also when the server already filed it under Werbung – like Apple (Olaf 07.10.).
    server.world.box("erika@limail.test", "Junk").add(mail("Nerv <nerv@spam.example>", "erika@limail.test", "Noch mehr!"))
    back.sync()
    assert server.world.box("erika@limail.test", "Junk").messages == [] and len(server.world.box("erika@limail.test", "Trash").messages) == 2


def test_add_account_and_wrong_password(server):
    vault = MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    back = backend_module.Backend(store, vault)
    manual = (f"127.0.0.1:{server.imap_port}", f"127.0.0.1:{server.smtp_port}")

    class PlainClient(MailClient):   # the test server speaks plain text; LiMail itself never offers that
        def __init__(self, imap, smtp, password):
            super().__init__(imap.with_pin(None).__class__(imap.host, imap.port, PLAIN, imap.username),
                             smtp.__class__(smtp.host, smtp.port, PLAIN, smtp.username), password)
    back.client_factory = PlainClient
    wrong = back.add_account("Erika", "erika@limail.test", "falsch", manual=manual)
    assert isinstance(wrong, backend_module.Problem) and "Passwort" in wrong.message
    ok = back.add_account("Erika", "erika@limail.test", "geheim-erika", manual=manual)
    assert isinstance(ok, backend_module.Added) and vault.password(ok.account) == "geheim-erika"
    assert isinstance(back.add_account("Erika", "erika@limail.test", "x", manual=manual), backend_module.Problem)


def test_store_is_encrypted_on_disk(server):
    folder = Path(tempfile.mkdtemp(prefix="limail-test-"))
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Streng vertraulich", "Geheimtext"))
    store, back, model, account = setup_app(server, persist_folder=folder)
    back.sync()
    store.close()
    for path in folder.rglob("*"):
        if path.is_file():
            data = path.read_bytes()
            assert b"vertraulich" not in data and b"Geheimtext" not in data and b"bernd@" not in data, path
    again = MailStore(store.key, folder=folder)
    m = again.list([(account, "INBOX")])[0]
    assert m.header.subject == "Streng vertraulich" and b"Geheimtext" in again.raw(account, "INBOX", m.header.uid)
    with pytest.raises(RuntimeError):
        MailStore(os.urandom(32), folder=folder)


def test_undo_send(server):
    store, back, model, account = setup_app(server)
    waiting = []
    model.after = lambda ms, work: waiting.append(work)
    d = draft.Draft(account, to="bernd@limail.test", subject="Doch nicht", text="x")
    assert model.send("w1", d) is None and model.pending_sends
    assert model.undo_send() == ("w1", d)
    waiting[0]()   # the timer runs out – nothing is sent
    assert server.sent == []


def test_sent_sound_only_when_sent(server):
    """Card 59d926f2: the sound once the server took the mail – not while it waits, not when taken back, not when off."""
    store, back, model, account = setup_app(server)
    waiting, sounds = [], []
    model.after = lambda ms, work: waiting.append(work)
    model.sent_sound = lambda: sounds.append(1)
    model.send("w1", draft.Draft(account, to="bernd@limail.test", subject="Zurück", text="x"))
    model.undo_send()
    waiting.pop(0)()
    assert sounds == []
    model.send("w2", draft.Draft(account, to="bernd@limail.test", subject="Raus", text="x"))
    assert sounds == []          # still in „Senden widerrufen“
    waiting.pop(0)()
    assert len(server.sent) == 1 and sounds == [1]
    model.set_bool("ton_gesendet", False)
    model.send("w3", draft.Draft(account, to="bernd@limail.test", subject="Leise", text="x"))
    waiting.pop(0)()
    assert len(server.sent) == 2 and sounds == [1]


def _spam_mail(subject, sender="Werbung <angebot@spam.example>", kopf="X-Spam-Flag: YES"):
    return mail(sender, "erika@limail.test", subject, extra=kopf)


def test_spam_markiert_im_eingang_oder_bewegt(server):
    """Card f9219d89, Apple „Wenn Spam eintrifft“: ab Werk markiert im Eingang (Banner, keine Mitteilung); „In das Postfach
    für Spam bewegen“ verschiebt; „Mail-Header vertrauen“ aus → die Server-Kopfzeile zählt nicht."""
    inbox = server.world.box("erika@limail.test")
    inbox.add(mail("Alt <alt@limail.test>", "erika@limail.test", "schon da"))
    store, back, model, account = setup_app(server)
    back.sync()
    inbox.add(_spam_mail("Gewinn!"))
    back.sync()
    gewinn = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Gewinn!")
    assert model.spam_marked(gewinn) and back.arrived == []
    model.set_spam_setting(spam.KOPF_VERTRAUEN, False)
    assert not model.spam_marked(gewinn)
    model.set_spam_setting(spam.KOPF_VERTRAUEN, True)
    model.set_spam_setting(spam.AKTION, spam.BEWEGEN)
    inbox.add(_spam_mail("Noch ein Gewinn!"))
    back.sync()
    assert [email.message_from_bytes(x.raw)["Subject"] for x in server.world.box("erika@limail.test", "Junk").messages] == ["Noch ein Gewinn!"]
    model.set_spam_setting(spam.FILTER, False)
    inbox.add(_spam_mail("Ohne Filter"))
    back.sync()
    assert any(m.header.subject == "Ohne Filter" for m in store.list([(account, "INBOX")]))


def test_spam_ausnahmen_lernen_zuruecksetzen(server):
    """Bekannte Absender (VIP, schon angeschrieben) nie Spam; „Kein Spam“ und „Spam“ gelten je Absender; $Junk/$NotJunk
    gehen an den Server; „Zurücksetzen“ vergisst alles."""
    inbox = server.world.box("erika@limail.test")
    store, back, model, account = setup_app(server)
    back.sync()
    inbox.add(_spam_mail("Von Oma", sender="Oma <oma@limail.test>"))
    inbox.add(_spam_mail("Vom Verein", sender="Verein <verein@limail.test>"))
    inbox.add(mail("Laden <laden@limail.test>", "erika@limail.test", "Angebot ohne Kopf"))
    back.sync()
    mails = {m.header.subject: m for m in store.list([(account, "INBOX")])}
    store.set_vip("oma@limail.test", "Oma", True)
    assert not model.spam_marked(mails["Von Oma"]) and model.spam_marked(mails["Vom Verein"])
    model.not_spam(mails["Vom Verein"])
    assert not model.spam_marked(mails["Vom Verein"])
    assert "$NotJunk" in next(m for m in inbox.messages if b"Vom Verein" in m.raw).flags
    model.junk([mails["Angebot ohne Kopf"]])   # „Spam“: bewegt und gelernt
    junk = server.world.box("erika@limail.test", "Junk")
    assert len(junk.messages) == 1 and store.spam_urteil("laden@limail.test") is True
    inbox.add(mail("Laden <laden@limail.test>", "erika@limail.test", "Neues Angebot"))
    back.sync()
    assert model.spam_marked(next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Neues Angebot"))
    model.spam_reset()
    assert store.spam_urteil("laden@limail.test") is None and model.spam_marked(mails["Vom Verein"])


def test_spam_ausnahme_voller_name_und_widerrufen_nach_leeren(server):
    """Apples dritte Ausnahme: an den vollständigen Namen adressiert = nie Spam (nur der Vorname reicht nicht). Und
    „Papierkorb leeren“ nimmt das „Widerrufen“ für dorthin Gelegtes mit (Michelle 25.10.)."""
    inbox = server.world.box("erika@limail.test")
    store, back, model, account = setup_app(server)
    back.sync()
    inbox.add(mail("Werbung <a@spam.example>", "Erika Beispiel <erika@limail.test>", "Voller Name", extra="X-Spam-Flag: YES"))
    inbox.add(mail("Werbung <b@spam.example>", "Erika <erika@limail.test>", "Nur Vorname", extra="X-Spam-Flag: YES"))
    back.sync()
    mails = {m.header.subject: m for m in store.list([(account, "INBOX")])}
    assert not model.spam_marked(mails["Voller Name"]) and model.spam_marked(mails["Nur Vorname"])
    model.trash([mails["Nur Vorname"]])
    assert model.undo_title()
    model.empty_mailbox(account, "Trash")
    assert model.undo_title() is None and model.undo_move() is False


def test_blockiert_markieren_oder_aus(server):
    """Apple „Blockiert“: im Eingang belassen (Banner) statt Papierkorb; Filter aus → gar nichts."""
    inbox = server.world.box("erika@limail.test")
    store, back, model, account = setup_app(server)
    back.sync()
    store.set_blocked("nerv@spam.example", True)
    model.set_spam_setting(spam.BLOCKIERT_AKTION, spam.MARKIEREN)
    inbox.add(mail("Nerv <nerv@spam.example>", "erika@limail.test", "Bleibt da"))
    back.sync()
    bleibt = next(m for m in store.list([(account, "INBOX")]) if m.header.subject == "Bleibt da")
    assert model.blocked_marked(bleibt) and back.arrived == []
    assert server.world.box("erika@limail.test", "Trash").messages == []
    model.set_spam_setting(spam.BLOCKIERT_FILTER, False)
    assert not model.blocked_marked(bleibt)


def test_postfach_verhalten_und_endgueltig_loeschen(server):
    """Eigene Wahl je Rolle; Papierkorb „Keine“ löscht sofort endgültig; „Papierkorb leeren“; Löschen nach Zeit."""
    inbox = server.world.box("erika@limail.test")
    trash = server.world.box("erika@limail.test", "Trash")
    for i in range(3):
        inbox.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", f"Mail {i}"))
    server.world.accounts["erika@limail.test"].boxes["Ablage"] = fakeserver.Box("Ablage")   # ein eigenes Postfach als Archiv
    server.world.box("erika@limail.test", "Ablage").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "abgelegt"))
    store, back, model, account = setup_app(server)
    back.sync()
    model.set_role_box(account, "ARCHIVE", "Ablage")
    assert store.mailbox_of(account, "ARCHIVE") == "Ablage"
    mails = sorted(store.list([(account, "INBOX")]), key=lambda m: m.header.subject)
    model.trash([mails[0]])
    assert len(trash.messages) == 1
    model.set_role_box(account, "TRASH", "-")      # „Keine“
    assert store.mailbox_of(account, "TRASH") is None
    model.trash([mails[1]])
    assert len(trash.messages) == 1 and len(inbox.messages) == 1
    model.set_role_box(account, "TRASH", "")       # wieder vom Server erkannt
    model.empty_mailbox(account, "Trash")
    assert trash.messages == []
    # Michelle 25.10. (card 06ad5f68): gezählt wird ab dem Eintreffen im Papierkorb, nicht ab INTERNALDATE (bleibt beim
    # Bewegen gleich) – eine gelöschte Mail vom März ist nach „1 Woche“ nicht sofort weg.
    lange = trash.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "lange im Papierkorb"))
    lange.internal = time.time() - 200 * 86400
    gerade = trash.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "alt, gerade gelöscht"))
    gerade.internal = time.time() - 200 * 86400
    back.sync({account: ["Trash"]})
    store._exec("UPDATE mails SET gesehen = ? WHERE konto = ? AND postfach = 'Trash' AND betreff = 'lange im Papierkorb'",
                (int((time.time() - 10 * 86400) * 1000), account))
    model.set_delete_after_days(account, "TRASH", 7)
    model.clean_by_age()
    assert [b"gerade" in m.raw for m in trash.messages] == [True]
    # Eingang, Gesendet, Entwürfe, Archiv werden nie geleert – auch nicht, wenn sie (alt) als Papierkorb gewählt sind.
    model.set_role_box(account, "TRASH", "INBOX")
    store._exec("UPDATE mails SET gesehen = 1 WHERE konto = ?", (account,))
    store.set_setting(f"aufgeraeumt_{account}", "0")
    model.clean_by_age()
    model.empty_mailbox(account, "INBOX")
    assert len(inbox.messages) == 1


def test_neue_uidvalidity_vergisst_alte_zeilen(server):
    """Michelle 25.10. (card 06ad5f68): wird der Papierkorb neu angelegt, erbt eine neue Mail mit wiederverwendeter UID nicht
    Kopf und „gesehen“ der alten – sie fiele sonst sofort unter die Löschfrist."""
    trash = server.world.box("erika@limail.test", "Trash")
    trash.add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "alt"))
    store, back, model, account = setup_app(server)
    back.sync({account: ["Trash"]})
    store._exec("UPDATE mails SET gesehen = 1 WHERE konto = ?", (account,))
    trash.messages, trash.uidnext, trash.uidvalidity = [], 1, 2
    trash.add(mail("Carla <carla@limail.test>", "erika@limail.test", "neu"))
    back.sync({account: ["Trash"]})
    assert [m.header.subject for m in store.list([(account, "Trash")])] == ["neu"]
    model.set_delete_after_days(account, "TRASH", 1)
    model.clean_by_age()
    assert len(trash.messages) == 1


def test_idle_reports_new_mail(server):
    import threading
    c = client(server)
    got, running = threading.Event(), [True]
    t = threading.Thread(target=lambda: c.idle("INBOX", lambda: running[0], got.set), daemon=True)
    t.start()
    import time
    time.sleep(0.5)
    server.world.box("erika@limail.test").add(mail("Bernd <bernd@limail.test>", "erika@limail.test", "Push"))
    assert got.wait(5)
    running[0] = False


if __name__ == "__main__":
    pytest.run(globals())
