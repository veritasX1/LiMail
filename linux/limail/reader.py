"""The reading pane (cards e12171df, 3360de7f, fcca25da): the conversation as cards, newest first like the Mac – each
with its header (sender, recipients, date) and the mail in a closed-off WebKit view:

- no scripts from the mail (JavaScript in markup off; only LiMail itself measures the height),
- no network unless the user loaded remote content: an ephemeral session whose proxy leads nowhere,
- links never open inside: a click shows the real target and asks (mailto: opens a new mail),
- the HTML was cleaned before (safehtml.py) and carries a Content-Security-Policy as a second fence."""

import os
import shutil
import tempfile
import time
from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("WebKit", "6.0")
from gi.repository import Adw, Gdk, Gio, GLib, Gtk, Pango, WebKit

from . import theme
from .i18n import _, ngettext
from .mail import safehtml

_sessions = {}


def session(open_network):
    """Two ephemeral sessions: one that reaches nothing (the default), one for "Laden" (remote images allowed)."""
    if open_network not in _sessions:
        s = WebKit.NetworkSession.new_ephemeral()
        if not open_network:
            s.set_proxy_settings(WebKit.NetworkProxyMode.CUSTOM, WebKit.NetworkProxySettings.new("http://127.0.0.1:9", None))
        s.set_itp_enabled(True)
        _sessions[open_network] = s
    return _sessions[open_network]


def private_dir():
    """Opened attachments wait here (0700), emptied at every start – like the phone's cache."""
    base = Path(os.environ.get("XDG_RUNTIME_DIR") or tempfile.gettempdir()) / "limail-anhaenge"
    base.mkdir(mode=0o700, exist_ok=True)
    return base


def clear_private_dir():
    """Everything left – files and the folders of opened attachments (card 303374c9: only files went before, the
    attachments in their folders stayed)."""
    base = private_dir()
    for f in base.iterdir():
        if f.is_dir():
            shutil.rmtree(f, ignore_errors=True)
        else:
            try:
                f.unlink()
            except OSError:
                pass


# Card 303374c9 (Michelle 08.10.): a plain copy only as long as it is needed. The preview's copy goes when it closes;
# one handed to another app (open with, files, clipboard, LiCal) when LiMail is in front again – and at the latest after
# KEEP_SECONDS, also if it never is. Twin of Attachments.kt.
KEEP_SECONDS = 10 * 60
# Richard 08.10.: after "Open with" chose an app, LiMail's window is active again for a moment – before that app (or a
# slow one like an office suite) has read the file. A copy younger than this goes only if LiMail is still in front then.
GRACE_SECONDS = 30
_handed = {}   # folder or file in private_dir → when it was handed out
_now = time.monotonic


def _own(path):
    """The folder of a copy in private_dir (or the file itself, if it lies there directly) – nothing outside it."""
    path, base = Path(path).resolve(), private_dir().resolve()
    if path.parent == base:
        return path
    return path.parent if path.parent.parent == base else None


def _drop(item):
    _handed.pop(str(item), None)
    if item.is_dir():
        shutil.rmtree(item, ignore_errors=True)
    elif item.exists():
        item.unlink()


def hand_out(path):
    """Given to another app: kept until LiMail is in front again, at most KEEP_SECONDS."""
    item = _own(path)
    if item is None or str(item) in _handed:
        return
    _handed[str(item)] = _now()
    GLib.timeout_add_seconds(KEEP_SECONDS, lambda: (_drop(item), False)[1])


def handed_back(still_active=lambda: True):
    """LiMail's window is in front again: what other apps had has done its job – a fresh copy once GRACE_SECONDS
    are over and LiMail is [still_active] then."""
    def later(item):
        if str(item) in _handed and still_active():
            _drop(item)
        return False
    for name, since in list(_handed.items()):
        wait = since + GRACE_SECONDS - _now()
        if wait <= 0:
            _drop(Path(name))
        else:
            GLib.timeout_add_seconds(int(wait) + 1, later, Path(name))


def release(path):
    """The preview closed: its copy goes now – unless it was handed to another app meanwhile."""
    item = _own(path)
    if item is not None and str(item) not in _handed:
        _drop(item)


def settings():
    s = WebKit.Settings()
    s.set_enable_javascript(True)            # only for LiMail's own height measuring (evaluate_javascript)
    s.set_enable_javascript_markup(False)    # nothing the mail brings runs: no <script>, no on…, no javascript:
    s.set_javascript_can_open_windows_automatically(False)
    s.set_enable_html5_database(False)
    s.set_enable_html5_local_storage(False)
    s.set_enable_page_cache(False)
    s.set_enable_webgl(False)
    s.set_enable_webaudio(False)
    s.set_enable_media(False)
    s.set_allow_file_access_from_file_urls(False)
    s.set_allow_universal_access_from_file_urls(False)
    s.set_enable_back_forward_navigation_gestures(False)
    s.set_enable_developer_extras(False)
    s.set_default_font_family("Inter")
    s.set_default_font_size(14)
    return s


# Pictures that did not come are left out on the next showing (card d2d6e332). The pause gathers several failures into one
# new showing; short, so WebKit's grey frame with „?“ is hardly seen.
FAILED_PAUSE_MS = 300


class MailView(WebKit.WebView):
    """One mail's content, as tall as its content (the pane scrolls, not the view)."""

    def __init__(self, on_link, open_network=False, on_failed=None):
        super().__init__(network_session=session(open_network), settings=settings(), vexpand=False, hexpand=True)
        self.on_link = on_link
        if on_failed:
            self.connect("resource-load-started", lambda _v, resource, _r: self._watch(resource, on_failed))
        self.set_background_color(Gdk.RGBA(1, 1, 1, 0))
        self.connect("decide-policy", self._policy)
        self.connect("load-changed", lambda _v, event: event == WebKit.LoadEvent.FINISHED and self.measure())
        self.connect("context-menu", self._context_menu)
        self._width = 0
        self._loaded = False
        self.set_size_request(-1, 60)
        self.add_tick_callback(self._tick)

    @staticmethod
    def _watch(resource, on_failed):
        """A picture that did not arrive: the network failed, or the server answered with an error."""
        uri = resource.get_uri()
        # Cancelled because the mail is shown anew: not a picture that failed.
        resource.connect("failed", lambda _r, error: error.matches(WebKit.NetworkError.quark(), WebKit.NetworkError.CANCELLED)
                         or on_failed(uri))
        resource.connect("finished", lambda r: (r.get_response() is None or r.get_response().get_status_code() >= 400)
                         and on_failed(uri))

    def show_html(self, html):
        self._loaded = False
        self.load_html(html, "about:blank")

    def _tick(self, _widget, _clock):
        width = self.get_width()
        if width != self._width and self._loaded:
            self._width = width
            self.measure()
        return True

    def measure(self):
        self._loaded = True
        self._width = self.get_width()
        self.evaluate_javascript("Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0)",
                                 -1, "limail", None, None, self._measured)

    def _measured(self, view, result):
        try:
            value = view.evaluate_javascript_finish(result)
            height = int(value.to_double())
        except Exception:
            return
        self.set_size_request(-1, max(40, height + 4))

    def _policy(self, _view, decision, kind):
        if kind == WebKit.PolicyDecisionType.NAVIGATION_ACTION or kind == WebKit.PolicyDecisionType.NEW_WINDOW_ACTION:
            action = decision.get_navigation_action()
            uri = action.get_request().get_uri()
            if action.get_navigation_type() == WebKit.NavigationType.OTHER and uri in ("about:blank",) and \
                    kind == WebKit.PolicyDecisionType.NAVIGATION_ACTION:
                decision.use()
                return True
            decision.ignore()
            if action.is_user_gesture() or action.get_navigation_type() == WebKit.NavigationType.LINK_CLICKED:
                GLib.idle_add(lambda: self.on_link(uri) and False)
            return True
        return False

    def _context_menu(self, _view, menu, _hit):
        # Only "Kopieren" and friends – no "Open in new window", "Reload", "Inspect".
        keep = {WebKit.ContextMenuAction.COPY, WebKit.ContextMenuAction.SELECT_ALL, WebKit.ContextMenuAction.COPY_LINK_TO_CLIPBOARD}
        for item in list(menu.get_items()):
            if item.get_stock_action() not in keep:
                menu.remove(item)
        return menu.get_n_items() == 0


def avatar(name, address, size=36):
    label = Gtk.Label(label=theme.initials(name or address), css_classes=["limail-avatar"], width_request=size, height_request=size,
                      valign=Gtk.Align.START)
    provider = Gtk.CssProvider()
    provider.load_from_string(f"label {{ background-color: {theme.avatar_color(address or name)}; font-size: {int(size * 0.4)}px; }}")
    label.get_style_context().add_provider(provider, Gtk.STYLE_PROVIDER_PRIORITY_USER)
    label.set_accessible_role(Gtk.AccessibleRole.PRESENTATION)
    return label


class Card(Gtk.Box):
    """One mail of the conversation: header, banners, content, attachments. Collapsed: header and one line."""

    def __init__(self, reader, mail, expanded):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, css_classes=["limail-card"])
        self.reader, self.mail = reader, mail
        self.body = None
        self.view = None
        self.expanded = False
        h = mail.header
        head = Gtk.Box(spacing=12, css_classes=["limail-card-head"])
        head.append(avatar(h.sender, h.sender_address))
        column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, hexpand=True)
        top = Gtk.Box(spacing=8)
        name = Gtk.Button(css_classes=["flat", "limail-link-button"], halign=Gtk.Align.START)
        name.set_child(Gtk.Label(label=h.sender or h.sender_address, css_classes=["limail-head-name"], ellipsize=Pango.EllipsizeMode.END))
        name.set_tooltip_text(h.sender_address)
        name.connect("clicked", lambda b: reader.sender_menu(b, mail))
        top.append(name)
        top.append(Gtk.Box(hexpand=True))
        icons = Gtk.Box(spacing=4)
        if h.flagged:
            flag = Gtk.Image(icon_name="limail-flag-symbolic", pixel_size=12)
            p = Gtk.CssProvider()
            p.load_from_string(f"image {{ color: {theme.flag_color(h.flag_color)}; }}")
            flag.get_style_context().add_provider(p, Gtk.STYLE_PROVIDER_PRIORITY_USER)
            icons.append(flag)
        top.append(icons)
        where = reader.model.mailbox_title(mail.account, mail.mailbox) if mail.mailbox else ""
        if where and len(reader.model.accounts()) > 1:
            account = reader.model.store.account(mail.account)
            where = f"{where} – {account.label}" if account else where
        if where:
            top.append(Gtk.Label(label=where, css_classes=["limail-head-date"], margin_end=10))
        top.append(Gtk.Label(label=theme.long_date(h.date), css_classes=["limail-head-date"]))
        menu = Gtk.MenuButton(icon_name="view-more-symbolic", css_classes=["flat", "circular"], tooltip_text=_("Mehr"),
                              menu_model=reader.card_menu(mail))
        # Built again on each opening: „Benachrichtige mich“ ↔ „Nicht mehr benachrichtigen“ follows the conversation.
        menu.set_create_popup_func(lambda b: b.set_menu_model(reader.card_menu(mail)))
        menu.connect("notify::active", lambda b, _p: b.get_active() and reader.focus_card(self))
        top.append(menu)
        column.append(top)
        self.subject = Gtk.Label(label=h.subject or _("Kein Betreff"), xalign=0, wrap=True, css_classes=["limail-head-subject"])
        column.append(self.subject)
        # Recipients short (the first one and how many more), all of them with "Details" – as on the Mac.
        # Each address a link of its own (card 0912e71e): a click opens the menu for that person, as the Mac does.
        self.recipients = Gtk.Label(xalign=0, wrap=True, css_classes=["limail-head-line"], hexpand=True, use_markup=True)
        self.recipients.connect("activate-link", lambda label, uri: (reader.person_menu(label, mail, uri), True)[1])

        def links(addresses):
            return ", ".join(f'<a href="{GLib.markup_escape_text(a)}">{GLib.markup_escape_text(a)}</a>' for a in addresses)
        full = []
        if h.to:
            full.append(_("An: {value}", value=links(h.to)))
        if h.cc:
            full.append(_("Kopie: {value}", value=links(h.cc)))
        everyone = h.to + h.cc
        short = ""
        if everyone:
            short = _("An: {value}", value=links(everyone[:1]))
            if len(everyone) > 1:
                short += " " + GLib.markup_escape_text(ngettext("und {n} weitere", "und {n} weitere", len(everyone) - 1))
        self.recipient_texts = (short, "\n".join(full))
        self.recipients.set_markup(short)
        line = Gtk.Box(spacing=8)
        line.append(self.recipients)
        if full and (len(everyone) > 1 or h.cc):
            details = Gtk.ToggleButton(label=_("Details"), css_classes=["flat", "limail-details"], valign=Gtk.Align.START)
            details.connect("toggled", lambda b: self.recipients.set_markup(self.recipient_texts[1 if b.get_active() else 0]))
            line.append(details)
        self.recipient_line = line
        column.append(line)
        self.summary = Gtk.Label(xalign=0, ellipsize=Pango.EllipsizeMode.END, css_classes=["limail-preview"], label=mail.preview)
        column.append(self.summary)
        head.append(column)
        click = Gtk.GestureClick()
        click.connect("released", lambda *_a: None if self.expanded else self.expand())
        head.add_controller(click)
        self.append(head)
        self.head = head
        self.extra = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.append(self.extra)
        if expanded:
            self.expand()
        else:
            self.collapse()

    def collapse(self):
        self.expanded = False
        self.head.add_css_class("collapsed")
        self.recipient_line.set_visible(False)
        self.subject.set_visible(False)
        self.summary.set_visible(True)
        self.extra.set_visible(False)

    def expand(self):
        self.expanded = True
        self.head.remove_css_class("collapsed")
        self.recipient_line.set_visible(bool(self.recipient_texts[0]))
        self.subject.set_visible(True)
        self.summary.set_visible(False)
        self.extra.set_visible(True)
        if self.body is None and self.view is None:
            self.loading()
            self.reader.model.body(self.mail, self.loaded)

    def loading(self):
        self._clear_extra()
        spinner = Gtk.Spinner(spinning=True, margin_top=20, margin_bottom=20)
        self.extra.append(spinner)

    def _clear_extra(self):
        while (child := self.extra.get_first_child()) is not None:
            self.extra.remove(child)

    def loaded(self, body, problem):
        if self.get_root() is None:
            return   # the pane moved on meanwhile
        self._clear_extra()
        if body is None:
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, margin_start=22, margin_end=22, margin_top=6, margin_bottom=18)
            box.append(Gtk.Label(label=problem or _("Unbekannter Fehler"), wrap=True, xalign=0, css_classes=["limail-problem"]))
            again = Gtk.Button(label=_("Erneut versuchen"), halign=Gtk.Align.START)
            again.connect("clicked", lambda *_a: (self.loading(), self.reader.model.body(self.mail, self.loaded)))
            box.append(again)
            self.extra.append(box)
            return
        self.body = body
        self.render()

    def render(self):
        model, mail, body = self.reader.model, self.mail, self.body
        self._clear_extra()
        if body.subject:
            self.subject.set_label(body.subject)   # protected headers: the real one, not „...“ (card 035f022c)
        if body.singly and len(mail.header.to) > 1:
            # A newsletter sent one by one (Olaf 07.10., card bc500c51): one line instead of the long „An:“, the list behind
            # „Details“ – nothing shown twice.
            people = mail.header.to
            note = GLib.markup_escape_text(ngettext("Einzeln gesendet an {n} Person aus „{group}“",
                                                    "Einzeln gesendet an {n} Personen aus „{group}“", len(people), group=body.singly))
            self.recipient_texts = (note, self.recipient_texts[1])
            self.recipients.set_markup(note)
        allowed = model.remote_allowed(mail)
        dark = theme.dark() and model.store.setting("dunkle_mails") != "0"   # Mac: „Dunkle Hintergründe für E-Mails“
        if body.html:
            prepared = safehtml.prepare(body.html, load_remote=allowed, dark=dark, cid=body.cid)
        else:
            prepared = safehtml.plain_to_html(body.text or "", dark=dark)
        spam_banner = self._spam_banner()
        if spam_banner is not None:
            self.extra.append(spam_banner)
        if body.security is not None and (body.security.any or body.security.problem):
            self.extra.append(self._security(body.security))
        if prepared.blocked and not allowed:
            self.extra.append(self._remote_banner(prepared))
        elif prepared.trackers:
            self.extra.append(self._note(ngettext("{n} Zählpixel entfernt.", "{n} Zählpixel entfernt.", prepared.trackers)))
        if body.unsubscribe and not body.singly:   # never on one's own newsletter record (bc500c51)
            self.extra.append(self._unsubscribe_banner())
        if body.raw:
            self.extra.append(self._note(_("Diese E-Mail ließ sich nicht zerlegen – hier ihr Quelltext.")))
        # http pictures were tried over https (Olaf, 07.10.): the ones that did not come are counted here, not loaded unencrypted.
        insecure = set()
        note = self._note("")
        note.set_visible(False)
        self.extra.append(note)

        gone = set()

        def failed(uri):
            # Every picture that did not come is left out on the next showing – not only the http ones: a host that does
            # not answer must not leave a grey frame with WebKit's „?“ either (Richard 07.10., card d2d6e332).
            if uri in gone or not uri.startswith(("https://", "http://")):   # not the mail itself (no response)
                return
            gone.add(uri)
            if uri in prepared.upgraded:
                insecure.add(uri)
                note.set_label(ngettext("{n} Bild nicht geladen: unverschlüsselte Verbindung",
                                                          "{n} Bilder nicht geladen: unverschlüsselte Verbindung", len(insecure)))
                note.set_visible(True)
            if not pending:
                pending.append(GLib.timeout_add(FAILED_PAUSE_MS, without_failed))

        def without_failed():
            # Once the failures have come in: the mail again without them – no broken-picture sign (Michelle 07.10.).
            pending.clear()
            if self.view is view_now[0]:
                again = safehtml.prepare(body.html, load_remote=allowed, dark=dark, cid=body.cid, failed=frozenset(gone))
                self.view.show_html(again.html)
            return False
        pending, view_now = [], [None]
        self.view = MailView(self.reader.link, open_network=allowed, on_failed=failed if allowed else None)
        view_now[0] = self.view
        self.view.show_html(prepared.html)
        self.extra.append(self.view)
        files = [(i, a) for i, a in enumerate(body.attachments) if not (a.inline and a.content_id and body.html and
                                                                         ("cid:" + a.content_id.strip("<>")) in body.html)]
        if files:
            flow = Gtk.FlowBox(selection_mode=Gtk.SelectionMode.NONE, css_classes=["limail-attachments"], column_spacing=8, row_spacing=8,
                               max_children_per_line=6, homogeneous=False)
            for index, a in files:
                flow.append(self._attachment(index, a))
            self.extra.append(flow)

    def _security(self, info):
        """Apple's line under the header: the lock (encrypted) and the seal with a check mark (signed), in words."""
        box = Gtk.Box(spacing=6, css_classes=["limail-security"], margin_start=22, margin_end=22, margin_bottom=8)
        bad = (info.signed and not info.signature_ok and not info.unknown_key and not info.unchecked) or (info.encrypted and not info.decrypted)
        if bad:
            box.add_css_class("bad")
        elif info.signed and not info.signature_ok and (info.unchecked or info.unknown_key):
            box.add_css_class("neutral")
        method = {"SMIME": "S/MIME", "PGP": "OpenPGP"}.get(info.kind, "")
        words = []
        if info.encrypted:
            box.append(Gtk.Image(icon_name="limail-lock-symbolic", pixel_size=14))
            words.append(_("Verschlüsselt") if info.decrypted else _("Verschlüsselt – nicht lesbar"))
        if info.signed:
            box.append(Gtk.Image(icon_name="limail-seal-symbolic", pixel_size=14))
            if info.unchecked and not info.signature_ok:
                words.append(_("Signiert – nicht geprüft"))
            elif info.unknown_key and not info.signature_ok:
                words.append(_("Signiert – Schlüssel unbekannt"))
            elif not info.signature_ok:
                words.append(_("Signatur ungültig"))
            elif info.trusted:
                words.append(_("Signiert von {who}", who=info.signer or "?"))
            else:
                words.append(_("Signiert von {who} (nicht bestätigt)", who=info.signer or "?"))
        text = " · ".join(words) + (f" · {method}" if method else "")
        button = Gtk.MenuButton(css_classes=["flat", "limail-link-button"], label=text, halign=Gtk.Align.START)
        details = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, margin_top=10, margin_bottom=10, margin_start=12,
                          margin_end=12, width_request=340)
        lines = []
        if info.problem:
            lines.append(info.problem)
        if info.signed and info.signature_ok and not info.trusted:
            lines.append(_("Der Inhalt ist unverändert, aber keine bekannte Stelle bestätigt, dass der Schlüssel wirklich zu "
                           "{who} gehört.", who=info.signer or "?"))
        if info.signer_cert:
            from .mail import secure
            c = secure.cert_summary(info.signer_cert)
            lines += [_("Ausgestellt für: {value}", value=c["subject"]), _("Ausgestellt von: {value}", value=c["issuer"]),
                      _("Gültig bis: {value}", value=c["until"].strftime("%d.%m.%Y")), _("Fingerabdruck (SHA-256):"), c["fingerprint"]]
        if info.encrypted and info.decrypted:
            lines.append(_("Nur du und die Empfänger können diese E-Mail lesen – auch der Mailserver nicht."))
        for line in lines or [text]:
            details.append(Gtk.Label(label=line, xalign=0, wrap=True, selectable=True, max_width_chars=48))
        button.set_popover(Gtk.Popover(child=details))
        box.append(button)
        return box

    def _note(self, text):
        return Gtk.Label(label=text, xalign=0, css_classes=["limail-head-line"], margin_start=22, margin_bottom=6)

    def _remote_banner(self, prepared):
        box = Gtk.Box(spacing=8, css_classes=["limail-banner"])
        text = _("Entfernte Inhalte wurden blockiert.")
        if prepared.trackers:
            text += " " + ngettext("{n} Zählpixel entfernt.", "{n} Zählpixel entfernt.", prepared.trackers)
        box.append(Gtk.Label(label=text, xalign=0, hexpand=True, wrap=True))
        menu = Gio.Menu()
        menu.append(_("Einmal laden"), "reader.load-once")
        menu.append(_("Immer von {sender} laden", sender=self.mail.header.sender_address), "reader.load-always")
        group = Gio.SimpleActionGroup()
        for name, always in (("load-once", False), ("load-always", True)):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", lambda *_a, always=always: self._load_remote(always))
            group.add_action(action)
        box.insert_action_group("reader", group)
        box.append(Gtk.MenuButton(label=_("Laden"), menu_model=menu, valign=Gtk.Align.CENTER))
        return box

    def _load_remote(self, always):
        self.reader.model.load_remote(self.mail, always)
        self.render()

    def _spam_banner(self):
        """Like Mail on the Mac (card f9219d89): oben in der E-Mail, mit genau einer Taste – Spam im Posteingang („Kein Spam“),
        im Postfach Spam („In Eingang bewegen“), blockierter Absender (zu den Einstellungen)."""
        model, mail = self.reader.model, self.mail
        if model.is_junk(mail):
            text, label, act = _("Diese E-Mail ist Spam."), _("In Eingang bewegen"), lambda: model.junk([mail])
        elif model.spam_marked(mail):
            text, label, act = _("LiMail hält diese E-Mail für Spam."), _("Kein Spam"), lambda: (model.not_spam(mail), self.render())
        elif model.blocked_marked(mail):
            text, label, act = _("Diese E-Mail stammt von einem blockierten Absender."), _("Einstellungen"), self.reader.show_spam_settings
        else:
            return None
        box = Gtk.Box(spacing=8, css_classes=["limail-banner"])
        box.append(Gtk.Label(label=text, xalign=0, hexpand=True, wrap=True))
        button = Gtk.Button(label=label, valign=Gtk.Align.CENTER)
        button.connect("clicked", lambda *_a: act())
        box.append(button)
        return box

    def _unsubscribe_banner(self):
        box = Gtk.Box(spacing=8, css_classes=["limail-banner"])
        # Once done it says so and offers nothing more – no second unsubscribe by mistake (card d26956c4).
        if self.reader.model.is_unsubscribed(self.mail):
            box.append(Gtk.Label(label=_("Von dieser Liste abgemeldet."), xalign=0, hexpand=True, wrap=True))
            return box
        box.append(Gtk.Label(label=_("Diese E-Mail kommt von einer Mailingliste."), xalign=0, hexpand=True, wrap=True))
        button = Gtk.Button(label=_("Abmelden"), valign=Gtk.Align.CENTER)
        button.connect("clicked", lambda *_a: self.reader.unsubscribe(self.mail, self.body))
        box.append(button)
        return box

    def _attachment(self, index, a):
        button = Gtk.Button(css_classes=["flat", "limail-attachment"])
        box = Gtk.Box(spacing=8)
        icon = Gio.content_type_get_symbolic_icon(Gio.content_type_from_mime_type(a.type) or "application/octet-stream")
        box.append(Gtk.Image(gicon=icon, pixel_size=20))
        labels = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        labels.append(Gtk.Label(label=a.name, xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE, max_width_chars=28))
        labels.append(Gtk.Label(label=theme.size_text(a.size), xalign=0, css_classes=["limail-head-line"]))
        box.append(labels)
        button.set_child(box)
        button.set_tooltip_text(_("Öffnen – Rechtsklick: Sichern unter …"))
        button.connect("clicked", lambda *_a: self.reader.open_attachment(self.body, index, a))
        click = Gtk.GestureClick(button=3)
        click.connect("pressed", lambda *_a: self.reader.save_attachment(self.body, index, a))
        button.add_controller(click)
        return button


class Reader(Gtk.Stack):
    def __init__(self, window, model):
        super().__init__(css_classes=["limail-reader"], hexpand=True, transition_type=Gtk.StackTransitionType.CROSSFADE,
                         transition_duration=90)
        self.window, self.model = window, model
        self.empty = Gtk.Label(label=_("Keine E-Mail ausgewählt"), css_classes=["limail-reader-empty"])
        self.add_named(self.empty, "empty")
        self.cards = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.scroller = Gtk.ScrolledWindow(child=self.cards, hscrollbar_policy=Gtk.PolicyType.NEVER, vexpand=True)
        self.add_named(self.scroller, "mail")
        self.mail = None
        self.focused = None

    def show_nothing(self, text=None):
        self.mail = None
        self.empty.set_label(text or _("Keine E-Mail ausgewählt"))
        self.set_visible_child_name("empty")

    def show(self, mail, force=False):
        """The conversation of [mail] (newest first, or oldest with „Neueste E-Mail oben“ off); the chosen, the newest and
        unread ones open, older read ones folded – all open with „Gelesene E-Mails reduzieren“ off (card e12171df)."""
        if not force and self.mail is not None and self.mail.key == mail.key:
            return
        self.mail = mail
        while (child := self.cards.get_first_child()) is not None:
            self.cards.remove(child)
        thread = self.model.conversation(mail) if self.model.by_conversation() else [mail]
        if not any(m.key == mail.key for m in thread):
            thread = [mail] + thread
        thread = thread[:30] if self.model.newest_on_top() else thread[-30:]
        self.focused = None
        newest = max(thread, key=lambda m: m.header.date)
        collapse = self.model.collapse_read()
        for m in thread:
            open_it = not collapse or m.key == mail.key or m is newest or not m.header.seen
            card = Card(self, m, open_it)
            self.cards.append(card)
            if m.key == mail.key:
                self.focused = card
        self.set_visible_child_name("mail")
        self.scroller.get_vadjustment().set_value(0)

    def refresh(self):
        if self.mail is not None:
            fresh = self.model.store.get(*self.mail.key)
            if fresh is None:
                self.show_nothing()
            else:
                self.show(fresh, force=True)

    def focus_card(self, card):
        self.focused = card

    def current(self):
        """The mail the toolbar acts on: the focused card's, else the selected one."""
        return self.focused.mail if self.focused is not None else self.mail

    def current_body(self):
        return self.focused.body if self.focused is not None else None

    def card_menu(self, mail):
        menu = Gio.Menu()
        section = Gio.Menu()
        section.append(_("Antworten"), "win.reply")
        section.append(_("Allen antworten"), "win.reply-all")
        section.append(_("Weiterleiten"), "win.forward")
        section.append(_("Umleiten …"), "win.redirect")   # Mac: E-Mail › Umleiten (card f9219d89)
        menu.append_section(None, section)
        # Like Apple, in the conversation too, not only in the list's menu (Michelle, card 8224053e). The whole
        # conversation is watched, so win.watch on the selected mail is the same as on this card's.
        section = Gio.Menu()
        section.append(_("Nicht mehr benachrichtigen") if self.model.is_watched(mail) else _("Benachrichtige mich"), "win.watch")
        menu.append_section(None, section)
        section = Gio.Menu()
        section.append(_("Termin erstellen …"), "win.make-event")
        section.append(_("Als Notiz teilen …"), "win.share-note")
        section.append(_("Drucken …"), "win.print")
        section.append(_("Sichern unter …"), "win.save-mail")          # Mac: Ablage (card f9219d89)
        section.append(_("Als PDF exportieren …"), "win.export-pdf")
        section.append(_("Quelltext zeigen"), "win.show-source")
        menu.append_section(None, section)
        return menu

    # ---------- links, sender, attachments ----------

    def link(self, uri):
        d = self.model.open_link(uri, self.window.ask_open_link)
        if d is not None:
            self.window.open_compose(d)

    def sender_menu(self, button, mail):
        self.window.sender_popover(button, mail)

    def person_menu(self, widget, mail, address):
        if address.lower() == mail.header.sender_address.lower():
            self.window.sender_popover(widget, mail)
        else:
            self.window.person_popover(widget, mail, address)

    def show_spam_settings(self):
        from .preferences import Preferences
        dialog = Preferences(self.window, self.model)
        dialog.present(self.window)
        dialog.set_visible_page_name("spam")

    def unsubscribe(self, mail, body):
        """Like the Mac: asked first, saying what will happen."""
        dialog = Adw.AlertDialog(heading=_("Von dieser Liste abmelden?"), body=self.model.unsubscribe_what(body))
        dialog.add_response("cancel", _("Abbrechen"))
        dialog.add_response("go", _("Abmelden"))
        dialog.set_default_response("cancel")
        dialog.set_response_appearance("go", Adw.ResponseAppearance.SUGGESTED)

        def answered(_d, response):
            if response == "go":
                self.model.unsubscribe(mail, body, self.window.ask_open_link)
                self.refresh()
        dialog.connect("response", answered)
        dialog.present(self.window)

    def open_attachment(self, body, index, a):
        data = body.bytes(index)
        if data is None:
            return
        safe = "".join(c for c in a.name if c not in "/\\\0") or "anhang"
        folder = Path(tempfile.mkdtemp(dir=private_dir()))
        path = folder / safe
        with open(path, "wb") as f:
            os.fchmod(f.fileno(), 0o600)
            f.write(data)
        # Shown right here (Anhang-Vorschau, card 48c46926) – another app only from its „Teilen“ menu.
        from .quicklook import QuickLook
        QuickLook(self.window, path, a.name, a.type).present(self.window)

    def save_attachment(self, body, index, a):
        data = body.bytes(index)
        if data is None:
            return
        dialog = Gtk.FileDialog(title=_("Anhang sichern"), initial_name=a.name,
                                initial_folder=Gio.File.new_for_path(self.model.downloads_folder()))   # card f9219d89

        def done(d, result):
            try:
                file = d.save_finish(result)
            except GLib.Error:
                return
            file.replace_contents(data, None, False, Gio.FileCreateFlags.REPLACE_DESTINATION, None)
        dialog.save(self.window, None, done)
