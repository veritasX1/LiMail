"""Hilfe und Rundgang (card 10a5a8ba): the help covers every function, the short tour greets on the first start. The texts
come from shared/hilfe/hilfe.json (the same for Android) and are translated through the shared catalogue."""

import json
from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gtk

from .i18n import _

HERE = Path(__file__).resolve().parent
SOURCES = (HERE.parents[1] / "shared" / "hilfe" / "hilfe.json", HERE / "hilfe.json")
TOUR_ICONS = {"post": "mail-unread-symbolic", "schutz": "security-high-symbolic", "ordnung": "limail-flag-symbolic",
              "start": "avatar-default-symbolic"}


def content():
    for path in SOURCES:
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
    return {"abschnitte": [], "rundgang": []}


def sections(platform="ubuntu"):
    """[(section title, [(title, text)])], translated, only what concerns this platform."""
    out = []
    for section in content().get("abschnitte", []):
        entries = [(_(e["titel"]), _(e["text"])) for e in section.get("eintraege", []) if e.get("nur") in (None, platform)]
        if entries:
            out.append((_(section["titel"]), entries))
    return out


def show_help(parent, search=""):
    dialog = Adw.PreferencesDialog(title=_("Hilfe"), search_enabled=True, content_width=640, content_height=760)
    page = Adw.PreferencesPage(title=_("Hilfe"), icon_name="help-browser-symbolic")
    for title, entries in sections():
        group = Adw.PreferencesGroup(title=title)
        for entry_title, text in entries:
            row = Adw.ExpanderRow(title=entry_title)
            row.add_css_class("limail-help-entry")  # css_classes= würde „expander“/„empty“ von libadwaita löschen
            label = Gtk.Label(label=text, wrap=True, xalign=0, selectable=True, margin_top=10, margin_bottom=12, margin_start=12, margin_end=12)
            row.add_row(Adw.PreferencesRow(child=label, activatable=False))
            group.add(row)
        page.add(group)
    dialog.add(page)
    dialog.present(parent)
    return dialog


class Tour(Adw.Dialog):
    """Four short pages on the first start; "Los geht's" leads to Add Account."""

    def __init__(self, on_done):
        super().__init__(title="", content_width=520, content_height=460, can_close=True)
        self.on_done = on_done
        pages = content().get("rundgang", [])
        self.carousel = Adw.Carousel(hexpand=True, vexpand=True, allow_scroll_wheel=True)
        for p in pages:
            # hexpand: every page as wide as the carousel, so the neighbours stay outside (narrow English texts, card 5e324081)
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=14, valign=Gtk.Align.CENTER, hexpand=True, margin_start=40, margin_end=40)
            box.append(Gtk.Image(icon_name=TOUR_ICONS.get(p.get("symbol"), "mail-unread-symbolic"), pixel_size=72, css_classes=["limail-tour-icon"]))
            box.append(Gtk.Label(label=_(p["titel"]), css_classes=["title-1"], wrap=True, justify=Gtk.Justification.CENTER))
            box.append(Gtk.Label(label=_(p["text"]), wrap=True, justify=Gtk.Justification.CENTER, css_classes=["body"], max_width_chars=44))
            self.carousel.append(box)
        dots = Adw.CarouselIndicatorDots(carousel=self.carousel)
        self.next = Gtk.Button(label=_("Weiter"), css_classes=["suggested-action", "pill"], halign=Gtk.Align.CENTER)
        self.next.connect("clicked", lambda *_a: self.advance())
        skip = Gtk.Button(label=_("Überspringen"), css_classes=["flat"], halign=Gtk.Align.CENTER)
        skip.connect("clicked", lambda *_a: self.finish())
        self.carousel.connect("page-changed", lambda *_a: self.update())
        layout = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10, margin_bottom=22)
        layout.append(self.carousel)
        layout.append(dots)
        layout.append(self.next)
        layout.append(skip)
        view = Adw.ToolbarView(content=layout)
        view.add_top_bar(Adw.HeaderBar(show_title=False))
        self.set_child(view)
        self.connect("closed", lambda *_a: self.finish(closing=True))
        self.update()

    def update(self):
        last = round(self.carousel.get_position()) >= self.carousel.get_n_pages() - 1
        self.next.set_label(_("Los geht's") if last else _("Weiter"))

    def advance(self):
        index = round(self.carousel.get_position())
        if index >= self.carousel.get_n_pages() - 1:
            self.finish()
        else:
            self.carousel.scroll_to(self.carousel.get_nth_page(index + 1), True)

    def finish(self, closing=False):
        if getattr(self, "_done", False):
            return
        self._done = True
        if not closing:
            self.close()
        self.on_done()
