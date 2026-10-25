"""Regeln und Intelligente Postfächer (card b5eaee95) – a Profi-Funktion, like Apple Mail on the Mac: conditions over a
mail (Absender, Betreff, …), "alle" or "eine" of them; a rule acts on new mails as they arrive, an intelligent mailbox
shows every mail that fits, live. Twin of Rules.kt – same JSON in the settings, so both apps read the same rules.

Also the "schlau ohne KI" rules of card 5907269d (Smart.kt): Nachfassen and Wichtig."""

import json
import re
import uuid
from dataclasses import dataclass, field
from datetime import datetime

from .mail import category as categories

# Condition fields; the bool says whether it compares text.
FIELDS = {"FROM": True, "TO": True, "ANY_RECIPIENT": True, "SUBJECT": True, "CONTENT": True,
          "ATTACHMENT": False, "VIP": False, "UNREAD": False, "FLAGGED": False, "TODAY": False, "CATEGORY": False}
OPS = ("CONTAINS", "NOT_CONTAINS", "IS", "STARTS", "ENDS")
ACTIONS = ("MOVE", "FLAG", "READ", "FORWARD", "TRASH")   # MOVE: mailbox, FLAG: colour 0–6, FORWARD: address

RULES = "regeln"
SMART_BOXES = "intelligente_postfaecher"


@dataclass
class Condition:
    field: str
    op: str = "CONTAINS"
    value: str = ""


@dataclass
class Action:
    kind: str
    value: str = ""


@dataclass
class Rule:
    id: str
    name: str
    all: bool
    conditions: list
    actions: list = field(default_factory=list)
    on: bool = True

    @staticmethod
    def new(name=""):
        return Rule(str(uuid.uuid4()), name, True, [Condition("FROM")], [])


class Context:
    def __init__(self, vips, category_of, now_ms=None):
        self.vips = vips
        self.category_of = category_of
        now = datetime.fromtimestamp(now_ms / 1000) if now_ms else datetime.now()
        self.start_of_today = int(now.replace(hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)


def category(mail, senders, vips):
    """The category a mail shows under: the user's choice for the sender, VIPs Primär, else the rules."""
    address = mail.header.sender_address.lower()
    if address in senders:
        return senders[address]
    return categories.PRIMARY if address in vips else mail.header.category


def matches(rule_all, conditions, mail, ctx):
    usable = [c for c in conditions if not FIELDS.get(c.field, False) or c.value.strip()]
    if not usable:
        return False
    test = (lambda c: _holds(c, mail, ctx))
    return all(map(test, usable)) if rule_all else any(map(test, usable))


def _holds(c, mail, ctx):
    h = mail.header

    def text(*candidates):
        v = c.value.strip().lower()
        candidates = candidates or ("",)
        hits = False
        for s in (x.lower() for x in candidates):
            if c.op in ("CONTAINS", "NOT_CONTAINS"):
                hits = v in s
            elif c.op == "IS":
                hits = s.strip() == v
            elif c.op == "STARTS":
                hits = s.strip().startswith(v)
            elif c.op == "ENDS":
                hits = s.strip().endswith(v)
            if hits:
                break
        return not hits if c.op == "NOT_CONTAINS" else hits

    f = c.field
    if f == "FROM":
        return text(h.sender, h.sender_address)
    if f == "TO":
        return text(*h.to)
    if f == "ANY_RECIPIENT":
        return text(*(h.to + h.cc))
    if f == "SUBJECT":
        return text(h.subject)
    if f == "CONTENT":
        return text(mail.preview)
    if f == "ATTACHMENT":
        return h.attachments
    if f == "VIP":
        return h.sender_address.lower() in ctx.vips
    if f == "UNREAD":
        return not h.seen
    if f == "FLAGGED":
        return h.flagged
    if f == "TODAY":
        return h.date >= ctx.start_of_today
    if f == "CATEGORY":
        return ctx.category_of(mail) == c.value
    return False


# ---------- JSON, same keys as Rules.kt ----------

def _conditions(items):
    out = []
    for o in items or []:
        if o.get("feld") in FIELDS:
            out.append(Condition(o["feld"], o.get("art") if o.get("art") in OPS else "CONTAINS", o.get("wert") or ""))
    return out


def encode(rules):
    return json.dumps([{"id": r.id, "name": r.name, "alle": r.all, "an": r.on,
                        "bedingungen": [{"feld": c.field, "art": c.op, "wert": c.value} for c in r.conditions],
                        "aktionen": [{"art": a.kind, "wert": a.value} for a in r.actions]} for r in rules], ensure_ascii=False)


def decode(text):
    try:
        items = json.loads(text) if text else []
        return [Rule(o["id"], o.get("name") or "", o.get("alle", True), _conditions(o.get("bedingungen")),
                     [Action(a["art"], a.get("wert") or "") for a in o.get("aktionen") or [] if a.get("art") in ACTIONS],
                     o.get("an", True)) for o in items]
    except (ValueError, KeyError, TypeError):
        return []


# ---------- Nachfassen und Wichtig (card 5907269d) ----------

FOLLOW_UP_DAYS = 3          # an unanswered question comes back to the top after about three days (Apple)
FOLLOW_UP_UNTIL_DAYS = 14   # older questions are let go
PRIORITY_HOURS = 48         # a mail counts as "wichtig" this long after it came

_QUOTE_START = re.compile(r"^(>|-{2,}\s*(Original|Ursprüngliche)|(Am|On|Le) .{4,120}(schrieb|wrote|a écrit)\b|Von: |From: |De : )",
                          re.IGNORECASE)

DEADLINES = ("dringend", "eilig", "frist", "bis morgen", "bis heute", "heute noch", "bis spätestens", "spätestens", "bis zum", "bis ende",
             "termin", "deadline", "rückmeldung bis", "bitte bis", "letzte erinnerung", "mahnung",
             "urgent", "asap", "due ", "by tomorrow", "by today", "by end of", "until ", "appointment", "reminder",
             "avant le", "d'ici", "rendez-vous")


def own_text(text):
    """What the sender wrote themselves: up to the first quote ("Am … schrieb", "> …") or signature ("-- ")."""
    out = []
    for line in (text or "").split("\n"):
        if _QUOTE_START.search(line.lstrip()) or line.rstrip() == "--":
            break
        out.append(line)
    return "\n".join(out)


def asks_question(text):
    return any("?" in w and not w.startswith("http") and "://" not in w for w in re.split(r"\s+", own_text(text)))


# Each word only at a word's start (Richard 07.10., card 2a849691: „determine“ is no Termin) – German compounds like
# „Fristende“ still count; „bis zum“ only before a date („Bis zum nächsten Mal!“ is a greeting). Twin of Smart.kt.
_DEADLINE = re.compile("|".join(r"(?<![^\W\d_])" + (r"bis zum \d" if d == "bis zum" else re.escape(d)) for d in DEADLINES))


def has_deadline(subject, text):
    return bool(_DEADLINE.search((subject + " " + own_text(text)).lower() + " "))


def mentions(text, name):
    parts = (name or "").strip().split()
    first = parts[0] if parts and len(parts[0]) >= 2 else None
    if not first:
        return False
    return bool(re.search(r"(?<![^\W\d_])" + re.escape(first) + r"(?![^\W\d_])", own_text(text), re.IGNORECASE))
