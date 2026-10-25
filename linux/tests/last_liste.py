"""Lasttest Nachrichtenliste (card ba83cec1: „flüssig bei 50 000 Mails“) – invented mails only, isolated folders.

Measures: building the encrypted store, opening it again (decrypt + load), model.rows for the inbox, the list's first
picture in a real window, and scrolling through it page by page (frame times). Not part of the normal test run – heavy:
    nice -n 10 ionice -c3 timeout 900 python3 tests/last_liste.py [--anzahl 50000]
"""

import os
import random
import statistics
import sys
import tempfile
import time
from pathlib import Path

SCRATCH = tempfile.mkdtemp(prefix="limail-last-")
os.environ["XDG_DATA_HOME"] = os.environ["XDG_CONFIG_HOME"] = os.environ["XDG_CACHE_HOME"] = SCRATCH
os.environ.setdefault("LIMAIL_LANGUAGE", "de")
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, GLib, Gtk  # noqa: E402

from limail import app as app_module  # noqa: E402
from limail import backend as backend_module  # noqa: E402
from limail.mail.client import INBOX, Header, Mailbox  # noqa: E402
from limail.mail.discovery import PLAIN, Server  # noqa: E402
from limail.message_list import MessageList  # noqa: E402
from limail.model import Model, Source  # noqa: E402
from limail.store import MailStore  # noqa: E402
from limail.vault import MemoryVault  # noqa: E402

COUNT = int(sys.argv[sys.argv.index("--anzahl") + 1]) if "--anzahl" in sys.argv else 50_000
PEOPLE = ["Bernd Beispiel", "Erna Muster", "Stadtwerke Musterstadt", "Verein Gartenfreunde", "Paketdienst", "Hausarzt-Praxis",
          "Zeitung am Morgen", "Chor St. Beispiel", "Tante Erna", "Schule am See"]
WORDS = "Treffen Rechnung Termin Fotos Kuchen Garten Frage Lieferung Einladung Erinnerung Protokoll Urlaub Ausflug".split()


def headers(n, now):
    rnd = random.Random(8)
    out = []
    for uid in range(1, n + 1):
        who = rnd.choice(PEOPLE)
        address = who.lower().replace(" ", ".").replace("-", "") + "@beispiel.test"
        thread = f"<faden{uid // 4}@beispiel.test>" if uid % 5 else None
        out.append(Header(uid=uid, message_id=f"<m{uid}@beispiel.test>", sender=who, sender_address=address,
                          to=["erika@limail.test"], subject=f"{rnd.choice(WORDS)} {rnd.choice(WORDS)} Nr. {uid}",
                          date=now - (n - uid) * 600_000, seen=rnd.random() > 0.1, flagged=rnd.random() < 0.03,
                          answered=rnd.random() < 0.1, forwarded=rnd.random() < 0.03, size=4000,
                          attachments=rnd.random() < 0.15, thread=thread, flag_color=rnd.randrange(7)))
    return out


def iterate(seconds):
    context, end = GLib.MainContext.default(), time.perf_counter() + seconds
    while time.perf_counter() < end:
        context.iteration(False)


def ms(seconds):
    return f"{seconds * 1000:.0f} ms"


def main():
    results = []
    now = int(time.time() * 1000)
    folder = Path(SCRATCH) / "daten"
    vault = MemoryVault()
    key = vault.database_key()
    started = time.perf_counter()
    store = MailStore(key, folder=folder, persist=True)
    account = store.add_account("Erika Beispiel", "erika@limail.test", Server("127.0.0.1", 9, PLAIN, "erika@limail.test"),
                                Server("127.0.0.1", 9, PLAIN, "erika@limail.test"))
    store.set_mailboxes(account, [Mailbox("INBOX", INBOX, 0, COUNT)])
    all_headers = headers(COUNT, now)
    for i in range(0, COUNT, 5000):
        store.put_headers(account, "INBOX", all_headers[i:i + 5000])
    with store.lock:
        store.db.executemany("UPDATE mails SET vorschau = ? WHERE konto = ? AND postfach = 'INBOX' AND uid = ?",
                             [(f"Hallo Erika, hier kommt Nachricht {h.uid} – erfunden, nur zum Messen der Liste.", account, h.uid)
                              for h in all_headers])
        store.db.commit()
    store.save()
    results.append(("Speicher anlegen + verschlüsselt sichern", ms(time.perf_counter() - started)))
    size = sum(p.stat().st_size for p in folder.rglob("*") if p.is_file())
    results.append(("Größe auf der Platte", f"{size / 1e6:.1f} MB"))
    del store

    started = time.perf_counter()
    store = MailStore(key, folder=folder, persist=True)
    results.append(("Öffnen (entschlüsseln + laden)", ms(time.perf_counter() - started)))
    model = Model(store, backend_module.Backend(store, vault))
    source = Source("Eingang", ((account, "INBOX"),), key="eingang")
    for label in ("model.rows Eingang (kalt)", "model.rows Eingang (warm)"):
        started = time.perf_counter()
        rows = model.rows(source)
        results.append((label, f"{ms(time.perf_counter() - started)} · {len(rows)} Zeilen"))

    Adw.init()
    app_module.load_css()
    window = Gtk.Window(default_width=420, default_height=900)
    view = MessageList(model, lambda *_a: None, lambda *_a: None, lambda *_a: None)
    window.set_child(view)
    frames = []
    clock_box = {}

    def after_paint(clock):
        t = clock.get_frame_time()
        if "last" in clock_box:
            frames.append((t - clock_box["last"]) / 1e6)
        clock_box["last"] = t

    window.realize()
    painted = []
    window.get_frame_clock().connect("after-paint", lambda _c: painted.append(time.perf_counter()))

    def until_painted(started, count):
        while len(painted) <= count and time.perf_counter() - started < 30:
            GLib.MainContext.default().iteration(True)
        return painted[count] - started

    started = time.perf_counter()
    window.present()   # the window alone (theme, fonts) – then the list into the shown window
    results.append(("Fenster ohne Liste: erstes Bild", ms(until_painted(started, 0))))
    iterate(0.5)
    count, started = len(painted), time.perf_counter()
    view.show(source)
    results.append(("Liste füllen bis zum nächsten Bild", ms(until_painted(started, count))))
    iterate(0.5)

    reloads = []

    def reload(what):   # like the window: the model says more mails are shown now
        if what == "mails":
            t = time.perf_counter()
            view.show(source)
            reloads.append(time.perf_counter() - t)
    model.listeners.append(reload)
    adj = view.scroller.get_vadjustment()
    window.get_frame_clock().connect("after-paint", after_paint)
    frames.clear()
    clock_box.clear()
    pages, started = 0, time.perf_counter()
    while adj.get_value() + adj.get_page_size() < adj.get_upper() - 1 and time.perf_counter() - started < 300:
        adj.set_value(min(adj.get_value() + adj.get_page_size(), adj.get_upper() - adj.get_page_size()))
        pages += 1
        target = len(frames) + 1
        end = time.perf_counter() + 1
        while len(frames) < target and time.perf_counter() < end:
            GLib.MainContext.default().iteration(True)
    took = time.perf_counter() - started
    if frames:
        frames.sort()
        results.append(("Scrollen seitenweise bis ans Ende", f"{pages} Seiten in {took:.1f} s"))
        results.append(("Bildzeit Median / 95 % / längste",
                        f"{ms(statistics.median(frames))} / {ms(frames[int(len(frames) * 0.95)])} / {ms(frames[-1])}"))
    results.append(("Zeilen in der Liste am Ende", str(view.store.get_n_items())))
    if reloads:
        results.append(("Nachladen am Listenende (je Mal)", f"{len(reloads)}× · Median {ms(statistics.median(reloads))} · längstes {ms(max(reloads))}"))
    window.destroy()

    print(f"\nLasttest Nachrichtenliste – {COUNT} erfundene E-Mails, {time.strftime('%d.%m.%Y %H:%M')}")
    for label, value in results:
        print(f"  {label:42} {value}")


if __name__ == "__main__":
    main()
