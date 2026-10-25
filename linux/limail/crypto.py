"""Who has which key (card a43b03f3): the own S/MIME identity per account (in the encrypted database), certificates of
others (kept from their signed mails, as Apple Mail does), the OpenPGP key ring of LiMail's own (GnuPG, separate from
~/.gnupg, passphrase in the GNOME keyring) and the Autocrypt keys of others. A Profi-Funktion: nothing happens until the
user switched it on and set up a key."""

import shutil

from .mail import secure
from .store import data_dir


class Keychain:
    def __init__(self, store, vault, gpg_home=None):
        self.store, self.vault = store, vault
        self.gpg_home = gpg_home or data_dir() / "gnupg"
        self._gpg = None

    # ---------- switches (settings in the encrypted database) ----------

    def enabled(self):
        return self.store.setting("profi_verschluesselung") == "1"

    def autocrypt(self):
        return self.store.setting("autocrypt") != "0"

    def kind(self, account_id):
        """The method this account uses: S/MIME when it has a certificate, else OpenPGP when it has a key."""
        chosen = self.store.setting(f"verfahren_{account_id}")
        has_smime = self.identity(account_id) is not None
        has_pgp = self.pgp_fingerprint(account_id) is not None
        if chosen == secure.SMIME and has_smime or chosen == secure.PGP and has_pgp:
            return chosen
        return secure.SMIME if has_smime else secure.PGP if has_pgp else None

    def defaults(self, account_id):
        """(sign, encrypt) a new mail starts with."""
        return (self.store.setting(f"signieren_{account_id}", "1") == "1",
                self.store.setting(f"verschluesseln_{account_id}", "0") == "1")

    # ---------- S/MIME ----------

    def identity(self, account_id):
        found = self.store.identity(account_id)
        return secure.SmimeIdentity(*found) if found else None

    def import_p12(self, account_id, data, password):
        identity = secure.import_p12(data, password)
        self.store.set_identity(account_id, identity.cert_pem, identity.key_pem)
        return identity

    def remove_identity(self, account_id):
        self.store.set_identity(account_id, None, None)

    # ---------- OpenPGP ----------

    def gpg(self):
        if self._gpg is None:
            if not shutil.which("gpg"):
                raise secure.SecureError("GnuPG ist auf diesem Computer nicht installiert (Paket „gnupg“).")
            self._gpg = secure.Gpg(self.gpg_home, self.vault.secret("openpgp"))
        return self._gpg

    def pgp_fingerprint(self, account_id):
        return self.store.setting(f"pgp_{account_id}") or None

    def create_pgp(self, account):
        fpr = self.gpg().generate(account.name, account.email)
        self.store.set_setting(f"pgp_{account.id}", fpr)
        return fpr

    def remove_pgp(self, account_id):
        self.store.set_setting(f"pgp_{account_id}", "")

    def public_key(self, account_id, armor=True):
        fpr = self.pgp_fingerprint(account_id)
        return self.gpg().export(fpr, minimal=True, armor=armor) if fpr else b""

    def import_public(self, data):
        return self.gpg().import_keys(data)

    # ---------- reading ----------

    def keys(self):
        """What unwrap() may use. Without the switch only signatures are checked (that needs no secret)."""
        identities = []
        if self.enabled():
            identities = [i for a in self.store.accounts() if (i := self.identity(a.id))]
        gpg = None
        if self.enabled() and shutil.which("gpg"):
            try:
                gpg = self.gpg()
            except secure.SecureError:
                gpg = None
        return secure.Keys(identities, gpg)

    def learn(self, info, sender_address):
        """A good S/MIME signature: keep the certificate, so the next mail to this person can be encrypted (Apple does the same)."""
        if info.kind == secure.SMIME and info.signature_ok and info.signer_cert:
            addresses = secure.cert_addresses(info.signer_cert)
            if sender_address.lower() in addresses:
                self.store.remember_certificate(sender_address, info.signer_cert)

    def learn_autocrypt(self, header_value, sender_address):
        """An Autocrypt header from the sender's own address: take the key in (only with the switch on)."""
        if not (self.enabled() and self.autocrypt()):
            return
        found = secure.parse_autocrypt(header_value, sender_address)
        if found:
            try:
                self.import_public(found[0])
            except secure.SecureError:
                pass

    # ---------- writing ----------

    def missing(self, kind, addresses):
        """Who cannot be written to encrypted yet (no certificate / no key) – the compose window says it."""
        out = []
        for a in addresses:
            a = a.lower()
            if kind == secure.SMIME and not self.store.certificate(a):
                out.append(a)
            elif kind == secure.PGP and not self.gpg().can_encrypt_to(a):
                out.append(a)
        return out

    def protect(self, message, account_id, sign, encrypt, addresses):
        kind = self.kind(account_id)
        if kind is None:
            raise secure.SecureError("Für diesen Account ist kein Zertifikat und kein Schlüssel eingerichtet.")
        if encrypt:
            lacking = self.missing(kind, addresses)
            if lacking:
                raise secure.SecureError("Für diese Empfänger fehlt ein Schlüssel: " + ", ".join(lacking))
        if kind == secure.SMIME:
            return secure.protect(message, kind, sign, encrypt, smime_identity=self.identity(account_id),
                                  recipient_certs=[self.store.certificate(a) for a in addresses])
        gpg = self.gpg()
        return secure.protect(message, kind, sign, encrypt, gpg=gpg, own_fpr=self.pgp_fingerprint(account_id),
                              recipients=[f"<{a.lower()}>" for a in addresses])

    def autocrypt_header(self, account):
        """Every outgoing mail of a PGP account carries its public key (Autocrypt), so replies can be encrypted."""
        if not (self.enabled() and self.autocrypt()):
            return None
        fpr = self.pgp_fingerprint(account.id)
        if not fpr:
            return None
        data = self.gpg().export(fpr, minimal=True)
        return secure.autocrypt_header(account.email, data) if data else None
