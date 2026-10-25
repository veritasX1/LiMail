"""Newsletter-Werkstatt (card d716bc38): templates render as in shared/newsletter, groups, sending one by one or with Bcc,
pictures inside the mail, unsubscribing by answer. Invented people only.   python3 tests/test_newsletter.py"""

import re
import os
import sys
from email import message_from_bytes, policy
from pathlib import Path

os.environ["LIMAIL_LANGUAGE"] = "de"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
from fakeserver import FakeMailServer, mail  # noqa: E402
from limail import backend as backend_module  # noqa: E402
from limail import newsletter as n  # noqa: E402
from limail.mail.discovery import PLAIN, Server  # noqa: E402
from limail.model import Model  # noqa: E402
from limail.store import MailStore  # noqa: E402
from limail.vault import MemoryVault  # noqa: E402

PNG = (b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x02\x00\x00\x00\x90wS\xde\x00\x00\x00\x0cIDATx\x9cc\xf8"
       b"\xcf\xc0\x00\x00\x03\x01\x01\x00\xc9\xfe\x92\xef\x00\x00\x00\x00IEND\xaeB`\x82")


def test_templates_match_shared_examples():
    import make_newsletter_fixtures as fix
    assert len(n.templates()) == 10
    for t in n.templates():
        doc = n.Newsletter.new(t["id"])
        doc.id = "beispiel"
        doc.bausteine.append(n.Block("bild", text="Ein Bild & seine <Bildunterschrift>", bild="bild-1", alt="Beispielbild"))
        html, text = n.render(doc, fix.context(doc))
        assert html == (n.SHARED / f"beispiel-{t['id']}.html").read_text(encoding="utf-8"), t["id"]
        assert text == (n.SHARED / f"beispiel-{t['id']}.txt").read_text(encoding="utf-8"), t["id"]
        assert "http://" not in html and "<script" not in html and "Abmelden" in html


def test_group_editing():
    g = n.Group.new("Verein")
    assert g.add_text("Erika Beispiel <erika@limail.test>\nbernd@limail.test; kaputt, Erna <erna@limail.test>, erika@limail.test") == 3
    assert [m.adresse for m in g.mitglieder] == ["erika@limail.test", "bernd@limail.test", "erna@limail.test"]
    assert n.first_name("Beispiel, Erika") == "Erika" and n.first_name("") == "" and n.first_name("x@y.de") == ""
    assert n.Group.from_json(g.to_json()) == g
    assert n.is_unsubscribe("AW: Abmelden: Vereinsnachrichten") and not n.is_unsubscribe("Anmeldung zum Fest")


def _app(server):
    vault = MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    account = store.add_account("Erna Vorstand", "erna@limail.test", Server("127.0.0.1", server.imap_port, PLAIN, "erna@limail.test"),
                                Server("127.0.0.1", server.smtp_port, PLAIN, "erna@limail.test"))
    vault.set_password(account, "pw")
    back = backend_module.Backend(store, vault)
    model = Model(store, back)
    back.sync()
    return store, back, model, store.account(account)


def test_send_one_by_one_with_first_names_and_pictures():
    with FakeMailServer() as server:
        for user in ("erna", "erika", "bernd"):
            server.world.add_user(f"{user}@limail.test", "pw")
        store, back, model, account = _app(server)
        doc = n.Newsletter.new("verein")
        image = str(__import__("uuid").uuid4())
        store.put_attachment(image, PNG)
        doc.bausteine.append(n.Block("bild", text="Unser Vereinsheim", bild=image, alt="Vereinsheim"))
        g = n.Group.new("Mitglieder")
        g.add_text("Erika Beispiel <erika@limail.test>, bernd@limail.test")
        model.save_group(g)
        model.save_newsletter(doc)
        assert model.send_newsletter(doc, g, account) == 2
        assert store.outbox() == []
        erika = message_from_bytes(server.world.box("erika@limail.test").messages[0].raw, policy=policy.default)
        bernd = message_from_bytes(server.world.box("bernd@limail.test").messages[0].raw, policy=policy.default)
        assert "Hallo Erika," in erika.get_body(("plain",)).get_content()
        assert "Hallo zusammen," in bernd.get_body(("plain",)).get_content()   # no name: the group's word
        html = erika.get_body(("html",)).get_content()
        assert 'src="cid:' in html and "Abmelden" in html
        assert erika["List-Unsubscribe"].startswith("<mailto:erna@limail.test?subject=Abmelden") and erika["Precedence"] == "bulk"
        assert any(p.get_content_type() == "image/png" for p in erika.walk())
        assert "bernd@limail.test" not in str(erika["To"])
        assert len(server.world.box("erna@limail.test", "Sent").messages) == 1     # one copy, not one per person
        # Card bc500c51 (Olaf 07.10.): that copy is a record – all recipients, the group, the general greeting; nobody got it.
        record = message_from_bytes(server.world.box("erna@limail.test", "Sent").messages[0].raw, policy=policy.default)
        assert record["X-LiMail-Einzeln"] == "Mitglieder" and record["List-Unsubscribe"] is None
        assert "erika@limail.test" in str(record["To"]) and "bernd@limail.test" in str(record["To"])
        assert "Hallo zusammen," in record.get_body(("plain",)).get_content()
        assert len(server.sent) == 2 and all("X-LiMail-Einzeln" not in data.decode("utf-8", "replace") for _s, _r, data in server.sent)
        from limail.mail import body as body_module
        assert body_module.parse(server.world.box("erna@limail.test", "Sent").messages[0].raw).singly == "Mitglieder"
        assert re.fullmatch(r"<[0-9A-F-]{36}@limail\.test>", erika["Message-ID"]), erika["Message-ID"]   # no time, no process number


def test_send_bcc_and_unsubscribe_by_answer():
    with FakeMailServer() as server:
        for user in ("erna", "erika", "bernd"):
            server.world.add_user(f"{user}@limail.test", "pw")
        store, back, model, account = _app(server)
        doc = n.Newsletter.new("familie")
        doc.einzeln = False
        g = n.Group.new("Familie")
        g.anrede = "ihr Lieben"
        g.add_text("erika@limail.test, bernd@limail.test")
        model.save_group(g)
        assert model.send_newsletter(doc, g, account) == 1
        _s, rcpts, data = server.sent[-1]
        assert set(rcpts) >= {"erika@limail.test", "bernd@limail.test"} and b"bernd@limail.test" not in data
        assert "liebe ihr Lieben" in message_from_bytes(data, policy=policy.default).get_body(("plain",)).get_content()
        # Bernd answers on the Abmelden link: after the next sync he is off the list.
        server.world.box("erna@limail.test").add(mail("Bernd <bernd@limail.test>", "erna@limail.test", "Abmelden: Familienpost", "Bitte nehmt mich aus der Liste."))
        back.sync()
        g2 = model.groups()[0]
        assert [m.adresse for m in g2.active()] == ["erika@limail.test"]
        assert model.send_newsletter(doc, g2, account) == 1
        assert "bernd@limail.test" not in server.sent[-1][1]


if __name__ == "__main__":
    pytest.run(globals())
