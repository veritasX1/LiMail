"""Secrets on the computer (card b151f902): the database key and the account passwords live in the GNOME keyring
(libsecret), never in a file. Twin of Vault.kt. Tests use MemoryVault."""

import base64
import os

SCHEMA_NAME = "io.github.veritasx1.LiMail"


class MemoryVault:
    """For tests and the demo: secrets only in memory."""

    def __init__(self, key=None):
        self._key = key or os.urandom(32)
        self._passwords = {}

    def database_key(self):
        return self._key

    def password(self, account):
        return self._passwords.get(account)

    def set_password(self, account, password):
        self._passwords[account] = password

    def forget(self, account):
        self._passwords.pop(account, None)

    def secret(self, name):
        """A secret of LiMail itself (the passphrase of its OpenPGP key ring), made once at random."""
        return self._passwords.setdefault(f"geheim-{name}", __import__("secrets").token_urlsafe(32))


class KeyringVault:
    def __init__(self, profile="standard"):
        import gi
        gi.require_version("Secret", "1")
        from gi.repository import Secret
        self.Secret = Secret
        self.profile = profile
        self.schema = Secret.Schema.new(SCHEMA_NAME, Secret.SchemaFlags.NONE,
                                        {"art": Secret.SchemaAttributeType.STRING, "profil": Secret.SchemaAttributeType.STRING})

    def _lookup(self, kind):
        return self.Secret.password_lookup_sync(self.schema, {"art": kind, "profil": self.profile}, None)

    def _store(self, kind, label, value):
        ok = self.Secret.password_store_sync(self.schema, {"art": kind, "profil": self.profile}, self.Secret.COLLECTION_DEFAULT,
                                             label, value, None)
        if not ok:
            raise RuntimeError("Schlüsselbund nicht erreichbar")

    def database_key(self):
        """Made once at random, then always the same."""
        found = self._lookup("datenbank")
        if found:
            return base64.b64decode(found)
        fresh = os.urandom(32)
        self._store("datenbank", "LiMail – Schlüssel der Mail-Datenbank", base64.b64encode(fresh).decode())
        return fresh

    def password(self, account):
        return self._lookup(f"konto-{account}")

    def set_password(self, account, password):
        self._store(f"konto-{account}", f"LiMail – Passwort Account {account}", password)

    def forget(self, account):
        self.Secret.password_clear_sync(self.schema, {"art": f"konto-{account}", "profil": self.profile}, None)

    def secret(self, name):
        """A secret of LiMail itself (the passphrase of its OpenPGP key ring), made once at random."""
        found = self._lookup(f"geheim-{name}")
        if found:
            return found
        import secrets
        fresh = secrets.token_urlsafe(32)
        self._store(f"geheim-{name}", f"LiMail – {name}", fresh)
        return fresh
