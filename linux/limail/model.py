"""The app's state for the windows – the Mac's way (card f249ef20): a source in the sidebar (a mailbox, a favourite, an
intelligent mailbox), its message list, the mail in the reading pane, and any number of compose windows.
Twin of AppModel.kt: the same settings keys and rules, so both apps behave alike.

Work with the network runs through [background]; results come back through [main], so tests can run both on the spot."""

import functools
import json
import re
import threading
import time
import urllib.parse
import uuid
from dataclasses import dataclass, field, replace
from datetime import datetime

from . import outbox as outbox_module
from . import rules as rules_module
from .i18n import _, ngettext
from .mail import body as bodies
from .mail import category as categories
from .mail import draft as drafts
from . import searchquery
from . import spam as spam_module
from .mail.client import ARCHIVE, DRAFTS, INBOX, JUNK, OTHER, SENT, TRASH, LoginFailed, MailGone, NoConnection
from .mail.safehtml import clean_link

# Apple's "Gefiltert nach" criteria (all chosen ones apply) – only what the computer knows without the server.
UNREAD, FLAGGED, TO_ME, CC_ME, ATTACHMENTS, VIP, TODAY = "UNREAD", "FLAGGED", "TO_ME", "CC_ME", "ATTACHMENTS", "VIP", "TODAY"
FILTERS = (UNREAD, FLAGGED, TO_ME, CC_ME, ATTACHMENTS, VIP, TODAY)
FAVORITES = ("ALL_INBOXES", "VIP", "UNREAD", "FLAGGED", "TODAY", "ATTACHMENTS", "TO_ME", "REMIND")
OPEN_DRAFTS = "offene_entwuerfe"
LIST_PAGE = 5000   # card ba83cec1: a list shows its newest mails in steps of this, like Apple (twin of AppModel.LIST_PAGE)


def now_ms():
    return int(time.time() * 1000)


def start_of_today():
    return int(datetime.now().replace(hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)


@dataclass(frozen=True)
class Source:
    """What the sidebar selected – the twin of Screen.Messages."""
    title: str
    boxes: tuple                 # ((account, mailbox), …)
    vip: bool = False
    smart: str | None = None     # one of FILTERS: a built-in intelligent mailbox
    remind: bool = False
    sender: str | None = None
    smart_box: str | None = None  # an own intelligent mailbox by its id
    outbox: bool = False
    key: str = ""                # stable id for the sidebar row

    @property
    def is_plain(self):
        return not (self.vip or self.smart or self.remind or self.sender or self.smart_box or self.outbox)


@dataclass
class Search:
    text: str = ""
    everywhere: bool = True
    tokens: frozenset = frozenset()
    person: object = None


def undoable(method):
    """One user action is undone as a whole – „Löschen“ may archive some mails and trash others (card 2b1e434b)."""
    @functools.wraps(method)
    def run(self, *args, **kwargs):
        outer = not self._undo_depth
        if outer:
            self._undo_new = []
        self._undo_depth += 1
        try:
            return method(self, *args, **kwargs)
        finally:
            self._undo_depth -= 1
            if outer and self._undo_new:
                self.undo_moves = self._undo_new
                self.changed("undo")
    return run


# The sidebar's order of an account's mailboxes; the Bewegen list follows it too, like Apple (card 2b1e434b).
ROLE_ORDER = {INBOX: 0, DRAFTS: 1, SENT: 2, JUNK: 3, TRASH: 4, ARCHIVE: 5, OTHER: 6}


class Model:
    # Widerrufen (card 2b1e434b): the last moves as (mail as it was, target, finished) – ⌘Z on the Mac, Strg+Z here.
    undo_moves = ()
    _undo_depth = 0
    _undo_new = None

    def __init__(self, store, backend, background=None, main=None, after=None, remove_password=lambda _a: None,
                 clock=now_ms, notify=None, hand_over=None):
        self.store, self.backend = store, backend
        self.background = background or (lambda work: work())
        self.main = main or (lambda work: work())
        self.after = after or (lambda _ms, work: work())   # "Senden widerrufen"; tests run it at once
        self.remove_password = remove_password
        self._list_limits, self._list_full = {}, set()   # card ba83cec1: per list how many shown, which have more here
        self.clock = clock
        self.notify = notify or (lambda mails: None)
        self.hand_over = hand_over or (lambda kind, data: None)
        self.listeners = []
        self.syncing = False
        self.last_sync = None
        self.problem = None
        self.notice = None
        self.loaded_once = set()       # mails whose remote images were loaded once – until the app closes, like Apple
        self.pending_sends = {}        # ticket → draft, waiting out "Senden widerrufen"
        self.sent_sound = lambda: None # „E-Mail gesendet“ (card 59d926f2) – the app plays it (sound.py)
        self._ticket = 0
        self.filter_on = False
        self.filters = {UNREAD}
        self.filter_accounts = set()
        # Fehler fb4d3996 (Olaf): die geöffnete Mail bleibt im Filter stehen, auch wenn sie nun gelesen ist – bis eine andere
        # geöffnet wird oder Filter bzw. Postfach wechseln, wie am Mac. (Postfach, Schlüssel der Mail)
        self._filter_kept = (None, None)
        self.category = categories.PRIMARY
        self.recent_searches = []
        self.search = Search()
        self.search_here = None        # the source the search was started from ("Aktuelles Postfach")
        self.failed_sends = []         # (window_id, draft, problem) – sends the server refused

    # ---------- change notification ----------

    def listen(self, callback):
        self.listeners.append(callback)

    def changed(self, what="mails"):
        for callback in list(self.listeners):
            callback(what)

    def say(self, notice):
        self.notice = notice
        self.changed("notice")

    def fail(self, problem):
        self.problem = problem
        self.changed("problem")

    # ---------- accounts and mailboxes ----------

    def accounts(self):
        return self.store.accounts()

    def enabled_accounts(self):
        return [a for a in self.accounts() if a.enabled]

    def inboxes(self):
        return tuple((a.id, b.name) for a in self.enabled_accounts() for b in self.store.mailboxes(a.id) if b.role == INBOX)

    def boxes_with(self, role):
        return tuple((a.id, b.name) for a in self.enabled_accounts() for b in self.store.mailboxes(a.id) if b.role == role)

    def downloads_folder(self):
        """Mac „Downloads-Ordner“ (card f9219d89): where „Anhang sichern“ starts; ab Werk der Download-Ordner des Systems."""
        from pathlib import Path
        from gi.repository import GLib
        chosen = self.store.setting("downloads_ordner")
        if chosen and Path(chosen).is_dir():
            return chosen
        return GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_DOWNLOAD) or str(Path.home())

    def search_boxes(self):
        """„Alle Postfächer“ in the search – Papierkorb and Spam only when wanted (Mac, card f9219d89)."""
        but = tuple(r for r, key in ((TRASH, "suche_papierkorb"), (JUNK, "suche_spam")) if self.store.setting(key) != "1")
        return list(self.all_boxes(but=but))

    def all_boxes(self, but=(TRASH, JUNK)):
        return tuple((a.id, b.name) for a in self.enabled_accounts() for b in self.store.mailboxes(a.id) if b.role not in but)

    def mailbox_of(self, mail, role):
        return self.store.mailbox_of(mail.account, role)

    def role_of(self, account_id, name):
        return next((b.role for b in self.store.mailboxes(account_id) if b.name == name), OTHER)

    # ---------- syncing ----------

    def refresh(self, also=None):
        if self.syncing:
            return
        self.flush_outbox()
        self.syncing = True
        self.changed("syncing")

        def work():
            try:
                result = self.backend.sync(also)
                if result is None:
                    self.clean_by_age()
            except Exception as error:   # never let a sync take the app down
                result = str(error) or _("Unbekannter Fehler")
            arrived = list(getattr(self.backend, "arrived", []))

            def done():
                self.syncing = False
                self.problem = result
                if result is None:
                    self.notice = None
                    self.last_sync = now_ms()
                self.changed("mails")
                self.changed("syncing")
                if arrived:
                    self.notify(self.notifiable(arrived))
                self.keep_texts()
            self.main(done)
        self.background(work)

    def keep_texts(self):
        """Texts for offline reading, a few at a time after the sync (card 0762c67c) – stops when the next sync starts."""
        backfill = getattr(self.backend, "backfill", None)
        if backfill is None:
            return

        def work():
            try:
                more = backfill()
            except Exception:
                more = False
            self.main(lambda: self.keep_texts() if more and not self.syncing else None)
        self.background(work)

    def notifiable(self, mails):
        """Mitteilungen: not for muted conversations; with "nur VIPs" only from VIPs; off = none."""
        if self.store.setting("mitteilungen") == "0":
            return []
        muted, vips, watched = self.store.muted(), set(self.store.vips()), self.store.watched()
        vip_only = self.store.setting("mitteilungen_vip") == "1"
        # „Benachrichtige mich“ (card 8224053e): replies in a watched conversation notify even with „nur VIPs“.
        return [m for m in mails if (m.header.thread or "") not in muted and
                (not vip_only or m.header.sender_address.lower() in vips or (m.header.thread or "") in watched)]

    def why(self, error):
        """What went wrong, so that a person understands it – and what happens next."""
        if isinstance(error, NoConnection):
            if error.reason:
                return f"{error.reason} " + _("Neuer Versuch, sobald das Netz wieder da ist.")
            return _("Keine Verbindung zum Server. Der Text wird geladen, sobald der Computer wieder online ist.")
        if isinstance(error, LoginFailed):
            return _("Der Server hat die Anmeldung abgelehnt. Bitte prüfe das Passwort des Accounts in den Einstellungen.")
        if isinstance(error, MailGone):
            return _("Diese E-Mail gibt es auf dem Server nicht mehr – sie wurde woanders gelöscht oder verschoben.")
        if isinstance(error, MemoryError):
            return _("Diese E-Mail ist zu groß für den Speicher des Computers.")
        return _("Der Server hat einen Fehler gemeldet: {reason}", reason=str(error) or error.__class__.__name__)

    # ---------- the message list ----------

    @property
    def server_hits(self):
        """What „Auf dem Server suchen“ found, per search text – kept while the app runs."""
        return self.__dict__.setdefault("_server_hits", {})

    def search_server(self, done=None):
        """„Auf dem Server suchen“ (card c26feba4), like Apple's search reaching the server: for what is not on this
        computer yet (the sync keeps only the newest 200 per mailbox). Only on the user's click."""
        text = self.search.text.strip()
        query = searchquery.parse(text)
        asked = searchquery.server_text(query) if query.advanced else text
        if not asked or getattr(self, "searching_server", False):
            return
        here = self.search_here
        boxes = list(here.boxes) if (not self.search.everywhere and here is not None and here.is_plain) else self.search_boxes()
        self.searching_server = True
        self.changed("mails")

        def work():
            try:
                (hits, came), problem = self.backend.search_server(asked, boxes), None
            except Exception as error:
                hits, came, problem = [], 0, self.why(error)

            def finish():
                self.server_hits[text] = set(hits)   # shown with the results even where the word is deep in the text
                self.searching_server = False
                self.changed("mails")
                if problem:
                    self.fail(problem)
                elif done:
                    done(came)
            self.main(finish)
        self.background(work)

    def outside_domains(self, address):
        """iOS „Adressen markieren“: True when one listed own domains and this address is not in one of them."""
        domains = [d.strip().lower().lstrip("@") for d in re.split(r"[,;\s]+", self.store.setting("adressen_markieren") or "") if d.strip()]
        found = re.search(r"@([\w.-]+)", address or "")
        if not domains or not found:
            return False
        host = found.group(1).lower()
        return not any(host == d or host.endswith("." + d) for d in domains)

    def to_cc_mark(self, mail):
        """iOS „Kennzeichnung An/Kopie“ (card 2aa72fd5): „An“ when one is a direct recipient, „Kopie“ when in Cc – only when on."""
        if self.store.setting("kennzeichnung_an_kopie") != "1":
            return None
        account = self.store.account(mail.account)
        me = account.email.lower() if account else ""
        if any(me == a.lower() for a in mail.header.to):
            return _("An")
        if any(me == a.lower() for a in mail.header.cc):
            return _("Kopie")
        return None

    def can_load_older(self, source):
        """A single real mailbox that may have more on the server than here (card c26feba4)."""
        if source is None or not source.is_plain or len(source.boxes) != 1:
            return False
        account_id, box = source.boxes[0]
        return self.store.setting(f"vollstaendig_{account_id}_{box}") != "1"

    def list_limit(self, source):
        """How many of a list's newest mails it shows now (card ba83cec1): LIST_PAGE more each time the end is reached,
        like Apple – every mail here can be reached, and the first picture of a big mailbox does not wait for all."""
        return self._list_limits.get(source.key if source is not None else None, LIST_PAGE)

    def load_older(self, source):
        """Ältere E-Mails nachladen: at the end of the list, like Apple – first the next ones already here, then the next
        200 from the server, quietly in the background."""
        if source is not None and source.key in self._list_full:
            self._list_limits[source.key] = self.list_limit(source) + LIST_PAGE
            self._list_full.discard(source.key)
            self.changed("mails")
            return
        if getattr(self, "loading_older", False) or not self.can_load_older(source):
            return
        self.loading_older = True
        self.changed("mails")
        account_id, box = source.boxes[0]

        def work():
            try:
                self.backend.load_older(account_id, box)
                problem = None
            except Exception as error:
                problem = self.why(error)

            def done():
                self.loading_older = False
                self.changed("mails")
                if problem:
                    self.fail(problem)
            self.main(done)
        self.background(work)

    def mails(self, source, limit=None):
        """The mails of a source, newest first, before filter and categories – the newest [list_limit] of them."""
        store = self.store
        if source.outbox:
            return []
        if source.smart_box:
            return self.smart_box_mails(source.smart_box)
        if source.remind:
            return store.reminded()
        if source.smart:
            return self.smart_mails(source.smart)
        shown = limit is None
        limit = limit or self.list_limit(source)
        mails = store.list(list(source.boxes), limit=limit)
        if shown:
            (self._list_full.add if len(mails) >= limit else self._list_full.discard)(source.key)   # more here than shown: load_older shows them
        if source.vip:
            vips = set(store.vips())
            mails = [m for m in mails if m.header.sender_address.lower() in vips]
        if source.sender:
            mails = [m for m in mails if m.header.sender_address.lower() == source.sender]
        return mails

    def rows(self, source):
        """What the list shows: filtered, by category, conversations folded – each row (mail, count, kind)."""
        if source.outbox:
            return self.outbox_rows()
        if source.key == "search":
            return self.search_rows()
        if getattr(self, "_kept_important", (None, None))[0] != source.key:
            self._kept_important = (source.key, set())   # another mailbox: what was read leaves Wichtig (card 84671f71)
        mails = self.filtered(self.mails(source), source)
        if self.categories_on() and self.is_inbox_list(source):
            mails = self.in_category(mails, self.category)
            if self.category != categories.PRIMARY and self.group_by_sender():
                return [(m, n, "sender") for m, n in self.by_sender(mails)]
        top = self.is_inbox_list(source) and not self.filter_on and (not self.categories_on() or self.category == categories.PRIMARY)
        # Wichtig (card 5907269d) above Nachfassen, like Android's inbox – the mails then not a second time below.
        # A wichtig mail stands for its whole conversation there: an answer to it must not put the same conversation in
        # the list a second time (Michelle 07.10., card 0e0e5931).
        wichtig = self.important_kept(source, mails) if top else []
        threads = {(m.account, m.header.thread) for m in wichtig if m.header.thread}
        important = [(m, n, "important") for m, n in self.conversations(wichtig)]
        shown = {m.key for m in wichtig}
        follow = [(m, 1, "follow") for m in self.follow_ups(source.boxes)] if top else []
        rows = [(m, n, "mail") for m, n in self.conversations(
            [m for m in mails if m.key not in shown and (m.account, m.header.thread) not in threads])]
        return important + follow + self.sorted_rows(rows)

    # ---------- Sortieren nach (card f9219d89, Mac: Darstellung › Sortieren nach) ----------

    SORTIERUNGEN = ("anhaenge", "datum", "markierung", "von", "groesse", "betreff", "an", "ungelesen")

    def sort_by(self):
        key = self.store.setting("sortieren")
        return key if key in self.SORTIERUNGEN else "datum"

    def sort_ascending(self):
        """Wie am Mac eine eigene Wahl „Aufsteigend/Absteigend“ neben der Spalte; ab Werk absteigend (Datum: Neueste oben)."""
        order = self.store.setting("sortieren_richtung")
        return order == "auf" if order in ("auf", "ab") else False

    def set_sort(self, key=None, ascending=None):
        if key is not None:
            self.store.set_setting("sortieren", key)
        if ascending is not None:
            self.store.set_setting("sortieren_richtung", "auf" if ascending else "ab")
        self.changed("mails")

    def sorted_rows(self, rows):
        """Die Zeilen nach der gewählten Spalte; bei Gleichstand bleibt die neueste zuerst."""
        key, up = self.sort_by(), self.sort_ascending()
        if key == "datum":
            return rows[::-1] if up else rows
        subject = lambda h: re.sub(r"^(\s*(re|aw|wg|fw|fwd)\s*:\s*)+", "", h.subject or "", flags=re.IGNORECASE).lower()
        value = {"anhaenge": lambda h: not h.attachments, "markierung": lambda h: not h.flagged, "ungelesen": lambda h: h.seen,
                 "von": lambda h: (h.sender or h.sender_address or "").lower(), "groesse": lambda h: h.size,
                 "betreff": subject, "an": lambda h: (h.to[0] if h.to else "").lower()}[key]
        # „Aufsteigend“ bei Anhängen, Markierung, Ungelesen: die mit Anhang, markierten, ungelesenen zuerst.
        return sorted(rows, key=lambda r: value(r[0].header), reverse=not up)   # stable: the newest first among equals

    def is_inbox_list(self, source):
        return source.is_plain and bool(source.boxes) and all(self.role_of(a, b) == INBOX for a, b in source.boxes)

    def conversations(self, mails):
        """One row per conversation: its newest mail in this list, and how many mails the conversation has."""
        if not self.by_conversation():
            return [(m, 1) for m in mails]
        sizes = {a: self.store.thread_sizes(a) for a in {m.account for m in mails}}
        seen, out = set(), []
        for m in mails:
            key = m.header.thread
            if key is None:
                out.append((m, 1))
            elif (m.account, key) not in seen:
                seen.add((m.account, key))
                out.append((m, sizes.get(m.account, {}).get(key, 1)))
        return out

    def expand(self, rows):
        """A row stands for its whole conversation in this mailbox (acting on a thread acts on all its mails here)."""
        out, seen = [], set()
        for m in rows:
            group = [m]
            if self.by_conversation() and m.header.thread:
                group = self.store.conversation_in(m.account, m.mailbox, m.header.thread) or [m]
            for x in group:
                if x.key not in seen:
                    seen.add(x.key)
                    out.append(x)
        return out

    def conversation(self, mail):
        """All mails of the conversation, newest first (Mac: "Neueste Nachricht oben") – or oldest first with that off."""
        if not mail.header.thread:
            return [mail]
        found = self.store.conversation(mail.account, mail.header.thread)
        if self.store.setting("zugehoerige") == "0":   # Mac „Zugehörige E-Mails einbeziehen“ aus (card f9219d89)
            found = [m for m in found if m.mailbox == mail.mailbox]
        # Same second (the server's arrival time): the later UID came later.
        found = sorted(found, key=lambda m: (m.header.date, m.header.uid))
        return (found[::-1] if self.newest_on_top() else found) or [mail]

    # ---------- filter (card 76265d7e) ----------

    def toggle_filter(self):
        self.filter_on = not self.filter_on
        self._filter_kept = (None, None)
        self.changed("filter")

    def set_filter(self, name, on):
        self._filter_kept = (None, None)
        self.filters = (self.filters | {name}) if on else (self.filters - {name})
        if not self.filters:
            self.filters = {UNREAD}
        self.changed("filter")

    def matches(self, m, wanted):
        me = {a.id: a.email.lower() for a in self.accounts()}
        vips = set(self.store.vips()) if VIP in wanted else set()
        today = start_of_today()
        h = m.header
        for f in wanted:
            if f == UNREAD and h.seen:
                return False
            if f == FLAGGED and not h.flagged:
                return False
            if f == TO_ME and not any(me.get(m.account, "\0") in a.lower() for a in h.to):
                return False
            if f == CC_ME and not any(me.get(m.account, "\0") in a.lower() for a in h.cc):
                return False
            if f == ATTACHMENTS and not h.attachments:
                return False
            if f == VIP and h.sender_address.lower() not in vips:
                return False
            if f == TODAY and h.date < today:
                return False
        return True

    def filtered(self, mails, source=None):
        if not self.filter_on:
            return mails
        where, kept = self._filter_kept
        if source is not None and where != source.key:
            kept = None   # another mailbox: the kept one goes
            self._filter_kept = (source.key, None)
        only = self.filter_accounts
        return [m for m in mails if (not only or m.account in only) and (m.key == kept or self.matches(m, self.filters))]

    def smart_mails(self, smart):
        """A built-in intelligent mailbox: across every inbox (Markiert: across all mailboxes but trash and junk)."""
        boxes = self.all_boxes() if smart == FLAGGED else self.inboxes()
        return [m for m in self.store.list(list(boxes), limit=3000) if self.matches(m, {smart})]

    @staticmethod
    def filter_label(f):
        return {UNREAD: _("Ungelesen"), FLAGGED: _("Markiert"), TO_ME: _("An mich"), CC_ME: _("Kopie an mich"),
                ATTACHMENTS: _("Nur mit Anhängen"), VIP: _("Nur von VIPs"), TODAY: _("Nur heute")}[f]

    # ---------- favourites (sidebar) ----------

    @staticmethod
    def favorite_title(f):
        return {"ALL_INBOXES": _("Alle Eingänge"), "VIP": _("VIP"), "UNREAD": _("Ungelesen"), "FLAGGED": _("Markiert"),
                "TODAY": _("Heute"), "ATTACHMENTS": _("Anhänge"), "TO_ME": _("An mich"), "REMIND": _("Erinnern")}[f]

    def favorites(self):
        """All favourites in the user's order with on/off. Apple's start: Alle Eingänge, VIP."""
        saved = []
        for e in (self.store.setting("favoriten") or "").split(","):
            name = e.lstrip("-")
            if name in FAVORITES:
                saved.append((name, not e.startswith("-")))
        base = saved or [("ALL_INBOXES", True), ("VIP", True), ("FLAGGED", True)]
        return base + [(f, False) for f in FAVORITES if f not in {b[0] for b in base}]

    def set_favorites(self, items):
        self.store.set_setting("favoriten", ",".join(f if on else f"-{f}" for f, on in items))
        self.changed("sidebar")

    def favorite_source(self, f):
        title = self.favorite_title(f)
        if f == "ALL_INBOXES":
            return Source(title, self.inboxes(), key="fav:ALL_INBOXES")
        if f == "VIP":
            return Source(title, self.inboxes(), vip=True, key="fav:VIP")
        if f == "REMIND":
            return Source(title, self.inboxes(), remind=True, key="fav:REMIND")
        return Source(title, self.inboxes(), smart=f, key=f"fav:{f}")

    def mailbox_source(self, account_id, name, title=None):
        return Source(title or self.mailbox_title(account_id, name), ((account_id, name),), key=f"box:{account_id}:{name}")

    def role_source(self, role, title):
        """"Gesendet" across all accounts, like the Mac's sidebar."""
        return Source(title, self.boxes_with(role), key=f"role:{role}")

    def mailbox_title(self, account_id, name):
        role = self.role_of(account_id, name)
        return role_title(role) if role != OTHER else name.replace("INBOX.", "").split("/")[-1]

    def unread_count(self, source):
        if source.outbox:
            return len(self.store.outbox())
        if source.smart or source.smart_box or source.remind:
            return 0
        if source.vip:
            return sum(1 for m in self.mails(source) if not m.header.seen)
        role = self.role_of(*source.boxes[0]) if len(source.boxes) == 1 else None
        if role in (SENT, DRAFTS, TRASH, JUNK, ARCHIVE):
            return 0
        return sum(self.store.unread(a, b) for a, b in source.boxes)

    # ---------- categories (card 961b209e) ----------

    def categories_on(self):
        return self.store.setting("kategorien") == "1"

    def set_categories_on(self, on):
        self.store.set_setting("kategorien", "1" if on else "0")
        self.changed("mails")

    def group_by_sender(self):
        return self.store.setting("nach_absender") != "0"

    def category_of(self, mail, senders=None, vips=None):
        senders = self.store.sender_categories() if senders is None else senders
        vips = set(self.store.vips()) if vips is None else vips
        return rules_module.category(mail, senders, vips)

    def in_category(self, mails, category):
        if category is None:
            return mails
        senders, vips = self.store.sender_categories(), set(self.store.vips())
        return [m for m in mails if self.category_of(m, senders, vips) == category]

    def set_category(self, mail, category):
        self.store.set_sender_category(mail.header.sender_address, category)
        self.changed("mails")

    @staticmethod
    def category_label(c):
        return {categories.PRIMARY: _("Wichtiges"), categories.TRANSACTIONS: _("Transaktionen"), categories.UPDATES: _("Neuigkeiten"),
                categories.PROMOTIONS: _("Werbung")}[c]

    def by_sender(self, mails):
        counts = {}
        for m in mails:
            counts[m.header.sender_address.lower()] = counts.get(m.header.sender_address.lower(), 0) + 1
        seen, out = set(), []
        for m in mails:
            a = m.header.sender_address.lower()
            if a not in seen:
                seen.add(a)
                out.append((m, counts[a]))
        return out

    # ---------- settings ----------

    def setting_bool(self, key, default):
        value = self.store.setting(key)
        return default if value is None else value == "1"

    def set_bool(self, key, on):
        self.store.set_setting(key, "1" if on else "0")
        self.changed("settings")

    def by_conversation(self):
        return self.store.setting("konversationen") != "0"

    def collapse_read(self):
        """Gelesene E-Mails reduzieren (card e12171df, Apple: on) – twin of AppModel.collapseRead."""
        return self.store.setting("gelesene_reduzieren") != "0"

    def newest_on_top(self):
        """Neueste E-Mail oben: the Mac starts with it on (the iPhone, Android, off) – same key „neueste_oben“."""
        return self.store.setting("neueste_oben") != "0"

    def preview_lines(self):
        try:
            return int(self.store.setting("vorschau_zeilen") or 2)
        except ValueError:
            return 2

    def fetch_minutes(self):
        try:
            return int(self.store.setting("abruf_minuten") or 15)
        except ValueError:
            return 15

    def undo_seconds(self):
        try:
            return int(self.store.setting("senden_widerrufen") or 10)
        except ValueError:
            return 10

    def send_sound(self):
        """„Ton beim Senden“ (card 59d926f2), on from the start – the same key as Android."""
        return self.store.setting("ton_gesendet") != "0"

    def ask_before_deleting(self):
        return self.store.setting("vor_loeschen_fragen") == "1"

    def signature(self, account_id):
        return self.store.setting(f"signatur_{account_id}") or ""

    def set_signature(self, account_id, text):
        self.store.set_setting(f"signatur_{account_id}", text)

    # ---------- rules and own intelligent mailboxes (card b5eaee95) ----------

    def rules(self):
        return rules_module.decode(self.store.setting(rules_module.RULES))

    def save_rule(self, rule):
        items = self.rules()
        items = [rule if r.id == rule.id else r for r in items] if any(r.id == rule.id for r in items) else items + [rule]
        self.store.set_setting(rules_module.RULES, rules_module.encode(items))
        self.changed("settings")

    def delete_rule(self, rule):
        self.store.set_setting(rules_module.RULES, rules_module.encode([r for r in self.rules() if r.id != rule.id]))
        self.changed("settings")

    def smart_boxes(self):
        return rules_module.decode(self.store.setting(rules_module.SMART_BOXES))

    def save_smart_box(self, box):
        items = self.smart_boxes()
        items = [box if r.id == box.id else r for r in items] if any(r.id == box.id for r in items) else items + [box]
        self.store.set_setting(rules_module.SMART_BOXES, rules_module.encode(items))
        self.changed("sidebar")

    def delete_smart_box(self, box):
        self.store.set_setting(rules_module.SMART_BOXES, rules_module.encode([r for r in self.smart_boxes() if r.id != box.id]))
        self.changed("sidebar")

    def smart_box_mails(self, box_id):
        """Every mail on the computer that fits – all accounts and mailboxes but Entwürfe, Spam and Papierkorb."""
        box = next((b for b in self.smart_boxes() if b.id == box_id), None)
        if box is None:
            return []
        senders, vips = self.store.sender_categories(), set(self.store.vips())
        ctx = rules_module.Context(vips, lambda m: rules_module.category(m, senders, vips), self.clock())
        return [m for m in self.store.list(list(self.all_boxes((DRAFTS, JUNK, TRASH))), limit=3000)
                if rules_module.matches(box.all, box.conditions, m, ctx)]

    def smart_box_source(self, box):
        return Source(box.name, self.inboxes(), smart_box=box.id, key=f"smart:{box.id}")

    def rule_targets(self):
        return sorted({b.name for a in self.accounts() for b in self.store.mailboxes(a.id) if b.role in (ARCHIVE, OTHER)})

    def rule_target_title(self, name):
        """A target as the sidebar names it – „Archiv“, not the server's „Archive“ (Michelle 07.10.)."""
        account = next((a.id for a in self.accounts() if any(b.name == name for b in self.store.mailboxes(a.id))), None)
        return self.mailbox_title(account, name) if account is not None else name

    # ---------- Nachfassen und Wichtig (card 5907269d) ----------

    def text_of(self, mail):
        raw = self.store.raw(mail.account, mail.mailbox, mail.header.uid)
        if raw:
            try:
                return bodies.parse(raw).plain()
            except Exception:
                pass
        return mail.preview

    @staticmethod
    def follow_up_key(mail):
        return mail.header.message_id or f"{mail.account}/{mail.mailbox}/{mail.header.uid}"

    def follow_ups(self, boxes):
        """Sent mails that asked something, are 3–14 days old and got no answer: they come back to the top of the inbox."""
        if self.store.setting("nachfassen") == "0":
            return []
        now, day = self.clock(), 86_400_000
        done = self.store.follow_ups_done()
        out = []
        for account_id in dict.fromkeys(a for a, _b in boxes):
            account = self.store.account(account_id)
            sent = self.store.mailbox_of(account_id, SENT)
            if account is None or sent is None:
                continue
            me = account.email.lower()
            for m in self.store.list([(account_id, sent)], limit=300):
                age = now - m.header.date
                if not (rules_module.FOLLOW_UP_DAYS * day <= age <= rules_module.FOLLOW_UP_UNTIL_DAYS * day):
                    continue
                if self.follow_up_key(m) in done or not any(a.lower() != me for a in m.header.to):
                    continue
                thread = m.header.thread or m.header.message_id
                if thread and any(x.header.date > m.header.date and x.header.sender_address.lower() != me
                                  for x in self.store.conversation(account_id, thread)):
                    continue
                if rules_module.asks_question(self.text_of(m)):
                    out.append(m)
        return sorted(out, key=lambda m: -m.header.date)

    def follow_up_done(self, mail):
        self.store.set_follow_up_done(self.follow_up_key(mail))
        self.changed("mails")

    def important_kept(self, source, mails):
        """Wichtig as the list shows it (card 84671f71, like Apple Mail): a mail read there keeps its place until the
        mailbox is left or the user fetches anew – no row jumps away under the pointer. Twin of AppModel.importantKept."""
        kept = self._kept_important[1]
        now = {m.key for m in self.priority(mails)}
        if self.store.setting("wichtig_oben") == "0":
            kept = set()
        wichtig = [m for m in mails if m.key in now or m.key in kept]
        self._kept_important = (source.key, {m.key for m in wichtig})
        return wichtig

    def forget_kept_important(self):
        """The user fetches anew: what was read leaves Wichtig now."""
        self._kept_important = (None, set())

    def priority(self, mails):
        """Wichtig: unread, from the last two days, and from a VIP, with a Frist or Termin, or a question to me by name."""
        if self.store.setting("wichtig_oben") == "0":
            return []
        since = self.clock() - rules_module.PRIORITY_HOURS * 3_600_000
        vips = set(self.store.vips())
        names = {a.id: a.name for a in self.accounts()}
        out = []
        for m in mails:
            if m.header.seen or m.header.date < since:
                continue
            if m.header.sender_address.lower() in vips:
                out.append(m)
                continue
            text = self.text_of(m)
            if rules_module.has_deadline(m.header.subject, text) or \
                    (rules_module.asks_question(text) and rules_module.mentions(text, names.get(m.account, ""))):
                out.append(m)
        return out[:3]

    # ---------- reading ----------

    def body(self, mail, done):
        """Loads a mail to read; done(body, problem) – problem in plain words, never just "failed"."""
        def work():
            try:
                result, problem = self.backend.body(mail), None
                if result is None:
                    problem = self.why(MailGone())
            except Exception as error:
                result, problem = None, self.why(error)
            self.main(lambda: done(result, problem))
        self.background(work)

    def is_draft(self, mail):
        return self.mailbox_of(mail, DRAFTS) == mail.mailbox

    def mark_read_on_open(self, mail):
        if self.filter_on:
            self._filter_kept = (self._filter_kept[0], mail.key)   # stays in „Ungelesen“ while it is open (fb4d3996)
        # Mac „Verhalten beim Markieren als gelesen“ (card f9219d89): Standard = the opened one, Alle = its whole
        # conversation, Nie = none.
        behaviour = self.store.setting("gelesen_verhalten")
        if behaviour == "nie":
            return
        if behaviour == "alle":
            for other in self.conversation(mail):
                if other.key != mail.key and not other.header.seen:
                    self.store.set_seen(other.account, other.mailbox, other.header.uid, True)
                    self.background(lambda o=other: self._quiet(lambda: self.backend.set_seen(o, True)))
                    self.changed("mails")
        if mail.header.seen:
            return
        self.store.set_seen(mail.account, mail.mailbox, mail.header.uid, True)
        self.changed("mails")
        self.background(lambda: self._quiet(lambda: self.backend.set_seen(mail, True)))

    def _quiet(self, action):
        try:
            action()
        except Exception:
            pass

    def block_remote(self):
        """Einstellungen › Datenschutz (card 49e45530, like iOS): on from the start."""
        return self.store.setting("entfernte_blockieren") != "0"

    def remote_allowed(self, mail):
        return not self.block_remote() or mail.key in self.loaded_once or self.store.remote_allowed(mail.header.sender_address)

    def load_remote(self, mail, always):
        if always:
            self.store.set_remote_allowed(mail.header.sender_address, True)
        else:
            self.loaded_once.add(mail.key)
        self.changed("reader")

    # ---------- organising (cards 8d6cb793, f19f122a) ----------

    def _after_move(self, mail, target, done):
        def work():
            try:
                problem = self.backend.move(mail, target)
            except Exception as error:
                problem = str(error) or _("Unbekannter Fehler")
            done.set()
            self.main(lambda: self.fail(problem) if problem else None)
        self.background(work)

    def _undo_record(self, mails, target):
        """Remembers [mails] for „Widerrufen“; the event is set once the server has them in [target]. Gone for good
        (target None) is not undone."""
        done = threading.Event()
        if self._undo_new is not None and target is not None:
            self._undo_new += [(m, target, done) for m in mails]
        return done

    @undoable
    def move_to(self, mails, target):
        """The list updates at once; the server follows (or later, without a connection) – many mails as one job over one
        connection per mailbox, not one each (card 060c36a4)."""
        mails = list(mails)
        done = self._undo_record(mails, target)
        for mail in mails:
            self.store.remove_mail(mail.account, mail.mailbox, mail.header.uid)
        self.changed("mails")
        if len(mails) == 1:
            self._after_move(mails[0], target, done)
            return

        def work():
            try:
                problem = self.backend.move_many(mails, target)
            except Exception as error:
                problem = str(error) or _("Unbekannter Fehler")
            done.set()
            self.main(lambda: self.fail(problem) if problem else self.refresh())
        self.background(work)

    def discards_to_archive(self, account_id):
        """Apple's „Gelöschte E-Mails bewegen in: Archiv“ per account (Michelle 07.10., card 8d6cb793)."""
        return self.store.setting(f"verwerfen_{account_id}") == "archiv"

    def set_discards_to_archive(self, account_id, on):
        self.store.set_setting(f"verwerfen_{account_id}", "archiv" if on else "papierkorb")
        self.changed("mails")

    @undoable
    def trash(self, mails):
        """Papierkorb: into the trash; already there, Apple deletes it for good. Grouped – one job per target (card 060c36a4).
        An account set to „Archiv“ archives instead (not from the trash or the archive itself)."""
        to_archive = [m for m in mails if self.discards_to_archive(m.account) and self.mailbox_of(m, TRASH) != m.mailbox
                      and self.mailbox_of(m, ARCHIVE) != m.mailbox]
        if to_archive:
            self.archive(to_archive)
            mails = [m for m in mails if m not in to_archive]
        groups = {}
        for mail in mails:
            trash = self.mailbox_of(mail, TRASH)
            groups.setdefault(None if trash is None or trash == mail.mailbox else trash, []).append(mail)
        for target, group in groups.items():
            self.move_to(group, target)

    ARCHIVE_NAME = "Archive"   # what Apple creates when a server has no archive mailbox (role found by name too)

    @undoable
    def archive(self, mails):
        """Archivieren like Apple (Michelle 07.10., card 8d6cb793): always offered; a server without an archive mailbox
        gets one („Archive“) on the first use, then the mails go there – grouped, one job per account."""
        groups = {}
        for mail in mails:
            target = self.mailbox_of(mail, ARCHIVE)
            if target != mail.mailbox:
                groups.setdefault((mail.account, target), []).append(mail)
        for (account_id, target), group in groups.items():
            if target:
                self.move_to(group, target)
                continue
            done = self._undo_record(group, self.ARCHIVE_NAME)
            for m in group:
                self.store.remove_mail(m.account, m.mailbox, m.header.uid)
            self.changed("mails")

            def work(account_id=account_id, group=group, done=done):
                problem = self.backend.create_mailbox(account_id, self.ARCHIVE_NAME)
                if not problem:
                    problem = self.backend.move_many(group, self.ARCHIVE_NAME)
                done.set()
                self.main(lambda: self.fail(problem) if problem else self.refresh())
            self.background(work)

    def undo_title(self):
        """What „Widerrufen“ would take back, for the message after a move – or None."""
        if not self.undo_moves:
            return None
        n = len(self.undo_moves)
        mail, target, _done = self.undo_moves[0]
        role = self.role_of(mail.account, target)
        if role == TRASH:
            return ngettext("In den Papierkorb gelegt", "{n} E-Mails in den Papierkorb gelegt", n)
        if role == ARCHIVE or target == self.ARCHIVE_NAME:
            return ngettext("Archiviert", "{n} E-Mails archiviert", n)
        return ngettext("Bewegt nach „{box}“", "{n} E-Mails bewegt nach „{box}“", n,
                        box=self.mailbox_title(mail.account, target))

    def undo_move(self):
        """Widerrufen (card 2b1e434b): the last moved mails back where they were – once the server has finished moving
        them. Returns False when there is nothing to undo."""
        moves, self.undo_moves = list(self.undo_moves), ()
        if not moves:
            return False
        self.changed("undo")

        def work():
            for _mail, _target, done in moves:
                done.wait(30)
            try:
                problem = self.backend.undo_move([(m, t) for m, t, _d in moves])
            except Exception as error:
                problem = str(error) or _("Unbekannter Fehler")
            self.main(lambda: self.fail(problem) if problem else self.changed("mails"))
        self.background(work)
        return True

    def can_archive(self, mail):
        return self.mailbox_of(mail, ARCHIVE) != mail.mailbox

    def is_junk(self, mail):
        return self.mailbox_of(mail, JUNK) == mail.mailbox

    @undoable
    def junk(self, mails):
        """"Spam"; in the junk mailbox the same button says "Kein Spam" and moves it back to the inbox. LiMail merkt sich
        das Urteil je Absender und sagt es dem Server ($Junk/$NotJunk) – wie Apple lernt (card f9219d89)."""
        for mail in mails:
            spam_jetzt = not self.is_junk(mail)
            self.store.set_spam_urteil(mail.header.sender_address, spam_jetzt)
            self._spam_wort(mail, spam_jetzt)
            target = self.mailbox_of(mail, JUNK if spam_jetzt else INBOX)
            if target:
                self.move_to([mail], target)

    def _spam_wort(self, mail, spam_jetzt):
        setzen = getattr(self.backend, "set_spam_keyword", None)
        if setzen is not None:
            self.background(lambda: setzen(mail, spam_jetzt))

    # ---------- Spam und Blockiert wie Apple (card f9219d89) ----------

    def spam_marked(self, mail):
        """„Als Spam markieren, aber im Posteingang belassen“: der Lesebereich zeigt dann ein Banner."""
        return not self.is_junk(mail) and spam_module.ist_spam(self.store, mail.header)

    def blocked_marked(self, mail):
        """„Als ‚Blockiert‘ markieren, aber im Posteingang belassen“: Banner mit dem Weg zu den Einstellungen."""
        return spam_module.blockiert_aktion(self.store) == spam_module.MARKIEREN and spam_module.an(self.store, "blockiert_markieren") \
            and spam_module.ist_blockiert(self.store, mail.header.sender_address)   # „Absender markieren“ (iOS, gleicher Schlüssel)

    def not_spam(self, mail):
        """„Kein Spam“ auf dem Banner einer markierten Mail im Eingang: bleibt, wo sie ist, und der Absender gilt künftig."""
        self.store.set_spam_urteil(mail.header.sender_address, False)
        self._spam_wort(mail, False)
        self.changed("mails")

    def spam_setting(self, key):
        return spam_module.an(self.store, key)

    def set_spam_setting(self, key, value):
        self.store.set_setting(key, ("1" if value else "0") if isinstance(value, bool) else value)
        self.changed("settings")
        self.changed("mails")

    def spam_reset(self):
        """„Zurücksetzen“: alles, was LiMail über Spam gelernt hat, ist weg."""
        self.store.spam_vergessen()
        self.changed("mails")

    # ---------- Postfach-Verhalten je Account (card f9219d89) ----------

    NIE_LEEREN = (INBOX, DRAFTS, SENT, ARCHIVE)   # nie Papierkorb oder Spam – die Frist leerte sonst den Eingang (card 06ad5f68)
    ZEITEN = (0, 1, 7, 30)   # nie, nach einem Tag, einer Woche, einem Monat (Apple)

    def role_box_choice(self, account_id, role):
        """Die eigene Wahl („-“ = Keine) oder None (vom Server erkannt)."""
        return self.store.setting(f"postfach_{role}_{account_id}") or None

    def set_role_box(self, account_id, role, name):
        self.store.set_setting(f"postfach_{role}_{account_id}", name or "")
        self.changed("sidebar")
        self.changed("settings")

    def delete_after_days(self, account_id, role):
        try:
            return int(self.store.setting(f"loeschen_{role}_{account_id}") or 0)
        except ValueError:
            return 0

    def set_delete_after_days(self, account_id, role, days):
        self.store.set_setting(f"loeschen_{role}_{account_id}", str(int(days)))
        self.changed("settings")

    def empty_mailbox(self, account_id, name):
        """„Papierkorb leeren“ / „Spam löschen“: alles darin endgültig weg, auf dem Server und hier."""
        if self.role_of(account_id, name) in self.NIE_LEEREN:
            return
        self._forget_undo(account_id, name)

        def work():
            problem = self.backend.delete_before(account_id, name, None)
            self.main(lambda: (setattr(self, "problem", problem), self.changed("mails"), self.changed("sidebar")))
        self.background(work)

    def export_mailbox(self, account_id, name, path, done=None):
        """Postfach exportieren (mbox, card f9219d89) in the background; [done] hears (count, problem)."""
        def work():
            count, problem = self.backend.export_mbox(account_id, name, path)
            self.main(lambda: (self.fail(problem) if problem else None, done and done(count, problem)))
        self.background(work)

    def import_mailbox(self, account_id, path, done=None):
        """Postfach importieren (mbox): into a new mailbox „Import – <Datei>“, then a sync shows it."""
        from pathlib import Path
        name = _("Import – {name}", name=Path(path).stem or "mbox")

        def work():
            count, problem = self.backend.import_mbox(account_id, path, name)
            self.main(lambda: (self.fail(problem) if problem else None, self.refresh(), done and done(count, problem)))
        self.background(work)

    def redirect(self, mail, to_text, done=None):
        """„Umleiten“ (card f9219d89) in the background; [done] hears the problem or None."""
        def work():
            problem = self.backend.redirect(mail, to_text)
            self.main(lambda: (self.fail(problem) if problem else None, done and done(problem)))
        self.background(work)

    def apply_rules(self, mails):
        """„Regeln anwenden“ on the chosen mails (card f9219d89)."""
        mails = list(mails)
        if not mails or not any(r.on and r.actions for r in self.rules()):
            return

        def work():
            problem = self.backend.apply_rules(mails)
            self.main(lambda: (self.fail(problem) if problem else None, self.changed("mails"), self.changed("sidebar")))
        self.background(work)

    def duplicate_rule(self, rule):
        """Mac „Duplizieren“: a copy right below, named „… Kopie“."""
        import dataclasses
        import uuid
        copy = dataclasses.replace(rule, id=str(uuid.uuid4()), name=_("{name} Kopie", name=rule.name or _("Ohne Namen")))
        items = self.rules()
        at = next((i for i, r in enumerate(items) if r.id == rule.id), len(items) - 1)
        self.store.set_setting(rules_module.RULES, rules_module.encode(items[:at + 1] + [copy] + items[at + 1:]))
        self.changed("settings")
        return copy

    def mark_all_read(self, boxes):
        """„Alle als gelesen markieren“ (Mac: Kontextmenü eines Postfachs, card f9219d89) – here at once, the server follows."""
        for account_id, name in boxes:
            self.store.set_all_seen(account_id, name)
        self.changed("mails")
        self.changed("sidebar")

        def work():
            problems = [p for p in (self.backend.mark_all_seen(a, n) for a, n in boxes) if p]
            if problems:
                self.main(lambda: self.fail(problems[0]))
        self.background(work)

    def _forget_undo(self, account_id, name):
        """Was gleich endgültig weg ist, lässt sich nicht mehr widerrufen – der Hinweis geht mit (Michelle, card f9219d89)."""
        left = tuple(e for e in self.undo_moves if not (e[0].account == account_id and e[1] == name))
        if len(left) != len(self.undo_moves):
            self.undo_moves = left
            self.changed("undo")

    def clean_by_age(self):
        """„Spam löschen“ und „E-Mails endgültig löschen“ nach Zeit, höchstens alle 6 Stunden je Account."""
        jetzt = now_ms()
        for account in self.enabled_accounts():
            if jetzt - int(self.store.setting(f"aufgeraeumt_{account.id}") or 0) < 6 * 3600_000:
                continue
            self.store.set_setting(f"aufgeraeumt_{account.id}", str(jetzt))
            for role in (JUNK, TRASH):
                tage, box = self.delete_after_days(account.id, role), self.store.mailbox_of(account.id, role)
                if tage and box and self.role_of(account.id, box) not in self.NIE_LEEREN:
                    # Nur was LiMail seit der Frist in diesem Postfach kennt (card 06ad5f68), nie nach Ankunftsdatum.
                    uids = self.store.seen_before(account.id, box, jetzt - tage * 86400_000)
                    if uids:
                        self.main(lambda a=account.id, b=box: self._forget_undo(a, b))
                    self.backend.delete_before(account.id, box, uids=uids)

    def move_targets(self, mail):
        """Where a mail can go: its account's mailboxes, the ones used last first, then in the sidebar's order – not by the
        server's names (Richard 07.10., card 2b1e434b)."""
        recent = [x for x in (self.store.setting("zuletzt_bewegt") or "").split("\n") if x]
        boxes = [b for b in self.store.mailboxes(mail.account) if b.name != mail.mailbox]
        return sorted(boxes, key=lambda b: (recent.index(b.name) if b.name in recent else 99, ROLE_ORDER.get(b.role, 9),
                                            b.name.lower()))

    def remember_target(self, name):
        recent = [name] + [x for x in (self.store.setting("zuletzt_bewegt") or "").split("\n") if x and x != name]
        self.store.set_setting("zuletzt_bewegt", "\n".join(recent[:5]))

    def is_vip(self, mail):
        return mail.header.sender_address.lower() in self.store.vips()

    def toggle_vip(self, mail):
        self.store.set_vip(mail.header.sender_address, mail.header.sender, not self.is_vip(mail))
        self.changed("mails")

    def toggle_seen(self, mails, seen=None):
        """Gelesen ↔ ungelesen (Strg+Umschalt+U). With several mails: all to the opposite of the first."""
        if not mails:
            return
        target = (not mails[0].header.seen) if seen is None else seen
        for mail in mails:
            if mail.header.seen == target:
                continue
            self.store.set_seen(mail.account, mail.mailbox, mail.header.uid, target)
            self.background(lambda m=mail: self._quiet(lambda: self.backend.set_seen(m, target)))
        self.changed("mails")

    def last_flag_color(self):
        try:
            return int(self.store.setting("markierung_farbe") or 1)   # Apple: orange at first
        except ValueError:
            return 1

    def flag_with(self, mails, color):
        self.store.set_setting("markierung_farbe", color)
        for mail in mails:
            self.store.set_flag_color(mail.account, mail.mailbox, mail.header.uid, color)
            self.background(lambda m=mail: self._report(lambda: self.backend.set_flag_color(m, color)))
        self.changed("mails")

    def toggle_flag(self, mails):
        if not mails:
            return
        if not mails[0].header.flagged:
            self.flag_with(mails, self.last_flag_color())
            return
        for mail in mails:
            self.store.set_flagged(mail.account, mail.mailbox, mail.header.uid, False)
            self.background(lambda m=mail: self._report(lambda: self.backend.set_flagged(m, False)))
        self.changed("mails")

    def _report(self, action):
        try:
            problem = action()
        except Exception as error:
            problem = str(error)
        if problem:
            self.main(lambda: self.fail(problem))

    def is_muted(self, mail):
        return bool(mail.header.thread) and mail.header.thread in self.store.muted()

    def toggle_mute(self, mail):
        key = mail.header.thread or mail.header.message_id
        if not key:
            return
        on = not self.is_muted(mail)
        self.store.set_muted(key, on)
        if on:
            self.store.set_watched(key, False)   # muted and watched at once makes no sense
        self.say(_("Konversation stummgeschaltet – keine Mitteilungen mehr dafür.") if on else None)
        self.changed("mails")

    def is_watched(self, mail):
        return bool(mail.header.thread) and mail.header.thread in self.store.watched()

    def toggle_watch(self, mail):
        """Apple's „Benachrichtige mich“: a reply in this conversation always brings a Mitteilung; it ends a mute."""
        key = mail.header.thread or mail.header.message_id
        if not key:
            return
        on = not self.is_watched(mail)
        self.store.set_watched(key, on)
        if on:
            self.store.set_muted(key, False)
        self.say(_("Du bekommst eine Mitteilung, sobald in dieser Konversation eine Antwort eintrifft.") if on else None)
        self.changed("mails")

    def remind(self, mail, at):
        self.store.set_reminder(mail.account, mail.mailbox, mail.header.uid, at)
        self.say(_("Erinnerung {when}.", when=when_text(at)) if at > 0 else None)
        self.changed("mails")

    def due_reminders(self):
        now = self.clock()
        return [m for m in self.store.reminded() if m.remind_at <= now]

    def is_blocked(self, mail):
        return self.is_blocked_address(mail.header.sender_address)

    def is_blocked_address(self, address):
        return address.lower() in self.store.blocked()

    def set_blocked(self, mail, blocked):
        self.set_blocked_address(mail.header.sender_address, mail.header.sender, blocked)

    def set_blocked_address(self, address, name, blocked):
        self.store.set_blocked(address, blocked)
        self.say(_("{sender} ist blockiert. Neue E-Mails davon landen direkt im Papierkorb.", sender=name or address) if blocked else None)
        self.changed("mails")

    def is_vip_address(self, address):
        return address.lower() in self.store.vips()

    def toggle_vip_address(self, address, name):
        self.store.set_vip(address, name or address, not self.is_vip_address(address))
        self.changed("mails")

    def unsubscribe(self, mail, body, open_link):
        """One-Click (RFC 8058) when offered – one quiet request; else a mail to the list's address; else its web page
        after asking. Always only on the user's click."""
        https = next((u for u in body.unsubscribe if u.lower().startswith("https://")), None)
        mailto = next((u for u in body.unsubscribe if u.lower().startswith("mailto:")), None)
        if https and body.one_click:
            def work():
                problem = self.backend.one_click_unsubscribe(https)

                def done():
                    if problem:
                        self.fail(problem)
                        return
                    self._mark_unsubscribed(mail)
                    self.say(_("Abgemeldet. Von dieser Liste kommen keine E-Mails mehr."))
                self.main(done)
            self.background(work)
        elif mailto:
            m = drafts.parse_mailto(mailto)
            self.transmit(drafts.Draft(mail.account, to=m.to, subject=m.subject or "unsubscribe", text=m.body or "unsubscribe"))
            self._mark_unsubscribed(mail)
            self.say(_("Abmeldung gesendet."))
        elif https:
            open_link(https)   # a web page: only the user knows whether it worked there

    def is_unsubscribed(self, mail):
        """Unsubscribed from this sender's list (card d26956c4) – kept, so the banner says so instead of offering it again."""
        return self.store.setting(f"abgemeldet_{mail.header.sender_address.lower()}") is not None

    def _mark_unsubscribed(self, mail):
        self.store.set_setting(f"abgemeldet_{mail.header.sender_address.lower()}", str(int(time.time() * 1000)))
        self.changed("mails")

    def unsubscribe_what(self, body):
        """What „Abmelden“ will do, said before (Apple asks too)."""
        from urllib.parse import unquote, urlparse
        https = next((u for u in body.unsubscribe if u.lower().startswith("https://")), None)
        mailto = next((u for u in body.unsubscribe if u.lower().startswith("mailto:")), None)
        host = urlparse(https).hostname or "" if https else ""
        if https and body.one_click:
            return _("LiMail schickt der Liste eine Abmelde-Anfrage ({host}). Sonst wird nichts übertragen.", host=host)
        if mailto:
            return _("LiMail schickt eine Abmelde-E-Mail an {address}.", address=unquote(mailto.split(":", 1)[1].split("?", 1)[0]))
        return _("Die Abmeldeseite der Liste wird geöffnet ({host}).", host=host)

    def create_mailbox(self, account_id, name):
        clean = name.strip()
        if not clean:
            return

        def work():
            problem = self.backend.create_mailbox(account_id, clean)
            self.main(lambda: self.fail(problem) if problem else self.refresh())
        self.background(work)

    def rename_mailbox(self, account_id, name, new_name):
        clean = new_name.strip()
        if not clean or clean == name.rsplit("/", 1)[-1]:
            return

        def work():
            problem = self.backend.rename_mailbox(account_id, name, clean)
            self.main(lambda: self.fail(problem) if problem else self.refresh())
        self.background(work)

    def delete_mailbox(self, account_id, name):
        def work():
            problem = self.backend.delete_mailbox(account_id, name)

            def done():
                if problem:
                    self.fail(problem)
                    return
                self.store.set_mailboxes(account_id, [b for b in self.store.mailboxes(account_id) if b.name != name])
                self.changed("sidebar")
                self.changed("mails")
                self.refresh()
            self.main(done)
        self.background(work)

    def remove_account(self, account):
        self.store.remove_account(account.id)
        self.remove_password(account.id)
        self.changed("sidebar")
        self.changed("mails")

    # ---------- search (card d3453ff7) ----------

    def results(self, search, here=None):
        if not search.text.strip() and not search.tokens and search.person is None:
            return []
        boxes = self.search_boxes() if search.everywhere or here is None else list(here.boxes)
        query = searchquery.parse(search.text)
        if query.advanced:
            found = self._query_results(query, boxes)
        elif search.text.strip():
            found = self.store.search(search.text, limit=500, boxes=boxes)
            extra = [k for k in self.server_hits.get(search.text.strip(), ()) if boxes is None or (k[0], k[1]) in boxes]
            if extra:
                have = {(m.account, m.mailbox, m.header.uid) for m in found}
                found = sorted(found + [m for m in (self.store.get(*k) for k in extra if k not in have) if m], key=lambda m: -m.header.date)
        else:
            found = self.store.list(boxes or list(self.all_boxes()), limit=2000)
        who = search.person.address.lower() if search.person else None
        return [m for m in found if (who is None or m.header.sender_address.lower() == who or any(a.lower() == who for a in m.header.to))
                and (not search.tokens or self.matches(m, search.tokens))]

    def _query_results(self, query, boxes):
        """UND/ODER/NICHT, Kopfzeilen und Datum (card f9219d89): je ODER-Gruppe findet der Index die Kandidaten über die
        positiven Wörter, der Rest wird an der Mail geprüft; ohne solche Wörter alle Mails der Postfächer."""
        found = {}
        for group in query.groups or [[]]:
            plain = query.plain(group)
            if plain:
                candidates = self.store.search(" ".join(" ".join(t.words) for t in plain), limit=2000, boxes=boxes)
            else:
                candidates = self.store.list(boxes or list(self.all_boxes()), limit=5000)
            for m in candidates:
                if m.key not in found and searchquery.in_range(query, m) and searchquery.group_matches(group, m):
                    found[m.key] = m
        # „Auf dem Server suchen“ fand die Wörter der ersten Gruppe irgendwo im Text (card c26feba4).
        for k in self.server_hits.get(self.search.text.strip(), ()):
            m = self.store.get(*k)
            if m and m.key not in found and (boxes is None or (k[0], k[1]) in boxes) and searchquery.in_range(query, m) \
                    and query.groups and searchquery.group_matches(query.groups[0], m, server_found=True):
                found[m.key] = m
        return sorted(found.values(), key=lambda m: (-m.header.date, -m.header.uid))

    def search_words(self):
        query = searchquery.parse(self.search.text)
        if query.advanced:
            return query.words()
        return [w for w in re.split(r"[^\w]+", self.search.text.lower()) if w]

    def search_rows(self):
        """Like the Mac: "Top-Treffer" (the word in sender or subject, newest first – at most three), then all results."""
        found = self.results(self.search, self.search_here)
        if not found:
            return []
        words = self.search_words()

        def strong(m):
            hay = f"{m.header.sender} {m.header.sender_address} {m.header.subject}".lower()
            return words and all(re.search(r"(?<!\w)" + re.escape(w), hay) for w in words)
        top = [m for m in found if strong(m)][:3]
        if not top or len(found) <= 3:
            return [(m, 1, "mail") for m in found]
        # What stands under „Top-Treffer“ is not listed a second time (Michelle 07.10., f6474aa1 – nothing twice).
        rest = [m for m in found if m not in top]
        return ([(None, 0, "heading:" + _("Top-Treffer"))] + [(m, 1, "mail") for m in top] +
                ([(None, 0, "heading:" + _("Weitere Ergebnisse"))] + [(m, 1, "mail") for m in rest] if rest else []))

    def remember_search(self, text):
        t = text.strip()
        if t:
            self.recent_searches = [t] + [x for x in self.recent_searches if x != t][:4]

    # ---------- writing (cards b78b1a60, bf1c20d0, 2896be5c) ----------

    def default_account(self, mail=None, source=None):
        """Who writes a new mail, like Apple (card b5693086, twin of AppModel.defaultAccount): the mail's account, else the
        account of the mailbox selected now (one account's), else the Standard-Account, else the first."""
        if mail is not None:
            found = self.store.account(mail.account)
            if found:
                return found
        here = {a for a, _box in (source.boxes if source is not None else ())}
        if len(here) == 1:
            found = next((a for a in self.enabled_accounts() if a.id in here), None)
            if found:
                return found
        chosen = self.store.setting("standard_konto")
        enabled = self.enabled_accounts()
        return next((a for a in enabled if str(a.id) == chosen), None) or (enabled[0] if enabled else None)

    def signed(self, d):
        """The account's signature above the quote (Apple), and its Signieren/Verschlüsseln defaults (card a43b03f3)."""
        sig = self.signature(d.account).rstrip()
        d = d if not sig.strip() else d.with_(text="\n\n" + sig + d.text)
        # „Immer Blindkopie an mich“ like iOS (card 2aa72fd5): one's own address in Blindkopie, once.
        account = self.store.account(d.account)
        if self.store.setting("blindkopie_an_mich") == "1" and account and account.email.lower() not in d.bcc.lower():
            d = d.with_(bcc=", ".join(x for x in (d.bcc.strip(), account.email) if x))
        keychain = getattr(self.backend, "keychain", None)
        if keychain is not None and keychain.enabled() and keychain.kind(d.account):
            sign, encrypt = keychain.defaults(d.account)
            d = d.with_(sign=sign or d.sign, encrypt=encrypt or d.encrypt)
        return d

    def new_draft(self, mail=None, source=None, **fields):
        account = self.default_account(mail, source)
        if account is None:
            return None
        d = self.signed(drafts.Draft(account.id))
        if fields:
            text = fields.pop("text", "")
            d = d.with_(**fields, text=text + d.text)
        return d

    def reply_draft(self, mail, body, all_=False):
        account = self.store.account(mail.account)
        if account is None:
            return None
        d = drafts.reply(mail.account, mail.mailbox, mail.header, body.plain() if body else mail.preview, account.email, all_,
                         quote_level=self.store.setting("zitatebene", "1") != "0")
        # An encrypted mail is answered encrypted (Apple does the same).
        if body is not None and body.security is not None and body.security.encrypted:
            d = d.with_(encrypt=True, sign=True)
        return self.signed(d)

    def forward_draft(self, mail, body):
        d = self.signed(drafts.forward(mail.account, mail.header, body.plain() if body else mail.preview, mail.mailbox))
        return self.with_files(d, body)

    def with_files(self, d, body):
        """A received mail's attachments into a draft (Weiterleiten, a saved draft opened again)."""
        if body is None:
            return d
        files = []
        for i, a in enumerate(body.attachments):
            data = body.bytes(i)
            if data is None:
                continue
            fid = str(uuid.uuid4())
            self.store.put_attachment(fid, data)
            files.append(drafts.Attached(fid, a.name, a.type, len(data)))
        return d.with_(files=d.files + tuple(files))

    def draft_from_saved(self, mail, body):
        """A mail in Entwürfe opens for writing, like Apple – not for reading."""
        h = mail.header
        d = drafts.Draft(mail.account, to=", ".join(h.to), cc=", ".join(h.cc), subject=h.subject,
                         text=body.plain() if body else mail.preview, saved=drafts.Ref(mail.account, mail.mailbox, h.uid, h.message_id))
        return self.with_files(d, body)

    def attach(self, d, name, kind, data):
        fid = str(uuid.uuid4())
        self.store.put_attachment(fid, data)
        return d.with_(files=d.files + (drafts.Attached(fid, name, kind, len(data)),))

    def detach(self, d, f):
        self.store.remove_attachment(f.id)
        return d.with_(files=tuple(x for x in d.files if x.id != f.id))

    # Open compose windows are kept in the encrypted database on every change: if the app is closed mid-sentence,
    # they come back exactly as they were.
    def open_drafts(self):
        try:
            items = json.loads(self.store.setting(OPEN_DRAFTS) or "{}")
        except ValueError:
            items = {}
        return {k: d for k, v in items.items() if (d := drafts.decode(v))}

    def keep_open(self, window_id, d):
        items = {k: drafts.encode(v) for k, v in self.open_drafts().items()}
        if d is None:
            items.pop(window_id, None)
        else:
            items[window_id] = drafts.encode(d)
        self.store.set_setting(OPEN_DRAFTS, json.dumps(items))

    def discard_draft(self, window_id, d):
        """"Entwurf löschen": gone here and, if it was saved before, from the server's Entwürfe too."""
        self.keep_open(window_id, None)
        for f in d.files:
            self.store.remove_attachment(f.id)
        if d.saved:
            saved = self.store.get(d.saved.account, d.saved.mailbox, d.saved.uid)
            if saved:
                self.move_to([saved], None)

    def save_draft(self, window_id, d, done):
        """"Entwurf sichern": into the account's Entwürfe (replacing the earlier copy). done(problem)."""
        def work():
            try:
                problem = self.backend.save_draft(d)
            except Exception as error:
                problem = self.why(error)

            def finish():
                if problem is None:
                    self.keep_open(window_id, None)
                    for f in d.files:
                        self.store.remove_attachment(f.id)   # the server copy has them now
                    self.refresh()
                done(problem)
            self.main(finish)
        self.background(work)

    def send(self, window_id, d):
        """Senden widerrufen (card f27e3d9d): the mail waits out the seconds, then really leaves. Returns a problem in words
        (wrong address) or None. The draft stays in the database until it has left – a crash loses nothing."""
        try:
            if not any(d.recipients()):
                return _("Bitte gib mindestens einen Empfänger ein.")
        except drafts.BadAddress as error:
            return str(error)
        seconds = self.undo_seconds()
        if seconds <= 0:
            self.transmit(d, window_id)
            return None
        self._ticket += 1
        ticket = self._ticket
        self.pending_sends[ticket] = (window_id, d)
        self.changed("pending")

        def go():
            if ticket in self.pending_sends:
                self.pending_sends.pop(ticket)
                self.changed("pending")
                self.transmit(d, window_id)
        self.after(seconds * 1000, go)
        return None

    def undo_send(self):
        """"Senden widerrufen": nothing left the computer – returns (window_id, draft) to open again, or None."""
        if not self.pending_sends:
            return None
        ticket = max(self.pending_sends)
        window_id, d = self.pending_sends.pop(ticket)
        self.changed("pending")
        return window_id, d

    def send_later(self, window_id, d, at):
        """Später senden: the mail waits in the Postausgang until [at], then leaves by itself (the computer must be on)."""
        try:
            d.recipients()
        except drafts.BadAddress as error:
            return str(error)
        self.store.queue(d.account, drafts.encode(d), send_at=at)
        self.keep_open(window_id, None)
        self.say(_("Wird {when} gesendet.", when=when_text(at)))
        self.changed("mails")
        return None

    def transmit(self, d, window_id=None, reopen=None):
        """Sends now; no connection → Postausgang; refused → the mail comes back with the reason (reopen(d, problem))."""
        def work():
            try:
                problem = self.backend.send(d)
            except NoConnection as error:
                self.main(lambda: self._queue(d, window_id, error.reason))
                return
            except Exception as error:
                problem = str(error) or _("Unbekannter Fehler")

            def finish():
                if problem is None:
                    if window_id:
                        self.keep_open(window_id, None)
                    if self.send_sound():
                        self.sent_sound()
                    self.refresh()
                elif reopen:
                    reopen(d, problem)
                else:
                    # Not sent: the window opens again with the reason, nothing is lost.
                    self.failed_sends.append((window_id, d, problem))
                    self.changed("send-failed")
            self.main(finish)
        self.background(work)

    def take_failed(self):
        items, self.failed_sends = self.failed_sends, []
        return items

    def _queue(self, d, window_id, reason=None):
        qid = self.store.queue(d.account, drafts.encode(d))
        if reason:
            self.store.set_queue_problem(qid, reason)
        if window_id:
            self.keep_open(window_id, None)
        self.say(_("Keine Verbindung. Die E-Mail liegt im Postausgang und wird gesendet, sobald du online bist."))
        self.changed("mails")
        self.changed("sidebar")

    def flush_outbox(self):
        if not self.store.outbox():
            return

        def work():
            sent = []
            try:
                outbox_module.flush(self.store, self.backend, sent=lambda: sent.append(1))
            except Exception:
                pass

            def finish():
                self.changed("mails")
                self.changed("sidebar")
                if sent and self.send_sound():
                    self.sent_sound()
            self.main(finish)
        self.background(work)

    def outbox_rows(self):
        """The Postausgang as list rows: to whom, subject, and why it still waits (or when it will leave)."""
        from .mail.client import Header
        rows = []
        for q in self.store.outbox():
            d = drafts.decode(q.draft)
            if d is None:
                continue
            account = self.store.account(d.account)
            why = q.problem or (_("Wird {when} gesendet.", when=when_text(q.send_at)) if q.send_at > self.clock()
                                else _("Wartet auf eine Verbindung."))
            h = Header(uid=-q.id, message_id=None, sender=account.name if account else "", sender_address=account.email if account else "",
                       to=[a for _n, a in self._loose(d.to)], subject=d.subject, date=q.send_at or self.clock(), seen=True,
                       flagged=False, answered=False, size=0, attachments=bool(d.files))
            from .store import Stored
            rows.append((Stored(d.account, "", h, why), 1, "queued"))
        return rows

    @staticmethod
    def _loose(text):
        import email.utils
        return [x for x in email.utils.getaddresses([text or ""]) if x[1]]

    def queued_for(self, mail):
        return next((q for q in self.store.outbox() if q.id == -mail.header.uid), None)

    def edit_queued(self, q):
        """A mail in the Postausgang opens for writing (it leaves the queue; sending puts it back if still offline)."""
        d = drafts.decode(q.draft)
        if d is None:
            return None
        self.store.unqueue(q.id)
        self.changed("sidebar")
        return d

    # ---------- Newsletter-Werkstatt (card d716bc38) ----------

    def newsletters(self):
        from . import newsletter
        out = []
        for text in self.store.newsletters():
            try:
                out.append(newsletter.Newsletter.from_json(text))
            except (ValueError, KeyError):
                pass
        return out

    def save_newsletter(self, doc):
        self.store.save_newsletter(doc.id, doc.to_json())

    def delete_newsletter(self, doc):
        for b in doc.bausteine:
            if b.bild:
                self.store.remove_attachment(b.bild)
        self.store.delete_newsletter(doc.id)

    def groups(self):
        from . import newsletter
        return sorted((newsletter.Group.from_json(t) for t in self.store.groups()), key=lambda g: g.name.lower())

    def save_group(self, group):
        self.store.save_group(group.id, group.to_json())

    def delete_group(self, group):
        self.store.delete_group(group.id)

    def newsletter_context(self, doc, group, account, vorname=""):
        from . import newsletter
        from .i18n import _ as tr
        return newsletter.Context(vorname=vorname, anrede_alle=group.anrede if group else "zusammen", absender_name=account.name,
                                  absender_adresse=account.email, gruppe=group.name if group else "",
                                  abmelden=newsletter.unsubscribe_link(account.email, doc.titel),
                                  hinweis=tr("Du bekommst diese E-Mail, weil du in der Liste „{gruppe}“ von {absender} stehst."),
                                  abmelden_text=tr("Abmelden"))

    def newsletter_images(self, doc):
        out = {}
        for b in doc.bausteine:
            if b.art == "bild" and b.bild:
                data = self.store.attachment(b.bild)
                if data:
                    kind = "image/jpeg" if data[:3] == b"\xff\xd8\xff" else "image/png" if data[:4] == b"\x89PNG" else "image/gif" \
                        if data[:3] == b"GIF" else "image/webp" if data[8:12] == b"WEBP" else "application/octet-stream"
                    out[b.bild] = (kind, data)
        return out

    def send_newsletter(self, doc, group, account):
        """Into the Postausgang – one mail per person (with their first name) or one with Bcc; returns how many mails or a
        problem in words. Sent one by one, "Gesendet" keeps one record instead (Olaf 07.10., card bc500c51): never sent,
        To: everyone, „X-LiMail-Einzeln: <group>“ – LiMail shows „Einzeln gesendet an N Personen aus ‚…‘“ with the list."""
        from . import newsletter
        if account is None:
            return _("Kein Account")
        people = group.active() if group else []
        if not people:
            return _("In dieser Liste steht niemand (oder alle haben sich abgemeldet).")
        images = self.newsletter_images(doc)
        mails = []
        if doc.einzeln:
            for i, m in enumerate(people):
                ctx = self.newsletter_context(doc, group, account, newsletter.first_name(m.name))
                to = f"{m.name} <{m.adresse}>" if m.name else m.adresse
                msg = newsletter.build_mail(doc, ctx, account.name, account.email, to=to, images=images)
                mails.append((to, "", msg, True, False))
            # The record: the general greeting, all recipients – it only goes into "Gesendet", nobody receives it.
            everyone = ", ".join(f"{m.name} <{m.adresse}>" if m.name else m.adresse for m in people)
            record = newsletter.build_mail(doc, self.newsletter_context(doc, group, account), account.name, account.email,
                                           to=everyone, images=images)
            record["X-LiMail-Einzeln"] = group.name
            del record["List-Unsubscribe"]   # one's own record: no „Abmelden“ banner (Michelle 07.10.)
            mails.append((account.email, "", record, False, True))
        else:
            ctx = self.newsletter_context(doc, group, account)
            bcc = [m.adresse for m in people]
            msg = newsletter.build_mail(doc, ctx, account.name, account.email, to=account.email, bcc=bcc, images=images)
            mails.append((account.email, ", ".join(bcc), msg, False, False))
        for to, bcc, msg, no_copy, copy_only in mails:
            raw = msg.as_bytes(policy=msg.policy.clone(linesep="\r\n"))
            fid = str(uuid.uuid4())
            self.store.put_attachment(fid, raw)
            self.store.queue(account.id, drafts.encode(drafts.Draft(account.id, to=to, bcc=bcc, subject=msg["Subject"], raw=fid,
                                                                     no_copy=no_copy, copy_only=copy_only)))
        self.changed("sidebar")
        self.flush_outbox()
        return len([m for m in mails if not m[4]])

    # ---------- Zusammenspiel (card 70d42583) ----------

    def open_link(self, url, ask):
        """mailto: opens a new mail right here; everything else asks first (ask(clean_url))."""
        if url.lower().startswith("mailto:"):
            m = drafts.parse_mailto(url)
            return self.new_draft(to=m.to, cc=m.cc, bcc=m.bcc, subject=m.subject, text=m.body)
        ask(clean_link(url))
        return None


def role_title(role):
    return {INBOX: _("Eingang"), DRAFTS: _("Entwürfe"), SENT: _("Gesendet"), JUNK: _("Spam"), TRASH: _("Papierkorb"),
            ARCHIVE: _("Archiv")}.get(role, role)


def when_text(at):
    """"heute um 18:00", "morgen um 08:00", "am 12.10. um 09:30"."""
    d = datetime.fromtimestamp(at / 1000)
    today = datetime.now().date()
    clock = d.strftime("%H:%M")
    if d.date() == today:
        return _("heute um {time}", time=clock)
    if (d.date() - today).days == 1:
        return _("morgen um {time}", time=clock)
    return _("am {date} um {time}", date=d.strftime("%d.%m."), time=clock)
