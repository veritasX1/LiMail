"""Newsletter-Werkstatt (card d716bc38) on Ubuntu: newsletters and recipient lists on the left, the blocks in the middle,
a live preview on the right (Computer/Handy, Hell/Dunkel). Every change is kept in the encrypted database at once."""

import uuid

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gio, GLib, Gtk, Pango

from . import newsletter as nl
from . import theme
from .i18n import _, ngettext

BLOCK_NAMES = {"ueberschrift": "Überschrift", "text": "Text", "bild": "Bild", "knopf": "Knopf", "trenner": "Trenner"}


def block_name(art):
    return {"ueberschrift": _("Überschrift"), "text": _("Text"), "bild": _("Bild"), "knopf": _("Knopf"), "trenner": _("Trenner")}[art]


class NewsletterWindow(Adw.Window):
    def __init__(self, main_window, model):
        super().__init__(title=_("Newsletter-Werkstatt"), default_width=1360, default_height=880, transient_for=None)
        self.add_css_class("limail-compose")   # added, not set (see MailWindow)
        follow = lambda *_a: (self.add_css_class if theme.dark() else self.remove_css_class)("limail-dark")
        self._appearance = Adw.StyleManager.get_default().connect("notify::dark", follow)
        self.connect("destroy", lambda *_a: Adw.StyleManager.get_default().disconnect(self._appearance))
        follow()
        self.main, self.model = main_window, model
        self.doc = None
        self.group = None
        self._save_timer = None
        self._preview_timer = None
        self.set_icon_name("io.github.veritasx1.LiMail")

        header = Adw.HeaderBar()
        new_menu = Gio.Menu()
        for t in nl.templates():
            item = Gio.MenuItem.new(_(t["name"]), None)
            item.set_action_and_target_value("werkstatt.new", GLib.Variant("s", t["id"]))
            new_menu.append_item(item)
        groups = Gio.Menu()
        groups.append(_("Neue Empfängerliste"), "werkstatt.new-group")
        new_menu.append_section(None, groups)
        header.pack_start(Gtk.MenuButton(icon_name="list-add-symbolic", menu_model=new_menu, tooltip_text=_("Neu"), css_classes=["flat"]))
        self.send_button = Gtk.Button(label=_("Senden …"), css_classes=["suggested-action"])
        self.send_button.connect("clicked", lambda *_a: self.ask_send())
        header.pack_end(self.send_button)
        self.delete_button = Gtk.Button(icon_name="user-trash-symbolic", css_classes=["flat"], tooltip_text=_("Löschen"))
        self.delete_button.connect("clicked", lambda *_a: self.ask_delete())
        header.pack_end(self.delete_button)

        # ---- left: newsletters and lists ----
        self.side = Gtk.ListBox(css_classes=["navigation-sidebar"])
        self.side.connect("row-selected", self._picked)
        self.side.set_header_func(self._side_header)
        side_scroll = Gtk.ScrolledWindow(child=self.side, width_request=240, hscrollbar_policy=Gtk.PolicyType.NEVER, css_classes=["limail-sidebar"])

        # ---- middle: editor pages ----
        self.editor = Gtk.Stack(transition_type=Gtk.StackTransitionType.CROSSFADE, hexpand=True)
        self.editor.add_named(Adw.StatusPage(title=_("Newsletter-Werkstatt"), icon_name="mail-message-new-symbolic",
                                             description=_("Wähle links einen Newsletter oder lege mit ＋ einen neuen an – zehn Vorlagen "
                                                           "von familiär bis Kanzlei.")), "leer")
        self.doc_page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, margin_start=18, margin_end=18, margin_top=14, margin_bottom=18)
        self.editor.add_named(Gtk.ScrolledWindow(child=self.doc_page, hscrollbar_policy=Gtk.PolicyType.NEVER), "newsletter")
        self.group_page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, margin_start=18, margin_end=18, margin_top=14, margin_bottom=18)
        self.editor.add_named(Gtk.ScrolledWindow(child=self.group_page, hscrollbar_policy=Gtk.PolicyType.NEVER), "liste")

        # ---- right: preview ----
        from .reader import MailView
        self.preview = MailView(lambda _u: None)
        self.preview.set_vexpand(True)
        self.preview.set_size_request(-1, -1)
        self.preview.measure = lambda: None   # fills its pane; no height measuring
        self.preview_frame = Gtk.Box(halign=Gtk.Align.FILL, hexpand=True, vexpand=True, css_classes=["limail-preview-frame"])
        self.preview_frame.append(self.preview)
        self.preview.set_hexpand(True)
        bar = Gtk.Box(spacing=8, margin_start=12, margin_end=12, margin_top=8, margin_bottom=8)
        bar.append(Gtk.Label(label=_("Vorschau"), css_classes=["heading"], hexpand=True, xalign=0))
        self.width_toggle = self._segmented([_("Computer"), _("Handy")], self._layout)
        self.mode_toggle = self._segmented([_("Hell"), _("Dunkel")], self._layout)
        bar.append(self.width_toggle)
        bar.append(self.mode_toggle)
        right = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, width_request=460)
        right.append(bar)
        self.stage = Gtk.Box(vexpand=True, css_classes=["limail-stage"], halign=Gtk.Align.FILL)
        self.stage.set_homogeneous(False)
        self.clamp = Adw.Clamp(child=self.preview_frame, maximum_size=100000, tightening_threshold=100000, hexpand=True)
        self.stage.append(self.clamp)
        right.append(self.stage)

        paned = Gtk.Paned(start_child=self.editor, end_child=right, position=520, shrink_start_child=False, shrink_end_child=False)
        body = Gtk.Box()
        body.append(side_scroll)
        body.append(Gtk.Separator(orientation=Gtk.Orientation.VERTICAL))
        body.append(paned)
        paned.set_hexpand(True)
        self.toasts = Adw.ToastOverlay(child=body)
        view = Adw.ToolbarView(content=self.toasts)
        view.add_top_bar(header)
        self.set_content(view)

        group = Gio.SimpleActionGroup()
        new = Gio.SimpleAction.new("new", GLib.VariantType.new("s"))
        new.connect("activate", lambda _a, v: self.new_doc(v.get_string()))
        group.add_action(new)
        new_group = Gio.SimpleAction.new("new-group", None)
        new_group.connect("activate", lambda *_a: self.new_group())
        group.add_action(new_group)
        self.insert_action_group("werkstatt", group)
        self.connect("close-request", lambda *_a: (self.flush(), False)[1])
        self.refresh_side()
        self._update_buttons()

    # ---------- helpers ----------

    def _segmented(self, labels, on_change):
        box = Gtk.Box(css_classes=["linked"])
        first = None
        for label in labels:
            b = Gtk.ToggleButton(label=label, group=first)
            first = first or b
            b.connect("toggled", lambda b: b.get_active() and on_change())
            box.append(b)
        first.set_active(True)
        return box

    @staticmethod
    def _active_index(box):
        child, i = box.get_first_child(), 0
        while child is not None:
            if child.get_active():
                return i
            child, i = child.get_next_sibling(), i + 1
        return 0

    def _layout(self):
        if not hasattr(self, "mode_toggle") or not hasattr(self, "stage"):
            return   # still being built
        phone = self._active_index(self.width_toggle) == 1
        dark = self._active_index(self.mode_toggle) == 1
        self.clamp.set_maximum_size(390 if phone else 100000)
        self.clamp.set_tightening_threshold(390 if phone else 100000)
        if dark:
            self.stage.add_css_class("dark")
        else:
            self.stage.remove_css_class("dark")

    def _side_header(self, row, before):
        title = getattr(row, "heading", None)
        row.set_header(Gtk.Label(label=title, xalign=0, css_classes=["limail-sidebar-heading"]) if title else None)

    def _update_buttons(self):
        self.send_button.set_sensitive(self.doc is not None)
        self.delete_button.set_sensitive(self.doc is not None or self.group is not None)

    # ---------- the left list ----------

    def refresh_side(self, select=None):
        self._filling = True
        while (child := self.side.get_first_child()) is not None:
            self.side.remove(child)
        first = True
        target = None
        for doc in self.model.newsletters():
            row = Gtk.ListBoxRow()
            row.kind, row.item = "newsletter", doc
            row.heading = _("Newsletter") if first else None
            first = False
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, margin_top=4, margin_bottom=4)
            box.append(Gtk.Label(label=doc.titel or _("Ohne Titel"), xalign=0, ellipsize=Pango.EllipsizeMode.END))
            t = nl.template(doc.vorlage)
            box.append(Gtk.Label(label=_(t["name"]) if t else "", xalign=0, css_classes=["dim-label", "caption"]))
            row.set_child(box)
            self.side.append(row)
            if select == doc.id:
                target = row
        first = True
        for g in self.model.groups():
            row = Gtk.ListBoxRow()
            row.kind, row.item = "liste", g
            row.heading = _("Empfängerlisten") if first else None
            first = False
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, margin_top=4, margin_bottom=4)
            box.append(Gtk.Label(label=g.name or _("Ohne Namen"), xalign=0, ellipsize=Pango.EllipsizeMode.END))
            box.append(Gtk.Label(label=ngettext("{n} Person", "{n} Personen", len(g.active())), xalign=0, css_classes=["dim-label", "caption"]))
            row.set_child(box)
            self.side.append(row)
            if select == g.id:
                target = row
        self.side.invalidate_headers()
        self._filling = False
        if target is not None:
            self.side.select_row(target)

    def _picked(self, _list, row):
        if getattr(self, "_filling", False) or row is None:
            return
        self.flush()
        if row.kind == "newsletter":
            self.open_doc(row.item)
        else:
            self.open_group(row.item)

    # ---------- newsletters ----------

    def new_doc(self, template_id):
        doc = nl.Newsletter.new(template_id)
        groups = self.model.groups()
        doc.gruppe = groups[0].id if groups else ""
        account = self.model.default_account()
        doc.konto = account.id if account else 0
        self.model.save_newsletter(doc)
        self.refresh_side(select=doc.id)

    def open_doc(self, doc):
        self.doc, self.group = doc, None
        self._update_buttons()
        page = self.doc_page
        while (child := page.get_first_child()) is not None:
            page.remove(child)
        fields = Adw.PreferencesGroup()
        for label, attr in ((_("Titel"), "titel"), (_("Unterzeile"), "unterzeile"), (_("Betreff"), "betreff")):
            row = Adw.EntryRow(title=label, text=getattr(doc, attr))
            row.connect("changed", lambda r, attr=attr: self._set(attr, r.get_text()))
            fields.add(row)
        page.append(fields)
        # Briefpapier: the ten templates as small swatch buttons.
        page.append(Gtk.Label(label=_("Briefpapier"), xalign=0, css_classes=["heading"]))
        flow = Gtk.FlowBox(selection_mode=Gtk.SelectionMode.NONE, max_children_per_line=5, min_children_per_line=2, column_spacing=6, row_spacing=6)
        for t in nl.templates():
            b = Gtk.ToggleButton(css_classes=["flat", "limail-template"], active=t["id"] == doc.vorlage, tooltip_text=_(t["beschreibung"]))
            inner = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
            swatch = Gtk.Box(spacing=2, halign=Gtk.Align.CENTER)
            for color in (t["farben"]["kopf_hg"], t["farben"]["akzent"], t["farben"]["seite"]):
                dot = Gtk.Box(width_request=18, height_request=18, css_classes=["limail-swatch"])
                provider = Gtk.CssProvider()
                provider.load_from_string(f"box {{ background-color: {color}; }}")
                dot.get_style_context().add_provider(provider, Gtk.STYLE_PROVIDER_PRIORITY_USER)
                swatch.append(dot)
            inner.append(swatch)
            inner.append(Gtk.Label(label=_(t["name"]), css_classes=["caption"]))
            b.set_child(inner)
            b.connect("clicked", lambda b, tid=t["id"]: self.pick_template(tid))
            flow.append(b)
        page.append(flow)
        page.append(Gtk.Label(label=_("Bausteine"), xalign=0, css_classes=["heading"], margin_top=6))
        self.blocks_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        page.append(self.blocks_box)
        add = Gio.Menu()
        for art in ("ueberschrift", "text", "bild", "knopf", "trenner"):
            item = Gio.MenuItem.new(block_name(art), None)
            item.set_action_and_target_value("blocks.add", GLib.Variant("s", art))
            add.append_item(item)
        add_button = Gtk.MenuButton(label=_("Baustein hinzufügen"), menu_model=add, halign=Gtk.Align.START, icon_name="list-add-symbolic")
        add_button.set_always_show_arrow(True)
        actions = Gio.SimpleActionGroup()
        a = Gio.SimpleAction.new("add", GLib.VariantType.new("s"))
        a.connect("activate", lambda _a, v: self.add_block(v.get_string()))
        actions.add_action(a)
        page.insert_action_group("blocks", actions)
        page.append(add_button)
        page.append(Gtk.Label(label=_("{vorname} wird beim Einzelversand durch den Vornamen ersetzt – beim gemeinsamen Versand durch die "
                                      "Anrede der Liste (zum Beispiel „zusammen“)."), xalign=0, wrap=True, css_classes=["dim-label", "caption"]))
        self.fill_blocks()
        self.editor.set_visible_child_name("newsletter")
        self.update_preview()

    def pick_template(self, template_id):
        self._set("vorlage", template_id)
        self.open_doc(self.doc)

    def _set(self, attr, value):
        setattr(self.doc, attr, value)
        self.changed()

    def fill_blocks(self):
        box = self.blocks_box
        while (child := box.get_first_child()) is not None:
            box.remove(child)
        for index, block in enumerate(self.doc.bausteine):
            box.append(self.block_editor(index, block))

    def block_editor(self, index, block):
        frame = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, css_classes=["card", "limail-block"])
        top = Gtk.Box(spacing=4, margin_start=12, margin_end=6, margin_top=6)
        top.append(Gtk.Label(label=block_name(block.art), xalign=0, hexpand=True, css_classes=["caption-heading"]))
        for icon, tip, step in (("go-up-symbolic", _("Nach oben"), -1), ("go-down-symbolic", _("Nach unten"), 1)):
            b = Gtk.Button(icon_name=icon, css_classes=["flat", "circular"], tooltip_text=tip)
            b.connect("clicked", lambda _b, step=step: self.move_block(index, step))
            top.append(b)
        remove = Gtk.Button(icon_name="window-close-symbolic", css_classes=["flat", "circular"], tooltip_text=_("Entfernen"))
        remove.connect("clicked", lambda *_a: self.remove_block(index))
        top.append(remove)
        frame.append(top)
        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, margin_start=12, margin_end=12, margin_bottom=12)
        if block.art in ("ueberschrift",):
            entry = Gtk.Entry(text=block.text)
            entry.connect("changed", lambda e: self._set_block(block, "text", e.get_text()))
            content.append(entry)
        elif block.art == "text":
            view = Gtk.TextView(wrap_mode=Gtk.WrapMode.WORD_CHAR, top_margin=6, bottom_margin=6, left_margin=6, right_margin=6,
                                css_classes=["limail-block-text"])
            view.get_buffer().set_text(block.text)
            view.get_buffer().connect("changed", lambda b: self._set_block(block, "text", b.get_text(b.get_start_iter(), b.get_end_iter(), False)))
            view.set_size_request(-1, 90)
            content.append(view)
        elif block.art == "bild":
            row = Gtk.Box(spacing=8)
            choose = Gtk.Button(label=_("Bild wählen …") if not block.bild else _("Anderes Bild …"))
            choose.connect("clicked", lambda *_a: self.choose_image(block))
            row.append(choose)
            row.append(Gtk.Label(label=_("Bild ist eingefügt.") if block.bild else _("Noch kein Bild."), css_classes=["dim-label"], xalign=0))
            content.append(row)
            caption = Gtk.Entry(text=block.text, placeholder_text=_("Bildunterschrift (wahlweise)"))
            caption.connect("changed", lambda e: self._set_block(block, "text", e.get_text()))
            content.append(caption)
            alt = Gtk.Entry(text=block.alt, placeholder_text=_("Beschreibung für Menschen, die das Bild nicht sehen"))
            alt.connect("changed", lambda e: self._set_block(block, "alt", e.get_text()))
            content.append(alt)
        elif block.art == "knopf":
            label = Gtk.Entry(text=block.text, placeholder_text=_("Beschriftung"))
            label.connect("changed", lambda e: self._set_block(block, "text", e.get_text()))
            link = Gtk.Entry(text=block.link, placeholder_text="https://… " + _("oder") + " mailto:…")
            link.connect("changed", lambda e: self._set_block(block, "link", e.get_text()))
            content.append(label)
            content.append(link)
        else:
            content.append(Gtk.Label(label=_("Eine Linie oder Verzierung – je nach Briefpapier."), xalign=0, css_classes=["dim-label"]))
        frame.append(content)
        return frame

    def _set_block(self, block, attr, value):
        setattr(block, attr, value)
        self.changed()

    def add_block(self, art):
        default = {"ueberschrift": _("Überschrift"), "text": "", "knopf": _("Mehr erfahren")}.get(art, "")
        self.doc.bausteine.append(nl.Block(art, text=default))
        self.fill_blocks()
        self.changed()

    def move_block(self, index, step):
        target = index + step
        blocks = self.doc.bausteine
        if 0 <= target < len(blocks):
            blocks[index], blocks[target] = blocks[target], blocks[index]
            self.fill_blocks()
            self.changed()

    def remove_block(self, index):
        block = self.doc.bausteine.pop(index)
        if block.bild:
            self.model.store.remove_attachment(block.bild)
        self.fill_blocks()
        self.changed()

    def choose_image(self, block):
        dialog = Gtk.FileDialog(title=_("Bild wählen"))
        filters = Gio.ListStore.new(Gtk.FileFilter)
        f = Gtk.FileFilter(name=_("Bilder"))
        f.add_mime_type("image/*")
        filters.append(f)
        dialog.set_filters(filters)

        def done(d, result):
            try:
                ok, data, _tag = d.open_finish(result).load_contents(None)
            except GLib.Error:
                return
            data, _kind = nl.scale_image(bytes(data))
            if block.bild:
                self.model.store.remove_attachment(block.bild)
            block.bild = str(uuid.uuid4())
            self.model.store.put_attachment(block.bild, data)
            self.fill_blocks()
            self.changed()
        dialog.open(self, None, done)

    def changed(self):
        if self._save_timer:
            GLib.source_remove(self._save_timer)
        self._save_timer = GLib.timeout_add(500, self.flush)
        if self._preview_timer:
            GLib.source_remove(self._preview_timer)
        self._preview_timer = GLib.timeout_add(250, self.update_preview)

    def flush(self):
        if self._save_timer:
            GLib.source_remove(self._save_timer)
        self._save_timer = None
        if self.doc is not None:
            self.model.save_newsletter(self.doc)
        if self.group is not None:
            self.model.save_group(self.group)
        return False

    def update_preview(self):
        self._preview_timer = None
        if self.doc is None:
            return False
        import base64
        account = self.model.store.account(self.doc.konto) or self.model.default_account()
        group = next((g for g in self.model.groups() if g.id == self.doc.gruppe), None)
        if account is None:
            return False
        ctx = self.model.newsletter_context(self.doc, group, account, vorname="Erika" if self.doc.einzeln else "")
        images = self.model.newsletter_images(self.doc)
        ctx.bilder = {k: f"data:{kind};base64," + base64.b64encode(data).decode() for k, (kind, data) in images.items()}
        html, _text = nl.render(self.doc, ctx)
        self.preview.show_html(html)
        return False

    # ---------- recipient lists ----------

    def new_group(self):
        g = nl.Group.new(_("Neue Liste"))
        self.model.save_group(g)
        self.refresh_side(select=g.id)

    def open_group(self, group):
        self.group, self.doc = group, None
        self._update_buttons()
        page = self.group_page
        while (child := page.get_first_child()) is not None:
            page.remove(child)
        fields = Adw.PreferencesGroup()
        name = Adw.EntryRow(title=_("Name der Liste"), text=group.name)
        name.connect("changed", lambda r: (setattr(group, "name", r.get_text()), self.changed()))
        fields.add(name)
        greeting = Adw.EntryRow(title=_("Anrede für alle (statt Vorname)"), text=group.anrede)
        greeting.connect("changed", lambda r: (setattr(group, "anrede", r.get_text()), self.changed()))
        fields.add(greeting)
        page.append(fields)
        members = Adw.PreferencesGroup(title=ngettext("{n} Person", "{n} Personen", len(group.active())),
                                       description=_("Wer sich per Antwort abmeldet, wird hier automatisch als abgemeldet markiert."))
        add_row = Gtk.Box(spacing=6)
        paste = Gtk.Button(label=_("Adressen einfügen …"))
        paste.connect("clicked", lambda *_a: self.paste_addresses(group))
        known = Gtk.Button(label=_("Aus E-Mails übernehmen …"))
        known.connect("clicked", lambda b: self.pick_known(group, b))
        add_row.append(paste)
        add_row.append(known)
        members.set_header_suffix(add_row)
        for m in group.mitglieder:
            row = Adw.ActionRow(title=m.name or m.adresse, subtitle=m.adresse if m.name else "")
            if m.abgemeldet:
                row.add_suffix(Gtk.Label(label=_("abgemeldet"), css_classes=["dim-label", "caption"]))
                again = Gtk.Button(label=_("Wieder aufnehmen"), css_classes=["flat"], valign=Gtk.Align.CENTER)
                again.connect("clicked", lambda _b, m=m: (setattr(m, "abgemeldet", False), self.changed(), self.open_group(group)))
                row.add_suffix(again)
            remove = Gtk.Button(icon_name="window-close-symbolic", css_classes=["flat", "circular"], valign=Gtk.Align.CENTER, tooltip_text=_("Entfernen"))
            remove.connect("clicked", lambda _b, m=m: (group.mitglieder.remove(m), self.changed(), self.open_group(group)))
            row.add_suffix(remove)
            members.add(row)
        if not group.mitglieder:
            members.add(Adw.ActionRow(title=_("Noch niemand in dieser Liste.")))
        page.append(members)
        self.editor.set_visible_child_name("liste")

    def paste_addresses(self, group):
        view = Gtk.TextView(wrap_mode=Gtk.WrapMode.WORD_CHAR, top_margin=6, left_margin=6, right_margin=6, bottom_margin=6)
        view.set_size_request(380, 160)
        dialog = Adw.AlertDialog(heading=_("Adressen einfügen"), body=_("Eine Person pro Zeile oder durch Kommas getrennt – "
                                                                          "„Erika Beispiel <erika@beispiel.de>“ oder nur die Adresse."),
                                 extra_child=Gtk.ScrolledWindow(child=view, min_content_height=160))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("add", _("Hinzufügen"))
        dialog.set_response_appearance("add", Adw.ResponseAppearance.SUGGESTED)

        def answered(_d, response):
            if response != "add":
                return
            buffer = view.get_buffer()
            n = group.add_text(buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), False))
            self.flush()
            self.toasts.add_toast(Adw.Toast(title=ngettext("{n} Person hinzugefügt.", "{n} Personen hinzugefügt.", n)))
            self.refresh_side(select=group.id)
        dialog.connect("response", answered)
        dialog.present(self)

    def pick_known(self, group, button):
        people = [p for p in self.model.store.people() if p.address.lower() not in {m.adresse.lower() for m in group.mitglieder}]
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, margin_top=8, margin_bottom=8, margin_start=8, margin_end=8)
        search = Gtk.SearchEntry(placeholder_text=_("Suchen"))
        box.append(search)
        listbox = Gtk.ListBox(selection_mode=Gtk.SelectionMode.NONE)
        checks = []
        for p in people:
            check = Gtk.CheckButton(label=f"{p.name} <{p.address}>" if p.name else p.address)
            check.person = p
            listbox.append(check)
            checks.append(check)
        listbox.set_filter_func(lambda row: search.get_text().lower() in row.get_child().get_label().lower())
        search.connect("search-changed", lambda *_a: listbox.invalidate_filter())
        box.append(Gtk.ScrolledWindow(child=listbox, min_content_height=260, min_content_width=360))
        take = Gtk.Button(label=_("Übernehmen"), css_classes=["suggested-action"])
        box.append(take)
        popover = Gtk.Popover(child=box)
        popover.set_parent(button)

        def apply(*_a):
            chosen = [c.person for c in checks if c.get_active()]
            for p in chosen:
                group.mitglieder.append(nl.Member(p.name, p.address))
            popover.popdown()
            self.flush()
            self.refresh_side(select=group.id)
        take.connect("clicked", apply)
        popover.connect("closed", lambda p: GLib.idle_add(lambda: p.unparent() and False))
        popover.popup()

    # ---------- deleting and sending ----------

    def ask_delete(self):
        what = self.doc.titel if self.doc else self.group.name if self.group else ""
        dialog = Adw.AlertDialog(heading=_("„{name}“ löschen?", name=what or _("Ohne Titel")))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("delete", _("Löschen"))
        dialog.set_response_appearance("delete", Adw.ResponseAppearance.DESTRUCTIVE)

        def answered(_d, response):
            if response != "delete":
                return
            if self.doc:
                self.model.delete_newsletter(self.doc)
            elif self.group:
                self.model.delete_group(self.group)
            self.doc = self.group = None
            self._save_timer and GLib.source_remove(self._save_timer)
            self._save_timer = None
            self.refresh_side()
            self.editor.set_visible_child_name("leer")
            self._update_buttons()
        dialog.connect("response", answered)
        dialog.present(self)

    def ask_send(self):
        if self.doc is None:
            return
        self.flush()
        groups = self.model.groups()
        accounts = self.model.enabled_accounts()
        if not groups:
            self.toasts.add_toast(Adw.Toast(title=_("Lege zuerst links eine Empfängerliste an.")))
            return
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        group_drop = Gtk.DropDown.new_from_strings([f"{g.name} ({len(g.active())})" for g in groups])
        group_drop.set_selected(next((i for i, g in enumerate(groups) if g.id == self.doc.gruppe), 0))
        box.append(Gtk.Label(label=_("An die Liste"), xalign=0, css_classes=["caption-heading"]))
        box.append(group_drop)
        account_drop = Gtk.DropDown.new_from_strings([f"{a.label} – {a.email}" for a in accounts])
        account_drop.set_selected(next((i for i, a in enumerate(accounts) if a.id == self.doc.konto), 0))
        if len(accounts) > 1:
            box.append(Gtk.Label(label=_("Von"), xalign=0, css_classes=["caption-heading"]))
            box.append(account_drop)
        single = Gtk.CheckButton(label=_("Einzeln – jede Person bekommt ihre eigene E-Mail mit ihrem Vornamen"), active=self.doc.einzeln)
        together = Gtk.CheckButton(label=_("Gemeinsam – eine E-Mail, alle in Blindkopie"), group=single, active=not self.doc.einzeln)
        box.append(single)
        box.append(together)
        box.append(Gtk.Label(label=_("Keine Zählpixel, keine gezählten Links. Unten in jeder E-Mail steht, wie man sich abmeldet."),
                             xalign=0, wrap=True, css_classes=["dim-label", "caption"]))
        dialog = Adw.AlertDialog(heading=_("„{name}“ senden", name=self.doc.titel or _("Ohne Titel")), extra_child=box)
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("send", _("Senden"))
        dialog.set_response_appearance("send", Adw.ResponseAppearance.SUGGESTED)

        def answered(_d, response):
            if response != "send":
                return
            group = groups[group_drop.get_selected()]
            account = accounts[account_drop.get_selected()] if accounts else None
            self.doc.gruppe, self.doc.konto, self.doc.einzeln = group.id, account.id if account else 0, single.get_active()
            self.flush()
            result = self.model.send_newsletter(self.doc, group, account)
            if isinstance(result, int):
                self.toasts.add_toast(Adw.Toast(title=ngettext("{n} E-Mail liegt im Postausgang und geht gleich hinaus.",
                                                               "{n} E-Mails liegen im Postausgang und gehen gleich hinaus.", result)))
            else:
                self.toasts.add_toast(Adw.Toast(title=result))
        dialog.connect("response", answered)
        dialog.present(self)
