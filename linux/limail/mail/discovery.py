"""Finds the mail servers for an address, like Apple's "Add Account" (card 12148c83). Twin of Discovery.kt/Providers.kt.

Privacy first: the well-known providers are built in, so nobody learns which provider the user has.
After that LiMail asks only the user's own domain (its autoconfig file, its DNS) – never a directory
service such as Mozilla's ISPDB. Each step is a function so tests run without a network.
"""

import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass, replace

SSL = "SSL"            # TLS from the first byte (993, 465)
STARTTLS = "STARTTLS"  # upgraded (143, 587) – required, never optional
PLAIN = "PLAIN"        # unprotected – only for tests; never offered or discovered


@dataclass(frozen=True)
class Server:
    host: str
    port: int
    security: str
    username: str
    # SHA-256 of the one certificate the user chose to trust (see trust.py); None = the system's authorities.
    pin: str | None = None

    def encode(self):
        return f"{self.host}|{self.port}|{self.security}|{self.pin or ''}|{self.username}"

    @staticmethod
    def decode(text):
        host, port, security, pin, user = text.split("|", 4)
        return Server(host, int(port), security, user, pin or None)

    def with_pin(self, pin):
        return replace(self, pin=pin)


BUILT_IN, MX, AUTOCONFIG, SRV, GUESS = "BUILT_IN", "MX", "AUTOCONFIG", "SRV", "GUESS"


@dataclass(frozen=True)
class ServerSettings:
    imap: Server
    smtp: Server
    source: str
    app_password: bool = False   # the provider wants an app password (two-factor accounts) – the sheet says so
    oauth_only: bool = False     # only the provider's own sign-in works (OAuth, phase E) – said honestly


@dataclass(frozen=True)
class Provider:
    name: str
    domains: frozenset
    imap: tuple
    smtp: tuple
    smtp_security: str = SSL
    mx: tuple = ()
    app_password: bool = False
    oauth_only: bool = False

    def settings(self, email, source):
        return ServerSettings(Server(self.imap[0], self.imap[1], SSL, email),
                              Server(self.smtp[0], self.smtp[1], self.smtp_security, email),
                              source, self.app_password, self.oauth_only)


def _p(name, domains, imap, smtp, security=SSL, mx=(), app_password=False, oauth_only=False):
    return Provider(name, frozenset(domains), imap, smtp, security, tuple(mx), app_password, oauth_only)


# Settings from each provider's own help pages; checked 2026-10 (same list as Providers.kt).
PROVIDERS = [
    _p("GMX", ["gmx.de", "gmx.net", "gmx.at", "gmx.ch", "gmx.eu"], ("imap.gmx.net", 993), ("mail.gmx.net", 587), STARTTLS, [".gmx.net"]),
    _p("GMX.com", ["gmx.com", "gmx.us", "gmx.co.uk", "gmx.fr"], ("imap.gmx.com", 993), ("mail.gmx.com", 587), STARTTLS),
    _p("WEB.DE", ["web.de"], ("imap.web.de", 993), ("smtp.web.de", 587), STARTTLS, [".web.de"]),
    _p("Telekom", ["t-online.de", "magenta.de"], ("secureimap.t-online.de", 993), ("securesmtp.t-online.de", 465), mx=[".t-online.de"]),
    _p("Posteo", ["posteo.de", "posteo.net", "posteo.eu", "posteo.at", "posteo.ch", "posteo.org", "posteo.be", "posteo.us",
                  "posteo.uk", "posteo.nl", "posteo.fi", "posteo.es", "posteo.it", "posteo.mx", "posteo.ie", "posteo.dk",
                  "posteo.com.br", "posteo.cl", "posteo.co", "posteo.gl", "posteo.jp", "posteo.af", "posteo.ca"],
       ("posteo.de", 993), ("posteo.de", 587), STARTTLS, [".posteo.de"]),
    _p("mailbox.org", ["mailbox.org"], ("imap.mailbox.org", 993), ("smtp.mailbox.org", 465), mx=[".mailbox.org"]),
    _p("freenet", ["freenet.de"], ("mx.freenet.de", 993), ("mx.freenet.de", 587), STARTTLS, [".freenet.de"]),
    _p("IONOS", ["online.de", "onlinehome.de", "ionos.de"], ("imap.ionos.de", 993), ("smtp.ionos.de", 465),
       mx=[".kundenserver.de", ".ionos.de", ".ionos.com"]),
    _p("Gmail", ["gmail.com", "googlemail.com"], ("imap.gmail.com", 993), ("smtp.gmail.com", 465),
       mx=[".google.com", ".googlemail.com"], app_password=True),
    _p("iCloud", ["icloud.com", "me.com", "mac.com"], ("imap.mail.me.com", 993), ("smtp.mail.me.com", 587), STARTTLS,
       [".icloud.com"], app_password=True),
    _p("Yahoo", ["yahoo.com", "yahoo.de", "yahoo.fr", "yahoo.co.uk", "ymail.com"], ("imap.mail.yahoo.com", 993),
       ("smtp.mail.yahoo.com", 465), mx=[".yahoodns.net"], app_password=True),
    _p("AOL", ["aol.com", "aol.de"], ("imap.aol.com", 993), ("smtp.aol.com", 465), app_password=True),
    # Microsoft turned off passwords for IMAP on its own addresses: only its sign-in works (phase E).
    _p("Outlook", ["outlook.com", "outlook.de", "hotmail.com", "hotmail.de", "live.com", "live.de", "msn.com"],
       ("outlook.office365.com", 993), ("smtp-mail.outlook.com", 587), STARTTLS, [".protection.outlook.com"], oauth_only=True),
]


def by_imap_host(host):
    """The provider whose IMAP server this is – the default „Beschreibung“ of an account (card 52d5c104)."""
    host = (host or "").lower()
    return next((p.name for p in PROVIDERS if p.imap[0].lower() == host), None)


def by_domain(domain):
    domain = domain.lower()
    return next((p for p in PROVIDERS if domain in p.domains), None)


def by_mx(host):
    return next((p for p in PROVIDERS if any(host.endswith(m) for m in p.mx)), None)


def https_get(url, limit=256 * 1024):
    """No redirects: one could leave https or the domain."""
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    opener = urllib.request.build_opener(NoRedirect)
    try:
        with opener.open(url, timeout=5) as response:
            if response.status != 200:
                return None
            data = response.read(limit + 1)
            return None if len(data) > limit else data.decode("utf-8", "replace")
    except Exception:
        return None


def _records(name, kind):
    import gi
    gi.require_version("Gio", "2.0")
    from gi.repository import Gio
    resolver = Gio.Resolver.get_default()
    try:
        return resolver.lookup_records(name, kind, None)
    except Exception:
        return []


def dns_mx(domain):
    from gi.repository import Gio
    records = [r.unpack() for r in _records(domain, Gio.ResolverRecordType.MX)]
    return [host for _prio, host in sorted(records)]


def dns_srv(name):
    from gi.repository import Gio
    records = [r.unpack() for r in _records(name, Gio.ResolverRecordType.SRV)]  # (priority, weight, port, target)
    return [(target, port) for _prio, _w, port, target in sorted(records, key=lambda r: (r[0], -r[1]))]


def parse_autoconfig(xml, email):
    """Mozilla's autoconfig format (also what providers publish themselves). Plain-text servers are left out."""
    if "<!DOCTYPE" in xml.upper() or "<!ENTITY" in xml.upper():
        return None   # no outside entities or DTDs: the file comes from the network
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return None
    local, domain = email.split("@", 1)[0], email.rsplit("@", 1)[-1]

    def server(tag, kind):
        for element in root.iter(tag):
            if element.get("type") != kind:
                continue
            text = lambda name: (element.findtext(name) or "").strip()
            security = {"SSL": SSL, "STARTTLS": STARTTLS}.get(text("socketType").upper())
            if security is None or not text("port").isdigit():
                continue
            host = text("hostname").replace("%EMAILDOMAIN%", domain)
            user = (text("username").replace("%EMAILADDRESS%", email).replace("%EMAILLOCALPART%", local)
                    .replace("%EMAILDOMAIN%", domain)) or email
            if host:
                return Server(host, int(text("port")), security, user)
        return None

    imap = server("incomingServer", "imap")
    smtp = server("outgoingServer", "smtp")
    return ServerSettings(imap, smtp, AUTOCONFIG) if imap and smtp else None


class Discovery:
    def __init__(self, fetch=https_get, mx=dns_mx, srv=dns_srv):
        self.fetch, self.mx, self.srv = fetch, mx, srv

    def find(self, address):
        email = address.strip()
        domain = email.rpartition("@")[2].lower()
        if "@" not in email or "." not in domain:
            return None
        provider = by_domain(domain)
        if provider:
            return provider.settings(email, BUILT_IN)
        for url in (f"https://autoconfig.{domain}/mail/config-v1.1.xml?emailaddress={urllib.parse.quote(email, safe='@')}",  # „+“, „&“, „#“ encoded (2dd41117)
                    f"https://{domain}/.well-known/autoconfig/mail/config-v1.1.xml"):
            xml = self._safe(self.fetch, url)
            found = parse_autoconfig(xml, email) if xml else None
            if found:
                return found
        # A domain of its own at a known host (Google Workspace, IONOS, mailbox.org …): its MX tells.
        for host in self._safe(self.mx, domain) or []:
            provider = by_mx(host.lower().rstrip("."))
            if provider:
                return provider.settings(email, MX)
        return self._from_srv(domain, email)

    @staticmethod
    def _safe(function, argument):
        try:
            return function(argument)
        except Exception:
            return None

    def guesses(self, address):
        """What the setup sheet tries one by one when nothing above knew the domain."""
        email = address.strip()
        domain = email.rpartition("@")[2].lower()
        return [ServerSettings(Server(i, 993, SSL, email), Server(s, 465, SSL, email), GUESS)
                for i, s in ((f"imap.{domain}", f"smtp.{domain}"), (f"mail.{domain}", f"mail.{domain}"))]

    def _from_srv(self, domain, email):
        def first(service):
            for host, port in self._safe(self.srv, f"{service}._tcp.{domain}") or []:
                if host and host != ".":
                    return host.rstrip("."), port
            return None
        imap = smtp = None
        if (found := first("_imaps")):
            imap = Server(found[0], found[1], SSL, email)
        elif (found := first("_imap")):
            imap = Server(found[0], found[1], STARTTLS, email)
        if (found := first("_submissions")):
            smtp = Server(found[0], found[1], SSL, email)
        elif (found := first("_submission")):
            smtp = Server(found[0], found[1], STARTTLS, email)
        return ServerSettings(imap, smtp, SRV) if imap and smtp else None
