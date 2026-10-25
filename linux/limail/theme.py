"""Look and words shared by the windows: Inter (free, close to SF Pro), Apple's flag colours, avatar colours (the same
per person as on the phone – Avatar.kt), dates in the list like Apple Mail (Dates.kt)."""

from datetime import date, datetime, timedelta
from pathlib import Path

import gi

gi.require_version("PangoCairo", "1.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, PangoCairo

from .i18n import _, language

HERE = Path(__file__).resolve().parent
FONT_FILE = HERE / "fonts" / "InterVariable.ttf"

# Apple's seven flag colours in Apple's order (0 red … 6 grey): (light, dark).
FLAG_COLORS = (("#ff3b30", "#ff453a"), ("#ff9500", "#ff9f0a"), ("#ffcc00", "#ffd60a"), ("#34c759", "#30d158"),
               ("#007aff", "#0a84ff"), ("#af52de", "#bf5af2"), ("#8e8e93", "#98989d"))
AVATAR_COLORS = ("#5E8BD8", "#6BAF7B", "#D88B5E", "#9B7BC9", "#C96B8F", "#5EAAB8", "#B8A15E", "#7FA35A")


def flag_names():
    return (_("Rot"), _("Orange"), _("Gelb"), _("Grün"), _("Blau"), _("Lila"), _("Grau"))


def load_font():
    if FONT_FILE.exists():
        try:
            PangoCairo.FontMap.get_default().add_font_file(str(FONT_FILE))
        except Exception as error:   # an old Pango: the system font then
            print("LiMail: Schrift nicht geladen:", error)


def dark():
    return Adw.StyleManager.get_default().get_dark()


def flag_color(index):
    light, night = FLAG_COLORS[max(0, min(6, index))]
    return night if dark() else light


def _int32(x):
    x &= 0xFFFFFFFF
    return x - (1 << 32) if x & 0x80000000 else x


def _java_hash(text):
    h = 0
    for unit in text.encode("utf-16-be").hex(" ", 2).split():
        h = _int32(31 * h + int(unit, 16))
    return h


def avatar_color(key):
    """A calm colour per person, the same as on the phone (same mixing as Avatar.kt)."""
    h = _int32(_java_hash(key.lower()) * -0x61C88647)
    return AVATAR_COLORS[((h & 0xFFFFFFFF) >> 16) % len(AVATAR_COLORS)]


def initials(name):
    words = [w for w in name.replace('"', "").replace("'", "").split() if w[:1].isalnum()]
    if not words:
        return "?"
    if "@" in words[0]:
        return words[0][0].upper()
    return (words[0][0] + (words[-1][0] if len(words) > 1 else "")).upper()


# ---------- dates ----------

def weekdays():
    return (_("Montag"), _("Dienstag"), _("Mittwoch"), _("Donnerstag"), _("Freitag"), _("Samstag"), _("Sonntag"))


def clock(at):
    if language() == "en":
        return f"{(at.hour + 11) % 12 + 1}:{at.minute:02d} {'AM' if at.hour < 12 else 'PM'}"
    return f"{at.hour:02d}:{at.minute:02d}"


def numeric(day):
    if language() == "en":
        return f"{day.month}/{day.day}/{day.year % 100}"
    if language() == "fr":
        return f"{day.day:02d}/{day.month:02d}/{day.year:04d}"
    return f"{day.day:02d}.{day.month:02d}.{day.year % 100:02d}"


def list_date(millis, now=None):
    """Today the time, yesterday "Gestern", this week the weekday, else the date."""
    now = now or datetime.now()
    at = datetime.fromtimestamp(millis / 1000)
    days = (now.date() - at.date()).days
    if days <= 0:
        return clock(at)
    if days == 1:
        return _("Gestern")
    if days < 7:
        return weekdays()[at.weekday()]
    return numeric(at.date())


def long_date(millis):
    """The reader's header: "6. Oktober 2026 um 17:40"."""
    at = datetime.fromtimestamp(millis / 1000)
    months = (_("Januar"), _("Februar"), _("März"), _("April"), _("Mai"), _("Juni"), _("Juli"), _("August"), _("September"),
              _("Oktober"), _("November"), _("Dezember"))
    if language() == "en":
        return f"{months[at.month - 1]} {at.day}, {at.year} at {clock(at)}"
    if language() == "fr":
        return f"{at.day} {months[at.month - 1].lower()} {at.year} à {clock(at)}"
    return f"{at.day}. {months[at.month - 1]} {at.year} um {clock(at)}"


def updated(millis, now_ms):
    if millis is None:
        return ""
    if now_ms - millis < 60_000:
        return _("Gerade aktualisiert")
    return _("Aktualisiert um {time}", time=clock(datetime.fromtimestamp(millis / 1000)))


def quick_times(now=None):
    """Apple's quick choices: in an hour, tonight at 21:00 (until 20:00), tomorrow at 8:00."""
    now = now or datetime.now()
    items = [(_("In 1 Stunde"), now + timedelta(hours=1))]
    if now.hour < 20:
        items.append((_("Heute Abend"), now.replace(hour=21, minute=0, second=0, microsecond=0)))
    items.append((_("Morgen"), (now + timedelta(days=1)).replace(hour=8, minute=0, second=0, microsecond=0)))
    return [(label, int(at.timestamp() * 1000)) for label, at in items]


def size_text(n):
    """„49 Byte“, „26 KB“, „1,2 MB“ – like Apple (steps of 1000), the same on the phone and in the preview (Michelle 07.10.)."""
    if n < 1000:
        return _("{n} Byte", n=n)
    if n < 1_000_000:
        return _("{n} KB", n=(n + 500) // 1000)
    return _("{n} MB", n=f"{n / 1_000_000:.1f}".replace(".", "," if language() != "en" else "."))
