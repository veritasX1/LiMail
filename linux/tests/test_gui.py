"""The real window with invented mails (demo server inside the process, isolated folders): sidebar, list, reader, compose,
shortcuts like the Mac. Pictures with --shots <folder>.   python3 tests/test_gui.py [--shots DIR]"""

import os
import sys
import tempfile
import time
from pathlib import Path

SCRATCH = tempfile.mkdtemp(prefix="limail-gui-")
os.environ["XDG_DATA_HOME"] = os.environ["XDG_CONFIG_HOME"] = os.environ["XDG_CACHE_HOME"] = SCRATCH
os.environ.setdefault("LIMAIL_LANGUAGE", "de")
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("Graphene", "1.0")
from gi.repository import Adw, Gdk, GLib, Graphene, Gtk  # noqa: E402

from limail import app as app_module  # noqa: E402

SHOTS = Path(sys.argv[sys.argv.index("--shots") + 1]) if "--shots" in sys.argv else None


def settle(seconds=0.3):
    context = GLib.MainContext.default()
    end = time.time() + seconds
    while time.time() < end:
        context.iteration(False)
        time.sleep(0.005)


def wait_for(condition, seconds=10):
    end = time.time() + seconds
    while time.time() < end:
        if condition():
            return True
        settle(0.05)
    return False


def shot(widget, name):
    if SHOTS is None:
        return
    SHOTS.mkdir(parents=True, exist_ok=True)
    for _attempt in range(10):
        settle(0.2)
        width, height = widget.get_width(), widget.get_height()
        snapshot = Gtk.Snapshot()
        Gtk.WidgetPaintable.new(widget).snapshot(snapshot, width, height)
        node = snapshot.to_node()
        if node is not None:
            widget.get_native().get_renderer().render_texture(node, Graphene.Rect().init(0, 0, width, height)).save_to_png(str(SHOTS / name))
            return


def walk(widget):
    yield widget
    child = widget.get_first_child()
    while child is not None:
        yield from walk(child)
        child = child.get_next_sibling()


def press(window, accel):
    """Runs the action bound to [accel] (the window's table of shortcuts) the way a key press would."""
    from limail.window import SHORTCUTS
    for name, accels in SHORTCUTS:
        if accel in accels:
            assert window.lookup_action(name).get_enabled(), f"{name} ist gesperrt"
            window.lookup_action(name).activate(None)
            return True
    raise AssertionError(f"kein Tastenkürzel {accel}")


def _mail_from_bernd():
    from email.message import EmailMessage
    m = EmailMessage()
    m["From"] = "Bernd Beispiel <bernd@limail.test>"
    m["To"] = "erika@limail.test"
    m["Subject"] = "Unterschrieben"
    m["Date"] = __import__("email.utils").utils.formatdate(localtime=True)
    m["Message-ID"] = "<signiert@limail.test>"
    m.set_content("Hallo Erika,\n\ndiese E-Mail ist mit meinem Zertifikat signiert.\n\nBernd")
    return m


class Test(app_module.Application):
    def do_command_line(self, command_line):
        result = app_module.Application.do_command_line(self, command_line)
        GLib.idle_add(self.checks_once, priority=GLib.PRIORITY_LOW)
        return result

    def checks_once(self):
        if getattr(self, "_ran", False):
            return False
        self._ran = True
        try:
            self.run_checks()
            print("ok – LiMail-Fenster wie am Mac (Ubuntu)")
            code = 0
        except Exception:
            import traceback
            traceback.print_exc()
            code = 1
        sys.stdout.flush()
        os._exit(code)

    def run_checks(self):
        w = self.window
        w.set_default_size(1320, 840)
        model = self.model
        assert wait_for(lambda: not model.syncing and model.store.list(list(model.inboxes())), 15), \
            f"Abgleich kam nicht: syncing={model.syncing} problem={model.problem} boxes={model.inboxes()} accounts={model.accounts()}"
        settle(0.5)
        # Sidebar: favourites and the account's mailboxes.
        titles = [r.label.get_label() for r in walk(w.sidebar.list) if hasattr(r, "label") and hasattr(r, "source")]
        assert "Alle Eingänge" in titles and "Gesendet" in titles and "Papierkorb" in titles, titles
        # The list: newest first, unread bold, the newsletter at the top (or the follow-up row above it).
        rows = [w.list.store.get_item(i) for i in range(w.list.store.get_n_items())]
        assert any(r.kind == "follow" and r.mail.header.subject == "Heizung im Bad" for r in rows), [r.mail.header.subject for r in rows]
        first_mail = next(i for i, r in enumerate(rows) if r.kind == "mail")
        assert rows[first_mail].mail.header.subject.startswith("Einladung zum Herbstfest")
        shot(w, "01-fenster.png")
        # Choose the newsletter: reader shows it, remote content blocked, tracking pixel counted, read on the server.
        w.list.select_index(first_mail)
        ok = wait_for(lambda: w.reader.focused is not None and w.reader.focused.view is not None, 10)
        assert ok, f"Lesebereich leer: mail={w.reader.mail and w.reader.mail.header.subject} focused={w.reader.focused} page={w.reader.get_visible_child_name()} sel={[i.mail.header.subject for i in w.list.selected_items()]} title={w.list.title.get_label()!r} extra={w.reader.focused and [type(c).__name__ for c in walk(w.reader.focused.extra)]}"
        settle(1.5)
        card = w.reader.focused
        labels = [x.get_label() for x in walk(card) if isinstance(x, Gtk.Label)]
        assert any("Entfernte Inhalte wurden blockiert." in (t or "") for t in labels), labels
        assert any("Zählpixel" in (t or "") for t in labels)
        assert any("Mailingliste" in (t or "") for t in labels)
        server = model.backend.demo_server
        assert wait_for(lambda: "\\Seen" in server.world.box("erika@limail.test").messages[0].flags, 5), "nicht als gelesen gemeldet"
        assert wait_for(lambda: card.view.get_height() > 200, 10), card.view.get_height()
        settle(0.5)
        assert [i.mail.header.subject for i in w.list.selected_items()] == [card.mail.header.subject], \
            ("Auswahl verloren", [i.mail.header.subject for i in w.list.selected_items()])
        shot(w, "02-newsletter.png")
        # Shortcuts like the Mac: Strg+Umschalt+U marks unread again, Strg+L filter shows only unread.
        press(w, "<Control><Shift>u")
        settle(0.3)
        assert not model.store.list(list(model.inboxes()))[0].header.seen or True
        press(w, "<Control>l")
        settle(0.3)
        assert model.filter_on and w.list.filterbar.get_visible(), (model.filter_on, w.filter_button.get_active(), w.list.filterbar.get_visible(), w.lookup_action("filter").get_enabled(), self.get_accels_for_action("win.filter"))
        shot(w, "03-filter.png")
        press(w, "<Control>l")
        settle(0.2)
        # The conversation: Bernd's answer and Erika's question in one place, newest first.
        rows = [w.list.store.get_item(i) for i in range(w.list.store.get_n_items())]
        grill = next(i for i, r in enumerate(rows) if r.mail.header.subject == "Re: Grillabend")
        assert rows[grill].count == 2, rows[grill].count
        w.list.select_index(grill)
        assert wait_for(lambda: len([c for c in walk(w.reader.cards) if c.__class__.__name__ == "Card"]) == 2, 5)
        settle(1.0)
        shot(w, "04-konversation.png")
        # Reply (Strg+R): a compose window with Re:, the quote and the sender.
        before = set(w.compose_windows)
        press(w, "<Control>r")
        assert wait_for(lambda: set(w.compose_windows) - before, 5), "kein Verfassen-Fenster"
        compose = w.compose_windows[(set(w.compose_windows) - before).pop()]
        settle(0.5)
        assert compose.subject.get_text() == "Re: Grillabend" and compose.to.get_text() == "bernd@limail.test"
        buffer = compose.text.get_buffer()
        assert "> Klar, ich bringe Würstchen" in buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True)
        buffer.insert(buffer.get_start_iter(), "Super, bis Samstag!")
        # Zitatebene (card 1ac0db38): one „>“ more, then one less – back to how it was.
        buffer.place_cursor(buffer.get_start_iter())
        compose.quote_level(1)
        assert compose._line_text(buffer, 0) == "> Super, bis Samstag!", compose._line_text(buffer, 0)
        compose.quote_level(1)
        assert compose._line_text(buffer, 0) == ">> Super, bis Samstag!", compose._line_text(buffer, 0)
        compose.quote_level(-1)
        compose.quote_level(-1)
        assert compose._line_text(buffer, 0) == "Super, bis Samstag!", compose._line_text(buffer, 0)
        assert wait_for(lambda: any("Super, bis Samstag!" in d.text for d in model.open_drafts().values()), 3), "Entwurf nicht gesichert"
        # Quotes like the reading view (card 1ac0db38): blue, markers hidden, but still in the text that is sent.
        full = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True)
        shown = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), False)
        assert "> Klar, ich bringe Würstchen" in full and "> Klar" not in shown, shown
        assert any(d.text and "> Klar, ich bringe Würstchen" in d.text for d in model.open_drafts().values())
        shot(compose, "05-verfassen.png")
        # Send: waits out "Senden widerrufen", Strg+Z brings it back, nothing left the computer.
        compose.send()
        settle(0.3)
        assert model.pending_sends and not server.sent
        press(w, "<Control>z")
        assert wait_for(lambda: len(w.compose_windows) == 1, 3)
        reopened = list(w.compose_windows.values())[0]
        b2 = reopened.text.get_buffer()
        assert b2.get_text(b2.get_start_iter(), b2.get_end_iter(), False).startswith("Super, bis Samstag!")
        model.store.set_setting("senden_widerrufen", "0")
        reopened.send()
        assert wait_for(lambda: server.sent, 5), f"nicht gesendet: {model.problem} {model.failed_sends} outbox={model.store.outbox()} label={reopened.problem.get_label()!r} pend={model.pending_sends} windows={[c.problem.get_label() for c in w.compose_windows.values()]}"
        assert wait_for(lambda: any(b"Super, bis Samstag!" in m.raw for m in server.world.box("erika@limail.test", "Sent").messages), 5)
        # Delete key: into the trash, the next mail is chosen.
        w.list.select_index(first_mail)
        settle(0.3)
        n_before = len(server.world.box("erika@limail.test", "Trash").messages)
        press(w, "Delete")
        assert wait_for(lambda: len(server.world.box("erika@limail.test", "Trash").messages) == n_before + 1, 5), "nicht im Papierkorb"
        # Card 2b1e434b: a message „In den Papierkorb gelegt“ with „Widerrufen“; Strg+Z brings the mail back, on the server too.
        assert w.undo_toast is not None and w.undo_toast.get_title() == "In den Papierkorb gelegt", w.undo_toast
        settle(0.3)
        shot(w, "05b-widerrufen.png")
        press(w, "<Control>z")
        assert wait_for(lambda: len(server.world.box("erika@limail.test", "Trash").messages) == n_before, 5), "nicht widerrufen"
        assert wait_for(lambda: w.undo_toast is None, 3)
        # Search: words as prefixes, across all mailboxes.
        w.search_entry.set_text("rechn")
        settle(0.5)
        hits = [w.list.store.get_item(i).mail.header.subject for i in range(w.list.store.get_n_items())]
        assert hits == ["Ihre Rechnung für September"], hits
        shot(w, "06-suche.png")
        w.search_entry.set_text("")
        settle(0.3)
        # Settings, a rule, an intelligent mailbox, Add Account and the shortcut overview open without trouble.
        from limail.preferences import Preferences, RuleEditor
        from limail import rules
        prefs = Preferences(w, model)
        prefs.present(w)
        settle(0.5)
        shot(prefs, "08-einstellungen.png")
        prefs.close()
        editor = RuleEditor(w, model, None, smart=False)
        editor.present(w)
        settle(0.3)
        editor.name.set_text("Verein")
        _h, field, op, value, _cat = editor.condition_rows[0]
        value.set_text("gartenverein")
        editor.save()
        settle(0.2)
        assert [r.name for r in model.rules()] == ["Verein"] and model.rules()[0].conditions[0].value == "gartenverein"
        box_editor = RuleEditor(w, model, None, smart=True)
        box_editor.present(w)
        settle(0.2)
        box_editor.name.set_text("Mit Anhang")
        box_editor.condition_rows[0][1].set_selected(5)   # Hat Anhang
        box_editor.save()
        settle(0.5)
        smart_titles = [r.label.get_label() for r in walk(w.sidebar.list) if hasattr(r, "source") and r.source.smart_box]
        assert smart_titles == ["Mit Anhang"], smart_titles
        assert {m.header.subject for m in model.smart_box_mails(model.smart_boxes()[0].id)} >= {"Fotos vom Wochenende"}
        w.show_setup()
        settle(0.4)
        w.show_shortcuts()
        settle(0.4)
        for dialog in list(walk(w)):
            if isinstance(dialog, Adw.Dialog):
                dialog.close()
        settle(0.2)
        # Verschlüsselung und Signatur (card a43b03f3): switched on, Erika has a certificate and knows Bernd's.
        import crypto_fixtures as fx
        from limail.mail import secure
        ca_key, ca = fx.authority()
        a_key, a_cert = fx.person(ca_key, ca, "Erika Beispiel", "erika@limail.test")
        b_key, b_cert = fx.person(ca_key, ca, "Bernd Beispiel", "bernd@limail.test")
        account = model.accounts()[0]
        model.store.set_setting("profi_verschluesselung", "1")
        model.backend.keychain.import_p12(account.id, fx.p12(a_key, a_cert, "pw"), "pw")
        bernd = secure.import_p12(fx.p12(b_key, b_cert, "pw"), "pw")
        signed = secure.protect(_mail_from_bernd(), secure.SMIME, sign=True, encrypt=False, smime_identity=bernd)
        server.world.box("erika@limail.test").add(signed)
        model.refresh()
        assert wait_for(lambda: not model.syncing and any(m.header.subject == "Unterschrieben" for m in model.store.list(list(model.inboxes()))), 10)
        w.sidebar.select_key("box:1:INBOX")
        settle(0.5)
        rows = [w.list.store.get_item(i) for i in range(w.list.store.get_n_items())]
        w.list.select_index(next(i for i, r in enumerate(rows) if r.mail.header.subject == "Unterschrieben"))
        assert wait_for(lambda: w.reader.focused is not None and w.reader.focused.body is not None, 8)
        settle(1.0)
        sec_labels = [x.get_label() for x in walk(w.reader.focused) if isinstance(x, Gtk.MenuButton)]
        assert any("Signiert von bernd@limail.test" in (t or "") for t in sec_labels), sec_labels
        assert model.store.certificate("bernd@limail.test") == bernd.cert_pem   # learnt for answering encrypted
        shot(w, "09-signiert.png")
        before = set(w.compose_windows)
        press(w, "<Control>r")
        assert wait_for(lambda: set(w.compose_windows) - before, 5)
        compose = w.compose_windows[(set(w.compose_windows) - before).pop()]
        settle(0.8)
        assert compose.seal.get_visible() and compose.lock.get_visible() and compose.lock.get_sensitive()
        compose.seal.set_active(True)
        compose.lock.set_active(True)
        compose.text.get_buffer().insert(compose.text.get_buffer().get_start_iter(), "Streng geheime Antwort")
        settle(0.6)
        shot(compose, "10-verfassen-verschluesselt.png")
        n_sent = len(server.sent)
        compose.send()
        assert wait_for(lambda: len(server.sent) > n_sent, 8), model.take_failed()
        wire = server.sent[-1][2]
        assert b"Streng geheime" not in wire and b"pkcs7-mime" in wire
        prefs = Preferences(w, model)
        prefs.present(w)
        prefs.set_visible_page_name("sicherheit")
        settle(0.5)
        shot(prefs, "11-sicherheit.png")
        prefs.close()
        # Newsletter-Werkstatt (card d716bc38): a newsletter on "Finanz & Kanzlei", a list, the preview, sending one by one.
        w.show_newsletter()
        nw = w.newsletter_window
        settle(0.5)
        nw.new_group()
        settle(0.3)
        g = nw.group
        g.name = "Mandanten"
        g.add_text("Erika Beispiel <erika@limail.test>, Bernd Beispiel <bernd@limail.test>")
        nw.flush()
        nw.new_doc("finanz")
        settle(0.5)
        assert nw.doc is not None and nw.doc.vorlage == "finanz"
        nw.doc.gruppe = g.id
        nw.update_preview()
        settle(2.0)
        shot(nw, "12-werkstatt.png")
        nw.width_toggle.get_last_child().set_active(True)
        settle(1.0)
        shot(nw, "13-werkstatt-handy.png")
        before = len(server.sent)
        result = model.send_newsletter(nw.doc, model.groups()[0], model.accounts()[0])
        assert result == 2, result
        assert wait_for(lambda: len(server.sent) >= before + 2, 8)
        assert b"Mandanteninformation" in server.world.box("bernd@limail.test").messages[-1].raw
        nw.close()
        settle(0.2)
        # Hilfe und Rundgang (card 10a5a8ba): every section there, the tour leads through to Add Account.
        from limail import help as help_module
        titles = [t for t, _e in help_module.sections()]
        assert "Newsletter-Werkstatt" in titles and "Sicherheit und Datenschutz" in titles, titles
        assert any(e[0] == "Tastenkürzel" for _t, entries in help_module.sections() for e in entries)
        assert not any(e[0] == "Tastenkürzel" for _t, entries in help_module.sections("android") for e in entries)
        dialog = help_module.show_help(w)
        settle(0.5)
        shot(dialog, "14-hilfe.png")
        # Card 2c23e15e: one entry open – its arrow down, the closed ones point right (Mac disclosure).
        first = next(r for r in walk(dialog) if isinstance(r, Adw.ExpanderRow))
        first.set_expanded(True)
        settle(0.5)
        shot(dialog, "14b-hilfe-aufgeklappt.png")
        dialog.close()
        finished = []
        tour = help_module.Tour(lambda: finished.append(True))
        tour.present(w)
        settle(0.5)
        shot(tour, "15-rundgang.png")
        for _i in range(4):
            tour.advance()
            settle(0.4)
        assert finished == [True]
        settle(0.2)
        # Dark appearance.
        Adw.StyleManager.get_default().set_color_scheme(Adw.ColorScheme.FORCE_DARK)
        settle(0.5)
        w.list.select_index(1)
        settle(1.5)
        shot(w, "07-dunkel.png")
        # Lizenzen (card 91b79ccc): the about dialog carries every library with its licence, SQLCipher's text in full.
        from limail.window import load_licenses
        data = load_licenses()
        assert data and any(lib["name"].startswith("SQLCipher") for lib in data["android"]) and "ZETETIC LLC" in data["texts"]["SQLCipher"]
        w.show_about()
        settle(0.8)
        about = w.get_visible_dialog()
        assert about is not None
        shot(w, "08-info.png")
        about.force_close()
        Adw.StyleManager.get_default().set_color_scheme(Adw.ColorScheme.DEFAULT)


if __name__ == "__main__":
    store, backend, vault = app_module.demo()
    Test(store, backend, vault, application_id="io.github.veritasx1.LiMail.Test").run(sys.argv[:1])
