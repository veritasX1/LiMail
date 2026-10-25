"""„E-Mail gesendet“ (card 59d926f2): the same soft whoosh as on Android (shared/klang/gesendet.wav, made by us, free),
only once a mail has really left. Quiet in GNOME's Nicht stören (no banners) and when the system's event sounds are
off – like Mail on the Mac follows the system."""

from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
from gi.repository import Gio, Gtk  # noqa: E402

SOUND = Path(__file__).resolve().parents[2] / "shared" / "klang" / "gesendet.wav"

_media = None


def _gnome(schema, key, default):
    source = Gio.SettingsSchemaSource.get_default()
    if source is None or source.lookup(schema, True) is None:
        return default
    return Gio.Settings.new(schema).get_boolean(key)


def allowed():
    """Nicht stören (banners off) or event sounds off: no sound."""
    return _gnome("org.gnome.desktop.notifications", "show-banners", True) and \
        _gnome("org.gnome.desktop.sound", "event-sounds", True)


def play_sent():
    global _media
    if not SOUND.exists() or not allowed():
        return
    if _media is None:
        _media = Gtk.MediaFile.new_for_filename(str(SOUND))
    _media.seek(0)
    _media.play()
