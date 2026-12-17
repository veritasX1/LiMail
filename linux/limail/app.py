"""LiMail for Ubuntu – e-mail in the look and feel of Apple Mail on the Mac (card f249ef20).

    limail                                   open the window
    limail mailto:erika@beispiel.de?subject=…  a new mail (LiMail is the computer's mail program)
    limail limail://message/<Message-ID>      open that mail (the link back from a note or an appointment)
    limail --verfassen [--an A] [--betreff B] [--text T] [--anhang DATEI …]   a new mail, shown before anything is sent
LIMAIL_DEMO=1: invented accounts and mails on a test server inside the app – real data stays untouched."""

import os
import sys
import threading
import time
import urllib.parse
from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, GLib, Gtk

from . import theme
from .backend import Backend
from .i18n import _
from .model import Model
from .store import DatabaseLocked, MailStore
from .vault import KeyMissing

APP_ID = "io.github.veritasx1.LiMail"
HERE = Path(__file__).resolve().parent


def load_css():
    provider = Gtk.CssProvider()
    provider.load_from_path(str(HERE / "style.css"))
    display = Gdk.Display.get_default()
    Gtk.StyleContext.add_provider_for_display(display, provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    Gtk.IconTheme.get_for_display(display).add_search_path(str(HERE / "icons"))


class Push:
    """Neue E-Mails sofort (card 5da3fb2d): one IMAP IDLE connection per account on its inbox while LiMail runs.
    A new mail starts a normal sync; a lost connection is tried again after a pause."""

    def __init__(self, app):
        self.app = app
        self.running = True
        self.threads = {}

    def update(self):
        model = self.app.model
        for account in model.enabled_accounts():
            if account.id not in self.threads or not self.threads[account.id].is_alive():
                t = threading.Thread(target=self.watch, args=(account.id,), daemon=True)
                self.threads[account.id] = t
                t.start()

    def watch(self, account_id):
        pause = 30
        while self.running:
            model = self.app.model
            account = model.store.account(account_id)
            if account is None or not account.enabled:
                return
            inbox = model.store.mailbox_of(account_id, "INBOX") or "INBOX"
            started = time.time()
            try:
                client = model.backend.client(account)
                supported = client.idle(inbox, lambda: self.running and self._still(account_id),
                                        lambda: GLib.idle_add(lambda: model.refresh() and False))
                if supported is False:
                    return   # the server has no IDLE: the timer in the window does the fetching
                pause = 30
            except Exception:
                pause = min(pause * 2, 600) if time.time() - started < 60 else 30
            for _ in range(pause):
                if not self.running:
                    return
                time.sleep(1)

    def _still(self, account_id):
        a = self.app.model.store.account(account_id)
        return a is not None and a.enabled

    def stop(self):
        self.running = False


class Application(Adw.Application):
    def __init__(self, store=None, backend=None, vault=None, application_id=APP_ID):
        super().__init__(application_id=application_id, flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE)
        self.store, self.backend, self.vault = store, backend, vault
        self.model = None
        self.window = None
        self.push = None
        action = Gio.SimpleAction.new("open-message", GLib.VariantType.new("s"))
        action.connect("activate", lambda _a, v: self.open_message(v.get_string()))
        self.add_action(action)

    def do_startup(self):
        Adw.Application.do_startup(self)
        theme.load_font()
        from .reader import clear_private_dir
        clear_private_dir()

    def _ensure(self):
        if self.model is not None:
            return
        if self.store is None:
            from .store import data_dir
            from .vault import KeyringVault
            self.vault = KeyringVault(os.environ.get("LIMAIL_PROFIL") or "standard")
            # A sealed database without its key stays as it is – no fresh key that could never open it (card 2bee39c9).
            sealed = (data_dir() / "mails.db.enc").exists()
            self.store = MailStore(self.vault.database_key(create=not sealed))
        self.backend = self.backend or Backend(self.store, self.vault, inbox_first=True)

        def background(work):
            threading.Thread(target=work, daemon=True).start()

        def main(work):
            # Results of background work come back before idle drawing chores (and inside nested loops such as dialogs).
            GLib.idle_add(lambda: work() and False, priority=GLib.PRIORITY_DEFAULT)

        def after(ms, work):
            GLib.timeout_add(ms, lambda: work() and False)
        self.model = Model(self.store, self.backend, background, main, after, remove_password=self.vault.forget, notify=self.notify_new)
        from . import sound
        self.model.sent_sound = sound.play_sent

    def do_command_line(self, command_line):
        args = command_line.get_arguments()[1:]
        try:
            self._ensure()
        except (KeyMissing, DatabaseLocked) as error:
            self.store = None
            if getattr(self, "locked_window", None) is not None and self.locked_window.get_visible():
                self.locked_window.present()
            else:
                self._locked(missing=isinstance(error, KeyMissing))
            return 1
        except Exception as error:   # keyring locked or missing: say so instead of a stack trace
            self._fatal(str(error))
            return 1
        first = self.window is None
        self.activate()
        if "--verfassen" in args:
            self.compose_from_args(args, command_line.get_cwd() or os.getcwd())
        for arg in args:
            if arg.lower().startswith("mailto:"):
                d = self.model.open_link(arg, lambda _u: None)
                if d is not None:
                    self.window.open_compose(d)
            elif arg.lower().startswith("limail://message/"):
                self.open_message(urllib.parse.unquote(arg[len("limail://message/"):]))
        if first:
            self.window.restore_drafts()
        return 0

    def _bare_window(self, content, width, height):
        """A window for what stands before the mail window (card 2bee39c9, Michelle: HIG): header bar with the window
        buttons but no title, Esc closes."""
        load_css()
        window = Adw.ApplicationWindow(application=self, title="LiMail", default_width=width, default_height=height)
        view = Adw.ToolbarView(content=content)
        view.add_top_bar(Adw.HeaderBar(show_title=False))
        window.set_content(view)
        keys = Gtk.ShortcutController()
        keys.add_shortcut(Gtk.Shortcut(trigger=Gtk.ShortcutTrigger.parse_string("Escape"),
                                       action=Gtk.CallbackAction.new(lambda *_a: window.close() or True)))
        window.add_controller(keys)
        return window

    def _fatal(self, text):
        status = Adw.StatusPage(title=_("LiMail kann nicht starten"), description=text, icon_name="dialog-warning-symbolic")
        self._bare_window(status, 520, 440).present()

    def _locked(self, missing):
        """The database is there but its key is not (card 2bee39c9): say what happened, that nothing was changed, and offer
        a way out – enter the key from the old computer, or start over with the old database set aside."""
        from .store import data_dir
        cause = _("Auf diesem Computer liegt eine verschlüsselte Mail-Datenbank, aber der passende Schlüssel fehlt im "
                  "Schlüsselbund – zum Beispiel nach dem Umzug auf einen neuen Computer.") if missing else \
            _("Der Schlüssel im Schlüsselbund passt nicht zur Mail-Datenbank auf diesem Computer – zum Beispiel, weil die "
              "Datenbank von einem anderen Computer stammt.")
        text = cause + "\n\n" + _("LiMail hat nichts verändert.") + "\n\n" + \
            _("Gib den Schlüssel vom alten Computer ein. Oder beginne neu: Die alte Datenbank wird beiseitegelegt, nicht "
              "gelöscht, und LiMail holt deine E-Mails wieder vom Server. Nur was allein auf dem alten Computer lag – "
              "Entwürfe, Regeln, Einstellungen – fehlt dann.")
        status = Adw.StatusPage(title=_("Mail-Datenbank lässt sich nicht öffnen"), description=text,
                                icon_name="dialog-password-symbolic")
        window = self._bare_window(status, 560, 700)

        def started():
            window.close()
            self.activate()
            self.window.restore_drafts()

        def enter_key(_button):
            dialog = Adw.AlertDialog(heading=_("Schlüssel vom alten Computer"),
                                     body=_("Öffne auf dem alten Computer „Passwörter und Verschlüsselung“ (Seahorse), dort "
                                            "„Anmeldung“ › „LiMail – Schlüssel der Mail-Datenbank“. Zeige das Passwort, "
                                            "kopiere es und füge es hier ein. LiMail prüft es an der Datenbank, bevor es "
                                            "den Schlüssel speichert."))
            entry = Adw.PasswordEntryRow(title=_("Schlüssel"))
            group = Adw.PreferencesGroup()
            group.add(entry)
            dialog.set_extra_child(group)
            dialog.add_response("cancel", _("Abbrechen"))
            dialog.add_response("go", _("Übernehmen"))
            dialog.set_response_appearance("go", Adw.ResponseAppearance.SUGGESTED)
            dialog.set_default_response("go")
            dialog.set_close_response("cancel")

            def answered(_d, response):
                if response != "go":
                    return
                from .store import key_opens
                key = key_opens(entry.get_text())
                if key is None:
                    wrong = Adw.AlertDialog(heading=_("Dieser Schlüssel passt nicht"),
                                            body=_("Mit diesem Schlüssel lässt sich die Mail-Datenbank nicht öffnen. "
                                                   "Gespeichert wurde nichts."))
                    wrong.add_response("ok", _("OK"))
                    wrong.present(window)
                    return
                self.vault.set_database_key(key)
                try:
                    self._ensure()
                except Exception as error:
                    window.close()
                    self._fatal(str(error))
                    return
                started()
            dialog.connect("response", answered)
            dialog.present(window)

        def start_over(_button):
            dialog = Adw.AlertDialog(heading=_("Neu beginnen?"),
                                     body=_("Die alte Datenbank bleibt als „{name}“ im Ordner liegen. LiMail beginnt leer und "
                                            "holt die E-Mails neu vom Server.").format(name="mails.db.enc.unlesbar-…"))
            dialog.add_response("cancel", _("Abbrechen"))
            dialog.add_response("go", _("Neu beginnen"))
            dialog.set_response_appearance("go", Adw.ResponseAppearance.DESTRUCTIVE)
            dialog.set_default_response("cancel")
            dialog.set_close_response("cancel")

            def answered(_d, response):
                if response != "go":
                    return
                from .store import set_aside
                set_aside()
                try:
                    self._ensure()
                except Exception as error:
                    window.close()
                    self._fatal(str(error))
                    return
                started()
            dialog.connect("response", answered)
            dialog.present(window)

        buttons = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, halign=Gtk.Align.CENTER)
        key = Gtk.Button(label=_("Schlüssel eingeben …"), css_classes=["pill", "suggested-action"])
        key.connect("clicked", enter_key)
        row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12, homogeneous=True)
        folder = Gtk.Button(label=_("Ordner zeigen"), css_classes=["pill"])
        folder.connect("clicked", lambda _b: Gtk.FileLauncher.new(Gio.File.new_for_path(str(data_dir()))).launch(window, None, None, None))
        fresh = Gtk.Button(label=_("Neu beginnen"), css_classes=["pill", "destructive-action"])
        fresh.connect("clicked", start_over)
        row.append(folder)
        row.append(fresh)
        buttons.append(key)
        buttons.append(row)
        status.set_child(buttons)
        self.locked_window = window
        window.present()

    def do_activate(self):
        if self.window is None:
            load_css()
            from .window import MailWindow
            self.window = MailWindow(self, self.model)
            self.push = Push(self)
            self.model.listen(lambda what: what in ("sidebar", "mails") and self.push.update())
            self.model.listen(lambda what: what in ("sidebar", "mails", "settings") and self.update_dock())
            GLib.idle_add(lambda: self.update_dock() and False)
            if not self.model.accounts():
                if self.model.store.setting("rundgang_gesehen") != "1":
                    # Rundgang (card 10a5a8ba): four short pages on the very first start, then Add Account.
                    from .help import Tour

                    def done():
                        self.model.store.set_setting("rundgang_gesehen", "1")
                        GLib.idle_add(lambda: self.window.show_setup() and False)
                    GLib.idle_add(lambda: Tour(done).present(self.window) and False)
                else:
                    GLib.idle_add(lambda: self.window.show_setup() and False)
            else:
                self.model.refresh()
                self.push.update()
        self.window.present()

    def update_dock(self):
        """Karte 4b9e04a4: the dock shows the unread mails in the inboxes, and notifications of read mails go."""
        if self.model is None or not self.get_application_id() == APP_ID:
            return
        from .dock import Dock
        if not hasattr(self, "dock"):
            self.dock = Dock(self, APP_ID + ".desktop")
        try:
            notes = self._notes()
            for note_id in notes.leftovers(self.model.inboxes()) + notes.read_ones():
                self.withdraw_notification(note_id)
            self.dock.count(sum(self.model.store.unread(a, b) for a, b in self.model.inboxes()))
        except Exception:
            pass   # a locked or closing database: the next change tries again

    def do_shutdown(self):
        if self.push:
            self.push.stop()
        if self.store is not None:
            try:
                self.store.close()
            except Exception:
                pass
        Adw.Application.do_shutdown(self)

    def compose_from_args(self, args, cwd):
        def value(name):
            return args[args.index(name) + 1] if name in args and args.index(name) + 1 < len(args) else ""
        d = self.model.new_draft(to=value("--an"), cc=value("--kopie"), subject=value("--betreff"), text=value("--text"))
        if d is None:
            return
        for i, a in enumerate(args):
            if a == "--anhang" and i + 1 < len(args):
                path = Path(args[i + 1])
                path = path if path.is_absolute() else Path(cwd) / path
                try:
                    import mimetypes
                    d = self.model.attach(d, path.name, mimetypes.guess_type(path.name)[0] or "application/octet-stream", path.read_bytes())
                except OSError:
                    pass
        self.window.open_compose(d)

    def open_message(self, message_id):
        self._ensure()
        self.activate()
        mail = self.model.store.by_message_id(message_id)
        if mail is not None:
            self.window.sidebar.select_key(f"box:{mail.account}:{mail.mailbox}")
            self.window.reader.show(mail, force=True)

    def notify_new(self, mails):
        """Mitteilungen: sender and subject (and the first words), like Apple; a click opens the mail."""
        if not mails:
            return
        if len(mails) > 3:
            n = Gio.Notification.new(_("{n} neue E-Mails", n=len(mails)))
            n.set_body(", ".join(dict.fromkeys(m.header.sender or m.header.sender_address for m in mails)))
            self.send_notification("neu", n)
            self._remember("neu", mails)
            return
        for m in mails:
            n = Gio.Notification.new(m.header.sender or m.header.sender_address)
            n.set_body((m.header.subject or _("Kein Betreff")) + ("\n" + m.preview[:120] if m.preview else ""))
            if m.header.message_id:
                n.set_default_action("app.open-message(" + GLib.Variant("s", m.header.message_id).print_(True) + ")")
            self.send_notification(f"mail-{m.account}-{m.header.uid}", n)
            self._remember(f"mail-{m.account}-{m.header.uid}", [m])

    def _notes(self):
        if not hasattr(self, "notes"):
            from .dock import Notes
            self.notes = Notes(self.model.store)
        return self.notes

    def _remember(self, note_id, mails):
        if self.model is not None and self.get_application_id() == APP_ID:
            self._notes().add(note_id, mails)


def demo():
    """Invented accounts and mails on the in-app test server – for trying LiMail and for pictures."""
    sys.path.insert(0, str(HERE.parent / "tests"))
    from demo_data import start_demo
    return start_demo()


def main():
    if os.environ.get("LIMAIL_DEMO") == "1":
        store, backend, vault = demo()
        return Application(store, backend, vault, application_id=APP_ID + ".Demo").run(sys.argv)
    return Application().run(sys.argv)
