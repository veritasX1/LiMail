"""Add Account like Apple (card 12148c83): name, address, password – LiMail finds the servers itself (built-in providers,
then only the user's own domain). Only if nothing is found does it ask for the servers. A certificate it cannot check
is shown honestly (who, issued by, until when, fingerprint) and trusted only after "Fortfahren"."""

import threading

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, GLib, Gtk

from . import backend as backend_module
from .i18n import _


class SetupDialog(Adw.Dialog):
    def __init__(self, window, model):
        super().__init__(title=_("Account hinzufügen"), content_width=440)
        self.window, self.model = window, model
        self.trusted = {}
        self.manual = False

        page = Adw.PreferencesPage()
        intro = Adw.PreferencesGroup(description=_("LiMail sucht die Server selbst. Dein Passwort bleibt im Schlüsselbund dieses "
                                                   "Computers und geht nur an deinen Mailserver."))
        page.add(intro)
        group = Adw.PreferencesGroup()
        self.name = Adw.EntryRow(title=_("Name"))
        self.email = Adw.EntryRow(title=_("E-Mail-Adresse"))
        self.password = Adw.PasswordEntryRow(title=_("Passwort"))
        # Like Apple: how the account is called in the sidebar; empty = the provider, else the address (card 52d5c104).
        self.description = Adw.EntryRow(title=_("Beschreibung"))
        for row in (self.name, self.email, self.password, self.description):
            group.add(row)
            row.connect("entry-activated", lambda *_a: self.go())
        page.add(group)
        # Anmelden mit Google-/Microsoft-Konto (card a6a0b680): offered for their addresses when LiMail has a registration.
        self.oauth_group = Adw.PreferencesGroup(visible=False)
        self.oauth_button = Adw.ButtonRow(title="", start_icon_name="web-browser-symbolic")
        self.oauth_button.connect("activated", lambda *_a: self.sign_in())
        self.oauth_group.add(self.oauth_button)
        page.add(self.oauth_group)
        self.email.connect("changed", lambda *_a: self.offer_oauth())
        self.servers = Adw.PreferencesGroup(title=_("Server"), description=_("Zum Beispiel imap.beispiel.de oder imap.beispiel.de:993"),
                                            visible=False)
        self.incoming = Adw.EntryRow(title=_("Eingangsserver (IMAP)"))
        self.outgoing = Adw.EntryRow(title=_("Ausgangsserver (SMTP)"))
        self.username = Adw.EntryRow(title=_("Benutzername (falls nicht die Adresse)"))
        for row in (self.incoming, self.outgoing, self.username):
            self.servers.add(row)
        page.add(self.servers)
        self.status = Gtk.Label(wrap=True, xalign=0, css_classes=["limail-problem"], visible=False, margin_start=12, margin_end=12)
        status_group = Adw.PreferencesGroup()
        status_group.add(self.status)
        page.add(status_group)

        header = Adw.HeaderBar(show_end_title_buttons=False, show_start_title_buttons=False)
        cancel = Gtk.Button(label=_("Abbrechen"))
        cancel.connect("clicked", lambda *_a: self.close())
        header.pack_start(cancel)
        self.go_button = Gtk.Button(label=_("Weiter"), css_classes=["suggested-action"])
        self.go_button.connect("clicked", lambda *_a: self.go())
        header.pack_end(self.go_button)
        self.spinner = Gtk.Spinner()
        header.pack_end(self.spinner)
        view = Adw.ToolbarView(content=page)
        view.add_top_bar(header)
        self.set_child(view)
        GLib.idle_add(lambda: self.name.grab_focus() and False)

    def offer_oauth(self):
        from .mail import oauth
        provider = oauth.provider_for(self.email.get_text().strip())
        self.oauth_provider = provider if provider and oauth.available(provider) else None
        self.oauth_group.set_visible(self.oauth_provider is not None)
        if self.oauth_provider:
            self.oauth_button.set_title(_("Mit {name} anmelden", name=oauth.PROVIDERS[provider]["name"]))
            self.password.set_title(_("Passwort (oder unten im Browser anmelden)"))

    def sign_in(self):
        """The sign-in happens in the user's browser; LiMail only waits for the answer at 127.0.0.1."""
        from .mail import oauth
        provider, email = self.oauth_provider, self.email.get_text().strip()
        try:
            flow = oauth.Flow(provider, email)
        except oauth.OAuthError as error:
            self.say(str(error))
            return
        self.flow = flow
        Gtk.UriLauncher.new(flow.url()).launch(self.window, None, None)
        self.status.remove_css_class("limail-problem")
        self.say(_("Bitte im Browser bei {name} anmelden …", name=oauth.PROVIDERS[provider]["name"]))
        self.busy(True)
        name = self.name.get_text()

        def work():
            try:
                tokens = flow.wait(cancelled=lambda: getattr(self, "flow", None) is not flow)
                result = self.model.backend.add_oauth_account(provider, name, email, tokens)
            except oauth.OAuthError as error:
                result = backend_module.Problem(str(error))
            except Exception as error:
                result = backend_module.Problem(str(error) or _("Unbekannter Fehler"))
            GLib.idle_add(lambda: self.done(result) and False)
        threading.Thread(target=work, daemon=True).start()

    def close(self, *args):
        self.flow = None   # a browser sign-in still waiting is given up
        return Adw.Dialog.close(self, *args)

    def say(self, text):
        self.status.set_label(text or "")
        self.status.set_visible(bool(text))

    def busy(self, on):
        self.spinner.set_spinning(on)
        self.go_button.set_sensitive(not on)

    def go(self):
        email = self.email.get_text().strip()
        if "@" not in email:
            self.say(_("Bitte gib deine E-Mail-Adresse ein."))
            return
        if not self.password.get_text():
            self.say(_("Bitte gib dein Passwort ein."))
            return
        manual = None
        if self.manual:
            if not self.incoming.get_text().strip() or not self.outgoing.get_text().strip():
                self.say(_("Bitte gib beide Server ein."))
                return
            manual = (self.incoming.get_text(), self.outgoing.get_text(), self.username.get_text().strip() or None)
        self.say(_("Server werden gesucht und geprüft …"))
        self.status.remove_css_class("limail-problem")
        self.busy(True)
        name, password, trusted = self.name.get_text(), self.password.get_text(), dict(self.trusted)

        def work():
            try:
                result = self.model.backend.add_account(name, email, password, manual, trusted)
            except Exception as error:
                result = backend_module.Problem(str(error) or _("Unbekannter Fehler"))
            GLib.idle_add(lambda: self.done(result) and False)
        threading.Thread(target=work, daemon=True).start()

    def done(self, result):
        self.busy(False)
        self.status.add_css_class("limail-problem")
        if isinstance(result, backend_module.Added):
            if self.description.get_text().strip():
                self.model.store.set_description(result.account, self.description.get_text())
            self.close()
            self.model.changed("sidebar")
            self.model.refresh()
        elif isinstance(result, backend_module.NeedsServers):
            self.manual = True
            self.servers.set_visible(True)
            self.say(_("Die Server wurden nicht gefunden. Bitte gib sie ein."))
            self.incoming.grab_focus()
        elif isinstance(result, backend_module.Untrusted):
            self.ask_trust(result.server)
        else:
            self.say(result.message)

    def ask_trust(self, server):
        until = server.valid_until.strftime("%d.%m.%Y") if server.valid_until else "?"
        body = "\n".join([
            _("LiMail kann die Identität von „{host}“ nicht überprüfen.", host=server.host), "",
            _("Ausgestellt für: {value}", value=server.subject or "?"),
            _("Ausgestellt von: {value}", value=(server.issuer or "?") + (" " + _("(selbst ausgestellt)") if server.self_signed else "")),
            _("Gültig bis: {value}", value=until),
            _("Fingerabdruck (SHA-256):"), server.fingerprint, "",
            _("Fahre nur fort, wenn du diesen Server kennst – zum Beispiel deinen eigenen. LiMail vertraut dann genau diesem "
              "Zertifikat und fragt erneut, falls es sich ändert."),
        ])
        dialog = Adw.AlertDialog(heading=_("Identität des Servers kann nicht überprüft werden"), body=body)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("trust", _("Fortfahren"))
        dialog.set_response_appearance("trust", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.set_default_response("cancel")

        def answered(_d, response):
            if response == "trust":
                self.trusted[server.host] = server.fingerprint
                self.go()
            else:
                self.say(_("Nicht verbunden – dem Zertifikat wurde nicht vertraut."))
        dialog.connect("response", answered)
        dialog.present(self.window)
