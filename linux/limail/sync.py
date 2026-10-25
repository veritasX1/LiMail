"""Brings one account up to date (card 5da3fb2d): the server's mailboxes, the newest headers of the mailboxes the user
sees most, preview lines and offline copies for new mails. The server stays the truth – flags changed elsewhere come
back, mails deleted elsewhere go. Twin of Sync.kt."""

import logging
import time
from dataclasses import dataclass, field, replace

from . import rules as rules_module
from .mail import body as bodies
from .mail import draft as drafts
from . import spam
from .mail.client import ARCHIVE, DRAFTS, INBOX, JUNK, OTHER, SENT, TRASH
from .mail.draft import now_ms
from .store import Stored

log = logging.getLogger("limail.abgleich")   # each step and its time (card 761bc242) – roles and numbers only, never names

DEFAULT_ROLES = {INBOX, SENT, DRAFTS, ARCHIVE, JUNK, TRASH, OTHER}   # every mailbox, the own ones too – like Apple (card 060c36a4)
INBOX_ONLY, OTHERS, ALL = "INBOX", "OTHERS", "ALL"   # what a sync does (card 761bc242): the open app the inbox first, the rest after
SWEEP_EVERY_MS = 10 * 60_000    # how often the sync also asks the mailboxes besides the inbox for flags changed elsewhere
FILL_CHUNK = 25                 # mails per FETCH when keeping texts for offline reading (Olaf: „immer arbeitsfähig“) – small,
                                # so each lands soon (card 0762c67c)
OFFLINE_MAX_BYTES = 2_000_000   # bigger ones (large attachments) load when opened


@dataclass
class Result:
    new_mails: int
    mailboxes: int
    new_in_inbox: list = field(default_factory=list)   # what a notification tells about


class Sync:
    def __init__(self, store, client_of, opener=None):
        """opener(raw, header) → Body: the backend's, which also opens signed and encrypted mails."""
        self.store, self.client_of = store, client_of
        self.opener = opener or (lambda raw, _header: bodies.parse(raw))

    def account(self, account, depth=200, roles=DEFAULT_ROLES, also=(), mail=None, on_inbox=None, scope=ALL):
        """also: further mailboxes to bring up to date (the one the user opened in the sidebar).
        mail: a client already connected (the backend's, which replayed offline actions on it first).
        on_inbox: called once the inbox is through – the other mailboxes follow (card 4da1fc23)."""
        mail = mail or self.client_of(account)
        with mail.connected():
            return self._account_with(mail, account, depth, roles, also, on_inbox or (lambda: None), scope)

    def _account_with(self, mail, account, depth, roles, also, on_inbox, scope=ALL):
        """Card 761bc242 (twin of Sync.accountTimed, Olaf: „blitzschnell“): which mailboxes there are (LIST) and a STATUS
        of each – then the inbox first (card 4da1fc23), then only the mailboxes whose counts changed. Every few minutes
        a sweep also asks the others for flags changed elsewhere."""
        store = self.store
        fresh, inbox = 0, []
        start = time.monotonic()
        swept_at = int(store.setting(f"rundgang_{account.id}") or 0)
        sweep = scope != INBOX_ONLY and not 0 <= now_ms() - swept_at <= SWEEP_EVERY_MS
        boxes = self._timed("LIST", mail.mailbox_names)
        wanted = [b for b in boxes if b.role in roles or b.name in also]
        status = self._timed(f"STATUS ×{len(wanted)}", lambda: mail.statuses([b.name for b in wanted]))
        store.set_mailboxes(account.id, [replace(b, unread=status[b.name].unread, total=status[b.name].total) if b.name in status else b
                                         for b in boxes])
        if sweep:
            store.set_setting(f"rundgang_{account.id}", str(now_ms()))
        ordered = [b for b in sorted(wanted, key=lambda b: b.role != INBOX)
                   if scope == ALL or (b.role == INBOX) == (scope == INBOX_ONLY)]
        for i, box in enumerate(ordered):
            label = "Eingang" if box.role == INBOX else f"Postfach {i} ({box.role}{', virtuell' if box.virtual else ''})"
            look = box.role == INBOX or sweep or box.name in also
            if box.virtual and not sweep and box.name not in also:   # Gmail's views change with every new mail
                log.info("%s: bis zum Rundgang", label)
                continue
            # The inbox's new rows show as soon as their headers are here – texts and previews follow (Michelle 24.10.).
            told = []
            shown = (lambda: (told.append(True), on_inbox())) if box.role == INBOX else (lambda: None)
            fresh += self._timed(label, lambda box=box, look=look, shown=shown: self._box(mail, account, box, status.get(box.name), boxes,
                                                                                           depth, inbox, look, shown))
            if box.role == INBOX and not told:
                on_inbox()
        if scope != OTHERS and not any(b.role == INBOX for b in ordered):
            on_inbox()
        log.info("Konto %s gesamt %d ms", account.id, (time.monotonic() - start) * 1000)
        return Result(fresh, len(boxes), inbox)

    @staticmethod
    def _timed(what, step):
        start = time.monotonic()
        try:
            return step()
        finally:
            log.info("%s %d ms", what, (time.monotonic() - start) * 1000)

    def _box(self, mail, account, box, status, boxes, depth, inbox, look, shown=lambda: None):
        """Card 761bc242 (twin of Sync.box): the same counts as after the last sync = no mail came, went or was read there.
        Flags changed elsewhere then come by CHANGEDSINCE – when look (the inbox, a sweep, the mailbox open on screen)."""
        store = self.store
        stand, seq_key = f"stand_{account.id}_{box.name}", f"modseq_{account.id}_{box.name}"
        seq = store.setting(seq_key)
        before = store.setting(stand)
        if status is None or status.counts != before:
            log.info("  kein STATUS" if status is None else "  geändert: %s → %s", *(() if status is None else (before or "–", status.counts)))
            # Only additions (as many more mails as UIDNEXT rose, same UIDVALIDITY): just the new headers and the flags
            # changed since – not the 200 flags again (card 761bc242).
            old = [int(x) for x in before.split("/")] if before and before.count("/") == 3 else None
            if status is not None and old is not None and old[3] and status.uid_validity and old[3] != status.uid_validity:
                # Neue UIDVALIDITY (Postfach neu angelegt): die alten UIDs gelten nicht mehr – sonst erbte eine neue Mail mit
                # wiederverwendeter UID Kopf, Text und „gesehen“ einer alten und fiele sofort unter die Löschfrist (Michelle, 06ad5f68).
                log.info("  UIDVALIDITY %s → %s: Postfach neu gelesen", old[3], status.uid_validity)
                store.clear_mailbox(account.id, box.name)
                store.set_setting(seq_key, "")
                old = None
            added = (status is not None and old is not None and seq and status.modseq > 0 and old[3] == status.uid_validity
                     and status.total - old[0] == status.uid_next - old[2] and status.total > old[0])
            delta = ([], mail.arrived_since(box.name, old[2])) if added else None
            n = self._box_changed(mail, account, box, boxes, depth, inbox, delta, shown)
            if added:   # flags changed elsewhere meanwhile – after the new rows are on screen
                here = set(store.sizes(account.id, box.name))
                store.put_flags(account.id, box.name, [f for f in mail.changed_since(box.name, int(seq)) if f.uid in here])
        elif not look:
            log.info("  unverändert")
            return 0   # its modseq stays: the next sweep asks from there
        elif status.modseq > 0 and seq:
            if status.modseq != int(seq):
                changed = mail.changed_since(box.name, int(seq))
                here = set(store.sizes(account.id, box.name))
                store.put_flags(account.id, box.name, [f for f in changed if f.uid in here])
                log.info("  nur Markierungen: %d", len(changed))
            else:
                log.info("  unverändert")
            n = 0
        else:
            n = self._box_changed(mail, account, box, boxes, depth, inbox)   # without CONDSTORE flags only show in a full look
        if status is not None:   # only now: a sync broken off in between does it again next time
            store.set_setting(stand, status.counts)
            store.set_setting(seq_key, str(status.modseq))
        return n

    def _box_changed(self, mail, account, box, boxes, depth, inbox, delta=None, shown=lambda: None):
        """One mailbox up to date; returns how many mails were new in it. New inbox mails worth a notification go to inbox.
        delta: only additions – (changed flags, new headers) from arrived_since; nothing went then. shown: the new
        headers are in the store (the list can show them)."""
        store = self.store
        sizes = store.sizes(account.id, box.name)
        known = set(sizes)
        # The very first look at a mailbox only learns what is there; from then on whatever comes is new – even if the
        # mailbox was empty the first time.
        seen_before = bool(known) or store.setting(f"abgeglichen_{account.id}_{box.name}") == "1"
        # Only the flags of mails already here, whole headers only for new ones (card 4da1fc23).
        states, new = delta or mail.changes(box.name, depth, known)
        store.put_headers(account.id, box.name, new)
        store.put_flags(account.id, box.name, [f for f in states if f.uid in known])
        if delta is None:
            # Fewer than [depth] mails = the whole mailbox came, so every older UID can be checked; otherwise only from
            # the oldest asked-about one on (older ones were not asked about).
            uids = [f.uid for f in states]
            store.remove_missing(account.id, box.name, 0 if len(states) < depth else min(uids), set(uids))
        # Blockiert und Spam wie Apple (card f9219d89): die Einstellungen in spam.py; Papierkorb und Spam auch nach eigener Wahl
        blocked = store.blocked() if spam.an(store, spam.BLOCKIERT_FILTER) else set()
        trash = store.mailbox_of(account.id, TRASH)
        junk = store.mailbox_of(account.id, JUNK)
        # Newsletter-Werkstatt (card d716bc38): an answer "Abmelden: …" takes the person off the lists by itself.
        if box.role == INBOX and seen_before:
            from . import newsletter
            for h in new:
                if newsletter.is_unsubscribe(h.subject):
                    newsletter.unsubscribe_everywhere(store, h.sender_address)
        # Blocked senders: their new mails go to the trash at once (on the server too) – never a notification.
        if box.role in (INBOX, JUNK) and blocked and trash and spam.blockiert_aktion(store) == spam.PAPIERKORB:   # also from Spam (Olaf 07.10.)
            for h in [h for h in new if h.sender_address.lower() in blocked]:
                try:
                    mail.move(box.name, h.uid, trash)
                    store.remove_mail(account.id, box.name, h.uid)
                except Exception:
                    pass
        if new:
            shown()   # the list may show the new rows now (blocked senders' mails are gone already); texts follow
        # The whole mail is fetched once: its preview line, and the mail kept (sealed) for reading offline. Here only the
        # new ones, a few at a time; older ones still without text come after the sync, by backfill (card 0762c67c).
        by_uid = {h.uid: h for h in new}
        wanted = [h.uid for h in new if h.size <= OFFLINE_MAX_BYTES]
        for start in range(0, len(wanted), FILL_CHUNK):
            try:
                raws = mail.raws(box.name, wanted[start:start + FILL_CHUNK])
            except Exception:
                raws = {}
            for uid, raw in raws.items():
                self._keep(account, box.name, uid, raw, by_uid.get(uid))
        # Regeln: on new inbox mails, once their text is known. Not on a first sync – setting up an account must not
        # move a whole old inbox around.
        handled = {}
        # Spam: was LiMail dafür hält, geht bei „In das Postfach für Spam bewegen“ dorthin – vor den Regeln oder danach
        spam_uids = {h.uid for h in new if box.role == INBOX and seen_before and spam.ist_spam(store, h)}
        bewegen = junk and junk != box.name and spam.aktion(store) == spam.BEWEGEN
        if bewegen and spam.an(store, spam.VOR_REGELN):
            self._spam_bewegen(account, mail, box.name, spam_uids, junk)
        if box.role == INBOX and seen_before and new:
            handled = self._apply_rules(account, mail, boxes, box.name, [h.uid for h in new if h.sender_address.lower() not in blocked
                                                                          and not (bewegen and spam.an(store, spam.VOR_REGELN) and h.uid in spam_uids)])
        if bewegen and not spam.an(store, spam.VOR_REGELN):
            self._spam_bewegen(account, mail, box.name, {u for u in spam_uids if handled.get(u) is not True}, junk)
        if box.role == INBOX and seen_before and new and store.setting("stumm_wegraeumen") == "1":
            handled = {**handled, **self._muted_away(account, mail, box.name, [h.uid for h in new if handled.get(h.uid) is not True])}
        # A first sync of a mailbox is not "new mail" – no flood of notifications after setup.
        if box.role == INBOX and seen_before:
            for h in new:
                # keine Mitteilung für Blockiertes und für Spam – auch wenn es markiert im Eingang bleibt
                if not h.seen and h.sender_address.lower() not in blocked and handled.get(h.uid) is not True and h.uid not in spam_uids:
                    inbox.append(store.get(account.id, box.name, h.uid) or Stored(account.id, box.name, h))
        if not seen_before:
            store.set_setting(f"abgeglichen_{account.id}_{box.name}", "1")
        return len(new)

    def _muted_away(self, account, mail, box, uids):
        """Mac „Stumm geschaltete E-Mails archivieren oder löschen“ (card f9219d89): new mails of a muted conversation go to the
        archive, or where there is none to the trash. Returns {uid: True} for the ones moved."""
        muted = self.store.muted()
        target = self.store.mailbox_of(account.id, ARCHIVE) or self.store.mailbox_of(account.id, TRASH)
        out = {}
        if not muted or not target or target == box:
            return out
        for uid in uids:
            m = self.store.get(account.id, box, uid)
            if m is None or not m.header.thread or m.header.thread not in muted:
                continue
            try:
                mail.move(box, uid, target)
                self.store.remove_mail(account.id, box, uid)
                out[uid] = True
            except Exception:
                pass
        return out

    def _spam_bewegen(self, account, mail, box, uids, junk):
        for uid in sorted(uids):
            try:
                mail.move(box, uid, junk)
                self.store.remove_mail(account.id, box, uid)
            except Exception:
                pass   # bleibt im Eingang, markiert – beim nächsten Mal nicht noch einmal (es ist dann nicht mehr neu)

    def _keep(self, account, box, uid, raw, header=None):
        """Keeps a whole mail, and its preview line if it has none yet."""
        store = self.store
        store.put_raw(account.id, box, uid, raw)
        existing = store.get(account.id, box, uid)
        if header is not None or (existing and not existing.preview):
            try:
                opened = self.opener(raw, header or (existing.header if existing else None))
                preview = opened.preview()
                if getattr(opened, "subject", None):   # protected headers: the real subject (card 035f022c)
                    store.set_subject(account.id, box, uid, opened.subject)
            except Exception:
                preview = ""
            store.set_preview(account.id, box, uid, preview)

    def backfill(self, account, mail, roles=DEFAULT_ROLES, limit=FILL_CHUNK):
        """Keeps the next few mails still without text for reading offline (card 0762c67c, twin of Sync.backfill) – the
        inbox first, newest first, big ones left out. Returns how many came; 0 = all of this account is here."""
        store = self.store
        boxes = sorted((b for b in store.mailboxes(account.id) if b.role in roles), key=lambda b: b.role != INBOX)
        for box in boxes:
            kept = store.raw_uids(account.id, box.name)
            wanted = sorted((u for u, size in store.sizes(account.id, box.name).items()
                             if u > 0 and u not in kept and size <= OFFLINE_MAX_BYTES), reverse=True)[:limit]
            if not wanted:
                continue
            raws = mail.raws(box.name, wanted)
            for uid, raw in raws.items():
                self._keep(account, box.name, uid, raw)
            if raws:
                return len(raws)
        return 0

    def _apply_rules(self, account, mail, boxes, box, uids):
        """Runs the switched-on rules over these new mails. Returns per UID whether the mail is out of sight now (moved,
        in the trash or marked read – then no notification)."""
        store = self.store
        active = [r for r in rules_module.decode(store.setting(rules_module.RULES)) if r.on and r.actions]
        if not active or not uids:
            return {}
        senders, vips = store.sender_categories(), set(store.vips())
        ctx = rules_module.Context(vips, lambda m: rules_module.category(m, senders, vips))
        out = {}
        for uid in uids:
            m = store.get(account.id, box, uid)
            if m is None:
                continue
            actions = [a for r in active if rules_module.matches(r.all, r.conditions, m, ctx) for a in r.actions]
            if not actions:
                continue
            gone = moved = False
            # Marks and forwards first, then at most one move – after that the mail is elsewhere.
            for a in sorted(actions, key=lambda a: a.kind in ("MOVE", "TRASH")):
                if moved:
                    break
                try:
                    if a.kind == "READ":
                        mail.set_flag(box, uid, "\\Seen", True)
                        store.set_seen(account.id, box, uid, True)
                        gone = True
                    elif a.kind == "FLAG":
                        color = max(0, min(6, int(a.value) if a.value.isdigit() else 0))
                        mail.set_flag_color(box, uid, color)
                        store.set_flag_color(account.id, box, uid, color)
                    elif a.kind == "FORWARD" and a.value.strip():
                        # Weiterleiten: the text goes into the Postausgang and leaves with the next send (attachments stay).
                        raw = store.raw(account.id, box, uid)
                        text = bodies.parse(raw).plain() if raw else m.preview
                        d = drafts.forward(account.id, m.header, text).with_(to=a.value.strip())
                        store.queue(account.id, drafts.encode(d))
                    elif a.kind in ("MOVE", "TRASH"):
                        target = store.mailbox_of(account.id, TRASH) if a.kind == "TRASH" \
                            else next((b.name for b in boxes if b.name == a.value), None)
                        if target and target != box:
                            mail.move(box, uid, target)
                            store.remove_mail(account.id, box, uid)
                            gone = moved = True
                except Exception:
                    pass
            out[uid] = gone
        return out
