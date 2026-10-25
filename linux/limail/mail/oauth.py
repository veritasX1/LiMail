"""Anmelden mit Google-/Microsoft-Konto (card a6a0b680, decision 7971b044): OAuth 2.0 for native apps (RFC 8252) – the
sign-in happens in the user's own browser, never inside LiMail; the answer comes back to 127.0.0.1 (loopback) and is
bound to this one attempt by PKCE (RFC 7636) and a random state. IMAP and SMTP then sign in with XOAUTH2.

LiMail keeps only the refresh token (in the GNOME keyring, like a password) and holds access tokens in memory. The app
registrations (client IDs) are LiMail's own – see oauth_clients.json; without them this stays switched off and the
setup sheet suggests an app password, as before. Twin of OAuth.kt."""

import base64
import hashlib
import json
import secrets
import threading
import time
import urllib.parse
import urllib.request
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

GOOGLE, MICROSOFT = "google", "microsoft"

PROVIDERS = {
    GOOGLE: {
        "name": "Google",
        "auth": "https://accounts.google.com/o/oauth2/v2/auth",
        "token": "https://oauth2.googleapis.com/token",
        "scopes": ["https://mail.google.com/"],
        "extra": {"access_type": "offline", "prompt": "consent"},
        "domains": {"gmail.com", "googlemail.com"},
        "mx": (".google.com", ".googlemail.com"),
    },
    MICROSOFT: {
        "name": "Microsoft",
        "auth": "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        "token": "https://login.microsoftonline.com/common/oauth2/v2.0/token",
        "scopes": ["https://outlook.office.com/IMAP.AccessAsUser.All", "https://outlook.office.com/SMTP.Send", "offline_access"],
        "extra": {"prompt": "select_account"},
        "domains": {"outlook.com", "outlook.de", "hotmail.com", "hotmail.de", "live.com", "live.de", "msn.com"},
        "mx": (".protection.outlook.com",),
    },
}

CLIENTS_FILE = Path(__file__).resolve().parents[1] / "oauth_clients.json"


class OAuthError(Exception):
    """In words for the user."""


def clients():
    try:
        return json.loads(CLIENTS_FILE.read_text())
    except (OSError, ValueError):
        return {}


def client(provider):
    """{"client_id": …, "client_secret": … (Google's "installed app" secret is not secret by design)} or None."""
    entry = clients().get(provider) or {}
    return entry if entry.get("client_id") else None


def available(provider):
    return provider in PROVIDERS and client(provider) is not None


def provider_for(email, mx_hosts=()):
    """Which sign-in an address can use: by its domain, else by its MX (Google Workspace, Microsoft 365)."""
    domain = email.rpartition("@")[2].lower()
    for key, p in PROVIDERS.items():
        if domain in p["domains"]:
            return key
    for host in mx_hosts:
        for key, p in PROVIDERS.items():
            if any(host.lower().rstrip(".").endswith(m) for m in p["mx"]):
                return key
    return None


def xoauth2(user, access_token):
    """The SASL XOAUTH2 string (not yet base64)."""
    return f"user={user}\x01auth=Bearer {access_token}\x01\x01"


@dataclass
class Tokens:
    access: str
    refresh: str | None
    expires_at: float


def _post(url, fields, timeout=20):
    data = urllib.parse.urlencode(fields).encode()
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/x-www-form-urlencoded",
                                                              "Accept": "application/json", "User-Agent": "LiMail"})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        try:
            body = json.loads(error.read().decode())
        except ValueError:
            body = {}
        if body.get("error") == "invalid_grant":
            raise OAuthError("Die Anmeldung ist abgelaufen oder wurde widerrufen. Bitte melde dich erneut an.") from error
        raise OAuthError(f"Der Anbieter hat die Anmeldung abgelehnt ({body.get('error') or error.code}).") from error
    except OSError as error:
        raise OAuthError("Keine Verbindung zum Anbieter.") from error


class _Catcher(BaseHTTPRequestHandler):
    def do_GET(self):
        query = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        self.server.answer = {k: v[0] for k, v in query.items()}
        page = ("<!doctype html><meta charset=utf-8><title>LiMail</title><body style='font:16px sans-serif;margin:3em'>"
                "<h2>LiMail</h2><p>" + ("Angemeldet. Du kannst dieses Fenster schließen." if "code" in query else
                                       "Die Anmeldung wurde abgebrochen. Du kannst dieses Fenster schließen.") + "</p>").encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(page)))
        self.end_headers()
        self.wfile.write(page)
        self.server.done.set()

    def log_message(self, *_args):
        pass


class Flow:
    """One sign-in: start() gives the browser address, wait() the tokens. config: PROVIDERS entry (tests pass their own)."""

    def __init__(self, provider, login_hint="", config=None, client_config=None):
        self.provider = provider
        self.config = config or PROVIDERS[provider]
        self.client = client_config or client(provider)
        if not self.client:
            raise OAuthError(f"Die Anmeldung mit {self.config['name']} ist in dieser LiMail noch nicht eingerichtet.")
        self.login_hint = login_hint
        self.verifier = secrets.token_urlsafe(64)
        self.state = secrets.token_urlsafe(24)
        self.server = HTTPServer(("127.0.0.1", 0), _Catcher)
        self.server.answer, self.server.done = None, threading.Event()
        self.redirect = f"http://127.0.0.1:{self.server.server_address[1]}/"
        threading.Thread(target=self._serve, daemon=True).start()

    def _serve(self):
        while not self.server.done.is_set():
            self.server.timeout = 0.5
            self.server.handle_request()

    def url(self):
        challenge = base64.urlsafe_b64encode(hashlib.sha256(self.verifier.encode()).digest()).decode().rstrip("=")
        params = {"client_id": self.client["client_id"], "redirect_uri": self.redirect, "response_type": "code",
                  "scope": " ".join(self.config["scopes"]), "state": self.state, "code_challenge": challenge,
                  "code_challenge_method": "S256", **self.config.get("extra", {})}
        if self.login_hint:
            params["login_hint"] = self.login_hint
        return self.config["auth"] + "?" + urllib.parse.urlencode(params)

    def wait(self, timeout=600, cancelled=lambda: False):
        end = time.time() + timeout
        while not self.server.done.wait(0.3):
            if cancelled() or time.time() > end:
                self.close()
                raise OAuthError("Die Anmeldung wurde nicht abgeschlossen.")
        answer = self.server.answer or {}
        self.close()
        if answer.get("state") != self.state:
            raise OAuthError("Die Antwort passt nicht zu dieser Anmeldung – sie wurde verworfen.")
        if "code" not in answer:
            raise OAuthError("Die Anmeldung wurde abgebrochen." if answer.get("error") in ("access_denied", None)
                             else f"Der Anbieter meldet: {answer.get('error')}")
        fields = {"grant_type": "authorization_code", "code": answer["code"], "redirect_uri": self.redirect,
                  "client_id": self.client["client_id"], "code_verifier": self.verifier}
        if self.client.get("client_secret"):
            fields["client_secret"] = self.client["client_secret"]
        body = _post(self.config["token"], fields)
        if "access_token" not in body:
            raise OAuthError("Der Anbieter hat keinen Zugang ausgestellt.")
        return Tokens(body["access_token"], body.get("refresh_token"), time.time() + float(body.get("expires_in", 3600)))

    def close(self):
        self.server.done.set()
        try:
            self.server.server_close()
        except OSError:
            pass


class Session:
    """Access tokens for one account, renewed from the refresh token shortly before they run out."""

    def __init__(self, provider, refresh_token, config=None, client_config=None, on_new_refresh=None):
        self.provider = provider
        self.config = config or PROVIDERS[provider]
        self.client = client_config or client(provider)
        self.refresh_token = refresh_token
        self.on_new_refresh = on_new_refresh or (lambda _t: None)
        self._access, self._until = None, 0.0
        self._lock = threading.Lock()

    def access_token(self):
        with self._lock:
            if self._access and time.time() < self._until - 60:
                return self._access
            if not self.client:
                raise OAuthError(f"Die Anmeldung mit {self.config['name']} ist in dieser LiMail nicht eingerichtet.")
            fields = {"grant_type": "refresh_token", "refresh_token": self.refresh_token, "client_id": self.client["client_id"],
                      "scope": " ".join(self.config["scopes"])}
            if self.client.get("client_secret"):
                fields["client_secret"] = self.client["client_secret"]
            body = _post(self.config["token"], fields)
            self._access = body["access_token"]
            self._until = time.time() + float(body.get("expires_in", 3600))
            if body.get("refresh_token") and body["refresh_token"] != self.refresh_token:
                # Microsoft hands out a new refresh token now and then: keep it, the old one stops working.
                self.refresh_token = body["refresh_token"]
                self.on_new_refresh(self.refresh_token)
            return self._access
