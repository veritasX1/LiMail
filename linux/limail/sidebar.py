"""The sidebar like Mail on the Mac (card f249ef20): Favoriten, Intelligente Postfächer, Postausgang, then every account
with its mailboxes; unread counts in grey on the right. Mails dragged onto a mailbox move there."""

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, GLib, GObject, Gtk

from .i18n import _, ngettext
from .mail.client import ARCHIVE, DRAFTS, INBOX, JUNK, OTHER, SENT, TRASH
from .model import ROLE_ORDER, Source, role_title
ROLE_ICONS = {INBOX: "limail-inbox-symbolic", DRAFTS: "limail-drafts-symbolic", SENT: "limail-send-symbolic",
              JUNK: "limail-junk-symbolic", TRASH: "limail-trash-symbolic", ARCHIVE: "limail-archive-symbolic",
              OTHER: "folder-symbolic"}
FAVORITE_ICONS = {"ALL_INBOXES": "limail-inboxes-symbolic", "VIP": "starred-symbolic", "UNREAD": "mail-unread-symbolic",
                  "FLAGGED": "limail-flag-symbolic", "TODAY": "x-office-calendar-symbolic", "ATTACHMENTS": "limail-attach-symbolic",
                  "TO_ME": "avatar-default-symbolic", "REMIND": "limail-remind-symbolic"}
DRAG_PREFIX = "limail-mails:"


class Row(Gtk.ListBoxRow):
    def __init__(self, source, icon, title, count=0, indent=0):
        super().__init__()
        self.source = source
        box = Gtk.Box(spacing=8, margin_start=indent)
        image = Gtk.Image(icon_name=icon, css_classes=["limail-box-icon"])
        box.append(image)
        self.label = Gtk.Label(label=title, xalign=0, hexpand=True, ellipsize=3)
        box.append(self.label)
        self.count = Gtk.Label(label=str(count) if count else "", css_classes=["limail-count"])
        box.append(self.count)
        self.set_child(box)
        self.update_property([Gtk.AccessibleProperty.LABEL],
                             [title + (", " + _("{n} ungelesen", n=count) if count else "")])


class Sidebar(Gtk.Box):
    def __init__(self, model, on_select, on_drop, on_new_mailbox, on_edit_smart, on_rename_mailbox=None, on_delete_mailbox=None):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, css_classes=["limail-sidebar"], width_request=220)
        self.model = model
        self.on_select, self.on_drop, self.on_new_mailbox, self.on_edit_smart = on_select, on_drop, on_new_mailbox, on_edit_smart
        self.on_rename_mailbox, self.on_delete_mailbox = on_rename_mailbox, on_delete_mailbox
        self.list = Gtk.ListBox(selection_mode=Gtk.SelectionMode.SINGLE, activate_on_single_click=True)
        self.list.connect("row-selected", self._selected)
        self.list.set_header_func(self._header)
        scroller = Gtk.ScrolledWindow(child=self.list, vexpand=True, hscrollbar_policy=Gtk.PolicyType.NEVER)
        self.append(scroller)
        self.status = Gtk.Label(xalign=0, css_classes=["limail-sidebar-status"], ellipsize=3)
        self.append(self.status)
        self.headings = {}
        self.current_key = None
        self._filling = False
        menu = Gtk.GestureClick(button=3)
        menu.connect("pressed", self._context)
        self.list.add_controller(menu)

    # ---------- filling ----------

    def _header(self, row, before):
        title = self.headings.get(row)
        if title:
            row.set_header(Gtk.Label(label=title, xalign=0, css_classes=["limail-sidebar-heading"]))
        else:
            row.set_header(None)

    def refresh(self):
        self._filling = True
        while (child := self.list.get_first_child()) is not None:
            self.list.remove(child)
        self.headings = {}
        model = self.model
        rows = []

        def add(row, heading=None):
            if heading:
                self.headings[row] = heading
            self.list.append(row)
            rows.append(row)
            self._droppable(row)

        first = True
        for f, on in model.favorites():
            if not on:
                continue
            source = model.favorite_source(f)
            add(Row(source, FAVORITE_ICONS[f], model.favorite_title(f), model.unread_count(source)), _("Favoriten") if first else None)
            first = False
            if f == "ALL_INBOXES" and len(model.enabled_accounts()) > 1:
                for a in model.enabled_accounts():
                    for b in model.store.mailboxes(a.id):
                        if b.role == INBOX:
                            s = model.mailbox_source(a.id, b.name, a.name)
                            add(Row(s, "limail-inbox-symbolic", a.label, model.unread_count(s), indent=16))
        first = True
        for box in model.smart_boxes():
            source = model.smart_box_source(box)
            add(Row(source, "folder-saved-search-symbolic", box.name or _("Ohne Namen")), _("Intelligente Postfächer") if first else None)
            first = False
        queued = len(model.store.outbox())
        if queued:
            add(Row(Source(_("Postausgang"), (), outbox=True, key="outbox"), "mail-send-symbolic", _("Postausgang"), queued))
        for account in model.accounts():
            boxes = sorted(model.store.mailboxes(account.id), key=lambda b: (ROLE_ORDER.get(b.role, 9), b.name.lower()))
            heading = account.label if account.enabled else _("{name} (aus)", name=account.label)
            if not boxes:
                row = Row(Source(account.label, (), key=f"account:{account.id}"), "content-loading-symbolic", _("Wird geladen …"))
                row.set_selectable(False)
                add(row, heading)
                continue
            for i, b in enumerate(boxes):
                title = model.mailbox_title(account.id, b.name)
                depth = b.name.count("/") + (b.name.count(".") if b.name.upper().startswith("INBOX.") else 0)
                source = model.mailbox_source(account.id, b.name)
                add(Row(source, ROLE_ICONS.get(b.role, "folder-symbolic"), title, model.unread_count(source), indent=min(depth, 3) * 14),
                    heading if i == 0 else None)
        self.list.invalidate_headers()
        # Keep the selection where it was (by key), else the first row.
        target = next((r for r in rows if r.source.key == self.current_key), None) or (rows[0] if rows else None)
        if target is not None and target.get_selectable():
            self.list.select_row(target)
            if getattr(self, "_delivered", None) is None:
                self._delivered = target.source.key
        self._filling = False
        return target.source if target is not None else None

    def update_counts(self):
        row = self.list.get_first_child()
        while row is not None:
            if isinstance(row, Row) and row.source.boxes is not None:
                n = self.model.unread_count(row.source)
                row.count.set_label(str(n) if n else "")
            row = row.get_next_sibling()

    def select_key(self, key):
        row = self.list.get_first_child()
        while row is not None:
            if isinstance(row, Row) and row.source.key == key:
                self.list.select_row(row)
                return True
            row = row.get_next_sibling()
        return False

    def selected_source(self):
        row = self.list.get_selected_row()
        return row.source if row is not None else None

    def _selected(self, _list, row):
        if row is None or self._filling:
            if row is not None:
                self.current_key = row.source.key
            return
        # GTK announces the same row again after the list was rebuilt; only a different mailbox is news.
        if row.source.key == self.current_key and getattr(self, "_delivered", None) == row.source.key:
            return
        self.current_key = self._delivered = row.source.key
        self.on_select(row.source)

    # ---------- dropping mails on a mailbox ----------

    def _droppable(self, row):
        boxes = row.source.boxes
        if len(boxes) != 1 or not row.source.is_plain:
            return
        target = Gtk.DropTarget.new(GObject.TYPE_STRING, Gdk.DragAction.MOVE)
        target.connect("enter", lambda *_a: (row.add_css_class("limail-drop-target"), Gdk.DragAction.MOVE)[1])
        target.connect("leave", lambda *_a: row.remove_css_class("limail-drop-target"))

        def dropped(_t, value, _x, _y):
            row.remove_css_class("limail-drop-target")
            if not isinstance(value, str) or not value.startswith(DRAG_PREFIX):
                return False
            self.on_drop(value[len(DRAG_PREFIX):], boxes[0])
            return True
        target.connect("drop", dropped)
        row.add_controller(target)

    # ---------- right click ----------

    def ask_export(self, account_id, name, title):
        dialog = Gtk.FileDialog(title=_("Postfach exportieren"), initial_name=f"{title}.mbox")
        window = self.get_root()

        def done(d, result):
            try:
                file = d.save_finish(result)
            except GLib.Error:
                return
            self.model.export_mailbox(account_id, name, file.get_path(), lambda count, problem: problem is None and hasattr(window, "toasts")
                                      and window.toasts.add_toast(Adw.Toast(title=ngettext("{n} E-Mail exportiert", "{n} E-Mails exportiert", count), timeout=4)))
        dialog.save(window, None, done)

    def ask_erase(self, account_id, name, role):
        count = next((b.total for b in self.model.store.mailboxes(account_id) if b.name == name), 0)
        heading = _("Objekte im Papierkorb endgültig löschen?") if role == TRASH else _("Spam endgültig löschen?")
        body = ngettext("{n} E-Mail wird auf dem Server gelöscht und lässt sich nicht wiederherstellen.",
                        "{n} E-Mails werden auf dem Server gelöscht und lassen sich nicht wiederherstellen.", count)
        dialog = Adw.AlertDialog(heading=heading, body=body)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("erase", _("Endgültig löschen"))
        dialog.set_response_appearance("erase", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.set_default_response("cancel")
        dialog.connect("response", lambda _d, r: r == "erase" and self.model.empty_mailbox(account_id, name))
        dialog.present(self)

    def _context(self, gesture, _n, x, y):
        row = self.list.get_row_at_y(int(y))
        if not isinstance(row, Row):
            return
        menu = Gio.Menu()
        group = Gio.SimpleActionGroup()
        boxes = list(row.source.boxes) if row.source.is_plain else []
        if boxes:
            # Mac (card f9219d89): „Alle als gelesen markieren“ – also for „Alle Eingänge“.
            first = Gio.Menu()
            first.append(_("Alle Nachrichten als gelesen markieren"), "side.all-read")
            menu.append_section(None, first)
            action = Gio.SimpleAction.new("all-read", None)
            action.connect("activate", lambda *_a: self.model.mark_all_read(boxes))
            action.set_enabled(any(self.model.store.unread(a, n) for a, n in boxes))
            group.add_action(action)
        if row.source.smart_box:
            menu.append(_("Intelligentes Postfach bearbeiten …"), "side.edit")
            action = Gio.SimpleAction.new("edit", None)
            action.connect("activate", lambda *_a: self.on_edit_smart(row.source.smart_box))
            group.add_action(action)
        if len(row.source.boxes) == 1 and row.source.is_plain:
            menu.append(_("Neues Postfach …"), "side.new")
            action = Gio.SimpleAction.new("new", None)
            action.connect("activate", lambda *_a: self.on_new_mailbox(row.source.boxes[0][0]))
            group.add_action(action)
            account_id, name = row.source.boxes[0]
            role = self.model.role_of(account_id, name)
            menu.append(_("Postfach exportieren …"), "side.export")   # Mac: Postfach exportieren (mbox, card f9219d89)
            action = Gio.SimpleAction.new("export", None)
            action.connect("activate", lambda *_a: self.ask_export(account_id, name, row.source.title))
            group.add_action(action)
            if role in (TRASH, JUNK):
                # Apple (card f9219d89): Papierkorb „Objekte endgültig löschen“, Spam „Spam löschen“ – auf dem Server.
                section = Gio.Menu()
                section.append(_("Objekte endgültig löschen …") if role == TRASH else _("Spam löschen …"), "side.erase")
                menu.append_section(None, section)
                action = Gio.SimpleAction.new("erase", None)
                action.connect("activate", lambda *_a: self.ask_erase(account_id, name, role))
                group.add_action(action)
            if role == OTHER:
                # Like the Mac: an own mailbox can be renamed or deleted (card 7592e633); the standard ones cannot.
                section = Gio.Menu()
                section.append(_("Postfach umbenennen …"), "side.rename")
                section.append(_("Postfach löschen …"), "side.delete")
                menu.append_section(None, section)
                for key, handler in (("rename", self.on_rename_mailbox), ("delete", self.on_delete_mailbox)):
                    action = Gio.SimpleAction.new(key, None)
                    action.connect("activate", lambda *_a, h=handler: h(account_id, name))
                    group.add_action(action)
        if menu.get_n_items() == 0:
            return
        self.insert_action_group("side", group)
        popover = Gtk.PopoverMenu(menu_model=menu, has_arrow=False)
        popover.set_parent(self.list)
        popover.set_pointing_to(Gdk.Rectangle(x=int(x), y=int(y), width=1, height=1))
        popover.connect("closed", lambda p: GLib.idle_add(lambda: p.unparent() and False))
        popover.popup()
