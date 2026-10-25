"""Newsletter-Werkstatt (card d716bc38) – Briefpapier is back (Olaf: "Apple hat die Funktion mal abgestellt … das hat mich
geärgert"). A newsletter is a title, a sub line and blocks (Überschrift, Text, Bild, Knopf, Trenner) on one of the shared
templates (shared/newsletter/vorlagen.json). render() makes mail-safe HTML (tables, inline styles – what every mail
program shows) and the plain-text part. Nothing phones home: no remote images, no tracking pixels, no counted links;
every mail carries a way to unsubscribe. Twin of Newsletter.kt – both make byte-identical HTML (shared/newsletter/beispiel-*)."""

import json
import re
import uuid
from dataclasses import dataclass, field
from pathlib import Path

SHARED = Path(__file__).resolve().parents[2] / "shared" / "newsletter"
_LOCAL = Path(__file__).resolve().parent / "newsletter_vorlagen.json"   # the installed copy (install.sh), if any


def templates():
    for path in (SHARED / "vorlagen.json", _LOCAL):
        try:
            return json.loads(path.read_text(encoding="utf-8"))["vorlagen"]
        except (OSError, ValueError, KeyError):
            continue
    return []


def template(template_id):
    found = templates()
    return next((t for t in found if t["id"] == template_id), found[0] if found else None)


@dataclass
class Block:
    art: str                 # ueberschrift, text, bild, knopf, trenner
    text: str = ""
    link: str = ""
    bild: str = ""           # attachment id (bytes in the encrypted store)
    alt: str = ""

    def to_json(self):
        return {k: v for k, v in (("art", self.art), ("text", self.text), ("link", self.link), ("bild", self.bild), ("alt", self.alt)) if v}


@dataclass
class Newsletter:
    id: str
    titel: str
    unterzeile: str = ""
    vorlage: str = "schlicht"
    bausteine: list = field(default_factory=list)
    betreff: str = ""
    gruppe: str = ""
    konto: int = 0
    einzeln: bool = True     # one mail per person (with their first name) – else one mail with Bcc

    @staticmethod
    def new(template_id="schlicht"):
        """A new newsletter with the template's example in the user's language (the catalogue translates it)."""
        from .i18n import _ as tr
        t = template(template_id) or {"id": "schlicht", "beispiel": {"titel": "", "bausteine": []}}
        example = t.get("beispiel", {})
        local = lambda text: tr(text) if text else ""
        blocks = [Block(**{**b, "text": local(b.get("text", ""))}) for b in example.get("bausteine", [])]
        return Newsletter(str(uuid.uuid4()), local(example.get("titel", "")), local(example.get("unterzeile", "")), t["id"], blocks,
                          local(example.get("titel", "")))

    def to_json(self):
        return json.dumps({"id": self.id, "titel": self.titel, "unterzeile": self.unterzeile, "vorlage": self.vorlage,
                           "bausteine": [b.to_json() for b in self.bausteine], "betreff": self.betreff, "gruppe": self.gruppe,
                           "konto": self.konto, "einzeln": self.einzeln}, ensure_ascii=False)

    @staticmethod
    def from_json(text):
        o = json.loads(text)
        return Newsletter(o["id"], o.get("titel", ""), o.get("unterzeile", ""), o.get("vorlage", "schlicht"),
                          [Block(**{k: b.get(k, "") for k in ("art", "text", "link", "bild", "alt")}) for b in o.get("bausteine", [])],
                          o.get("betreff", ""), o.get("gruppe", ""), int(o.get("konto", 0)), bool(o.get("einzeln", True)))


@dataclass
class Context:
    """Who it is for and from – filled per mail."""
    vorname: str = ""            # empty: the group's word for everyone ("zusammen")
    anrede_alle: str = "zusammen"
    absender_name: str = ""
    absender_adresse: str = ""
    gruppe: str = ""
    abmelden: str = ""           # mailto: link for unsubscribing
    bilder: dict = field(default_factory=dict)   # attachment id → src (cid:… when sending, data:… in the preview)
    hinweis: str = "Du bekommst diese E-Mail, weil du in der Liste „{gruppe}“ von {absender} stehst."
    abmelden_text: str = "Abmelden"


def esc(text):
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def safe_link(link):
    link = (link or "").strip()
    return link if re.match(r"(?i)^(https?://|mailto:)", link) else ""


def fill(text, ctx):
    return (text or "").replace("{vorname}", ctx.vorname or ctx.anrede_alle)


def paragraphs(text, style):
    parts = [p for p in re.split(r"\n\s*\n", text.strip()) if p.strip()]
    return "".join(f'<p style="{style}">' + "<br>".join(esc(line) for line in p.split("\n")) + "</p>" for p in parts)


def render(doc, ctx, t=None):
    """(html, text) of one mail."""
    t = t or template(doc.vorlage)
    f, s, r = t["farben"], t["schrift"], int(t.get("radius", 0))
    body_font = f"font-family:{s['text']};"
    title_font = f"font-family:{s['titel']};"
    align = "center" if t.get("kopf") == "zentriert" else "left"
    text_style = f"margin:0 0 14px 0;{body_font}font-size:16px;line-height:1.55;color:{f['text']};"
    out = []
    out.append('<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">'
               f'<meta name="color-scheme" content="light"><title>{esc(doc.titel)}</title></head>')
    out.append(f'<body style="margin:0;padding:0;background:{f["seite"]};">')
    out.append(f'<table role="presentation" width="100%" cellspacing="0" cellpadding="0" border="0" bgcolor="{f["seite"]}" '
               f'style="background:{f["seite"]};"><tr><td align="center" style="padding:24px 12px;">')
    out.append(f'<table role="presentation" width="600" cellspacing="0" cellpadding="0" border="0" bgcolor="{f["karte"]}" '
               f'style="width:100%;max-width:600px;background:{f["karte"]};border-radius:{r}px;overflow:hidden;">')
    # ---- head ----
    kopf = t.get("kopf", "links")
    head_bg = f["kopf_hg"]
    border = f"border-bottom:3px solid {f['akzent']};" if kopf == "linie" else ""
    out.append(f'<tr><td align="{align}" bgcolor="{head_bg}" style="background:{head_bg};padding:28px 32px 22px 32px;{border}">')
    out.append(f'<h1 style="margin:0;{title_font}font-size:28px;line-height:1.2;font-weight:bold;color:{f["kopf_text"]};">{esc(doc.titel)}</h1>')
    if doc.unterzeile:
        out.append(f'<p style="margin:6px 0 0 0;{body_font}font-size:14px;color:{f["kopf_text"]};opacity:0.8;">{esc(doc.unterzeile)}</p>')
    out.append("</td></tr>")
    # ---- blocks ----
    out.append('<tr><td style="padding:26px 32px 8px 32px;">')
    trenner = t.get("trenner", "linie")
    for b in doc.bausteine:
        if b.art == "ueberschrift":
            out.append(f'<h2 style="margin:22px 0 10px 0;{title_font}font-size:20px;line-height:1.3;color:{f["akzent"]};">'
                       f'{esc(fill(b.text, ctx))}</h2>')
        elif b.art == "text":
            out.append(paragraphs(fill(b.text, ctx), text_style))
        elif b.art == "bild":
            src = ctx.bilder.get(b.bild, "")
            if src:
                out.append(f'<p style="margin:8px 0 16px 0;text-align:center;"><img src="{esc(src)}" alt="{esc(b.alt)}" width="536" '
                           f'style="display:block;width:100%;max-width:536px;height:auto;border:0;border-radius:{min(r, 12)}px;"></p>')
                if b.text:
                    out.append(f'<p style="margin:-8px 0 16px 0;{body_font}font-size:13px;color:{f["gedimmt"]};text-align:center;">'
                               f'{esc(fill(b.text, ctx))}</p>')
        elif b.art == "knopf":
            link = safe_link(b.link)
            if link and b.text:
                out.append(f'<table role="presentation" cellspacing="0" cellpadding="0" border="0" align="{align}" style="margin:10px 0 18px 0;">'
                           f'<tr><td bgcolor="{f["akzent"]}" style="background:{f["akzent"]};border-radius:{min(r, 24)}px;">'
                           f'<a href="{esc(link)}" style="display:inline-block;padding:12px 22px;{body_font}font-size:16px;'
                           f'font-weight:bold;color:{f["akzent_text"]};text-decoration:none;">{esc(fill(b.text, ctx))}</a></td></tr></table>')
        elif b.art == "trenner":
            if trenner.startswith("ornament:"):
                out.append(f'<p style="margin:18px 0;text-align:center;font-size:18px;color:{f["akzent"]};">{esc(trenner[9:])}</p>')
            elif trenner == "punkte":
                out.append(f'<p style="margin:18px 0;text-align:center;font-size:18px;letter-spacing:8px;color:{f["akzent"]};">• • •</p>')
            else:
                out.append(f'<hr style="border:0;border-top:1px solid {f["linie"]};margin:22px 0;">')
    out.append("</td></tr>")
    # ---- foot: who sends it, why you get it, how to leave ----
    sender = ctx.absender_name or ctx.absender_adresse
    reason = ctx.hinweis.replace("{gruppe}", ctx.gruppe).replace("{absender}", sender)
    out.append(f'<tr><td style="padding:16px 32px 26px 32px;border-top:1px solid {f["linie"]};">')
    out.append(f'<p style="margin:0;{body_font}font-size:12px;line-height:1.5;color:{f["gedimmt"]};">{esc(sender)}'
               + (f' · <a href="mailto:{esc(ctx.absender_adresse)}" style="color:{f["gedimmt"]};">{esc(ctx.absender_adresse)}</a>'
                  if ctx.absender_name and ctx.absender_adresse else "") + "</p>")
    out.append(f'<p style="margin:6px 0 0 0;{body_font}font-size:12px;line-height:1.5;color:{f["gedimmt"]};">{esc(reason)}'
               + (f' <a href="{esc(ctx.abmelden)}" style="color:{f["akzent"]};">{esc(ctx.abmelden_text)}</a>' if ctx.abmelden else "") + "</p>")
    out.append("</td></tr></table></td></tr></table></body></html>")
    return "".join(out), plain(doc, ctx, reason)


def plain(doc, ctx, reason):
    lines = [doc.titel]
    if doc.unterzeile:
        lines.append(doc.unterzeile)
    lines.append("")
    for b in doc.bausteine:
        if b.art == "ueberschrift":
            lines += ["", fill(b.text, ctx).upper(), ""]
        elif b.art == "text":
            lines += [fill(b.text, ctx).strip(), ""]
        elif b.art == "knopf" and safe_link(b.link):
            lines += [f"{fill(b.text, ctx)}: {safe_link(b.link)}", ""]
        elif b.art == "bild" and b.text:
            lines += [f"[{fill(b.text, ctx)}]", ""]
        elif b.art == "trenner":
            lines += ["———", ""]
    lines += ["--", ctx.absender_name or ctx.absender_adresse, reason]
    if ctx.abmelden:
        lines.append(f"{ctx.abmelden_text}: {ctx.abmelden}")
    return re.sub(r"\n{3,}", "\n\n", "\n".join(lines)).strip() + "\n"


def unsubscribe_link(address, title):
    """A plain mailto – no list server, no counting: the person answers, the sender takes them off the list."""
    from urllib.parse import quote
    return f"mailto:{address}?subject={quote('Abmelden: ' + title)}&body={quote('Bitte nehmt mich aus der Liste.')}"


def first_name(name, address=""):
    """"Erika Beispiel" → "Erika"; "Beispiel, Erika" → "Erika"; no name: nothing (the group's word is used)."""
    name = (name or "").strip().strip('"')
    if not name or "@" in name:
        return ""
    if "," in name:
        name = name.split(",", 1)[1].strip()
    return name.split()[0]


# ---------- Empfängergruppen ----------

@dataclass
class Member:
    name: str
    adresse: str
    abgemeldet: bool = False


@dataclass
class Group:
    id: str
    name: str
    anrede: str = "zusammen"      # what {vorname} becomes when a mail goes to everyone at once (Bcc)
    mitglieder: list = field(default_factory=list)

    @staticmethod
    def new(name):
        return Group(str(uuid.uuid4()), name)

    def active(self):
        return [m for m in self.mitglieder if not m.abgemeldet]

    def to_json(self):
        return json.dumps({"id": self.id, "name": self.name, "anrede": self.anrede,
                           "mitglieder": [{"name": m.name, "adresse": m.adresse, **({"abgemeldet": True} if m.abgemeldet else {})}
                                          for m in self.mitglieder]}, ensure_ascii=False)

    @staticmethod
    def from_json(text):
        o = json.loads(text)
        return Group(o["id"], o.get("name", ""), o.get("anrede", "zusammen"),
                     [Member(m.get("name", ""), m["adresse"], bool(m.get("abgemeldet"))) for m in o.get("mitglieder", [])])

    def add_text(self, text):
        """Adds what was pasted or typed: one person per line or separated by commas – "Erika Beispiel <erika@…>" or just
        the address. Returns how many were new."""
        import email.utils
        known = {m.adresse.lower() for m in self.mitglieder}
        added = 0
        for name, address in email.utils.getaddresses([text.replace("\n", ",").replace(";", ",")]):
            address = address.strip()
            if "@" not in address or "." not in address.rpartition("@")[2] or address.lower() in known:
                continue
            self.mitglieder.append(Member(name.strip(), address))
            known.add(address.lower())
            added += 1
        return added


UNSUBSCRIBE = re.compile(r"^\s*((re|aw|antw)\s*:\s*)*abmelden\s*:", re.IGNORECASE)


def is_unsubscribe(subject):
    """An answer to the Abmelden link (subject "Abmelden: <Titel>") – the person is taken off the lists by itself."""
    return bool(UNSUBSCRIBE.match(subject or ""))


# ---------- the mails ----------

def build_mail(doc, ctx, sender_name, sender_address, to=None, bcc=None, images=None):
    """One finished mail: text and HTML side by side, pictures inside the mail (cid:), the unsubscribe address in the header
    (List-Unsubscribe – mail programs show their own "Abmelden" for it) and Precedence: bulk (sorted as a newsletter)."""
    import email.utils
    import uuid
    from email.headerregistry import Address
    from email.message import EmailMessage
    images = images or {}
    cids = {key: f"{key}@limail" for key in images}
    html, text = render(doc, replace_bilder(ctx, {k: f"cid:{v}" for k, v in cids.items()}))
    msg = EmailMessage()
    msg["From"] = str(Address(sender_name, addr_spec=sender_address)) if sender_name else sender_address
    msg["To"] = to or sender_address
    if bcc:
        msg["Bcc"] = ", ".join(bcc)
    msg["Subject"] = doc.betreff or doc.titel
    msg["Date"] = email.utils.formatdate(localtime=True)
    # A random UUID like every other mail (make_msgid() would tell the time and the process number).
    msg["Message-ID"] = f"<{str(uuid.uuid4()).upper()}@{sender_address.rpartition('@')[2] or 'limail.invalid'}>"
    if ctx.abmelden:
        msg["List-Unsubscribe"] = f"<{ctx.abmelden}>"
    msg["Precedence"] = "bulk"
    msg["User-Agent"] = "LiMail"
    msg.set_content(text)
    msg.add_alternative(html, subtype="html")
    html_part = msg.get_payload()[1]
    for key, (kind, data) in images.items():
        main, _sep, sub = kind.partition("/")
        html_part.add_related(data, maintype=main, subtype=sub or "octet-stream", cid=f"<{cids[key]}>")
    return msg


def replace_bilder(ctx, bilder):
    from dataclasses import replace
    return replace(ctx, bilder=bilder)


def scale_image(data, max_width=1200):
    """Big photos made mail-sized (JPEG, at most 1200 px wide) – a newsletter should not weigh 20 MB."""
    try:
        import gi
        gi.require_version("GdkPixbuf", "2.0")
        from gi.repository import GdkPixbuf, GLib
        loader = GdkPixbuf.PixbufLoader()
        loader.write(data)
        loader.close()
        pix = loader.get_pixbuf()
        if pix.get_width() > max_width:
            pix = pix.scale_simple(max_width, int(pix.get_height() * max_width / pix.get_width()), GdkPixbuf.InterpType.BILINEAR)
        elif len(data) < 400_000:
            return data, None
        ok, out = pix.save_to_bufferv("jpeg", ["quality"], ["85"])
        return bytes(out), "image/jpeg"
    except Exception:
        return data, None


def unsubscribe_everywhere(store, address):
    """Takes the address off every group (kept as "abgemeldet", so it is not added again by accident). Returns the groups."""
    changed = []
    for text in store.groups():
        g = Group.from_json(text)
        hit = False
        for m in g.mitglieder:
            if m.adresse.lower() == address.lower() and not m.abgemeldet:
                m.abgemeldet = hit = True
        if hit:
            store.save_group(g.id, g.to_json())
            changed.append(g.name)
    return changed
