"""Zusammenspiel LiMail · LiCal · LiNotes (card 70d42583; docs/ZUSAMMENSPIEL.md) – what leaves LiMail, only on the user's
click and in standard formats the target shows before anything is kept: a Termin as an .ics file (LiCal asks before
adding, like every calendar app), a note as text. Twin of Handover.kt (same date rules, no AI)."""

import re
import urllib.parse
import uuid
from datetime import date, datetime, time, timedelta

from . import rules
from .i18n import _


def link(mail):
    """The way back into LiMail from a note or an appointment: only the Message-ID, no contents."""
    mid = (mail.header.message_id or "").strip("<> ")
    return "limail://message/" + urllib.parse.quote(mid, safe="") if mid else None


def origin(mail):
    who = mail.header.sender or mail.header.sender_address
    lines = ["— " + _("E-Mail von {name}: {subject}", name=who, subject=mail.header.subject)]
    if link(mail):
        lines.append(link(mail))
    return "\n".join(lines)


def clean_subject(subject):
    return re.sub(r"^\s*((re|aw|fwd?|wg)\s*:\s*)+", "", subject or "", flags=re.IGNORECASE).strip()


def event(mail, text, now=None):
    """(title, notes, start datetime or None, all_day, end datetime or None)."""
    own = rules.own_text(text or mail.preview)
    words = mail.header.subject + "\n" + own
    found = find_when(words, now or datetime.now())
    start, all_day = found if found else (None, False)
    end = find_end(words, start) if start is not None and not all_day else None
    return clean_subject(mail.header.subject), (own.strip() + "\n\n" + origin(mail)).strip(), start, all_day, end


def note(mail, text):
    return mail.header.subject, (text or mail.preview).strip() + "\n\n" + origin(mail)


def _ics_text(value):
    return value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\n").replace("\n", "\\n")


def _fold(line):
    out, data = [], line.encode()
    while len(data) > 74:
        cut = 74
        while cut > 0 and (data[cut] & 0xC0) == 0x80:
            cut -= 1
        out.append(data[:cut].decode())
        data = b" " + data[cut:]
    out.append(data.decode())
    return "\r\n".join(out)


def ics(title, notes, start, all_day, now=None, end=None):
    """RFC 5545 – one VEVENT; no start found: tomorrow, all day, so the calendar's sheet opens with a sensible day."""
    now = now or datetime.now()
    if start is None:
        start, all_day = datetime.combine(now.date() + timedelta(days=1), time()), True
    lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//LiMail//DE", "BEGIN:VEVENT", f"UID:{uuid.uuid4()}@limail",
             "DTSTAMP:" + datetime.utcnow().strftime("%Y%m%dT%H%M%SZ")]
    if all_day:
        lines += [f"DTSTART;VALUE=DATE:{start:%Y%m%d}", f"DTEND;VALUE=DATE:{start.date() + timedelta(days=1):%Y%m%d}"]
    else:
        lines += [f"DTSTART:{start:%Y%m%dT%H%M%S}", f"DTEND:{end or start + timedelta(hours=1):%Y%m%dT%H%M%S}"]
    lines += [f"SUMMARY:{_ics_text(title)}", f"DESCRIPTION:{_ics_text(notes)}", "END:VEVENT", "END:VCALENDAR"]
    return "\r\n".join(_fold(line) for line in lines) + "\r\n"


# ---------- dates in words (When in Handover.kt) ----------

DAYS = {"montag": 0, "dienstag": 1, "mittwoch": 2, "donnerstag": 3, "freitag": 4, "samstag": 5, "sonnabend": 5, "sonntag": 6,
        "monday": 0, "tuesday": 1, "wednesday": 2, "thursday": 3, "friday": 4, "saturday": 5, "sunday": 6}
DATE = re.compile(r"(?<!\d)(\d{1,2})\.(\d{1,2})\.(\d{2,4})?")
TIME = re.compile(r"(?:um|ab|gegen|at|from)?\s*(\d{1,2})(?:[:.](\d{2}))?\s*(?:uhr|h\b|am|pm)", re.IGNORECASE)
# A span (card 2217fdc9): „zwischen 10 und 14 Uhr“, „von 10 bis 14 Uhr“, „10–14 Uhr“, „9:30-11 Uhr“.
RANGE = re.compile(r"(?:zwischen|von|from|between)?\s*(?<!\d)(\d{1,2})(?:[:.](\d{2}))?\s*(?:uhr\s*)?(?:und|bis|and|to|-|–)\s*"
                   r"(\d{1,2})(?:[:.](\d{2}))?\s*(?:uhr|h\b)", re.IGNORECASE)
TIME_PLAIN = re.compile(r"(?:um|ab|gegen)\s+(\d{1,2})[:.](\d{2})(?!\d)", re.IGNORECASE)
NUMBERS = {"eins": 1, "ein": 1, "zwei": 2, "drei": 3, "vier": 4, "fünf": 5, "sechs": 6, "sieben": 7, "acht": 8, "neun": 9, "zehn": 10,
           "elf": 11, "zwölf": 12}
WORD_TIME = re.compile(r"(?:um|ab|gegen)\s+(halb\s+)?(" + "|".join(NUMBERS) + r")(?![^\W\d_])")


def find_end(text, start):
    """The end of a span in [text] on [start]'s day (card 2217fdc9), or None – then one hour."""
    m = RANGE.search(text.lower())
    if not m:
        return None
    h, minute = int(m.group(3)), int(m.group(4) or 0)
    if h < start.hour and h < 12:   # „von 10 bis 2 Uhr“: afternoon
        h += 12
    if not (0 <= h <= 23 and 0 <= minute <= 59):
        return None
    end = datetime.combine(start.date(), time(h, minute))
    return end if end > start else None


def find_when(text, now):
    """The first date (and time) in [text]: (start, all_day), or None when no date is in it."""
    today = now.date()
    lower = text.lower()
    day = None
    m = DATE.search(lower)
    if m:
        d, mo = int(m.group(1)), int(m.group(2))
        y = int(m.group(3)) if m.group(3) else None
        if y is not None and y < 100:
            y += 2000
        try:
            found = date(y or today.year, mo, d)
            day = found.replace(year=found.year + 1) if y is None and found < today else found
        except ValueError:
            day = None
    if day is None:
        words = re.findall(r"[^\W\d_]+", lower)
        if "übermorgen" in words:
            day = today + timedelta(days=2)
        elif "morgen" in words or "tomorrow" in words:
            day = today + timedelta(days=1)
        elif "heute" in words or "today" in words:
            day = today if (TIME.search(lower) or TIME_PLAIN.search(lower)) else None
        else:
            wd = next((DAYS[w] for w in words if w in DAYS), None)
            if wd is not None:
                ahead = (wd - today.weekday()) % 7 or 7
                day = today + timedelta(days=ahead)
    later = bool(re.search(r"nachmittag|abend|abends|afternoon|evening", lower))
    t = None
    m = RANGE.search(lower)
    if m:
        h, minute = int(m.group(1)), int(m.group(2) or 0)
        if later and h < 12:
            h += 12
        if 0 <= h <= 23 and 0 <= minute <= 59:
            t = time(h, minute)
    m = None if t else (TIME.search(lower) or TIME_PLAIN.search(lower))
    if m:
        h, minute = int(m.group(1)), int(m.group(2) or 0)
        if (m.group(0).lower().endswith("pm") or later) and h < 12:
            h += 12
        if 0 <= h <= 23 and 0 <= minute <= 59:
            t = time(h, minute)
    if t is None:
        m = WORD_TIME.search(lower)
        if m:
            h, minute = NUMBERS[m.group(2)], 0
            if m.group(1):
                h, minute = h - 1, 30
            if h < 8 or later:
                h += 12
            if 0 <= h <= 23:
                t = time(h % 24, minute)
    if day is None:
        if t is not None and WORD_TIME.search(lower) and "heute" in lower:
            day = today
        else:
            return None
    return datetime.combine(day, t or time()), t is None
