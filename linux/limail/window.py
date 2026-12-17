"""The main window like Mail on the Mac (cards f249ef20, c24fe199): sidebar (hide with Strg+Alt+S), message list, reading
pane; the toolbar with Neue E-Mail, Archiv, Papierkorb, Spam, Antworten, Allen antworten, Weiterleiten, Markieren,
Bewegen, Filter and the search on the right. Keyboard shortcuts as on the Mac, with Strg for ⌘."""

import json

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, GLib, Gtk

from . import handover, theme
from .i18n import _, ngettext
from .mail.client import INBOX
from .message_list import MessageList
from .model import FILTERS, Source, when_text
from .reader import Reader, private_dir, hand_out, handed_back
from .sidebar import Sidebar

# (action, accelerators) – the Mac's with Strg for ⌘ (card c24fe199).
SHORTCUTS = [
    ("compose", ["<Control>n"]), ("reply", ["<Control>r"]), ("reply-all", ["<Control><Shift>r"]), ("forward", ["<Control><Shift>f"]),
    ("undo-send", ["<Control>z"]), ("toggle-read", ["<Control><Shift>u"]), ("archive", ["<Control><Alt>a"]),
    ("junk", ["<Control><Shift>j"]), ("filter", ["<Control>l"]), ("fetch", ["<Control><Shift>n"]), ("trash", ["Delete", "BackSpace"]),
    ("flag", ["<Control><Shift>l"]), ("sidebar", ["<Control><Alt>s"]), ("search", ["<Control>f", "<Control><Alt>f"]),
    ("print", ["<Control>p"]), ("preferences", ["<Control>comma"]), ("shortcuts", ["<Control>question", "<Control><Shift>question"]),
    ("next-in-thread", ["<Alt>Down"]), ("previous-in-thread", ["<Alt>Up"]), ("select-all", ["<Control>a"]),
    ("move-again", ["<Control><Alt>t"]), ("show-source", ["<Control><Alt>u"]), ("help", ["F1"]),
    ("save-mail", ["<Control><Shift>s"]), ("redirect", ["<Control><Shift>e"]),   # card f9219d89, Mac: Umschalt+⌘S / Umschalt+⌘E
]


def load_licenses():
    """shared/lizenzen/lizenzen.json (tools/lizenzen.py), next to the code when installed."""
    from pathlib import Path
    here = Path(__file__).resolve().parent
    for path in (here.parents[1] / "shared" / "lizenzen" / "lizenzen.json", here / "lizenzen.json"):
        if path.exists():
            return json.loads(path.read_text(encoding="utf-8"))
    return None


class MailWindow(Adw.ApplicationWindow):
    def __init__(self, application, model):
        super().__init__(application=application, title="LiMail", default_width=1320, default_height=840)
        # Card 303374c9: back in front – attachment copies handed to other apps have done their job.
        self.connect("notify::is-active", lambda w, _p: w.is_active() and handed_back(w.is_active))
        self.add_css_class("limail")   # added, not set: css_classes= would drop libadwaita's own classes (background, csd) – no window background, corners or shadow
        self.app, self.model = application, model
        self.source = None
        self.compose_windows = {}
        model.listen(self.on_model)

        # ---------- toolbar ----------
        header = Adw.HeaderBar(css_classes=["limail-toolbar"])
        self.sidebar_button = Gtk.ToggleButton(icon_name="limail-sidebar-symbolic", active=True, css_classes=["limail-tool", "limail-nocheck"],
                                               tooltip_text=_("Seitenleiste ein/aus (Strg+Alt+S)"), valign=Gtk.Align.CENTER)
        self.sidebar_button.connect("toggled", lambda b: self.split.set_show_sidebar(b.get_active()))
        header.pack_start(self.sidebar_button)
        # The mailbox's name and counts at the top left, as on the Mac (macOS 15).
        heading = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, valign=Gtk.Align.CENTER, margin_start=6, margin_end=10)
        self.toolbar_title = Gtk.Label(xalign=0, css_classes=["limail-toolbar-title"], ellipsize=3, width_chars=16, max_width_chars=24)
        self.toolbar_subtitle = Gtk.Label(xalign=0, css_classes=["limail-toolbar-subtitle"], ellipsize=3, max_width_chars=30)
        heading.append(self.toolbar_title)
        heading.append(self.toolbar_subtitle)
        header.pack_start(heading)
        self.filter_button = Gtk.ToggleButton(icon_name="limail-filter-symbolic", css_classes=["limail-tool"],
                                              tooltip_text=_("Filter (Strg+L)"), valign=Gtk.Align.CENTER)
        self.filter_button.connect("toggled", lambda b: b.get_active() != model.filter_on and model.toggle_filter())
        header.pack_start(self.filter_button)
        compose = self._tool("limail-compose-symbolic", _("Neue E-Mail (Strg+N)"), "win.compose")
        header.pack_start(compose)

        tools = Gtk.Box(spacing=8, valign=Gtk.Align.CENTER)
        group1 = Gtk.Box(css_classes=["limail-group"])
        for icon, tip, action in (("limail-archive-symbolic", _("Archivieren (Strg+Alt+A)"), "win.archive"),
                                  ("limail-trash-symbolic", _("Löschen (Entf)"), "win.trash"),
                                  ("limail-junk-symbolic", _("Spam (Strg+Umschalt+J)"), "win.junk")):
            group1.append(self._plain(icon, tip, action))
        group2 = Gtk.Box(css_classes=["limail-group"])
        for icon, tip, action in (("limail-reply-symbolic", _("Antworten (Strg+R)"), "win.reply"),
                                  ("limail-reply-all-symbolic", _("Allen antworten (Strg+Umschalt+R)"), "win.reply-all"),
                                  ("limail-forward-symbolic", _("Weiterleiten (Strg+Umschalt+F)"), "win.forward")):
            group2.append(self._plain(icon, tip, action))
        group3 = Gtk.Box(css_classes=["limail-group"])
        self.flag_button = Gtk.MenuButton(icon_name="limail-flag-symbolic", tooltip_text=_("Markieren"), menu_model=self._flag_menu())
        group3.append(self.flag_button)
        self.move_button = Gtk.MenuButton(icon_name="limail-move-symbolic", tooltip_text=_("Bewegen"))
        self.move_button.set_create_popup_func(lambda b: b.set_menu_model(self._move_menu()))
        group3.append(self.move_button)
        for g in (group1, group2, group3):
            tools.append(g)
        header.set_title_widget(tools)

        menu = Gio.Menu()
        section = Gio.Menu()
        section.append(_("Neue E-Mails abrufen"), "win.fetch")
        section.append(_("Account hinzufügen …"), "win.add-account")
        section.append(_("Intelligentes Postfach …"), "win.new-smart")
        section.append(_("Newsletter-Werkstatt …"), "win.newsletter")
        section.append(_("Postfächer importieren …"), "win.import-mbox")   # Mac: Ablage › Postfächer importieren (card f9219d89)
        menu.append_section(None, section)
        sort = Gio.Menu()   # Mac: Darstellung › Sortieren nach (card f9219d89)
        columns = Gio.Menu()
        for key, label in (("anhaenge", _("Anhänge")), ("datum", _("Datum")), ("markierung", _("Markierung")), ("von", _("Von")),
                           ("groesse", _("Größe")), ("betreff", _("Betreff")), ("an", _("An")), ("ungelesen", _("Ungelesen"))):
            columns.append(label, f"win.sort-by::{key}")
        sort.append_section(None, columns)
        order = Gio.Menu()
        order.append(_("Aufsteigend"), "win.sort-order::auf")
        order.append(_("Absteigend"), "win.sort-order::ab")
        sort.append_section(None, order)
        section = Gio.Menu()
        section.append_submenu(_("Sortieren nach"), sort)
        menu.append_section(None, section)
        section = Gio.Menu()
        section.append(_("Einstellungen …"), "win.preferences")
        section.append(_("Hilfe"), "win.help")
        section.append(_("Rundgang erneut zeigen"), "win.tour")   # Olaf 07.10.: test the first-start tour without wiping data
        section.append(_("Tastenkürzel"), "win.shortcuts")
        section.append(_("Über LiMail"), "win.about")
        menu.append_section(None, section)
        header.pack_end(Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu, css_classes=["flat"], tooltip_text=_("Hauptmenü"),
                                       valign=Gtk.Align.CENTER))
        self.search_entry = Gtk.SearchEntry(placeholder_text=_("Suchen"), css_classes=["limail-search"], width_chars=20,
                                            valign=Gtk.Align.CENTER)
        self.search_entry.connect("search-changed", lambda e: self.search_changed(e.get_text()))
        self.search_entry.connect("stop-search", lambda e: (e.set_text(""), self.end_search()))
        header.pack_end(self.search_entry)
        self.spinner = Gtk.Spinner(valign=Gtk.Align.CENTER)
        header.pack_end(self.spinner)

        # ---------- panes ----------
        self.sidebar = Sidebar(model, self.select_source, self.drop_mails, self.ask_new_mailbox, self.edit_smart_box,
                               self.ask_rename_mailbox, self.ask_delete_mailbox)
        self.list = MessageList(model, self.selection_changed, self.activated, self._mail_menu)
        self.list.use_header(self.toolbar_title, self.toolbar_subtitle)
        self.reader = Reader(self, model)
        self.scope = Gtk.Box(spacing=6, css_classes=["limail-categories"], visible=False)
        self.scope_all = Gtk.ToggleButton(label=_("Alle Postfächer"), css_classes=["limail-category"], active=True)
        self.scope_here = Gtk.ToggleButton(css_classes=["limail-category"], group=self.scope_all)
        self.scope_all.connect("toggled", lambda b: self._scope(b.get_active()))
        self.scope.append(self.scope_all)
        self.scope.append(self.scope_here)
        # „Auf dem Server suchen“ (card c26feba4): for mails older than the ones kept here – only on this click.
        self.server_search = Gtk.Button(label=_("Auf dem Server suchen"), css_classes=["flat", "limail-category"], hexpand=True,
                                        halign=Gtk.Align.END)
        self.server_search.connect("clicked", lambda *_a: self._search_server())
        self.scope.append(self.server_search)
        list_column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        list_column.append(self.scope)
        list_column.append(self.list)
        self.list.set_vexpand(True)
        self.paned = Gtk.Paned(start_child=list_column, end_child=self.reader, position=420, shrink_start_child=False,
                               shrink_end_child=False, resize_start_child=False)
        self.split = Adw.OverlaySplitView(sidebar=self.sidebar, content=self.paned, sidebar_width_fraction=0.18, min_sidebar_width=200,
                                          max_sidebar_width=300)
        self.split.connect("notify::show-sidebar", lambda s, _p: self.sidebar_button.set_active(s.get_show_sidebar()))
        self.banner = Adw.Banner(button_label=_("Erneut versuchen"))
        self.banner.connect("button-clicked", lambda *_a: (model.forget_kept_important(), model.refresh()))
        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        content.append(self.banner)
        content.append(self.split)
        self.split.set_vexpand(True)
        self.toasts = Adw.ToastOverlay(child=content)
        view = Adw.ToolbarView(content=self.toasts)
        view.add_top_bar(header)
        self.set_content(view)

        self._actions()
        Adw.StyleManager.get_default().connect("notify::dark", lambda *_a: self.follow_appearance())
        self.follow_appearance()
        self.refresh_all()
        self.connect("close-request", self.on_close)
        self.fetch_timer = None
        self.plan_fetch()
        GLib.timeout_add_seconds(30, self.tick)

    # ---------- small builders ----------

    @staticmethod
    def _tool(icon, tip, action):
        b = Gtk.Button(icon_name=icon, css_classes=["limail-tool"], tooltip_text=tip, action_name=action, valign=Gtk.Align.CENTER)
        b.update_property([Gtk.AccessibleProperty.LABEL], [tip.split(" (")[0]])
        return b

    @staticmethod
    def _plain(icon, tip, action):
        b = Gtk.Button(icon_name=icon, tooltip_text=tip, action_name=action)
        b.update_property([Gtk.AccessibleProperty.LABEL], [tip.split(" (")[0]])
        return b

    def _flag_menu(self):
        menu = Gio.Menu()
        colors = Gio.Menu()
        for i, name in enumerate(theme.flag_names()):
            colors.append(name, f"win.flag-color({i})")
        menu.append_section(None, colors)
        rest = Gio.Menu()
        rest.append(_("Markierung entfernen"), "win.unflag")
        menu.append_section(None, rest)
        return menu

    def _move_menu(self):
        menu = Gio.Menu()
        mails = self.chosen()
        if not mails:
            return menu
        for box in self.model.move_targets(mails[0]):
            item = Gio.MenuItem.new(self.model.mailbox_title(mails[0].account, box.name), None)
            item.set_action_and_target_value("win.move-to", GLib.Variant("s", box.name))
            menu.append_item(item)
        return menu

    def _mail_menu(self):
        mails = self.chosen()
        if not mails:
            return None
        m = mails[0]
        menu = Gio.Menu()
        if self.list.selected_items() and self.list.selected_items()[0].kind == "queued":
            s = Gio.Menu()
            s.append(_("Bearbeiten"), "win.edit-queued")
            s.append(_("Jetzt senden"), "win.fetch")
            s.append(_("Löschen"), "win.delete-queued")
            menu.append_section(None, s)
            return menu
        s = Gio.Menu()
        s.append(_("Antworten"), "win.reply")
        s.append(_("Allen antworten"), "win.reply-all")
        s.append(_("Weiterleiten"), "win.forward")
        s.append(_("Umleiten …"), "win.redirect")   # card f9219d89
        menu.append_section(None, s)
        s = Gio.Menu()
        s.append(_("Als ungelesen markieren") if m.header.seen else _("Als gelesen markieren"), "win.toggle-read")
        s.append_submenu(_("Markieren"), self._flag_menu())
        remind = Gio.Menu()
        for label, at in theme.quick_times():
            item = Gio.MenuItem.new(label, None)
            item.set_action_and_target_value("win.remind", GLib.Variant("x", at))
            remind.append_item(item)
        if m.remind_at:
            item = Gio.MenuItem.new(_("Erinnerung entfernen"), None)
            item.set_action_and_target_value("win.remind", GLib.Variant("x", 0))
            remind.append_item(item)
        s.append_submenu(_("Erinnern"), remind)
        s.append(_("Nicht mehr benachrichtigen") if self.model.is_watched(m) else _("Benachrichtige mich"), "win.watch")
        s.append(_("Stummschalten aufheben") if self.model.is_muted(m) else _("Stummschalten"), "win.mute")
        menu.append_section(None, s)
        s = Gio.Menu()
        s.append(_("Von VIP entfernen") if self.model.is_vip(m) else _("Zu VIP hinzufügen"), "win.vip")
        s.append(_("Absender nicht mehr blockieren") if self.model.is_blocked(m) else _("Absender blockieren"), "win.block")
        if self.model.categories_on():
            cat = Gio.Menu()
            for c in ("PRIMARY", "TRANSACTIONS", "UPDATES", "PROMOTIONS"):
                item = Gio.MenuItem.new(self.model.category_label(c), None)
                item.set_action_and_target_value("win.categorize", GLib.Variant("s", c))
                cat.append_item(item)
            s.append_submenu(_("Absender:in kategorisieren"), cat)
        s.append(_("Alle E-Mails dieses Absenders"), "win.by-sender")
        menu.append_section(None, s)
        s = Gio.Menu()
        s.append_submenu(_("Bewegen nach"), self._move_menu())
        if self.model.can_archive(m):
            s.append(_("Archivieren"), "win.archive")
        s.append(_("Kein Spam") if self.model.is_junk(m) else _("In „Spam“ bewegen"), "win.junk")
        s.append(_("Löschen"), "win.trash")
        menu.append_section(None, s)
        if any(r.on and r.actions for r in self.model.rules()):   # Mac: E-Mail › Regeln anwenden (card f9219d89)
            s = Gio.Menu()
            s.append(_("Regeln anwenden"), "win.apply-rules")
            menu.append_section(None, s)
        return menu

    def _actions(self):
        simple = {
            "compose": lambda: self.open_compose(self.model.new_draft(source=self.source)), "reply": lambda: self.reply(False),
            "reply-all": lambda: self.reply(True), "forward": self.forward, "undo-send": self.undo_send,
            "toggle-read": lambda: self.model.toggle_seen(self.chosen(expand=True)), "archive": lambda: self.act(self.model.archive),
            "junk": lambda: self.act(self.model.junk), "trash": self.trash, "fetch": lambda: (self.model.forget_kept_important(), self.model.refresh(self.also())),
            "flag": lambda: self.model.toggle_flag(self.chosen()), "unflag": self.unflag,
            "filter": lambda: self.filter_button.set_active(not self.filter_button.get_active()),
            "sidebar": lambda: self.split.set_show_sidebar(not self.split.get_show_sidebar()), "search": self.focus_search,
            "print": self.print_mail, "preferences": self.show_preferences, "shortcuts": self.show_shortcuts, "about": self.show_about,
            "next-in-thread": lambda: self.step_list(1), "previous-in-thread": lambda: self.step_list(-1),
            "apply-rules": lambda: self.model.apply_rules(self.chosen(expand=True)),   # card f9219d89
            "save-mail": self.save_mail, "export-pdf": self.export_pdf, "redirect": self.redirect, "import-mbox": self.import_mbox,   # card f9219d89
            "select-all": self.select_all, "mute": lambda: self.first(self.model.toggle_mute), "watch": lambda: self.first(self.model.toggle_watch), "vip": lambda: self.first(self.model.toggle_vip),
            "block": lambda: self.first(lambda m: self.model.set_blocked(m, not self.model.is_blocked(m))),
            "by-sender": self.show_sender, "add-account": self.show_setup, "new-smart": lambda: self.edit_smart_box(None),
            "make-event": self.make_event, "share-note": self.share_note, "show-source": self.show_source,
            "edit-queued": self.edit_queued, "newsletter": self.show_newsletter, "help": self.show_help, "tour": self.show_tour, "delete-queued": self.delete_queued, "move-again": self.move_again,
        }
        for name, run in simple.items():
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", lambda _a, _p, run=run: run())
            self.add_action(action)
        typed = {"flag-color": ("i", lambda v: self.model.flag_with(self.chosen(expand=True), v.get_int32())),
                 "move-to": ("s", lambda v: self.move_to(v.get_string())),
                 "remind": ("x", lambda v: self.first(lambda m: self.model.remind(m, v.get_int64()))),
                 "categorize": ("s", lambda v: self.first(lambda m: self.model.set_category(m, v.get_string())))}
        for name, (kind, run) in typed.items():
            action = Gio.SimpleAction.new(name, GLib.VariantType.new(kind))
            action.connect("activate", lambda _a, value, run=run: run(value))
            self.add_action(action)
        # Sortieren nach (card f9219d89): radio items like the Mac's Darstellung menu.
        for name, state, apply in (("sort-by", self.model.sort_by(), lambda v: self.model.set_sort(key=v)),
                                   ("sort-order", "auf" if self.model.sort_ascending() else "ab", lambda v: self.model.set_sort(ascending=v == "auf"))):
            action = Gio.SimpleAction.new_stateful(name, GLib.VariantType.new("s"), GLib.Variant("s", state))
            action.connect("change-state", lambda a, value, apply=apply: (a.set_state(value), apply(value.get_string())))
            self.add_action(action)
        for name, accels in SHORTCUTS:
            self.app.set_accels_for_action(f"win.{name}", accels)
        # Delete/Backspace and Strg+A only when no text field has the keyboard.
        self.connect("notify::focus-widget", lambda *_a: self._text_focus())

    def _text_focus(self):
        focus = self.get_focus()
        typing = isinstance(focus, (Gtk.Text, Gtk.TextView)) or (focus is not None and isinstance(focus.get_parent(), Gtk.SearchEntry))
        self.app.set_accels_for_action("win.trash", [] if typing else ["Delete", "BackSpace"])
        self.app.set_accels_for_action("win.select-all", [] if typing else ["<Control>a"])

    # ---------- appearance ----------

    def follow_appearance(self):
        if theme.dark():
            self.add_css_class("limail-dark")
        else:
            self.remove_css_class("limail-dark")
        self.reader.refresh()

    # ---------- refreshing ----------

    def refresh_all(self):
        source = self.sidebar.refresh()
        if self.source is None or self.source.key not in ("search",):
            if source is not None and (self.source is None or source.key != self.source.key):
                self.source = source
            elif source is not None:
                self.source = source
        self.list.show(self.source)
        self._update_actions()
        self._status()

    def on_model(self, what):
        if what == "syncing":
            self.spinner.set_spinning(self.model.syncing)
            self._status()
            self._problem()
            return
        if what == "notice":
            if self.model.notice:
                self.toasts.add_toast(Adw.Toast(title=self.model.notice, timeout=4))
            return
        if what == "problem":
            self._problem()
            return
        if what == "pending":
            self._pending_toast()
            return
        if what == "undo":
            self._undo_toast()
            return
        if what == "send-failed":
            for window_id, d, problem in self.model.take_failed():
                self.open_compose(d, window_id=window_id, problem=problem)
            return
        if what == "filter":
            self.filter_button.set_active(self.model.filter_on)
            self.list.show(self.source)
            return
        if what == "reader":
            self.reader.refresh()
            return
        if what in ("sidebar", "settings"):
            self.refresh_all()
            return
        # mails changed: counts and new mailboxes in the sidebar, the list, the toolbar – once, after the current event
        # (never while GTK is still handling a selection, it would lose it)
        if not getattr(self, "_refresh_planned", False):
            self._refresh_planned = True
            GLib.idle_add(self._refresh_now)

    def _refresh_now(self):
        self._refresh_planned = False
        fresh = self.sidebar.refresh()
        # The same sidebar row, rebuilt with today's mailboxes (after the first sync "Alle Eingänge" has its inboxes).
        if fresh is not None and self.source is not None and fresh.key == self.source.key:
            self.source = fresh
        self.list.show(self.source)
        self._update_actions()
        self._status()
        return False

    def _status(self):
        if self.model.syncing:
            self.sidebar.status.set_label(_("Wird abgerufen …"))
        else:
            self.sidebar.status.set_label(theme.updated(self.model.last_sync, self.model.clock()))

    def _problem(self):
        if self.model.problem:
            self.banner.set_title(self.model.problem.replace("\n", " · "))
            self.banner.set_revealed(True)
        else:
            self.banner.set_revealed(False)

    def tick(self):
        """Every half minute: reminders that came due put their mail back on top; later sends leave when it is time."""
        due = self.model.due_reminders()
        if due:
            self.list.show(self.source)
        if any(q.send_at and q.send_at <= self.model.clock() for q in self.model.store.outbox()):
            self.model.flush_outbox()
        self._status()
        return True

    def plan_fetch(self):
        """Neue Daten laden: every N minutes while LiMail runs (0 = only by hand)."""
        if self.fetch_timer:
            GLib.source_remove(self.fetch_timer)
            self.fetch_timer = None
        minutes = self.model.fetch_minutes()
        if minutes > 0:
            self.fetch_timer = GLib.timeout_add_seconds(minutes * 60, lambda: (self.model.refresh(self.also()), True)[1])

    def also(self):
        """The mailbox shown is brought up to date too, even if it is not one of the usual ones."""
        out = {}
        if self.source is not None and self.source.is_plain:
            for account, box in self.source.boxes:
                out.setdefault(account, []).append(box)
        return out

    # ---------- selection ----------

    def select_source(self, source):
        if self.search_entry.get_text():
            self.search_entry.set_text("")
        self.source = source
        self.list.show(source, keep_selection=False)
        self._update_actions()
        if source.is_plain and len(source.boxes) == 1 and self.model.role_of(*source.boxes[0]) not in (INBOX,):
            # A mailbox outside the usual ones: fetch it now (Mac: when it is clicked).
            if not self.model.store.list(list(source.boxes), limit=1):
                self.model.refresh(self.also())

    def selection_changed(self, items):
        self._update_actions()
        if len(items) == 1:
            item = items[0]
            if item.kind == "queued":
                self.reader.show_nothing(_("Doppelklick öffnet die E-Mail zum Bearbeiten."))
                return
            if self.model.is_draft(item.mail):
                self.reader.show_nothing(_("Entwurf – Doppelklick zum Weiterschreiben."))
                return
            if item.kind == "sender":
                self.reader.show(item.mail)
                return
            self.reader.show(item.mail)
            GLib.idle_add(lambda: self.model.mark_read_on_open(item.mail) and False)
        elif len(items) > 1:
            self.reader.show_nothing(ngettext("{n} E-Mail ausgewählt", "{n} E-Mails ausgewählt", len(items)))
        else:
            self.reader.show_nothing()

    def activated(self, item):
        if item is None:
            return
        if item.kind == "queued":
            self.edit_queued()
        elif self.model.is_draft(item.mail):
            self.model.body(item.mail, lambda body, problem: self.open_compose(self.model.draft_from_saved(item.mail, body)))
        elif item.kind == "sender":
            self.show_sender()
        elif item.kind == "follow":
            self.reader.show(item.mail)

    def chosen(self, expand=False):
        mails = [i.mail for i in self.list.selected_items() if i.kind != "queued"]
        if not mails and self.reader.mail is not None:
            mails = [self.reader.mail]
        return self.model.expand(mails) if expand else mails

    def first(self, run):
        mails = self.chosen()
        if mails:
            run(mails[0])

    def _update_actions(self):
        mails = self.chosen()
        one = len(mails) == 1
        any_ = bool(mails)
        for name in ("reply", "reply-all", "forward", "make-event", "share-note", "print", "show-source", "save-mail", "export-pdf",
                     "redirect"):   # f9219d89
            self.lookup_action(name).set_enabled(one)
        for name in ("archive", "junk", "trash", "toggle-read", "flag", "unflag", "move-again"):
            self.lookup_action(name).set_enabled(any_)
        self.flag_button.set_sensitive(any_)
        self.move_button.set_sensitive(any_)
        self.lookup_action("archive").set_enabled(any_ and any(self.model.can_archive(m) for m in mails))

    def step_list(self, direction):
        index = self.list.selected_index()
        self.list.select_index((index if index >= 0 else -1) + direction)

    def select_all(self):
        self.list.select_all()

    # ---------- organising ----------

    def act(self, run):
        mails = self.chosen(expand=True)
        if not mails:
            return
        index = self.list.selected_index()
        run(mails)
        self.list.select_index(index)   # like the Mac: the next mail is chosen

    def trash(self):
        mails = self.chosen(expand=True)
        if not mails:
            return
        if self.model.ask_before_deleting():
            dialog = Adw.AlertDialog(heading=ngettext("E-Mail löschen?", "{n} E-Mails löschen?", len(mails)),
                                     body=_("Sie kommt in den Papierkorb."))
            dialog.add_response("cancel", _("Abbrechen"))
            dialog.add_response("delete", _("Löschen"))
            dialog.set_response_appearance("delete", Adw.ResponseAppearance.DESTRUCTIVE)
            dialog.connect("response", lambda _d, r: r == "delete" and self.act(self.model.trash))
            dialog.present(self)
        else:
            self.act(self.model.trash)

    def unflag(self):
        mails = [m for m in self.chosen(expand=True) if m.header.flagged]
        if mails:
            self.model.toggle_flag(mails)

    def move_to(self, target):
        mails = self.chosen(expand=True)
        if not mails:
            return
        self.model.remember_target(target)
        self.last_target = target
        self.act(lambda ms: self.model.move_to([m for m in ms if m.mailbox != target], target))

    def move_again(self):
        target = getattr(self, "last_target", None)
        if target:
            self.move_to(target)

    def drop_mails(self, payload, box):
        account, target = box
        try:
            keys = json.loads(payload)
        except ValueError:
            return
        mails = [m for m in (self.model.store.get(a, b, u) for a, b, u in keys) if m is not None]
        mails = [m for m in mails if m.account == account and m.mailbox != target]
        if mails:
            self.model.remember_target(target)
            self.model.move_to(mails, target)

    def show_sender(self):
        mails = self.chosen()
        if not mails:
            return
        m = mails[0]
        boxes = self.source.boxes if self.source is not None and self.source.boxes else self.model.inboxes()
        self.source = Source(m.header.sender or m.header.sender_address, tuple(boxes), sender=m.header.sender_address.lower(),
                             key="sender:" + m.header.sender_address.lower())
        self.list.show(self.source, keep_selection=False)

    def ask_new_mailbox(self, account_id):
        entry = Gtk.Entry(placeholder_text=_("Name"), activates_default=True)
        dialog = Adw.AlertDialog(heading=_("Neues Postfach"), extra_child=entry)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("create", _("Anlegen"))
        dialog.set_default_response("create")
        dialog.set_response_appearance("create", Adw.ResponseAppearance.SUGGESTED)
        dialog.connect("response", lambda _d, r: r == "create" and self.model.create_mailbox(account_id, entry.get_text()))
        dialog.present(self)

    def ask_rename_mailbox(self, account_id, name):
        old = self.model.mailbox_title(account_id, name)
        entry = Gtk.Entry(text=old, activates_default=True)
        dialog = Adw.AlertDialog(heading=_("Postfach umbenennen"), extra_child=entry)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("rename", _("Umbenennen"))
        dialog.set_default_response("rename")
        dialog.set_response_appearance("rename", Adw.ResponseAppearance.SUGGESTED)
        dialog.connect("response", lambda _d, r: r == "rename" and self.model.rename_mailbox(account_id, name, entry.get_text()))
        dialog.present(self)

    def ask_delete_mailbox(self, account_id, name):
        dialog = Adw.AlertDialog(heading=_("Postfach löschen?"),
                                 body=_("„{name}“ und alle E-Mails darin werden auf dem Server gelöscht.", name=self.model.mailbox_title(account_id, name)))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("delete", _("Löschen"))
        dialog.set_default_response("cancel")
        dialog.set_response_appearance("delete", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.connect("response", lambda _d, r: r == "delete" and self.model.delete_mailbox(account_id, name))
        dialog.present(self)

    def edit_smart_box(self, box_id):
        from .preferences import RuleEditor
        box = next((b for b in self.model.smart_boxes() if b.id == box_id), None)
        RuleEditor(self, self.model, box, smart=True).present(self)

    # ---------- search (card d3453ff7) ----------

    def focus_search(self):
        self.search_entry.grab_focus()

    def search_changed(self, text):
        if not text.strip():
            self.end_search()
            return
        if self.source is None or self.source.key != "search":
            self.model.search_here = self.source
            self.scope_here.set_label(self.source.title if self.source else _("Aktuelles Postfach"))
            self.scope_all.set_active(True)
        self.model.search.text = text
        self.scope.set_visible(True)
        for button in (self.scope_all, self.scope_here):
            button.set_visible(self.model.search_here is not None)
        self.server_search.set_sensitive(True)
        self.server_search.set_label(_("Auf dem Server suchen"))
        self.source = Source(_("Suche"), (), key="search")
        self.list.show(self.source, keep_selection=False)
        self.sidebar.list.unselect_all()

    def _search_server(self):
        self.server_search.set_sensitive(False)
        self.server_search.set_label(_("Suche auf dem Server …"))

        def done(came):
            self.server_search.set_label(ngettext("{n} weitere gefunden", "{n} weitere gefunden", came) if came else _("Keine weiteren auf dem Server"))
            if self.source is not None and self.source.key == "search":
                self.list.show(self.source, keep_selection=True)
        self.model.search_server(done)

    def _scope(self, everywhere):
        self.model.search.everywhere = everywhere
        if self.source is not None and self.source.key == "search":
            self.list.show(self.source, keep_selection=False)

    def end_search(self):
        if self.source is not None and self.source.key == "search":
            self.model.remember_search(self.model.search.text)
            self.scope.set_visible(False)
            back = self.model.search_here
            self.model.search_here = None
            if back is not None and self.sidebar.select_key(back.key):
                return
            self.refresh_all()

    # ---------- writing ----------

    def reply(self, all_):
        mails = self.chosen()
        if len(mails) != 1:
            return
        m = self.reader.current() or mails[0]
        body = self.reader.current_body()
        if body is not None:
            self.open_compose(self.model.reply_draft(m, body, all_))
        else:
            self.model.body(m, lambda b, _p: self.open_compose(self.model.reply_draft(m, b, all_)))

    def forward(self):
        mails = self.chosen()
        if len(mails) != 1:
            return
        m = self.reader.current() or mails[0]
        self.model.body(m, lambda b, _p: self.open_compose(self.model.forward_draft(m, b)))

    def open_compose(self, d, window_id=None, problem=None):
        if d is None:
            if not self.model.accounts():
                self.show_setup()
            return
        from .compose import ComposeWindow
        win = ComposeWindow(self, self.model, d, window_id=window_id, problem=problem)
        self.compose_windows[win.window_id] = win
        win.connect("close-request", lambda w: self.compose_windows.pop(w.window_id, None) and False)
        win.present()

    def restore_drafts(self):
        """Compose windows that were open when LiMail closed come back as they were."""
        for window_id, d in self.model.open_drafts().items():
            self.open_compose(d, window_id=window_id)

    def undo_send(self):
        """Strg+Z: a mail still waiting to leave first, else the last move (card 2b1e434b) – ⌘Z on the Mac."""
        waiting = self.model.undo_send()
        if waiting:
            window_id, d = waiting
            self.open_compose(d, window_id=window_id)
            return
        self.model.undo_move()

    def _undo_toast(self):
        """After moving, archiving or deleting: what happened, with „Widerrufen“ (card 2b1e434b)."""
        if getattr(self, "undo_toast", None):
            self.undo_toast.dismiss()
            self.undo_toast = None
        title = self.model.undo_title()
        if not title:
            return
        toast = Adw.Toast(title=title, button_label=_("Widerrufen"), timeout=10)   # Apple: about 10 s (Michelle 08.10.)
        toast.connect("button-clicked", lambda *_a: self.model.undo_move())
        toast.connect("dismissed", lambda t: getattr(self, "undo_toast", None) is t and setattr(self, "undo_toast", None))
        self.undo_toast = toast
        self.toasts.add_toast(toast)

    def _pending_toast(self):
        if not self.model.pending_sends:
            if getattr(self, "pending_toast", None):
                self.pending_toast.dismiss()
                self.pending_toast = None
            return
        if getattr(self, "pending_toast", None):
            return
        toast = Adw.Toast(title=_("Wird gesendet …"), button_label=_("Senden widerrufen"), timeout=self.model.undo_seconds() or 1,
                          priority=Adw.ToastPriority.HIGH)
        toast.connect("button-clicked", lambda *_a: self.undo_send())
        toast.connect("dismissed", lambda *_a: setattr(self, "pending_toast", None))
        self.pending_toast = toast
        self.toasts.add_toast(toast)

    def edit_queued(self):
        items = self.list.selected_items()
        if not items or items[0].kind != "queued":
            return
        q = self.model.queued_for(items[0].mail)
        d = self.model.edit_queued(q) if q else None
        if d is not None:
            self.open_compose(d, problem=q.problem)

    def delete_queued(self):
        for item in self.list.selected_items():
            q = self.model.queued_for(item.mail) if item.kind == "queued" else None
            if q is not None:
                self.model.store.unqueue(q.id)
        self.model.changed("sidebar")

    # ---------- links and senders ----------

    def ask_open_link(self, url):
        """Links never open by themselves: the real target first (Apple shows it on hover), then the browser."""
        from urllib.parse import urlparse
        host = urlparse(url).hostname or url
        dialog = Adw.AlertDialog(heading=_("Link öffnen?"), body=_("Ziel: {host}", host=host) + "\n\n" + url[:300])
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("copy", _("Kopieren"))
        dialog.add_response("open", _("Im Browser öffnen"))
        dialog.set_response_appearance("open", Adw.ResponseAppearance.SUGGESTED)

        def answered(_d, response):
            if response == "open":
                Gtk.UriLauncher.new(url).launch(self, None, None)
            elif response == "copy":
                self.get_clipboard().set(url)
        dialog.connect("response", answered)
        dialog.present(self)

    def sender_popover(self, button, mail):
        h = mail.header
        menu = Gio.Menu()
        group = Gio.SimpleActionGroup()

        def add(label, name, run):
            menu.append(label, f"sender.{name}")
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", lambda *_a: run())
            group.add_action(action)
        add(_("Neue E-Mail an {name}", name=h.sender or h.sender_address), "write",
            lambda: self.open_compose(self.model.new_draft(mail, to=h.sender_address)))
        add(_("Adresse kopieren"), "copy", lambda: self.get_clipboard().set(h.sender_address))
        add(_("Von VIP entfernen") if self.model.is_vip(mail) else _("Zu VIP hinzufügen"), "vip", lambda: self.model.toggle_vip(mail))
        add(_("Absender nicht mehr blockieren") if self.model.is_blocked(mail) else _("Absender blockieren"), "block",
            lambda: self.model.set_blocked(mail, not self.model.is_blocked(mail)))
        add(_("Alle E-Mails dieses Absenders"), "all", lambda: (self.list.selection.unselect_all(), self._show_sender_of(mail)))
        button.insert_action_group("sender", group)
        popover = Gtk.PopoverMenu(menu_model=menu)
        popover.set_parent(button)
        popover.connect("closed", lambda p: GLib.idle_add(lambda: p.unparent() and False))
        popover.popup()

    def person_popover(self, widget, mail, address):
        """A recipient clicked in the header (card 0912e71e): write to, copy, VIP, block – for that address."""
        name = self.model.store.name_of(address)
        menu = Gio.Menu()
        group = Gio.SimpleActionGroup()

        def add(label, key, run):
            menu.append(label, f"person.{key}")
            action = Gio.SimpleAction.new(key, None)
            action.connect("activate", lambda *_a: run())
            group.add_action(action)
        add(_("Neue E-Mail an {name}", name=name or address), "write", lambda: self.open_compose(self.model.new_draft(mail, to=address)))
        add(_("Adresse kopieren"), "copy", lambda: self.get_clipboard().set(address))
        add(_("Von VIP entfernen") if self.model.is_vip_address(address) else _("Zu VIP hinzufügen"), "vip",
            lambda: self.model.toggle_vip_address(address, name))
        add(_("Absender nicht mehr blockieren") if self.model.is_blocked_address(address) else _("Absender blockieren"), "block",
            lambda: self.model.set_blocked_address(address, name, not self.model.is_blocked_address(address)))
        widget.insert_action_group("person", group)
        popover = Gtk.PopoverMenu(menu_model=menu)
        popover.set_parent(widget)
        popover.connect("closed", lambda p: GLib.idle_add(lambda: p.unparent() and False))
        popover.popup()

    def _show_sender_of(self, mail):
        self.source = Source(mail.header.sender or mail.header.sender_address, self.model.inboxes(),
                             sender=mail.header.sender_address.lower(), key="sender:" + mail.header.sender_address.lower())
        self.list.show(self.source, keep_selection=False)

    # ---------- Zusammenspiel (card 70d42583) ----------

    def _with_body(self, run):
        m = self.reader.current()
        if m is None:
            mails = self.chosen()
            if not mails:
                return
            m = mails[0]
        self.model.body(m, lambda b, _p: run(m, b))

    def make_event(self):
        """An .ics file the calendar app shows before it keeps anything (LiCal asks, like every calendar)."""
        def run(m, body):
            title, notes, start, all_day, end = handover.event(m, body.plain() if body else m.preview)
            path = private_dir() / f"termin-{m.header.uid}.ics"
            path.write_text(handover.ics(title, notes, start, all_day, end=end), encoding="utf-8")
            hand_out(path)   # card 303374c9: LiCal reads it, then it goes
            Gtk.FileLauncher.new(Gio.File.new_for_path(str(path))).launch(self, None, None)
        self._with_body(run)

    def share_note(self):
        def run(m, body):
            title, text = handover.note(m, body.plain() if body else m.preview)
            self.get_clipboard().set(title + "\n\n" + text)
            self.toasts.add_toast(Adw.Toast(title=_("Als Text kopiert – in LiNotes oder einer anderen App einfügen."), timeout=4))
        self._with_body(run)

    def show_source(self):
        def run(m, _body):
            raw = self.model.store.raw(m.account, m.mailbox, m.header.uid) or b""
            text = Gtk.TextView(editable=False, monospace=True, wrap_mode=Gtk.WrapMode.WORD_CHAR, top_margin=12, left_margin=12,
                                right_margin=12, bottom_margin=12)
            # Folded header lines begin with a space – kept as non-breaking ones, so the wrap does not break there (Michelle 07.10.).
            lines = raw.decode("utf-8", "replace").replace("\r\n", "\n").split("\n")
            text.get_buffer().set_text("\n".join("\u00a0" * (len(l) - len(l.lstrip(" \t"))) + l.lstrip(" \t") for l in lines))
            win = Adw.Window(title=_("Quelltext – {subject}", subject=m.header.subject), default_width=760, default_height=640,
                             transient_for=self)
            view = Adw.ToolbarView(content=Gtk.ScrolledWindow(child=text))
            view.add_top_bar(Adw.HeaderBar())
            win.set_content(view)
            win.present()
        self._with_body(run)

    def print_mail(self):
        def run(m, body):
            from .printing import print_mail
            print_mail(self, m, body)
        self._with_body(run)

    def redirect(self):
        """Mac: E-Mail › Umleiten (Umschalt+⌘E, card f9219d89) – the mail goes on unchanged, its sender stays."""
        mails = self.chosen()
        if len(mails) != 1:
            return
        m = mails[0]
        entry = Gtk.Entry(placeholder_text=_("E-Mail-Adresse"), activates_default=True, input_purpose=Gtk.InputPurpose.EMAIL)
        dialog = Adw.AlertDialog(heading=_("Umleiten"), body=_("„{subject}“ geht unverändert weiter – als Absender bleibt {sender}.",
                                                             subject=m.header.subject or _("Kein Betreff"), sender=m.header.sender_address),
                                 extra_child=entry)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("send", _("Umleiten"))
        dialog.set_response_appearance("send", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("send")

        def answered(_d, response):
            if response == "send" and entry.get_text().strip():
                to = entry.get_text().strip()
                self.model.redirect(m, to, lambda problem: problem is None and self.toasts.add_toast(
                    Adw.Toast(title=_("Umgeleitet an {who}", who=to), timeout=4)))
        dialog.connect("response", answered)
        dialog.present(self)

    def import_mbox(self):
        """Mac: Ablage › Postfächer importieren (card f9219d89) – an mbox file into a new mailbox of the account shown now."""
        account = self.model.default_account(source=self.source)
        if account is None:
            return
        dialog = Gtk.FileDialog(title=_("Postfach importieren"))
        mbox = Gtk.FileFilter(name=_("Postfach (mbox)"))
        mbox.add_pattern("*.mbox")
        mbox.add_pattern("mbox")
        mbox.add_pattern("*")
        filters = Gio.ListStore.new(Gtk.FileFilter)
        filters.append(mbox)
        dialog.set_filters(filters)

        def done(d, result):
            try:
                file = d.open_finish(result)
            except GLib.Error:
                return
            self.model.import_mailbox(account.id, file.get_path(), lambda count, problem: problem is None and self.toasts.add_toast(
                Adw.Toast(title=ngettext("{n} E-Mail importiert", "{n} E-Mails importiert", count), timeout=4)))
        dialog.open(self, None, done)

    def _save_dialog(self, title, name, write):
        """card f9219d89: one save dialog for „Sichern unter …“ and „Als PDF exportieren …“ – [write] gets the Gio.File."""
        dialog = Gtk.FileDialog(title=title, initial_name=name)

        def done(d, result):
            try:
                file = d.save_finish(result)
            except GLib.Error:
                return
            write(file)
        dialog.save(self, None, done)

    @staticmethod
    def _file_name(m, ending):
        import re
        clean = re.sub(r'[\\/:*?"<>|\x00-\x1f]+', " ", m.header.subject or _("Kein Betreff")).strip()[:80] or _("E-Mail")
        return f"{clean}.{ending}"

    def save_mail(self):
        """Mac: Ablage › Sichern unter … – the mail as it came (.eml, opens in any mail program)."""
        def run(m, _body):
            raw = self.model.store.raw(m.account, m.mailbox, m.header.uid)
            if not raw:
                self.toasts.add_toast(Adw.Toast(title=_("Die E-Mail ist noch nicht ganz geladen."), timeout=4))
                return
            self._save_dialog(_("E-Mail sichern"), self._file_name(m, "eml"), lambda file: file.replace_contents(
                raw, None, False, Gio.FileCreateFlags.REPLACE_DESTINATION, None))
        self._with_body(run)

    def export_pdf(self):
        """Mac: Ablage › Als PDF exportieren … – like printing, straight into a PDF."""
        def run(m, body):
            from .printing import print_mail
            self._save_dialog(_("Als PDF exportieren"), self._file_name(m, "pdf"), lambda file: print_mail(self, m, body, pdf=file))
        self._with_body(run)

    # ---------- dialogs ----------

    def show_preferences(self):
        from .preferences import Preferences
        Preferences(self, self.model).present(self)

    def show_newsletter(self):
        from .newsletter_window import NewsletterWindow
        win = getattr(self, "newsletter_window", None)
        if win is None or not win.get_visible():
            win = self.newsletter_window = NewsletterWindow(self, self.model)
            win.set_application(self.app)
        win.present()

    def show_setup(self):
        from .setup import SetupDialog
        SetupDialog(self, self.model).present(self)

    def show_tour(self):
        """The first-start Rundgang again (card 10a5a8ba) – for testing it and for anyone who wants to see it once more."""
        from .help import Tour
        Tour(lambda: None).present(self)

    def show_help(self):
        from .help import show_help
        show_help(self)

    def show_shortcuts(self):
        from .shortcuts import show_shortcuts
        show_shortcuts(self)

    def show_about(self):
        about = Adw.AboutDialog(application_name="LiMail", application_icon="io.github.veritasx1.LiMail", version="0.1b",
                                developer_name="LiSoftware", license_type=Gtk.License.GPL_3_0,
                                comments=_("E-Mail nach dem Vorbild von Apple Mail – ohne KI, ohne Tracking, ohne eigenen Dienst."),
                                website="https://lisoftware.de/limail/", issue_url="https://github.com/veritasX1/LiMail/issues")
        # Rechtliches (card 91b79ccc): what LiMail uses, with the full licence texts – from shared/lizenzen like the phone.
        about.set_copyright("© 2026 LiSoftware")
        data = load_licenses()
        if data:
            texts = data["texts"]
            for lib in data["ubuntu"]:   # only what the Ubuntu app uses (Richard 08.10.); Android shows data["android"]
                if lib["text"] and lib["text"] in texts and texts[lib["text"]].strip():
                    about.add_legal_section(lib["name"], " · ".join(part for part in (lib["version"], lib["license"]) if part), Gtk.License.CUSTOM, GLib.markup_escape_text(texts[lib["text"]]))
                else:
                    about.add_legal_section(lib["name"], " · ".join(part for part in (lib["version"], lib["license"]) if part), Gtk.License.UNKNOWN, None)
        about.present(self)

    def on_close(self, _window):
        self.model.store.close()
        return False
