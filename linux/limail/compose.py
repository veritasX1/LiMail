"""The compose window like Mail on the Mac (cards b78b1a60, 2896be5c, 4d70046d, c75ced07): An, Kopie, (Blindkopie), Betreff,
Von; the text with the "Aa" bar (fett, kursiv, unterstrichen, Aufzählung, Nummerierung); attachments by button or by dragging files in.
Every change is kept in the encrypted database at once – closing LiMail mid-sentence loses nothing. Closing the window
asks like Apple: Entwurf sichern, Löschen, Abbrechen."""

import html as htmllib
import mimetypes
import re
import uuid

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("Graphene", "1.0")
from gi.repository import Adw, Gdk, Gio, GLib, Graphene, Gtk, Pango

from . import spelling, theme
from .i18n import _
from .mail import draft as drafts

BULLET = "• "
# Nummerierung like Android and the Mac (card 064892c6): „1. “ at the start of a line.
NUMBER = re.compile(r"^(\d+)\. ")
LIST_INDENT = 22   # px a list stands in from the text's edge, like Mail on the Mac


def list_prefix(line):
    """The list marker a line starts with („• “ or „3. “), else ""."""
    if line.startswith(BULLET):
        return BULLET
    m = NUMBER.match(line)
    return m.group(0) if m else ""


class AddressField(Gtk.Box):
    """A recipients line with suggestions from the mails on this computer (people written to often first)."""

    def __init__(self, label, model, on_change):
        super().__init__(css_classes=["limail-compose-field"], spacing=6)
        self.model = model
        self.append(Gtk.Label(label=label, xalign=0, css_classes=["limail-compose-label"]))
        self.entry = Gtk.Entry(hexpand=True)
        self.entry.update_property([Gtk.AccessibleProperty.LABEL], [label.rstrip(":")])
        self.append(self.entry)
        self.entry.connect("changed", lambda e: (on_change(), self._suggest(), self._mark()))
        self.list = Gtk.ListBox(css_classes=["limail-suggestions"])
        self.list.connect("row-activated", lambda _l, row: self._pick(row.person))
        self.popover = Gtk.Popover(child=self.list, has_arrow=False, autohide=True, position=Gtk.PositionType.BOTTOM)
        self.popover.set_parent(self.entry)
        self.popover.set_can_focus(False)
        keys = Gtk.EventControllerKey()
        keys.connect("key-pressed", self._key)
        self.entry.add_controller(keys)
        self._picking = False

    def get_text(self):
        return self.entry.get_text()

    def _mark(self):
        """iOS „Adressen markieren“ (card 2aa72fd5): every address outside the domains one listed shows red."""
        text = self.entry.get_text()
        attrs = Pango.AttrList()
        pos = 0
        for part in re.split(r"([,;])", text):
            size = len(part.encode())
            if part not in (",", ";") and self.model.outside_domains(part):
                red = Pango.attr_foreground_new(0xFFFF, 0x3B3B, 0x3030)
                red.start_index, red.end_index = pos, pos + size
                attrs.insert(red)
            pos += size
        self.entry.set_attributes(attrs)

    def set_text(self, text):
        self._picking = True
        self.entry.set_text(text)
        self._picking = False

    def _current(self):
        text = self.entry.get_text()
        cut = max(text.rfind(","), text.rfind(";"))
        return text[cut + 1:].strip(), cut

    def _suggest(self):
        if self._picking:
            return
        typed, _cut = self._current()
        while (child := self.list.get_first_child()) is not None:
            self.list.remove(child)
        people = self.model.store.suggestions(typed) if len(typed) >= 1 and "@" not in typed[-1:] else []
        if not people:
            self.popover.popdown()
            return
        for p in people:
            row = Gtk.ListBoxRow()
            row.person = p
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
            box.append(Gtk.Label(label=p.name or p.address, xalign=0))
            if p.name:
                box.append(Gtk.Label(label=p.address, xalign=0, css_classes=["dim-label", "caption"]))
            row.set_child(box)
            self.list.append(row)
        self.popover.popup()

    def _pick(self, person):
        text = self.entry.get_text()
        _typed, cut = self._current()
        before = text[:cut + 1] + (" " if cut >= 0 else "")
        value = f"{person.name} <{person.address}>" if person.name else person.address
        self.set_text(before + value + ", ")
        self.entry.set_position(-1)
        self.popover.popdown()
        self.entry.grab_focus()
        self.entry.set_position(-1)

    def _key(self, _c, keyval, _code, _state):
        if not self.popover.get_visible():
            return False
        if keyval in (Gdk.KEY_Down, Gdk.KEY_Up):
            row = self.list.get_selected_row()
            index = row.get_index() if row else -1
            index += 1 if keyval == Gdk.KEY_Down else -1
            target = self.list.get_row_at_index(max(0, index))
            if target:
                self.list.select_row(target)
            return True
        if keyval in (Gdk.KEY_Return, Gdk.KEY_Tab) and self.list.get_selected_row():
            self._pick(self.list.get_selected_row().person)
            return True
        if keyval == Gdk.KEY_Escape:
            self.popover.popdown()
            return True
        return False

    def mark_bad(self, bad):
        if bad:
            self.entry.add_css_class("limail-bad-address")
        else:
            self.entry.remove_css_class("limail-bad-address")


class ComposeWindow(Adw.Window):
    def __init__(self, main_window, model, d, window_id=None, problem=None):
        super().__init__(title=d.subject or _("Neue E-Mail"), default_width=760, default_height=640)
        self.add_css_class("limail-compose")   # added, not set (see MailWindow)
        self.main, self.model, self.d = main_window, model, d
        self.window_id = window_id or str(uuid.uuid4())
        self._save_timer = None
        self._closing_ok = False
        self.set_icon_name("io.github.veritasx1.LiMail")
        # A window of its own: it follows the appearance itself (the main window's .limail-dark does not reach it).
        follow = lambda *_a: (self.add_css_class if theme.dark() else self.remove_css_class)("limail-dark")
        self._appearance = Adw.StyleManager.get_default().connect("notify::dark", follow)
        self.connect("destroy", lambda *_a: Adw.StyleManager.get_default().disconnect(self._appearance))
        follow()

        header = Adw.HeaderBar()
        self.send_button = Gtk.Button(icon_name="limail-send-symbolic", css_classes=["limail-send"],
                                      valign=Gtk.Align.CENTER, halign=Gtk.Align.CENTER, tooltip_text=_("Senden (Strg+Umschalt+D)"))
        self.send_button.update_property([Gtk.AccessibleProperty.LABEL], [_("Senden")])
        self.send_button.connect("clicked", lambda *_a: self.send())
        header.pack_start(self.send_button)
        later = Gio.Menu()
        for label, at in theme.quick_times():
            item = Gio.MenuItem.new(_("Senden: {when}", when=label), None)
            item.set_action_and_target_value("compose.later", GLib.Variant("x", at))
            later.append_item(item)
        later.append(_("Eigene Zeit …"), "compose.later-custom")
        header.pack_start(Gtk.MenuButton(icon_name="pan-down-symbolic", menu_model=later, css_classes=["flat"],
                                         tooltip_text=_("Später senden")))
        # Verschlüsselung und Signatur (card a43b03f3): only for an account with a certificate or a key.
        self.seal = Gtk.ToggleButton(icon_name="limail-seal-symbolic", css_classes=["flat"], tooltip_text=_("Signieren"), visible=False)
        self.lock = Gtk.ToggleButton(icon_name="limail-lock-symbolic", css_classes=["flat"], tooltip_text=_("Verschlüsseln"), visible=False)
        self.seal.connect("toggled", lambda *_a: self.changed())
        self.lock.connect("toggled", lambda *_a: self.changed())
        header.pack_end(self.lock)
        header.pack_end(self.seal)
        self.format_toggle = Gtk.ToggleButton(icon_name="limail-format-symbolic", css_classes=["flat"], tooltip_text=_("Formatieren"))
        header.pack_end(self.format_toggle)
        attach = Gtk.Button(icon_name="limail-attach-symbolic", css_classes=["flat"], tooltip_text=_("Anhang hinzufügen …"))
        attach.connect("clicked", lambda *_a: self.choose_files())
        header.pack_end(attach)
        more = Gio.Menu()
        more.append(_("Blindkopie-Feld"), "compose.bcc")
        more.append(_("Entwurf sichern"), "compose.save")
        header.pack_end(Gtk.MenuButton(icon_name="view-more-symbolic", menu_model=more, css_classes=["flat"], tooltip_text=_("Mehr")))

        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.problem = Gtk.Label(xalign=0, wrap=True, css_classes=["limail-problem"], margin_start=14, margin_end=14, margin_top=8,
                                 margin_bottom=4, visible=False)
        body.append(self.problem)
        self.to = AddressField(_("An:"), model, self.changed)
        self.cc = AddressField(_("Kopie:"), model, self.changed)
        self.bcc = AddressField(_("Blindkopie:"), model, self.changed)
        for f in (self.to, self.cc, self.bcc):
            body.append(f)
        subject_row = Gtk.Box(css_classes=["limail-compose-field"], spacing=6)
        subject_row.append(Gtk.Label(label=_("Betreff:"), xalign=0, css_classes=["limail-compose-label"]))
        self.subject = Gtk.Entry(hexpand=True)
        self.subject.update_property([Gtk.AccessibleProperty.LABEL], [_("Betreff")])
        self.subject.connect("changed", lambda e: (self.set_title(e.get_text() or _("Neue E-Mail")), self.changed()))
        subject_row.append(self.subject)
        body.append(subject_row)
        accounts = model.enabled_accounts()
        self.accounts = accounts
        self.from_row = Gtk.Box(css_classes=["limail-compose-field"], spacing=6)   # always shown, as on the Mac
        self.from_row.append(Gtk.Label(label=_("Von:"), xalign=0, css_classes=["limail-compose-label"]))
        self.sender = Gtk.DropDown.new_from_strings([a.email if a.label == a.email else f"{a.label} – {a.email}" for a in accounts])   # the „Beschreibung“ (card 52d5c104), the address once
        self.sender.set_hexpand(True)
        self.sender.connect("notify::selected", lambda *_a: self.changed())
        self.from_row.append(self.sender)
        body.append(self.from_row)

        self.formatbar = Gtk.Box(spacing=4, css_classes=["limail-formatbar"])
        for label, tag, tip in (("B", "bold", _("Fett (Strg+B)")), ("I", "italic", _("Kursiv (Strg+I)")),
                                ("U", "underline", _("Unterstrichen (Strg+U)"))):
            b = Gtk.Button(label=label, css_classes=["flat"], tooltip_text=tip)
            b.get_child().set_markup({"bold": "<b>B</b>", "italic": "<i>I</i>", "underline": "<u>U</u>"}[tag])
            b.connect("clicked", lambda _b, tag=tag: self.toggle_tag(tag))
            self.formatbar.append(b)
        bullets = Gtk.Button(label="•", css_classes=["flat"], tooltip_text=_("Aufzählung"))
        bullets.connect("clicked", lambda *_a: self.toggle_bullets())
        self.formatbar.append(bullets)
        numbers = Gtk.Button(label="1.", css_classes=["flat"], tooltip_text=_("Nummerierung"))
        numbers.connect("clicked", lambda *_a: self.toggle_list(numbered=True))
        self.formatbar.append(numbers)
        # Zitatebene like the Mac's Format menu (card 1ac0db38): ⌘' / ⌥⌘' – here Strg+' and Strg+Alt+'.
        for icon, tip, step in (("format-indent-more-symbolic", _("Zitatebene erhöhen (Strg+')"), 1),
                                ("format-indent-less-symbolic", _("Zitatebene verringern (Strg+Alt+')"), -1)):
            b = Gtk.Button(icon_name=icon, css_classes=["flat"], tooltip_text=tip)
            b.connect("clicked", lambda _b, step=step: self.quote_level(step))
            self.formatbar.append(b)
        self.formatbar_revealer = Gtk.Revealer(child=self.formatbar, reveal_child=False)
        self.format_toggle.connect("toggled", lambda b: self.formatbar_revealer.set_reveal_child(b.get_active()))
        body.append(self.formatbar_revealer)

        self.text = QuoteTextView(wrap_mode=Gtk.WrapMode.WORD_CHAR, css_classes=["limail-compose-text"], vexpand=True, top_margin=12,
                                  left_margin=TEXT_MARGIN, right_margin=14, bottom_margin=14)
        self.text.update_property([Gtk.AccessibleProperty.LABEL], [_("Text")])
        buffer = self.text.get_buffer()
        buffer.create_tag("bold", weight=Pango.Weight.BOLD)
        buffer.create_tag("italic", style=Pango.Style.ITALIC)
        buffer.create_tag("underline", underline=Pango.Underline.SINGLE)
        buffer.create_tag("quote", foreground="#007aff")
        buffer.create_tag("quote-marker", invisible=True)
        for level in range(1, 4):   # quoted text indented behind its bars, like Android (card 76d133ef)
            buffer.create_tag(f"quote-{level}", left_margin=TEXT_MARGIN + QUOTE_STEP * level)
        # Lists stand in from the edge, wrapped lines hang behind the marker (card 064892c6). Bullets and numbers share
        # one marker edge and one text edge, like Apple Mail (Michelle 08.10.): the space after „•“ is widened to „0. “.
        # (A negative indent keeps the first line at left_margin and moves the wrapped ones in.)
        gutter = self.text.create_pango_layout("0. ").get_pixel_size()[0]
        bullet = self.text.create_pango_layout(BULLET).get_pixel_size()[0]
        for name in ("list-bullet", "list-number"):
            buffer.create_tag(name, left_margin=TEXT_MARGIN + LIST_INDENT, indent=-gutter)
        buffer.create_tag("list-gap", letter_spacing=max(0, gutter - bullet) * Pango.SCALE)
        buffer.connect("changed", lambda b: (style_quotes(b), style_lists(b), self.changed(), self._spell_later()))
        # Rechtschreibung (card f9219d89): a wavy red line like the Mac, suggestions on right click.
        buffer.create_tag("rechtschreibung", underline=Pango.Underline.ERROR)
        self.spell = spelling.Checker()
        self._spell_pending = None
        spell_click = Gtk.GestureClick(button=3, propagation_phase=Gtk.PropagationPhase.CAPTURE)
        spell_click.connect("pressed", self._spell_menu)
        self.text.add_controller(spell_click)
        spell_actions = Gio.SimpleActionGroup()
        for name, run in (("use", self._spell_use), ("learn", self._spell_learn)):
            action = Gio.SimpleAction.new(name, GLib.VariantType.new("s"))
            action.connect("activate", lambda _a, v, run=run: run(v.get_string()))
            spell_actions.add_action(action)
        self.text.insert_action_group("spell", spell_actions)
        self._spell_word = None
        # Enter in a list item starts the next one, Enter in an empty item ends the list – like Apple (card 064892c6).
        keys = Gtk.EventControllerKey(propagation_phase=Gtk.PropagationPhase.CAPTURE)
        keys.connect("key-pressed", self._list_enter)
        self.text.add_controller(keys)
        body.append(Gtk.ScrolledWindow(child=self.text, vexpand=True))
        self.files_box = Gtk.FlowBox(selection_mode=Gtk.SelectionMode.NONE, column_spacing=6, row_spacing=6, margin_start=12,
                                     margin_end=12, margin_bottom=10, margin_top=6, max_children_per_line=5)
        body.append(self.files_box)

        drop = Gtk.DropTarget.new(Gdk.FileList, Gdk.DragAction.COPY)
        drop.connect("drop", lambda _t, value, _x, _y: self.add_files(value.get_files()) or True)
        body.add_controller(drop)

        view = Adw.ToolbarView(content=body)
        view.add_top_bar(header)
        self.set_content(view)
        self._actions()
        self.fill(d)
        if problem:
            self.show_problem(problem)
        self.connect("close-request", self.on_close)
        GLib.idle_add(lambda: (self.text if d.to else self.to.entry).grab_focus() and False)

    def _actions(self):
        group = Gio.SimpleActionGroup()
        for name, run in (("send", self.send), ("save", self.save_draft), ("bcc", lambda: self.bcc.set_visible(not self.bcc.get_visible())),
                          ("later-custom", self.later_custom)):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", lambda *_a, run=run: run())
            group.add_action(action)
        later = Gio.SimpleAction.new("later", GLib.VariantType.new("x"))
        later.connect("activate", lambda _a, v: self.send_later(v.get_int64()))
        group.add_action(later)
        self.insert_action_group("compose", group)
        shortcuts = Gtk.ShortcutController(scope=Gtk.ShortcutScope.GLOBAL)
        for accel, run in (("<Control><Shift>d", self.send), ("<Control>Return", self.send), ("<Control>b", lambda: self.toggle_tag("bold")),
                           ("<Control>i", lambda: self.toggle_tag("italic")), ("<Control>u", lambda: self.toggle_tag("underline")),
                           ("<Control>w", self.close), ("<Control>s", self.save_draft),
                           ("<Control>apostrophe", lambda: self.quote_level(1)), ("<Control><Alt>apostrophe", lambda: self.quote_level(-1))):
            shortcuts.add_shortcut(Gtk.Shortcut(trigger=Gtk.ShortcutTrigger.parse_string(accel),
                                                action=Gtk.CallbackAction.new(lambda *_a, run=run: (run(), True)[1])))
        self.add_controller(shortcuts)

    # ---------- filling and reading back ----------

    def fill(self, d):
        self._filling = True
        self.to.set_text(d.to)
        self.cc.set_text(d.cc)
        self.bcc.set_text(d.bcc)
        self.bcc.set_visible(bool(d.bcc))
        self.subject.set_text(d.subject)
        index = next((i for i, a in enumerate(self.accounts) if a.id == d.account), 0)
        self.sender.set_selected(index)
        buffer = self.text.get_buffer()
        buffer.set_text(d.text)
        if d.html:
            self.format_toggle.set_active(True)
            _apply_html_marks(buffer, d.html)
        buffer.place_cursor(buffer.get_start_iter())
        self.show_files()
        self.seal.set_active(d.sign)
        self.lock.set_active(d.encrypt)
        self.update_security()
        self._filling = False

    def current(self):
        buffer = self.text.get_buffer()
        text = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True)
        account = self.accounts[self.sender.get_selected()].id if self.accounts else self.d.account
        html = buffer_to_html(buffer) if _has_marks(buffer) else None
        secure_on = self.seal.get_visible()
        return self.d.with_(account=account, to=self.to.get_text(), cc=self.cc.get_text(), bcc=self.bcc.get_text(),
                            subject=self.subject.get_text(), text=text, html=html,
                            sign=secure_on and self.seal.get_active(), encrypt=secure_on and self.lock.get_active())

    def changed(self):
        if getattr(self, "_filling", False):
            return
        self.problem.set_visible(False)
        for f in (self.to, self.cc, self.bcc):
            try:
                drafts.parse_list(f.get_text())
                f.mark_bad(False)
            except drafts.BadAddress:
                f.mark_bad(not f.get_text().rstrip().endswith((",", ";")) and bool(f.get_text().strip()) and
                           not self.get_focus() in (f.entry, f.entry.get_first_child()))
        if self._save_timer:
            GLib.source_remove(self._save_timer)
        self._save_timer = GLib.timeout_add(400, self._keep)

    def update_security(self):
        """Seal and lock show for accounts with a certificate/key; the lock only works when every recipient has one."""
        keychain = getattr(self.model.backend, "keychain", None)
        account = self.accounts[self.sender.get_selected()].id if self.accounts else self.d.account
        kind = keychain.kind(account) if keychain is not None and keychain.enabled() else None
        self.seal.set_visible(kind is not None)
        self.lock.set_visible(kind is not None)
        if kind is None:
            return
        try:
            addresses = [a for _n, a in sum(drafts.Draft(account, self.to.get_text(), self.cc.get_text(), self.bcc.get_text())
                                           .recipients(), [])]
        except drafts.BadAddress:
            addresses = []
        try:
            lacking = keychain.missing(kind, addresses)
        except Exception:
            lacking = addresses
        method = "S/MIME" if kind == "SMIME" else "OpenPGP"
        if lacking:
            self.lock.set_tooltip_text(_("Verschlüsseln nicht möglich – es fehlt ein Schlüssel für: {who}", who=", ".join(lacking)))
            if self.lock.get_active():
                self.lock.set_active(False)
            self.lock.set_sensitive(False)
        else:
            self.lock.set_sensitive(bool(addresses))
            self.lock.set_tooltip_text(_("Verschlüsseln ({method})", method=method))
        self.seal.set_tooltip_text(_("Signieren ({method})", method=method))

    def _keep(self):
        self._save_timer = None
        self.update_security()
        self.d = self.current()
        self.model.keep_open(self.window_id, self.d)
        return False

    def show_problem(self, text):
        self.problem.set_label(text)
        self.problem.set_visible(True)

    # ---------- formatting ----------

    def toggle_tag(self, name):
        buffer = self.text.get_buffer()
        bounds = buffer.get_selection_bounds()
        if not bounds:
            return
        start, end = bounds
        tag = buffer.get_tag_table().lookup(name)
        if start.has_tag(tag) and end.ends_tag(tag) or start.has_tag(tag):
            buffer.remove_tag(tag, start, end)
        else:
            buffer.apply_tag(tag, start, end)
        self.format_toggle.set_active(True)
        self.changed()

    def quote_level(self, step):
        """One „>“ more or less at the start of every chosen line (card 1ac0db38)."""
        buffer = self.text.get_buffer()
        bounds = buffer.get_selection_bounds()
        if bounds:
            start, end = bounds
        else:
            start = end = buffer.get_iter_at_mark(buffer.get_insert())
        for n in range(start.get_line(), end.get_line() + 1):
            ok, it = buffer.get_iter_at_line(n)
            if not ok:
                continue
            line = self._line_text(buffer, n)
            if step > 0:
                buffer.insert(it, ">" if line.startswith(">") else "> ")
            elif line.startswith(">"):
                end_it = it.copy()
                end_it.forward_chars(2 if line[1:2] == " " else 1)   # „> x“ → „x“, „> > x“ → „> x“, „>> x“ → „> x“
                buffer.delete(it, end_it)
        self.changed()

    def toggle_bullets(self):
        self.toggle_list(numbered=False)

    def toggle_list(self, numbered=False):
        """Aufzählung or Nummerierung for every chosen line; again on a list of that kind takes it away (card 064892c6)."""
        buffer = self.text.get_buffer()
        bounds = buffer.get_selection_bounds()
        if bounds:
            start, end = bounds
        else:
            start = end = buffer.get_iter_at_mark(buffer.get_insert())
        lines = range(start.get_line(), end.get_line() + 1)
        prefixes = [list_prefix(self._line_text(buffer, n)) for n in lines]
        all_on = all(p and (p != BULLET) == numbered for p in prefixes)
        buffer.begin_user_action()
        for n, prefix in zip(lines, prefixes):
            ok, it = buffer.get_iter_at_line(n)
            if not ok:
                continue
            if prefix:
                end_it = it.copy()
                end_it.forward_chars(len(prefix))
                buffer.delete(it, end_it)
            if not all_on:
                buffer.insert(it, "1. " if numbered else BULLET)
        self._renumber()
        buffer.end_user_action()
        self.format_toggle.set_active(True)

    def _renumber(self):
        """Every run of numbered lines counts 1, 2, 3 … again."""
        buffer = self.text.get_buffer()
        count = 0
        for n in range(buffer.get_line_count()):
            m = NUMBER.match(self._line_text(buffer, n))
            if not m:
                count = 0
                continue
            count += 1
            if int(m.group(1)) != count:
                ok, it = buffer.get_iter_at_line(n)
                end_it = it.copy()
                end_it.forward_chars(len(m.group(1)))
                buffer.delete(it, end_it)
                buffer.insert(it, str(count))

    def _list_enter(self, _keys, keyval, _code, state):
        if keyval not in (Gdk.KEY_Return, Gdk.KEY_KP_Enter) or state & (Gdk.ModifierType.SHIFT_MASK | Gdk.ModifierType.CONTROL_MASK):
            return False
        buffer = self.text.get_buffer()
        if buffer.get_has_selection():
            return False
        n = buffer.get_iter_at_mark(buffer.get_insert()).get_line()
        line = self._line_text(buffer, n)
        prefix = list_prefix(line)
        if not prefix:
            return False
        buffer.begin_user_action()
        if line == prefix:
            ok, it = buffer.get_iter_at_line(n)
            end_it = it.copy()
            end_it.forward_chars(len(prefix))
            buffer.delete(it, end_it)
        else:
            buffer.insert_at_cursor("\n" + (BULLET if prefix == BULLET else "1. "))
            self._renumber()
        buffer.end_user_action()
        self.text.scroll_mark_onscreen(buffer.get_insert())
        return True

    @staticmethod
    def _line_text(buffer, n):
        ok, start = buffer.get_iter_at_line(n)
        end = start.copy()
        if not end.ends_line():
            end.forward_to_line_end()
        return buffer.get_text(start, end, True)

    # ---------- attachments ----------

    def choose_files(self):
        dialog = Gtk.FileDialog(title=_("Anhang hinzufügen"))

        def done(d, result):
            try:
                files = d.open_multiple_finish(result)
            except GLib.Error:
                return
            self.add_files([files.get_item(i) for i in range(files.get_n_items())])
        dialog.open_multiple(self, None, done)

    def add_files(self, files):
        for f in files:
            try:
                ok, data, _tag = f.load_contents(None)
            except GLib.Error:
                continue
            if not ok:
                continue
            name = f.get_basename() or "anhang"
            kind = mimetypes.guess_type(name)[0] or "application/octet-stream"
            self.d = self.model.attach(self.current(), name, kind, bytes(data))
        self.show_files()
        self.changed()

    def show_files(self):
        while (child := self.files_box.get_first_child()) is not None:
            self.files_box.remove(child)
        for f in self.d.files:
            chip = Gtk.Box(spacing=4, css_classes=["limail-chip"])
            chip.append(Gtk.Image(icon_name="limail-attach-symbolic", pixel_size=12))
            chip.append(Gtk.Label(label=f"{f.name} · {theme.size_text(f.size)}", ellipsize=Pango.EllipsizeMode.MIDDLE, max_width_chars=30))
            remove = Gtk.Button(icon_name="window-close-symbolic", css_classes=["flat", "circular"], tooltip_text=_("Entfernen"))
            remove.connect("clicked", lambda _b, f=f: self.remove_file(f))
            chip.append(remove)
            self.files_box.append(chip)
        self.files_box.set_visible(bool(self.d.files))

    def remove_file(self, f):
        self.d = self.model.detach(self.current(), f)
        self.show_files()
        self.changed()

    # ---------- sending, saving, closing ----------

    # ---------- Rechtschreibung (card f9219d89) ----------

    def _spell_mode(self):
        mode = self.model.store.setting("rechtschreibung")
        return mode if mode in spelling.MODES else "eingeben"

    def _spell_later(self):
        if self._spell_pending is not None:
            GLib.source_remove(self._spell_pending)
        self._spell_pending = GLib.timeout_add(350, self._spell_now)

    def _spell_found(self):
        """(start, end) offsets in the buffer of the unknown words – quoted lines left alone (someone else wrote them)."""
        buffer = self.text.get_buffer()
        text = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True)
        found, at = [], 0
        for line in text.split("\n"):
            if not line.lstrip().startswith(">"):
                found += [(at + a, at + b) for a, b in spelling.mistakes(self.spell, line)]
            at += len(line) + 1
        return found

    def _spell_now(self, show=None):
        self._spell_pending = None
        buffer = self.text.get_buffer()
        buffer.remove_tag_by_name("rechtschreibung", buffer.get_start_iter(), buffer.get_end_iter())
        if (show or self._spell_mode() == "eingeben") and self.spell.available:
            for a, b in self._spell_found():
                buffer.apply_tag_by_name("rechtschreibung", buffer.get_iter_at_offset(a), buffer.get_iter_at_offset(b))
        return False

    def _spell_menu(self, _gesture, _n, x, y):
        self.text.set_extra_menu(None)
        self._spell_word = None
        bx, by = self.text.window_to_buffer_coords(Gtk.TextWindowType.WIDGET, int(x), int(y))
        ok, it = self.text.get_iter_at_location(bx, by)
        tag = self.text.get_buffer().get_tag_table().lookup("rechtschreibung")
        if not ok or not it.has_tag(tag):
            return
        start, end = it.copy(), it.copy()
        if not start.starts_tag(tag):
            start.backward_to_tag_toggle(tag)
        if not end.ends_tag(tag):
            end.forward_to_tag_toggle(tag)
        word = start.get_text(end)
        self._spell_word = (start.get_offset(), end.get_offset())
        menu = Gio.Menu()
        for s in self.spell.suggest(word):
            item = Gio.MenuItem.new(s, None)
            item.set_action_and_target_value("spell.use", GLib.Variant("s", s))
            menu.append_item(item)
        learn = Gio.MenuItem.new(_("„{word}“ lernen", word=word), None)
        learn.set_action_and_target_value("spell.learn", GLib.Variant("s", word))
        section = Gio.Menu()
        section.append_item(learn)
        menu.append_section(None, section)
        self.text.set_extra_menu(menu)

    def _spell_use(self, replacement):
        if self._spell_word is None:
            return
        buffer = self.text.get_buffer()
        a, b = self._spell_word
        start, end = buffer.get_iter_at_offset(a), buffer.get_iter_at_offset(b)
        buffer.begin_user_action()
        buffer.delete(start, end)
        buffer.insert(buffer.get_iter_at_offset(a), replacement)
        buffer.end_user_action()

    def _spell_learn(self, word):
        self.spell.learn(word)
        self._spell_now()

    def send(self):
        if self._spell_mode() == "senden" and self.spell.available and self._spell_found() and not getattr(self, "_spell_ok", False):
            # Mac „Vor dem Senden“: say so once, show the words, the user decides.
            self._spell_now(show=True)
            dialog = Adw.AlertDialog(heading=_("Rechtschreibfehler?"),
                                     body=_("Einige Wörter kennt das Wörterbuch nicht – sie sind rot unterstrichen."))
            dialog.add_response("fix", _("Korrigieren"))
            dialog.add_response("send", _("Trotzdem senden"))
            dialog.set_default_response("fix")
            dialog.connect("response", lambda _d, r: r == "send" and (setattr(self, "_spell_ok", True), self.send()))
            dialog.present(self)
            return
        d = self.current()
        problem = self.model.send(self.window_id, d)
        if problem:
            self.show_problem(problem)
            return
        self._closing_ok = True
        self.close()

    def send_later(self, at):
        d = self.current()
        problem = self.model.send_later(self.window_id, d, at)
        if problem:
            self.show_problem(problem)
            return
        self._closing_ok = True
        self.close()

    def later_custom(self):
        from datetime import datetime, timedelta
        start = datetime.now() + timedelta(hours=1)
        date_entry = Gtk.Entry(text=start.strftime("%d.%m.%Y"), placeholder_text="TT.MM.JJJJ")
        time_entry = Gtk.Entry(text=start.strftime("%H:%M"), placeholder_text="HH:MM")
        box = Gtk.Box(spacing=8)
        box.append(date_entry)
        box.append(time_entry)
        dialog = Adw.AlertDialog(heading=_("Später senden"), body=_("Wann soll die E-Mail gesendet werden?"), extra_child=box)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("ok", _("Planen"))
        dialog.set_response_appearance("ok", Adw.ResponseAppearance.SUGGESTED)

        def answered(_d, response):
            if response != "ok":
                return
            try:
                at = datetime.strptime(date_entry.get_text().strip() + " " + time_entry.get_text().strip(), "%d.%m.%Y %H:%M")
            except ValueError:
                self.show_problem(_("Datum oder Uhrzeit nicht verstanden."))
                return
            self.send_later(int(at.timestamp() * 1000))
        dialog.connect("response", answered)
        dialog.present(self)

    def save_draft(self):
        d = self.current()

        def done(problem):
            if problem:
                self.present()
                self.show_problem(problem)
            else:
                self.main.toasts.add_toast(Adw.Toast(title=_("Entwurf gesichert."), timeout=3))
        self._closing_ok = True
        self.close()
        self.model.save_draft(self.window_id, d, done)

    def on_close(self, _window):
        if self._save_timer:
            GLib.source_remove(self._save_timer)
            self._save_timer = None
        if self._closing_ok:
            return False
        d = self.current()
        if d.is_empty and not d.saved:
            self.model.discard_draft(self.window_id, d)
            return False
        dialog = Adw.AlertDialog(heading=_("Diese E-Mail als Entwurf sichern?"),
                                 body=_("Gesicherte Entwürfe findest du im Postfach „Entwürfe“."))
        dialog.add_response("delete", _("Löschen"))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("save", _("Sichern"))
        dialog.set_response_appearance("delete", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.set_response_appearance("save", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("save")
        dialog.set_close_response("cancel")

        def answered(_d, response):
            if response == "delete":
                self.model.discard_draft(self.window_id, d)
                self._closing_ok = True
                self.close()
            elif response == "save":
                self.save_draft()
        dialog.connect("response", answered)
        dialog.present(self)
        return True


# ---------- quotes like the reading view (Michelle 07.10., card 1ac0db38) ----------

QUOTE_MARK = re.compile(r"^((?:>[ \t]?)+)")


def quote_depth(line):
    """(depth, length of the „> > “ markers)."""
    m = QUOTE_MARK.match(line)
    return (m.group(1).count(">"), len(m.group(1))) if m else (0, 0)


def style_quotes(buffer):
    """Quoted lines blue, their „>“ markers hidden – they stay in the text, the mail goes out as plain text with „> “."""
    table = buffer.get_tag_table()
    quote, marker = table.lookup("quote"), table.lookup("quote-marker")
    levels = [table.lookup(f"quote-{level}") for level in range(1, 4)]
    for tag in [quote, marker] + levels:
        if tag is not None:
            buffer.remove_tag(tag, buffer.get_start_iter(), buffer.get_end_iter())
    for n in range(buffer.get_line_count()):
        ok, start = buffer.get_iter_at_line(n)
        if not ok:
            continue
        end = start.copy()
        if not end.ends_line():
            end.forward_to_line_end()
        depth, length = quote_depth(buffer.get_text(start, end, True))
        if depth:
            cut = start.copy()
            cut.forward_chars(length)
            buffer.apply_tag(marker, start, cut)
            buffer.apply_tag(quote, cut, end)
            if levels[0] is not None:
                buffer.apply_tag(levels[min(depth, 3) - 1], start, end)


def style_lists(buffer):
    """List lines indented with a hanging marker (card 064892c6)."""
    table = buffer.get_tag_table()
    tags = {BULLET: table.lookup("list-bullet"), "number": table.lookup("list-number"), "gap": table.lookup("list-gap")}
    if tags[BULLET] is None:
        return
    for tag in tags.values():
        buffer.remove_tag(tag, buffer.get_start_iter(), buffer.get_end_iter())
    for n in range(buffer.get_line_count()):
        ok, start = buffer.get_iter_at_line(n)
        if not ok:
            continue
        end = start.copy()
        if not end.ends_line():
            end.forward_to_line_end()
        prefix = list_prefix(buffer.get_text(start, end, True))
        if prefix:
            buffer.apply_tag(tags[BULLET if prefix == BULLET else "number"], start, end)
        if prefix == BULLET and tags["gap"] is not None:
            gap_start, gap_end = start.copy(), start.copy()
            gap_start.forward_chars(len(BULLET) - 1)
            gap_end.forward_chars(len(BULLET))
            buffer.apply_tag(tags["gap"], gap_start, gap_end)


# Like the reading view on Android (PlainText.kt): per quote level a 2 px bar and 10 px space, on the text's edge.
TEXT_MARGIN = 14
QUOTE_STEP = 12


class QuoteTextView(Gtk.TextView):
    """The compose text with a blue bar per quote level in the left margin, like Apple Mail and the reading view."""

    def do_snapshot_layer(self, layer, snapshot):
        if layer != Gtk.TextViewLayer.BELOW_TEXT:
            return
        buffer = self.get_buffer()
        blue = Gdk.RGBA()
        blue.parse("#007aff")
        for n in range(buffer.get_line_count()):
            ok, start = buffer.get_iter_at_line(n)
            if not ok:
                continue
            end = start.copy()
            if not end.ends_line():
                end.forward_to_line_end()
            depth, _length = quote_depth(buffer.get_text(start, end, True))
            if not depth:
                continue
            y, height = self.get_line_yrange(start)
            for i in range(min(depth, 3)):
                snapshot.append_color(blue, Graphene.Rect().init(TEXT_MARGIN + QUOTE_STEP * i, y, 2, height))


# ---------- the text as HTML (formatted mails go as text + HTML, like Android) ----------

def _has_marks(buffer):
    it = buffer.get_start_iter()
    if any(list_prefix(line) for line in buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True).split("\n")):
        return True
    # Only real formatting counts – the quote look (card 1ac0db38) is no reason to send HTML.
    marks = [buffer.get_tag_table().lookup(n) for n in ("bold", "italic", "underline")]
    it = buffer.get_start_iter()
    while True:
        if any(it.has_tag(t) for t in marks):
            return True
        if not it.forward_to_tag_toggle(None):
            return False


_QUOTE_MARKER = re.compile(r"(?:> ?)*")
# The same markers in the escaped line – formatting tags may stand around them.
_QUOTE_MARKER_HTML = re.compile(r"^(?:(?:<[^>]+>)*&gt; ?)+")


def buffer_to_html(buffer):
    names = ("bold", "italic", "underline")
    html_tags = {"bold": "b", "italic": "i", "underline": "u"}
    lines_out, in_list, depth = [], None, 0   # in_list: "ul", "ol" or None
    for n in range(buffer.get_line_count()):
        ok, start = buffer.get_iter_at_line(n)
        if not ok:
            continue
        end = start.copy()
        if not end.ends_line():
            end.forward_to_line_end()
        pieces, it = [], start.copy()
        while it.compare(end) < 0:
            nxt = it.copy()
            nxt.forward_to_tag_toggle(None)
            if nxt.compare(end) > 0:
                nxt = end.copy()
            text = buffer.get_text(it, nxt, True)
            active = [t for t in names if it.has_tag(buffer.get_tag_table().lookup(t))]
            chunk = htmllib.escape(text)
            for t in active:
                chunk = f"<{html_tags[t]}>{chunk}</{html_tags[t]}>"
            pieces.append(chunk)
            if nxt.equal(it):
                break
            it = nxt
        line = "".join(pieces)
        plain = buffer.get_text(start, end, True)
        # Quotes as real <blockquote type="cite"> like Apple Mail, not „&gt;“ text (Richard 07.10., card 10679108).
        marker = _QUOTE_MARKER.match(plain).group(0)
        level = marker.count(">")
        if marker:
            line = _QUOTE_MARKER_HTML.sub(lambda m: re.sub(r"&gt; ?", "", m.group(0)), line, count=1)   # tags stay
            plain = plain[len(marker):]
        if level != depth:
            if in_list:
                lines_out.append(f"</{in_list}>")
                in_list = None
            lines_out.append('<blockquote type="cite">' * (level - depth) if level > depth else "</blockquote>" * (depth - level))
            depth = level
        prefix = list_prefix(plain)
        if prefix:
            kind = "ul" if prefix == BULLET else "ol"
            if in_list != kind:
                if in_list:
                    lines_out.append(f"</{in_list}>")
                lines_out.append(f"<{kind}>")
                in_list = kind
            lines_out.append("<li>" + line[len(htmllib.escape(prefix)):] + "</li>")
            continue
        if in_list:
            lines_out.append(f"</{in_list}>")
            in_list = None
        lines_out.append((line or "") + "<br>")
    if in_list:
        lines_out.append(f"</{in_list}>")
    lines_out.append("</blockquote>" * depth)
    return "<div>" + "\n".join(lines_out) + "</div>"


def _apply_html_marks(buffer, html):
    """A saved formatted draft: bring back bold/italic/underline over the plain text (best effort)."""
    import re
    plain = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True)
    for tag, name in (("b", "bold"), ("i", "italic"), ("u", "underline")):
        for m in re.finditer(rf"<{tag}>(.*?)</{tag}>", html, re.S):
            words = htmllib.unescape(re.sub(r"<[^>]+>", "", m.group(1)))
            at = plain.find(words)
            if words and at >= 0:
                buffer.apply_tag_by_name(name, buffer.get_iter_at_offset(at), buffer.get_iter_at_offset(at + len(words)))
