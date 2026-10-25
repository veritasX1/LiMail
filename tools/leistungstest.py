#!/usr/bin/env python3
"""Leistungstest der Ubuntu-App: die echte App gegen den Testserver mit vielen erfundenen Mails (nichts Echtes).
Misst Abgleich, Listenaufbau, Postfachwechsel, Suche, Öffnen, Speichern und Scrollen (Bilder pro Sekunde).

    python3 tools/leistungstest.py [ANZAHL]      (Vorgabe 20000)"""

import os
import random
import statistics
import sys
import tempfile
import time
from pathlib import Path

N = int(sys.argv[1]) if len(sys.argv) > 1 and sys.argv[1].isdigit() else 20000
SCRATCH = tempfile.mkdtemp(prefix="limail-leistung-")
os.environ["XDG_DATA_HOME"] = os.environ["XDG_CONFIG_HOME"] = os.environ["XDG_CACHE_HOME"] = SCRATCH
os.environ.setdefault("LIMAIL_LANGUAGE", "de")
LINUX = Path(__file__).resolve().parents[1] / "linux"
sys.path[:0] = [str(LINUX), str(LINUX / "tests")]

import gi  # noqa: E402
gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import GLib, Gtk  # noqa: E402
from email.utils import format_datetime  # noqa: E402
from datetime import datetime, timedelta  # noqa: E402

import demo_data  # noqa: E402
from limail import app as app_module  # noqa: E402
from limail import message_list, store as store_module, sync as sync_module, window as window_module  # noqa: E402

TIMES = {}


def timed(cls, name, label):
    original = getattr(cls, name)

    def wrapper(*a, **k):
        t = time.perf_counter()
        try:
            return original(*a, **k)
        finally:
            TIMES.setdefault(label, []).append((time.perf_counter() - t) * 1000)
    setattr(cls, name, wrapper)


# The app fetches the newest 200 headers per mailbox and sync; here all N, so the list, search and saving are measured
# at full size (whole mails stay at OFFLINE_PER_SYNC as in real use).
# only the first default (depth) is raised – robust against further keyword parameters of Sync.account
defaults = sync_module.Sync.account.__defaults__
sync_module.Sync.account.__defaults__ = (max(defaults[0], N),) + defaults[1:]

timed(message_list.MessageList, "show", "Liste aufbauen")
timed(store_module.MailStore, "save", "Datenbank speichern")
timed(store_module.MailStore, "search", "Suche (Datenbank)")

NAMES = ["Bernd Beispiel", "Erna Muster", "Stadtwerke Musterstadt", "Buchladen am Markt", "Paketdienst", "Praxis Dr. Sonne",
         "Gartenverein Grünau", "Max Mustermann", "Hausverwaltung Beispiel", "Lisa Probe", "Tom Test", "Kita Sonnenschein"]
WORDS = ("Termin Rechnung Herbstfest Kaffee Paket Garten Heizung Grillabend Fotos Urlaub Elternabend Angebot Bestellung "
         "Erinnerung Einladung Protokoll Lieferung Kuchen Fahrrad Konzert").split()


def big_mailbox(server):
    """N invented mails, quick raw bytes (EmailMessage would take minutes)."""
    inbox = server.world.box("erika@limail.test")
    rnd = random.Random(7)
    now = datetime.now().astimezone()
    for i in range(N):
        name = rnd.choice(NAMES)
        addr = name.lower().replace(" ", ".").replace(".dr.", ".") + "@beispiel.test"
        subject = f"{rnd.choice(WORDS)} {rnd.choice(WORDS).lower()} Nr. {i}"
        body = " ".join(rnd.choice(WORDS) for _ in range(40))
        date = format_datetime(now - timedelta(minutes=30 * (i + 10)))
        raw = (f"From: {name} <{addr}>\r\nTo: Erika Beispiel <erika@limail.test>\r\nSubject: {subject}\r\nDate: {date}\r\n"
               f"Message-ID: <m{i}@beispiel.test>\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n"
               f"Hallo Erika,\r\n\r\n{body}\r\n").encode()
        inbox.add(raw, ("\\Seen",) if i > 40 else ())


original_start = demo_data.start_demo


def start_with_many():
    store, backend, vault = original_start()
    store.persist, store.folder = True, Path(SCRATCH) / "limail"   # saving as in real use (the demo keeps it in memory)
    (store.folder / "texte").mkdir(parents=True, exist_ok=True)   # as MailStore.__init__ does when persisting
    t = time.perf_counter()
    big_mailbox(backend.demo_server)
    TIMES["Testpostfach füllen (Server)"] = [(time.perf_counter() - t) * 1000]
    return store, backend, vault


demo_data.start_demo = start_with_many
os.environ["LIMAIL_DEMO"] = "1"


def settle(seconds=0.3):
    ctx = GLib.MainContext.default()
    end = time.time() + seconds
    while time.time() < end:
        ctx.iteration(False)


def wait_for(cond, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if cond():
            return True
        settle(0.05)
    return False


def measure(label, run, until, seconds=30):
    t = time.perf_counter()
    run()
    ok = wait_for(until, seconds)
    TIMES.setdefault(label, []).append((time.perf_counter() - t) * 1000 if ok else float("inf"))


def scroll_fps(w, seconds=4.0):
    """Scrolls the list down at a steady speed like a trackpad and records each frame's interval."""
    adj = w.list.scroller.get_vadjustment()
    adj.set_value(0)
    settle(0.3)
    frames, state = [], {"start": None, "last": None}
    speed = 2500.0   # pixels per second

    def tick(widget, clock):
        now = clock.get_frame_time() / 1e6
        if state["start"] is None:
            state["start"] = state["last"] = now
            return True
        frames.append(now - state["last"])
        state["last"] = now
        adj.set_value(min(adj.get_upper() - adj.get_page_size(), (now - state["start"]) * speed))
        return now - state["start"] < seconds
    w.list.view.add_tick_callback(tick)
    settle(seconds + 0.5)
    return frames


class Test(app_module.Application):
    def do_command_line(self, command_line):
        result = app_module.Application.do_command_line(self, command_line)
        GLib.idle_add(self.once, priority=GLib.PRIORITY_LOW)
        return result

    def once(self):
        if getattr(self, "_ran", False):
            return False
        self._ran = True
        code = 0
        try:
            self.checks()
        except Exception:
            import traceback
            traceback.print_exc()
            code = 1
        sys.stdout.flush()
        os._exit(code)

    def checks(self):
        w, model = self.window, self.model
        t0 = START
        inbox = [b for b in model.inboxes()]
        ok = wait_for(lambda: not model.syncing and len(model.store.list(list(model.inboxes()), limit=10 ** 9)) >= N, 600)
        TIMES["Erster Abgleich bis alle Kopfzeilen da"] = [(time.perf_counter() - t0) * 1000 if ok else float("inf")]
        settle(1.5)
        boxes = list(model.inboxes())
        count = len(model.store.list(boxes, limit=10 ** 9))
        print(f"{count} Mails im Eingang, Liste zeigt {w.list.store.get_n_items()} Zeilen")
        TIMES.pop("Liste aufbauen", None)   # the sync's own rebuilds are counted above

        sources = {}
        def collect(widget):
            if hasattr(widget, "source") and hasattr(widget, "label"):
                sources[widget.label.get_label()] = widget.source
            c = widget.get_first_child()
            while c is not None:
                collect(c)
                c = c.get_next_sibling()
        collect(w.sidebar.list)
        for _round in range(5):
            for title in ("Gesendet", "Eingang", "Alle Eingänge", "VIP", "Markiert"):
                if title in sources:
                    measure(f"Postfach wechseln → {title}", lambda s=sources[title]: w.select_source(s), lambda: True)
        settle(0.5)
        w.select_source(sources["Eingang"])
        settle(0.5)
        for word in ("Herbstfest", "Rechnung Garten", "Nr. 19999", "xyzgibtsnicht"):
            measure(f"Suche „{word}“", lambda q=word: w.search_entry.set_text(q), lambda: True)
            settle(0.3)
            w.search_entry.set_text("")
            settle(0.3)
        w.select_source(sources["Eingang"])
        settle(0.5)
        for i in (1, 5, 50, 200, 400):
            measure("Mail öffnen", lambda i=i: w.list.select_index(i),
                    lambda: w.reader.focused is not None and w.reader.focused.view is not None, 10)
            settle(0.3)
        frames = scroll_fps(w)
        model.store._dirty = True
        model.store.save()
        size = (Path(SCRATCH) / "limail" / "mails.db.enc").stat().st_size if (Path(SCRATCH) / "limail" / "mails.db.enc").exists() else 0

        print(f"\nLeistungstest LiMail (Ubuntu) – {N} Mails, Datenbank {size / 1e6:.1f} MB verschlüsselt\n")
        for label, values in TIMES.items():
            v = [x for x in values if x != float("inf")]
            fails = len(values) - len(v)
            if not v:
                print(f"  {label:44s}  ZEITÜBERSCHREITUNG"); continue
            print(f"  {label:44s}  Median {statistics.median(v):8.1f} ms   max {max(v):8.1f} ms   ({len(values)}×)"
                  + (f"  {fails}× Zeitüberschreitung" if fails else ""))
        if frames:
            ms = sorted(f * 1000 for f in frames)
            fps = len(frames) / sum(frames)
            slow = sum(1 for f in ms if f > 25)
            print(f"\n  Scrollen: {fps:.0f} Bilder/s, Median {statistics.median(ms):.1f} ms, 95 % unter {ms[int(len(ms) * .95)]:.1f} ms, "
                  f"längstes {ms[-1]:.0f} ms, {slow} von {len(ms)} Bildern über 25 ms")


START = time.perf_counter()
if __name__ == "__main__":
    app = Test(*demo_data.start_demo(), application_id=app_module.APP_ID + ".Leistung")
    app.run(["limail"])
