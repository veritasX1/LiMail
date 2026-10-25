"""Verschlüsselung und Signatur (card a43b03f3) – a Profi-Funktion: S/MIME as Apple Mail does it, and OpenPGP (PGP/MIME,
RFC 3156) with Autocrypt. Standard formats only, so Thunderbird, Apple Mail and K-9 understand LiMail and vice versa.

S/MIME: signing, encrypting and decrypting with Python's `cryptography`; checking signatures with the system's `openssl`
(public data only). OpenPGP: GnuPG with a key ring of LiMail's own (never the user's ~/.gnupg); LiMail's secret keys
there are protected by a random passphrase that lives in the GNOME keyring.

Nothing secret ever touches a file: data goes to the tools through pipes (/dev/fd/N)."""

import base64
import email
import os
import re
import secrets
import shutil
import subprocess
import tempfile
import threading
import time
from dataclasses import dataclass, field
from email import policy
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.serialization import pkcs7, pkcs12

SMIME, PGP = "SMIME", "PGP"


class SecureError(Exception):
    """In words for the user."""


@dataclass
class Security:
    """What the reader shows in the header (Apple: lock and seal with a check mark)."""
    kind: str | None = None          # SMIME / PGP
    encrypted: bool = False
    decrypted: bool = False          # could we open it?
    signed: bool = False
    signature_ok: bool = False       # the content is exactly what was signed
    trusted: bool = False            # the signer is vouched for (S/MIME: by an authority; PGP: a known key)
    signer: str = ""                 # address (or name) of who signed
    signer_cert: bytes | None = field(default=None, repr=False)   # S/MIME: PEM, kept for encrypting to them later
    problem: str = ""
    protected_subject: str = ""      # the real subject from protected headers (Thunderbird: outer „...“, card 035f022c)
    unchecked: bool = False          # not checked at all: Verschlüsselung und Signatur is off – grey, not red (96c93a75)
    unknown_key: bool = False        # PGP: signed with a key LiMail does not know – not checkable, not „ungültig“ (96c93a75)

    @property
    def any(self):
        return self.encrypted or self.signed


# ---------- pipes instead of files ----------

def run(cmd, inputs=None, stdin=b"", env=None, timeout=60):
    """Runs a tool; inputs {"name": bytes} become /dev/fd/N paths – replace {name} in cmd with them."""
    inputs = inputs or {}
    fds, writers, keep = {}, [], []
    for name, data in inputs.items():
        r, w = os.pipe()
        fds[name] = r
        keep.append(r)

        def feed(w=w, data=data):
            try:
                with os.fdopen(w, "wb") as f:
                    f.write(data)
            except (BrokenPipeError, OSError):
                pass
        writers.append(threading.Thread(target=feed, daemon=True))
    cmd = [part.format(**{k: f"/dev/fd/{v}" for k, v in fds.items()}) if "{" in part else part for part in cmd]
    process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, pass_fds=keep, env=env)
    for t in writers:
        t.start()
    try:
        out, err = process.communicate(stdin, timeout=timeout)
    finally:
        for r in keep:
            try:
                os.close(r)
            except OSError:
                pass
    for t in writers:
        t.join(timeout=5)
    return process.returncode, out, err


# ---------- MIME, byte-exact ----------

def crlf(data):
    return re.sub(rb"(?<!\r)\n", b"\r\n", data)


def split_head(entity):
    """(header bytes, body bytes) of a MIME entity, byte for byte."""
    m = re.search(rb"\r?\n\r?\n", entity)
    if not m:
        return entity, b""
    return entity[:m.start()], entity[m.end():]


def parts(body, boundary):
    """The raw parts of a multipart body, exactly as they were signed (RFC 1847: the CRLF before a delimiter belongs to it)."""
    b = re.escape(boundary.encode() if isinstance(boundary, str) else boundary)
    pieces = re.split(rb"(?:\r?\n)?--" + b + rb"(?:--)?[ \t]*\r?\n?", body)
    return pieces[1:-1] if len(pieces) > 2 else pieces[1:]


def header_message(entity):
    return email.message_from_bytes(split_head(entity)[0] + b"\r\n\r\n", policy=policy.compat32)


def boundary():
    return "=_limail_" + secrets.token_hex(12)


def wrap(content_type, body):
    return f"Content-Type: {content_type}\r\n\r\n".encode() + body


# ---------- S/MIME ----------

@dataclass
class SmimeIdentity:
    cert_pem: bytes
    key_pem: bytes

    @property
    def certificate(self):
        return x509.load_pem_x509_certificate(self.cert_pem)

    @property
    def key(self):
        return serialization.load_pem_private_key(self.key_pem, None)


def import_p12(data, password):
    """A .p12/.pfx from a certificate authority (or a company) → identity; wrong password raises SecureError."""
    try:
        key, cert, _extra = pkcs12.load_key_and_certificates(data, password.encode() if password else None)
    except ValueError as error:
        raise SecureError("Das Passwort passt nicht zu dieser Zertifikatsdatei – oder sie ist beschädigt.") from error
    if key is None or cert is None:
        raise SecureError("In der Datei fehlt der private Schlüssel oder das Zertifikat.")
    return SmimeIdentity(cert.public_bytes(serialization.Encoding.PEM),
                         key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))


def cert_addresses(cert_pem):
    """The e-mail addresses a certificate is for (subjectAltName rfc822Name, else the subject's emailAddress)."""
    cert = x509.load_pem_x509_certificate(cert_pem)
    out = []
    try:
        san = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
        out += [a.lower() for a in san.get_values_for_type(x509.RFC822Name)]
    except x509.ExtensionNotFound:
        pass
    out += [a.value.lower() for a in cert.subject.get_attributes_for_oid(x509.NameOID.EMAIL_ADDRESS)]
    return list(dict.fromkeys(out))


def cert_summary(cert_pem):
    cert = x509.load_pem_x509_certificate(cert_pem)
    return {"subject": cert.subject.rfc4514_string(), "issuer": cert.issuer.rfc4514_string(),
            "until": cert.not_valid_after_utc, "addresses": cert_addresses(cert_pem),
            "fingerprint": ":".join(f"{b:02X}" for b in cert.fingerprint(hashes.SHA256()))}


def smime_sign(inner, identity):
    """multipart/signed (detached), so programs without S/MIME still show the text."""
    inner = crlf(inner)
    sig = pkcs7.PKCS7SignatureBuilder().set_data(inner).add_signer(identity.certificate, identity.key, hashes.SHA256()) \
        .sign(serialization.Encoding.DER, [pkcs7.PKCS7Options.DetachedSignature])
    b = boundary()
    signature = base64.encodebytes(sig).replace(b"\n", b"\r\n")
    body = (f"This is a cryptographically signed message in MIME format.\r\n\r\n--{b}\r\n").encode() + inner + \
        (f"\r\n--{b}\r\nContent-Type: application/pkcs7-signature; name=\"smime.p7s\"\r\nContent-Transfer-Encoding: base64\r\n"
         f"Content-Disposition: attachment; filename=\"smime.p7s\"\r\nContent-Description: S/MIME Cryptographic Signature\r\n\r\n").encode() + \
        signature + f"\r\n--{b}--\r\n".encode()
    return f'multipart/signed; protocol="application/pkcs7-signature"; micalg=sha-256; boundary="{b}"', body


def smime_encrypt(inner, recipient_certs_pem):
    """CMS enveloped data (S/MIME v3, AES-256) – for RSA and EC certificates alike; through openssl."""
    inputs = {"in": crlf(inner)}
    names = []
    for n, pem in enumerate(recipient_certs_pem):
        inputs[f"c{n}"] = pem
        names.append("{c%d}" % n)
    code, der, err = run(["openssl", "cms", "-encrypt", "-binary", "-aes-256-cbc", "-outform", "DER", "-in", "{in}"] + names, inputs)
    if code != 0:
        raise SecureError("Die E-Mail konnte nicht verschlüsselt werden.")
    return ('application/pkcs7-mime; smime-type=enveloped-data; name="smime.p7m"',
            base64.encodebytes(der).replace(b"\n", b"\r\n"), 'attachment; filename="smime.p7m"')


def smime_decrypt(der, identity):
    """The private key goes to openssl through a pipe, never into a file."""
    code, plain, _err = run(["openssl", "cms", "-decrypt", "-binary", "-inform", "DER", "-in", "{in}", "-recip", "{cert}",
                             "-inkey", "{key}"], {"in": der, "cert": identity.cert_pem, "key": identity.key_pem})
    if code != 0:
        raise SecureError("Diese E-Mail ist für ein anderes Zertifikat verschlüsselt.")
    return plain


def system_ca_file():
    for path in ("/etc/ssl/certs/ca-certificates.crt", "/etc/pki/tls/certs/ca-bundle.crt"):
        if os.path.exists(path):
            return path
    return None


def smime_verify(data, signature_der, extra_trust_pem=b""):
    """(content_ok, trusted, signer_cert_pem) – first the content against the signature, then the chain to an authority."""
    code, out, err = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER", "-in", "{sig}", "-content", "{data}",
                          "-noverify", "-signer", "/dev/stdout", "-out", "/dev/null"], {"sig": signature_der, "data": data})
    if code != 0:
        return False, False, None
    signer = out if b"BEGIN CERTIFICATE" in out else None
    ca = system_ca_file()
    trust_args, inputs = [], {"sig": signature_der, "data": data}
    if extra_trust_pem:
        inputs["extra"] = extra_trust_pem
        trust_args = ["-CAfile", "{extra}"]
        if ca:
            trust_args += ["-CApath", "/etc/ssl/certs"]
    elif ca:
        trust_args = ["-CAfile", ca]
    code2, _o, _e = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER", "-in", "{sig}", "-content", "{data}",
                         "-purpose", "smimesign", "-out", "/dev/null"] + trust_args, inputs)
    return True, code2 == 0, signer


def smime_opaque(der):
    """application/pkcs7-mime; smime-type=signed-data: content inside the signature (old style) → (content, ok, signer)."""
    code, content, _e = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER", "-in", "{sig}", "-noverify", "-out", "/dev/stdout"],
                            {"sig": der})
    if code != 0:
        return None, False, None
    _c, signer, _e = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER", "-in", "{sig}", "-noverify",
                          "-signer", "/dev/stdout", "-out", "/dev/null"], {"sig": der})
    return content, True, signer if b"BEGIN CERTIFICATE" in signer else None


# ---------- OpenPGP (GnuPG with LiMail's own key ring) ----------

class Gpg:
    def __init__(self, home, passphrase):
        self.home = Path(home)
        self.home.mkdir(parents=True, exist_ok=True)
        os.chmod(self.home, 0o700)
        self.passphrase = passphrase
        conf = self.home / "gpg.conf"
        if not conf.exists():
            # No key servers, no automatic lookups – nothing leaves the computer.
            conf.write_text("no-auto-key-locate\nno-auto-key-retrieve\nkeyserver-options no-auto-key-retrieve\n")
        agent = self.home / "gpg-agent.conf"
        if not agent.exists():
            agent.write_text("allow-loopback-pinentry\n")

    def gpg(self, args, inputs=None, stdin=b"", secret=False):
        cmd = ["gpg", "--homedir", str(self.home), "--batch", "--no-tty", "--status-fd", "2", "--enable-special-filenames"]
        if secret:
            inputs = dict(inputs or {})
            inputs["pass"] = self.passphrase.encode()
            cmd += ["--pinentry-mode", "loopback", "--passphrase-file", "{pass}"]
        return run(cmd + args, inputs, stdin)

    def stop(self):
        subprocess.run(["gpgconf", "--homedir", str(self.home), "--kill", "gpg-agent"], capture_output=True)

    def generate(self, name, address):
        """A modern key (Ed25519 to sign, Curve25519 to encrypt), valid for three years; returns its fingerprint."""
        uid = f"{name} <{address}>" if name else f"<{address}>"
        code, _o, err = self.gpg(["--quick-gen-key", uid, "ed25519", "sign,cert", "3y"], secret=True)
        if code != 0:
            raise SecureError("Der Schlüssel konnte nicht erzeugt werden.")
        fpr = self.fingerprint(address, secret=True)
        code, _o, err = self.gpg(["--quick-add-key", fpr, "cv25519", "encr", "3y"], secret=True)
        if code != 0:
            raise SecureError("Der Schlüssel zum Verschlüsseln konnte nicht erzeugt werden.")
        return fpr

    def fingerprint(self, address, secret=False):
        code, out, _e = self.gpg(["--with-colons", "--list-secret-keys" if secret else "--list-keys", f"<{address}>"])
        if code != 0:
            return None
        lines = out.decode().splitlines()
        for i, line in enumerate(lines):
            if line.startswith(("pub:", "sec:")) and not line.split(":")[1] in ("r", "e"):
                for nxt in lines[i + 1:]:
                    if nxt.startswith("fpr:"):
                        return nxt.split(":")[9]
        return None

    def export(self, fpr, minimal=True, armor=False):
        args = ["--export"] + (["--export-options", "export-minimal"] if minimal else []) + (["--armor"] if armor else []) + [fpr]
        code, out, _e = self.gpg(args)
        return out if code == 0 else b""

    def import_keys(self, data):
        """Returns the fingerprints taken in (public keys only – a secret key handed in is refused)."""
        code, _o, err = self.gpg(["--import", "--import-options", "import-minimal", "{key}"], {"key": data})
        found = re.findall(rb"\[GNUPG:\] IMPORT_OK \d+ ([0-9A-F]{40})", err)
        return [f.decode() for f in dict.fromkeys(found)]

    def can_encrypt_to(self, address):
        code, out, _e = self.gpg(["--with-colons", "--list-keys", f"<{address}>"])
        return code == 0 and any(l.startswith("sub:") and "e" in l.split(":")[11] and l.split(":")[1] not in ("r", "e")
                                 for l in out.decode().splitlines()) or \
            (code == 0 and any(l.startswith("pub:") and "E" in l.split(":")[11] for l in out.decode().splitlines()))

    def sign(self, data, fpr):
        code, out, err = self.gpg(["--detach-sign", "--armor", "--digest-algo", "SHA256", "--local-user", fpr, "--output", "-",
                                   "{data}"], {"data": data}, secret=True)
        if code != 0:
            raise SecureError("Die E-Mail konnte nicht signiert werden.")
        return out

    def encrypt(self, data, recipients, sign_with=None):
        args = ["--encrypt", "--armor", "--trust-model", "always", "--output", "-"]
        for r in recipients:
            args += ["--recipient", r]
        if sign_with:
            args += ["--sign", "--local-user", sign_with]
        code, out, err = self.gpg(args + ["{data}"], {"data": data}, secret=bool(sign_with))
        if code != 0:
            raise SecureError("Die E-Mail konnte nicht verschlüsselt werden.")
        return out

    def decrypt(self, data):
        """(plain, signer address or "", signature_ok) – raises SecureError when it is not for us."""
        code, out, err = self.gpg(["--decrypt", "--output", "-", "{data}"], {"data": data}, secret=True)
        if not re.search(rb"\[GNUPG:\] DECRYPTION_OKAY", err):
            raise SecureError("Diese E-Mail ist für einen anderen Schlüssel verschlüsselt.")
        good = re.search(rb"\[GNUPG:\] GOODSIG [0-9A-F]+ (.*)", err)
        return out, (_uid_address(good.group(1).decode("utf-8", "replace")) if good else ""), bool(good)

    def verify(self, data, signature):
        """(ok, signer address, key unknown)."""
        code, _out, err = self.gpg(["--verify", "{sig}", "{data}"], {"sig": signature, "data": data})
        good = re.search(rb"\[GNUPG:\] GOODSIG [0-9A-F]+ (.*)", err)
        return bool(good), (_uid_address(good.group(1).decode("utf-8", "replace")) if good else ""), b"[GNUPG:] NO_PUBKEY" in err


def _uid_address(uid):
    m = re.search(r"<([^>]+)>", uid)
    return (m.group(1) if m else uid).strip().lower()


def pgp_sign(inner, gpg, fpr):
    inner = crlf(inner)
    sig = gpg.sign(inner, fpr)
    b = boundary()
    body = (f"This is an OpenPGP/MIME signed message (RFC 4880 and 3156)\r\n--{b}\r\n").encode() + inner + \
        (f"\r\n--{b}\r\nContent-Type: application/pgp-signature; name=\"signature.asc\"\r\n"
         f"Content-Description: OpenPGP digital signature\r\nContent-Disposition: attachment; filename=\"signature.asc\"\r\n\r\n").encode() + \
        crlf(sig) + f"\r\n--{b}--\r\n".encode()
    return f'multipart/signed; micalg=pgp-sha256; protocol="application/pgp-signature"; boundary="{b}"', body


def pgp_encrypt(inner, gpg, recipients, sign_with=None):
    armored = gpg.encrypt(crlf(inner), recipients, sign_with)
    b = boundary()
    body = (f"This is an OpenPGP/MIME encrypted message (RFC 4880 and 3156)\r\n--{b}\r\n"
            f"Content-Type: application/pgp-encrypted\r\nContent-Description: PGP/MIME version identification\r\n\r\nVersion: 1\r\n\r\n"
            f"--{b}\r\nContent-Type: application/octet-stream; name=\"encrypted.asc\"\r\n"
            f"Content-Description: OpenPGP encrypted message\r\nContent-Disposition: inline; filename=\"encrypted.asc\"\r\n\r\n").encode() + \
        crlf(armored) + f"\r\n--{b}--\r\n".encode()
    return f'multipart/encrypted; protocol="application/pgp-encrypted"; boundary="{b}"', body


# ---------- Autocrypt (Level 1) ----------

def autocrypt_header(address, keydata, prefer_mutual=False):
    lines = base64.b64encode(keydata).decode()
    # Spaces every 64 characters: the mail library folds the line there instead of encoding it (RFC 2047 would break the
    # header for other programs); whitespace inside keydata is ignored by Autocrypt.
    spaced = " ".join(lines[i:i + 64] for i in range(0, len(lines), 64))
    return f"addr={address};" + (" prefer-encrypt=mutual;" if prefer_mutual else "") + " keydata=" + spaced


def parse_autocrypt(value, sender):
    """(keydata, prefer_mutual) when the header is valid and for the sender's own address; else None."""
    if not value:
        return None
    attrs = {}
    for part in re.split(r";\s*", re.sub(r"\s+", " ", value.strip())):
        k, _eq, v = part.partition("=")
        attrs[k.strip().lower()] = v.strip()
    if attrs.get("addr", "").lower() != (sender or "").lower() or "keydata" not in attrs:
        return None
    if any(k not in ("addr", "keydata", "prefer-encrypt", "type") and not k.startswith("_") for k in attrs):
        return None   # an unknown critical attribute: ignore the header, as Autocrypt says
    try:
        key = base64.b64decode(attrs["keydata"].replace(" ", ""))
    except ValueError:
        return None
    return key, attrs.get("prefer-encrypt") == "mutual"


# ---------- protecting an outgoing message ----------

def protect(message, kind, sign, encrypt, smime_identity=None, recipient_certs=(), gpg=None, own_fpr=None, recipients=()):
    """Turns an EmailMessage into the bytes to send: the body (all its MIME parts) is signed and/or encrypted, the
    outer headers (From, To, Subject …) stay readable – as every mail program does it."""
    raw = crlf(message.as_bytes(policy=message.policy.clone(linesep="\r\n")))
    head, body = split_head(raw)
    lines = re.split(rb"\r\n(?![ \t])", head)
    content_lines = [l for l in lines if l.lower().startswith((b"content-", b"mime-version"))]
    outer = [l for l in lines if not l.lower().startswith((b"content-", b"mime-version"))]
    inner = b"\r\n".join(l for l in content_lines if not l.lower().startswith(b"mime-version")) + b"\r\n\r\n" + body
    disposition = None
    if kind == SMIME:
        if sign:
            ctype, signed = smime_sign(inner, smime_identity)
            inner = f"Content-Type: {ctype}\r\n\r\n".encode() + signed
            new_type, new_body = ctype, signed
        if encrypt:
            new_type, new_body, disposition = smime_encrypt(inner, list(recipient_certs) + [smime_identity.cert_pem])
    else:
        if encrypt:
            # Protected headers like Thunderbird (card 035f022c): the real Subject, From, To … travel inside, encrypted; outside
            # the subject is only „...“.
            hidden = [l for l in outer if l.split(b":", 1)[0].strip().lower() in PROTECTED]
            marked = [l + b'; protected-headers="v1"' if l.lower().startswith(b"content-type:") else l
                      for l in content_lines if not l.lower().startswith(b"mime-version")]
            inner = b"\r\n".join(marked + hidden) + b"\r\n\r\n" + body
            outer = [b"Subject: ..." if l.lower().startswith(b"subject:") else l for l in outer]
            new_type, new_body = pgp_encrypt(inner, gpg, list(recipients) + [own_fpr], own_fpr if sign else None)
        elif sign:
            new_type, new_body = pgp_sign(inner, gpg, own_fpr)
    extra = [b"MIME-Version: 1.0", f"Content-Type: {new_type}".encode()]
    if kind == SMIME and encrypt:
        extra += [b"Content-Transfer-Encoding: base64", f"Content-Disposition: {disposition}".encode()]
    return b"\r\n".join(outer + extra) + b"\r\n\r\n" + new_body


# ---------- reading ----------

class Keys:
    """What unwrap() may use: own S/MIME identities and the GnuPG ring – given by the backend."""

    def __init__(self, smime_identities=(), gpg=None, extra_trust_pem=b""):
        self.smime_identities = list(smime_identities)
        self.gpg = gpg
        self.extra_trust_pem = extra_trust_pem


def is_secure(raw):
    head = header_message(raw)
    ctype = (head.get_content_type() or "").lower()
    protocol = (head.get_param("protocol") or "").lower()
    return ctype in ("multipart/signed", "multipart/encrypted") or ctype in ("application/pkcs7-mime", "application/x-pkcs7-mime") or \
        protocol in ("application/pkcs7-signature", "application/pgp-signature")


PROTECTED = {b"subject", b"from", b"to", b"cc", b"reply-to", b"date", b"followup-to"}


def unwrap(raw, keys, depth=0):
    """(inner raw entity with the outer headers, Security). Unknown or broken: the mail as it is, with a problem in words."""
    info = Security()
    entity = crlf(raw)
    outer_head, body = split_head(entity)
    head = header_message(entity)
    ctype = (head.get_content_type() or "").lower()
    if depth > 3:
        return raw, info

    def rebuild(inner):
        """The outer headers (From, Subject …) on top of the inner entity, so the mail reads as one. Protected headers
        (protected-headers="v1", Thunderbird, K-9, Delta Chat; card 035f022c): the inner Subject, From, To … win – the
        outer ones are only placeholders („...“)."""
        inner = crlf(inner)
        ih, ib = split_head(inner)
        inner_all = re.split(rb"\r\n(?![ \t])", ih)
        inner_lines = [l for l in inner_all if l.lower().startswith(b"content-")]
        protected = [l for l in inner_all if l.split(b":", 1)[0].strip().lower() in PROTECTED] \
            if any(b"protected-headers" in l.lower() for l in inner_lines) else []
        names = {l.split(b":", 1)[0].strip().lower() for l in protected}
        keep = [l for l in re.split(rb"\r\n(?![ \t])", outer_head) if not l.lower().startswith((b"content-", b"mime-version"))
                and l.split(b":", 1)[0].strip().lower() not in names]
        subject = next((l for l in protected if l.lower().startswith(b"subject:")), None)
        if subject is not None:
            found.append(header_message(subject + b"\r\n\r\n").get("Subject") or "")
        return b"\r\n".join(keep + protected + [b"MIME-Version: 1.0"] + inner_lines) + b"\r\n\r\n" + ib

    found = []

    if ctype == "multipart/signed":
        protocol = (head.get_param("protocol") or "").lower()
        pieces = parts(body, head.get_param("boundary") or "")
        if len(pieces) < 2:
            info.problem = "Die Signatur ist unvollständig."
            return raw, info
        data, sig_part = pieces[0], pieces[1]
        sig_body = split_head(sig_part)[1]
        info.signed = True
        if protocol in ("application/pkcs7-signature", "application/x-pkcs7-signature"):
            info.kind = SMIME
            try:
                der = base64.b64decode(re.sub(rb"\s", b"", sig_body))
            except ValueError:
                der = b""
            ok, trusted, cert = smime_verify(data, der, keys.extra_trust_pem)
            info.signature_ok, info.trusted, info.signer_cert = ok, trusted, cert
            if cert:
                addresses = cert_addresses(cert)
                info.signer = addresses[0] if addresses else cert_summary(cert)["subject"]
        elif protocol == "application/pgp-signature":
            info.kind = PGP
            if keys.gpg is not None:
                ok, who, unknown = keys.gpg.verify(data, sig_body)
                info.signature_ok, info.signer, info.trusted = ok, who, ok
                if unknown and not ok:
                    info.unknown_key, info.problem = True, "Der Schlüssel des Absenders ist LiMail noch nicht bekannt – die Signatur lässt sich nicht prüfen. Mit Autocrypt kommt er mit seiner nächsten E-Mail, sonst lässt er sich in den Einstellungen importieren."
            else:
                info.unchecked = True
                info.problem = "Die Signatur wurde nicht geprüft: „Verschlüsselung und Signatur“ ist in den Einstellungen aus."
        inner, more = unwrap(rebuild(data), keys, depth + 1)
        if found:
            info.protected_subject = str(found[-1])
        _merge(info, more)
        if not info.signature_ok and not info.problem:
            info.problem = "Die Signatur passt nicht zum Inhalt – die E-Mail wurde unterwegs verändert oder ist gefälscht."
        return inner, info

    if ctype in ("application/pkcs7-mime", "application/x-pkcs7-mime"):
        info.kind = SMIME
        smime_type = (head.get_param("smime-type") or "").lower()
        try:
            der = base64.b64decode(re.sub(rb"\s", b"", body))
        except ValueError:
            info.problem = "Die verschlüsselte E-Mail ist beschädigt."
            return raw, info
        if smime_type == "signed-data":
            content, ok, cert = smime_opaque(der)
            info.signed, info.signature_ok, info.signer_cert = True, ok, cert
            if cert:
                info.signer = (cert_addresses(cert) or [""])[0]
                info.trusted = smime_verify_opaque_trust(der, keys.extra_trust_pem)
            if content is None:
                info.problem = "Die Signatur ist beschädigt."
                return raw, info
            inner, more = unwrap(rebuild(content), keys, depth + 1)
            if found:
                info.protected_subject = str(found[-1])
            _merge(info, more)
            return inner, info
        info.encrypted = True
        last = None
        for identity in keys.smime_identities:
            try:
                plain = smime_decrypt(der, identity)
                info.decrypted = True
                inner, more = unwrap(rebuild(plain), keys, depth + 1)
                if found:
                    info.protected_subject = str(found[-1])
                _merge(info, more)
                return inner, info
            except SecureError as error:
                last = error
        info.problem = str(last) if last else "Für diese verschlüsselte E-Mail fehlt dein Zertifikat in LiMail."
        return raw, info

    if ctype == "multipart/encrypted" and (head.get_param("protocol") or "").lower() == "application/pgp-encrypted":
        info.kind, info.encrypted = PGP, True
        pieces = parts(body, head.get_param("boundary") or "")
        if len(pieces) < 2 or keys.gpg is None:
            info.problem = "Für diese verschlüsselte E-Mail fehlt dein OpenPGP-Schlüssel in LiMail."
            return raw, info
        try:
            plain, signer, ok = keys.gpg.decrypt(split_head(pieces[1])[1])
        except SecureError as error:
            info.problem = str(error)
            return raw, info
        info.decrypted = True
        if signer:
            info.signed, info.signature_ok, info.signer, info.trusted = True, ok, signer, ok
        inner, more = unwrap(rebuild(plain), keys, depth + 1)
        if found:
            info.protected_subject = str(found[-1])
        _merge(info, more)
        return inner, info

    return raw, info


def smime_verify_opaque_trust(der, extra_trust_pem):
    ca = system_ca_file()
    inputs = {"sig": der}
    args = []
    if extra_trust_pem:
        inputs["extra"] = extra_trust_pem
        args = ["-CAfile", "{extra}"]
    elif ca:
        args = ["-CAfile", ca]
    code, _o, _e = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER", "-in", "{sig}", "-purpose", "smimesign",
                        "-out", "/dev/null"] + args, inputs)
    return code == 0


def _merge(outer, inner):
    """A signature inside an encrypted mail (sign, then encrypt – the usual way) counts for the whole mail."""
    if inner.signed and not outer.signed:
        outer.signed, outer.signature_ok, outer.trusted = True, inner.signature_ok, inner.trusted
        outer.signer, outer.signer_cert = inner.signer, inner.signer_cert
        outer.unknown_key = inner.unknown_key
        outer.unchecked = inner.unchecked
    if inner.encrypted:
        outer.encrypted = True
        outer.decrypted = outer.decrypted or inner.decrypted
    outer.protected_subject = outer.protected_subject or inner.protected_subject
    outer.kind = outer.kind or inner.kind
    outer.problem = outer.problem or inner.problem
