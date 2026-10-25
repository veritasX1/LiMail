"""Cards 3360de7f and fcca25da: an HTML mail made safe to show – before it ever reaches WebKit. Twin of SafeHtml.kt,
built on Python's own HTML parser (no extra package).

- Nothing runs: scripts, frames, plug-ins, forms, on… handlers and javascript: links are gone.
- Nothing phones home: tracking pixels (1 × 1, hidden, known tracker hosts) are removed for good; other remote
  images and CSS backgrounds are held back until the user clicks "Laden" (Apple: "Mail-Aktivitäten schützen",
  here without a proxy server – they simply are not loaded).
- Links lose their tracking parameters (utm_*, fbclid, gclid, mc_eid …).
- A Content-Security-Policy repeats all that, in case anything slipped through.
"""

import base64
import html as htmllib
import re
import urllib.parse
from dataclasses import dataclass
from html.parser import HTMLParser


_HTTP_URL = re.compile(r"""url\(\s*(['"]?)(http://[^'")\s]+)""", re.I)


@dataclass
class Prepared:
    html: str
    blocked: int        # remote images/backgrounds held back – the banner shows only when > 0
    trackers: int       # tracking pixels removed (never loaded, not even after "Laden")
    cleaned_links: int
    own_colors: bool    # the mail sets its own colours: in dark mode it is shown as designed (on white)
    # Images that came as http://, asked for over https:// instead (Olaf 07.10.) – never plain text over the net. A view that
    # cannot load one of these says „nicht geladen: unverschlüsselte Verbindung“.
    upgraded: frozenset = frozenset()


# Dropped with everything inside them.
DROP_WITH_CONTENT = {"script", "noscript", "iframe", "frame", "frameset", "object", "applet", "template", "portal", "select",
                     "textarea", "button", "title"}
# Dropped, but their content (text) stays.
DROP_TAG = {"form", "embed", "input", "base", "meta", "link"}
VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr"}

TRACKER_HOSTS = (
    "list-manage.com", "mailchimp.com", "mcusercontent.com/track", "sendgrid.net", "sendgrid.com", "mandrillapp.com", "mailgun.org",
    "mailgun.net", "sparkpostmail.com", "exacttarget.com", "exct.net", "rs6.net", "constantcontact.com", "hubspot.com", "hs-analytics.net",
    "hubspotlinks.com", "mktoresp.com", "mkt.com", "pardot.com", "salesforce.com/track", "klaviyo.com", "klclick.com", "emarsys.net",
    "doubleclick.net", "google-analytics.com", "googletagmanager.com", "facebook.com/tr", "bat.bing.com", "newsletter2go.com",
    "rapidmail.de", "cleverreach.com", "sendinblue.com", "brevo.com", "sib.com", "mjt.lu", "mailjet.com", "awstrack.me", "eloqua.com",
    "omtrdc.net", "2o7.net", "pixel.", "track.", "tracking.", "open.", "/open.", "/track/", "/pixel", "/o.gif", "/beacon",
)

TRACKING_PARAMS = re.compile(r"^(utm_.*|fbclid|gclid|gclsrc|dclid|msclkid|yclid|twclid|igshid|mc_eid|mc_cid|_hsenc|_hsmi|"
                             r"hsctatracking|mkt_tok|oly_anon_id|oly_enc_id|vero_id|vero_conv|wickedid|rb_clickid|s_cid|ef_id|_ke|trk|"
                             r"trkcampaign|sc_cid|ss_source|ss_campaign_id|elqtrackid|elqtrack|cmpid|ncid)$", re.IGNORECASE)

REMOTE = re.compile(r"^(https?:)?//", re.IGNORECASE)
CSS_URL = re.compile(r"""url\(\s*(['"]?)\s*((?:https?:)?//[^)'"]*)\1\s*\)""", re.IGNORECASE)
URL_ATTRS = {"href", "src", "action", "formaction", "background", "poster", "srcset", "xlink:href", "data"}
_COLOUR = re.compile(r"(?i)(^|[;{\s])(background(-color)?|color)\s*:")


def clean_link(href):
    """The same link without tracking parameters; anything that isn't a plain web link stays as it is."""
    question = href.find("?")
    if question < 0 or not href.lower().startswith(("http://", "https://")):
        return href
    hash_at = href.find("#", question)
    if hash_at < 0:
        hash_at = len(href)
    kept = [p for p in href[question + 1:hash_at].split("&")
            if p and not TRACKING_PARAMS.match(urllib.parse.unquote(p.split("=", 1)[0]))]
    return href[:question] + ("?" + "&".join(kept) if kept else "") + href[hash_at:]


def _size(attrs, name):
    value = (attrs.get(name) or "").strip().removesuffix("px")
    if value.isdigit():
        return int(value)
    m = re.search(rf"(?i){name}\s*:\s*(\d+)px", attrs.get("style") or "")
    return int(m.group(1)) if m else None


def is_tracker(attrs, src):
    w, h = _size(attrs, "width"), _size(attrs, "height")
    if w is not None and h is not None and w <= 2 and h <= 2:
        return True
    remote = bool(REMOTE.search(src))
    style = (attrs.get("style") or "").lower().replace(" ", "")
    if remote and ("display:none" in style or "visibility:hidden" in style or re.search(r"opacity:0(\.0*)?(;|$)", style) or
                   ("width:0" in style and "height:0" in style)):
        return True
    lower = src.lower()
    return remote and any(t in lower for t in TRACKER_HOSTS)


class _Cleaner(HTMLParser):
    def __init__(self, load_remote, cid):
        super().__init__(convert_charrefs=False)
        self.load_remote, self.cid = load_remote, cid
        self.out = []
        self.skip = 0          # inside a dropped element
        self.skip_tag = None
        self.in_style = False
        self.blocked = self.trackers = self.cleaned = 0
        self.own_colors = False
        self.upgraded = set()
        self.failed = frozenset()

    def _secure(self, url):
        if url.lower().startswith("http://"):
            url = "https://" + url[7:]
            self.upgraded.add(url)
        return url

    def _secure_css(self, css):
        return _HTTP_URL.sub(lambda m: "url(" + m.group(1) + self._secure(m.group(2)), css)

    # ----- tags -----

    def handle_starttag(self, tag, attrs):
        self._start(tag, attrs, closed=False)

    def handle_startendtag(self, tag, attrs):
        self._start(tag, attrs, closed=True)

    def _start(self, tag, attrs, closed):
        if self.skip:
            if tag == self.skip_tag and not closed and tag not in VOID:
                self.skip += 1
            return
        if tag in DROP_WITH_CONTENT or (tag in ("video", "audio", "picture") and not self.load_remote):
            if tag in ("video", "audio", "picture"):
                self.blocked += 1
            if not closed and tag not in VOID:
                self.skip, self.skip_tag = 1, tag
            return
        if tag in DROP_TAG or (tag == "source" and not self.load_remote):
            if tag == "source":
                self.blocked += 1
            return
        if tag == "svg":
            # SVG can carry scripts and links of its own – not worth the risk in a mail.
            if not closed:
                self.skip, self.skip_tag = 1, tag
            return
        kept = {}
        for key, value in attrs:
            key = key.lower()
            value = value or ""
            if key.startswith("on"):
                continue
            if key in URL_ATTRS:
                v = re.sub(r"\s", "", value).lower()
                if v.startswith(("javascript:", "vbscript:")) or (v.startswith("data:") and not v.startswith("data:image/")):
                    continue
            kept[key] = value
        if "bgcolor" in kept or "color" in kept or (kept.get("style") and _COLOUR.search(kept["style"])):
            self.own_colors = True
        if tag == "img":
            src = kept.get("src", "").strip()
            if is_tracker(kept, src):
                self.trackers += 1
                return
            kept.pop("srcset", None)
            if src.lower().startswith("cid:"):
                found = self.cid(src[4:]) if self.cid else None
                if found:
                    kind, data = found
                    kept["src"] = f"data:{kind};base64," + base64.b64encode(data or b"").decode()
                else:
                    kept.pop("src", None)
            elif REMOTE.search(src) and not self.load_remote:
                kept["data-limail-src"] = src
                kept.pop("src", None)
                self.blocked += 1
            elif self.load_remote and src:
                kept["src"] = self._secure(src)
                if kept["src"] in self.failed:
                    kept.pop("src")
        if "background" in kept and REMOTE.search(kept["background"]) and not self.load_remote:
            kept.pop("background")
            self.blocked += 1
        elif "background" in kept and self.load_remote:
            kept["background"] = self._secure(kept["background"].strip())
        if "style" in kept and self.load_remote:
            kept["style"] = self._secure_css(kept["style"])
        if "style" in kept and not self.load_remote and CSS_URL.search(kept["style"]):
            kept["style"] = self._no_remote_css(kept["style"])
        if tag == "a" and "href" in kept:
            clean = clean_link(kept["href"])
            if clean != kept["href"]:
                kept["href"] = clean
                self.cleaned += 1
        if tag == "style":
            self.in_style = True
        text = "".join(f' {k}="{htmllib.escape(v, quote=True)}"' for k, v in kept.items())
        self.out.append(f"<{tag}{text}{' /' if closed else ''}>")

    def handle_endtag(self, tag):
        if self.skip:
            if tag == self.skip_tag:
                self.skip -= 1
            return
        if tag in DROP_TAG or tag in VOID:
            return
        if tag == "style":
            self.in_style = False
        self.out.append(f"</{tag}>")

    # ----- content -----

    def _no_remote_css(self, css):
        def repl(_m):
            self.blocked += 1
            return "none"
        return CSS_URL.sub(repl, css)

    def handle_data(self, data):
        if self.skip:
            return
        if self.in_style:
            # @import pulls in remote style sheets – those can track too.
            css = re.sub(r"(?i)@import[^;]*;", "", data)
            css = self._no_remote_css(css) if not self.load_remote else self._secure_css(css)
            if _COLOUR.search(css):
                self.own_colors = True
            self.out.append(css.replace("</", "<\\/"))
        else:
            self.out.append(htmllib.escape(data, quote=False))

    def handle_entityref(self, name):
        if not self.skip:
            self.out.append(f"&{name};")

    def handle_charref(self, name):
        if not self.skip:
            self.out.append(f"&#{name};")

    def handle_comment(self, data):
        pass   # conditional comments of Outlook newsletters may hide markup – leave them out

    def handle_decl(self, decl):
        pass

    def unknown_decl(self, data):
        pass


def prepare(html, load_remote=False, dark=False, cid=None, failed=frozenset()):
    """cid: function(content_id) → (mime type, bytes) for inline images that travel inside the mail. failed: pictures that
    did not come over https – left out, so no broken-picture sign stands there (Michelle 07.10.)."""
    cleaner = _Cleaner(load_remote, cid)
    cleaner.failed = failed
    cleaner.feed(html)
    cleaner.close()
    body = "".join(cleaner.out)
    recolour = dark and not cleaner.own_colors
    images = "data: https:" if load_remote else "data:"   # never http: – see Prepared.upgraded
    csp = f"default-src 'none'; img-src {images}; style-src 'unsafe-inline'; font-src data:; media-src 'none'; form-action 'none'"
    base = ("html{-webkit-text-size-adjust:100%}body{margin:0;padding:12px 20px 20px;font-family:Inter,'Ubuntu Sans',sans-serif;"
            "font-size:14px;line-height:1.45;overflow-wrap:anywhere}img{max-width:100%;height:auto}pre{white-space:pre-wrap}"
            "img:not([src]){display:none}blockquote{margin:0 0 0 8px;padding-left:10px;border-left:2px solid #8e8e93}"
            "blockquote.q{border-left-color:#007aff;color:#007aff}")
    colours = "body{color:#f5f5f7;background:#1e1e1e}a{color:#0a84ff}" if recolour else "body{background:#fff;color:#1d1d1f}a{color:#007aff}"
    # Ours first: the mail's own styles come later and win, so newsletters look as designed.
    head = (f'<!DOCTYPE html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="{csp}">'
            f'<style>{base}{colours}</style>')
    return Prepared(head + body, cleaner.blocked, cleaner.trackers, cleaner.cleaned, cleaner.own_colors, frozenset(cleaner.upgraded))


def plain_to_html(text, dark=False):
    """A plain-text mail in the same view: quotes as Apple's blue bar, links clickable, nothing else."""
    lines, level = [], 0
    for line in (text or "").replace("\r\n", "\n").split("\n"):
        m = re.match(r"^((?:>\s?)+)", line)
        depth = m.group(1).count(">") if m else 0
        content = line[m.end():] if m else line
        while level < depth:
            lines.append('<blockquote class="q">')
            level += 1
        while level > depth:
            lines.append("</blockquote>")
            level -= 1
        escaped = htmllib.escape(content)
        escaped = re.sub(r"(https?://[^\s<>\"]+)", lambda mm: f'<a href="{htmllib.escape(clean_link(htmllib.unescape(mm.group(1))))}">'
                         f'{mm.group(1)}</a>', escaped)
        lines.append(escaped + "<br>")
    lines.extend("</blockquote>" for _ in range(level))
    return prepare("<div>" + "".join(lines) + "</div>", load_remote=False, dark=dark)
