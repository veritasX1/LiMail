"""The message list (card ba83cec1) like Mail on the Mac: sender (bold while unread), date, subject, preview lines, blue
dot, VIP star, flag in its colour, paperclip, answered and forwarded arrows, muted bell, conversation count. A ListView, so it stays
quick with many thousands of mails; several rows can be chosen (Umschalt/Strg) and dragged onto a mailbox."""

import json

import gi

gi.require_version("Gtk", "4.0")
from gi.repository import Gdk, Gio, GLib, GObject, Gtk, Pango

from . import theme
from .i18n import _, ngettext
from .mail import category as categories
from .model import FILTERS
from .sidebar import DRAG_PREFIX


class Item(GObject.Object):
    def __init__(self, mail, count, kind):
        super().__init__()
        self.mail, self.count, self.kind = mail, count, kind


def signature(mail, count, kind):
    """Everything a row shows of its mail – rows with the same signature stay as they are when the list is filled again."""
    return (kind, count) if mail is None else (kind, count, mail.key, mail.header, mail.preview, mail.remind_at)


def highlight(text, words):
    """The search words marked yellow (as the Mac does), the rest escaped."""
    from gi.repository import GLib as _GLib
    if not words or not text:
        return _GLib.markup_escape_text(text or "")
    import re
    pattern = re.compile("|".join(r"(?<!\w)" + re.escape(w) for w in sorted(words, key=len, reverse=True)), re.IGNORECASE)
    out, pos = [], 0
    for m in pattern.finditer(text):
        out.append(_GLib.markup_escape_text(text[pos:m.start()]))
        out.append('<span background="#ffd60a80">' + _GLib.markup_escape_text(m.group(0)) + "</span>")
        pos = m.end()
    out.append(_GLib.markup_escape_text(text[pos:]))
    return "".join(out)


class RowWidget(Gtk.Box):
    def __init__(self, owner):
        super().__init__(css_classes=["limail-row"], spacing=4)
        self.owner = owner
        self.item = None
        # The gutter like Mail on the Mac (macOS 15, card ba83cec1): the blue dot while unread, below it the reply or
        # forward arrow – read, the arrow moves up into the dot's place.
        self.dot = Gtk.Box(css_classes=["limail-dot"], valign=Gtk.Align.START, halign=Gtk.Align.CENTER)
        self.arrow = Gtk.Image(pixel_size=11, css_classes=["limail-dim", "limail-gutter-arrow"], halign=Gtk.Align.CENTER)
        dot_column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, width_request=18, halign=Gtk.Align.CENTER, spacing=6)
        dot_column.append(self.dot)
        dot_column.append(self.arrow)
        self.append(dot_column)
        column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1, hexpand=True)
        top = Gtk.Box(spacing=5)
        self.vip = Gtk.Image(icon_name="starred-symbolic", pixel_size=12, css_classes=["limail-dim"])
        self.sender = Gtk.Label(xalign=0, hexpand=True, ellipsize=Pango.EllipsizeMode.END, css_classes=["limail-sender"])
        self.icons = Gtk.Box(spacing=4)
        self.date = Gtk.Label(css_classes=["limail-date"])
        for w in (self.vip, self.sender, self.icons, self.date):
            top.append(w)
        self.where = Gtk.Label(css_classes=["limail-date"], ellipsize=Pango.EllipsizeMode.END, max_width_chars=22)
        top.insert_child_after(self.where, self.icons)
        self.heading = Gtk.Label(xalign=0, css_classes=["limail-section"], visible=False)
        middle = Gtk.Box(spacing=6)
        self.tag = Gtk.Label(css_classes=["limail-tag"])
        self.tocc = Gtk.Label(css_classes=["limail-date"], visible=False)   # „An“/„Kopie“ (card 2aa72fd5)
        self.subject = Gtk.Label(xalign=0, hexpand=True, ellipsize=Pango.EllipsizeMode.END, css_classes=["limail-subject"])
        # Right in the subject line like the Mac: flag, paperclip, the conversation's count „20 ⓘ›“ in blue.
        self.marks = Gtk.Box(spacing=5, valign=Gtk.Align.CENTER)
        self.badge = Gtk.Box(spacing=3, css_classes=["limail-count-badge"], valign=Gtk.Align.CENTER)
        self.badge_label = Gtk.Label()
        self.badge.append(self.badge_label)
        self.badge.append(Gtk.Image(icon_name="go-next-symbolic", pixel_size=8, css_classes=["limail-count-chevron"],
                                    valign=Gtk.Align.CENTER, halign=Gtk.Align.CENTER))
        for w in (self.tocc, self.tag, self.subject, self.marks, self.badge):
            middle.append(w)
        self.preview = Gtk.Label(xalign=0, yalign=0, wrap=True, wrap_mode=Pango.WrapMode.WORD_CHAR, ellipsize=Pango.EllipsizeMode.END,
                                 css_classes=["limail-preview"], max_width_chars=10)
        column.append(self.heading)
        column.append(top)
        column.append(middle)
        column.append(self.preview)
        # The line between rows starts at the text and ends with it, like the Mac – not across the dot's column.
        self.separator = Gtk.Separator(css_classes=["limail-row-line"], margin_top=8)
        column.append(self.separator)
        self.append(column)
        self.parts = (dot_column, top, middle)
        drag = Gtk.DragSource(actions=Gdk.DragAction.MOVE)
        drag.connect("prepare", self._prepare)
        self.add_controller(drag)

    def bind(self, item):
        self.item = item
        heading = item.kind.startswith("heading:")
        self.heading.set_visible(heading)
        for part in self.parts:
            part.set_visible(not heading)
        if heading:
            self.heading.set_label(item.kind.split(":", 1)[1])
            self.preview.set_visible(False)
            return
        m, h = item.mail, item.mail.header
        model = self.owner.model
        self.dot.set_visible(not h.seen)
        arrow = "limail-reply-symbolic" if h.answered else "limail-forward-symbolic" if h.forwarded else None
        self.arrow.set_visible(arrow is not None)
        if arrow:
            self.arrow.set_from_icon_name(arrow)
        self.vip.set_visible(model.is_vip(m))
        sent_box = model.role_of(m.account, m.mailbox) in ("SENT", "DRAFTS")
        who = ", ".join(h.to) if sent_box and h.to else (h.sender or h.sender_address or _("Unbekannt"))
        marks = self.owner.highlight_words()
        self.sender.set_markup(highlight(who if item.kind != "sender" else (h.sender or h.sender_address), marks))
        # Several mailboxes in one list (Alle Eingänge, Suche, Intelligente Postfächer): where each mail lives, like the Mac.
        if self.owner.mixed():
            name = model.mailbox_title(m.account, m.mailbox) if m.mailbox else ""
            if len(model.accounts()) > 1:
                account = model.store.account(m.account)
                name = f"{name} – {account.label}" if account else name
            self.where.set_label(name)
            self.where.set_visible(bool(name))
        else:
            self.where.set_visible(False)
        if h.seen:
            self.sender.add_css_class("read")
        else:
            self.sender.remove_css_class("read")
        # Apple (card f9219d89): Spam, der im Eingang bleibt, ist braun hervorgehoben; ein blockierter Absender trägt das Zeichen.
        junk = model.spam_marked(m)
        for label in (self.sender, self.subject):
            (label.add_css_class if junk else label.remove_css_class)("junk")
        self.date.set_label(theme.list_date(m.remind_at if m.remind_at and m.remind_at <= model.clock() else h.date))
        while (child := self.icons.get_first_child()) is not None:
            self.icons.remove(child)
        if model.blocked_marked(m):
            blocked = Gtk.Image(icon_name="limail-blocked-symbolic", pixel_size=11, css_classes=["limail-dim"])
            blocked.update_property([Gtk.AccessibleProperty.LABEL], [_("Blockiert")])
            self.icons.append(blocked)
        if model.is_watched(m):
            bell = Gtk.Image(icon_name="limail-bell-symbolic", pixel_size=11, css_classes=["limail-dim"])
            bell.update_property([Gtk.AccessibleProperty.LABEL], [_("Mitteilungen an")])   # like Android (card 5a571c1b)
            self.icons.append(bell)
        if model.is_muted(m):
            self.icons.append(Gtk.Image(icon_name="limail-mute-symbolic", pixel_size=11, css_classes=["limail-dim"]))
        if m.remind_at:
            self.icons.append(Gtk.Image(icon_name="limail-remind-symbolic", pixel_size=11, css_classes=["limail-dim"]))
        while (child := self.marks.get_first_child()) is not None:
            self.marks.remove(child)
        if h.flagged:
            flag = Gtk.Image(icon_name="limail-flag-symbolic", pixel_size=12)
            provider = Gtk.CssProvider()
            provider.load_from_string(f"image {{ color: {theme.flag_color(h.flag_color)}; }}")
            flag.get_style_context().add_provider(provider, Gtk.STYLE_PROVIDER_PRIORITY_USER)
            self.marks.append(flag)
        if h.attachments:
            self.marks.append(Gtk.Image(icon_name="limail-attach-symbolic", pixel_size=12, css_classes=["limail-dim"]))
        self.marks.set_visible(self.marks.get_first_child() is not None)
        mark = model.to_cc_mark(m)
        self.tocc.set_label(mark or "")
        self.tocc.set_visible(bool(mark))
        self.tag.remove_css_class("follow")
        self.tag.remove_css_class("important")
        if item.kind in ("follow", "important"):
            self.tag.set_label(_("Nachfassen") if item.kind == "follow" else _("Wichtig"))
            self.tag.add_css_class(item.kind)
            self.tag.set_visible(True)
        else:
            self.tag.set_visible(False)
        if item.kind == "sender":
            self.subject.set_markup(highlight(ngettext("{n} E-Mail", "{n} E-Mails", item.count) + " · " + (h.subject or _("Kein Betreff")), marks))
            self.badge.set_visible(False)
        else:
            self.subject.set_markup(highlight(h.subject or _("Kein Betreff"), marks))
            self.badge_label.set_label(str(item.count))
            self.badge.set_visible(item.count > 1)
        lines = model.preview_lines()
        self.preview.set_visible(lines > 0 and bool(m.preview))
        self.preview.set_lines(max(lines, 1))
        self.preview.set_markup(highlight(m.preview, marks))
        self.update_property([Gtk.AccessibleProperty.LABEL],
                             [", ".join(x for x in ((_("Ungelesen") if not h.seen else ""), who, h.subject, theme.list_date(h.date),
                                                _("Beantwortet") if h.answered else "", _("Weitergeleitet") if h.forwarded else "",
                                                m.preview) if x)])

    def _prepare(self, source, _x, _y):
        if self.item is None or self.item.mail is None:
            return None
        if self.item.kind == "queued":
            return None
        mails = self.owner.selected_mails()
        if not any(x.key == self.item.mail.key for x in mails):
            mails = [self.item.mail]
        mails = self.owner.model.expand(mails)
        payload = DRAG_PREFIX + json.dumps([[m.account, m.mailbox, m.header.uid] for m in mails])
        return Gdk.ContentProvider.new_for_value(GObject.Value(GObject.TYPE_STRING, payload))


class MessageList(Gtk.Box):
    def __init__(self, model, on_selection, on_activate, context_menu):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, css_classes=["limail-content"], width_request=300)
        self.model = model
        self.on_selection, self.on_activate, self.context_menu = on_selection, on_activate, context_menu
        self.source = None
        self._signatures = []   # what each row of the list shows now (see show)
        self._context = None

        header = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, css_classes=["limail-list-header"])
        self.title = Gtk.Label(xalign=0, css_classes=["limail-list-title"], ellipsize=Pango.EllipsizeMode.END)
        self.subtitle = Gtk.Label(xalign=0, css_classes=["limail-list-subtitle"])
        header.append(self.title)
        header.append(self.subtitle)
        self.append(header)
        self.header_box = header

        self.categories = Gtk.Box(spacing=6, css_classes=["limail-categories"])
        self.category_buttons = {}
        group = None
        for c in categories.ALL:
            button = Gtk.ToggleButton(label=model.category_label(c), css_classes=["limail-category"], group=group)
            group = group or button
            button.connect("toggled", lambda b, c=c: b.get_active() and self._set_category(c))
            self.categories.append(button)
            self.category_buttons[c] = button
        everything = Gtk.ToggleButton(label=_("Alle E-Mails"), css_classes=["limail-category"], group=group)
        everything.connect("toggled", lambda b: b.get_active() and self._set_category(None))
        self.categories.append(everything)
        self.category_buttons[None] = everything
        self.append(self.categories)

        self.filterbar = Gtk.MenuButton(css_classes=["flat", "limail-filterbar"], halign=Gtk.Align.START)
        self.filterbar.set_popover(self._filter_popover())
        self.append(self.filterbar)

        self.store = Gio.ListStore(item_type=Item)
        self.selection = Gtk.MultiSelection(model=self.store)
        self.selection.connect("selection-changed", lambda *_a: self._selection_changed())
        factory = Gtk.SignalListItemFactory()
        factory.connect("setup", lambda _f, li: li.set_child(RowWidget(self)))
        factory.connect("bind", lambda _f, li: li.get_child().bind(li.get_item()))
        self.view = Gtk.ListView(model=self.selection, factory=factory, css_classes=["limail-list"], vexpand=True)
        self.view.connect("activate", lambda _v, pos: self.on_activate(self.store.get_item(pos)))
        click = Gtk.GestureClick(button=3)
        click.connect("pressed", self._right_click)
        self.view.add_controller(click)
        self.scroller = Gtk.ScrolledWindow(child=self.view, vexpand=True, hscrollbar_policy=Gtk.PolicyType.NEVER)
        # Ältere E-Mails nachladen (card c26feba4): near the end of the list the next ones come by themselves, like Apple.
        self.scroller.get_vadjustment().connect("value-changed", self._near_end)
        self.empty = Gtk.Label(label=_("Keine E-Mails"), css_classes=["limail-empty"], vexpand=True)
        self.older = Gtk.Box(spacing=8, halign=Gtk.Align.CENTER, margin_top=6, margin_bottom=6, visible=False)
        self.older.append(Gtk.Spinner(spinning=True))
        self.older.append(Gtk.Label(label=_("Ältere E-Mails werden geladen …"), css_classes=["limail-date"]))
        listing = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        listing.append(self.scroller)
        listing.append(self.older)
        self.stack = Gtk.Stack()
        self.stack.add_named(listing, "list")
        self.stack.add_named(self.empty, "empty")
        self.append(self.stack)
        self._suspend = False

    def _near_end(self, adj):
        if self.source is not None and adj.get_upper() > adj.get_page_size() \
                and adj.get_value() + adj.get_page_size() >= adj.get_upper() - adj.get_page_size() * 0.5:
            self.model.load_older(self.source)

    def use_header(self, title, subtitle):
        """The Mac shows the mailbox's name and counts in the toolbar: the window hands its labels over."""
        self.header_box.set_visible(False)
        self.title, self.subtitle = title, subtitle

    def mixed(self):
        s = self.source
        return s is not None and (s.key == "search" or not s.is_plain or len(s.boxes) > 1)

    def highlight_words(self):
        return self.model.search_words() if self.source is not None and self.source.key == "search" else []

    # ---------- filling ----------

    def show(self, source, keep_selection=True):
        changed_source = self.source is None or source is None or self.source.key != source.key
        self.source = source
        before = [] if changed_source or not keep_selection else self.selected_mails()
        selected = {self._ident(m) for m in before}
        rows = [] if source is None else self.model.rows(source)
        selectable = [r for r in rows if not r[2].startswith("heading:")]
        self._suspend = True
        if not selected:
            self.selection.unselect_all()
        # Card ba83cec1 (50 000 mails): only the rows that changed are made anew – the same start and end stay. Before, every
        # refresh (one mail read, the next page at the end) rebuilt thousands of rows and the picture stood for a second.
        new = [signature(*r) for r in rows]
        context = self._row_context()
        old = self._signatures if self._context == context else []   # VIP, mute, search words …: all anew
        self._context = context
        start, n_old, n_new = 0, len(old), len(new)
        if not old:
            n_old = self.store.get_n_items()
        while start < len(old) and start < n_new and old[start] == new[start]:
            start += 1
        end = 0
        while old and end < n_old - start and end < n_new - start and old[n_old - 1 - end] == new[n_new - 1 - end]:
            end += 1
        self.store.splice(start, n_old - start - end, [Item(*r) for r in rows[start:n_new - end]])
        self._signatures = new
        items = [self.store.get_item(i) for i in range(n_new)] if selected else ()
        first_selected = None
        for i, item in enumerate(items):
            if item.mail is not None and self._ident(item.mail) in selected:
                self.selection.select_item(i, False)
                first_selected = first_selected if first_selected is not None else i
        self._suspend = False
        self.stack.set_visible_child_name("list" if selectable else "empty")
        if source is not None and source.outbox:
            self.empty.set_label(_("Der Postausgang ist leer."))
        elif self.model.filter_on:
            self.empty.set_label(_("Keine E-Mails passen zum Filter."))
        else:
            self.empty.set_label(_("Keine E-Mails"))
        self._header()
        self.older.set_visible(getattr(self.model, "loading_older", False))
        if changed_source:
            self.view.scroll_to(0, Gtk.ListScrollFlags.NONE, None) if rows else None
            self._selection_changed()
        elif selected and first_selected is None:
            self._selection_changed()   # the chosen mail is gone (moved, deleted)
        elif {m.key for m in before} != {m.key for m in self.selected_mails()}:
            self._selection_changed()   # same conversation, a newer mail stands for it now: show that one too

    def _row_context(self):
        """What every row shows besides its own mail – when any of it changed, all rows are made anew."""
        store = self.model.store
        return (self.source.key if self.source else None, tuple(sorted(store.vips())), tuple(sorted(store.muted())),
                tuple(sorted(store.watched())), tuple(self.highlight_words()), self.mixed(), self.model.preview_lines(),
                store.setting("kennzeichnung_an_kopie"), len(self.model.accounts()), theme.list_date(self.model.clock()),
                store.spam_stand())   # Spam braun, Blockiert-Zeichen (card f9219d89)

    def _ident(self, mail):
        """What a row stands for: in conversation view its whole thread – a new answer makes another mail the row's
        representative, the selection must stay (Richard 07.10., card df8aaef7)."""
        if self.model.by_conversation() and mail.header.thread:
            return ("thread", mail.account, mail.header.thread)
        return mail.key

    def _header(self):
        source, model = self.source, self.model
        if source is None:
            self.title.set_label("")
            self.subtitle.set_label("")
            self.categories.set_visible(False)
            self.filterbar.set_visible(False)
            return
        title = source.title
        if model.categories_on() and model.is_inbox_list(source) and model.category:
            title = f"{source.title} · {model.category_label(model.category)}"
        self.title.set_label(title)
        if source.key == "search":
            mails = list({r[0].key: r[0] for r in model.rows(source) if r[2] == "mail"}.values())
        else:
            mails = model.mails(source) if not source.outbox else []
        unread = sum(1 for m in mails if not m.header.seen)
        if source.key == "search":
            where = _("Alle Postfächer") if model.search.everywhere or model.search_here is None else model.search_here.title
            text = where + ", " + ngettext("{n} Treffer", "{n} Treffer", len(mails))
        elif source.outbox:
            text = ngettext("{n} E-Mail wartet", "{n} E-Mails warten", len(model.store.outbox()))
        else:
            text = ngettext("{n} E-Mail", "{n} E-Mails", len(mails))
            if unread:
                text += ", " + ngettext("{n} ungelesen", "{n} ungelesen", unread)
        self.subtitle.set_label(text)
        show_categories = model.categories_on() and model.is_inbox_list(source)
        self.categories.set_visible(show_categories)
        if show_categories:
            self.category_buttons[model.category].set_active(True)
        self.filterbar.set_visible(model.filter_on)
        self.filterbar.set_label(_("Gefiltert nach: {what}", what=", ".join(model.filter_label(f) for f in FILTERS if f in model.filters)))

    def _set_category(self, c):
        if self.model.category != c:
            self.model.category = c
            self.show(self.source, keep_selection=False)

    def _filter_popover(self):
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, margin_top=8, margin_bottom=8, margin_start=8, margin_end=8)
        box.append(Gtk.Label(label=_("Gefiltert nach"), xalign=0, css_classes=["heading"], margin_bottom=4))
        self.filter_checks = {}
        for f in FILTERS:
            check = Gtk.CheckButton(label=self.model.filter_label(f))
            check.connect("toggled", lambda c, f=f: self._filter_toggled(f, c.get_active()))
            box.append(check)
            self.filter_checks[f] = check
        popover = Gtk.Popover(child=box)
        popover.connect("show", lambda *_a: self._sync_filter_checks())
        return popover

    def _sync_filter_checks(self):
        self._syncing = True
        for f, check in self.filter_checks.items():
            check.set_active(f in self.model.filters)
        self._syncing = False

    def _filter_toggled(self, f, on):
        if getattr(self, "_syncing", False):
            return
        self.model.set_filter(f, on)

    # ---------- selection ----------

    def selected_items(self):
        bits = self.selection.get_selection()
        out = []
        for i in range(bits.get_size()):
            item = self.store.get_item(bits.get_nth(i))
            if item is not None and not item.kind.startswith("heading:"):
                out.append(item)
        return out

    def selected_mails(self):
        return [item.mail for item in self.selected_items()]

    def _selection_changed(self):
        if not self._suspend:
            self.on_selection(self.selected_items())

    def select_index(self, index):
        n = self.store.get_n_items()
        if n == 0:
            return
        index = max(0, min(n - 1, index))
        self.selection.select_item(index, True)
        self.view.scroll_to(index, Gtk.ListScrollFlags.FOCUS, None)

    def selected_index(self):
        bits = self.selection.get_selection()
        return bits.get_nth(0) if bits.get_size() else -1

    def select_all(self):
        self.selection.select_all()

    def _right_click(self, gesture, _n, x, y):
        picked = self.view.pick(x, y, Gtk.PickFlags.DEFAULT)
        while picked is not None and not isinstance(picked, RowWidget):
            picked = picked.get_parent()
        if picked is None or picked.item is None or picked.item.mail is None:
            return
        if not any(m.key == picked.item.mail.key for m in self.selected_mails()):
            for i in range(self.store.get_n_items()):
                if self.store.get_item(i) is picked.item:
                    self.selection.select_item(i, True)
                    break
        menu = self.context_menu()
        if menu is None:
            return
        popover = Gtk.PopoverMenu(menu_model=menu, has_arrow=False)
        popover.set_parent(self.view)
        popover.set_pointing_to(Gdk.Rectangle(x=int(x), y=int(y), width=1, height=1))
        popover.connect("closed", lambda p: GLib.idle_add(lambda: p.unparent() and False))
        popover.popup()
