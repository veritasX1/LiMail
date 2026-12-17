"""Einstellungen (card 1d817f45) like Mail's settings on the Mac, grouped: Allgemein, Accounts, Anzeigen, Verfassen,
Spam, Regeln, Datenschutz – the same keys as on the phone. And the editor for Regeln and Intelligente Postfächer (card b5eaee95)."""

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gio, GLib, Gtk

from . import i18n, rules, spam, theme
from .i18n import _, ngettext
from .mail import category as categories
from .mail.client import ARCHIVE, DRAFTS, JUNK, SENT, TRASH
from .model import role_title


def spelling_modes():
    from .spelling import MODES
    return MODES


def _combo(title, labels, selected, on_change, subtitle=None):
    row = Adw.ComboRow(title=title, model=Gtk.StringList.new(labels), selected=max(0, selected))
    if subtitle:
        row.set_subtitle(subtitle)
    row.connect("notify::selected", lambda r, _p: on_change(r.get_selected()))
    return row


def _radios(group, labels, selected, on_change):
    """Apple's radio buttons („Wenn Spam eintrifft:“) – one row each, the whole text visible at any width."""
    first = None
    for i, label in enumerate(labels):
        check = Gtk.CheckButton(active=i == selected, valign=Gtk.Align.CENTER)
        if first is None:
            first = check
        else:
            check.set_group(first)
        check.connect("toggled", lambda c, i=i: c.get_active() and on_change(i))
        row = Adw.ActionRow(title=label, activatable_widget=check, title_lines=0)
        row.add_prefix(check)
        group.add(row)


def _switch(title, active, on_change, subtitle=None):
    row = Adw.SwitchRow(title=title, active=active)
    if subtitle:
        row.set_subtitle(subtitle)
    row.connect("notify::active", lambda r, _p: on_change(r.get_active()))
    return row


class Preferences(Adw.Dialog):
    """Like Mail's settings on macOS 15 (card dd83f7ad, LI-GESTALTUNG): the tabs at the top, symbol above word, the
    window's title is the chosen tab – not libadwaita's bar at the bottom. The rows stay libadwaita groups."""

    def __init__(self, window, model):
        super().__init__(title=_("Einstellungen"), content_width=720, content_height=640)
        self.window, self.model = window, model
        self.stack = Adw.ViewStack(vhomogeneous=False)
        for name, page in (("allgemein", self.general()), ("accounts", self.accounts_page()), ("spam", self.spam_page()), ("anzeigen", self.display()),
                           ("verfassen", self.writing()), ("regeln", self.rules_page()), ("datenschutz", self.privacy()),
                           ("sicherheit", self.security())):
            page.set_name(name)
            self.stack.add_titled_with_icon(page, name, page.get_title(), page.get_icon_name())
        self.heading = Adw.WindowTitle(title=self.stack.get_page(self.stack.get_visible_child()).get_title())
        self.stack.connect("notify::visible-child", lambda *_a: self._titled())
        header = Adw.HeaderBar(title_widget=self.heading)
        tabs = Adw.ViewSwitcher(stack=self.stack, policy=Adw.ViewSwitcherPolicy.NARROW, halign=Gtk.Align.START)
        tabs.add_css_class("limail-prefs-tabs")   # compact from the left, the chosen one blue – like the Mac
        bar = Gtk.Box(css_classes=["limail-prefs-tabbar"])
        bar.append(tabs)
        self.toasts = Adw.ToastOverlay(child=self.stack)
        view = Adw.ToolbarView(content=self.toasts)
        view.add_top_bar(header)
        view.add_top_bar(bar)
        view.set_top_bar_style(Adw.ToolbarStyle.RAISED)
        self.set_child(view)
        self._titled()

    def _titled(self):
        page = self.stack.get_page(self.stack.get_visible_child())
        self.heading.set_title(page.get_title())
        self.set_title(page.get_title())

    def add_toast(self, toast):
        self.toasts.add_toast(toast)

    def get_visible_page_name(self):
        return self.stack.get_visible_child_name()

    def set_visible_page_name(self, name):
        self.stack.set_visible_child_name(name)

    # ---------- Allgemein ----------

    def general(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Allgemein"), icon_name="preferences-system-symbolic")
        group = Adw.PreferencesGroup()
        minutes = (0, 15, 30, 60)
        group.add(_combo(_("Neue E-Mails abrufen"), [_("Manuell"), _("Alle 15 Minuten"), _("Alle 30 Minuten"), _("Stündlich")],
                         minutes.index(m.fetch_minutes()) if m.fetch_minutes() in minutes else 1,
                         lambda i: (m.store.set_setting("abruf_minuten", minutes[i]), self.window.plan_fetch()),
                         _("Solange LiMail geöffnet ist. Neue E-Mails im Eingang kommen zusätzlich sofort (IMAP IDLE).")))
        accounts = m.enabled_accounts()
        if len(accounts) > 1:
            chosen = m.store.setting("standard_konto")
            group.add(_combo(_("Standard-Account"), [a.label for a in accounts],
                             next((i for i, a in enumerate(accounts) if str(a.id) == chosen), 0),
                             lambda i: m.store.set_setting("standard_konto", accounts[i].id)))
        page.add(group)
        notify = Adw.PreferencesGroup(title=_("Mitteilungen"))
        notify.add(_switch(_("Mitteilungen bei neuen E-Mails"), m.store.setting("mitteilungen") != "0",
                           lambda on: m.set_bool("mitteilungen", on)))
        notify.add(_switch(_("Nur von VIPs"), m.store.setting("mitteilungen_vip") == "1", lambda on: m.set_bool("mitteilungen_vip", on)))
        page.add(notify)
        # Mac „Allgemein“ (card f9219d89, Handbuch cpmlprefgen)
        more = Adw.PreferencesGroup()
        more.add(_switch(_("Stumm geschaltete E-Mails archivieren oder löschen"), m.store.setting("stumm_wegraeumen") == "1",
                         lambda on: m.set_bool("stumm_wegraeumen", on),
                         _("Neue E-Mails stumm geschalteter Konversationen gehen ins Archiv, ohne Archiv in den Papierkorb.")))
        folder = Adw.ActionRow(title=_("Downloads-Ordner"), subtitle=m.downloads_folder(), subtitle_lines=1)
        pick = Gtk.Button(label=_("Auswählen …"), valign=Gtk.Align.CENTER, css_classes=["flat"])
        pick.connect("clicked", lambda *_a: self.pick_downloads(folder))
        folder.add_suffix(pick)
        more.add(folder)
        page.add(more)
        search = Adw.PreferencesGroup(title=_("Beim Durchsuchen aller Postfächer folgende Postfächer auch berücksichtigen"))
        search.add(_switch(_("Papierkorb"), m.store.setting("suche_papierkorb") == "1", lambda on: m.set_bool("suche_papierkorb", on)))
        search.add(_switch(_("Spam"), m.store.setting("suche_spam") == "1", lambda on: m.set_bool("suche_spam", on)))
        page.add(search)
        language = Adw.PreferencesGroup(title=_("Sprache"))
        codes = [None] + list(i18n.LANGUAGES)
        current = None
        try:
            import json
            from pathlib import Path
            import os
            config = Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "limail" / "einstellungen.json"
            current = json.loads(config.read_text()).get("sprache")
        except (OSError, ValueError):
            current = None
        language.add(_combo(_("Sprache"), [_("Wie das System")] + list(i18n.LANGUAGES.values()),
                            codes.index(current) if current in codes else 0, lambda i: i18n.set_language(codes[i]),
                            _("Gilt nach einem Neustart von LiMail.")))
        page.add(language)
        return page

    def pick_downloads(self, row):
        dialog = Gtk.FileDialog(title=_("Downloads-Ordner"), initial_folder=Gio.File.new_for_path(self.model.downloads_folder()))

        def done(d, result):
            try:
                chosen = d.select_folder_finish(result)
            except GLib.Error:
                return
            if chosen and chosen.get_path():
                self.model.store.set_setting("downloads_ordner", chosen.get_path())
                row.set_subtitle(chosen.get_path())
        dialog.select_folder(self.window, None, done)

    # ---------- Accounts ----------

    def accounts_page(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Accounts"), icon_name="avatar-default-symbolic")
        group = Adw.PreferencesGroup(title=_("Accounts"))
        add = Gtk.Button(label=_("Account hinzufügen …"), css_classes=["flat"])
        add.connect("clicked", lambda *_a: (self.close(), self.window.show_setup()))
        group.set_header_suffix(add)
        for a in m.accounts():
            row = Adw.ExpanderRow(title=a.label, subtitle=a.email)
            row.add_row(_switch(_("Account aktiv"), a.enabled, lambda on, a=a: (m.store.set_enabled(a.id, on), m.changed("sidebar"))))
            # Apple: „Gelöschte E-Mails bewegen in: Papierkorb / Archiv“ (Michelle 07.10., card 8d6cb793).
            row.add_row(_switch(_("Archivieren statt löschen"), m.discards_to_archive(a.id), lambda on, a=a: m.set_discards_to_archive(a.id, on)))
            # Apple's „Beschreibung“ (card 52d5c104): how the account is called in the sidebar – not the sender's name.
            description = Adw.EntryRow(title=_("Beschreibung"), text=a.description or "", show_apply_button=True)
            description.connect("apply", lambda r, a=a: (m.store.set_description(a.id, r.get_text()), m.changed("sidebar")))
            row.add_row(description)
            name = Adw.EntryRow(title=_("Name (erscheint als Absender)"), text=a.name, show_apply_button=True)
            name.connect("apply", lambda r, a=a: (m.store.update_account(a.id, name=r.get_text().strip() or a.name), m.changed("sidebar")))
            row.add_row(name)
            password = Adw.PasswordEntryRow(title=_("Neues Passwort"), show_apply_button=True)
            password.connect("apply", lambda r, a=a: (self.window.app.vault.set_password(a.id, r.get_text()), r.set_text(""),
                                                       self.add_toast(Adw.Toast(title=_("Passwort gesichert.")))))
            row.add_row(password)
            signature = Adw.EntryRow(title=_("Signatur"), text=m.signature(a.id).replace("\n", " ⏎ "), show_apply_button=True)
            signature.connect("apply", lambda r, a=a: m.set_signature(a.id, r.get_text().replace(" ⏎ ", "\n")))
            row.add_row(signature)
            self._mailbox_behaviour(row, a)
            servers = Adw.ActionRow(title=_("Server"), subtitle=f"IMAP {a.imap.host}:{a.imap.port} · SMTP {a.smtp.host}:{a.smtp.port}"
                                    + (" · " + _("eigenes Zertifikat") if a.imap.pin else ""))
            row.add_row(servers)
            remove = Adw.ButtonRow(title=_("Von diesem Computer entfernen"), css_classes=["destructive-action"])
            remove.connect("activated", lambda _r, a=a: self.ask_remove(a))
            row.add_row(remove)
            group.add(row)
        if not m.accounts():
            group.add(Adw.ActionRow(title=_("Noch kein Account eingerichtet.")))
        page.add(group)
        return page

    def ask_remove(self, account):
        dialog = Adw.AlertDialog(heading=_("„{name}“ entfernen?", name=account.label),
                                 body=_("Die E-Mails bleiben auf dem Server. Auf diesem Computer werden die gespeicherten E-Mails und "
                                        "das Passwort gelöscht."))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("remove", _("Entfernen"))
        dialog.set_response_appearance("remove", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.connect("response", lambda _d, r: r == "remove" and (self.model.remove_account(account), self.close()))
        dialog.present(self)

    def _mailbox_behaviour(self, row, account):
        """Apples „Postfach-Verhalten“ (card f9219d89): welches Postfach Entwürfe, Gesendetes, Spam, Gelöschtes und Archiviertes
        aufnimmt, und wann Spam und Gelöschtes endgültig weggehen. „Automatisch“ ist das vom Server erkannte Postfach."""
        m = self.model
        boxes = [b for b in m.store.mailboxes(account.id) if not b.virtual]
        if not boxes:
            return
        days = [_("Nie"), _("Nach einem Tag"), _("Nach einer Woche"), _("Nach einem Monat")]
        for role in (DRAFTS, SENT, JUNK, TRASH, ARCHIVE):
            # Papierkorb und Spam nie auf Eingang, Entwürfe, Gesendet oder Archiv – „endgültig löschen“ leerte sie sonst
            # (Michelle 25.10., card 06ad5f68).
            names = [b.name for b in boxes if role not in (JUNK, TRASH) or b.role not in m.NIE_LEEREN]
            choice = m.role_box_choice(account.id, role)
            labels = [_("Automatisch")] + names + ([_("Keine")] if role == TRASH else [])
            selected = 0 if choice is None else len(labels) - 1 if choice == "-" else (names.index(choice) + 1 if choice in names else 0)

            def picked(i, role=role, labels=labels, names=names):
                m.set_role_box(account.id, role, None if i == 0 else "-" if role == TRASH and i == len(labels) - 1 else names[i - 1])
            row.add_row(_combo(_("Postfach „{name}“", name=role_title(role)), labels, selected, picked))
            if role in (JUNK, TRASH):
                current = m.ZEITEN.index(m.delete_after_days(account.id, role)) if m.delete_after_days(account.id, role) in m.ZEITEN else 0
                row.add_row(_combo(_("Spam löschen") if role == JUNK else _("E-Mails endgültig löschen"), days, current,
                                   lambda i, role=role: m.set_delete_after_days(account.id, role, m.ZEITEN[i])))

    # ---------- Spam (card f9219d89) ----------

    def spam_page(self):
        """Like Mail › Einstellungen › Spam on the Mac (macOS 27): „Verhalten“ and „Blockiert“."""
        m = self.model
        page = Adw.PreferencesPage(title=_("Spam"), icon_name="limail-junk-symbolic")
        behaviour = Adw.PreferencesGroup(title=_("Verhalten"))
        behaviour.add(_switch(_("Filter für Spam aktivieren"), m.spam_setting(spam.FILTER), lambda on: m.set_spam_setting(spam.FILTER, on),
                              _("Filtert dein Mailanbieter selbst, kann Spam auch ohne diesen Filter im Postfach „Spam“ landen.")))
        page.add(behaviour)
        arrives = Adw.PreferencesGroup(title=_("Wenn Spam eintrifft"))
        _radios(arrives, [_("Als Spam markieren, aber im Posteingang belassen"), _("In das Postfach für Spam bewegen")],
                0 if spam.aktion(m.store) == spam.MARKIEREN else 1,
                lambda i: m.set_spam_setting(spam.AKTION, spam.MARKIEREN if i == 0 else spam.BEWEGEN))
        page.add(arrives)
        more = Adw.PreferencesGroup()
        more.add(_switch(_("Mail-Header für Spam in E-Mails vertrauen"), m.spam_setting(spam.KOPF_VERTRAUEN),
                              lambda on: m.set_spam_setting(spam.KOPF_VERTRAUEN, on),
                              _("Nutzt, was dein Mailserver schon in die E-Mail geschrieben hat.")))
        more.add(_switch(_("Spam vor dem Anwenden meiner Regeln herausfiltern"), m.spam_setting(spam.VOR_REGELN),
                              lambda on: m.set_spam_setting(spam.VOR_REGELN, on)))
        more.add(Adw.ActionRow(title=_("Auf folgende E-Mails wird der Filter für Spam nicht angewendet"), title_lines=0,
                                    subtitle=_("Von VIPs, von Absendern, an die du schon einmal geschrieben hast, und an deinen "
                                               "vollständigen Namen adressierte.")))
        reset = Adw.ButtonRow(title=_("Zurücksetzen …"))
        reset.connect("activated", lambda *_a: self.ask_spam_reset())
        more.add(reset)
        page.add(more)
        blocked = Adw.PreferencesGroup(title=_("Blockiert"))
        blocked.add(_switch(_("Filter für blockierte E-Mail aktivieren"), m.spam_setting(spam.BLOCKIERT_FILTER),
                            lambda on: m.set_spam_setting(spam.BLOCKIERT_FILTER, on)))
        page.add(blocked)
        blocked_arrives = Adw.PreferencesGroup(title=_("Wenn E-Mail von blockierten Absendern eintrifft"))
        _radios(blocked_arrives, [_("Als „Blockiert“ markieren, aber im Posteingang belassen"), _("In den Papierkorb bewegen")],
                0 if spam.blockiert_aktion(m.store) == spam.MARKIEREN else 1,
                lambda i: m.set_spam_setting(spam.BLOCKIERT_AKTION, spam.MARKIEREN if i == 0 else spam.PAPIERKORB))
        page.add(blocked_arrives)
        senders = Adw.PreferencesGroup(title=_("Blockierte Absender"))
        for address in sorted(m.store.blocked()):
            row = Adw.ActionRow(title=address)
            button = Gtk.Button(label=_("Freigeben"), valign=Gtk.Align.CENTER, css_classes=["flat"])
            button.connect("clicked", lambda _b, a=address, row=row: (m.store.set_blocked(a, False), senders.remove(row), m.changed("mails")))
            row.add_suffix(button)
            senders.add(row)
        if not m.store.blocked():
            senders.add(Adw.ActionRow(title=_("Niemand blockiert")))
        page.add(senders)
        return page

    def ask_spam_reset(self):
        dialog = Adw.AlertDialog(heading=_("Filter für Spam zurücksetzen?"),
                                 body=_("Alles, was LiMail mit „Spam“ und „Kein Spam“ über Absender gelernt hat, wird gelöscht."))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("reset", _("Zurücksetzen"))
        dialog.set_response_appearance("reset", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.connect("response", lambda _d, r: r == "reset" and (self.model.spam_reset(),
                                                                      self.add_toast(Adw.Toast(title=_("Filter für Spam zurückgesetzt.")))))
        dialog.present(self)

    # ---------- Anzeigen ----------

    def display(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Anzeigen"), icon_name="view-list-symbolic")
        group = Adw.PreferencesGroup(title=_("Nachrichtenliste"))
        group.add(_combo(_("Vorschau"), [_("Keine"), _("1 Zeile"), _("2 Zeilen"), _("3 Zeilen"), _("4 Zeilen"), _("5 Zeilen")],
                         m.preview_lines(), lambda i: (m.store.set_setting("vorschau_zeilen", i), m.changed("mails"))))
        group.add(_switch(_("Nach Konversation ordnen"), m.by_conversation(), lambda on: (m.set_bool("konversationen", on), m.changed("mails"))))
        # Apple's conversation settings (card e12171df), the same keys as on the phone.
        group.add(_switch(_("Gelesene E-Mails reduzieren"), m.collapse_read(), lambda on: (m.set_bool("gelesene_reduzieren", on), m.changed("mails"))))
        group.add(_switch(_("Neueste E-Mail oben"), m.newest_on_top(), lambda on: (m.set_bool("neueste_oben", on), m.changed("mails"))))
        page.add(group)
        # Mac „Darstellung“ (card f9219d89, Handbuch cpmlprefview)
        reading = Adw.PreferencesGroup(title=_("Lesen"))
        behaviours = ("standard", "alle", "nie")
        current = m.store.setting("gelesen_verhalten")
        reading.add(_combo(_("Verhalten beim Markieren als gelesen"), [_("Standard"), _("Alle Nachrichten"), _("Nie")],
                           behaviours.index(current) if current in behaviours else 0,
                           lambda i: m.store.set_setting("gelesen_verhalten", behaviours[i]),
                           _("Standard: die geöffnete E-Mail. Alle: ihre ganze Konversation.")))
        reading.add(_switch(_("Zugehörige E-Mails einbeziehen"), m.store.setting("zugehoerige") != "0",
                            lambda on: (m.set_bool("zugehoerige", on), m.changed("mails")),
                            _("Eine Konversation zeigt auch Antworten aus anderen Postfächern, etwa „Gesendet“.")))
        reading.add(_switch(_("Dunkle Hintergründe für E-Mails verwenden"), m.store.setting("dunkle_mails") != "0",
                            lambda on: (m.set_bool("dunkle_mails", on), m.changed("mails")),
                            _("Nur im dunklen Erscheinungsbild.")))
        page.add(reading)
        cats = Adw.PreferencesGroup(title=_("Posteingang mit Kategorien"),
                                    description=_("Wichtiges, Transaktionen, Neuigkeiten, Werbung – nach festen Regeln auf diesem Computer, "
                                                  "ohne KI und ohne dass etwas das Gerät verlässt."))
        cats.add(_switch(_("Kategorien"), m.categories_on(), lambda on: m.set_categories_on(on)))
        cats.add(_switch(_("Außerhalb von „Wichtiges“ nach Absender gruppieren"), m.group_by_sender(),
                         lambda on: (m.set_bool("nach_absender", on), m.changed("mails"))))
        page.add(cats)
        smart = Adw.PreferencesGroup(title=_("Schlau ohne KI"))
        smart.add(_switch(_("Nachfassen"), m.store.setting("nachfassen") != "0", lambda on: (m.set_bool("nachfassen", on), m.changed("mails")),
                          _("Eigene Fragen ohne Antwort kommen nach drei Tagen oben im Eingang wieder.")))
        smart.add(_switch(_("Wichtige E-Mails hervorheben"), m.store.setting("wichtig_oben") != "0",
                          lambda on: (m.set_bool("wichtig_oben", on), m.changed("mails")),
                          _("VIPs, Fristen und Termine, Fragen an dich mit Namen.")))
        page.add(smart)
        favorites = Adw.PreferencesGroup(title=_("Favoriten in der Seitenleiste"))
        items = m.favorites()
        for index, (f, on) in enumerate(items):
            def toggled(active, f=f):
                current = [(x, (active if x == f else o)) for x, o in m.favorites()]
                m.set_favorites(current)
            favorites.add(_switch(m.favorite_title(f), on, toggled))
        page.add(favorites)
        return page

    # ---------- Verfassen ----------

    def writing(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Verfassen"), icon_name="document-edit-symbolic")
        group = Adw.PreferencesGroup(title=_("Senden"))
        seconds = (0, 10, 20, 30)
        group.add(_combo(_("Senden widerrufen"), [_("Aus"), _("10 Sekunden"), _("20 Sekunden"), _("30 Sekunden")],
                         seconds.index(m.undo_seconds()) if m.undo_seconds() in seconds else 1,
                         lambda i: m.store.set_setting("senden_widerrufen", seconds[i]),
                         _("So lange kannst du eine gesendete E-Mail mit Strg+Z zurückholen.")))
        modes = list(spelling_modes())
        current = m.store.setting("rechtschreibung")
        group.add(_combo(_("Rechtschreibung prüfen"), [_("Beim Eingeben"), _("Vor dem Senden"), _("Nie")],
                         modes.index(current) if current in modes else 0,
                         lambda i: m.store.set_setting("rechtschreibung", modes[i]),
                         _("Mit den Wörterbüchern dieses Computers – nichts verlässt ihn.")))   # card f9219d89
        group.add(_switch(_("Kennzeichnung An/Kopie"), m.store.setting("kennzeichnung_an_kopie") == "1",
                          lambda on: (m.store.set_setting("kennzeichnung_an_kopie", "1" if on else "0"), m.changed("mails")),
                          _("Zeigt in der Liste, ob du direkt angeschrieben bist oder in Kopie.")))
        marks = Adw.EntryRow(title=_("Adressen markieren (eigene Domains, z. B. firma.de)"), text=m.store.setting("adressen_markieren") or "",
                             show_apply_button=True)
        marks.connect("apply", lambda r: m.store.set_setting("adressen_markieren", r.get_text().strip()))
        group.add(marks)
        group.add(_switch(_("Zitatebene erhöhen"), m.store.setting("zitatebene", "1") != "0",
                          lambda on: m.store.set_setting("zitatebene", "1" if on else "0"),
                          _("Antworten zitieren die ursprüngliche E-Mail eingerückt.")))
        group.add(_switch(_("Immer Blindkopie an mich"), m.store.setting("blindkopie_an_mich") == "1",
                          lambda on: m.store.set_setting("blindkopie_an_mich", "1" if on else "0")))
        page.add(group)
        reading = Adw.PreferencesGroup(title=_("Nachrichten"))
        reading.add(_switch(_("Vor dem Löschen fragen"), m.ask_before_deleting(), lambda on: m.set_bool("vor_loeschen_fragen", on)))
        reading.add(_switch(_("Ton beim Senden"), m.send_sound(), lambda on: m.set_bool("ton_gesendet", on)))   # card 59d926f2
        page.add(reading)
        return page

    # ---------- Regeln ----------

    def rules_page(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Regeln"), icon_name="limail-filter-symbolic")
        group = Adw.PreferencesGroup(title=_("Regeln"), description=_("Regeln wirken auf neue E-Mails im Eingang, sobald sie ankommen – "
                                                                       "auf diesem Computer."))
        add = Gtk.Button(label=_("Regel hinzufügen …"), css_classes=["flat"])
        add.connect("clicked", lambda *_a: RuleEditor(self.window, m, None, smart=False, on_done=self.reload).present(self))
        group.set_header_suffix(add)
        for r in m.rules():
            row = Adw.ActionRow(title=r.name or _("Ohne Namen"), activatable=True)
            switch = Gtk.Switch(active=r.on, valign=Gtk.Align.CENTER)
            switch.connect("notify::active", lambda s, _p, r=r: m.save_rule(rules.Rule(r.id, r.name, r.all, r.conditions, r.actions,
                                                                                          s.get_active())))
            # Mac „Duplizieren“ (card f9219d89): a copy below, then it opens to be changed.
            copy = Gtk.Button(icon_name="edit-copy-symbolic", valign=Gtk.Align.CENTER, css_classes=["flat"], tooltip_text=_("Duplizieren"))
            copy.update_property([Gtk.AccessibleProperty.LABEL], [_("Duplizieren")])
            copy.connect("clicked", lambda _b, r=r: RuleEditor(self.window, m, m.duplicate_rule(r), smart=False, on_done=self.reload).present(self))
            row.add_suffix(copy)
            row.add_suffix(switch)
            row.add_suffix(Gtk.Image(icon_name="go-next-symbolic"))
            row.connect("activated", lambda _r, r=r: RuleEditor(self.window, m, r, smart=False, on_done=self.reload).present(self))
            group.add(row)
        if not m.rules():
            group.add(Adw.ActionRow(title=_("Keine Regeln"), subtitle=_("Zum Beispiel: E-Mails vom Verein in den Ordner „Verein“.")))
        page.add(group)
        smart = Adw.PreferencesGroup(title=_("Intelligente Postfächer"))
        add2 = Gtk.Button(label=_("Hinzufügen …"), css_classes=["flat"])
        add2.connect("clicked", lambda *_a: RuleEditor(self.window, m, None, smart=True, on_done=self.reload).present(self))
        smart.set_header_suffix(add2)
        for b in m.smart_boxes():
            row = Adw.ActionRow(title=b.name or _("Ohne Namen"), activatable=True)
            row.add_suffix(Gtk.Image(icon_name="go-next-symbolic"))
            row.connect("activated", lambda _r, b=b: RuleEditor(self.window, m, b, smart=True, on_done=self.reload).present(self))
            smart.add(row)
        page.add(smart)
        return page

    def reload(self):
        visible = self.get_visible_page_name()
        self.close()
        again = Preferences(self.window, self.model)
        again.present(self.window)
        if visible:
            again.set_visible_page_name(visible)

    # ---------- Datenschutz ----------

    def privacy(self):
        m = self.model
        page = Adw.PreferencesPage(title=_("Datenschutz"), icon_name="security-high-symbolic", name="datenschutz")
        info = Adw.PreferencesGroup(description=_("Entfernte Bilder werden ab Werk nicht geladen, Zählpixel immer entfernt, Tracking-Teile aus Links "
                                                  "gestrichen. Deine E-Mails liegen verschlüsselt auf diesem Computer, der Schlüssel im "
                                                  "Schlüsselbund. LiMail spricht nur mit deinen Mailservern."))
        page.add(info)
        # Like iOS (card 49e45530): on from the start, the user decides.
        remote = Adw.PreferencesGroup()
        remote.add(_switch(_("Entfernte Inhalte blockieren"), m.block_remote(), lambda on: m.set_bool("entfernte_blockieren", on),
                           _("Aus: Bilder aus dem Internet laden ohne Nachfrage – weiter nur verschlüsselt, Zählpixel weiter entfernt.")))
        page.add(remote)
        images = Adw.PreferencesGroup(title=_("Bilder immer laden von"))
        rows = m.store._rows("SELECT adresse FROM bilder_erlaubt ORDER BY adresse")
        for (address,) in rows:
            row = Adw.ActionRow(title=address)
            button = Gtk.Button(label=_("Entfernen"), valign=Gtk.Align.CENTER, css_classes=["flat"])
            button.connect("clicked", lambda _b, a=address, row=row: (m.store.set_remote_allowed(a, False), images.remove(row)))
            row.add_suffix(button)
            images.add(row)
        if not rows:
            images.add(Adw.ActionRow(title=_("Bei keinem Absender")))
        page.add(images)
        return page


    # ---------- Sicherheit: Verschlüsselung und Signatur (card a43b03f3) ----------

    def security(self):
        m = self.model
        keychain = m.backend.keychain
        page = Adw.PreferencesPage(title=_("Sicherheit"), icon_name="limail-lock-symbolic")
        top = Adw.PreferencesGroup(title=_("Verschlüsselung und Signatur"),
                                   description=_("Profi-Funktion: E-Mails signieren und verschlüsseln mit S/MIME (wie Apple Mail) oder "
                                                 "OpenPGP (wie Thunderbird). Ab Werk aus – für die meisten nicht nötig."))
        top.add(_switch(_("Verschlüsselung und Signatur"), keychain.enabled(),
                        lambda on: (m.store.set_setting("profi_verschluesselung", "1" if on else "0"), self.reload())))
        page.add(top)
        if not keychain.enabled():
            return page
        for a in m.accounts():
            group = Adw.PreferencesGroup(title=a.label, description=a.email)
            identity = keychain.identity(a.id)
            if identity:
                from .mail import secure
                c = secure.cert_summary(identity.cert_pem)
                row = Adw.ActionRow(title=_("S/MIME-Zertifikat"), subtitle=_("{who}, gültig bis {until}", who=", ".join(c["addresses"]) or c["subject"],
                                                                          until=c["until"].strftime("%d.%m.%Y")))
                remove = Gtk.Button(label=_("Entfernen"), valign=Gtk.Align.CENTER, css_classes=["flat"])
                remove.connect("clicked", lambda _b, a=a: (keychain.remove_identity(a.id), self.reload()))
                row.add_suffix(remove)
            else:
                row = Adw.ActionRow(title=_("S/MIME-Zertifikat"), subtitle=_("Datei .p12 oder .pfx von deiner Zertifizierungsstelle"))
                add = Gtk.Button(label=_("Importieren …"), valign=Gtk.Align.CENTER)
                add.connect("clicked", lambda _b, a=a: self.import_certificate(a))
                row.add_suffix(add)
            group.add(row)
            fpr = keychain.pgp_fingerprint(a.id)
            if fpr:
                row = Adw.ActionRow(title=_("OpenPGP-Schlüssel"), subtitle=" ".join(fpr[i:i + 4] for i in range(0, 40, 4)),
                                    subtitle_selectable=True)
                export = Gtk.Button(label=_("Öffentlichen Schlüssel sichern …"), valign=Gtk.Align.CENTER, css_classes=["flat"])
                export.connect("clicked", lambda _b, a=a: self.export_public(a))
                row.add_suffix(export)
                remove = Gtk.Button(label=_("Entfernen"), valign=Gtk.Align.CENTER, css_classes=["flat"])
                remove.connect("clicked", lambda _b, a=a: (keychain.remove_pgp(a.id), self.reload()))
                row.add_suffix(remove)
            else:
                row = Adw.ActionRow(title=_("OpenPGP-Schlüssel"), subtitle=_("Ein neuer, eigener Schlüssel nur für LiMail"))
                make = Gtk.Button(label=_("Erzeugen"), valign=Gtk.Align.CENTER)
                make.connect("clicked", lambda _b, a=a: self.create_key(a))
                row.add_suffix(make)
            group.add(row)
            if identity and fpr:
                group.add(_combo(_("Verfahren"), ["S/MIME", "OpenPGP"], 0 if keychain.kind(a.id) == "SMIME" else 1,
                                 lambda i, a=a: m.store.set_setting(f"verfahren_{a.id}", "SMIME" if i == 0 else "PGP")))
            if identity or fpr:
                sign, encrypt = keychain.defaults(a.id)
                group.add(_switch(_("Neue E-Mails signieren"), sign, lambda on, a=a: m.store.set_setting(f"signieren_{a.id}", "1" if on else "0")))
                group.add(_switch(_("Neue E-Mails verschlüsseln, wenn möglich"), encrypt,
                                  lambda on, a=a: m.store.set_setting(f"verschluesseln_{a.id}", "1" if on else "0")))
            page.add(group)
        others = Adw.PreferencesGroup(title=_("Schlüssel anderer"))
        others.add(_switch(_("Autocrypt"), keychain.autocrypt(), lambda on: m.store.set_setting("autocrypt", "1" if on else "0"),
                           _("OpenPGP-Schlüssel reisen in den E-Mails mit – so kann man ohne Schlüsselserver verschlüsselt antworten.")))
        imp = Adw.ButtonRow(title=_("Öffentlichen OpenPGP-Schlüssel importieren …"))
        imp.connect("activated", lambda *_a: self.import_public())
        others.add(imp)
        for address, _pem in m.store.certificates():
            row = Adw.ActionRow(title=address, subtitle=_("S/MIME-Zertifikat aus einer signierten E-Mail"))
            forget = Gtk.Button(label=_("Entfernen"), valign=Gtk.Align.CENTER, css_classes=["flat"])
            forget.connect("clicked", lambda _b, address=address, row=row: (m.store.forget_certificate(address), others.remove(row)))
            row.add_suffix(forget)
            others.add(row)
        page.add(others)
        return page

    def import_certificate(self, account):
        dialog = Gtk.FileDialog(title=_("S/MIME-Zertifikat importieren"))
        filters = Gio.ListStore.new(Gtk.FileFilter)
        f = Gtk.FileFilter(name=_("Zertifikat mit Schlüssel (.p12, .pfx)"))
        f.add_pattern("*.p12")
        f.add_pattern("*.pfx")
        filters.append(f)
        dialog.set_filters(filters)

        def chosen(d, result):
            try:
                file = d.open_finish(result)
                ok, data, _tag = file.load_contents(None)
            except GLib.Error:
                return
            entry = Gtk.PasswordEntry(show_peek_icon=True, activates_default=True)
            ask = Adw.AlertDialog(heading=_("Passwort der Zertifikatsdatei"), body=file.get_basename(), extra_child=entry)
            ask.add_response("cancel", _("Abbrechen"))
            ask.add_response("ok", _("Importieren"))
            ask.set_default_response("ok")
            ask.set_response_appearance("ok", Adw.ResponseAppearance.SUGGESTED)

            def answered(_a, response):
                if response != "ok":
                    return
                from .mail import secure
                try:
                    identity = self.model.backend.keychain.import_p12(account.id, bytes(data), entry.get_text())
                except secure.SecureError as error:
                    self.add_toast(Adw.Toast(title=str(error)))
                    return
                if account.email.lower() not in secure.cert_addresses(identity.cert_pem):
                    self.add_toast(Adw.Toast(title=_("Achtung: Das Zertifikat gilt nicht für {address}.", address=account.email)))
                self.reload()
            ask.connect("response", answered)
            ask.present(self)
        dialog.open(self.window, None, chosen)

    def create_key(self, account):
        from .mail import secure
        try:
            self.model.backend.keychain.create_pgp(account)
        except secure.SecureError as error:
            self.add_toast(Adw.Toast(title=str(error)))
            return
        self.reload()

    def export_public(self, account):
        data = self.model.backend.keychain.public_key(account.id, armor=True)
        dialog = Gtk.FileDialog(title=_("Öffentlichen Schlüssel sichern"), initial_name=f"{account.email}.asc")

        def done(d, result):
            try:
                file = d.save_finish(result)
            except GLib.Error:
                return
            file.replace_contents(data, None, False, Gio.FileCreateFlags.REPLACE_DESTINATION, None)
        dialog.save(self.window, None, done)

    def import_public(self):
        dialog = Gtk.FileDialog(title=_("Öffentlichen OpenPGP-Schlüssel importieren"))

        def chosen(d, result):
            from .mail import secure
            try:
                file = d.open_finish(result)
                ok, data, _tag = file.load_contents(None)
                found = self.model.backend.keychain.import_public(bytes(data))
            except (GLib.Error, secure.SecureError) as error:
                self.add_toast(Adw.Toast(title=str(error)))
                return
            self.add_toast(Adw.Toast(title=ngettext("{n} Schlüssel importiert.", "{n} Schlüssel importiert.", len(found))))
        dialog.open(self.window, None, chosen)


class RuleEditor(Adw.Dialog):
    """A rule ("Wenn … dann …") or an intelligent mailbox (only conditions), like the Mac's sheet."""

    FIELD_LABELS = None

    def __init__(self, window, model, rule, smart, on_done=None):
        super().__init__(title=_("Intelligentes Postfach") if smart else _("Regel"), content_width=620, content_height=560)
        self.window, self.model, self.smart, self.on_done = window, model, smart, on_done
        self.rule = rule or rules.Rule.new()
        if rule is None:
            self.rule.actions = [] if smart else [rules.Action("MOVE", "")]
        self.fields = [("FROM", _("Absender")), ("TO", _("An")), ("ANY_RECIPIENT", _("Beliebiger Empfänger")), ("SUBJECT", _("Betreff")),
                       ("CONTENT", _("Inhalt")), ("ATTACHMENT", _("Hat Anhang")), ("VIP", _("Absender ist VIP")),
                       ("UNREAD", _("Ist ungelesen")), ("FLAGGED", _("Ist markiert")), ("TODAY", _("Von heute")),
                       ("CATEGORY", _("Kategorie ist"))]
        self.ops = [("CONTAINS", _("enthält")), ("NOT_CONTAINS", _("enthält nicht")), ("IS", _("ist gleich")), ("STARTS", _("beginnt mit")),
                    ("ENDS", _("endet mit"))]
        self.kinds = [("MOVE", _("Bewegen nach")), ("FLAG", _("Markieren")), ("READ", _("Als gelesen markieren")),
                      ("FORWARD", _("Weiterleiten an")), ("TRASH", _("In den Papierkorb"))]

        page = Adw.PreferencesPage()
        top = Adw.PreferencesGroup()
        self.name = Adw.EntryRow(title=_("Name"), text=self.rule.name)
        top.add(self.name)
        self.all = _combo(_("Wenn"), [_("alle Bedingungen erfüllt sind"), _("eine der Bedingungen erfüllt ist")], 0 if self.rule.all else 1,
                          lambda _i: None)
        top.add(self.all)
        page.add(top)
        self.conditions_group = Adw.PreferencesGroup(title=_("Bedingungen"))
        add = Gtk.Button(icon_name="list-add-symbolic", css_classes=["flat"], tooltip_text=_("Bedingung hinzufügen"))
        add.connect("clicked", lambda *_a: self.add_condition(rules.Condition("FROM")))
        self.conditions_group.set_header_suffix(add)
        page.add(self.conditions_group)
        self.condition_rows = []
        for c in self.rule.conditions or [rules.Condition("FROM")]:
            self.add_condition(c)
        self.action_rows = []
        if not smart:
            self.actions_group = Adw.PreferencesGroup(title=_("Dann"))
            add2 = Gtk.Button(icon_name="list-add-symbolic", css_classes=["flat"], tooltip_text=_("Aktion hinzufügen"))
            add2.connect("clicked", lambda *_a: self.add_action(rules.Action("FLAG", "1")))
            self.actions_group.set_header_suffix(add2)
            page.add(self.actions_group)
            for a in self.rule.actions or [rules.Action("MOVE", "")]:
                self.add_action(a)

        header = Adw.HeaderBar(show_end_title_buttons=False, show_start_title_buttons=False)
        cancel = Gtk.Button(label=_("Abbrechen"))
        cancel.connect("clicked", lambda *_a: self.close())
        header.pack_start(cancel)
        save = Gtk.Button(label=_("Sichern"), css_classes=["suggested-action"])
        save.connect("clicked", lambda *_a: self.save())
        header.pack_end(save)
        if rule is not None:
            delete = Gtk.Button(label=_("Löschen"), css_classes=["destructive-action"])
            delete.connect("clicked", lambda *_a: self.delete())
            header.pack_end(delete)
        view = Adw.ToolbarView(content=page)
        view.add_top_bar(header)
        self.set_child(view)

    def add_condition(self, c):
        row = Gtk.Box(spacing=6, margin_top=4, margin_bottom=4)
        field = Gtk.DropDown.new_from_strings([label for _k, label in self.fields])
        field.set_selected(next((i for i, (k, _l) in enumerate(self.fields) if k == c.field), 0))
        op = Gtk.DropDown.new_from_strings([label for _k, label in self.ops])
        op.set_selected(next((i for i, (k, _l) in enumerate(self.ops) if k == c.op), 0))
        value = Gtk.Entry(text=c.value, hexpand=True)
        category = Gtk.DropDown.new_from_strings([self.model.category_label(x) for x in categories.ALL])
        category.set_selected(categories.ALL.index(c.value) if c.value in categories.ALL else 0)
        remove = Gtk.Button(icon_name="list-remove-symbolic", css_classes=["flat"], tooltip_text=_("Entfernen"))

        def update(*_a):
            key = self.fields[field.get_selected()][0]
            text = rules.FIELDS[key]
            op.set_visible(text)
            value.set_visible(text)
            category.set_visible(key == "CATEGORY")
        field.connect("notify::selected", update)
        update()
        for w in (field, op, value, category, remove):
            row.append(w)
        holder = Adw.PreferencesRow(child=row, activatable=False)
        entry = (holder, field, op, value, category)
        remove.connect("clicked", lambda *_a: (self.conditions_group.remove(holder), self.condition_rows.remove(entry)))
        self.conditions_group.add(holder)
        self.condition_rows.append(entry)

    def add_action(self, a):
        row = Gtk.Box(spacing=6, margin_top=4, margin_bottom=4)
        kind = Gtk.DropDown.new_from_strings([label for _k, label in self.kinds])
        kind.set_selected(next((i for i, (k, _l) in enumerate(self.kinds) if k == a.kind), 0))
        targets = self.model.rule_targets() or [""]
        box = Gtk.DropDown.new_from_strings([self.model.rule_target_title(t) if t else t for t in targets])
        box.set_selected(targets.index(a.value) if a.value in targets else 0)
        color = Gtk.DropDown.new_from_strings(list(theme.flag_names()))
        color.set_selected(int(a.value) if a.kind == "FLAG" and a.value.isdigit() else 1)
        address = Gtk.Entry(text=a.value if a.kind == "FORWARD" else "", placeholder_text=_("Adresse"), hexpand=True)
        remove = Gtk.Button(icon_name="list-remove-symbolic", css_classes=["flat"], tooltip_text=_("Entfernen"))

        def update(*_a):
            k = self.kinds[kind.get_selected()][0]
            box.set_visible(k == "MOVE")
            color.set_visible(k == "FLAG")
            address.set_visible(k == "FORWARD")
        kind.connect("notify::selected", update)
        update()
        for w in (kind, box, color, address, remove):
            row.append(w)
        holder = Adw.PreferencesRow(child=row, activatable=False)
        entry = (holder, kind, box, color, address, targets)
        remove.connect("clicked", lambda *_a: (self.actions_group.remove(holder), self.action_rows.remove(entry)))
        self.actions_group.add(holder)
        self.action_rows.append(entry)

    def collect(self):
        conditions = []
        for _h, field, op, value, category in self.condition_rows:
            key = self.fields[field.get_selected()][0]
            v = categories.ALL[category.get_selected()] if key == "CATEGORY" else value.get_text()
            conditions.append(rules.Condition(key, self.ops[op.get_selected()][0], v))
        actions = []
        for _h, kind, box, color, address, targets in self.action_rows:
            k = self.kinds[kind.get_selected()][0]
            v = {"MOVE": targets[box.get_selected()] if targets else "", "FLAG": str(color.get_selected()),
                 "FORWARD": address.get_text().strip()}.get(k, "")
            actions.append(rules.Action(k, v))
        return rules.Rule(self.rule.id, self.name.get_text().strip(), self.all.get_selected() == 0, conditions, actions, self.rule.on)

    def save(self):
        r = self.collect()
        if self.smart:
            self.model.save_smart_box(r)
        else:
            self.model.save_rule(r)
        self.close()
        if self.on_done:
            self.on_done()

    def delete(self):
        if self.smart:
            self.model.delete_smart_box(self.rule)
        else:
            self.model.delete_rule(self.rule)
        self.close()
        if self.on_done:
            self.on_done()
