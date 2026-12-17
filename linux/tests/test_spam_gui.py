"""Card f9219d89 on Ubuntu: the Spam tab, Postfach-Verhalten, the banners, brown junk rows, the blocked sign and erasing the
trash – in the real window with the demo server (invented mails only). Headless like test_gui.py:
    python3 tests/test_spam_gui.py [--shots DIR]"""
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_gui as t
from test_gui import Adw, GLib, settle, wait_for, shot, walk, app_module


class Probe(app_module.Application):
    def do_command_line(self, cl):
        r = app_module.Application.do_command_line(self, cl)
        GLib.idle_add(self.go, priority=GLib.PRIORITY_LOW)
        return r

    def go(self):
        try:
            self.checks()
            print("ok – Spam-Oberfläche")
            code = 0
        except Exception:
            import traceback; traceback.print_exc(); code = 1
        sys.stdout.flush(); os._exit(code)

    def checks(self):
        from limail.preferences import Preferences
        from limail.mail.client import INBOX, JUNK, TRASH
        from limail import spam
        w, m = self.window, self.model
        w.set_default_size(1320, 840)
        assert wait_for(lambda: not m.syncing and m.store.list(list(m.inboxes())), 15)
        settle(0.5)
        prefs = Preferences(w, m); prefs.present(w); prefs.set_visible_page_name("spam"); settle(0.5)
        shot(prefs, "20-spam.png")
        assert prefs.get_title() == "Spam"
        radios = [r.get_title() for r in walk(prefs) if isinstance(r, Adw.ActionRow) and isinstance(r.get_activatable_widget(), t.Gtk.CheckButton)]
        assert "Als Spam markieren, aber im Posteingang belassen" in radios and "In den Papierkorb bewegen" in radios, radios
        # Michelle 25.10.: bei 725 px war Text abgeschnitten – Apples Optionsfelder zeigen ihn ganz.
        prefs.close(); settle(0.2)
        w.set_default_size(725, 700); settle(0.5)
        prefs = Preferences(w, m); prefs.present(w); prefs.set_visible_page_name("spam"); settle(0.6)
        shot(prefs, "20b-spam-725.png")
        prefs.set_visible_page_name("accounts"); settle(0.3)
        for row in walk(prefs):
            if isinstance(row, Adw.ExpanderRow):
                row.set_expanded(True); break
        settle(0.4)
        titles = [r.get_title() for r in walk(prefs) if isinstance(r, Adw.ComboRow)]
        assert "Postfach „Papierkorb“" in titles and "E-Mails endgültig löschen" in titles, titles
        shot(prefs, "21-postfach-verhalten.png")
        prefs.close(); settle(0.3)
        account = m.accounts()[0]
        # Postfach-Verhalten: Papierkorb „Keine“ und zurück
        m.set_role_box(account.id, TRASH, "-")
        assert m.store.mailbox_of(account.id, TRASH) is None
        m.set_role_box(account.id, TRASH, None)
        assert m.store.mailbox_of(account.id, TRASH)
        # Banner „Kein Spam“ für eine im Eingang markierte Mail
        inbox = m.store.mailbox_of(account.id, INBOX)
        mail = m.store.list([(account.id, inbox)])[0]
        m.store.set_spam_urteil(mail.header.sender_address, True)
        assert m.spam_marked(mail)
        m.changed("mails")
        w.reader.show(mail, force=True); settle(1.5)
        labels = [b.get_label() for b in walk(w.reader) if isinstance(b, t.Gtk.Button)]
        assert "Kein Spam" in labels, labels
        assert wait_for(lambda: any(l.has_css_class("junk") for l in walk(w.list) if isinstance(l, t.Gtk.Label)), 5), "keine braune Zeile"
        shot(w, "22-banner-spam.png")
        next(b for b in walk(w.reader) if isinstance(b, t.Gtk.Button) and b.get_label() == "Kein Spam").emit("clicked")
        settle(0.8)
        assert not m.spam_marked(mail)
        # Blockiert, markiert im Eingang
        m.store.set_blocked(mail.header.sender_address, True)
        m.set_spam_setting(spam.BLOCKIERT_AKTION, spam.MARKIEREN)
        w.reader.show(mail, force=True); settle(1.5)
        button = next(b for b in walk(w.reader) if isinstance(b, t.Gtk.Button) and b.get_label() == "Einstellungen")
        m.changed("mails")
        assert wait_for(lambda: any(isinstance(i, t.Gtk.Image) and i.get_icon_name() == "limail-blocked-symbolic" for i in walk(w.list)), 5)
        shot(w, "23-banner-blockiert.png")
        button.emit("clicked"); settle(0.6)
        dialog = w.get_visible_dialog()
        assert dialog is not None and dialog.get_visible_page_name() == "spam"
        dialog.close(); settle(0.3)
        m.store.set_blocked(mail.header.sender_address, False)
        # Sortieren nach (Paket 2): die Menüaktion stellt das Modell um
        w.lookup_action("sort-by").change_state(GLib.Variant("s", "von")); settle(0.3)
        assert m.sort_by() == "von"
        w.lookup_action("sort-by").change_state(GLib.Variant("s", "datum"))
        # Paket 3: „Sichern unter …“ (.eml) und „Als PDF exportieren …“ schreiben die Dateien
        import tempfile
        from gi.repository import Gio
        out = tempfile.mkdtemp(prefix="limail-export-")
        m.body(mail, lambda b, _p: None); settle(1.0)
        w._save_dialog = lambda title, name, write: write(Gio.File.new_for_path(os.path.join(out, name)))
        w.list.select_index(0); settle(0.5)
        w.lookup_action("save-mail").activate(None); settle(1.0)
        w.lookup_action("export-pdf").activate(None)
        assert wait_for(lambda: any(f.endswith(".pdf") and os.path.getsize(os.path.join(out, f)) > 0 for f in os.listdir(out)), 15), os.listdir(out)
        eml = [f for f in os.listdir(out) if f.endswith(".eml")]
        assert eml and open(os.path.join(out, eml[0]), "rb").read().lstrip().split(b"\n")[0].count(b":"), eml
        # Rechtschreibung (Paket 3): beim Eingeben rot unterstrichen, Zitate nicht; „Vor dem Senden“ fragt erst
        from limail import spelling
        if spelling.Checker("de").available:
            before = set(w.compose_windows)
            w.lookup_action("compose").activate(None); settle(0.6)
            c = w.compose_windows[(set(w.compose_windows) - before).pop()]
            buf = c.text.get_buffer()
            buf.set_text("Ein Tset mit Fehler\n> Ein Tset im Zitat")
            settle(0.8)
            tag = buf.get_tag_table().lookup("rechtschreibung")
            assert buf.get_iter_at_offset(5).has_tag(tag) and not buf.get_iter_at_offset(0).has_tag(tag)
            assert not buf.get_iter_at_offset(len("Ein Tset mit Fehler\n> Ein T")).has_tag(tag)
            shot(c, "25-rechtschreibung.png")
            m.store.set_setting("rechtschreibung", "senden")
            buf.set_text("Ein Tset"); settle(0.6)
            assert not buf.get_iter_at_offset(5).has_tag(tag)        # „Vor dem Senden“: beim Tippen nichts
            c.to.set_text("bernd@limail.test")
            c.send(); settle(0.5)
            assert c.get_visible_dialog() is not None and buf.get_iter_at_offset(5).has_tag(tag)
            c.get_visible_dialog().force_close()
            m.store.set_setting("rechtschreibung", "eingeben")
            c.destroy()   # without „Entwurf sichern?“
            settle(0.3)
        # Papierkorb endgültig löschen (Dialog, dann wirklich)
        trash = m.store.mailbox_of(account.id, TRASH)
        m.trash([mail]); settle(1.5)
        assert wait_for(lambda: not m.syncing, 15)
        m.refresh({account.id: [trash]})
        assert wait_for(lambda: m.store.list([(account.id, trash)]), 8), "nichts im Papierkorb"
        w.sidebar.ask_erase(account.id, trash, TRASH); settle(0.5)
        shot(w, "24-papierkorb-leeren.png")
        dlg = w.get_visible_dialog()
        assert dlg is not None and dlg.get_heading() == "Objekte im Papierkorb endgültig löschen?"
        dlg.emit("response", "erase"); dlg.force_close()
        assert wait_for(lambda: not m.store.list([(account.id, trash)]), 8), "Papierkorb nicht leer"


store, backend, vault = app_module.demo()
Probe(store, backend, vault, application_id="io.github.veritasx1.LiMail.Probe").run(sys.argv[:1])
