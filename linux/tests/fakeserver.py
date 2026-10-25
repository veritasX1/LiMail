"""A small IMAP4rev1 + SMTP server for the tests – in the role GreenMail plays for the Android tests. Only on 127.0.0.1,
only plain text, only invented mails. Enough of the protocols for LiMail: LOGIN, LIST, STATUS, SELECT/EXAMINE, FETCH and
UID FETCH/STORE/COPY/MOVE/EXPUNGE, APPEND, CREATE, SUBSCRIBE, IDLE; SMTP with AUTH PLAIN/LOGIN."""

import base64
import email
import re
import select
import socket
import socketserver
import threading
import time
from email import policy
from email.utils import formatdate, getaddresses


class Message:
    def __init__(self, uid, raw, flags=()):
        self.uid = uid
        self.raw = raw if isinstance(raw, bytes) else raw.encode()
        self.raw = re.sub(rb"(?<!\r)\n", b"\r\n", self.raw)
        self.flags = set(flags)
        self.internal = self._date_of(self.raw) or time.time()

    @staticmethod
    def _date_of(raw):
        """An invented mail "arrived" when its Date header says (the demo's mails from days ago, Nachfassen) – a real
        server's arrival time; without a date header: now. Tests that need them apart set .internal themselves."""
        head = raw.split(b"\r\n\r\n", 1)[0].decode("utf-8", "replace")
        found = re.search(r"(?im)^Date:[ \t]*(.+)$", head)
        try:
            return email.utils.parsedate_to_datetime(found.group(1).strip()).timestamp() if found else None
        except (TypeError, ValueError, IndexError):
            return None


class Box:
    def __init__(self, name, special=None):
        self.name, self.special = name, special
        self.messages = []
        self.uidnext = 1
        self.uidvalidity = 1   # a test may raise it: the mailbox was made anew (Michelle, card 06ad5f68)
        self.listeners = []
        self._modseq = 1

    def modseqs(self):
        """CONDSTORE (card 761bc242): tests change flags straight on the messages, so each message's mod-sequence is
        worked out when asked – it rises for every message whose flags (or presence) differ from the last look."""
        for m in self.messages:
            sig = tuple(sorted(m.flags))
            if getattr(m, "_sig", None) != sig:
                self._modseq += 1
                m._sig, m.modseq = sig, self._modseq
        present = tuple(m.uid for m in self.messages)
        if getattr(self, "_present", None) != present:   # an expunge is a change too
            self._modseq += 1
            self._present = present
        return self._modseq

    def add(self, raw, flags=()):
        m = Message(self.uidnext, raw, flags)
        self.uidnext += 1
        self.messages.append(m)
        for listener in list(self.listeners):
            listener()
        return m


class Account:
    def __init__(self, user, password):
        self.user, self.password = user, password
        self.boxes = {"INBOX": Box("INBOX")}
        for name, special in (("Sent", "\\Sent"), ("Drafts", "\\Drafts"), ("Trash", "\\Trash"), ("Junk", "\\Junk"),
                              ("Archive", "\\Archive")):
            self.boxes[name] = Box(name, special)
        self.lock = threading.RLock()


class World:
    def __init__(self):
        self.accounts = {}
        self.logins = 0
        self.commands = []   # every command as sent ("UID FETCH …"), for tests that count what a sync asks
        self.tokens = {}   # OAuth access token → user (XOAUTH2)
        # Like Stalwart (Michelle 08.10., card 2b1e434b): a moved mail is not in the search index yet.
        self.search_lags = False

    def add_user(self, user, password):
        self.accounts[user.lower()] = Account(user, password)
        return self.accounts[user.lower()]

    def box(self, user, name="INBOX"):
        return self.accounts[user.lower()].boxes[name]


# ---------------- IMAP ----------------

def _q(s):
    if s is None:
        return "NIL"
    return '"' + str(s).replace("\\", "\\\\").replace('"', '\\"') + '"'


def _params(part):
    items = []
    for k, v in part.get_params(header="content-type")[1:] if part.get_params(header="content-type") else []:
        items += [_q(k.upper()), _q(v)]
    return "(" + " ".join(items) + ")" if items else "NIL"


def _structure(part):
    if part.is_multipart():
        return "(" + "".join(_structure(p) for p in part.get_payload()) + f" {_q(part.get_content_subtype().upper())} NIL NIL NIL)"
    main, sub = part.get_content_maintype().upper(), part.get_content_subtype().upper()
    payload = part.get_payload(decode=False) or ""
    size = len(payload.encode() if isinstance(payload, str) else payload)
    enc = _q((part.get("Content-Transfer-Encoding") or "7BIT").upper())
    disp = part.get_content_disposition()
    if disp:
        fname = part.get_filename()
        disposition = f"({_q(disp.upper())} " + (f"({_q('FILENAME')} {_q(fname)})" if fname else "NIL") + ")"
    else:
        disposition = "NIL"
    cid = _q(part.get("Content-ID")) if part.get("Content-ID") else "NIL"
    base = f"{_q(main)} {_q(sub)} {_params(part)} {cid} NIL {enc} {size}"
    if main == "TEXT":
        lines = payload.count("\n") if isinstance(payload, str) else 0
        return f"({base} {lines} NIL {disposition} NIL NIL)"
    return f"({base} NIL {disposition} NIL NIL)"


def _seqset(spec, values):
    """'1:3,5', '4:*' → the chosen numbers from values (sorted)."""
    out = set()
    top = max(values) if values else 0
    for part in spec.split(","):
        if ":" in part:
            a, b = part.split(":")
            a = top if a == "*" else int(a)
            b = top if b == "*" else int(b)
            lo, hi = min(a, b), max(a, b)
            out |= {v for v in values if lo <= v <= hi}
        else:
            v = top if part == "*" else int(part)
            if v in values:
                out.add(v)
    return sorted(out)


class IMAPHandler(socketserver.StreamRequestHandler):
    def setup(self):
        super().setup()
        self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)   # no 40 ms Nagle pauses between lines
        self.account = None
        self.box = None
        self.readonly = True

    def send(self, line):
        self.wfile.write((line + "\r\n").encode() if isinstance(line, str) else line + b"\r\n")
        self.wfile.flush()

    def handle(self):
        self.send("* OK [CAPABILITY IMAP4rev1 IDLE MOVE UIDPLUS CONDSTORE AUTH=XOAUTH2] LiMail test server ready")
        while True:
            line = self.rfile.readline()
            if not line:
                return
            line = line.rstrip(b"\r\n")
            # literal at the end ({n}) – read it right away
            literal = None
            m = re.search(rb"\{(\d+)\+?\}$", line)
            if m:
                if not line.endswith(b"+}"):
                    self.send("+ go ahead")
                literal = self.rfile.read(int(m.group(1)))
                rest = self.rfile.readline().rstrip(b"\r\n")
                line = line[:m.start()] + b"LITERAL" + rest
            try:
                tag, _sp, rest = line.decode("utf-8", "replace").partition(" ")
                command, _sp, args = rest.partition(" ")
                if not self.dispatch(tag, command.upper(), args, literal):
                    return
            except Exception as error:   # report, keep the connection
                self.send(f"{tag} BAD {error}")

    def dispatch(self, tag, command, args, literal):
        world = self.server.world
        world.commands.append(f"{command} {args}")
        if command == "CAPABILITY":
            self.send("* CAPABILITY IMAP4rev1 IDLE MOVE UIDPLUS CONDSTORE AUTH=XOAUTH2")
        elif command == "NOOP":
            pass
        elif command == "LOGOUT":
            self.send("* BYE")
            self.send(f"{tag} OK LOGOUT")
            return False
        elif command == "LOGIN":
            user, password = [x.strip('"') for x in re.findall(r'"[^"]*"|\S+', args)][:2]
            acc = world.accounts.get(user.lower())
            if not acc or acc.password != password:
                self.send(f"{tag} NO [AUTHENTICATIONFAILED] Invalid credentials")
                return True
            world.logins += 1
            self.account = acc
        elif command == "AUTHENTICATE" and args.strip().upper() == "XOAUTH2":
            self.send("+ ")
            line = self.rfile.readline().strip()
            try:
                user, token = _xoauth2(line)
            except Exception:
                user = token = None
            acc = world.accounts.get((user or "").lower())
            if acc is None or world.tokens.get(token) != acc.user:
                self.send("+ eyJzdGF0dXMiOiI0MDEifQ==")
                self.rfile.readline()
                self.send(f"{tag} NO [AUTHENTICATIONFAILED] Invalid credentials")
                return True
            world.logins += 1
            self.account = acc
        elif self.account is None:
            self.send(f"{tag} NO not logged in")
            return True
        elif command == "LIST":
            for box in self.account.boxes.values():
                attrs = ["\\HasNoChildren"] + ([box.special] if box.special else [])
                self.send(f'* LIST ({" ".join(attrs)}) "/" {_q(box.name)}')
        elif command == "LSUB":
            pass
        elif command == "STATUS":
            name = self._name(args)
            box = self.account.boxes.get(name)
            if not box:
                self.send(f"{tag} NO no such mailbox")
                return True
            unseen = sum(1 for m in box.messages if "\\Seen" not in m.flags)
            seq = f" HIGHESTMODSEQ {box.modseqs()}" if "HIGHESTMODSEQ" in args.upper() else ""
            self.send(f"* STATUS {_q(name)} (MESSAGES {len(box.messages)} UNSEEN {unseen} UIDNEXT {box.uidnext} UIDVALIDITY {box.uidvalidity}{seq})")
        elif command in ("SELECT", "EXAMINE"):
            name = self._name(args)
            box = self.account.boxes.get(name)
            if not box:
                self.send(f"{tag} NO no such mailbox")
                return True
            self.box, self.readonly = box, command == "EXAMINE"
            self.send(f"* {len(box.messages)} EXISTS")
            self.send("* 0 RECENT")
            self.send(f"* OK [UIDNEXT {box.uidnext}]")
            self.send("* FLAGS (\\Seen \\Flagged \\Answered \\Deleted \\Draft)")
            self.send(f"{tag} OK [{'READ-ONLY' if self.readonly else 'READ-WRITE'}] {command}")
            return True
        elif command == "CREATE":
            name = self._name(args)
            self.account.boxes.setdefault(name, Box(name))
        elif command == "RENAME":
            old = self._name(args)
            rest = args.strip()[len(_q(old)):] if args.strip().startswith('"') else args.strip().split(None, 1)[1]
            new = self._name(rest)
            boxes = self.account.boxes
            if old not in boxes or old == "INBOX" or new in boxes:
                self.send(f"{tag} NO cannot rename")
                return True
            box = boxes.pop(old)
            box.name = new
            boxes[new] = box
        elif command == "DELETE":
            name = self._name(args)
            if name not in self.account.boxes or name == "INBOX":
                self.send(f"{tag} NO no such mailbox")
                return True
            del self.account.boxes[name]
        elif command in ("SUBSCRIBE", "UNSUBSCRIBE"):
            pass
        elif command == "APPEND":
            name = self._name(args)
            box = self.account.boxes.get(name)
            if not box or literal is None:
                self.send(f"{tag} NO [TRYCREATE] no such mailbox")
                return True
            flags = re.search(r"\(([^)]*)\)", args)
            m = box.add(literal, flags.group(1).split() if flags else ())
            self.send(f"{tag} OK [APPENDUID 1 {m.uid}] APPEND")
            return True
        elif command == "FETCH":
            self.fetch(args, uid=False)
        elif command == "STORE":
            self.store(args, uid=False)
        elif command == "EXPUNGE":
            self.expunge(None)
        elif command == "UID":
            sub, _sp, rest = args.partition(" ")
            sub = sub.upper()
            if sub == "FETCH":
                self.fetch(rest, uid=True)
            elif sub == "STORE":
                self.store(rest, uid=True)
            elif sub in ("COPY", "MOVE"):
                spec, _sp, target = rest.partition(" ")
                dest = self.account.boxes.get(self._name(target))
                if dest is None:
                    self.send(f"{tag} NO [TRYCREATE] no such mailbox")
                    return True
                chosen = [m for m in self.box.messages if m.uid in _seqset(spec, [x.uid for x in self.box.messages])]
                old, new = [], []
                for m in chosen:
                    dest.add(m.raw, m.flags - {"\\Deleted"})
                    old.append(m.uid)
                    new.append(dest.messages[-1].uid)
                    if self.server.world.search_lags:
                        dest.messages[-1].unindexed = True
                if chosen:   # UIDPLUS (RFC 4315): where they went
                    self.send(f"* OK [COPYUID 1 {','.join(map(str, old))} {','.join(map(str, new))}] done")
                if sub == "MOVE":
                    for m in chosen:
                        seq = self.box.messages.index(m) + 1
                        self.box.messages.remove(m)
                        self.send(f"* {seq} EXPUNGE")
            elif sub == "EXPUNGE":
                self.expunge(set(_seqset(rest, [x.uid for x in self.box.messages])))
            elif sub == "SEARCH":
                # Just enough for „Auf dem Server suchen“: [CHARSET UTF-8] TEXT <word> (quoted or literal), case-insensitive.
                # And HEADER <field> "<value>" for „Widerrufen“ (card 2b1e434b): the value anywhere in that header.
                header = re.match(r'HEADER\s+(\S+)\s+"((?:[^"\\]|\\.)*)"', rest, re.I)
                vor = re.match(r'BEFORE\s+(\d{1,2}-[A-Za-z]{3}-\d{4})', rest.strip(), re.I)
                if rest.strip().upper() == "ALL":   # „Papierkorb leeren“ (card f9219d89)
                    hits = [m.uid for m in self.box.messages]
                elif vor:   # „E-Mails endgültig löschen“ nach Zeit: vor diesem Tag angekommen (INTERNALDATE)
                    t_, m_, j_ = vor.group(1).split("-")   # englische Kürzel, unabhängig von der Systemsprache
                    m_ = "jan feb mar apr may jun jul aug sep oct nov dec".split().index(m_.lower()) + 1
                    grenze = time.mktime((int(j_), m_, int(t_), 0, 0, 0, 0, 0, -1))
                    hits = [m.uid for m in self.box.messages if m.internal < grenze]
                elif header:
                    field, value = header.group(1), header.group(2).lower()
                    hits = [m.uid for m in self.box.messages if not getattr(m, "unindexed", False)
                            and value in str(email.message_from_bytes(m.raw).get(field, "")).lower()]
                else:
                    if literal is not None:
                        word = literal.decode("utf-8", "replace")
                    else:
                        m = re.search(r'TEXT\s+"((?:[^"\\]|\\.)*)"', rest, re.I)
                        word = m.group(1) if m else ""
                    hits = [m.uid for m in self.box.messages if word.lower() in m.raw.decode("utf-8", "replace").lower()]
                self.send("* SEARCH" + "".join(f" {u}" for u in hits))
            else:
                self.send(f"{tag} BAD unknown UID command")
                return True
        elif command == "IDLE":
            self.idle(tag)
            return True
        else:
            self.send(f"{tag} BAD unknown command {command}")
            return True
        self.send(f"{tag} OK {command}")
        return True

    @staticmethod
    def _name(args):
        args = args.strip()
        if args.startswith('"'):
            m = re.match(r'"((?:[^"\\]|\\.)*)"', args)
            return re.sub(r"\\(.)", r"\1", m.group(1))
        return args.split()[0]

    def expunge(self, only):
        keep = []
        for i, m in enumerate(list(self.box.messages)):
            if "\\Deleted" in m.flags and (only is None or m.uid in only):
                self.send(f"* {len(keep) + 1} EXPUNGE")
            else:
                keep.append(m)
        self.box.messages = keep

    def store(self, args, uid):
        spec, mode, flags = re.match(r"(\S+)\s+(\S+)\s+\((.*)\)", args).groups()
        values = [m.uid for m in self.box.messages] if uid else list(range(1, len(self.box.messages) + 1))
        chosen = _seqset(spec, values)
        new = set(flags.split())
        for i, m in enumerate(self.box.messages):
            if (m.uid if uid else i + 1) in chosen:
                if mode.upper().startswith("+"):
                    m.flags |= new
                elif mode.upper().startswith("-"):
                    m.flags -= new
                else:
                    m.flags = new
                if not mode.upper().endswith(".SILENT"):
                    self.send(f"* {i + 1} FETCH (UID {m.uid} FLAGS ({' '.join(sorted(m.flags))}))")

    def fetch(self, args, uid):
        spec, _sp, items = args.partition(" ")
        values = [m.uid for m in self.box.messages] if uid else list(range(1, len(self.box.messages) + 1))
        chosen = _seqset(spec, values)
        items_u = items.upper()
        since = re.search(r"\(CHANGEDSINCE (\d+)\)", items, re.IGNORECASE)
        if since:
            self.box.modseqs()
            items = items[:since.start()]
        for i, m in enumerate(self.box.messages):
            if (m.uid if uid else i + 1) not in chosen:
                continue
            if since and m.modseq <= int(since.group(1)):
                continue
            parsed = email.message_from_bytes(m.raw, policy=policy.compat32)
            parts = [f"UID {m.uid}"]
            if "FLAGS" in items_u:
                parts.append(f"FLAGS ({' '.join(sorted(m.flags))})")
            if "RFC822.SIZE" in items_u:
                parts.append(f"RFC822.SIZE {len(m.raw)}")
            if "INTERNALDATE" in items_u:
                # IMAP's month names are English (RFC 3501) – not %b, which follows the locale: once GTK was loaded in
                # the same test run it wrote „Okt“, and the client fell back to the Date header (card 303374c9).
                t = time.gmtime(m.internal)
                month = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split()[t.tm_mon - 1]
                parts.append(f'INTERNALDATE "{t.tm_mday:02d}-{month}-{time.strftime("%Y %H:%M:%S", t)} +0000"')
            if "BODYSTRUCTURE" in items_u:
                parts.append("BODYSTRUCTURE " + _structure(parsed))
            head = " ".join(parts)
            literals = []
            fields = re.search(r"BODY(?:\.PEEK)?\[HEADER\.FIELDS \(([^)]*)\)\]", items, re.IGNORECASE)
            if fields:
                wanted = {f.lower() for f in fields.group(1).split()}
                header_end = m.raw.find(b"\r\n\r\n")
                lines = re.split(rb"\r\n(?![ \t])", m.raw[:header_end])
                chosen_lines = [l for l in lines if l.split(b":", 1)[0].strip().lower().decode() in wanted]
                block = b"\r\n".join(chosen_lines) + b"\r\n\r\n"
                literals.append((f"BODY[HEADER.FIELDS ({fields.group(1).upper()})]", block))
            if re.search(r"BODY(?:\.PEEK)?\[\]", items, re.IGNORECASE):
                literals.append(("BODY[]", m.raw))
                if not re.search(r"\.PEEK", items, re.IGNORECASE) and not self.readonly:
                    m.flags.add("\\Seen")
            out = f"* {i + 1} FETCH ({head}".encode()
            for name, data in literals:
                out += f" {name} {{{len(data)}}}\r\n".encode() + data
            out += b")"
            self.send(out)

    def idle(self, tag):
        self.send("+ idling")
        event = threading.Event()
        box = self.box
        box.listeners.append(event.set)
        try:
            while True:
                if event.is_set():
                    event.clear()
                    self.send(f"* {len(box.messages)} EXISTS")
                # Wait with select, not a socket timeout: after one timeout the socket file refuses every further read
                # at once, and the loop would spin and starve the app under test.
                if not select.select([self.connection], [], [], 0.2)[0]:
                    continue
                line = self.rfile.readline()
                if not line:
                    return
                if line.strip().upper() == b"DONE":
                    break
        finally:
            box.listeners.remove(event.set)
        self.send(f"{tag} OK IDLE done")


def _xoauth2(b64):
    text = base64.b64decode(b64).decode()
    fields = dict(p.split("=", 1) for p in text.split("\x01") if "=" in p)
    return fields["user"], fields["auth"].split(" ", 1)[1]


# ---------------- SMTP ----------------

class SMTPHandler(socketserver.StreamRequestHandler):
    def setup(self):
        super().setup()
        self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

    def send(self, line):
        self.wfile.write((line + "\r\n").encode())
        self.wfile.flush()

    def handle(self):
        world = self.server.world
        self.send("220 limail.test ESMTP test")
        authed, sender, rcpts = False, None, []
        while True:
            line = self.rfile.readline()
            if not line:
                return
            text = line.decode("utf-8", "replace").rstrip("\r\n")
            verb = text.split(" ", 1)[0].upper()
            if verb in ("EHLO", "HELO"):
                self.server.ehlo_names = getattr(self.server, "ehlo_names", []) + [text.split(" ", 1)[1] if " " in text else ""]
                self.wfile.write(b"250-limail.test\r\n250-AUTH PLAIN LOGIN XOAUTH2\r\n250-8BITMIME\r\n250 SMTPUTF8\r\n")
                self.wfile.flush()
            elif verb == "AUTH":
                parts = text.split()
                if parts[1].upper() == "XOAUTH2":
                    data = parts[2] if len(parts) > 2 else (self.send("334 ") or self.rfile.readline().strip().decode())
                    try:
                        user, token = _xoauth2(data)
                    except Exception:
                        user = token = None
                    acc = world.accounts.get((user or "").lower())
                    if acc and world.tokens.get(token) == acc.user:
                        authed = True
                        self.send("235 ok")
                    else:
                        self.send("535 authentication failed")
                    continue
                if parts[1].upper() == "PLAIN":
                    data = parts[2] if len(parts) > 2 else (self.send("334 ") or self.rfile.readline().strip().decode())
                    _z, user, password = base64.b64decode(data).decode().split("\0")
                else:
                    self.send("334 VXNlcm5hbWU6")
                    user = base64.b64decode(self.rfile.readline().strip()).decode()
                    self.send("334 UGFzc3dvcmQ6")
                    password = base64.b64decode(self.rfile.readline().strip()).decode()
                acc = world.accounts.get(user.lower())
                if acc and acc.password == password:
                    authed = True
                    self.send("235 ok")
                else:
                    self.send("535 authentication failed")
            elif verb == "MAIL":
                if not authed:
                    self.send("530 authentication required")
                    continue
                sender, rcpts = re.search(r"<([^>]*)>", text).group(1), []
                self.send("250 ok")
            elif verb == "RCPT":
                address = re.search(r"<([^>]*)>", text).group(1)
                if address.lower().endswith("@limail.test") and address.lower() not in world.accounts:
                    self.send("550 no such user")
                    continue
                rcpts.append(address)
                self.send("250 ok")
            elif verb == "DATA":
                self.send("354 go")
                data = b""
                while True:
                    chunk = self.rfile.readline()
                    if chunk in (b".\r\n", b".\n", b""):
                        break
                    data += chunk[1:] if chunk.startswith(b"..") else chunk
                self.server.sent.append((sender, list(rcpts), data))
                for r in rcpts:
                    acc = world.accounts.get(r.lower())
                    if acc:
                        acc.boxes["INBOX"].add(data)
                self.send("250 queued")
            elif verb == "RSET":
                sender, rcpts = None, []
                self.send("250 ok")
            elif verb == "NOOP":
                self.send("250 ok")
            elif verb == "QUIT":
                self.send("221 bye")
                return
            else:
                self.send("502 not implemented")


class _Server(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True


class FakeMailServer:
    """with FakeMailServer() as s: s.imap_port, s.smtp_port, s.world"""

    def __init__(self):
        self.world = World()
        self.imap = _Server(("127.0.0.1", 0), IMAPHandler)
        self.smtp = _Server(("127.0.0.1", 0), SMTPHandler)
        self.imap.world = self.smtp.world = self.world
        self.smtp.sent = []
        self.imap_port = self.imap.server_address[1]
        self.smtp_port = self.smtp.server_address[1]

    def __enter__(self):
        for s in (self.imap, self.smtp):
            threading.Thread(target=s.serve_forever, daemon=True).start()
        return self

    def __exit__(self, *exc):
        for s in (self.imap, self.smtp):
            s.shutdown()
            s.server_close()

    @property
    def sent(self):
        return self.smtp.sent


def mail(sender, to, subject, text="Hallo", date=None, extra="", message_id=None, html=None, attachment=None):
    """An invented test mail as bytes."""
    from email.message import EmailMessage
    msg = EmailMessage()
    msg["From"] = sender
    msg["To"] = to
    msg["Subject"] = subject
    msg["Date"] = date or formatdate(localtime=True)
    msg["Message-ID"] = message_id or email.utils.make_msgid(domain="limail.test")
    for line in [l for l in extra.split("\n") if l.strip()]:
        k, v = line.split(":", 1)
        msg[k.strip()] = v.strip()
    msg.set_content(text)
    if html:
        msg.add_alternative(html, subtype="html")
    if attachment:
        name, data, kind = attachment
        main, sub = kind.split("/")
        msg.add_attachment(data, maintype=main, subtype=sub, filename=name)
    return msg.as_bytes()


import email.utils  # noqa: E402  (used by mail())
