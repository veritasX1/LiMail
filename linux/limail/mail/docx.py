"""Word (DOCX) for the Anhang-Vorschau (card 48c46926): a small reader of our own, without network and without any
library – the file is a ZIP with word/document.xml. Paragraphs, headings, bold/italic/underline, lists, tables and the
pictures inside become plain, escaped HTML that the closed-off mail view shows. Macros (vbaProject.bin, .docm) are never
read. Not shown (said in the note on top): exact page layout, headers and footers, text boxes, formulas, comments.
Twin of Docx.kt."""

import base64
import html
import re
import zipfile
from io import BytesIO

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
R = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}"
A = "{http://schemas.openxmlformats.org/drawingml/2006/main}"
REL = "{http://schemas.openxmlformats.org/package/2006/relationships}"

MAX_XML = 20 * 1024 * 1024          # document.xml – a ZIP bomb stops here
MAX_PICTURES = 30 * 1024 * 1024     # all pictures together
PICTURE_TYPES = {"png": "image/png", "jpg": "image/jpeg", "jpeg": "image/jpeg", "gif": "image/gif", "bmp": "image/bmp", "webp": "image/webp"}


class NotReadable(Exception):
    """Not a Word file we can show (broken, encrypted, too big): the preview offers another app instead."""


def _read(z, name, limit):
    info = z.getinfo(name)
    if info.file_size > limit:
        raise NotReadable("zu groß")
    with z.open(info) as f:
        data = f.read(limit + 1)
    if len(data) > limit:
        raise NotReadable("zu groß")
    return data


def _xml(data):
    """XML without a DOCTYPE only: no entities, so no „billion laughs“ and nothing fetched from outside."""
    if b"<!DOCTYPE" in data[:4096].upper() or b"<!ENTITY" in data.upper():
        raise NotReadable("DOCTYPE")
    from xml.etree import ElementTree
    try:
        return ElementTree.fromstring(data)
    except ElementTree.ParseError as error:
        raise NotReadable(str(error)) from error


def to_html(data):
    """The DOCX bytes as HTML (body only). NotReadable when it is not a readable Word file."""
    try:
        z = zipfile.ZipFile(BytesIO(data))
    except zipfile.BadZipFile as error:
        raise NotReadable("kein ZIP") from error
    names = set(z.namelist())
    if "word/document.xml" not in names:
        raise NotReadable("kein Word-Dokument")
    root = _xml(_read(z, "word/document.xml", MAX_XML))
    links, budget = {}, [MAX_PICTURES]
    if "word/_rels/document.xml.rels" in names:
        for rel in _xml(_read(z, "word/_rels/document.xml.rels", 1024 * 1024)).iter(REL + "Relationship"):
            links[rel.get("Id")] = (rel.get("Target") or "", rel.get("TargetMode") or "")
    numbered = _numbered_lists(z, names)
    body = root.find(W + "body")
    if body is None:
        raise NotReadable("leer")
    out = []
    _blocks(body, z, names, links, numbered, budget, out)
    return "\n".join(out)


def _numbered_lists(z, names):
    """numId → whether its first level counts (1. 2. 3.) instead of bullets."""
    found = {}
    if "word/numbering.xml" not in names:
        return found
    try:
        root = _xml(_read(z, "word/numbering.xml", 2 * 1024 * 1024))
    except NotReadable:
        return found
    abstract = {}
    for a in root.iter(W + "abstractNum"):
        level = a.find(W + "lvl")
        fmt = level.find(W + "numFmt") if level is not None else None
        abstract[a.get(W + "abstractNumId")] = fmt is not None and fmt.get(W + "val") not in ("bullet", "none")
    for n in root.iter(W + "num"):
        ref = n.find(W + "abstractNumId")
        if ref is not None:
            found[n.get(W + "numId")] = abstract.get(ref.get(W + "val"), False)
    return found


def _blocks(parent, z, names, links, numbered, budget, out):
    open_list = None   # "ul" / "ol" while list paragraphs follow each other
    for child in parent:
        tag = child.tag
        if tag == W + "p":
            ppr = child.find(W + "pPr")
            style = ""
            num = None
            if ppr is not None:
                s = ppr.find(W + "pStyle")
                style = (s.get(W + "val") or "").lower() if s is not None else ""
                n = ppr.find(W + "numPr")
                if n is not None:
                    num_id = n.find(W + "numId")
                    num = num_id.get(W + "val") if num_id is not None else "0"
            inner = _runs(child, z, names, links, budget)
            if num is not None and num != "0":
                kind = "ol" if numbered.get(num) else "ul"
                if open_list != kind:
                    if open_list:
                        out.append(f"</{open_list}>")
                    out.append(f"<{kind}>")
                    open_list = kind
                out.append(f"<li>{inner}</li>")
                continue
            if open_list:
                out.append(f"</{open_list}>")
                open_list = None
            heading = re.match(r"(?:heading|berschrift|titre)\s*(\d)", style)
            if style in ("title", "titel"):
                out.append(f"<h1>{inner}</h1>")
            elif heading:
                level = min(max(int(heading.group(1)), 1), 6)
                out.append(f"<h{level}>{inner}</h{level}>")
            else:
                out.append(f"<p>{inner or '&nbsp;'}</p>")
        elif tag == W + "tbl":
            if open_list:
                out.append(f"</{open_list}>")
                open_list = None
            out.append("<table>")
            for row in child.iter(W + "tr"):
                out.append("<tr>")
                for cell in row.findall(W + "tc"):
                    cell_out = []
                    _blocks(cell, z, names, links, numbered, budget, cell_out)
                    out.append("<td>" + "".join(cell_out) + "</td>")
                out.append("</tr>")
            out.append("</table>")
        elif tag == W + "sdt":   # content controls: their content
            content = child.find(W + "sdtContent")
            if content is not None:
                _blocks(content, z, names, links, numbered, budget, out)
    if open_list:
        out.append(f"</{open_list}>")


def _runs(paragraph, z, names, links, budget):
    parts = []
    for node in paragraph.iter():
        if node.tag == W + "r":
            rpr = node.find(W + "rPr")
            text = []
            for item in node:
                if item.tag == W + "t":
                    text.append(html.escape(item.text or ""))
                elif item.tag == W + "tab":
                    text.append("&emsp;")
                elif item.tag in (W + "br", W + "cr"):
                    text.append("<br>")
                elif item.tag == W + "drawing":
                    text.append(_picture(item, z, names, links, budget))
            piece = "".join(text)
            if piece and rpr is not None:
                if _on(rpr.find(W + "b")):
                    piece = f"<b>{piece}</b>"
                if _on(rpr.find(W + "i")):
                    piece = f"<i>{piece}</i>"
                u = rpr.find(W + "u")
                if u is not None and u.get(W + "val") != "none":
                    piece = f"<u>{piece}</u>"
                if _on(rpr.find(W + "strike")):
                    piece = f"<s>{piece}</s>"
            parts.append(piece)
    return "".join(parts)


def _on(element):
    return element is not None and element.get(W + "val") not in ("0", "false", "off")


def _picture(drawing, z, names, links, budget):
    blip = next(drawing.iter(A + "blip"), None)
    if blip is None:
        return ""
    target, mode = links.get(blip.get(R + "embed"), ("", ""))
    if not target or mode.lower() == "external":   # never anything from the network
        return ""
    name = "word/" + target.lstrip("/") if not target.startswith("word/") else target
    name = re.sub(r"[^/]+/\.\./", "", name)
    kind = PICTURE_TYPES.get(name.rsplit(".", 1)[-1].lower())
    if kind is None or name not in names:
        return ""
    try:
        data = _read(z, name, budget[0])
    except NotReadable:
        return ""
    budget[0] -= len(data)
    return f'<img src="data:{kind};base64,{base64.b64encode(data).decode()}" alt="">'


def page(body_html, note):
    """A whole page for the closed-off view: calm typography, the note on top."""
    return ("<!doctype html><html><head><meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" "
            "content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\"><style>"
            "body{font-family:Inter,'Ubuntu Sans',sans-serif;font-size:15px;line-height:1.5;margin:0;padding:20px 28px;color:#1d1d1f;"
            "background:#fff}img{max-width:100%;height:auto}table{border-collapse:collapse;margin:8px 0}td{border:1px solid #d2d2d7;"
            "padding:4px 8px;vertical-align:top}td p{margin:0}.note{font-size:12px;color:#86868b;margin-bottom:16px}"
            "@media (prefers-color-scheme: dark){body{color:#f5f5f7;background:#1c1c1e}td{border-color:#48484a}}"
            f"</style></head><body><div class=\"note\">{html.escape(note)}</div>{body_html}</body></html>")
