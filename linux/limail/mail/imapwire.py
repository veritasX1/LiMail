"""The small pieces of IMAP that imaplib leaves to the caller: reading FETCH/LIST answers (lists, strings,
literals) and the modified UTF-7 of mailbox names (RFC 3501 §5.1.3)."""

import base64
import re


class Literal(bytes):
    """A {n} literal – kept apart so a header block is never mistaken for an atom."""


def _stream(data):
    """imaplib's answer (bytes, or (prefix, literal) tuples, then the rest) as tokens of one line."""
    for item in data:
        if isinstance(item, tuple):
            prefix, literal = item
            yield prefix
            yield Literal(literal)
        elif item is not None:
            yield item


_TOKEN = re.compile(rb'\s*(?:(\()|(\))|"((?:[^"\\]|\\.)*)"|\{(\d+)\}$|([^\s()"\[\]]+(?:\[[^\]]*\](?:<[\d.]+>)?)?|\[[^\]]*\]))')


def parse(data):
    """Turns one IMAP answer into nested Python lists of bytes; NIL becomes None."""
    stack = [[]]
    for chunk in _stream(data):
        if isinstance(chunk, Literal):
            stack[-1].append(bytes(chunk))
            continue
        pos = 0
        while pos < len(chunk):
            m = _TOKEN.match(chunk, pos)
            if not m or m.end() == pos:
                break
            pos = m.end()
            if m.group(1):
                stack.append([])
            elif m.group(2):
                done = stack.pop()
                stack[-1].append(done)
            elif m.group(3) is not None:
                stack[-1].append(re.sub(rb"\\(.)", rb"\1", m.group(3)))
            elif m.group(4):
                pass   # the literal itself follows as its own chunk
            elif m.group(5):
                atom = m.group(5)
                stack[-1].append(None if atom.upper() == b"NIL" else atom)
    while len(stack) > 1:
        done = stack.pop()
        stack[-1].append(done)
    return stack[0]


def fetch_items(data):
    """FETCH answers → [{b'UID': …, b'FLAGS': […], …}, …]; each answer is '<seq> FETCH (k v k v …)'."""
    messages = []
    current = []
    for item in data:
        # Each message starts with b'12 (UID …' or (b'12 (UID … {n}', literal); a lone b')' closes it.
        current.append(item)
        if isinstance(item, bytes) and item.rstrip().endswith(b")"):
            messages.append(current)
            current = []
    if current:
        messages.append(current)
    out = []
    for raw in messages:
        tokens = parse(raw)
        lists = [t for t in tokens if isinstance(t, list)]
        if not lists:
            continue
        pairs = lists[0]
        entry = {}
        for i in range(0, len(pairs) - 1, 2):
            key = pairs[i].upper() if isinstance(pairs[i], bytes) else pairs[i]
            entry[key] = pairs[i + 1]
        out.append(entry)
    return out


def decode_utf7(name):
    """Mailbox names on the wire: '&AOQ-' is 'ä', '&-' is '&'."""
    if isinstance(name, bytes):
        name = name.decode("ascii", "replace")
    out, i = [], 0
    while i < len(name):
        if name[i] == "&":
            end = name.find("-", i)
            if end < 0:
                out.append(name[i:])
                break
            chunk = name[i + 1:end]
            if not chunk:
                out.append("&")
            else:
                b64 = chunk.replace(",", "/")
                b64 += "=" * (-len(b64) % 4)
                try:
                    out.append(base64.b64decode(b64).decode("utf-16-be"))
                except (ValueError, UnicodeDecodeError):
                    out.append("&" + chunk + "-")
            i = end + 1
        else:
            out.append(name[i])
            i += 1
    return "".join(out)


def encode_utf7(name):
    out, buffer = [], []

    def flush():
        if buffer:
            data = "".join(buffer).encode("utf-16-be")
            out.append("&" + base64.b64encode(data).decode().rstrip("=").replace("/", ",") + "-")
            buffer.clear()

    for ch in name:
        if 0x20 <= ord(ch) <= 0x7E:
            flush()
            out.append("&-" if ch == "&" else ch)
        else:
            buffer.append(ch)
    flush()
    return "".join(out)


def quote(name):
    """A mailbox name as an IMAP string."""
    wire = encode_utf7(name)
    return '"' + wire.replace("\\", "\\\\").replace('"', '\\"') + '"'


def has_attachments(structure):
    """Walks a BODYSTRUCTURE (as parsed lists) – IMAP answers it without sending the parts."""
    if not isinstance(structure, list) or not structure:
        return False
    if isinstance(structure[0], list):   # multipart: parts first, then the subtype
        subtype = next((x for x in structure if isinstance(x, bytes)), b"").lower()
        if subtype == b"encrypted":
            return False   # what is inside is not known before it is opened
        sub_parts = [part for part in structure if isinstance(part, list) and part and (isinstance(part[0], list) or isinstance(part[0], bytes))]
        if subtype == b"signed":
            sub_parts = sub_parts[:1]   # the signature itself (smime.p7s, signature.asc) is no attachment
        return any(has_attachments(part) for part in sub_parts)
    kind = (structure[0] or b"").lower()
    sub = (structure[1] or b"").lower() if len(structure) > 1 and isinstance(structure[1], bytes) else b""
    if kind == b"application" and sub in (b"pkcs7-mime", b"x-pkcs7-mime", b"pkcs7-signature", b"x-pkcs7-signature", b"pgp-signature"):
        return False
    params = structure[2] if len(structure) > 2 and isinstance(structure[2], list) else []
    named = any(isinstance(params[i], bytes) and params[i].lower() in (b"name", b"filename") for i in range(0, len(params), 2))
    disposition = None
    for item in structure[7:]:
        if isinstance(item, list) and item and isinstance(item[0], bytes) and item[0].lower() in (b"attachment", b"inline"):
            disposition = item[0].lower()
            if isinstance(item[1] if len(item) > 1 else None, list):
                named = named or any(isinstance(v, bytes) and v.lower() == b"filename" for v in item[1])
            break
    if disposition == b"attachment":
        return True
    return named and kind != b"text" and disposition != b"inline"
