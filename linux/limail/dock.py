"""Die Zahl am Dock-Symbol (Karte 4b9e04a4).

Ubuntu-Dock zählt sonst die GNOME-Mitteilungen je App – LiMail schickt eine pro Mail und nahm sie nie zurück, also
stand dort 10, obwohl alles gelesen war. Jetzt:
  1. die echte Zahl ungelesener Mails in den Eingängen über com.canonical.Unity.LauncherEntry (hat mit
     „application-counter-overrides-notifications“ Vorrang vor den Mitteilungen),
  2. eine Mitteilung verschwindet, sobald ihre Mails gelesen sind – auch wenn das am Handy geschah.
Welche Mitteilung zu welchen Mails gehört, merkt sich LiMail in der Einstellung „mitteilungen“, damit auch nach einem
Neustart noch zurückgenommen werden kann."""

import json

from gi.repository import GLib

PATH = "/io/github/veritasx1/LiMail/dock"


class Dock:
    def __init__(self, app, desktop_id):
        self.app = app
        self.uri = "application://" + desktop_id
        self.shown = None

    def count(self, n):
        """Sends the number only when it changed; 0 hides the bubble (and then no stale notifications are left)."""
        if n == self.shown:
            return
        conn = self.app.get_dbus_connection()
        if conn is None:
            return
        props = {"count": GLib.Variant("x", n), "count-visible": GLib.Variant("b", n > 0)}
        try:
            conn.emit_signal(None, PATH, "com.canonical.Unity.LauncherEntry", "Update",
                             GLib.Variant("(sa{sv})", (self.uri, props)))
            self.shown = n
        except GLib.Error:
            pass


class Notes:
    """Notification id → the mails it tells about, as [[konto, postfach, uid], …]."""

    KEY = "mitteilungen"

    def __init__(self, store):
        self.store = store

    def _load(self):
        try:
            return json.loads(self.store.setting(self.KEY) or "{}")
        except (ValueError, TypeError):
            return {}

    def add(self, note_id, mails):
        notes = self._load()
        notes[note_id] = [[m.account, m.mailbox, m.header.uid] for m in mails]
        self.store.set_setting(self.KEY, json.dumps(notes))

    def read_ones(self):
        """Ids whose mails are all read, moved or deleted – they go; the rest stay remembered."""
        notes = self._load()
        if not notes:
            return []
        done = []
        for note_id, mails in notes.items():
            if all(self._done(*m) for m in mails):
                done.append(note_id)
        if done:
            for note_id in done:
                notes.pop(note_id, None)
            self.store.set_setting(self.KEY, json.dumps(notes))
        return done

    def leftovers(self, inboxes, limit=300):
        """Once, for the notifications sent before 4b9e04a4 (nothing remembered them): the ids of read mails in the
        inboxes – withdrawing an id that has no notification does nothing."""
        if self.store.setting(self.KEY) is not None:
            return []
        self.store.set_setting(self.KEY, "{}")
        ids = ["neu"]
        for account, mailbox in inboxes:
            rows = self.store._rows("SELECT uid FROM mails WHERE konto = ? AND postfach = ? AND gelesen = 1 "
                                    "ORDER BY datum DESC LIMIT ?", (account, mailbox, limit))
            ids += [f"mail-{account}-{r[0]}" for r in rows]
        return ids

    def _done(self, account, mailbox, uid):
        mail = self.store.get(account, mailbox, uid)
        return mail is None or mail.header.seen
