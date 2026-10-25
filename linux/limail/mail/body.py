"""A mail taken apart for reading: plain text, HTML (shown in the closed-off WebKit view) and attachments.
Twin of Body.kt."""

import html as htmllib
import re
from dataclasses import dataclass, field
from email import message_from_bytes, policy


@dataclass
class Attachment:
    name: str
    type: str
    size: int
    inline: bool
    content_id: str | None = None


@dataclass
class Body:
    text: str | None
    html: str | None
    attachments: list = field(default_factory=list)
    parts: list = field(default_factory=list, repr=False, compare=False)   # MIME parts in the order of attachments
    unsubscribe: list = field(default_factory=list)    # List-Unsubscribe targets (mailto:/https:)
    one_click: bool = False                            # RFC 8058 One-Click works
    raw: bool = False                                  # MIME broken: text is the mail's raw source, so it can still be read
    complete: bool = True
    security: object = None                            # secure.Security when the mail was signed or encrypted
    subject: str | None = None                         # the real subject from protected headers, when it differs (035f022c)
    singly: str | None = None                          # LiMail's record of a newsletter sent one by one: the group (bc500c51)

    def bytes(self, index):
        """The bytes of attachment [index] (decoded from base64/quoted-printable)."""
        try:
            return self.parts[index].get_payload(decode=True)
        except (IndexError, AttributeError):
            return None

    def cid(self, content_id):
        """An inline image of an HTML mail (src="cid:…") – already in the mail, nothing loaded from outside."""
        wanted = content_id.strip("<>")
        for a, part in zip(self.attachments, self.parts):
            if a.content_id and a.content_id.strip("<>") == wanted:
                return a.type, part.get_payload(decode=True)
        return None

    def plain(self):
        return self.text if self.text is not None else html_to_text(self.html) if self.html else ""

    def preview(self, length=240):
        """The list's preview lines (Apple: two by default): text, or the HTML's words, without quoted parts."""
        source = self.plain()
        lines = []
        for line in source.splitlines():
            line = line.strip()
            if _QUOTE_HEADER.match(line):
                break
            if line and not line.startswith(">"):
                lines.append(line)
        return re.sub(r"\s+", " ", " ".join(lines))[:length]


# "Am 4. Okt. 2026 um 10:00 schrieb …", "On Oct 4, 2026, … wrote:", "Le … a écrit :" – where the quote starts.
_QUOTE_HEADER = re.compile(r"^(am|on|le) .{4,120}(schrieb|wrote|a écrit)\b.{0,160}:\s*$|^(am|on|le) .{4,120}(wrote|a écrit)\s*:?$",
                           re.IGNORECASE)


def _content(part):
    try:
        return part.get_content()
    except Exception:
        payload = part.get_payload(decode=True) or b""
        return payload.decode(part.get_content_charset() or "utf-8", "replace")


_LOST = re.compile(r"(?mi)^(--\S+|content-type\s*:)")


def _lost_part(message):
    """A part the parser could not see: before the first real boundary stands another boundary or a part's header (a
    boundary that was never announced, card 9e95bde2) – the parser drops it as preamble, silently."""
    for part in message.walk():
        if part.is_multipart() and part.preamble and _LOST.search(part.preamble):
            return True
    return False


def _source_text(raw):
    """The mail's own text, headers off, as readable as it gets."""
    source = raw.decode("utf-8", "replace")
    if "�" in source:
        source = raw.decode("cp1252", "replace")
    return source.split("\r\n\r\n", 1)[-1] if "\r\n\r\n" in source else source.split("\n\n", 1)[-1]


def parse(raw):
    try:
        message = message_from_bytes(raw, policy=policy.default)
        body = parse_message(message)
        if _lost_part(message):
            # Nothing may go missing without a word: the raw text, and the attachments that could be read.
            return Body(_source_text(raw), None, body.attachments, body.parts, body.unsubscribe, body.one_click, raw=True)
        if body.text is not None or body.html is not None or body.attachments:
            return body
    except Exception:
        pass
    # Broken or unusual MIME: show the mail's own text rather than nothing.
    return Body(_source_text(raw), None, raw=True)


def parse_message(message):
    text = html = None
    attachments, parts = [], []

    def walk(part):
        nonlocal text, html
        disposition = (part.get_content_disposition() or "").lower()
        name = part.get_filename()
        ctype = part.get_content_type()
        if part.is_multipart():
            for sub in part.iter_parts() if hasattr(part, "iter_parts") else part.get_payload():
                walk(sub)
        elif ctype == "message/rfc822" and disposition != "attachment":
            for sub in part.get_payload():
                walk(sub)
        elif disposition == "attachment" or (name and not ctype.startswith("text/")) or \
                (part.get("Content-ID") and not ctype.startswith("text/")):
            payload = part.get_payload(decode=True) or b""
            attachments.append(Attachment(name or "Anhang", ctype, len(payload), disposition == "inline" or
                                          (not disposition and bool(part.get("Content-ID"))),
                                          (part.get("Content-ID") or "").strip() or None))
            parts.append(part)
        elif ctype == "text/plain" and text is None:
            text = _content(part)
        elif ctype == "text/html" and html is None:
            html = _content(part)

    try:
        walk(message)
    except Exception:
        pass
    unsubscribe = re.findall(r"<([^>]+)>", ",".join(str(v) for v in message.get_all("List-Unsubscribe") or []))
    one_click = any(str(v).replace(" ", "").lower() == "list-unsubscribe=one-click" for v in message.get_all("List-Unsubscribe-Post") or [])
    singly = str(message.get("X-LiMail-Einzeln") or "").strip() or None
    return Body(text, html, attachments, parts, [u.strip() for u in unsubscribe], one_click, singly=singly)


def html_to_text(html):
    """Words of an HTML mail for previews and search – not for showing it (that is WebKit's job)."""
    s = re.sub(r"(?is)<(style|script|head|title)[^>]*>.*?</\1>", " ", html)
    s = re.sub(r"(?i)<br\s*/?>|</p>|</div>|</tr>|</h[1-6]>|</li>", "\n", s)
    s = re.sub(r"(?s)<[^>]+>", " ", s)
    s = htmllib.unescape(s).replace("‌", "")
    return "\n".join(re.sub(r"[ \t ]+", " ", line).strip() for line in s.splitlines())
