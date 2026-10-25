"""A sign-in service in the role of Google/Microsoft for the tests (card a6a0b680): /auth answers like a browser after a
successful sign-in (redirect with code and state), /token checks PKCE and hands out tokens the fake mail server accepts.
Only on 127.0.0.1, invented users only."""

import base64
import hashlib
import json
import secrets
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class _Handler(BaseHTTPRequestHandler):
    def log_message(self, *_a):
        pass

    def _json(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
        p = self.server.provider
        if url.path != "/auth" or q.get("client_id") != p.client_id or q.get("code_challenge_method") != "S256":
            self._json(400, {"error": "invalid_request"})
            return
        p.requests.append(q)
        code = secrets.token_urlsafe(16)
        p.codes[code] = (q["code_challenge"], q["redirect_uri"], p.next_user or q.get("login_hint"))
        state = "falsch" if p.wrong_state else q["state"]
        target = q["redirect_uri"] + "?" + urllib.parse.urlencode({"code": code, "state": state} if not p.deny else
                                                                   {"error": "access_denied", "state": state})
        self.send_response(302)
        self.send_header("Location", target)
        self.end_headers()

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        f = {k: v[0] for k, v in urllib.parse.parse_qs(self.rfile.read(length).decode()).items()}
        p = self.server.provider
        if self.path != "/token" or f.get("client_id") != p.client_id:
            self._json(400, {"error": "invalid_client"})
            return
        if f.get("grant_type") == "authorization_code":
            entry = p.codes.pop(f.get("code"), None)
            if entry is None:
                self._json(400, {"error": "invalid_grant"})
                return
            challenge, redirect, user = entry
            proof = base64.urlsafe_b64encode(hashlib.sha256(f.get("code_verifier", "").encode()).digest()).decode().rstrip("=")
            if proof != challenge or f.get("redirect_uri") != redirect:
                self._json(400, {"error": "invalid_grant"})
                return
            refresh = secrets.token_urlsafe(24)
            p.refresh[refresh] = user
            self._json(200, p.issue(user, refresh))
        elif f.get("grant_type") == "refresh_token":
            user = p.refresh.get(f.get("refresh_token"))
            if user is None:
                self._json(400, {"error": "invalid_grant"})
                return
            new_refresh = None
            if p.rotate:
                p.refresh.pop(f["refresh_token"])
                new_refresh = secrets.token_urlsafe(24)
                p.refresh[new_refresh] = user
            p.refreshes += 1
            self._json(200, p.issue(user, new_refresh))
        else:
            self._json(400, {"error": "unsupported_grant_type"})


class FakeOAuth:
    def __init__(self, world, client_id="limail-test"):
        self.world, self.client_id = world, client_id
        self.codes, self.refresh, self.requests = {}, {}, []
        self.next_user = None
        self.wrong_state = self.deny = self.rotate = False
        self.expires_in = 3600
        self.refreshes = 0
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        self.server.provider = self
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"

    def issue(self, user, refresh):
        access = secrets.token_urlsafe(24)
        self.world.tokens[access] = self.world.accounts[user.lower()].user
        body = {"access_token": access, "token_type": "Bearer", "expires_in": self.expires_in}
        if refresh:
            body["refresh_token"] = refresh
        return body

    def config(self):
        return {"name": "Testanbieter", "auth": self.base + "/auth", "token": self.base + "/token", "scopes": ["mail"], "extra": {},
                "domains": set(), "mx": ()}

    def client(self):
        return {"client_id": self.client_id}

    def __enter__(self):
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return self

    def __exit__(self, *_exc):
        self.server.shutdown()
        self.server.server_close()
