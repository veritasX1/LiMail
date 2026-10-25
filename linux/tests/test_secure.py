"""Verschlüsselung und Signatur (card a43b03f3): S/MIME and OpenPGP round trips, checked against the reference tools
(openssl, gpg) as Thunderbird would see them. Invented keys only.   python3 tests/test_secure.py"""

import os
import shutil
import subprocess
import sys
import tempfile
from email.message import EmailMessage
from pathlib import Path

os.environ["LIMAIL_LANGUAGE"] = "de"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
import crypto_fixtures as fx  # noqa: E402
from limail.mail import body as bodies  # noqa: E402
from limail.mail import secure  # noqa: E402

CA_KEY, CA = fx.authority()
ANNA_KEY, ERIKA = fx.person(CA_KEY, CA, "Erika Beispiel", "erika@limail.test", "rsa")
BERND_KEY, BERND = fx.person(CA_KEY, CA, "Bernd Beispiel", "bernd@limail.test", "ec")
ANNA_ID = secure.import_p12(fx.p12(ANNA_KEY, ERIKA, "geheim"), "geheim")
BERND_ID = secure.import_p12(fx.p12(BERND_KEY, BERND, "x"), "x")
TRUST = fx.pem(CA)


def message(text="Hallo Bernd,\n\ndas Treffen ist am Samstag.\n\nAnna", attachment=None):
    m = EmailMessage()
    m["From"] = "Erika Beispiel <erika@limail.test>"
    m["To"] = "bernd@limail.test"
    m["Subject"] = "Vertraulich: Treffen"
    m.set_content(text)
    if attachment:
        m.add_attachment(attachment, maintype="application", subtype="pdf", filename="plan.pdf")
    return m


@pytest.fixture
def rings():
    base = Path(tempfile.mkdtemp(prefix="limail-gpg-"))
    erika = secure.Gpg(base / "erika", "pass-erika")
    bernd = secure.Gpg(base / "bernd", "pass-bernd")
    yield erika, bernd
    erika.stop()
    bernd.stop()
    shutil.rmtree(base, ignore_errors=True)


# ---------- S/MIME ----------

def test_p12_wrong_password():
    with pytest.raises(secure.SecureError):
        secure.import_p12(fx.p12(ANNA_KEY, ERIKA, "richtig"), "falsch")
    assert secure.cert_addresses(ANNA_ID.cert_pem) == ["erika@limail.test"]


def test_smime_sign_verify_trusted_and_tampered():
    raw = secure.protect(message(), secure.SMIME, sign=True, encrypt=False, smime_identity=ANNA_ID)
    assert b"Subject: Vertraulich: Treffen" in raw and b"multipart/signed" in raw and b"das Treffen ist am Samstag" in raw
    inner, info = secure.unwrap(raw, secure.Keys(extra_trust_pem=TRUST))
    assert info.signed and info.signature_ok and info.trusted and info.signer == "erika@limail.test" and not info.encrypted
    assert bodies.parse(inner).text.startswith("Hallo Bernd")
    # Without the test authority it is intact but not vouched for (like a self-made certificate).
    _i, unknown = secure.unwrap(raw, secure.Keys())
    assert unknown.signature_ok and not unknown.trusted
    # One changed letter: the signature no longer fits.
    _i, bad = secure.unwrap(raw.replace(b"Samstag", b"Sonntag"), secure.Keys(extra_trust_pem=TRUST))
    assert bad.signed and not bad.signature_ok and "verändert" in bad.problem


def test_smime_signature_checks_with_openssl():
    """What Thunderbird/Apple see: openssl's own S/MIME check accepts LiMail's signature."""
    raw = secure.protect(message(), secure.SMIME, sign=True, encrypt=False, smime_identity=ANNA_ID)
    code, _o, err = secure.run(["openssl", "smime", "-verify", "-in", "{m}", "-CAfile", "{ca}", "-out", "/dev/null"],
                               {"m": raw, "ca": TRUST})
    assert code == 0, err


def test_smime_encrypt_decrypt_and_sender_can_read_own_copy():
    raw = secure.protect(message(attachment=b"%PDF geheim"), secure.SMIME, sign=True, encrypt=True, smime_identity=ANNA_ID,
                         recipient_certs=[BERND_ID.cert_pem])
    assert b"das Treffen" not in raw and b"geheim" not in raw.split(b"\r\n\r\n", 1)[1] and b"application/pkcs7-mime" in raw
    for who in (BERND_ID, ANNA_ID):
        inner, info = secure.unwrap(raw, secure.Keys([who], extra_trust_pem=TRUST))
        assert info.encrypted and info.decrypted and info.signed and info.signature_ok and info.trusted, info
        b = bodies.parse(inner)
        assert "das Treffen ist am Samstag" in b.text and b.attachments[0].name == "plan.pdf"
    stranger_key, stranger = fx.person(CA_KEY, CA, "Erna", "erna@limail.test")
    _i, info = secure.unwrap(raw, secure.Keys([secure.SmimeIdentity(fx.pem(stranger), stranger_key.private_bytes(
        secure.serialization.Encoding.PEM, secure.serialization.PrivateFormat.PKCS8, secure.serialization.NoEncryption()))]))
    assert info.encrypted and not info.decrypted and "anderes Zertifikat" in info.problem


def test_smime_openssl_made_mail_reads_in_limail():
    """A mail made by another program (openssl here) – signed then encrypted to Bernd – opens in LiMail."""
    plain = b"Content-Type: text/plain; charset=utf-8\r\n\r\nGru\xc3\x9f aus Thunderbird-Land\r\n"
    inputs = {"in": plain, "cert": ANNA_ID.cert_pem, "key": ANNA_ID.key_pem}
    code, signed, err = secure.run(["openssl", "smime", "-sign", "-in", "{in}", "-signer", "{cert}", "-inkey", "{key}"], inputs)
    assert code == 0, err
    code, enc, err = secure.run(["openssl", "cms", "-encrypt", "-aes256", "-in", "{in}", "{cert}"],
                                {"in": signed, "cert": BERND_ID.cert_pem})
    assert code == 0, err
    full = b"From: erika@limail.test\r\nTo: bernd@limail.test\r\nSubject: Von woanders\r\n" + enc
    inner, info = secure.unwrap(full, secure.Keys([BERND_ID], extra_trust_pem=TRUST))
    assert info.decrypted and info.signature_ok and info.signer == "erika@limail.test", info
    assert "Gruß aus Thunderbird-Land" in bodies.parse(inner).text and b"Subject: Von woanders" in inner


# ---------- OpenPGP ----------

def test_pgp_keys_sign_encrypt_both_ways(rings):
    erika, bernd = rings
    a_fpr = erika.generate("Erika Beispiel", "erika@limail.test")
    b_fpr = bernd.generate("Bernd Beispiel", "bernd@limail.test")
    assert len(a_fpr) == 40 and erika.fingerprint("erika@limail.test", secret=True) == a_fpr
    # Exchange public keys the Autocrypt way: header out, header in.
    header = secure.autocrypt_header("erika@limail.test", erika.export(a_fpr))
    key, mutual = secure.parse_autocrypt(header.replace("\r\n", ""), "erika@limail.test")
    assert bernd.import_keys(key) == [a_fpr] and not mutual
    assert secure.parse_autocrypt(header, "mallory@evil.test") is None   # only for the sender's own address
    erika.import_keys(bernd.export(b_fpr))
    assert erika.can_encrypt_to("bernd@limail.test") and not erika.can_encrypt_to("erna@limail.test")
    # Signed only.
    raw = secure.protect(message(), secure.PGP, sign=True, encrypt=False, gpg=erika, own_fpr=a_fpr)
    inner, info = secure.unwrap(raw, secure.Keys(gpg=bernd))
    assert info.kind == secure.PGP and info.signed and info.signature_ok and info.signer == "erika@limail.test", info
    assert bodies.parse(inner).text.startswith("Hallo Bernd")
    _i, bad = secure.unwrap(raw.replace(b"Samstag", b"Sonntag"), secure.Keys(gpg=bernd))
    assert not bad.signature_ok and not bad.unknown_key
    # Card 96c93a75: a key LiMail does not know is „Schlüssel unbekannt“, not „ungültig“.
    stranger = secure.Gpg(Path(tempfile.mkdtemp(prefix="limail-gpg-")) / "erna", "pass-erna")
    try:
        _i, unknown = secure.unwrap(raw, secure.Keys(gpg=stranger))
        assert unknown.signed and not unknown.signature_ok and unknown.unknown_key and "nicht bekannt" in unknown.problem, unknown
    finally:
        stranger.stop()
    # Encrypted and signed, with an attachment; Erika can read her own sent copy.
    raw = secure.protect(message(attachment=b"%PDF geheim"), secure.PGP, sign=True, encrypt=True, gpg=erika, own_fpr=a_fpr,
                         recipients=[b_fpr])
    assert b"das Treffen" not in raw and b"multipart/encrypted" in raw
    assert b"\r\nSubject: ...\r\n" in raw, raw[:400]   # protected headers: the real subject only inside (035f022c)
    # Card 035f022c: protected headers (Thunderbird) – outside „...“, the real subject inside the encrypted part.
    hidden = (b"Content-Type: multipart/mixed; boundary=\"P\"; protected-headers=\"v1\"\r\nSubject: Treffen am Samstag\r\n"
              b"From: Erika Beispiel <erika@limail.test>\r\n\r\n--P\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nGeheim.\r\n--P--\r\n")
    ctype, body = secure.pgp_encrypt(hidden, erika, [b_fpr])
    outer = (b"From: erika@limail.test\r\nTo: bernd@limail.test\r\nSubject: ...\r\nMIME-Version: 1.0\r\nContent-Type: " + ctype.encode() + b"\r\n\r\n" + body)
    inner, info = secure.unwrap(outer, secure.Keys(gpg=bernd))
    assert info.decrypted and info.protected_subject == "Treffen am Samstag", info
    assert b"Subject: Treffen am Samstag" in inner and b"Subject: ..." not in inner
    assert bodies.parse(inner).text.strip() == "Geheim."
    for ring in (bernd, erika):
        inner, info = secure.unwrap(raw, secure.Keys(gpg=ring))
        assert info.encrypted and info.decrypted and info.signed and info.signature_ok, info
        assert info.protected_subject == str(message(attachment=b"x")["Subject"]), info
        assert bodies.parse(inner).attachments[0].name == "plan.pdf"


def test_pgp_gpg_reference_reads_limail(rings):
    """Plain gpg (as Thunderbird uses OpenPGP) decrypts what LiMail encrypted."""
    erika, bernd = rings
    a_fpr = erika.generate("Erika", "erika@limail.test")
    b_fpr = bernd.generate("Bernd", "bernd@limail.test")
    erika.import_keys(bernd.export(b_fpr))
    raw = secure.protect(message(), secure.PGP, sign=False, encrypt=True, gpg=erika, own_fpr=a_fpr, recipients=[b_fpr])
    armored = raw[raw.index(b"-----BEGIN PGP MESSAGE-----"):raw.index(b"-----END PGP MESSAGE-----") + 25]
    code, out, err = bernd.gpg(["--decrypt", "{m}"], {"m": armored}, secret=True)
    assert code == 0 and b"das Treffen ist am Samstag" in out, err


def test_nothing_secure_stays_as_is():
    raw = message().as_bytes()
    inner, info = secure.unwrap(raw, secure.Keys())
    assert not info.any and inner == raw and not secure.is_secure(raw)


# ---------- through the app: send, sync, read (in-process test server) ----------

def _app(server, user, vault=None):
    from limail import backend as backend_module
    from limail.mail.discovery import PLAIN, Server
    from limail.store import MailStore
    from limail.vault import MemoryVault
    vault = vault or MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    account = store.add_account(user.split("@")[0].title(), user, Server("127.0.0.1", server.imap_port, PLAIN, user),
                                Server("127.0.0.1", server.smtp_port, PLAIN, user))
    vault.set_password(account, "pw")
    back = backend_module.Backend(store, vault)
    back.keychain.gpg_home = Path(tempfile.mkdtemp(prefix="limail-ring-"))
    store.set_setting("profi_verschluesselung", "1")
    return store, back, account


def test_app_smime_send_receive_and_certificate_learnt():
    from fakeserver import FakeMailServer
    from limail.mail import draft
    with FakeMailServer() as server:
        server.world.add_user("erika@limail.test", "pw")
        server.world.add_user("bernd@limail.test", "pw")
        a_store, a_back, a_id = _app(server, "erika@limail.test")
        b_store, b_back, b_id = _app(server, "bernd@limail.test")
        a_store.set_identity(a_id, ANNA_ID.cert_pem, ANNA_ID.key_pem)
        b_store.set_identity(b_id, BERND_ID.cert_pem, BERND_ID.key_pem)
        a_back.sync(); b_back.sync()
        # Encrypting needs Bernd's certificate first: it comes with a signed mail from him.
        problem = a_back.send(draft.Draft(a_id, to="bernd@limail.test", subject="Geheim", text="x", encrypt=True))
        assert problem and "bernd@limail.test" in problem
        assert b_back.send(draft.Draft(b_id, to="erika@limail.test", subject="Mein Zertifikat", text="Hallo Erika", sign=True)) is None
        a_back.sync()
        m = a_store.list([(a_id, "INBOX")])[0]
        body = a_back.body(m)
        assert body.security.signed and body.security.signature_ok and body.text.startswith("Hallo Erika")
        assert a_store.certificate("bernd@limail.test") == BERND_ID.cert_pem
        # A blind copy to someone without a certificate is refused; signed with a blind copy: no Bcc on the wire.
        problem = a_back.send(draft.Draft(a_id, to="bernd@limail.test", bcc="erna@limail.test", subject="x", text="x", encrypt=True))
        assert problem and "erna@limail.test" in problem
        assert a_back.send(draft.Draft(a_id, to="bernd@limail.test", bcc="erna@extern.example", subject="Bcc", text="Gruß", sign=True)) is None
        _s, rcpts, data = server.sent[-1]
        assert "erna@extern.example" in rcpts and b"erna@extern.example" not in data
        assert b"Bcc: erna@extern.example" in server.world.box("erika@limail.test", "Sent").messages[-1].raw
        # Now encrypted and signed; the server and the sent copy only see ciphertext; both can read it.
        assert a_back.send(draft.Draft(a_id, to="bernd@limail.test", subject="Geheim", text="Der Schlüssel liegt unter der Matte.",
                                       sign=True, encrypt=True)) is None
        on_server = server.world.box("bernd@limail.test").messages[-1].raw
        assert b"Matte" not in on_server and b"pkcs7-mime" in on_server
        assert b"Matte" not in server.world.box("erika@limail.test", "Sent").messages[-1].raw
        b_back.sync()
        got = next(m for m in b_store.list([(b_id, "INBOX")]) if m.header.subject == "Geheim")
        assert got.preview.startswith("Der Schlüssel liegt"), got.preview
        b = b_back.body(got)
        assert b.security.encrypted and b.security.decrypted and b.security.signature_ok and "Matte" in b.text
        a_back.sync()
        own = next(m for m in a_store.list([(a_id, "Sent")]) if m.header.subject == "Geheim")
        assert "Matte" in a_back.body(own).text


def test_app_pgp_autocrypt_then_encrypted_reply():
    from fakeserver import FakeMailServer
    from limail.mail import draft
    with FakeMailServer() as server:
        server.world.add_user("erika@limail.test", "pw")
        server.world.add_user("bernd@limail.test", "pw")
        a_store, a_back, a_id = _app(server, "erika@limail.test")
        b_store, b_back, b_id = _app(server, "bernd@limail.test")
        try:
            a_back.keychain.create_pgp(a_store.account(a_id))
            b_back.keychain.create_pgp(b_store.account(b_id))
            a_back.sync(); b_back.sync()
            # A plain mail from Erika carries her key (Autocrypt); Bernd's LiMail takes it in by itself.
            assert a_back.send(draft.Draft(a_id, to="bernd@limail.test", subject="Hallo", text="Hallo Bernd")) is None
            assert b"Autocrypt: addr=erika@limail.test;" in server.world.box("bernd@limail.test").messages[-1].raw
            b_back.sync()
            assert b_back.keychain.missing("PGP", ["erika@limail.test"]) == []
            assert b_back.send(draft.Draft(b_id, to="erika@limail.test", subject="Re: Hallo", text="Ganz geheim zurück",
                                           sign=True, encrypt=True)) is None
            assert b"geheim zur" not in server.world.box("erika@limail.test").messages[-1].raw
            a_back.sync()
            m = a_store.list([(a_id, "INBOX")])[0]
            body = a_back.body(m)
            assert body.security.kind == "PGP" and body.security.decrypted and "Ganz geheim zurück" in body.text, body.security
        finally:
            a_back.keychain.gpg().stop()
            b_back.keychain.gpg().stop()


def test_reads_what_android_made():
    """The other direction of shared/secure: mails the Android tests wrote (android/app/build/secure-out) open here."""
    root = Path(__file__).resolve().parents[2]
    out, shared = root / "android" / "app" / "build" / "secure-out", root / "shared" / "secure"
    if not (out / "android-smime.eml").exists():
        print("  (übersprungen: erst die Android-Tests laufen lassen)")
        return
    bernd = secure.import_p12((shared / "bernd.p12").read_bytes(), "test")
    ca = (shared / "ca.pem").read_bytes()
    inner, info = secure.unwrap((out / "android-smime.eml").read_bytes(), secure.Keys([bernd], extra_trust_pem=ca))
    assert info.decrypted and info.signature_ok and info.trusted and info.signer == "erika@limail.test", info
    assert "Grüße vom Handy" in bodies.parse(inner).text
    code, _o, err = secure.run(["openssl", "smime", "-verify", "-in", "{m}", "-CAfile", "{ca}", "-out", "/dev/null"],
                               {"m": (out / "android-smime-signiert.eml").read_bytes(), "ca": ca})
    assert code == 0, err
    home = Path(tempfile.mkdtemp(prefix="limail-cross-"))
    ring = secure.Gpg(home, "pass-bernd")
    try:
        code, _o, err = ring.gpg(["--import", "{k}"], {"k": (shared / "bernd-pgp-geheim.asc").read_bytes()}, secret=True)
        assert code == 0, err
        ring.import_keys((shared / "erika-pgp-oeffentlich.asc").read_bytes())
        inner, info = secure.unwrap((out / "android-pgp.eml").read_bytes(), secure.Keys(gpg=ring))
        assert info.decrypted and info.signature_ok and info.signer == "erika@limail.test", info
        assert "Grüße vom Handy" in bodies.parse(inner).text
        _i, signed = secure.unwrap((out / "android-pgp-signiert.eml").read_bytes(), secure.Keys(gpg=ring))
        assert signed.signed and signed.signature_ok, signed
    finally:
        ring.stop()
        shutil.rmtree(home, ignore_errors=True)


if __name__ == "__main__":
    pytest.run(globals())
