"""A mail being written (card b78b1a60): who, what, and – for replies – what it answers (card bf1c20d0).
Twin of Draft.kt, DraftJson.kt and MailTo.kt (same JSON, so drafts and the outbox read alike)."""

import email.utils
import json
import mimetypes
import re
import time
import urllib.parse
import uuid
from dataclasses import dataclass, field, replace
from datetime import datetime
from email.message import EmailMessage
from email.headerregistry import Address

from ..i18n import _, language


class BadAddress(ValueError):
    pass


@dataclass(frozen=True)
class Ref:
    """Where a mail lives – enough to mark it answered or replace a saved copy, none of its contents."""
    account: int
    mailbox: str
    uid: int
    message_id: str | None = None


@dataclass(frozen=True)
class Attached:
    id: str
    name: str
    type: str
    size: int


@dataclass(frozen=True)
class Draft:
    account: int
    to: str = ""
    cc: str = ""
    bcc: str = ""
    subject: str = ""
    text: str = ""
    in_reply_to: str | None = None
    references: tuple = ()
    answers: Ref | None = None
    saved: Ref | None = None
    files: tuple = ()
    html: str | None = None
    sign: bool = False        # Verschlüsselung und Signatur (card a43b03f3)
    encrypt: bool = False
    raw: str = ""             # a finished mail (newsletter): attachment id of its bytes – sent exactly as it is
    no_copy: bool = False     # no copy into "Gesendet" (the mails of a newsletter sent one by one)
    copy_only: bool = False   # never sent: only kept in "Gesendet" – the record of a newsletter sent one by one (bc500c51)
    forwards: Ref | None = None   # the forwarded mail – marked $Forwarded once sent, like Apple (card ba83cec1)

    @property
    def is_empty(self):
        return not any(s.strip() for s in (self.to, self.cc, self.bcc, self.subject, self.text)) and not self.files

    def recipients(self):
        return parse_list(self.to), parse_list(self.cc), parse_list(self.bcc)

    @property
    def sendable(self):
        try:
            return any(self.recipients())
        except BadAddress:
            return False

    def with_(self, **changes):
        return replace(self, **changes)


_SIMPLE = re.compile(r"^[^@\s<>(),;:\"]+@[^@\s<>(),;:\"]+\.[^@\s<>(),;:\"]+$")


def parse_list(text):
    """Every recipient parsed; a wrong address names itself, so the sheet can show it."""
    out = []
    for part in [p.strip() for p in re.split(r"[,;]", text or "") if p.strip()]:
        name, address = email.utils.parseaddr(part)
        if not address or not _SIMPLE.match(address):
            raise BadAddress(_("„{address}“ ist keine gültige E-Mail-Adresse.", address=part))
        out.append((name, address))
    return out


def reply_subject(subject):
    """"Re: …" once – not "Re: Re: …"; also understands the German "AW:" and French "RE:"."""
    return subject if re.match(r"^\s*(re|aw|antw|réf)\s*:", subject or "", re.IGNORECASE) else f"Re: {subject}"


def forward_subject(subject):
    return subject if re.match(r"^\s*(fwd?|wg|tr)\s*:", subject or "", re.IGNORECASE) else f"Fwd: {subject}"


def day_and_time(millis):
    """Day and clock of a mail as the quote and forward headers write them („05.10.2026“, „17:40“)."""
    at = datetime.fromtimestamp(millis / 1000)
    if language() == "en":
        date = f"{at.month}/{at.day}/{at.year}"
        clock = f"{(at.hour + 11) % 12 + 1}:{at.minute:02d} {'AM' if at.hour < 12 else 'PM'}"
    else:
        date = f"{at.day:02d}.{at.month:02d}.{at.year:04d}"
        clock = f"{at.hour:02d}:{at.minute:02d}"
    return date, clock


def quote_header(header):
    """Apple's quote header: "Am 05.10.2026 um 17:40 schrieb Bernd Beispiel <bernd@…>:"."""
    who = f"{header.sender} <{header.sender_address}>" if header.sender and header.sender != header.sender_address \
        else header.sender_address
    date, clock = day_and_time(header.date)
    return _("Am {date} um {time} schrieb {who}:", date=date, time=clock, who=who)


def quote(text):
    return "\n".join(">" if not line else f"> {line}" for line in (text or "").rstrip().split("\n"))


def reply(account, mailbox, header, body_text, me, all_=False, quote_level=True):
    """Reply (to the sender) or Reply All (also everyone else, without oneself), with the quoted text below.
    quote_level=False: iOS „Zitatebene erhöhen“ off – the original below as it is, without „>“ (card 2aa72fd5)."""
    others = [a for a in header.to + (header.cc if all_ else [])
              if a.lower() != (me or "").lower() and a.lower() != header.sender_address.lower()] if all_ else []
    return Draft(account=account, to=header.sender_address, cc=", ".join(dict.fromkeys(others)),
                 subject=reply_subject(header.subject),
                 text="\n\n" + quote_header(header) + "\n\n" + (quote(body_text or "") if quote_level else (body_text or "").rstrip()),
                 # The start of the conversation and the answered mail: the receiver's app keeps the thread together.
                 in_reply_to=header.message_id, references=tuple(dict.fromkeys(x for x in (header.thread, header.message_id) if x)),
                 answers=Ref(account, mailbox, header.uid, header.message_id))


def forward(account, header, body_text, mailbox=None):
    head = "\n".join([
        _("Anfang der weitergeleiteten Nachricht:"), "",
        _("Von: {value}", value=f"{header.sender} <{header.sender_address}>"),
        _("Betreff: {value}", value=header.subject),
        # Like Apple: Von / Betreff / Datum / An (Michelle 07.10., card bf1c20d0).
        _("Datum: {value}", value=_("{date} um {time}", date=day_and_time(header.date)[0], time=day_and_time(header.date)[1])),
        _("An: {value}", value=", ".join(header.to)),
    ])
    return Draft(account=account, subject=forward_subject(header.subject), text=f"\n\n{head}\n\n{body_text or ''}",
                 forwards=Ref(account, mailbox, header.uid, header.message_id) if mailbox else None)


def build(draft, sender_name, sender_address, attachment_bytes=lambda _id: None, domain=None):
    """The MIME message to send: text (and HTML when formatted), attachments, reply headers."""
    to, cc, bcc = draft.recipients()
    msg = EmailMessage()
    msg["From"] = str(Address(sender_name or "", addr_spec=sender_address)) if sender_name else sender_address
    if to:
        msg["To"] = ", ".join(email.utils.formataddr(a) for a in to)
    if cc:
        msg["Cc"] = ", ".join(email.utils.formataddr(a) for a in cc)
    if bcc:
        msg["Bcc"] = ", ".join(email.utils.formataddr(a) for a in bcc)
    msg["Subject"] = draft.subject
    msg["Date"] = email.utils.formatdate(localtime=True)
    # Like Apple and the phone (PrivateMimeMessage): a random UUID – make_msgid() would tell the time, the process
    # number and the computer's name.
    msg["Message-ID"] = f"<{str(uuid.uuid4()).upper()}@{domain or sender_address.rpartition('@')[2] or 'limail.invalid'}>"
    if draft.in_reply_to:
        msg["In-Reply-To"] = draft.in_reply_to
        msg["References"] = " ".join(dict.fromkeys(list(draft.references) + [draft.in_reply_to]))
    msg["User-Agent"] = "LiMail"
    msg.set_content(draft.text or "")
    if draft.html:
        msg.add_alternative(draft.html, subtype="html")
    for f in draft.files:
        data = attachment_bytes(f.id)
        if data is None:
            continue
        main, _sep, sub = (f.type or mimetypes.guess_type(f.name)[0] or "application/octet-stream").partition("/")
        msg.add_attachment(data, maintype=main, subtype=sub or "octet-stream", filename=f.name)
    return msg


# ---------- kept as JSON (encrypted database), same keys as DraftJson.kt ----------

def _ref(r):
    return None if r is None else {"konto": r.account, "postfach": r.mailbox, "uid": r.uid, "messageId": r.message_id}


def _unref(o):
    return None if not o else Ref(int(o["konto"]), o["postfach"], int(o["uid"]), o.get("messageId") or None)


def encode(d):
    return json.dumps({"konto": d.account, "an": d.to, "kopie": d.cc, "blind": d.bcc, "betreff": d.subject, "text": d.text,
                       "inReplyTo": d.in_reply_to, "references": list(d.references), "answers": _ref(d.answers),
                       "saved": _ref(d.saved), "html": d.html,
                       "files": [{"id": f.id, "name": f.name, "type": f.type, "size": f.size} for f in d.files],
                       "signieren": d.sign, "verschluesseln": d.encrypt, "roh": d.raw, "ohneKopie": d.no_copy, "nurKopie": d.copy_only,
                       "forwards": _ref(d.forwards)},
                      ensure_ascii=False)


def decode(text):
    try:
        o = json.loads(text)
        return Draft(int(o["konto"]), o.get("an") or "", o.get("kopie") or "", o.get("blind") or "", o.get("betreff") or "",
                     o.get("text") or "", o.get("inReplyTo") or None, tuple(o.get("references") or ()),
                     _unref(o.get("answers")), _unref(o.get("saved")),
                     tuple(Attached(f["id"], f["name"], f["type"], int(f["size"])) for f in o.get("files") or ()),
                     o.get("html") or None, bool(o.get("signieren")), bool(o.get("verschluesseln")), o.get("roh") or "",
                     bool(o.get("ohneKopie")), bool(o.get("nurKopie")), _unref(o.get("forwards")))
    except (ValueError, KeyError, TypeError):
        return None


# ---------- mailto: (RFC 6068) ----------

@dataclass(frozen=True)
class MailTo:
    to: str
    cc: str
    bcc: str
    subject: str
    body: str


def parse_mailto(uri):
    if not uri.lower().startswith("mailto:"):
        return None
    rest = uri[7:]
    path, _q, query = rest.partition("?")
    dec = lambda s: urllib.parse.unquote(s)
    fields = {}
    for part in [p for p in query.split("&") if p]:
        key, _e, value = part.partition("=")
        fields.setdefault(key.lower(), []).append(dec(value))

    def all_(k):
        return [x.strip() for v in fields.get(k, []) for x in v.split(",") if x.strip()]
    to = [x.strip() for x in dec(path).split(",") if x.strip()] + all_("to")
    return MailTo(", ".join(to), ", ".join(all_("cc")), ", ".join(all_("bcc")),
                  (fields.get("subject") or [""])[0], (fields.get("body") or [""])[0].replace("\r\n", "\n"))


def now_ms():
    return int(time.time() * 1000)
