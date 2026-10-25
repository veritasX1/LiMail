"""Makes the shared test mails for card a43b03f3 (shared/secure/): certificates and keys of invented people, and mails
signed and encrypted by the Ubuntu app – the Android tests must open exactly these. Run again only to renew them:
    python3 linux/tests/make_secure_fixtures.py"""

import json
import shutil
import sys
import tempfile
from email.message import EmailMessage
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import crypto_fixtures as fx  # noqa: E402
from limail.mail import secure  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "shared" / "secure"
TEXT = "Hallo Bernd,\n\nder Schlüssel liegt unter dem Blumentopf.\n\nAnna"


def message(subject):
    m = EmailMessage()
    m["From"] = "Erika Beispiel <erika@limail.test>"
    m["To"] = "bernd@limail.test"
    m["Subject"] = subject
    m["Date"] = "Tue, 06 Oct 2026 18:00:00 +0200"
    m["Message-ID"] = f"<{subject.lower().replace(' ', '-')}@limail.test>"
    m.set_content(TEXT)
    m.add_attachment(b"%PDF-1.4 erfundener Plan", maintype="application", subtype="pdf", filename="plan.pdf")
    return m


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    ca_key, ca = fx.authority(days=3650)
    anna_key, erika = fx.person(ca_key, ca, "Erika Beispiel", "erika@limail.test", "rsa", days=3650)
    bernd_key, bernd = fx.person(ca_key, ca, "Bernd Beispiel", "bernd@limail.test", "ec", days=3650)
    (OUT / "ca.pem").write_bytes(fx.pem(ca))
    (OUT / "erika.p12").write_bytes(fx.p12(anna_key, erika, "test"))
    (OUT / "bernd.p12").write_bytes(fx.p12(bernd_key, bernd, "test"))
    anna_id = secure.import_p12(fx.p12(anna_key, erika, "t"), "t")
    bernd_id = secure.import_p12(fx.p12(bernd_key, bernd, "t"), "t")
    (OUT / "smime-signiert.eml").write_bytes(secure.protect(message("S/MIME signiert"), secure.SMIME, True, False, smime_identity=anna_id))
    (OUT / "smime-verschluesselt.eml").write_bytes(secure.protect(message("S/MIME verschluesselt"), secure.SMIME, True, True,
                                                                 smime_identity=anna_id, recipient_certs=[bernd_id.cert_pem]))
    base = Path(tempfile.mkdtemp(prefix="limail-fix-"))
    a_ring, b_ring = secure.Gpg(base / "a", "pass-erika"), secure.Gpg(base / "b", "pass-bernd")
    try:
        a_fpr = a_ring.generate("Erika Beispiel", "erika@limail.test")
        b_fpr = b_ring.generate("Bernd Beispiel", "bernd@limail.test")
        a_ring.import_keys(b_ring.export(b_fpr))
        b_ring.import_keys(a_ring.export(a_fpr))
        (OUT / "erika-pgp-oeffentlich.asc").write_bytes(a_ring.export(a_fpr, armor=True))
        (OUT / "bernd-pgp-oeffentlich.asc").write_bytes(b_ring.export(b_fpr, armor=True))
        code, secret, err = b_ring.gpg(["--armor", "--export-secret-keys", b_fpr], secret=True)
        assert code == 0, err
        (OUT / "bernd-pgp-geheim.asc").write_bytes(secret)
        code, secret, err = a_ring.gpg(["--armor", "--export-secret-keys", a_fpr], secret=True)
        (OUT / "erika-pgp-geheim.asc").write_bytes(secret)
        (OUT / "pgp-signiert.eml").write_bytes(secure.protect(message("PGP signiert"), secure.PGP, True, False, gpg=a_ring, own_fpr=a_fpr))
        (OUT / "pgp-verschluesselt.eml").write_bytes(secure.protect(message("PGP verschluesselt"), secure.PGP, True, True, gpg=a_ring,
                                                                   own_fpr=a_fpr, recipients=[b_fpr]))
        (OUT / "faelle.json").write_text(json.dumps({
            "text": TEXT, "anhang": "plan.pdf", "p12_passwort": "test",
            "pgp_passphrase": {"erika": "pass-erika", "bernd": "pass-bernd"},
            "pgp_fingerprint": {"erika": a_fpr, "bernd": b_fpr},
            "hinweis": "Erfundene Personen und Schlüssel nur für Tests (Karte a43b03f3). Mit make_secure_fixtures.py erneuern.",
        }, ensure_ascii=False, indent=1) + "\n")
    finally:
        a_ring.stop()
        b_ring.stop()
        shutil.rmtree(base, ignore_errors=True)
    print("geschrieben:", sorted(p.name for p in OUT.iterdir()))


if __name__ == "__main__":
    main()
