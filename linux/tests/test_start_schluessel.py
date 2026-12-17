"""Start ohne passenden Datenbankschlüssel (card 2bee39c9): Liegt schon eine verschlüsselte Datenbank da, legt LiMail keinen
neuen Schlüssel an und ändert die Datei nicht; „Neu beginnen“ legt sie byte-gleich beiseite. Ohne Schlüsselbund (Ersatz-Vault),
in Wegwerf-Ordnern.   python3 tests/test_start_schluessel.py"""

import hashlib
import os
import sys
import tempfile
from pathlib import Path

SCRATCH = tempfile.mkdtemp(prefix="limail-schluessel-")
os.environ["XDG_DATA_HOME"] = os.environ["XDG_CONFIG_HOME"] = os.environ["XDG_CACHE_HOME"] = SCRATCH
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from limail import app as app_module  # noqa: E402
from limail import vault as vault_module  # noqa: E402
from limail.store import DatabaseLocked, data_dir, key_opens, set_aside  # noqa: E402
from limail.vault import KeyMissing  # noqa: E402


class FakeKeyring:
    """Behaves like KeyringVault.database_key, with the keyring as a dict."""
    entries = {}

    def __init__(self, profile="standard"):
        self.profile = profile

    def database_key(self, create=True):
        if self.profile in self.entries:
            return self.entries[self.profile]
        if not create:
            raise KeyMissing("fehlt")
        self.entries[self.profile] = os.urandom(32)
        return self.entries[self.profile]

    def set_database_key(self, key):
        self.entries[self.profile] = key

    def forget(self, _account):
        pass

    def password(self, _account):
        return None


vault_module.KeyringVault = FakeKeyring


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def start():
    a = app_module.Application(application_id="io.github.veritasx1.LiMail.Schluesseltest")
    a._ensure()
    return a


def first_start_without_database():
    FakeKeyring.entries.clear()
    a = start()
    assert "standard" in FakeKeyring.entries, "erster Start legt einen Schlüssel an"
    a.store.set_setting("probe", "1")
    a.store.save()
    assert (data_dir() / "mails.db.enc").exists()
    print("ok erster Start ohne Datenbank: Schlüssel neu, Datenbank angelegt")


def normal_start_with_key():
    a = start()
    assert a.store.setting("probe") == "1"
    print("ok normaler Start mit Schlüssel: Datenbank geöffnet")


def database_without_key():
    old = FakeKeyring.entries.pop("standard")
    before = sha(data_dir() / "mails.db.enc")
    try:
        start()
        raise AssertionError("Start hätte scheitern müssen")
    except KeyMissing:
        pass
    assert "standard" not in FakeKeyring.entries, "kein neuer Schlüssel"
    assert sha(data_dir() / "mails.db.enc") == before, "Datenbank byte-gleich"
    FakeKeyring.entries["standard"] = old
    print("ok Datenbank ohne Schlüssel: KeyMissing, kein neuer Schlüssel, SHA-256 gleich")


def database_with_wrong_key():
    old = FakeKeyring.entries["standard"]
    FakeKeyring.entries["standard"] = os.urandom(32)
    before = sha(data_dir() / "mails.db.enc")
    try:
        start()
        raise AssertionError("Start hätte scheitern müssen")
    except DatabaseLocked:
        pass
    assert sha(data_dir() / "mails.db.enc") == before
    # Neu beginnen: beiseitelegen, dann startet LiMail leer mit dem vorhandenen Schlüssel
    moved = set_aside()
    assert sha(moved) == before and moved.name.startswith("mails.db.enc.unlesbar-")
    assert not (data_dir() / "mails.db.enc").exists()
    a = start()
    assert a.store.setting("probe") is None
    print(f"ok falscher Schlüssel: DatabaseLocked, Neu beginnen legt {moved.name} byte-gleich beiseite, Start leer")

def key_from_old_computer():
    """„Schlüssel eingeben …“: nur ein Schlüssel, der die Datenbank öffnet, wird übernommen."""
    import base64
    a = start()
    a.store.set_setting("probe", "2")
    a.store.save()
    right = base64.b64encode(FakeKeyring.entries["standard"]).decode()
    before = sha(data_dir() / "mails.db.enc")
    assert key_opens(right) == FakeKeyring.entries["standard"]
    assert key_opens(" " + right[:20] + "\n" + right[20:] + " ") is not None, "Leerzeichen/Umbrüche beim Kopieren egal"
    for wrong in ("", "kein base64!", base64.b64encode(os.urandom(32)).decode(), base64.b64encode(os.urandom(16)).decode()):
        assert key_opens(wrong) is None, wrong
    assert sha(data_dir() / "mails.db.enc") == before
    print("ok Schlüssel vom alten Computer: richtiger passt, falsche/kaputte nicht, Datenbank unverändert")


first_start_without_database()
normal_start_with_key()
database_without_key()
key_from_old_computer()
database_with_wrong_key()
print("alle grün")
