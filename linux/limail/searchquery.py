"""Suchen wie Mail auf dem Mac (card f9219d89, Apple-Handbuch macOS 27, „Suchen von E-Mails“): UND, ODER, NICHT in
Großbuchstaben (auch AND/OR/NOT und „-wort“), Kopfzeilen wie „von: Anne“, „an:“, „kopie:“, „betreff:“, ein Datumsbereich
„02.04.23 bis 19.04.23“ und Wörter in Anführungszeichen als Ganzes. ODER bindet schwächer als UND: „a b ODER c“ heißt
(a und b) oder c. Ohne Operatoren bleibt alles wie bisher: jedes Wort muss vorkommen, als Wortanfang.
"""

import re
from dataclasses import dataclass, field
from datetime import datetime, timedelta

AND, OR, NOT = {"UND", "AND", "ET"}, {"ODER", "OR", "OU"}, {"NICHT", "NOT", "SAUF"}
# Kopfzeilen (deutsch, englisch, französisch – klein geschrieben verglichen)
FIELDS = {"von": "from", "from": "from", "de": "from", "an": "to", "to": "to", "à": "to", "kopie": "cc", "cc": "cc",
          "betreff": "subject", "subject": "subject", "objet": "subject"}
_DATE = r"\d{1,2}\.\d{1,2}\.(?:\d{4}|\d{2})?"
_RANGE = re.compile(rf"(?<!\S)({_DATE})\s+(?:bis|to|-|–)\s+({_DATE})(?!\S)", re.IGNORECASE)
_TOKEN = re.compile(r'(-?)(?:(\w+):\s*)?(?:"([^"]*)"|„([^“”"]*)[“”"]|(\S+))')


@dataclass
class Term:
    words: tuple          # ein Wort oder eine Wortfolge (aus Anführungszeichen)
    field: str = ""       # "" = Absender, Betreff, Vorschau; sonst from/to/cc/subject
    negated: bool = False


@dataclass
class Query:
    groups: list = field(default_factory=list)   # ODER-Gruppen, jede eine Liste von Terms (UND)
    since: int = 0          # Datumsbereich in ms (0 = offen)
    until: int = 0
    advanced: bool = False  # Operatoren, Kopfzeilen, Anführungszeichen oder Datum – sonst sucht der Index wie bisher allein

    def empty(self):
        return not any(self.groups) and not self.since and not self.until

    def words(self):
        """Was hervorgehoben wird und Top-Treffer macht: die gesuchten Wörter ohne Operatoren und Verneintes."""
        return [w.lower() for g in self.groups for t in g if not t.negated for w in t.words]

    def plain(self, group):
        """Die Wörter einer Gruppe, die der Volltextindex vorab finden kann (positiv, ohne Kopfzeile)."""
        return [t for t in group if not t.negated and not t.field]


def _date(text, end=False):
    day, month, year = (text.split(".") + [""])[:3]
    now = datetime.now()
    y = int(year) + (2000 if len(year) == 2 else 0) if year else now.year
    try:
        d = datetime(y, int(month), int(day))
    except ValueError:
        return 0
    return int(((d + timedelta(days=1)) if end else d).timestamp() * 1000)


def _words(text):
    return tuple(w for w in re.split(r"[^\w]+", text.lower()) if w)


def parse(text):
    q = Query()
    found = _RANGE.search(text)
    if found:
        q.since, q.until = _date(found.group(1)), _date(found.group(2), end=True)
        text = text[:found.start()] + " " + text[found.end():]
        q.advanced = True
    group, negate_next = [], False
    for m in _TOKEN.finditer(text):
        minus, name, quoted, quoted_de, bare = m.groups()
        raw = quoted if quoted is not None else quoted_de if quoted_de is not None else bare or ""
        if name is None and quoted is None and quoted_de is None:
            if raw in AND:
                q.advanced = True
                continue
            if raw in OR:
                q.advanced = True
                if group:
                    q.groups.append(group)
                group, negate_next = [], False
                continue
            if raw in NOT:
                q.advanced = negate_next = True
                continue
        key = FIELDS.get((name or "").lower(), "")
        if name and not key:   # kein bekannter Kopf: „uhr:12“ ist ein gewöhnliches Wort
            raw = f"{name}:{raw}"
        words = _words(raw)
        if words:
            term = Term(words, key, negated=bool(minus) or negate_next)
            q.advanced = q.advanced or term.negated or bool(key) or quoted is not None or quoted_de is not None
            group.append(term)
        negate_next = False
    if group:
        q.groups.append(group)
    return q


def _has(words, hay):
    """Wie der Index: jedes Wort als Wortanfang, eine Wortfolge zusammenhängend."""
    return re.search(r"(?<!\w)" + r"\W+".join(re.escape(w) for w in words), hay) is not None


def _hay(mail, key):
    h = mail.header
    if key == "from":
        return f"{h.sender} {h.sender_address}".lower()
    if key == "to":
        return " ".join(h.to).lower()
    if key == "cc":
        return " ".join(h.cc).lower()
    if key == "subject":
        return (h.subject or "").lower()
    return f"{h.sender} {h.sender_address} {h.subject} {mail.preview or ''}".lower()


def in_range(query, mail):
    date = mail.header.date
    return not (query.since and date < query.since or query.until and date >= query.until)


def group_matches(group, mail, server_found=False):
    """[server_found]: der Server hat die positiven Wörter schon im ganzen Text gefunden – dann zählen nur noch Verneintes
    und Kopfzeilen (die Vorschau hier kennt den Rest der E-Mail nicht)."""
    return all(_has(t.words, _hay(mail, t.field)) != t.negated for t in group
               if not (server_found and not t.negated and not t.field))


def matches(query, mail):
    if not in_range(query, mail):
        return False
    return not query.groups or any(group_matches(g, mail) for g in query.groups)


def server_text(query):
    """Was „Auf dem Server suchen“ fragt: die positiven Wörter der ersten Gruppe."""
    return " ".join(" ".join(t.words) for t in query.plain(query.groups[0])) if query.groups else ""
