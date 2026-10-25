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
from .store import MailStore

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
            from .vault import KeyringVault
            self.vault = KeyringVault()
            self.store = MailStore(self.vault.database_key())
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

    def _fatal(self, text):
        load_css()
        window = Adw.ApplicationWindow(application=self, title="LiMail", default_width=520, default_height=240)
        status = Adw.StatusPage(title=_("LiMail kann nicht starten"), description=text, icon_name="dialog-warning-symbolic")
        window.set_content(status)
        window.present()

    def do_activate(self):
        if self.window is None:
            load_css()
            from .window import MailWindow
            self.window = MailWindow(self, self.model)
            self.push = Push(self)
            self.model.listen(lambda what: what in ("sidebar", "mails") and self.push.update())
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
            return
        for m in mails:
            n = Gio.Notification.new(m.header.sender or m.header.sender_address)
            n.set_body((m.header.subject or _("Kein Betreff")) + ("\n" + m.preview[:120] if m.preview else ""))
            if m.header.message_id:
                n.set_default_action("app.open-message(" + GLib.Variant("s", m.header.message_id).print_(True) + ")")
            self.send_notification(f"mail-{m.account}-{m.header.uid}", n)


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
