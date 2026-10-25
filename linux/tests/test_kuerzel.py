"""Jedes Tastenkürzel der Karte c24fe199 einmal: ist es der App bekannt (dieselbe Zuordnung, die ein Tastendruck nutzt),
und tut es, was es soll? Gibt eine Liste „Kürzel → Wirkung → ok“ aus – Michelles Nachweis, weil sich unter Wayland keine
Tasten an ein fremdes Fenster schicken lassen. Läuft mit dem Demo-Server in Wegwerf-Ordnern wie test_gui.

    python3 tests/test_kuerzel.py [--liste DATEI]
"""

import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_gui  # noqa: E402  (isolated folders, settle, wait_for, walk)
from test_gui import GLib, Gtk, settle, wait_for, walk  # noqa: E402

from limail import app as app_module  # noqa: E402
from limail import printing  # noqa: E402

LIST = Path(sys.argv[sys.argv.index("--liste") + 1]) if "--liste" in sys.argv else None
SHOWN = {"+": "+", "<Control>": "Strg+", "<Shift>": "Umschalt+", "<Alt>": "Alt+"}


def human(accel):
    text = accel
    for k, v in SHOWN.items():
        text = text.replace(k, v)
    return text.replace("comma", ",").replace("question", "?").replace("Down", "↓").replace("Up", "↑").replace("+n", "+N") \
        .replace("+r", "+R").replace("+f", "+F").replace("+d", "+D").replace("+j", "+J").replace("+l", "+L").replace("+a", "+A") \
        .replace("+t", "+T").replace("+s", "+S").replace("+u", "+U").replace("+p", "+P").replace("+z", "+Z")


class Kuerzel(app_module.Application):
    def do_command_line(self, command_line):
        result = app_module.Application.do_command_line(self, command_line)
        GLib.idle_add(self.checks_once, priority=GLib.PRIORITY_LOW)
        return result

    def checks_once(self):
        if getattr(self, "_ran", False):
            return False
        self._ran = True
        try:
            ok = self.run_checks()
            code = 0 if ok else 1
        except Exception:
            import traceback
            traceback.print_exc()
            code = 1
        sys.stdout.flush()
        os._exit(code)

    # ---------- helpers ----------

    def fire(self, accel):
        """Whatever the app has bound to [accel] – the very lookup GTK does for a key press – is run."""
        names = self.get_actions_for_accel(accel)
        assert names, f"{accel} ist keiner Aktion zugeordnet"
        scope, _dot, name = names[0].partition(".")
        target = self.window if scope == "win" else self
        action = target.lookup_action(name)
        assert action is not None and action.get_enabled(), f"{names[0]} fehlt oder ist gesperrt"
        action.activate(None)
        return names[0]

    def chosen(self):
        items = self.window.list.selected_items()
        return items[0].mail if items else None

    def choose(self, subject_start=None, index=None):
        w = self.window
        rows = [w.list.store.get_item(i) for i in range(w.list.store.get_n_items())]
        if index is None:
            index = next(i for i, r in enumerate(rows) if r.kind == "mail" and (subject_start is None or
                                                                                r.mail.header.subject.startswith(subject_start)))
        w.list.select_index(index)
        settle(0.4)
        return rows[index].mail

    def new_compose(self, before):
        w = self.window
        assert wait_for(lambda: set(w.compose_windows) - before, 5), "kein Verfassen-Fenster"
        return w.compose_windows[(set(w.compose_windows) - before).pop()]

    def close_composes(self):
        for c in list(self.window.compose_windows.values()):
            c.close()
        settle(0.3)

    def dialog(self):
        return self.window.get_visible_dialog()

    def close_dialog(self):
        d = self.dialog()
        if d is not None:
            d.force_close()
            settle(0.3)

    # ---------- the checks ----------

    def run_checks(self):
        w, model = self.window, self.model
        w.set_default_size(1320, 840)
        assert wait_for(lambda: not model.syncing and model.store.list(list(model.inboxes())), 15), "Abgleich kam nicht"
        settle(0.5)
        server = model.backend.demo_server
        model.store.set_setting("senden_widerrufen", "0")
        results = []

        def check(accel, effect, run):
            try:
                bound = run()
                results.append((accel, effect, "ok", bound))
            except AssertionError as e:
                results.append((accel, effect, f"FEHLER: {e}", ""))
            except Exception as e:   # noqa: BLE001 – every shortcut gets its line
                results.append((accel, effect, f"FEHLER: {type(e).__name__}: {e}", ""))
            self.close_dialog()
            settle(0.2)

        def compose_new():
            before = set(w.compose_windows)
            name = self.fire("<Control>n")
            c = self.new_compose(before)
            assert c.subject.get_text() == "" and c.to.get_text() == "", "Verfassen nicht leer"
            return name
        check("<Control>n", "neues, leeres Verfassen-Fenster", compose_new)

        def send_from_compose():
            c = next(iter(w.compose_windows.values()))
            c.to.set_text("bernd@limail.test")
            c.subject.set_text("Kürzeltest Senden")
            settle(0.2)
            sent_before = len(server.sent)
            wanted = Gtk.ShortcutTrigger.parse_string("<Control><Shift>d")
            controllers = [x for x in c.observe_controllers() if isinstance(x, Gtk.ShortcutController)]
            hits = [x.get_item(i) for x in controllers for i in range(x.get_n_items()) if x.get_item(i).get_trigger().equal(wanted)]
            assert hits, "Strg+Umschalt+D ist im Verfassen-Fenster nicht zugeordnet"
            hits[0].get_action().activate(Gtk.ShortcutActionFlags.EXCLUSIVE, c, None)
            assert wait_for(lambda: len(server.sent) > sent_before, 5), "nicht gesendet"
            return "Verfassen: Senden"
        check("<Control><Shift>d", "Verfassen: senden", send_from_compose)
        self.close_composes()

        mail = self.choose()

        def reply(accel, prefix, all_):
            def run():
                before = set(w.compose_windows)
                name = self.fire(accel)
                c = self.new_compose(before)
                assert c.subject.get_text().startswith(prefix), c.subject.get_text()
                if all_ is not None:
                    has_cc = bool(c.cc.get_text()) if hasattr(c, "cc") else False
                    assert all_ or not has_cc, "Antworten hat Kopie-Empfänger"
                self.close_composes()
                return name
            return run
        check("<Control>r", "Antworten (Re:, an den Absender)", reply("<Control>r", "Re:", False))
        check("<Control><Shift>r", "Allen antworten (Re:)", reply("<Control><Shift>r", "Re:", True))
        check("<Control><Shift>f", "Weiterleiten (Fwd:)", reply("<Control><Shift>f", "Fwd:", None))

        def toggle_read():
            m = self.choose()
            # Opening marks it read a moment later (like Apple) – wait for that, then the shortcut must turn it back.
            wait_for(lambda: model.store.get(m.account, m.mailbox, m.header.uid).header.seen, 3)
            settle(0.5)
            seen = model.store.get(m.account, m.mailbox, m.header.uid).header.seen
            name = self.fire("<Control><Shift>u")
            assert wait_for(lambda: model.store.get(m.account, m.mailbox, m.header.uid).header.seen != seen, 3), "Gelesen unverändert"
            self.fire("<Control><Shift>u")
            return name
        check("<Control><Shift>u", "gelesen/ungelesen umschalten", toggle_read)

        def flag():
            m = self.choose()
            was = m.header.flagged
            name = self.fire("<Control><Shift>l")
            assert wait_for(lambda: model.store.get(m.account, m.mailbox, m.header.uid).header.flagged != was, 3), "Markierung unverändert"
            self.fire("<Control><Shift>l")
            return name
        check("<Control><Shift>l", "markieren/Markierung entfernen", flag)

        def moves(accel, box):
            def run():
                m = self.choose()
                n = len(server.world.box("erika@limail.test", box).messages)
                name = self.fire(accel)
                assert wait_for(lambda: len(server.world.box("erika@limail.test", box).messages) == n + 1, 5), f"nicht in {box}"
                return name
            return run
        check("<Control><Alt>a", "archivieren (Server: Archive)", moves("<Control><Alt>a", "Archive"))
        check("<Control><Shift>j", "als Werbung (Server: Junk)", moves("<Control><Shift>j", "Junk"))

        def move_again():
            w.last_target = "Archive"
            return moves("<Control><Alt>t", "Archive")()
        check("<Control><Alt>t", "erneut bewegen (wie zuletzt: Archive)", move_again)
        check("Delete", "in den Papierkorb (Server: Trash)", moves("Delete", "Trash"))

        def undo_send():
            before = set(w.compose_windows)
            model.store.set_setting("senden_widerrufen", "10")
            self.fire("<Control>n")
            c = self.new_compose(before)
            c.to.set_text("bernd@limail.test")
            c.subject.set_text("Kürzeltest Widerrufen")
            settle(0.2)
            c.send()
            settle(0.3)
            assert model.pending_sends, "nichts wartet auf „Senden widerrufen“"
            before = set(w.compose_windows)
            name = self.fire("<Control>z")
            assert wait_for(lambda: set(w.compose_windows) - before, 3), "Verfassen kam nicht zurück"
            self.close_composes()
            model.store.set_setting("senden_widerrufen", "0")
            return name
        check("<Control>z", "Senden widerrufen (Entwurf kommt zurück)", undo_send)

        def filter_():
            was = w.filter_button.get_active()
            name = self.fire("<Control>l")
            assert w.filter_button.get_active() != was, "Filter unverändert"
            self.fire("<Control>l")
            return name
        check("<Control>l", "Filter ein/aus", filter_)

        def fetch():
            calls = []
            original = model.refresh
            model.refresh = lambda *a, **k: (calls.append(1), original(*a, **k))[1]
            try:
                name = self.fire("<Control><Shift>n")
            finally:
                model.refresh = original
            assert calls, "kein Abgleich ausgelöst"
            assert wait_for(lambda: not model.syncing, 10)
            return name
        check("<Control><Shift>n", "neue E-Mails abrufen", fetch)

        def sidebar():
            was = w.split.get_show_sidebar()
            name = self.fire("<Control><Alt>s")
            assert w.split.get_show_sidebar() != was, "Seitenleiste unverändert"
            self.fire("<Control><Alt>s")
            return name
        check("<Control><Alt>s", "Seitenleiste ein/aus", sidebar)

        def search():
            self.choose()
            name = self.fire("<Control>f")
            settle(0.3)
            focus = w.get_focus()
            assert focus is not None and (focus is w.search_entry or focus.is_ancestor(w.search_entry)), f"Fokus: {focus}"
            w.list.grab_focus()
            return name
        check("<Control>f", "Suchfeld bekommt den Fokus", search)

        def print_():
            calls = []
            original = printing.print_mail
            printing.print_mail = lambda *a, **k: calls.append(a)   # the dialog itself would wait for a person
            try:
                self.choose()
                name = self.fire("<Control>p")
                assert wait_for(lambda: calls, 5), "Drucken nicht aufgerufen"
            finally:
                printing.print_mail = original
            return name
        check("<Control>p", "Drucken der gewählten E-Mail (Dialog nicht geöffnet)", print_)

        def dialog(accel, kind):
            def run():
                name = self.fire(accel)
                assert wait_for(lambda: self.dialog() is not None, 3), "kein Dialog"
                assert kind in type(self.dialog()).__name__ or kind in (self.dialog().get_title() or ""), \
                    f"{type(self.dialog()).__name__} {self.dialog().get_title()!r}"
                return name
            return run
        check("<Control>comma", "Einstellungen öffnen", dialog("<Control>comma", "Preferences"))
        check("<Control>question", "Tastenkürzel-Übersicht", dialog("<Control>question", "Tastenkürzel"))
        check("F1", "Hilfe", dialog("F1", "Hilfe"))

        def source():
            self.choose()
            windows = set(Gtk.Window.list_toplevels())
            name = self.fire("<Control><Alt>u")
            assert wait_for(lambda: any((x.get_title() or "").startswith("Quelltext") for x in set(Gtk.Window.list_toplevels()) - windows), 5), \
                "kein Quelltext-Fenster"
            for x in set(Gtk.Window.list_toplevels()) - windows:
                x.close()
            return name
        check("<Control><Alt>u", "Quelltext-Fenster", source)

        def step(accel, direction):
            def run():
                rows = w.list.store.get_n_items()
                self.choose(index=1)
                # Opening it reads it: a „Wichtig“ mail (unread only, card 5907269d) then leaves the top and the selection
                # follows it to its new row – counted from there, not from row 1 (red since ab6f753, Richard 08.10.).
                settle(0.3)
                start = w.list.selected_index()
                name = self.fire(accel)
                settle(0.3)
                want = max(0, min(rows - 1, start + direction))
                assert w.list.selected_index() == want, f"Auswahl {w.list.selected_index()} statt {want} (von {rows}, Start {start})"
                return name
            return run
        check("<Alt>Down", "nächste E-Mail", step("<Alt>Down", 1))
        check("<Alt>Up", "vorige E-Mail", step("<Alt>Up", -1))

        def select_all():
            # In a text field Strg+A selects its text (on purpose) – here the list has the keyboard.
            view = next(x for x in walk(w.list) if isinstance(x, Gtk.ListView))
            view.grab_focus()
            settle(0.2)
            assert not isinstance(w.get_focus(), (Gtk.Text, Gtk.TextView)), f"Fokus: {w.get_focus()}"
            name = self.fire("<Control>a")
            settle(0.2)
            assert len(w.list.selected_items()) == w.list.store.get_n_items() or len(w.list.selected_items()) > 1, "nicht alle gewählt"
            self.choose(index=0)
            return name
        check("<Control>a", "alle E-Mails wählen", select_all)

        lines = [f"{human(a):<20} → {effect:<52} → {state}" for a, effect, state, _b in results]
        report = "Tastenkürzel (Karte c24fe199), Ubuntu, Demo-Server\n\n" + "\n".join(lines) + "\n"
        print(report)
        if LIST:
            LIST.parent.mkdir(parents=True, exist_ok=True)
            LIST.write_text(report, encoding="utf-8")
        return all(state == "ok" for _a, _e, state, _b in results)


if __name__ == "__main__":
    store, backend, vault = app_module.demo()
    Kuerzel(store, backend, vault, application_id="io.github.veritasx1.LiMail.Kuerzel").run(sys.argv[:1])
