"""Talks IMAP and SMTP with the user's own servers – nothing else: no proxy, no push service, no LiMail server.
Twin of MailClient.kt. Blocking calls – run them off the main thread.

Fetching never marks a mail read by itself (BODY.PEEK); LiMail sets \\Seen on purpose."""

import email.utils
from datetime import datetime, timezone
import imaplib
import re
import smtplib
import socket
import ssl
import threading
from contextlib import contextmanager
from dataclasses import dataclass, field
from email import message_from_bytes, policy
from email.header import Header as MimeHeader, decode_header, make_header

from . import category as categories
from . import imapwire, trust
from .discovery import PLAIN, SSL, STARTTLS

TIMEOUT = 30
# The name LiMail greets an SMTP server with (EHLO): never the computer's own – servers write it into the „Received“ line
# of every mail (Wertekompass, card e87da5a5). An address literal is what RFC 5321 allows when there is no public name.
EHLO_NAME = "[127.0.0.1]"
INBOX, DRAFTS, SENT, JUNK, TRASH, ARCHIVE, OTHER = "INBOX", "DRAFTS", "SENT", "JUNK", "TRASH", "ARCHIVE", "OTHER"
# Apple Mail keeps the flag colour as three IMAP keywords – the same here, so both apps show the same colour.
COLOR_BITS = ("$MailFlagBit0", "$MailFlagBit1", "$MailFlagBit2")
HEADER_FIELDS = ("FROM TO CC SUBJECT DATE MESSAGE-ID REFERENCES IN-REPLY-TO LIST-UNSUBSCRIBE LIST-ID PRECEDENCE "
                 "AUTO-SUBMITTED X-SPAM-FLAG X-SPAM-STATUS X-SPAM")

# Spam-Signale einer Mail (card f9219d89, Apple: „Mail-Header für Spam vertrauen“) – bitweise, entschieden wird im Modell
SPAM_KOPF = 1        # der Server sagt Spam (X-Spam-Flag: YES, X-Spam-Status: Yes, X-Spam: yes – SpamAssassin, rspamd, Stalwart)
SPAM_WORT = 2        # IMAP-Schlüsselwort $Junk (Apple Mail, Thunderbird, Gmail)
KEIN_SPAM_WORT = 4   # $NotJunk: jemand hat „Kein Spam“ gesagt, auf irgendeinem Gerät
MEIN_NAME = 8        # an den vollständigen Namen des Accounts adressiert (Apples dritte Ausnahme; gesetzt beim Speichern)


def spam_signale(msg, flags_lower):
    signale = 0
    ja = lambda wert: str(wert or "").strip().lower().startswith(("yes", "true", "1"))
    if ja(msg.get("X-Spam-Flag")) or ja(msg.get("X-Spam-Status")) or ja(msg.get("X-Spam")):
        signale |= SPAM_KOPF
    if flags_lower & {"$junk", "junk"}:
        signale |= SPAM_WORT
    if flags_lower & {"$notjunk", "notjunk", "nonjunk", "$nonjunk"}:
        signale |= KEIN_SPAM_WORT
    return signale


@dataclass
class Header:
    """One mail as the list shows it (card ba83cec1) – the body is loaded only when opened."""
    uid: int
    message_id: str | None
    sender: str                # display name, else the address
    sender_address: str
    to: list
    subject: str
    date: int                  # ms since 1970, like Android
    seen: bool
    flagged: bool
    answered: bool
    size: int
    cc: list = field(default_factory=list)
    attachments: bool = False
    thread: str | None = None
    flag_color: int = 0        # Apple's numbering: 0 red, 1 orange, 2 yellow, 3 green, 4 blue, 5 purple, 6 grey
    category: str = categories.PRIMARY
    # Every Message-ID it refers to (In-Reply-To, then References from the newest back) – not kept; the store finds the
    # conversation by any it knows (card d863895f: a mail whose References were cut lost the first one and stood alone).
    related: list = field(default_factory=list)
    forwarded: bool = False    # keyword $Forwarded, as Apple Mail and Thunderbird set it (card ba83cec1)
    spam: int = 0              # Spam-Signale (SPAM_KOPF | SPAM_WORT | KEIN_SPAM_WORT | MEIN_NAME), card f9219d89
    to_names: list = field(default_factory=list)   # die Namen im An-Feld – nicht gespeichert, nur für MEIN_NAME


@dataclass
class FlagState:
    """What a mail's flags say now – for mails already kept, without fetching their headers again (card 4da1fc23)."""
    uid: int
    seen: bool
    flagged: bool
    answered: bool
    forwarded: bool
    flag_color: int


@dataclass
class Mailbox:
    name: str
    role: str
    unread: int
    total: int
    # Only a view of mails that live elsewhere – Gmail's „Alle Nachrichten“, „Wichtig“, „Markiert“ (\All, \Important,
    # \Flagged): synced seldom (card 761bc242). Known from LIST only, not kept.
    virtual: bool = False


@dataclass
class BoxStatus:
    """One mailbox's STATUS (card 761bc242, twin of MailClient.BoxStatus). counts changes with every new, gone or read
    mail – per mailbox, also at Gmail, whose HIGHESTMODSEQ (modseq, 0 without CONDSTORE) counts for the whole account."""
    total: int
    unread: int
    uid_next: int
    uid_validity: int
    modseq: int

    @property
    def counts(self):
        return f"{self.total}/{self.unread}/{self.uid_next}/{self.uid_validity}"


class LoginFailed(Exception):
    pass


class MailGone(Exception):
    """The mail is no longer on the server (deleted or moved elsewhere)."""


class NoConnection(Exception):
    """The server could not be reached at all (no network, no DNS, timeout) – worth trying again later."""

    def __init__(self, cause, reason=None):
        super().__init__(str(cause))
        self.reason = reason

    @staticmethod
    def is_cause(error):
        return isinstance(error, (socket.gaierror, ConnectionError, TimeoutError, socket.timeout, OSError)) and \
            not isinstance(error, (ssl.SSLError, ssl.CertificateError))



def _logout(conn):
    try:
        conn.logout()
    except Exception:
        pass

def role(name, attributes=()):
    """Special-use attributes (RFC 6154) first, then the usual names in several languages."""
    if name.upper() == "INBOX":
        return INBOX
    a = {x.lower() for x in attributes}
    for flag, r in (("\\drafts", DRAFTS), ("\\sent", SENT), ("\\junk", JUNK), ("\\trash", TRASH), ("\\archive", ARCHIVE)):
        if flag in a:
            return r
    leaf = re.split(r"[/.]", name)[-1].lower()
    if leaf in ("drafts", "entwürfe", "entwurf", "brouillons"):
        return DRAFTS
    if leaf in ("sent", "sent items", "sent messages", "gesendet", "gesendete objekte", "envoyés", "messages envoyés"):
        return SENT
    if leaf in ("junk", "spam", "junk e-mail", "werbung", "indésirables"):
        return JUNK
    if leaf in ("trash", "deleted items", "deleted messages", "papierkorb", "gelöschte objekte", "corbeille"):
        return TRASH
    if leaf in ("archive", "archiv", "archives"):
        return ARCHIVE
    return OTHER


def _bytes_text(data, charset):
    """Raw 8-bit bytes in a header (no RFC 2047 – against the rules but common): UTF-8 if they are, else Windows-1252,
    like Apple, instead of „���“ (Michelle's broken test mail 07.10.)."""
    if charset and charset.lower() not in ("unknown-8bit", "us-ascii", "ascii"):
        try:
            return data.decode(charset, "replace")
        except LookupError:
            pass
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return data.decode("cp1252", "replace")


def text_of(value):
    """A header value in plain words (RFC 2047 decoded)."""
    if value is None:
        return ""
    try:
        parts = decode_header(value if isinstance(value, MimeHeader) else str(value))
        if any(cs in (None, "unknown-8bit") and isinstance(chunk, bytes) and any(b > 127 for b in chunk) for chunk, cs in parts):
            return "".join(_bytes_text(chunk, cs) if isinstance(chunk, bytes) else chunk for chunk, cs in parts).strip()
        return str(make_header(parts)).strip()
    except Exception:
        return str(value).strip()


_ID = re.compile(r"<[^<>\s]+>")


def thread_of(headers):
    """The conversation (card 41202ed2): first Message-ID of References, else what it answers, else its own."""
    refs = _ID.findall(headers.get("References", "") or "")
    reply = _ID.findall(headers.get("In-Reply-To", "") or "")
    own = (headers.get("Message-ID") or "").strip() or None
    return refs[0] if refs else reply[0] if reply else own


def related_of(headers):
    """What it answers first, then References from the newest back (card d863895f, twin of MailClient.relatedOf)."""
    refs = _ID.findall(headers.get("References", "") or "")
    reply = _ID.findall(headers.get("In-Reply-To", "") or "")[:1]
    return list(dict.fromkeys(reply + refs[::-1]))


def without_bcc(raw):
    """The bytes without any Bcc or Resent-Bcc header line (folded ones too, and the old „Bcc :“ of RFC 5322 §4.5.3 – Michelle
    25.10.) – the body stays byte for byte."""
    cut = re.search(rb"\r?\n\r?\n", raw)
    head, rest = (raw[:cut.start()], raw[cut.start():]) if cut else (raw, b"")
    lines = re.split(rb"\r?\n(?![ \t])", head)
    kept = [line for line in lines if not re.match(rb"(?i)(resent-)?bcc[ \t]*:", line)]
    if len(kept) == len(lines):
        return raw
    newline = b"\r\n" if b"\r\n" in head else b"\n"
    return newline.join(kept) + rest


def addresses(value):
    return [a for _n, a in email.utils.getaddresses([text_of(value)]) if a]


class _IMAP4(imaplib.IMAP4):
    pass


def _uids(spec):
    """An IMAP UID set ("3,5:7") as a list in its order."""
    out = []
    for part in spec.split(","):
        a, _sep, b = part.partition(":")
        out += list(range(int(a), int(b) + 1)) if b else [int(a)]
    return out


def _copyuid(conn):
    """{old uid: new uid} from the last COPYUID response code (RFC 4315), or {} when the server sent none."""
    moved = {}
    for data in conn.untagged_responses.pop("COPYUID", None) or []:
        parts = (data.decode() if isinstance(data, bytes) else str(data)).split()
        if len(parts) == 3:
            try:
                moved.update(zip(_uids(parts[1]), _uids(parts[2])))
            except ValueError:
                pass
    return moved


class MailClient:
    def __init__(self, imap, smtp, password, token=None):
        """token: a function giving an OAuth access token (card a6a0b680) – then XOAUTH2 instead of the password."""
        self.imap, self.smtp, self.password, self.token = imap, smtp, password, token
        self._held_lock = threading.RLock()

    # ---------- IMAP ----------

    def _connect_imap(self):
        s = self.imap
        try:
            if s.security == SSL:
                conn = imaplib.IMAP4_SSL(s.host, s.port, ssl_context=trust.context(s.pin), timeout=TIMEOUT)
            else:
                conn = imaplib.IMAP4(s.host, s.port, timeout=TIMEOUT)
                if s.security == STARTTLS:
                    conn.starttls(trust.context(s.pin))   # required, never optional
            if s.security != PLAIN:
                trust.check(conn.sock, s.host, s.pin)
        except ssl.SSLCertVerificationError:
            raise trust.UntrustedServer(s.host, self._certificate(s, "imap"))
        except (trust.UntrustedServer, ssl.SSLError):
            raise
        except OSError as error:
            raise NoConnection(error) from error
        try:
            if self.token is not None:
                from .oauth import OAuthError, xoauth2
                try:
                    access = self.token()
                except OAuthError as error:
                    raise LoginFailed(str(error)) from error
                sent = []

                def answer(_challenge):
                    # A refused XOAUTH2 comes back as a challenge with the reason; the reply to that must be empty.
                    sent.append(1)
                    return xoauth2(s.username, access).encode() if len(sent) == 1 else b""
                conn.authenticate("XOAUTH2", answer)
            else:
                conn.login(s.username, self.password)
        except imaplib.IMAP4.error as error:
            try:
                conn.shutdown()
            except Exception:
                pass
            raise LoginFailed(str(error)) from error
        return conn

    @staticmethod
    def _certificate(server, protocol):
        try:
            return trust.fetch_certificate(server.host, server.port, protocol if server.security == STARTTLS else None)
        except Exception:
            return b""

    _shared = None     # the connection [connected] keeps open
    _keeping = False   # inside [connected]: commands use [_shared] instead of signing in again

    @contextmanager
    def session(self):
        """One connection for several commands; logged out afterwards. Inside [connected] it is the one kept open."""
        if self._keeping:
            if self._shared is None:
                self._shared = self._connect_imap()   # the kept one broke before: sign in once more, then keep that
            try:
                yield self._shared
            except (imaplib.IMAP4.abort, OSError):
                # Card e6cda92e: the line dropped mid-sync. Not retried (a MOVE or APPEND might have gone through);
                # the next command signs in once and the rest of the sync keeps that – not one sign-in per command.
                dead, self._shared = self._shared, None
                _logout(dead)
                raise
            return
        conn = self._connect_imap()
        try:
            yield conn
        finally:
            _logout(conn)

    @contextmanager
    def connected(self):
        """One sign-in for a whole sync – twin of Android's connected(): before, every command signed in again
        (six logins per check, over 2,000 a day on the test server, 07.10.). Nested use keeps the open one.
        One thread per instance: imaplib connections are not thread-safe, and nothing here locks.
        Never run idle() inside: it would hold the kept connection for as long as it waits."""
        if self._keeping:
            yield
            return
        self._shared = self._connect_imap()   # signs in now, so a wrong password fails before any command
        self._keeping = True
        try:
            yield
        finally:
            self._keeping = False
            dead, self._shared = self._shared, None
            if dead is not None:
                _logout(dead)

    def held(self, work):
        """The reader's line (card 0762c67c, twin of MailClient.held): stays open between commands while the app is open –
        opening a mail is then one FETCH instead of TLS and sign-in. A line kept long may have been closed by the server
        meanwhile: then once more on a fresh one (reading and flags are safe to repeat). Locked: the app reads from
        several threads. release() closes it."""
        with self._held_lock:
            reused = self._shared is not None
            if not reused:
                self._shared = self._connect_imap()   # signs in now: a wrong password fails before the first command
            self._keeping = True
            try:
                return work()
            except (imaplib.IMAP4.abort, OSError):
                if reused:
                    return work()
                raise

    @property
    def holding(self):
        """Whether held() has a line open now – otherwise the next command signs in first."""
        return self._shared is not None

    def release(self):
        """Closes what held() kept open (the app is idle)."""
        with self._held_lock:
            self._keeping = False
            dead, self._shared = self._shared, None
            if dead is not None:
                _logout(dead)

    def verify(self):
        """Like Apple's "Weiter" in Add Account: sign in to IMAP and SMTP, send nothing."""
        with self.session():
            pass
        smtp = self._connect_smtp()
        try:
            smtp.quit()
        except Exception:
            pass

    def capabilities(self, conn):
        return {c.upper() for c in conn.capabilities}

    def mailboxes(self):
        """Every mailbox with its counts: LIST, then a STATUS for each."""
        with self.connected():
            names = self.mailbox_names()
            status = self.statuses([b.name for b in names])
            return [Mailbox(b.name, b.role, status[b.name].unread, status[b.name].total) if b.name in status else b for b in names]

    def mailbox_names(self):
        """LIST alone – which mailboxes there are and their roles, no counts (card 761bc242: asked for seldom)."""
        with self.session() as conn:
            typ, data = conn.list()
            boxes = []
            for line in data or []:
                if not line:
                    continue
                parts = imapwire.parse([line])
                if len(parts) < 3 or not isinstance(parts[0], list):
                    continue
                attributes = [a.decode() for a in parts[0] if isinstance(a, bytes)]
                if any(a.lower() == "\\noselect" or a.lower() == "\\nonexistent" for a in attributes):
                    continue
                name = imapwire.decode_utf7(parts[2] if isinstance(parts[2], bytes) else b"")
                virtual = any(a.lower() in ("\\all", "\\important", "\\flagged") for a in attributes)
                boxes.append(Mailbox(name, role(name, attributes), 0, 0, virtual))
            return boxes

    def statuses(self, names):
        """{name: BoxStatus} – one STATUS each; a mailbox the server refuses is left out. (Android sends them all at once;
        imaplib waits for each answer.)"""
        if not names:
            return {}
        with self.session() as conn:
            condstore = "CONDSTORE" in self.capabilities(conn)
            items = "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY HIGHESTMODSEQ)" if condstore else "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY)"
            out = {}
            for name in names:
                typ, status = conn.status(imapwire.quote(name), items)
                if typ != "OK" or not status or not status[0]:
                    continue
                found = {k.decode().upper(): int(v) for k, v in re.findall(rb"([A-Za-z]+) (\d+)", status[0].rsplit(b"(", 1)[-1])}
                out[name] = BoxStatus(found.get("MESSAGES", 0), found.get("UNSEEN", 0), found.get("UIDNEXT", 0),
                                      found.get("UIDVALIDITY", 0), found.get("HIGHESTMODSEQ", 0))
            return out

    def changed_since(self, mailbox, modseq):
        """Flags changed since modseq (CONDSTORE: UID FETCH 1:* (FLAGS) (CHANGEDSINCE …)) – usually none, a few bytes."""
        with self.session() as conn:
            self._select(conn, mailbox)
            typ, data = conn.uid("FETCH", "1:*", f"(UID FLAGS) (CHANGEDSINCE {int(modseq)})")
            return [self._flag_state(item) for item in imapwire.fetch_items(data or []) if item.get(b"UID") is not None]

    @staticmethod
    def _flag_state(item):
        lower = {(f.decode() if isinstance(f, bytes) else "").lower() for f in item.get(b"FLAGS") or []}
        return FlagState(int(item[b"UID"]), "\\seen" in lower, "\\flagged" in lower, "\\answered" in lower,
                         "$forwarded" in lower, min(sum(1 << i for i, k in enumerate(COLOR_BITS) if k.lower() in lower), 6))

    def _select(self, conn, mailbox, readonly=True):
        typ, data = conn.select(imapwire.quote(mailbox), readonly=readonly)
        if typ != "OK":
            raise MailGone()
        return int(data[0] or 0)

    def headers(self, mailbox, limit=200):
        """The newest [limit] mails of a mailbox, newest first."""
        with self.session() as conn:
            count = self._select(conn, mailbox)
            if count == 0:
                return []
            first = max(1, count - limit + 1)
            typ, data = conn.fetch(f"{first}:{count}",
                                   f"(UID FLAGS RFC822.SIZE INTERNALDATE BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS ({HEADER_FIELDS})])")
            return sorted((h for h in (self._header(item) for item in imapwire.fetch_items(data or [])) if h),
                          key=lambda h: (-h.date, -h.uid))

    def older_headers(self, mailbox, below_uid, limit=200):
        """Ältere E-Mails nachladen (card c26feba4): the [limit] mails just older than [below_uid], newest first. Only the
        UIDs below are asked first (cheap even for big mailboxes), then those headers."""
        if below_uid <= 1:
            return []
        with self.session() as conn:
            self._select(conn, mailbox)
            typ, data = conn.uid("FETCH", f"1:{below_uid - 1}", "(UID)")
            uids = sorted({int(m) for item in data or [] if item for m in re.findall(rb"UID (\d+)", item if isinstance(item, bytes) else b"")})
            uids = [u for u in uids if u < below_uid][-limit:]
            if not uids:
                return []
            typ, data = conn.uid("FETCH", ",".join(str(u) for u in uids),
                                 f"(UID FLAGS RFC822.SIZE INTERNALDATE BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS ({HEADER_FIELDS})])")
            return sorted((h for h in (self._header(item) for item in imapwire.fetch_items(data or [])) if h), key=lambda h: (-h.date, -h.uid))

    def search_server(self, mailbox, text, limit=200):
        """„Auf dem Server suchen“ (card c26feba4): UIDs of mails whose text holds every word – newest last, at most [limit]."""
        words = [w for w in text.split() if w]
        if not words:
            return []
        with self.session() as conn:
            self._select(conn, mailbox)
            found = None
            for w in words:   # one SEARCH per word, as a UTF-8 literal – umlauts included
                conn.literal = w.encode()
                typ, data = conn.uid("SEARCH", "CHARSET", "UTF-8", "TEXT")
                uids = {int(x) for x in (data[0] or b"").split()} if typ == "OK" and data else set()
                found = uids if found is None else found & uids
            return sorted(found or [])[-limit:]

    def find_message(self, mailbox, message_id):
        """UID of the mail with exactly this Message-ID in mailbox (the newest of several), or None – „Widerrufen“ finds a
        moved mail at its new place this way (card 2b1e434b)."""
        with self.session() as conn:
            self._select(conn, mailbox)
            wire = '"' + message_id.replace("\\", "\\\\").replace('"', '\\"') + '"'   # not imapwire.quote: no UTF-7 here
            typ, data = conn.uid("SEARCH", "HEADER", "Message-ID", wire)
            found = [int(x) for x in (data[0] or b"").split()] if typ == "OK" and data else []
        same = [h.uid for h in self.headers_by_uid(mailbox, found) if h.message_id == message_id]   # SEARCH matches parts too
        return max(same) if same else None

    def changes(self, mailbox, limit, known):
        """A sync's look at a mailbox (card 4da1fc23, twin of MailClient.changes): UID and flags of the newest [limit]
        mails – a few bytes each – and whole headers only for UIDs not in [known]. Before, all [limit] headers came
        again on every sync, in every mailbox. One SELECT for both."""
        with self.session() as conn:
            count = self._select(conn, mailbox)
            if count == 0:
                return [], []
            typ, data = conn.fetch(f"{max(1, count - limit + 1)}:{count}", "(UID FLAGS)")
            states = []
            for item in imapwire.fetch_items(data or []):
                if item.get(b"UID") is None:
                    continue
                states.append(self._flag_state(item))
            fresh = [s.uid for s in states if s.uid not in known]
            if not fresh:
                return states, []
            typ, data = conn.uid("FETCH", ",".join(str(u) for u in fresh),
                                 f"(UID FLAGS RFC822.SIZE INTERNALDATE BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS ({HEADER_FIELDS})])")
            return states, sorted((h for h in (self._header(item) for item in imapwire.fetch_items(data or [])) if h),
                                  key=lambda h: (-h.date, -h.uid))

    def arrived_since(self, mailbox, uid_next):
        """Only new mails came (card 761bc242, twin of MailClient.arrivedSince): their whole headers from uid_next on in
        one fetch – no FETCH of 200 flags. Flags changed elsewhere are asked after the list shows them (changed_since)."""
        with self.session() as conn:
            self._select(conn, mailbox)
            typ, data = conn.uid("FETCH", f"{int(uid_next)}:*",
                                 f"(UID FLAGS RFC822.SIZE INTERNALDATE BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS ({HEADER_FIELDS})])")
            return sorted((h for h in (self._header(item) for item in imapwire.fetch_items(data or [])) if h and h.uid >= uid_next),
                          key=lambda h: (-h.date, -h.uid))

    def headers_by_uid(self, mailbox, uids):
        if not uids:
            return []
        with self.session() as conn:
            self._select(conn, mailbox)
            typ, data = conn.uid("FETCH", ",".join(str(u) for u in uids),
                                 f"(UID FLAGS RFC822.SIZE INTERNALDATE BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS ({HEADER_FIELDS})])")
            return [h for h in (self._header(item) for item in imapwire.fetch_items(data or [])) if h]

    @staticmethod
    def _header(item):
        uid = item.get(b"UID")
        if uid is None:
            return None
        raw = next((v for k, v in item.items() if isinstance(k, bytes) and k.startswith(b"BODY[HEADER")), b"") or b""
        msg = message_from_bytes(raw if isinstance(raw, bytes) else b"", policy=policy.compat32)
        flags = [f.decode() if isinstance(f, bytes) else "" for f in item.get(b"FLAGS") or []]
        lower = {f.lower() for f in flags}
        name, address = email.utils.parseaddr(text_of(msg.get("From")))
        # Like Apple Mail: the date the server received it (INTERNALDATE) – arrival order, even when a sender's clock or
        # Date header says otherwise (Michelle 07.10., card 152271eb); the Date header only without it.
        date = 0
        if item.get(b"INTERNALDATE"):
            try:
                date = int(email.utils.parsedate_to_datetime(item[b"INTERNALDATE"].decode().replace("-", " ", 2)).timestamp() * 1000)
            except Exception:
                date = 0
        if not date:
            try:
                parsed = email.utils.parsedate_to_datetime(msg.get("Date")) if msg.get("Date") else None
                date = int(parsed.timestamp() * 1000) if parsed else 0
            except (TypeError, ValueError, IndexError):
                date = 0
        subject = text_of(msg.get("Subject"))
        signs = categories.Signs(list_unsubscribe=msg.get("List-Unsubscribe") is not None, list_id=msg.get("List-Id") is not None,
                                 precedence=msg.get("Precedence"), auto_submitted=msg.get("Auto-Submitted"))
        color = sum(1 << i for i, k in enumerate(COLOR_BITS) if k.lower() in lower)
        return Header(
            uid=int(uid), message_id=(msg.get("Message-ID") or "").strip() or None,
            sender=name.strip() or address, sender_address=address,
            to=addresses(msg.get("To")), subject=subject, date=date,
            seen="\\seen" in lower, flagged="\\flagged" in lower, answered="\\answered" in lower,
            size=int(item.get(b"RFC822.SIZE") or 0), cc=addresses(msg.get("Cc")),
            attachments=imapwire.has_attachments(item.get(b"BODYSTRUCTURE")),
            thread=thread_of(msg), related=related_of(msg), flag_color=min(color, 6),
            category=categories.of(address, subject, signs), forwarded="$forwarded" in lower, spam=spam_signale(msg, lower),
            to_names=[n for n, _a in email.utils.getaddresses([text_of(msg.get("To"))]) if n])

    def all_uids(self, mailbox):
        """Every UID of a mailbox, oldest first (Postfach exportieren, card f9219d89)."""
        with self.session() as conn:
            self._select(conn, mailbox)
            typ, data = conn.uid("SEARCH", "ALL")
            return sorted(int(u) for u in (data[0] or b"").split()) if typ == "OK" and data else []

    def raw(self, mailbox, uid):
        """The whole mail (MIME) by UID – parsed by body.py for reading."""
        return self.raws(mailbox, [uid]).get(uid)

    def raws(self, mailbox, uids):
        """Several whole mails in one connection (previews and offline copies after a sync)."""
        if not uids:
            return {}
        out = {}
        with self.session() as conn:
            self._select(conn, mailbox)
            for start in range(0, len(uids), 50):
                chunk = uids[start:start + 50]
                typ, data = conn.uid("FETCH", ",".join(str(u) for u in chunk), "(UID BODY.PEEK[])")
                for item in imapwire.fetch_items(data or []):
                    raw = item.get(b"BODY[]")
                    if item.get(b"UID") is not None and isinstance(raw, bytes):
                        out[int(item[b"UID"])] = raw
        return out

    def _store(self, mailbox, uid, command, flags):
        with self.session() as conn:
            self._select(conn, mailbox, readonly=False)
            conn.uid("STORE", str(uid), command, flags)

    def set_flag(self, mailbox, uid, flag, on):
        """flag: '\\Seen', '\\Flagged', '\\Answered', '$Forwarded' …"""
        # Unflagged: the colour goes too, or an old one comes back with the next flag (Michelle 07.10., card 97fb02dd).
        extra = " " + " ".join(COLOR_BITS) if flag == "\\Flagged" and not on else ""
        self._store(mailbox, uid, "+FLAGS.SILENT" if on else "-FLAGS.SILENT", f"({flag}{extra})")

    def set_flag_color(self, mailbox, uid, color):
        """Flag in a colour (keywords as Apple sets them) – also sets \\Flagged."""
        with self.session() as conn:
            self._select(conn, mailbox, readonly=False)
            on = [k for i, k in enumerate(COLOR_BITS) if (color >> i) & 1]
            off = [k for i, k in enumerate(COLOR_BITS) if not (color >> i) & 1]
            conn.uid("STORE", str(uid), "+FLAGS.SILENT", "(" + " ".join(["\\Flagged"] + on) + ")")
            if off:
                conn.uid("STORE", str(uid), "-FLAGS.SILENT", "(" + " ".join(off) + ")")

    def move(self, mailbox, uid, target):
        """IMAP MOVE where the server has it, else copy + delete. uid may be a set ("3,5:7"). Returns {old uid: new uid} from
        the server's COPYUID (UIDPLUS) – empty when it does not say; „Widerrufen“ finds the mails by it (card 2b1e434b)."""
        with self.session() as conn:
            self._select(conn, mailbox, readonly=False)
            caps = self.capabilities(conn)
            conn.untagged_responses.pop("COPYUID", None)
            if "MOVE" in caps:
                typ, _ = conn.uid("MOVE", str(uid), imapwire.quote(target))
                if typ == "OK":
                    return _copyuid(conn)
            typ, _ = conn.uid("COPY", str(uid), imapwire.quote(target))
            if typ != "OK":
                raise MailGone()
            moved = _copyuid(conn)
            conn.uid("STORE", str(uid), "+FLAGS.SILENT", "(\\Deleted)")
            self._expunge(conn, uid, caps)
            return moved

    def _expunge(self, conn, uid, caps):
        if "UIDPLUS" in caps:
            conn.uid("EXPUNGE", str(uid))
        else:
            conn.expunge()

    def delete(self, mailbox, uid):
        """Deletes for good (only from the trash, as Apple does)."""
        with self.session() as conn:
            self._select(conn, mailbox, readonly=False)
            conn.uid("STORE", str(uid), "+FLAGS.SILENT", "(\\Deleted)")
            self._expunge(conn, uid, self.capabilities(conn))

    def delete_before(self, mailbox, before_ms=None, uids=None):
        """Löscht endgültig: genau [uids] („E-Mails endgültig löschen“ nach Zeit – wann sie in den Papierkorb kamen, weiß
        nur LiMail, card 06ad5f68), was vor [before_ms] ankam, oder ohne beides das ganze Postfach („Papierkorb leeren“;
        card f9219d89). Liefert die gelöschten UIDs."""
        with self.session() as conn:
            self._select(conn, mailbox, readonly=False)
            if uids is not None:
                typ, data = "OK", [" ".join(str(u) for u in uids).encode()]
            elif before_ms is None:
                typ, data = conn.uid("SEARCH", "ALL")
            else:
                d = datetime.fromtimestamp(before_ms / 1000, timezone.utc)
                # IMAP will englische Monatskürzel, unabhängig von der Systemsprache (strftime %b wäre „Okt“)
                tag = f"{d.day}-{'Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec'.split()[d.month - 1]}-{d.year}"
                typ, data = conn.uid("SEARCH", "BEFORE", tag)
            uids = [int(u) for u in (data[0] or b"").split()] if typ == "OK" and data else []
            if uids:
                spec = ",".join(str(u) for u in uids)
                conn.uid("STORE", spec, "+FLAGS.SILENT", "(\\Deleted)")
                self._expunge(conn, spec, self.capabilities(conn))
            return uids

    def create_mailbox(self, name, parent=None, delimiter="/"):
        full = f"{parent}{delimiter}{name}" if parent else name
        with self.session() as conn:
            conn.create(imapwire.quote(full))
            conn.subscribe(imapwire.quote(full))

    def rename_mailbox(self, name, new_name):
        """"Postfach umbenennen": stays under the same parent. Returns the new full name."""
        with self.session() as conn:
            delimiter = self._delimiter(conn, name)
            parent = name.rsplit(delimiter, 1)[0] if delimiter and delimiter in name else ""
            full = f"{parent}{delimiter}{new_name}" if parent else new_name
            conn.unsubscribe(imapwire.quote(name))
            typ, data = conn.rename(imapwire.quote(name), imapwire.quote(full))
            if typ != "OK":
                raise imaplib.IMAP4.error((data or [b""])[0].decode(errors="replace") or "RENAME")
            conn.subscribe(imapwire.quote(full))
            return full

    def delete_mailbox(self, name):
        """"Postfach löschen": the mailbox and every mail in it, on the server."""
        with self.session() as conn:
            conn.unsubscribe(imapwire.quote(name))
            typ, data = conn.delete(imapwire.quote(name))
            if typ != "OK":
                raise imaplib.IMAP4.error((data or [b""])[0].decode(errors="replace") or "DELETE")

    @staticmethod
    def _delimiter(conn, name):
        typ, data = conn.list('""', imapwire.quote(name))
        parts = imapwire.parse([data[0]]) if typ == "OK" and data and data[0] else []
        return parts[1].decode() if len(parts) > 1 and isinstance(parts[1], bytes) else "/"

    def append(self, mailbox, message_bytes, flags=(), when=None):
        """Puts a message into a mailbox (a draft into Entwürfe, a sent copy into Gesendet). [when]: its arrival time in
        seconds (an imported mail keeps its own date, card f9219d89); now if not given."""
        with self.session() as conn:
            typ, data = conn.append(imapwire.quote(mailbox), "(" + " ".join(flags) + ")" if flags else None,
                                    imaplib.Time2Internaldate(when or __import__("time").time()), message_bytes)
            if typ != "OK":
                raise RuntimeError(f"APPEND {mailbox}: {data}")
            m = re.search(rb"APPENDUID \d+ (\d+)", (data or [b""])[0] or b"")
            return int(m.group(1)) if m else None

    def idle(self, mailbox, running, on_new, refresh_minutes=20):
        """Push (card 5da3fb2d): waits on the server for new mail (IMAP IDLE) and calls [on_new] when some arrives.
        Returns when running() turns false or the connection ends (the caller reconnects). Its own connection: never
        inside connected()."""
        with self.session() as conn:
            if "IDLE" not in self.capabilities(conn):
                return False
            self._select(conn, mailbox)
            while running():
                # Short rounds so running() is honoured; servers end an IDLE after about 30 minutes anyway.
                with conn.idle(duration=min(refresh_minutes * 60, 60)) as responses:
                    for typ, data in responses:
                        # FETCH/EXPUNGE: read or deleted elsewhere (am Handy) – the dock number follows (4b9e04a4)
                        if typ in ("EXISTS", "RECENT", "FETCH", "EXPUNGE"):
                            on_new()
                            break
        return True

    # ---------- SMTP ----------

    def _connect_smtp(self):
        s = self.smtp
        try:
            if s.security == SSL:
                conn = smtplib.SMTP_SSL(s.host, s.port, timeout=TIMEOUT, context=trust.context(s.pin), local_hostname=EHLO_NAME)
            else:
                conn = smtplib.SMTP(s.host, s.port, timeout=TIMEOUT, local_hostname=EHLO_NAME)
                if s.security == STARTTLS:
                    conn.starttls(context=trust.context(s.pin))
            if s.security != PLAIN:
                trust.check(conn.sock, s.host, s.pin)
        except ssl.SSLCertVerificationError:
            raise trust.UntrustedServer(s.host, self._certificate(s, "smtp"))
        except (trust.UntrustedServer, ssl.SSLError):
            raise
        except (OSError, smtplib.SMTPConnectError) as error:
            raise NoConnection(error) from error
        try:
            conn.ehlo_or_helo_if_needed()
            if self.token is not None:
                from .oauth import OAuthError, xoauth2
                try:
                    access = self.token()
                except OAuthError as error:
                    raise LoginFailed(str(error)) from error
                conn.auth("XOAUTH2", lambda challenge=None: xoauth2(s.username, access), initial_response_ok=True)
            elif s.security != PLAIN or conn.has_extn("auth"):
                conn.login(s.username, self.password)
        except smtplib.SMTPAuthenticationError as error:
            conn.close()
            raise LoginFailed(str(error)) from error
        return conn

    def send_raw(self, raw, sender, recipients, sent_mailbox=None, bcc=None):
        """Sends finished bytes (signed or encrypted mails must leave exactly as they were made). bcc: the Bcc line for
        the own copy in "Gesendet" only – it never goes over the wire, and neither does one inside [raw] (a redirected
        own mail from „Gesendet“ carries one – Michelle 25.10.: it gave the blind copies away)."""
        raw = without_bcc(raw)
        conn = self._connect_smtp()
        try:
            conn.sendmail(sender, recipients, raw)
        except smtplib.SMTPServerDisconnected as error:
            raise NoConnection(error) from error
        finally:
            try:
                conn.quit()
            except Exception:
                pass
        if sent_mailbox:
            try:
                copy = (f"Bcc: {bcc}\r\n".encode() + raw) if bcc else raw
                self.append(sent_mailbox, copy, ("\\Seen",))
            except Exception:
                pass

    def send(self, message, sent_mailbox=None):
        """Sends and, like Apple, keeps a copy in the Sent mailbox. message: email.message.EmailMessage."""
        conn = self._connect_smtp()
        try:
            conn.send_message(message)
        except smtplib.SMTPServerDisconnected as error:
            raise NoConnection(error) from error
        finally:
            try:
                conn.quit()
            except Exception:
                pass
        # The mail is out. A failing copy into "Gesendet" must not look like a failed send (it would go twice).
        if sent_mailbox:
            try:
                copy = message.as_bytes(policy=message.policy.clone(linesep="\r\n"))
                # The own copy keeps Bcc (who got a blind copy is the sender's business); send_message left it off the wire.
                self.append(sent_mailbox, copy, ("\\Seen",))
            except Exception:
                pass

