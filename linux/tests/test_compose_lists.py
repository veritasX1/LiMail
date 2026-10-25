"""Aufzählung and Nummerierung in the compose window (card 064892c6, Richard 07.10.).
Run: python3 tests/test_compose_lists.py"""
import sys
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk  # noqa: E402

Adw.init()

from limail.compose import BULLET, LIST_INDENT, TEXT_MARGIN, ComposeWindow, buffer_to_html  # noqa: E402
from limail.mail.draft import Draft  # noqa: E402


class FakeModel:
    """Only what the compose window asks for while nobody sends anything."""
    backend = SimpleNamespace()

    def enabled_accounts(self):
        return []

    def keep_open(self, *_a):
        pass

    def save_draft(self, *_a):
        pass

    def outside_domains(self, _part):
        return False


def compose(text):
    window = ComposeWindow(None, FakeModel(), Draft(account=1, text=text))
    window._save_timer = None
    return window, window.text.get_buffer()


def lines(buffer):
    return buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), True).split("\n")


def select_all(buffer):
    buffer.select_range(buffer.get_start_iter(), buffer.get_end_iter())


def enter(window):
    return window._list_enter(None, Gdk.KEY_Return, 0, Gdk.ModifierType(0))


def test_numbering_button_counts_lines():
    # Richard 07.10.: the bar had B, I, U and bullets but no numbering (Android and the Mac have it).
    window, buffer = compose("Milch\nEier\nMehl")
    select_all(buffer)
    window.toggle_list(numbered=True)
    assert lines(buffer) == ["1. Milch", "2. Eier", "3. Mehl"], lines(buffer)
    select_all(buffer)
    window.toggle_list(numbered=True)   # again: the numbers go
    assert lines(buffer) == ["Milch", "Eier", "Mehl"], lines(buffer)


def test_bullets_and_numbers_swap():
    window, buffer = compose("Milch\nEier")
    select_all(buffer)
    window.toggle_bullets()
    assert lines(buffer) == [BULLET + "Milch", BULLET + "Eier"], lines(buffer)
    select_all(buffer)
    window.toggle_list(numbered=True)
    assert lines(buffer) == ["1. Milch", "2. Eier"], lines(buffer)


def test_enter_continues_and_ends_the_list():
    window, buffer = compose("1. Milch")
    buffer.place_cursor(buffer.get_end_iter())
    assert enter(window)
    buffer.insert_at_cursor("Eier")
    assert lines(buffer) == ["1. Milch", "2. Eier"], lines(buffer)
    assert enter(window)
    assert lines(buffer) == ["1. Milch", "2. Eier", "3. "], lines(buffer)
    assert enter(window)   # Enter in an empty item ends the list, like Apple
    assert lines(buffer) == ["1. Milch", "2. Eier", ""], lines(buffer)
    window2, buffer2 = compose("Kein Listenpunkt")
    buffer2.place_cursor(buffer2.get_end_iter())
    assert not enter(window2)   # plain lines: the text view does its normal Enter


def test_list_lines_are_indented():
    # Richard 07.10.: the bullets stood on the text's edge without indent (Bild 16).
    window, buffer = compose("Einleitung\n" + BULLET + "Milch\n1. Eier")
    edges = set()
    for n, tag in ((1, "list-bullet"), (2, "list-number")):
        ok, it = buffer.get_iter_at_line(n)
        found = buffer.get_tag_table().lookup(tag)
        assert it.has_tag(found), n
        margin, indent = found.props.left_margin, found.props.indent
        assert margin == TEXT_MARGIN + LIST_INDENT, margin
        assert indent < 0   # wrapped lines hang behind the marker
        edges.add((margin, indent))
    # Michelle 08.10.: numbers stood further in than bullets – Apple Mail has one edge for both.
    assert len(edges) == 1, edges
    gap = buffer.get_tag_table().lookup("list-gap")
    ok, it = buffer.get_iter_at_line(1)
    it.forward_chars(1)   # the space after „•“ is widened to the width of „0. “
    assert it.has_tag(gap) and gap.props.letter_spacing > 0
    ok, it = buffer.get_iter_at_line(0)
    assert not it.has_tag(buffer.get_tag_table().lookup("list-bullet"))


def test_html_has_ordered_and_unordered_lists():
    window, buffer = compose("Einkauf:\n1. Milch\n2. Eier\n" + BULLET + "frisch\nGruß")
    html = buffer_to_html(buffer).replace("\n", "")
    assert "<ol><li>Milch</li><li>Eier</li></ol><ul><li>frisch</li></ul>Gruß<br>" in html, html


if __name__ == "__main__":
    pytest.run(globals())
