"""A picture that does not come is reported, so the mail is shown again without it (card d2d6e332, Richard 07.10.).
Real WebKit, nothing leaves the computer: „.invalid“ names are never resolved (RFC 6761, systemd-resolved answers them
itself). WebKit does not ask loopback or LAN addresses from a mail at all, so those cannot stand in.
Run: python3 tests/test_failed_images.py"""
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, GLib, Gtk  # noqa: E402

Adw.init()

from limail.reader import MailView  # noqa: E402


def test_unreachable_picture_is_reported():
    picture = "https://bild.invalid/fest.png"
    failed = []
    view = MailView(lambda _uri: None, open_network=True, on_failed=failed.append)
    window = Gtk.Window(child=view, default_width=400, default_height=300)
    window.present()
    view.show_html(f'<p>Herbstfest</p><img src="{picture}" alt="Fest">')
    ctx, end = GLib.MainContext.default(), time.time() + 10
    while not failed and time.time() < end:
        ctx.iteration(False)
        time.sleep(0.01)
    window.destroy()
    assert set(failed) == {picture}, failed   # „failed“ and „finished“ may both say it – the card takes it once


if __name__ == "__main__":
    pytest.run(globals())
