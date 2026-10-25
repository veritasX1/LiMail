"""Tastenkürzel (card c24fe199): the overview with Strg+? – the Mac's shortcuts with Strg for ⌘."""

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gtk

from .i18n import _

GROUPS = [
    (_("E-Mails"), [("<Control>n", _("Neue E-Mail")), ("<Control>r", _("Antworten")), ("<Control><Shift>r", _("Allen antworten")),
                    ("<Control><Shift>f", _("Weiterleiten")), ("<Control><Shift>e", _("Umleiten")), ("<Control><Shift>d", _("Senden (im Verfassen-Fenster)")),
                    ("<Control>z", _("Widerrufen")), ("<Control><Shift>n", _("Neue E-Mails abrufen"))]),
    (_("Ordnen"), [("<Control><Shift>u", _("Gelesen / ungelesen")), ("<Control><Shift>l", _("Markieren")),
                   ("<Control><Alt>a", _("Archivieren")), ("<Control><Shift>j", _("Spam")), ("Delete", _("Löschen")),
                   ("<Control><Alt>t", _("Nochmals in dasselbe Postfach bewegen"))]),
    (_("Ansicht"), [("<Control><Alt>s", _("Seitenleiste ein/aus")), ("<Control>l", _("Filter ein/aus")), ("<Control>f", _("Suchen")),
                    ("<Alt>Down", _("Nächste E-Mail")), ("<Alt>Up", _("Vorige E-Mail")), ("<Control><Alt>u", _("Quelltext zeigen")),
                    ("<Control>p", _("Drucken")), ("<Control><Shift>s", _("Sichern unter …")), ("<Control>comma", _("Einstellungen")), ("<Control>question", _("Diese Übersicht"))]),
]


def show_shortcuts(window):
    dialog = Adw.Dialog(title=_("Tastenkürzel"), content_width=520, content_height=620)
    page = Adw.PreferencesPage()
    for title, items in GROUPS:
        group = Adw.PreferencesGroup(title=title)
        for accel, label in items:
            row = Adw.ActionRow(title=label)
            row.add_suffix(Gtk.ShortcutLabel(accelerator=accel, valign=Gtk.Align.CENTER))
            group.add(row)
        page.add(group)
    view = Adw.ToolbarView(content=page)
    view.add_top_bar(Adw.HeaderBar())
    dialog.set_child(view)
    dialog.present(window)
