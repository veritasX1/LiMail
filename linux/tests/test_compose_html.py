"""Formatted mails from the compose window: the HTML part (card 10679108). Run: python3 tests/test_compose_html.py"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
from gi.repository import Gtk  # noqa: E402
from limail.compose import buffer_to_html  # noqa: E402


def make_buffer(text):
    buffer = Gtk.TextBuffer()
    for name in ("bold", "italic", "underline"):
        buffer.create_tag(name)
    buffer.set_text(text)
    return buffer


def test_quotes_become_blockquotes():
    # Richard 07.10.: a formatted reply carried its quote as „&gt;“ text – Apple Mail sends <blockquote type="cite">.
    buffer = make_buffer("Samstag passt!\n\nAm 07.10. schrieb Paula:\n> Hallo Erika,\n> > Wann passt es dir?\n> Gruß")
    buffer.apply_tag_by_name("bold", buffer.get_start_iter(), buffer.get_iter_at_offset(7))
    html = buffer_to_html(buffer)
    assert "&gt;" not in html, html
    assert "<b>Samstag</b>" in html
    assert html.count('<blockquote type="cite">') == 2 and html.count("</blockquote>") == 2, html
    inner = html.index('<blockquote type="cite">', html.index('<blockquote type="cite">') + 1)
    assert html.index("Wann passt es dir?") > inner > html.index("Hallo Erika,"), html
    assert html.index("Gruß") > html.index("</blockquote>"), html   # back to level 1
    assert html.removesuffix("</div>").endswith("</blockquote>")


def test_bold_quote_keeps_its_tags():
    buffer = make_buffer("> fett zitiert")
    buffer.apply_tag_by_name("bold", buffer.get_start_iter(), buffer.get_end_iter())
    html = buffer_to_html(buffer)
    assert '<blockquote type="cite"><b>fett zitiert</b><br>' in html.replace("\n", ""), html


if __name__ == "__main__":
    pytest.run(globals())
