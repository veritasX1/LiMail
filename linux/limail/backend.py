"""The real world: the user's mail servers, the encrypted store and the vault. Twin of PhoneBackend.kt.
Every method blocks – the model calls them off the main thread. Problems come back in words (or as NoConnection,
which the model answers with the Postausgang)."""

import imaplib
import re
import smtplib
import ssl
import threading
import time
import urllib.request
from dataclasses import dataclass, replace

from . import sync as sync_module
from .i18n import _
from .mail import body as bodies
from .mail import draft as drafts
from .mail import secure
from .mail.client import DRAFTS, SENT, LoginFailed, MailClient, MailGone, NoConnection
from .mail.discovery import GUESS, SSL, STARTTLS, Discovery, Server, ServerSettings
from .mail.trust import UntrustedServer


@dataclass
class Added:
    account: int


@dataclass
class Problem:
    message: str


class NeedsServers:
    """Nothing found for the domain: the sheet asks for the servers, like Apple."""


@dataclass
class Untrusted:
    server: UntrustedServer


def manual_settings(incoming, outgoing, email, username=None):
    """"host" or "host:port"; 143/587 mean STARTTLS, everything else TLS from the start (993/465 by default)."""
    def server(text, tls, starttls):
        host, _sep, port = text.strip().partition(":")
        p = int(port) if port.isdigit() else tls
        return Server(host, p, STARTTLS if p == starttls else SSL, username or email)
    return ServerSettings(server(incoming, 993, 143), server(outgoing, 465, 587), GUESS)


UNDO_SEARCH_TRIES, UNDO_SEARCH_PAUSE = 4, 0.5   # without COPYUID: up to ~1.5 s for a lagging search index


def _later(error):
    """Not reachable, or not the server we know (a foreign network): nothing was done – keep it for later."""
    # imaplib's abort: a kept line that broke meanwhile (card 761bc242) – held() tries again on a fresh one.
    return isinstance(error, (UntrustedServer, NoConnection, imaplib.IMAP4.abort)) or (isinstance(error, OSError) and not isinstance(error, ssl.SSLError))


def plain(error):
    return str(error) or error.__class__.__name__


class Backend:
    def __init__(self, store, vault, discovery=None, client_factory=MailClient, inbox_first=False):
        """inbox_first: the open app (card 761bc242) – sync() does the inbox only, the other mailboxes come first in backfill()."""
        self.store, self.vault = store, vault
        self.inbox_first, self._others_due = inbox_first, False
        self.discovery = discovery or Discovery()
        self.client_factory = client_factory
        self.arrived = []
        self.moved_to = {}   # (account, mailbox, old uid) → (target, new uid) from COPYUID, for „Widerrufen“
        from .crypto import Keychain
        self.keychain = Keychain(store, vault)

    def client(self, account):
        secret = self.vault.password(account.id)
        if secret is None:
            raise LoginFailed(_("Kein Passwort gesichert"))
        provider = self.store.setting(f"oauth_{account.id}")
        if provider:
            # Signed in with Google/Microsoft (card a6a0b680): the vault holds the refresh token, not a password.
            return self.client_factory(account.imap, account.smtp, None, token=self._session(account.id, provider, secret).access_token)
        return self.client_factory(account.imap, account.smtp, secret)

    READER_IDLE_S = 180   # how long the reading line stays open without use (card 0762c67c)

    def _reading(self, account, work, lines="_readers"):
        """Runs work(client) on the account's reading line, kept open between mails (card 0762c67c, twin of
        PhoneBackend.reading). Keyed by server and secret, so a changed password or server gets a new one.
        lines: "_markers" for „gelesen“ – its own line, so its sign-in never holds up a text (card bfd51268)."""
        readers = self.__dict__.setdefault(lines, {})
        key = (account.imap, self.vault.password(account.id))
        entry = readers.get(account.id)
        if entry is None or entry[0] != key:
            if entry is not None:
                entry[1].release()
            entry = readers[account.id] = (key, self.client(account), [None])
        _, line, timer = entry
        if not hasattr(line, "held"):   # a test's own client
            return work(line)
        if timer[0] is not None:
            timer[0].cancel()
        try:
            return line.held(lambda: work(line))
        finally:
            # Idle for a while (nothing opened): the line goes – the next mail signs in again.
            timer[0] = threading.Timer(self.READER_IDLE_S, line.release)
            timer[0].daemon = True
            timer[0].start()

    def _session(self, account_id, provider, refresh):
        from .mail import oauth
        sessions = self.__dict__.setdefault("_sessions", {})
        session = sessions.get(account_id)
        if session is None or session.refresh_token != refresh:
            session = oauth.Session(provider, refresh, config=self.oauth_configs.get(provider), client_config=self.oauth_clients.get(provider),
                                    on_new_refresh=lambda token: self.vault.set_password(account_id, token))
            sessions[account_id] = session
        return session

    # Tests hand in their own provider endpoints and client registrations.
    oauth_configs = {}
    oauth_clients = {}

    def add_oauth_account(self, provider, name, email, tokens, trusted=None):
        """After the browser sign-in: the servers of the provider, checked with the new token, the refresh token kept."""
        from .mail import oauth
        from .mail.discovery import PROVIDERS as BUILT_IN
        if any(a.email.lower() == email.strip().lower() for a in self.store.accounts()):
            return Problem(_("Dieser Account ist schon eingerichtet."))
        if not tokens.refresh:
            return Problem(_("Der Anbieter hat keine dauerhafte Anmeldung erlaubt. Bitte versuche es erneut."))
        found = self.discovery.find(email)
        if found is None:
            name_for = {oauth.GOOGLE: "Gmail", oauth.MICROSOFT: "Outlook"}[provider]
            found = next(p for p in BUILT_IN if p.name == name_for).settings(email.strip(), "MX")
        settings = found
        if trusted:
            settings = replace(found, imap=found.imap.with_pin(trusted.get(found.imap.host)), smtp=found.smtp.with_pin(trusted.get(found.smtp.host)))
        try:
            self.client_factory(settings.imap, settings.smtp, None, token=lambda: tokens.access).verify()
        except UntrustedServer as error:
            return Untrusted(error)
        except LoginFailed:
            return Problem(_("Der Mailserver hat die Anmeldung abgelehnt. Ist IMAP für dieses Konto eingeschaltet?"))
        except (NoConnection, OSError, imaplib.IMAP4.error, smtplib.SMTPException):
            return Problem(_("Keine Verbindung zu {host}.", host=settings.imap.host))
        account_id = self.store.add_account(name.strip() or email.split("@")[0], email.strip(), settings.imap, settings.smtp)
        self.store.set_setting(f"oauth_{account_id}", provider)
        self.vault.set_password(account_id, tokens.refresh)
        return Added(account_id)

    def _account(self, account_id):
        return self.store.account(account_id)

    # ---------- offline actions ----------

    def _replay(self, account, client=None):
        """Actions done without a connection, in order; stops at the first that still can't reach the server.
        client: the one sync() keeps connected for the account."""
        waiting = self.store.pending(account.id)
        if not waiting:
            return
        client = client or self.client(account)
        with client.connected():   # one sign-in for all of them – twin of Android's replay (07.10.)
            self._replay_with(client, account, waiting)

    def _replay_with(self, client, account, waiting):
        for p in waiting:
            try:
                if p.kind == "bewegen":
                    client.delete(p.mailbox, p.uid) if p.target is None else client.move(p.mailbox, p.uid, p.target)
                elif p.kind == "gelesen":
                    client.set_flag(p.mailbox, p.uid, "\\Seen", p.on)
                elif p.kind == "markiert":
                    client.set_flag(p.mailbox, p.uid, "\\Flagged", p.on)
            except Exception as error:
                if _later(error):
                    raise
                # The mail is gone on the server meanwhile, or similar: nothing more to do for this one.
            self.store.done(p.id)
            if p.kind == "bewegen":
                self.store.remove_stand_in(account.id, p.id)   # the sync right after brings the real one

    def _or_later(self, account, mail, kind, target, on, action, queued=None):
        try:
            action()
        except Exception as error:
            if not _later(error):
                raise
            action_id = self.store.queue_action(account.id, mail.mailbox, mail.header.uid, kind, target, on)
            if queued:
                queued(action_id)
        return None

    def _move_stand_in(self, mail, target):
        """A stand-in moved again before the sync: only the pending move changes – back home it is simply undone."""
        pending = self.store.pending_action(-mail.header.uid)
        if pending is None:
            return None
        if target == pending.mailbox:
            self.store.done(pending.id)
            self.store.restore(mail, pending)
        else:
            text = self.store.kept_text(mail)
            self.store.retarget(pending.id, target)
            self.store.remove_stand_in(mail.account, pending.id)
            if target is not None:
                self.store.place_stand_in(mail, target, pending.id, text)
        return None

    # ---------- sync ----------

    def sync(self, also=None):
        """Brings all accounts up to date; returns a problem in words, or None. also: {account: [mailbox]} besides the usual."""
        syncer = sync_module.Sync(self.store, self.client, self.open)
        found, problems = [], []
        for account in [a for a in self.store.accounts() if a.enabled]:
            try:
                def work(client):
                    with client.connected():   # one sign-in for both, not one each (card e6cda92e)
                        self._replay(account, client)   # first what was done offline – otherwise the server's old state would undo it here
                        return syncer.account(account, also=(also or {}).get(account.id, ()), mail=client,
                                              scope=sync_module.INBOX_ONLY if self.inbox_first else sync_module.ALL).new_in_inbox
                # Card 761bc242: on a line kept open between syncs – signing in each time took seconds.
                found += self._reading(account, work, "_syncers")
            except LoginFailed:
                problems.append(_("{account}: Benutzername oder Passwort falsch", account=account.label))
            except UntrustedServer:
                # Usually a foreign network answering at a home server's address; nothing was sent to it.
                problems.append(_("{account}: Server nicht erreichbar (fremdes Netz?)", account=account.label))
            except (NoConnection, OSError, imaplib.IMAP4.error):
                problems.append(_("{account}: Keine Verbindung zum Server", account=account.label))
        self.arrived = found
        if self.inbox_first:
            self._others_due, self._others_also = True, also
        # Rules may have put forwards into the Postausgang: off they go now.
        if self.store.outbox():
            try:
                from .outbox import flush
                flush(self.store, self)
            except Exception:
                pass
        return "\n".join(problems) or None

    def backfill(self):
        """The next few texts for offline reading after a sync (card 0762c67c); True = more to come. Quietly stops at a problem."""
        syncer = sync_module.Sync(self.store, self.client, self.open)
        if self._others_due:   # the other mailboxes, after the inbox is on screen (card 761bc242)
            self._others_due = False
            also = getattr(self, "_others_also", None) or {}
            for account in [a for a in self.store.accounts() if a.enabled]:
                try:
                    self._reading(account, lambda c, account=account: syncer.account(
                        account, also=also.get(account.id, ()), mail=c, scope=sync_module.OTHERS), "_syncers")
                except Exception:
                    pass
            return True
        for account in [a for a in self.store.accounts() if a.enabled]:
            try:
                client = self.client(account)
                with client.connected():
                    if syncer.backfill(account, client) > 0:
                        return True
            except Exception:
                pass
        return False

    # ---------- reading ----------

    def body(self, mail):
        """The mail to read – never a dead end: kept on the computer → at once, without any network. Otherwise fetched
        and kept. Problems come as exceptions with a reason: NoConnection, LoginFailed, MailGone."""
        account = self._account(mail.account)
        if account is None:
            return None
        raw = self.store.raw(account.id, mail.mailbox, mail.header.uid)
        if raw is not None:
            return self._kept_subject(mail, self.open(raw, mail.header))
        try:
            raw = self._reading(account, lambda c: c.raw(mail.mailbox, mail.header.uid))
        except UntrustedServer as error:
            raise NoConnection(error, _("Unter der Adresse von {host} hat sich ein fremder Server gemeldet (anderes Netz?).",
                                        host=account.imap.host)) from error
        if raw is None:
            raise MailGone()
        self.store.put_raw(account.id, mail.mailbox, mail.header.uid, raw)
        return self._kept_subject(mail, self.open(raw, mail.header))

    def _kept_subject(self, mail, body):
        """Protected headers (card 035f022c): the real subject goes into the (encrypted) database, so the list shows it."""
        if body is not None and body.subject:
            self.store.set_subject(mail.account, mail.mailbox, mail.header.uid, body.subject)
        return body

    def open(self, raw, header=None):
        """A mail taken apart for reading; signed or encrypted ones are checked and opened first (card a43b03f3).
        Certificates from good S/MIME signatures and Autocrypt keys are kept for answering encrypted."""
        sender = header.sender_address if header is not None else ""
        try:
            autocrypt = secure.header_message(raw).get("Autocrypt")
            if autocrypt and sender:
                self.keychain.learn_autocrypt(str(autocrypt), sender)
        except Exception:
            pass
        if not secure.is_secure(raw):
            return bodies.parse(raw)
        try:
            inner, info = secure.unwrap(raw, self.keychain.keys())
        except Exception as error:   # a broken mail must never become a dead end
            body = bodies.parse(raw)
            body.security = secure.Security(problem=str(error))
            return body
        body = bodies.parse(inner)
        if info.encrypted and not info.decrypted:
            body.text, body.html, body.attachments, body.parts = None, None, [], []
        body.security = info
        if sender:
            self.keychain.learn(info, sender)
        # Protected headers (card 035f022c): the real subject replaces the outer „...“ – in the reader and, kept in the
        # encrypted database, in the list.
        if info.protected_subject and header is not None and info.protected_subject != header.subject:
            body.subject = info.protected_subject
        return body

    def set_seen(self, mail, seen):
        account = self._account(mail.account)
        if account is None:
            return
        self.store.set_seen(mail.account, mail.mailbox, mail.header.uid, seen)
        if mail.header.uid < 0:
            return   # a stand-in (moved offline): the server knows it under its real place only
        self._or_later(account, mail, "gelesen", None, seen,
                       lambda: self._reading(account, lambda c: c.set_flag(mail.mailbox, mail.header.uid, "\\Seen", seen), "_markers"))

    def move(self, mail, target):
        """Moves to target; None = delete for good. Returns a problem in words, or None."""
        account = self._account(mail.account)
        if account is None:
            return None
        if mail.header.uid < 0:
            return self._move_stand_in(mail, target)
        try:
            return self._or_later(account, mail, "bewegen", target, False,
                                  lambda: self.client(account).delete(mail.mailbox, mail.header.uid) if target is None
                                  else self._remember_moved(mail.account, mail.mailbox, target,
                                                            self.client(account).move(mail.mailbox, mail.header.uid, target)),
                                  queued=lambda action_id: target is not None and self.store.place_stand_in(mail, target, action_id))
        except (imaplib.IMAP4.error, MailGone, LoginFailed) as error:
            return _("Die E-Mail konnte nicht bewegt werden: {reason}", reason=plain(error))

    def _remember_moved(self, account_id, mailbox, target, moved):
        """The server's word on the new UIDs (COPYUID) – kept for „Widerrufen“ (card 2b1e434b)."""
        for old, new in (moved or {}).items():
            self.moved_to[(account_id, mailbox, old)] = (target, new)
        while len(self.moved_to) > 500:   # only the last moves matter
            self.moved_to.pop(next(iter(self.moved_to)))

    def _new_uid(self, client, mail, target):
        """Where [mail] is now in [target]: the server said it when moving (COPYUID); else by its Message-ID – a few tries,
        a server's search index may lag behind a move (Stalwart, Michelle 08.10.)."""
        said = self.moved_to.pop((mail.account, mail.mailbox, mail.header.uid), None)
        if said is not None and said[0] == target:
            return said[1]
        if not mail.header.message_id:
            return None
        for attempt in range(UNDO_SEARCH_TRIES):
            uid = client.find_message(target, mail.header.message_id)
            if uid is not None:
                return uid
            if attempt + 1 < UNDO_SEARCH_TRIES:
                time.sleep(UNDO_SEARCH_PAUSE)
        return None

    def undo_move(self, moves):
        """Widerrufen (card 2b1e434b): each (mail as it was, target) back from target to its old mailbox. A move still
        waiting for a connection is simply taken back; else the mail is found at its new place by its Message-ID and comes
        home at once (in the list too). Returns a problem in words, or None."""
        by_account = {}
        for mail, target in moves:
            by_account.setdefault(mail.account, []).append((mail, target))
        for account_id, group in by_account.items():
            account = self._account(account_id)
            if account is None:
                continue
            waiting = {(p.mailbox, p.uid): p for p in self.store.pending(account_id) if p.kind == "bewegen"}
            online = []
            for mail, target in group:
                p = waiting.get((mail.mailbox, mail.header.uid))
                if p is not None and p.target == target:
                    self._move_stand_in(replace(mail, mailbox=target, header=replace(mail.header, uid=-p.id)), mail.mailbox)
                else:
                    online.append((mail, target))
            if not online:
                continue
            try:
                client = self.client(account)
                with client.connected():
                    for mail, target in online:
                        uid = self._new_uid(client, mail, target)
                        if uid is None:
                            return _("„{subject}“ lässt sich nicht widerrufen – die E-Mail ist nicht mehr dort.",
                                     subject=mail.header.subject)
                        back = client.move(target, uid, mail.mailbox)
                        self.store.remove_mail(account_id, target, uid)   # in case the sync had brought it there already
                        home = back.get(uid) or (client.find_message(mail.mailbox, mail.header.message_id)
                                                  if mail.header.message_id else None)
                        if home is not None:
                            self.store.put_headers(account_id, mail.mailbox, [replace(mail.header, uid=home)])
                            self.store.set_preview(account_id, mail.mailbox, home, mail.preview)
            except Exception as error:
                if _later(error):
                    return _("Widerrufen geht nur mit Verbindung zum Server.")
                if isinstance(error, (imaplib.IMAP4.error, MailGone, LoginFailed)):
                    return _("Die E-Mail konnte nicht bewegt werden: {reason}", reason=plain(error))
                raise
        return None

    def load_older(self, account_id, mailbox, limit=200):
        """Ältere E-Mails nachladen (card c26feba4): the next [limit] below the oldest one here. Returns how many came;
        fewer than [limit] means the mailbox is complete on this computer."""
        account = self._account(account_id)
        if account is None:
            return 0
        oldest = self.store.oldest_uid(account_id, mailbox)
        if oldest is None:
            return 0
        headers = self.client(account).older_headers(mailbox, oldest, limit)
        self.store.put_headers(account_id, mailbox, headers)
        if len(headers) < limit:
            self.store.set_setting(f"vollstaendig_{account_id}_{mailbox}", "1")
        return len(headers)

    def search_server(self, text, boxes):
        """„Auf dem Server suchen“: in each of [boxes] the mails with every word – the ones not here yet are fetched whole
        (preview, readable offline). Returns the hits as (account, mailbox, uid) – new ones and known ones alike – and how
        many were not here before."""
        hits, fetched = [], 0
        for account_id, mailbox in boxes:
            account = self._account(account_id)
            if account is None:
                continue
            client = self.client(account)
            found = client.search_server(mailbox, text)
            known = {m.header.uid for m in self.store.list([(account_id, mailbox)], limit=10 ** 9)}
            missing = [u for u in found if u not in known]
            if missing:
                headers = client.headers_by_uid(mailbox, missing)
                self.store.put_headers(account_id, mailbox, headers)
                fetched += len(headers)
                by_uid = {h.uid: h for h in headers}
                for uid, raw in client.raws(mailbox, missing).items():
                    self.store.put_raw(account_id, mailbox, uid, raw)
                    try:
                        self.store.set_preview(account_id, mailbox, uid, self.open(raw, by_uid.get(uid)).preview())
                    except Exception:
                        pass
            hits += [(account_id, mailbox, u) for u in found]
        return hits, fetched

    def move_many(self, mails, target):
        """Many at once (card 060c36a4): per account and mailbox one connection and one UID MOVE with a set. Offline: each
        waits as a pending move with its stand-in, exactly like a single one."""
        groups = {}
        for m in mails:
            if m.header.uid < 0:
                self._move_stand_in(m, target)
            else:
                groups.setdefault((m.account, m.mailbox), []).append(m)
        for (account_id, mailbox), group in groups.items():
            account = self._account(account_id)
            if account is None:
                continue
            uids = ",".join(str(m.header.uid) for m in group)
            try:
                if target is None:
                    self.client(account).delete(mailbox, uids)
                else:
                    self._remember_moved(account_id, mailbox, target, self.client(account).move(mailbox, uids, target))
            except Exception as error:
                if not _later(error):
                    return _("Die E-Mails konnten nicht bewegt werden: {reason}", reason=plain(error))
                for m in group:
                    action_id = self.store.queue_action(account.id, m.mailbox, m.header.uid, "bewegen", target, False)
                    if target is not None:
                        self.store.place_stand_in(m, target, action_id)
        return None

    def set_flagged(self, mail, flagged):
        account = self._account(mail.account)
        if account is None or mail.header.uid < 0:   # a stand-in: kept here only until the sync
            return None
        try:
            return self._or_later(account, mail, "markiert", None, flagged,
                                  lambda: self.client(account).set_flag(mail.mailbox, mail.header.uid, "\\Flagged", flagged))
        except (imaplib.IMAP4.error, MailGone, LoginFailed) as error:
            return _("Die Markierung konnte nicht gesichert werden: {reason}", reason=plain(error))

    def set_flag_color(self, mail, color):
        account = self._account(mail.account)
        if account is None:
            return None
        try:
            return self._or_later(account, mail, "markiert", None, True,
                                  lambda: self.client(account).set_flag_color(mail.mailbox, mail.header.uid, color))
        except (imaplib.IMAP4.error, MailGone, LoginFailed) as error:
            return _("Die Markierung konnte nicht gesichert werden: {reason}", reason=plain(error))

    def set_spam_keyword(self, mail, spam):
        """$Junk bzw. $NotJunk auf dem Server (Apple, Thunderbird, Gmail): andere Geräte wissen es dann auch. Nur ein
        Hinweis – scheitert er, bleibt das Urteil auf diesem Gerät trotzdem (card f9219d89)."""
        account = self._account(mail.account)
        if account is None or mail.header.uid < 0:
            return
        try:
            client = self.client(account)
            client.set_flag(mail.mailbox, mail.header.uid, "$Junk" if spam else "$NotJunk", True)
            client.set_flag(mail.mailbox, mail.header.uid, "$NotJunk" if spam else "$Junk", False)
        except Exception:
            pass

    def apply_rules(self, mails):
        """„Regeln anwenden“ (Mac: E-Mail › Regeln anwenden, card f9219d89): the switched-on rules over these mails, the same
        way as over new ones."""
        syncer = sync_module.Sync(self.store, self.client, self.open)
        groups = {}
        for m in mails:
            if m.header.uid >= 0:
                groups.setdefault((m.account, m.mailbox), []).append(m.header.uid)
        for (account_id, box), uids in groups.items():
            account = self._account(account_id)
            if account is None:
                continue
            try:
                syncer._apply_rules(account, self.client(account), self.store.mailboxes(account_id), box, uids)
            except (imaplib.IMAP4.error, NoConnection, LoginFailed, OSError) as error:
                return _("Die Regeln konnten nicht angewendet werden: {reason}", reason=plain(error))
        return None

    def mark_all_seen(self, account_id, mailbox):
        """„Alle als gelesen markieren“ on the server: one STORE over the whole mailbox (1:*), not one per mail."""
        account = self._account(account_id)
        if account is None:
            return _("Kein Account")
        try:
            self.client(account).set_flag(mailbox, "1:*", "\\Seen", True)
        except (imaplib.IMAP4.error, NoConnection, LoginFailed, OSError) as error:
            return _("Die Markierung konnte nicht gesichert werden: {reason}", reason=plain(error))
        return None

    def delete_before(self, account_id, mailbox, before_ms=None, uids=None):
        """Endgültig löschen auf dem Server und hier: ganzes Postfach, genau [uids] oder was vor [before_ms] ankam."""
        account = self._account(account_id)
        if account is None:
            return _("Kein Account")
        if uids is not None and not uids:
            return None
        try:
            uids = self.client(account).delete_before(mailbox, before_ms, uids)
        except (imaplib.IMAP4.error, NoConnection, LoginFailed, OSError) as error:
            return _("Die E-Mails konnten nicht gelöscht werden: {reason}", reason=plain(error))
        for uid in uids:
            self.store.remove_mail(account_id, mailbox, uid)
        return None

    def one_click_unsubscribe(self, url):
        """RFC 8058 One-Click: a single POST to the list's own https address, nothing else sent."""
        if not url.lower().startswith("https://"):
            return _("Abmelden ist hier nicht möglich.")

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        request = urllib.request.Request(url, data=b"List-Unsubscribe=One-Click", method="POST",
                                         headers={"Content-Type": "application/x-www-form-urlencoded", "User-Agent": "LiMail"})
        try:
            with urllib.request.build_opener(NoRedirect).open(request, timeout=15) as response:
                code = response.status
        except urllib.error.HTTPError as error:
            code = error.code
        except OSError:
            return _("Abmelden ging gerade nicht – keine Verbindung.")
        return None if 200 <= code < 400 else _("Die Liste hat die Abmeldung abgelehnt (Fehler {code}).", code=code)

    def create_mailbox(self, account_id, name):
        account = self._account(account_id)
        if account is None:
            return _("Kein Account")
        try:
            self.client(account).create_mailbox(name)
            return None
        except (imaplib.IMAP4.error, NoConnection, LoginFailed) as error:
            return _("Das Postfach konnte nicht angelegt werden: {reason}", reason=plain(error))

    def rename_mailbox(self, account_id, name, new_name):
        account = self._account(account_id)
        if account is None:
            return _("Kein Account")
        try:
            self.client(account).rename_mailbox(name, new_name)
            return None
        except (imaplib.IMAP4.error, NoConnection, LoginFailed) as error:
            return _("Das Postfach konnte nicht umbenannt werden: {reason}", reason=plain(error))

    def delete_mailbox(self, account_id, name):
        account = self._account(account_id)
        if account is None:
            return _("Kein Account")
        try:
            self.client(account).delete_mailbox(name)
            return None
        except (imaplib.IMAP4.error, NoConnection, LoginFailed) as error:
            return _("Das Postfach konnte nicht gelöscht werden: {reason}", reason=plain(error))

    # ---------- writing ----------

    def _message(self, account, draft, loose=False):
        if loose:
            # A half-typed address is fine in a draft: keep what parses, the rest stays in the field next time.
            def keep(text):
                good = []
                for part in [p.strip() for p in text.replace(";", ",").split(",") if p.strip()]:
                    try:
                        drafts.parse_list(part)
                        good.append(part)
                    except drafts.BadAddress:
                        pass
                return ", ".join(good)
            draft = draft.with_(to=keep(draft.to), cc=keep(draft.cc), bcc=keep(draft.bcc))
        return drafts.build(draft, account.name, account.email, self.store.attachment)

    def save_draft(self, draft):
        """Into the account's Entwürfe mailbox, replacing its earlier saved copy. Problem in words, or None."""
        account = self._account(draft.account)
        if account is None:
            return _("Kein Account")
        box = self.store.mailbox_of(account.id, DRAFTS)
        if box is None:
            return _("Dieser Account hat kein Postfach „Entwürfe“.")
        client = self.client(account)
        try:
            msg = self._message(account, draft, loose=True)
            client.append(box, msg.as_bytes(policy=msg.policy.clone(linesep="\r\n")), ("\\Draft", "\\Seen"))
            if draft.saved:
                try:
                    client.delete(draft.saved.mailbox, draft.saved.uid)   # the newer copy replaces it
                except Exception:
                    pass
            return None
        except LoginFailed:
            return _("Benutzername oder Passwort falsch.")
        except (imaplib.IMAP4.error, RuntimeError) as error:
            return _("Der Entwurf konnte nicht gesichert werden: {reason}", reason=plain(error))

    def send(self, draft):
        """Sends and keeps a copy in "Gesendet"; returns a problem in words, or None. Raises NoConnection (Postausgang)."""
        account = self._account(draft.account)
        if account is None:
            return _("Kein Account")
        try:
            draft.recipients()
        except drafts.BadAddress as error:
            return str(error)
        if draft.raw:
            return self._send_finished(account, draft)
        client = self.client(account)
        message = self._message(account, draft)
        sent = self.store.mailbox_of(account.id, SENT)
        try:
            autocrypt = self.keychain.autocrypt_header(account) if self.keychain.kind(account.id) == secure.PGP else None
        except secure.SecureError:
            autocrypt = None
        if autocrypt:
            message["Autocrypt"] = autocrypt
        raw = None
        bcc_line = message["Bcc"]
        if (draft.sign or draft.encrypt) and self.keychain.enabled():
            to, cc, bcc = draft.recipients()
            addresses = [a for _n, a in to + cc + bcc]
            del message["Bcc"]   # finished bytes go out as they are: the blind copy line must not be in them
            try:
                raw = self.keychain.protect(message, account.id, draft.sign, draft.encrypt, addresses)
            except secure.SecureError as error:
                return str(error)
        try:
            if raw is not None:
                to, cc, bcc = draft.recipients()
                client.send_raw(raw, account.email, [a for _n, a in to + cc + bcc], sent, bcc=str(bcc_line) if bcc_line else None)
            else:
                client.send(message, sent)
        except LoginFailed:
            return _("Benutzername oder Passwort falsch.")
        except UntrustedServer as error:
            if account.smtp.pin:
                raise NoConnection(error, _("Unter der Adresse von {host} hat sich ein fremder Server gemeldet (anderes Netz?). "
                                            "Nichts wurde gesendet.", host=account.smtp.host)) from error
            return _("Das Zertifikat von {host} hat sich geändert. Die E-Mail wurde nicht gesendet.", host=error.host)
        except NoConnection:
            raise
        except smtplib.SMTPRecipientsRefused as error:
            return _("Der Server hat diese Empfänger abgelehnt: {who}. Bitte prüfe die Adressen.", who=", ".join(error.recipients))
        except smtplib.SMTPServerDisconnected as error:
            raise NoConnection(error) from error
        except smtplib.SMTPResponseException as error:
            # The server answered and said no (sender, size, policy): sending again later would not help.
            return _("Die E-Mail konnte nicht gesendet werden: {reason}",
                     reason=error.smtp_error.decode("utf-8", "replace") if isinstance(error.smtp_error, bytes) else str(error.smtp_error))
        except smtplib.SMTPException as error:
            return _("Die E-Mail konnte nicht gesendet werden: {reason}", reason=plain(error))
        except OSError as error:
            if isinstance(error, ssl.SSLError):
                return _("Die E-Mail konnte nicht gesendet werden: {reason}", reason=plain(error))
            raise NoConnection(error) from error
        if draft.answers:
            try:
                client.set_flag(draft.answers.mailbox, draft.answers.uid, "\\Answered", True)
                self.store.set_answered(draft.answers.account, draft.answers.mailbox, draft.answers.uid)
            except Exception:
                pass
        if draft.forwards:
            try:
                client.set_flag(draft.forwards.mailbox, draft.forwards.uid, "$Forwarded", True)
                self.store.set_forwarded(draft.forwards.account, draft.forwards.mailbox, draft.forwards.uid)
            except Exception:
                pass
        if draft.saved:
            try:
                client.delete(draft.saved.mailbox, draft.saved.uid)   # sent: the draft is done
            except Exception:
                pass
        for f in draft.files:
            self.store.remove_attachment(f.id)   # out: the waiting copies go
        return None

    def export_mbox(self, account_id, mailbox, path):
        """Mac „Postfach exportieren“ (card f9219d89): every mail of the mailbox from the server into one mbox file, oldest
        first – a copy of one's own to keep. Returns (count, problem)."""
        import mailbox as mbox_module
        account = self._account(account_id)
        if account is None:
            return 0, _("Kein Account")
        try:
            client = self.client(account)
            uids = client.all_uids(mailbox)
            box = mbox_module.mbox(path, create=True)
            box.lock()
            try:
                box.clear()
                for start in range(0, len(uids), 50):
                    raws = client.raws(mailbox, uids[start:start + 50])
                    for uid in uids[start:start + 50]:
                        if uid in raws:
                            box.add(mbox_module.mboxMessage(raws[uid]))
                box.flush()
            finally:
                box.unlock()
                box.close()
        except (imaplib.IMAP4.error, NoConnection, LoginFailed, OSError) as error:
            return 0, _("Das Postfach konnte nicht exportiert werden: {reason}", reason=plain(error))
        return len(uids), None

    def import_mbox(self, account_id, path, name):
        """Mac „Postfächer importieren“: the mails of an mbox file into a new mailbox [name] on the server, each with its own
        date, read like they were. Returns (count, problem)."""
        import email.utils
        import mailbox as mbox_module
        account = self._account(account_id)
        if account is None:
            return 0, _("Kein Account")
        count = 0
        try:
            client = self.client(account)
            if name not in {b.name for b in self.store.mailboxes(account_id)}:
                client.create_mailbox(name)
            for message in mbox_module.mbox(path, create=False):
                raw = message.as_bytes()
                try:
                    when = email.utils.parsedate_to_datetime(message["Date"]).timestamp() if message["Date"] else None
                except (TypeError, ValueError, IndexError):
                    when = None
                flags = ("\\Seen",) if "R" in message.get_flags() or "O" in message.get_flags() or not message.get_flags() else ()
                client.append(name, raw.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n"), flags, when=when)
                count += 1
        except (imaplib.IMAP4.error, NoConnection, LoginFailed, OSError, RuntimeError) as error:
            return count, _("Das Postfach konnte nicht importiert werden: {reason}", reason=plain(error))
        return count, None

    def redirect(self, mail, to_text):
        """„Umleiten“ (Mac: E-Mail › Umleiten, card f9219d89): the mail goes on as it came – its sender stays, only Resent-
        lines in front say who passed it on (RFC 5322 §3.6.6). No copy in „Gesendet“, like Apple. Problem in words, or None."""
        import email.utils
        account = self._account(mail.account)
        if account is None:
            return _("Kein Account")
        recipients = [a for _n, a in email.utils.getaddresses([to_text]) if "@" in a]
        if not recipients:
            return _("Bitte gib mindestens eine E-Mail-Adresse ein.")
        try:
            raw = self.store.raw(mail.account, mail.mailbox, mail.header.uid) or self.client(account).raw(mail.mailbox, mail.header.uid)
            if not raw:
                return _("Die E-Mail ist noch nicht ganz geladen.")
            domain = account.email.rpartition("@")[2] or "limail.invalid"
            resent = (f"Resent-From: {email.utils.formataddr((account.name, account.email))}\r\n"
                      f"Resent-To: {', '.join(recipients)}\r\n"
                      f"Resent-Date: {email.utils.formatdate(localtime=True)}\r\n"
                      f"Resent-Message-ID: {email.utils.make_msgid(domain=domain)}\r\n").encode("utf-8")
            self.client(account).send_raw(resent + raw.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n"), account.email, recipients)
        except LoginFailed:
            return _("Benutzername oder Passwort falsch.")
        except smtplib.SMTPRecipientsRefused as error:
            return _("Der Server hat diese Empfänger abgelehnt: {who}. Bitte prüfe die Adressen.", who=", ".join(error.recipients))
        except (smtplib.SMTPSenderRefused, smtplib.SMTPDataError) as error:
            # Umleiten keeps the other sender – many servers refuse that (Michelle 25.10.): say so plainly.
            return _("Dein Mailserver lässt keine E-Mail mit fremdem Absender hinaus, deshalb geht Umleiten hier nicht. "
                     "Leite die E-Mail stattdessen weiter. ({reason})", reason=plain(error))
        except (smtplib.SMTPException, NoConnection, OSError, imaplib.IMAP4.error) as error:
            return _("Die E-Mail konnte nicht umgeleitet werden: {reason}", reason=plain(error))
        return None

    def _send_finished(self, account, draft):
        """A newsletter mail: built already, sent byte for byte (the Bcc line never travels)."""
        raw = self.store.attachment(draft.raw)
        if raw is None:
            return None   # gone (deleted meanwhile): nothing left to send
        if draft.copy_only:
            # The record of a newsletter sent one by one (card bc500c51): only into "Gesendet", never over SMTP.
            sent = self.store.mailbox_of(account.id, SENT)
            if sent:
                self.client(account).append(sent, raw, ("\\Seen",))
            self.store.remove_attachment(draft.raw)
            return None
        to, cc, bcc = draft.recipients()
        head, sep, body = raw.partition(b"\r\n\r\n")
        wire = b"\r\n".join(l for l in re.split(rb"\r\n(?![ \t])", head) if not l.lower().startswith(b"bcc:")) + sep + body
        sent = None if draft.no_copy else self.store.mailbox_of(account.id, SENT)
        try:
            self.client(account).send_raw(wire, account.email, [a for _n, a in to + cc + bcc], sent,
                                          bcc=", ".join(a for _n, a in bcc) or None)
        except LoginFailed:
            return _("Benutzername oder Passwort falsch.")
        except NoConnection:
            raise
        except smtplib.SMTPRecipientsRefused as error:
            return _("Der Server hat diese Empfänger abgelehnt: {who}. Bitte prüfe die Adressen.", who=", ".join(error.recipients))
        except smtplib.SMTPServerDisconnected as error:
            raise NoConnection(error) from error
        except smtplib.SMTPException as error:
            return _("Die E-Mail konnte nicht gesendet werden: {reason}", reason=plain(error))
        except OSError as error:
            raise NoConnection(error) from error
        self.store.remove_attachment(draft.raw)
        return None

    # ---------- Add Account ----------

    def add_account(self, name, email, password, manual=None, trusted=None):
        """Find the servers (or take manual), check the password, keep it in the vault.
        manual: (incoming, outgoing[, username]); trusted: host → certificate fingerprint accepted in the dialog."""
        trusted = trusted or {}
        if any(a.email.lower() == email.strip().lower() for a in self.store.accounts()):
            return Problem(_("Dieser Account ist schon eingerichtet."))
        if manual:
            candidates = [manual_settings(manual[0], manual[1], email.strip(), manual[2] if len(manual) > 2 else None)]
        else:
            found = self.discovery.find(email)
            if found and found.oauth_only:
                return Problem(_("Dieser Anbieter erlaubt die Anmeldung mit Passwort nicht mehr. Bitte nutze „Mit Microsoft anmelden“."))
            candidates = [found] if found else self.discovery.guesses(email)
        reached_none = True
        problem = _("Die Server für diese Adresse wurden nicht gefunden.")
        for found in candidates:
            settings = replace(found, imap=found.imap.with_pin(trusted.get(found.imap.host)),
                               smtp=found.smtp.with_pin(trusted.get(found.smtp.host)))
            try:
                self.client_factory(settings.imap, settings.smtp, password).verify()
            except UntrustedServer as error:
                return Untrusted(error)
            except LoginFailed:
                # The server was right, the password not: no point in trying guesses after this.
                return Problem(_("Anmeldung abgelehnt. Brauchst du ein App-Passwort?") if settings.app_password
                               else _("Benutzername oder Passwort falsch."))
            except (NoConnection, OSError, imaplib.IMAP4.error, smtplib.SMTPException):
                if found.source != GUESS:
                    reached_none = False
                problem = _("Keine Verbindung zu {host}.", host=settings.imap.host)
                continue
            account_id = self.store.add_account(name.strip() or email.split("@")[0], email.strip(), settings.imap, settings.smtp)
            self.vault.set_password(account_id, password)
            return Added(account_id)
        # Nothing known and no guess answered: ask for the servers, like Apple's manual form.
        return NeedsServers() if manual is None and reached_none else Problem(problem)
