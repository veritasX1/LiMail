"""Everything LiMail keeps on the computer (twin of MailStore.kt, same tables) – encrypted (card b151f902).

Ubuntu has no SQLCipher for Python, so the database lives in memory and only ever reaches the disk sealed with
AES-256-GCM (key in the GNOME keyring, vault.py). Whole mails kept for offline reading and attachments of drafts
are separate sealed files whose names are keyed hashes – a look into the folder tells nothing.
Search runs over a full-text index (FTS4), like on Android."""

import hashlib
import hmac
import functools
import json
import os
import re
import sqlite3
import threading
import time
from dataclasses import dataclass, replace
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from .mail.client import MEIN_NAME, Header, Mailbox
from .mail.discovery import Server

VERSION = 19
MAGIC = b"LIMAIL1"
COLUMNS = ("konto, postfach, uid, message_id, absender, absender_adresse, an, betreff, datum, gelesen, markiert, beantwortet, "
           "groesse, vorschau, kopie, anhang, verlauf, farbe, erinnern, kategorie, spam")



def _answered(h):
    """Column „beantwortet“ holds two bits (card ba83cec1): 1 answered, 2 forwarded – no new column, old rows stay right.
    Twin of MailStore.answeredBits."""
    return int(h.answered) | (2 if getattr(h, "forwarded", False) else 0)


@functools.lru_cache(maxsize=4096)
def _address_tuple(text):
    return tuple(json.loads(text))


def _addresses(text):
    """The To/Cc column as a list – most rows share a few of these, so each is decoded once (card ba83cec1, 50 000 mails:
    json.loads for every row was half of the list's time)."""
    return list(_address_tuple(text or "[]"))

def data_dir():
    return Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local" / "share") / "limail"


class DatabaseLocked(RuntimeError):
    """The keyring has a key, but not the one the database was sealed with (card 2bee39c9)."""


def key_opens(text, folder=None):
    """The key as the keyring shows it (base64), if it opens the sealed database here – else None (card 2bee39c9)."""
    import base64
    try:
        key = base64.b64decode("".join(text.split()), validate=True)
        if len(key) != 32:
            return None
        sealed = ((Path(folder) if folder else data_dir()) / "mails.db.enc").read_bytes()
        n = len(MAGIC)
        if not sealed.startswith(MAGIC):
            return None
        AESGCM(key).decrypt(sealed[n:n + 12], sealed[n + 12:], b"mails.db")
        return key
    except (ValueError, OSError, InvalidTag):
        return None


def set_aside(folder=None):
    """Start over without losing anything (card 2bee39c9): the unreadable database and its texts get a dated name next to
    them, byte for byte as they were. Returns the new name of the database."""
    folder = Path(folder) if folder else data_dir()
    stamp = time.strftime("%Y-%m-%d-%H%M%S")
    moved = folder / f"mails.db.enc.unlesbar-{stamp}"
    (folder / "mails.db.enc").rename(moved)
    if (folder / "texte").exists():
        (folder / "texte").rename(folder / f"texte.unlesbar-{stamp}")
    return moved


@dataclass
class Account:
    id: int
    name: str
    email: str
    imap: Server
    smtp: Server
    enabled: bool = True
    description: str = None   # Apple's „Beschreibung“ (card 52d5c104): the user's own name for the account

    @property
    def label(self):
        """What the screens call the account – the description, else the provider (Gmail, iCloud …), else the address. name is the
        sender's name in From, the same for all of a person's accounts (twin of Account.label)."""
        from .mail.discovery import by_imap_host
        return (self.description or "").strip() or by_imap_host(self.imap.host) or self.email


@dataclass
class Stored:
    """A mail in the list: the server's header plus where it lives; remind_at: "Erinnern" time (0 = none)."""
    account: int
    mailbox: str
    header: Header
    preview: str = ""
    remind_at: int = 0

    @property
    def key(self):
        return (self.account, self.mailbox, self.header.uid)


@dataclass
class Queued:
    id: int
    account: int
    draft: str
    problem: str | None
    send_at: int = 0


@dataclass
class Pending:
    id: int
    account: int
    mailbox: str
    uid: int
    kind: str          # "bewegen" (target None = delete for good), "gelesen", "markiert"
    target: str | None
    on: bool


@dataclass
class Person:
    name: str
    address: str


SCHEMA = [
    "CREATE TABLE konten (id INTEGER PRIMARY KEY, name TEXT NOT NULL, adresse TEXT NOT NULL, imap TEXT NOT NULL, smtp TEXT NOT NULL, aktiv INTEGER NOT NULL)",
    "CREATE TABLE postfaecher (konto INTEGER NOT NULL, name TEXT NOT NULL, rolle TEXT NOT NULL, ungelesen INTEGER NOT NULL, gesamt INTEGER NOT NULL, PRIMARY KEY (konto, name))",
    "CREATE TABLE mails (konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, message_id TEXT, absender TEXT NOT NULL, "
    "absender_adresse TEXT NOT NULL, an TEXT NOT NULL, betreff TEXT NOT NULL, datum INTEGER NOT NULL, gelesen INTEGER NOT NULL, "
    "markiert INTEGER NOT NULL, beantwortet INTEGER NOT NULL, groesse INTEGER NOT NULL, vorschau TEXT NOT NULL DEFAULT '', "
    "kopie TEXT NOT NULL DEFAULT '[]', anhang INTEGER NOT NULL DEFAULT 0, verlauf TEXT, farbe INTEGER NOT NULL DEFAULT 0, "
    "erinnern INTEGER NOT NULL DEFAULT 0, kategorie TEXT NOT NULL DEFAULT 'PRIMARY', UNIQUE (konto, postfach, uid))",
    "CREATE INDEX mails_datum ON mails (konto, postfach, datum DESC)",
    "CREATE INDEX mails_verlauf ON mails (konto, verlauf)",
    # The search index follows the table through triggers (an external-content FTS4 table).
    "CREATE VIRTUAL TABLE suche USING fts4(content='mails', absender, absender_adresse, betreff, vorschau, tokenize=unicode61)",
    "CREATE TRIGGER mails_ai AFTER INSERT ON mails BEGIN INSERT INTO suche(docid, absender, absender_adresse, betreff, vorschau) "
    "VALUES (new.rowid, new.absender, new.absender_adresse, new.betreff, new.vorschau); END",
    "CREATE TRIGGER mails_bd BEFORE DELETE ON mails BEGIN DELETE FROM suche WHERE docid = old.rowid; END",
    "CREATE TRIGGER mails_bu BEFORE UPDATE ON mails BEGIN DELETE FROM suche WHERE docid = old.rowid; END",
    "CREATE TRIGGER mails_au AFTER UPDATE ON mails BEGIN INSERT INTO suche(docid, absender, absender_adresse, betreff, vorschau) "
    "VALUES (new.rowid, new.absender, new.absender_adresse, new.betreff, new.vorschau); END",
    "CREATE TABLE vips (adresse TEXT PRIMARY KEY, name TEXT NOT NULL)",
    "CREATE TABLE bilder_erlaubt (adresse TEXT PRIMARY KEY)",
    "CREATE TABLE einstellungen (schluessel TEXT PRIMARY KEY, wert TEXT NOT NULL)",
    "CREATE TABLE postausgang (id INTEGER PRIMARY KEY, konto INTEGER NOT NULL, entwurf TEXT NOT NULL, angelegt INTEGER NOT NULL, "
    "fehler TEXT, senden_um INTEGER NOT NULL DEFAULT 0)",
    # Which mails have a sealed copy on disk (the bytes are files, see _raw_path).
    "CREATE TABLE texte (konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, PRIMARY KEY (konto, postfach, uid))",
    "CREATE TABLE vormerkungen (id INTEGER PRIMARY KEY, konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, "
    "art TEXT NOT NULL, ziel TEXT, an INTEGER NOT NULL)",
    "CREATE TABLE blockiert (adresse TEXT PRIMARY KEY)",
    "CREATE TABLE stumm (verlauf TEXT PRIMARY KEY)",
    "CREATE TABLE kategorie_absender (adresse TEXT PRIMARY KEY, kategorie TEXT NOT NULL)",
    "CREATE TABLE nachfassen_erledigt (schluessel TEXT PRIMARY KEY)",
]


class MailStore:
    def __init__(self, key, folder=None, persist=True):
        """key: 32 bytes from the vault. persist=False: memory only (tests)."""
        self.key = key
        self.box = AESGCM(key)
        self.names = hmac.new(key, b"limail-dateinamen", hashlib.sha256).digest()
        self.folder = Path(folder) if folder else data_dir()
        self.persist = persist
        self.lock = threading.RLock()
        self.db = sqlite3.connect(":memory:", check_same_thread=False)
        self._dirty = False
        self._timer = None
        loaded = False
        if persist:
            self.folder.mkdir(parents=True, exist_ok=True)
            os.chmod(self.folder, 0o700)
            (self.folder / "texte").mkdir(exist_ok=True)
            path = self.folder / "mails.db.enc"
            if path.exists():
                self._load(path)
                loaded = True
        if not loaded:
            with self.lock:
                for statement in SCHEMA:
                    self.db.execute(statement)
                self.db.execute("PRAGMA user_version = 14")
                self._upgrade()

    # ---------- sealing ----------

    def seal(self, data, aad=b""):
        nonce = os.urandom(12)
        return MAGIC + nonce + self.box.encrypt(nonce, data, aad)

    def unseal(self, sealed, aad=b""):
        if not sealed.startswith(MAGIC):
            raise ValueError("not a LiMail file")
        n = len(MAGIC)
        return self.box.decrypt(sealed[n:n + 12], sealed[n + 12:], aad)

    def _load(self, path):
        try:
            data = self.unseal(path.read_bytes(), b"mails.db")
        except (InvalidTag, ValueError) as error:
            raise DatabaseLocked("Die Mail-Datenbank lässt sich mit dem Schlüssel aus dem Schlüsselbund nicht öffnen.") from error
        with self.lock:
            self.db.deserialize(data)
            self._upgrade()

    def _upgrade(self):
        version = self.db.execute("PRAGMA user_version").fetchone()[0]
        # Each version adds its steps here (never change old ones).
        if version < 15:
            # Verschlüsselung und Signatur (card a43b03f3): own S/MIME identities, certificates of others (from signed mails).
            self.db.execute("CREATE TABLE identitaeten (konto INTEGER PRIMARY KEY, zertifikat BLOB NOT NULL, schluessel BLOB NOT NULL)")
            self.db.execute("CREATE TABLE zertifikate (adresse TEXT PRIMARY KEY, pem BLOB NOT NULL, gesehen INTEGER NOT NULL)")
        if version < 16:
            # Newsletter-Werkstatt (card d716bc38): newsletters and recipient groups, as JSON (same as Android).
            self.db.execute("CREATE TABLE newsletter (id TEXT PRIMARY KEY, inhalt TEXT NOT NULL, geaendert INTEGER NOT NULL)")
            self.db.execute("CREATE TABLE gruppen (id TEXT PRIMARY KEY, inhalt TEXT NOT NULL)")
        if version < 17:
            # Konversation über jede bekannte Referenz (card d863895f): a mail is looked up by its Message-ID.
            self.db.execute("CREATE INDEX mails_nachricht ON mails (konto, message_id)")
        if version < 18:
            # Spam wie Apple (card f9219d89): Signale je Mail, und was der Nutzer mit „Spam“/„Kein Spam“ beigebracht hat
            self.db.execute("ALTER TABLE mails ADD COLUMN spam INTEGER NOT NULL DEFAULT 0")
            self.db.execute("CREATE TABLE spam_urteil (adresse TEXT PRIMARY KEY, spam INTEGER NOT NULL)")
        if version < 19:
            # Endgültig löschen nach Zeit (Michelle 25.10., card 06ad5f68): ab wann eine Mail in IHREM Postfach liegt –
            # INTERNALDATE bleibt beim Bewegen gleich, eine gelöschte Mail vom März wäre sonst nach „1 Tag“ sofort weg.
            # Was schon da ist, zählt ab jetzt.
            self.db.execute("ALTER TABLE mails ADD COLUMN gesehen INTEGER NOT NULL DEFAULT 0")
            self.db.execute("UPDATE mails SET gesehen = ?", (int(time.time() * 1000),))
        if version < VERSION:
            self.db.execute(f"PRAGMA user_version = {VERSION}")
        self.db.commit()

    def changed(self):
        """Something was written: saved a moment later (many quick changes become one write)."""
        if not self.persist:
            return
        with self.lock:
            self._dirty = True
            if self._timer is None:
                self._timer = threading.Timer(1.0, self.save)
                self._timer.daemon = True
                self._timer.start()

    def save(self):
        if not self.persist:
            return
        with self.lock:
            self._timer = None
            if not self._dirty:
                return
            self._dirty = False
            self.db.commit()
            data = self.db.serialize()
        sealed = self.seal(data, b"mails.db")
        path = self.folder / "mails.db.enc"
        tmp = path.with_suffix(".tmp")
        with open(tmp, "wb") as f:
            os.fchmod(f.fileno(), 0o600)
            f.write(sealed)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)

    def close(self):
        if self._timer:
            self._timer.cancel()
            self._timer = None
        self.save()

    def _exec(self, sql, args=(), many=False):
        with self.lock:
            cur = self.db.executemany(sql, args) if many else self.db.execute(sql, args)
            self.db.commit()
        self.changed()
        return cur

    def _rows(self, sql, args=()):
        with self.lock:
            return self.db.execute(sql, args).fetchall()

    # ---------- accounts ----------

    def add_account(self, name, email, imap, smtp):
        cur = self._exec("INSERT INTO konten (name, adresse, imap, smtp, aktiv) VALUES (?, ?, ?, ?, 1)",
                         (name, email, imap.encode(), smtp.encode()))
        return cur.lastrowid

    def accounts(self):
        return [Account(r[0], r[1], r[2], Server.decode(r[3]), Server.decode(r[4]), r[5] == 1, self.setting(f"beschreibung_{r[0]}"))
                for r in self._rows("SELECT id, name, adresse, imap, smtp, aktiv FROM konten ORDER BY id")]

    def set_description(self, account_id, description):
        """Apple's „Beschreibung“ (card 52d5c104); blank = back to the default."""
        self.set_setting(f"beschreibung_{account_id}", (description or "").strip())

    def account(self, account_id):
        return next((a for a in self.accounts() if a.id == account_id), None)

    def update_account(self, account_id, name=None, imap=None, smtp=None):
        a = self.account(account_id)
        if a:
            self._exec("UPDATE konten SET name = ?, imap = ?, smtp = ? WHERE id = ?",
                       (name if name is not None else a.name, (imap or a.imap).encode(), (smtp or a.smtp).encode(), account_id))

    def set_enabled(self, account_id, enabled):
        self._exec("UPDATE konten SET aktiv = ? WHERE id = ?", (1 if enabled else 0, account_id))

    def remove_account(self, account_id):
        with self.lock:
            for (box, uid) in self.db.execute("SELECT postfach, uid FROM texte WHERE konto = ?", (account_id,)).fetchall():
                self._drop_raw_file(account_id, box, uid)
            for table, column in (("mails", "konto"), ("postfaecher", "konto"), ("postausgang", "konto"), ("vormerkungen", "konto"),
                                  ("texte", "konto"), ("konten", "id")):
                self.db.execute(f"DELETE FROM {table} WHERE {column} = ?", (account_id,))
            self.db.commit()
        self.changed()

    # ---------- mailboxes ----------

    def set_mailboxes(self, account_id, boxes):
        """The server's list replaces ours; mails of vanished mailboxes go with them."""
        names = {b.name for b in boxes}
        with self.lock:
            for (old,) in self.db.execute("SELECT name FROM postfaecher WHERE konto = ?", (account_id,)).fetchall():
                if old not in names:
                    self._delete_mails("konto = ? AND postfach = ?", (account_id, old))
                    self.db.execute("DELETE FROM postfaecher WHERE konto = ? AND name = ?", (account_id, old))
            self.db.executemany("INSERT OR REPLACE INTO postfaecher (konto, name, rolle, ungelesen, gesamt) VALUES (?, ?, ?, ?, ?)",
                                [(account_id, b.name, b.role, b.unread, b.total) for b in boxes])
            self.db.commit()
        self.changed()

    def mailboxes(self, account_id):
        return [Mailbox(r[0], r[1], r[2], r[3]) for r in
                self._rows("SELECT name, rolle, ungelesen, gesamt FROM postfaecher WHERE konto = ? ORDER BY name", (account_id,))]

    def mailbox_of(self, account_id, role):
        """Das Postfach für eine Rolle: zuerst die eigene Wahl („Postfach-Verhalten“, card f9219d89), sonst das vom Server
        erkannte. „-“ heißt „Keine“ (nur beim Papierkorb: Gelöschtes geht sofort endgültig weg)."""
        wahl = self.setting(f"postfach_{role}_{account_id}")
        boxes = self.mailboxes(account_id)
        if wahl == "-":
            return None
        if wahl and any(b.name == wahl for b in boxes):
            return wahl
        return next((b.name for b in boxes if b.role == role), None)

    # ---------- mails ----------

    def put_headers(self, account_id, mailbox, headers):
        """New mails are added, known ones get the server's flags and date (their preview stays) – the date too, so rows
        from before the switch to INTERNALDATE (card 152271eb) fall into place. No INSERT OR REPLACE: that
        deletes the row without the delete trigger and would leave the search index stale."""
        account = self.account(account_id)
        own = " ".join((account.name or "").split()).lower() if account else ""
        with self.lock:
            for h in headers:
                if own and " " in own and any(" ".join(n.split()).lower() == own for n in h.to_names):
                    h.spam |= MEIN_NAME   # Apple: „die deinen vollständigen Namen als Empfänger verwenden“ (card f9219d89)
                thread = self._conversation_of(account_id, h)
                flags = (int(h.seen), int(h.flagged), _answered(h), json.dumps(h.cc), int(h.attachments), thread, h.flag_color,
                         h.category, h.date, h.spam)
                cur = self.db.execute("UPDATE mails SET gelesen = ?, markiert = ?, beantwortet = ?, kopie = ?, anhang = ?, "
                                      "verlauf = coalesce(?, verlauf), farbe = ?, kategorie = ?, datum = ?, spam = ? "
                                      "WHERE konto = ? AND postfach = ? AND uid = ?", flags + (account_id, mailbox, h.uid))
                if cur.rowcount == 0:
                    self.db.execute(f"INSERT OR IGNORE INTO mails ({COLUMNS}, gesehen) VALUES ({', '.join('?' * 22)})",
                                    (account_id, mailbox, h.uid, h.message_id, h.sender, h.sender_address, json.dumps(h.to), h.subject,
                                     h.date, int(h.seen), int(h.flagged), _answered(h), h.size, "", json.dumps(h.cc),
                                     int(h.attachments), thread, h.flag_color, 0, h.category, h.spam, int(time.time() * 1000)))
            self.db.commit()
        self.changed()

    def _conversation_of(self, account_id, h):
        """The conversation of a mail coming in (card d863895f, like Apple: any known reference counts). Its own guess is
        the first ID of References; if a mail it refers to is here, that mail's conversation wins – and conversations
        that began under another of its IDs (a cut References, an answer that came first) join it. Twin of
        MailStore.conversationOf; the caller holds the lock."""
        ids = list(dict.fromkeys(i for i in [h.thread] + list(getattr(h, "related", None) or []) if i and i != h.message_id))
        if not ids:
            return h.thread
        known = None
        for i in ids:
            row = self.db.execute("SELECT coalesce(verlauf, message_id) FROM mails WHERE konto = ? AND message_id = ? LIMIT 1",
                                  (account_id, i)).fetchone()
            if row:
                known = row[0]
                break
        known = known or h.thread
        if known is None:
            return None
        # Answers that came first carry this mail's own ID as their conversation – they join too.
        others = [i for i in ids + ([h.message_id] if h.message_id else []) if i != known]
        if others:
            self.db.execute(f"UPDATE mails SET verlauf = ? WHERE konto = ? AND verlauf IN ({', '.join('?' * len(others))})",
                            (known, account_id, *others))
        return known

    def remove_missing(self, account_id, mailbox, from_uid, present):
        """Mails the server no longer has (deleted elsewhere) – only among the UIDs we asked about."""
        with self.lock:
            gone = [uid for (uid,) in self.db.execute("SELECT uid FROM mails WHERE konto = ? AND postfach = ? AND uid >= ?",
                                                       (account_id, mailbox, from_uid)).fetchall() if uid not in present]
            for uid in gone:
                self._delete_mails("konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid))
            self.db.commit()
        if gone:
            self.changed()

    def _delete_mails(self, where, args):
        """A mail that goes takes its kept text along (caller holds the lock)."""
        for (account_id, box, uid) in self.db.execute(f"SELECT konto, postfach, uid FROM mails WHERE {where}", args).fetchall():
            if self.db.execute("DELETE FROM texte WHERE konto = ? AND postfach = ? AND uid = ?", (account_id, box, uid)).rowcount:
                self._drop_raw_file(account_id, box, uid)
        self.db.execute(f"DELETE FROM mails WHERE {where}", args)

    def remove_mail(self, account_id, mailbox, uid):
        """Gone from this mailbox right away (moved or deleted); the next sync brings it where it went."""
        # The kept text goes with it – held a moment in memory for an offline move's stand-in (card 0817df06).
        text = self.raw(account_id, mailbox, uid) if self.has_raw(account_id, mailbox, uid) else None
        if text is not None:
            removed = self.__dict__.setdefault("_last_removed", {})
            removed[(account_id, mailbox, uid)] = text
            while len(removed) > 20:
                removed.pop(next(iter(removed)))
        with self.lock:
            self._delete_mails("konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid))
            self.db.commit()
        self.changed()

    def set_subject(self, account_id, mailbox, uid, subject):
        """The real subject of an encrypted mail (protected headers) instead of the outer placeholder; changed() redraws."""
        self._exec("UPDATE mails SET betreff = ? WHERE konto = ? AND postfach = ? AND uid = ?", (subject, account_id, mailbox, uid))

    def set_preview(self, account_id, mailbox, uid, preview):
        self._exec("UPDATE mails SET vorschau = ? WHERE konto = ? AND postfach = ? AND uid = ?", (preview, account_id, mailbox, uid))

    def set_flag_color(self, account_id, mailbox, uid, color):
        self._exec("UPDATE mails SET markiert = 1, farbe = ? WHERE konto = ? AND postfach = ? AND uid = ?", (color, account_id, mailbox, uid))

    def set_flagged(self, account_id, mailbox, uid, flagged):
        self._exec("UPDATE mails SET markiert = ? WHERE konto = ? AND postfach = ? AND uid = ?", (int(flagged), account_id, mailbox, uid))

    def set_seen(self, account_id, mailbox, uid, seen):
        self._exec("UPDATE mails SET gelesen = ? WHERE konto = ? AND postfach = ? AND uid = ?", (int(seen), account_id, mailbox, uid))

    def set_all_seen(self, account_id, mailbox):
        """„Alle als gelesen markieren“ (card f9219d89): every mail of the mailbox here."""
        self._exec("UPDATE mails SET gelesen = 1 WHERE konto = ? AND postfach = ? AND gelesen = 0", (account_id, mailbox))

    def set_answered(self, account_id, mailbox, uid):
        self._exec("UPDATE mails SET beantwortet = beantwortet | 1 WHERE konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid))

    def set_forwarded(self, account_id, mailbox, uid):
        self._exec("UPDATE mails SET beantwortet = beantwortet | 2 WHERE konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid))

    @staticmethod
    def _stored(r):
        h = Header(uid=r[2], message_id=r[3], sender=r[4], sender_address=r[5], to=_addresses(r[6]), subject=r[7], date=r[8],
                   seen=r[9] == 1, flagged=r[10] == 1, answered=bool(r[11] & 1), forwarded=bool(r[11] & 2), size=r[12], cc=_addresses(r[14]),
                   attachments=r[15] == 1, thread=r[16], flag_color=r[17], category=r[19], spam=r[20])
        return Stored(r[0], r[1], h, r[13], r[18])

    @staticmethod
    def _where(boxes, prefix=""):
        return " OR ".join(f"({prefix}konto = ? AND {prefix}postfach = ?)" for _ in boxes), [x for b in boxes for x in b]

    def list(self, boxes, limit=500):
        """Newest first, over any set of mailboxes ("Alle Eingänge" passes every inbox). A due reminder puts the mail
        back on top at the time it came due (Apple: "Erinnern")."""
        if not boxes:
            return []
        where, args = self._where(boxes)
        now = int(time.time() * 1000)
        return [self._stored(r) for r in self._rows(
            f"SELECT {COLUMNS} FROM mails WHERE {where} ORDER BY CASE WHEN erinnern > 0 AND erinnern <= {now} THEN erinnern "
            f"ELSE datum END DESC, uid DESC LIMIT {int(limit)}", args)]

    def oldest_uid(self, account_id, mailbox):
        """The oldest server UID kept for a mailbox – where „Ältere nachladen“ goes on; one number, not every row
        (card 45ec0bca, twin of MailStore.oldestUid)."""
        row = self.db.execute("SELECT MIN(uid) FROM mails WHERE konto = ? AND postfach = ? AND uid > 0", (account_id, mailbox)).fetchone()
        return row[0] if row else None

    def get(self, account_id, mailbox, uid):
        rows = self._rows(f"SELECT {COLUMNS} FROM mails WHERE konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid))
        return self._stored(rows[0]) if rows else None

    def search(self, text, limit=200, boxes=None):
        """Full-text search over sender, subject and preview, newest first (card d3453ff7). Each word as a prefix."""
        # A typed word with dots, @, slashes or dashes inside is split like the index does, but as a phrase: „100/100“ finds
        # „100/100“, not every mail with a 100 in it (Michelle 07.10., f6474aa1).
        terms = []
        for typed in text.split():
            parts = [w for w in re.split(r"[^\w]+", typed) if w and w != "_"]
            if len(parts) == 1:
                terms.append(f"{parts[0]}*")
            elif parts:
                terms.append('"' + " ".join(parts) + '*"')
        if not terms:
            return []
        match = " ".join(terms)
        args = [match]
        within = ""
        if boxes:
            clause, more = self._where(boxes, "m.")
            within = f" AND ({clause})"
            args += more
        cols = ", ".join("m." + c.strip() for c in COLUMNS.split(","))
        try:
            return [self._stored(r) for r in self._rows(
                f"SELECT {cols} FROM mails m JOIN suche s ON s.docid = m.rowid WHERE suche MATCH ?{within} "
                f"ORDER BY m.datum DESC, m.uid DESC LIMIT {int(limit)}", args)]
        except sqlite3.OperationalError:
            return []

    # ---------- VIPs, remote content, settings ----------

    def vips(self):
        return dict(self._rows("SELECT adresse, name FROM vips ORDER BY name COLLATE NOCASE"))

    def set_vip(self, address, name, vip):
        key = address.strip().lower()
        if vip:
            self._exec("INSERT OR REPLACE INTO vips (adresse, name) VALUES (?, ?)", (key, name.strip() or key))
        else:
            self._exec("DELETE FROM vips WHERE adresse = ?", (key,))

    def remote_allowed(self, address):
        return bool(self._rows("SELECT 1 FROM bilder_erlaubt WHERE adresse = ?", (address.strip().lower(),)))

    def set_remote_allowed(self, address, allowed):
        key = address.strip().lower()
        if allowed:
            self._exec("INSERT OR REPLACE INTO bilder_erlaubt (adresse) VALUES (?)", (key,))
        else:
            self._exec("DELETE FROM bilder_erlaubt WHERE adresse = ?", (key,))

    def setting(self, key, default=None):
        rows = self._rows("SELECT wert FROM einstellungen WHERE schluessel = ?", (key,))
        return rows[0][0] if rows else default

    def set_setting(self, key, value):
        self._exec("INSERT OR REPLACE INTO einstellungen (schluessel, wert) VALUES (?, ?)", (key, str(value)))

    # ---------- Postausgang ----------

    def queue(self, account_id, draft, send_at=0):
        return self._exec("INSERT INTO postausgang (konto, entwurf, angelegt, senden_um) VALUES (?, ?, ?, ?)",
                          (account_id, draft, int(time.time() * 1000), send_at)).lastrowid

    def outbox(self):
        return [Queued(*r) for r in self._rows("SELECT id, konto, entwurf, fehler, senden_um FROM postausgang ORDER BY id")]

    def unqueue(self, queued_id):
        self._exec("DELETE FROM postausgang WHERE id = ?", (queued_id,))

    def set_queue_problem(self, queued_id, problem):
        self._exec("UPDATE postausgang SET fehler = ? WHERE id = ?", (problem, queued_id))

    # ---------- offline copies (sealed files) ----------

    def _raw_path(self, account_id, mailbox, uid):
        name = hmac.new(self.names, f"{account_id}\0{mailbox}\0{uid}".encode(), hashlib.sha256).hexdigest()
        return self.folder / "texte" / name

    def _drop_raw_file(self, account_id, mailbox, uid):
        self._memory_raw.pop((account_id, mailbox, uid), None)
        if self.persist:
            try:
                self._raw_path(account_id, mailbox, uid).unlink()
            except FileNotFoundError:
                pass

    @property
    def _memory_raw(self):
        if not hasattr(self, "_raws"):
            self._raws = {}
        return self._raws

    def put_raw(self, account_id, mailbox, uid, raw):
        if self.persist:
            path = self._raw_path(account_id, mailbox, uid)
            tmp = path.with_suffix(".tmp")
            with open(tmp, "wb") as f:
                os.fchmod(f.fileno(), 0o600)
                f.write(self.seal(raw, path.name.encode()))
            os.replace(tmp, path)
        else:
            self._memory_raw[(account_id, mailbox, uid)] = raw
        self._exec("INSERT OR REPLACE INTO texte (konto, postfach, uid) VALUES (?, ?, ?)", (account_id, mailbox, uid))

    def raw(self, account_id, mailbox, uid):
        if not self.persist:
            return self._memory_raw.get((account_id, mailbox, uid))
        path = self._raw_path(account_id, mailbox, uid)
        try:
            return self.unseal(path.read_bytes(), path.name.encode())
        except (OSError, InvalidTag, ValueError):
            return None

    def put_flags(self, account_id, mailbox, states):
        """Flags of known mails as the server has them now (card 4da1fc23) – the rest of each row stays as it is."""
        if not states:
            return
        with self.lock:
            for f in states:
                self.db.execute("UPDATE mails SET gelesen = ?, markiert = ?, beantwortet = ?, farbe = ? WHERE konto = ? AND postfach = ? AND uid = ?",
                                (int(f.seen), int(f.flagged), _answered(f), f.flag_color, account_id, mailbox, f.uid))
            self.db.commit()
        self.changed()

    def sizes(self, account_id, mailbox):
        """UID → size of every mail kept for a mailbox (card 4da1fc23): what a sync needs, without reading whole rows."""
        return {r[0]: r[1] for r in self._rows("SELECT uid, groesse FROM mails WHERE konto = ? AND postfach = ?", (account_id, mailbox))}

    def raw_uids(self, account_id, mailbox):
        """The UIDs whose whole mail is kept – one query instead of one has_raw per mail."""
        return {r[0] for r in self._rows("SELECT uid FROM texte WHERE konto = ? AND postfach = ?", (account_id, mailbox))}

    def has_raw(self, account_id, mailbox, uid):
        return bool(self._rows("SELECT 1 FROM texte WHERE konto = ? AND postfach = ? AND uid = ?", (account_id, mailbox, uid)))

    # ---------- actions waiting for a connection ----------

    def queue_action(self, account_id, mailbox, uid, kind, target=None, on=False):
        return self._exec("INSERT INTO vormerkungen (konto, postfach, uid, art, ziel, an) VALUES (?, ?, ?, ?, ?, ?)",
                          (account_id, mailbox, uid, kind, target, int(on))).lastrowid

    def pending_action(self, action_id):
        rows = self._rows("SELECT id, konto, postfach, uid, art, ziel, an FROM vormerkungen WHERE id = ?", (action_id,))
        return Pending(*rows[0][:6], rows[0][6] == 1) if rows else None

    def retarget(self, action_id, target):
        self._exec("UPDATE vormerkungen SET ziel = ? WHERE id = ?", (target, action_id))

    def kept_text(self, mail):
        key = (mail.account, mail.mailbox, mail.header.uid)
        text = self.raw(*key) if self.has_raw(*key) else None
        return text if text is not None else self.__dict__.get("_last_removed", {}).pop(key, None)

    def place_stand_in(self, mail, target, action_id, text=None):
        """Moved while offline (card 0817df06): like Apple the mail shows in its new place at once – a stand-in with
        uid = -action (server UIDs are positive) and its kept text, until the sync brings the real one."""
        text = self.kept_text(mail) if text is None else text
        uid = -action_id
        self.put_headers(mail.account, target, [replace(mail.header, uid=uid)])
        self.set_preview(mail.account, target, uid, mail.preview)
        if text is not None:
            self.put_raw(mail.account, target, uid, text)

    def remove_stand_in(self, account_id, action_id):
        with self.lock:
            self._delete_mails("konto = ? AND uid = ?", (account_id, -action_id))
            self.db.commit()
        self.changed()

    def restore(self, mail, pending):
        """Back to where it is on the server: the mail as it was (the stand-in goes)."""
        text = self.kept_text(mail)
        self.put_headers(mail.account, pending.mailbox, [replace(mail.header, uid=pending.uid)])
        self.set_preview(mail.account, pending.mailbox, pending.uid, mail.preview)
        if text is not None:
            self.put_raw(mail.account, pending.mailbox, pending.uid, text)
        self.remove_stand_in(mail.account, pending.id)

    def pending(self, account_id):
        return [Pending(r[0], r[1], r[2], r[3], r[4], r[5], r[6] == 1) for r in
                self._rows("SELECT id, konto, postfach, uid, art, ziel, an FROM vormerkungen WHERE konto = ? ORDER BY id", (account_id,))]

    def done(self, action_id):
        self._exec("DELETE FROM vormerkungen WHERE id = ?", (action_id,))

    # ---------- attachments of mails being written (sealed files) ----------

    def _attachment_path(self, attachment_id):
        name = hmac.new(self.names, b"anhang\0" + attachment_id.encode(), hashlib.sha256).hexdigest()
        return self.folder / "texte" / ("a" + name)

    def put_attachment(self, attachment_id, data):
        if not self.persist:
            self._memory_raw[("anhang", attachment_id)] = data
            return
        path = self._attachment_path(attachment_id)
        with open(path, "wb") as f:
            os.fchmod(f.fileno(), 0o600)
            f.write(self.seal(data, path.name.encode()))

    def attachment(self, attachment_id):
        if not self.persist:
            return self._memory_raw.get(("anhang", attachment_id))
        path = self._attachment_path(attachment_id)
        try:
            return self.unseal(path.read_bytes(), path.name.encode())
        except (OSError, InvalidTag, ValueError):
            return None

    def remove_attachment(self, attachment_id):
        self._memory_raw.pop(("anhang", attachment_id), None)
        if self.persist:
            try:
                self._attachment_path(attachment_id).unlink()
            except FileNotFoundError:
                pass

    # ---------- people, conversations ----------

    def suggestions(self, typed, limit=6):
        """Adressen vorschlagen (card 91a6adad): only from mails on the computer; people written to often come first."""
        t = typed.strip().lower()
        if not t:
            return []
        counts, names = {}, {}

        def note(name, address, weight):
            a = address.strip().lower()
            if "@" not in a:
                return
            counts[a] = counts.get(a, 0) + weight
            if name.strip() and "@" not in name:
                names.setdefault(a, name.strip())
        like = f"%{t}%"
        for name, address in self._rows("SELECT absender, absender_adresse FROM mails WHERE lower(absender) LIKE ? OR "
                                        "lower(absender_adresse) LIKE ?", (like, like)):
            note(name, address, 1)
        for account_id, box in self._rows("SELECT konto, name FROM postfaecher WHERE rolle = 'SENT'"):
            for (to,) in self._rows("SELECT an FROM mails WHERE konto = ? AND postfach = ? AND lower(an) LIKE ?", (account_id, box, like)):
                for a in json.loads(to):
                    note("", a, 3)
        # Like Apple (card 8d63ae6d): every typed word must begin a word of the name or the address – „er“ finds Erna, not Bernd.
        typed_words = t.split()

        def words(a):
            return [w for w in re.split(r"[\s,.()\"']+", names.get(a, "").lower()) + re.split(r"[@._+\-]+", a) if w]

        def fits(a):
            w = words(a)
            return all(any(x.startswith(typed_word) for x in w) for typed_word in typed_words)

        def at_start(a):
            return a.startswith(t) or names.get(a, "").lower().startswith(t)
        hits = [(a, n) for a, n in counts.items() if fits(a)]
        hits.sort(key=lambda x: (not at_start(x[0]), -x[1], x[0]))
        return [Person(names.get(a, ""), a) for a, _n in hits[:limit]]

    def name_of(self, address):
        """The name the mails here give this address (as sender), else nothing."""
        rows = self._rows("SELECT absender FROM mails WHERE lower(absender_adresse) = ? AND absender != '' ORDER BY datum DESC LIMIT 1",
                          (address.lower(),))
        return rows[0][0] if rows and "@" not in rows[0][0] else ""

    def people(self, limit=500):
        """Everyone LiMail knows from the mails on this computer (senders, and whom one wrote to) – for filling a group."""
        seen = {}
        for name, address in self._rows("SELECT absender, absender_adresse FROM mails ORDER BY datum DESC"):
            if "@" in address and address.lower() not in seen:
                seen[address.lower()] = (name if name and "@" not in name else "", address)
        for account_id, box in self._rows("SELECT konto, name FROM postfaecher WHERE rolle = 'SENT'"):
            for (to,) in self._rows("SELECT an FROM mails WHERE konto = ? AND postfach = ?", (account_id, box)):
                for a in json.loads(to):
                    seen.setdefault(a.lower(), ("", a))
        return [Person(n, a) for n, a in list(seen.values())[:limit]]

    def conversation_in(self, account_id, mailbox, thread):
        """A conversation's mails in one mailbox – every copy (card 060c36a4: a mail sent to oneself is in Inbox and Sent
        with the same Message-ID; conversation() keeps one, so moving it from here missed the other)."""
        return [self._stored(r) for r in self._rows(
            f"SELECT {COLUMNS} FROM mails WHERE konto = ? AND postfach = ? AND (verlauf = ? OR message_id = ?) ORDER BY datum",
            (account_id, mailbox, thread, thread))]

    def conversation(self, account_id, thread):
        """A whole conversation across the account's mailboxes, oldest first; copies (same Message-ID) once."""
        seen, out = set(), []
        for r in self._rows(f"SELECT {COLUMNS} FROM mails WHERE konto = ? AND (verlauf = ? OR message_id = ?) ORDER BY datum",
                            (account_id, thread, thread)):
            m = self._stored(r)
            key = m.header.message_id or f"{m.mailbox}/{m.header.uid}"
            if key not in seen:
                seen.add(key)
                out.append(m)
        return out

    def thread_sizes(self, account_id):
        return dict(self._rows("SELECT verlauf, COUNT(DISTINCT coalesce(message_id, postfach || uid)) FROM mails WHERE konto = ? "
                               "AND verlauf IS NOT NULL GROUP BY verlauf", (account_id,)))

    def sender_categories(self):
        return dict(self._rows("SELECT adresse, kategorie FROM kategorie_absender"))

    def set_sender_category(self, address, category):
        self._exec("INSERT OR REPLACE INTO kategorie_absender (adresse, kategorie) VALUES (?, ?)", (address.strip().lower(), category))

    def follow_ups_done(self):
        return {r[0] for r in self._rows("SELECT schluessel FROM nachfassen_erledigt")}

    def set_follow_up_done(self, key):
        self._exec("INSERT OR IGNORE INTO nachfassen_erledigt (schluessel) VALUES (?)", (key,))

    def by_message_id(self, message_id):
        bare = message_id.strip("<> ")
        rows = self._rows(f"SELECT {COLUMNS} FROM mails WHERE message_id = ? OR message_id = ? ORDER BY datum DESC LIMIT 1",
                          (f"<{bare}>", bare))
        return self._stored(rows[0]) if rows else None

    # ---------- Spam (card f9219d89) ----------

    def spam_urteil(self, address):
        """True (der Nutzer sagte „Spam“), False („Kein Spam“) oder None (nichts gelernt) für einen Absender."""
        rows = self._rows("SELECT spam FROM spam_urteil WHERE adresse = ?", ((address or "").strip().lower(),))
        return bool(rows[0][0]) if rows else None

    def set_spam_urteil(self, address, spam):
        key = (address or "").strip().lower()
        if key:
            self._exec("INSERT OR REPLACE INTO spam_urteil (adresse, spam) VALUES (?, ?)", (key, int(spam)))

    def geschrieben_an(self, address):
        """Hat man von hier aus schon einmal an diese Adresse geschrieben (liegt eine Mail an sie in „Gesendet“)?"""
        key = (address or "").strip().lower()
        if not key:
            return False
        rows = self._rows("SELECT 1 FROM mails m JOIN postfaecher p ON p.konto = m.konto AND p.name = m.postfach "
                          "WHERE p.rolle = 'SENT' AND lower(m.an) LIKE ? LIMIT 1", (f'%"{key}"%',))
        return bool(rows)

    def spam_vergessen(self):
        """„Zurücksetzen“ (Apple): alles Gelernte weg."""
        self._exec("DELETE FROM spam_urteil")

    def clear_mailbox(self, account_id, mailbox):
        """Alle Zeilen eines Postfachs weg (neue UIDVALIDITY); die Texte gehen per Trigger mit."""
        self._exec("DELETE FROM mails WHERE konto = ? AND postfach = ?", (account_id, mailbox))

    def seen_before(self, account_id, mailbox, before_ms):
        """UIDs der Mails, die LiMail vor [before_ms] zuerst in diesem Postfach gesehen hat (card 06ad5f68)."""
        return [r[0] for r in self._rows("SELECT uid FROM mails WHERE konto = ? AND postfach = ? AND gesehen > 0 AND gesehen < ?",
                                          (account_id, mailbox, before_ms))]

    def spam_stand(self):
        """Alles, wovon „Spam markiert“ und „Blockiert markiert“ abhängen – ändert es sich, zeichnet die Liste neu."""
        keys = ("spam_filter", "spam_aktion", "spam_kopf_vertrauen", "blockiert_filter", "blockiert_aktion")
        return (tuple(self.setting(k) for k in keys), tuple(self._rows("SELECT adresse, spam FROM spam_urteil ORDER BY adresse")),
                tuple(sorted(self.blocked())))

    def set_spam_signale(self, account_id, mailbox, uid, signale):
        self._exec("UPDATE mails SET spam = ? WHERE konto = ? AND postfach = ? AND uid = ?", (signale, account_id, mailbox, uid))

    def blocked(self):
        return {r[0] for r in self._rows("SELECT adresse FROM blockiert")}

    def set_blocked(self, address, blocked):
        key = address.strip().lower()
        if blocked:
            self._exec("INSERT OR REPLACE INTO blockiert (adresse) VALUES (?)", (key,))
        else:
            self._exec("DELETE FROM blockiert WHERE adresse = ?", (key,))

    def set_reminder(self, account_id, mailbox, uid, at):
        self._exec("UPDATE mails SET erinnern = ? WHERE konto = ? AND postfach = ? AND uid = ?", (at, account_id, mailbox, uid))

    def reminded(self):
        return [self._stored(r) for r in self._rows(f"SELECT {COLUMNS} FROM mails WHERE erinnern > 0 ORDER BY erinnern")]

    def muted(self):
        return {r[0] for r in self._rows("SELECT verlauf FROM stumm")}

    def watched(self):
        """„Benachrichtige mich“ (card 8224053e): conversations whose replies always notify – kept as a setting, one per line."""
        return {t for t in (self.setting("benachrichtigen") or "").split("\n") if t}

    def set_watched(self, thread, on):
        threads = self.watched() | {thread} if on else self.watched() - {thread}
        self.set_setting("benachrichtigen", "\n".join(sorted(threads)))

    def set_muted(self, thread, muted):
        if muted:
            self._exec("INSERT OR REPLACE INTO stumm (verlauf) VALUES (?)", (thread,))
        else:
            self._exec("DELETE FROM stumm WHERE verlauf = ?", (thread,))

    # ---------- Verschlüsselung und Signatur (card a43b03f3) ----------

    def identity(self, account_id):
        rows = self._rows("SELECT zertifikat, schluessel FROM identitaeten WHERE konto = ?", (account_id,))
        return (bytes(rows[0][0]), bytes(rows[0][1])) if rows else None

    def set_identity(self, account_id, cert_pem, key_pem):
        if cert_pem is None:
            self._exec("DELETE FROM identitaeten WHERE konto = ?", (account_id,))
        else:
            self._exec("INSERT OR REPLACE INTO identitaeten (konto, zertifikat, schluessel) VALUES (?, ?, ?)", (account_id, cert_pem, key_pem))

    def certificate(self, address):
        rows = self._rows("SELECT pem FROM zertifikate WHERE adresse = ?", (address.strip().lower(),))
        return bytes(rows[0][0]) if rows else None

    def remember_certificate(self, address, pem):
        self._exec("INSERT OR REPLACE INTO zertifikate (adresse, pem, gesehen) VALUES (?, ?, ?)",
                   (address.strip().lower(), pem, int(time.time() * 1000)))

    def certificates(self):
        return [(a, bytes(p)) for a, p in self._rows("SELECT adresse, pem FROM zertifikate ORDER BY adresse")]

    def forget_certificate(self, address):
        self._exec("DELETE FROM zertifikate WHERE adresse = ?", (address.strip().lower(),))

    # ---------- Newsletter-Werkstatt (card d716bc38) ----------

    def newsletters(self):
        return [r[0] for r in self._rows("SELECT inhalt FROM newsletter ORDER BY geaendert DESC")]

    def save_newsletter(self, newsletter_id, content):
        self._exec("INSERT OR REPLACE INTO newsletter (id, inhalt, geaendert) VALUES (?, ?, ?)", (newsletter_id, content, int(time.time() * 1000)))

    def delete_newsletter(self, newsletter_id):
        self._exec("DELETE FROM newsletter WHERE id = ?", (newsletter_id,))

    def groups(self):
        return [r[0] for r in self._rows("SELECT inhalt FROM gruppen")]

    def save_group(self, group_id, content):
        self._exec("INSERT OR REPLACE INTO gruppen (id, inhalt) VALUES (?, ?)", (group_id, content))

    def delete_group(self, group_id):
        self._exec("DELETE FROM gruppen WHERE id = ?", (group_id,))

    def unread(self, account_id, mailbox):
        return self._rows("SELECT COUNT(*) FROM mails WHERE konto = ? AND postfach = ? AND gelesen = 0", (account_id, mailbox))[0][0]


def stored_with(mail, **header_changes):
    return replace(mail, header=replace(mail.header, **header_changes))
