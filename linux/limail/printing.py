"""Drucken (card 8519ff3f): the mail with its header lines (Von, An, Kopie, Datum, Betreff), through the system's print
dialog – which also offers "Als PDF speichern". Remote images stay blocked unless the user loaded them."""

import html

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("WebKit", "6.0")
from gi.repository import GLib, Gtk, WebKit

from . import theme
from .i18n import _
from .mail import safehtml
from .reader import MailView


def _file_printer():
    """GTK's own file printer – its name is translated („In Datei drucken“), so it is found by what it is: virtual, takes PDF."""
    found = []

    def seen(printer, *_rest):
        if printer.is_virtual() and printer.accepts_pdf():
            found.append(printer.get_name())
            return True
        return False
    Gtk.enumerate_printers(seen, True)
    return found[0] if found else None


def print_mail(window, mail, body, pdf=None):
    """[pdf]: a Gio.File – then no dialog, the page goes straight into that PDF (Mac: Ablage › Als PDF exportieren …)."""
    h = mail.header
    lines = [(_("Von:"), f"{h.sender} <{h.sender_address}>" if h.sender != h.sender_address else h.sender_address),
             (_("An:"), ", ".join(h.to)), (_("Kopie:"), ", ".join(h.cc)), (_("Datum:"), theme.long_date(h.date)),
             (_("Betreff:"), h.subject)]
    head = "".join(f"<tr><td style='color:#6e6e73;padding-right:10px;vertical-align:top'>{html.escape(k)}</td>"
                   f"<td>{html.escape(v)}</td></tr>" for k, v in lines if v)
    allowed = window.model.remote_allowed(mail)
    if body is not None and body.html:
        content = safehtml.prepare(body.html, load_remote=allowed, cid=body.cid).html
    else:
        content = safehtml.plain_to_html(body.plain() if body else mail.preview).html
    page = (f"<table style='font:12px Inter,sans-serif;margin:0 0 14px 0;border-bottom:1px solid #ccc;padding-bottom:10px'>{head}</table>"
            + content)
    view = MailView(lambda _uri: None, open_network=allowed)
    window._print_view = view   # kept alive until printed

    def loaded(v, event):
        if event != WebKit.LoadEvent.FINISHED:
            return
        operation = WebKit.PrintOperation.new(v)
        operation.connect("finished", lambda *_a: setattr(window, "_print_view", None))
        if pdf is not None:
            settings = Gtk.PrintSettings()
            printer = _file_printer()
            if printer is None:
                operation.run_dialog(window)   # no file printer: the print dialog still offers „Als PDF speichern“
                return
            settings.set_printer(printer)
            settings.set(Gtk.PRINT_SETTINGS_OUTPUT_FILE_FORMAT, "pdf")
            settings.set(Gtk.PRINT_SETTINGS_OUTPUT_URI, pdf.get_uri())
            operation.set_print_settings(settings)
            GLib.idle_add(lambda: operation.print_() and False)
            return
        GLib.idle_add(lambda: operation.run_dialog(window) and False)
    view.connect("load-changed", loaded)
    view.show_html(page)
