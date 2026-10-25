"""Anmelden mit Google-/Microsoft-Konto (card a6a0b680): the browser sign-in (RFC 8252, PKCE, state), XOAUTH2 for IMAP and
SMTP, refreshing and rotating tokens – against a sign-in service and a mail server inside the test. python3 tests/test_oauth.py"""

import os
import sys
import time
import urllib.request
from pathlib import Path

os.environ["LIMAIL_LANGUAGE"] = "de"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import minitest as pytest  # noqa: E402
from fakeoauth import FakeOAuth  # noqa: E402
from fakeserver import FakeMailServer, mail  # noqa: E402
from limail import backend as backend_module  # noqa: E402
from limail.mail import draft, oauth  # noqa: E402
from limail.mail.client import LoginFailed, MailClient  # noqa: E402
from limail.mail.discovery import PLAIN, Server, ServerSettings  # noqa: E402
from limail.store import MailStore  # noqa: E402
from limail.vault import MemoryVault  # noqa: E402


@pytest.fixture
def world():
    with FakeMailServer() as mailserver:
        mailserver.world.add_user("erika@gmail.test", "kein-passwort-bekannt")
        mailserver.world.add_user("bernd@gmail.test", "x")
        with FakeOAuth(mailserver.world) as provider:
            yield mailserver, provider


def browser(flow):
    """What the user's browser does after a successful sign-in: follow the provider's redirect back to LiMail."""
    try:
        urllib.request.urlopen(flow.url(), timeout=10).read()
    except Exception:
        pass


def test_flow_with_pkce_and_state(world):
    mailserver, provider = world
    flow = oauth.Flow("test", "erika@gmail.test", config=provider.config(), client_config=provider.client())
    assert flow.redirect.startswith("http://127.0.0.1:")
    assert "code_challenge=" in flow.url() and "login_hint=erika%40gmail.test" in flow.url()
    browser(flow)
    tokens = flow.wait(timeout=10)
    assert tokens.access in mailserver.world.tokens and tokens.refresh
    assert provider.requests[0]["redirect_uri"] == flow.redirect and provider.requests[0]["scope"] == "mail"


def test_flow_refuses_foreign_state_and_denial(world):
    _m, provider = world
    provider.wrong_state = True
    flow = oauth.Flow("test", config=provider.config(), client_config=provider.client())
    browser(flow)
    with pytest.raises(oauth.OAuthError):
        flow.wait(timeout=10)
    provider.wrong_state, provider.deny = False, True
    flow = oauth.Flow("test", config=provider.config(), client_config=provider.client())
    browser(flow)
    try:
        flow.wait(timeout=10)
        raise AssertionError("abgelehnte Anmeldung angenommen")
    except oauth.OAuthError as error:
        assert "abgebrochen" in str(error)


def test_not_configured_is_honest():
    """Without LiMail's own registration the sign-in is off – and says so, instead of half working."""
    for provider in (oauth.GOOGLE, oauth.MICROSOFT):
        if not oauth.available(provider):
            with pytest.raises(oauth.OAuthError):
                oauth.Flow(provider)
    assert oauth.provider_for("max@gmail.com") == oauth.GOOGLE
    assert oauth.provider_for("chef@firma.de", ["firma-de.mail.protection.outlook.com."]) == oauth.MICROSOFT
    assert oauth.provider_for("max@posteo.de") is None


def _discovery(mailserver):
    class D:
        def find(self, email):
            return ServerSettings(Server("127.0.0.1", mailserver.imap_port, PLAIN, email), Server("127.0.0.1", mailserver.smtp_port, PLAIN, email),
                                  "BUILT_IN")
    return D()


def test_account_with_oauth_syncs_and_sends(world):
    mailserver, provider = world
    mailserver.world.box("erika@gmail.test").add(mail("Bernd <bernd@gmail.test>", "erika@gmail.test", "Hallo über OAuth", "Gruß"))
    vault = MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    back = backend_module.Backend(store, vault, discovery=_discovery(mailserver))
    back.oauth_configs = {"google": provider.config()}
    back.oauth_clients = {"google": provider.client()}
    flow = oauth.Flow("google", "erika@gmail.test", config=provider.config(), client_config=provider.client())
    browser(flow)
    tokens = flow.wait(timeout=10)
    result = back.add_oauth_account("google", "Erika", "erika@gmail.test", tokens)
    assert isinstance(result, backend_module.Added), result
    assert vault.password(result.account) == tokens.refresh and store.setting(f"oauth_{result.account}") == "google"
    # Password login would fail – LiMail never knew one: the sync works through XOAUTH2.
    assert back.sync() is None
    assert [m.header.subject for m in store.list([(result.account, "INBOX")])] == ["Hallo über OAuth"]
    assert back.send(draft.Draft(result.account, to="bernd@gmail.test", subject="Antwort", text="per XOAUTH2")) is None
    assert any(b"per XOAUTH2" in m.raw for m in mailserver.world.box("bernd@gmail.test").messages)


def test_tokens_refresh_rotate_and_revoke(world):
    mailserver, provider = world
    vault = MemoryVault()
    store = MailStore(vault.database_key(), persist=False)
    back = backend_module.Backend(store, vault, discovery=_discovery(mailserver))
    back.oauth_configs = {"microsoft": provider.config()}
    back.oauth_clients = {"microsoft": provider.client()}
    provider.expires_in = 1        # tokens run out at once
    provider.rotate = True         # like Microsoft: a new refresh token now and then
    flow = oauth.Flow("microsoft", "erika@gmail.test", config=provider.config(), client_config=provider.client())
    browser(flow)
    result = back.add_oauth_account("microsoft", "Erika", "erika@gmail.test", flow.wait(timeout=10))
    first_refresh = vault.password(result.account)
    assert back.sync() is None and back.sync() is None
    assert provider.refreshes >= 1 and vault.password(result.account) != first_refresh   # the new one was kept
    provider.refresh.clear()       # revoked at the provider
    back.__dict__.pop("_sessions", None)
    problem = back.sync()
    assert problem and "Benutzername oder Passwort" in problem
    account = store.account(result.account)
    with pytest.raises(LoginFailed):
        back.client(account).mailboxes()


if __name__ == "__main__":
    pytest.run(globals())
