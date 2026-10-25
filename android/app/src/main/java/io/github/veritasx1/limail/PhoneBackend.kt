package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Account
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.data.Sync
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Discovery
import io.github.veritasx1.limail.mail.LoginFailed
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.ServerSettings
import io.github.veritasx1.limail.ui.Backend
import io.github.veritasx1.limail.ui.SetupResult
import io.github.veritasx1.limail.ui.ManualServers
import io.github.veritasx1.limail.mail.UntrustedServer
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.mail.Draft
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.plain
import io.github.veritasx1.limail.mail.NoConnection
import jakarta.mail.Flags
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import jakarta.mail.MessagingException

/** The real world: the user's mail servers, the encrypted store and the vault. */
/**
 * The editor writes each line as a paragraph; mail programs give paragraphs a gap, so every line would arrive with an
 * empty line after it (card 4d70046d). Apple Mail sends lines as <div>s – so do we; an empty line stays one.
 */
internal fun lines(html: String): String = html
    .replace(Regex("<p>(\\s|<br\\s*/?>)*</p>"), "<div><br></div>")
    .replace(Regex("<p(\\s[^>]*)?>"), "<div$1>")
    .replace("</p>", "</div>")

/** What [PhoneBackend.sync] says when there is no network at all – shown grey, not as an error. */
val OFFLINE: String get() = tr("Offline")

val SERVER_SILENT: String get() = tr("Server nicht erreichbar")

/** „Widerrufen“ without COPYUID: up to ~1.5 s for a server's lagging search index (card 2b1e434b, like backend.py). */
const val UNDO_SEARCH_TRIES = 4
const val UNDO_SEARCH_PAUSE_MS = 500L

/** How long the reading line stays open without use (card 0762c67c) – Gmail drops idle ones after about ten minutes. */
const val READER_IDLE_S = 180L

/** Whether the phone has a network at all (WLAN or mobile, checked by Android) – then a silent server is not „Offline“. */
fun hasNetwork(context: android.content.Context): Boolean = runCatching {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}.getOrDefault(false)

class PhoneBackend(private val store: MailStore, private val vault: Passwords, private val discovery: Discovery = Discovery(),
                   val keychain: io.github.veritasx1.limail.data.Keychain = io.github.veritasx1.limail.data.Keychain(store),
                   private val online: () -> Boolean = { false },
                   /** The open app (card 761bc242): [sync] does the inbox only, the other mailboxes come first in [backfill]. */
                   private val inboxFirst: Boolean = false) : Backend {

    @Volatile private var othersDue = false

    override fun online() = online.invoke()

    /**
     * A mail taken apart for reading; signed or encrypted ones are checked and opened first (card a43b03f3). Certificates
     * from good S/MIME signatures and Autocrypt keys are kept for answering encrypted.
     */
    /** Protected headers (card 035f022c): the real subject goes into the (encrypted) database, so the list shows it. */
    private fun keptSubject(mail: Stored, body: Body): Body {
        body.subject?.takeIf { it != mail.header.subject }?.let { store.setSubject(mail.account, mail.mailbox, mail.header.uid, it) }
        return body
    }

    fun open(raw: ByteArray, sender: String): Body {
        if (sender.isNotBlank()) runCatching {
            jakarta.mail.internet.InternetHeaders(raw.inputStream()).getHeader("Autocrypt", " ")
        }.getOrNull()?.let { keychain.learnAutocrypt(it, sender) }
        if (!io.github.veritasx1.limail.mail.Secure.isSecure(raw)) return Body.parse(raw)
        val (inner, info) = runCatching { io.github.veritasx1.limail.mail.Secure.unwrap(raw, keychain.keys()) }
            .getOrElse { e -> return Body.parse(raw).also { it.security = io.github.veritasx1.limail.mail.Secure.Security(problem = e.message.orEmpty()) } }
        // Not for us: say so instead of showing ciphertext.
        val body = if (info.encrypted && !info.decrypted) Body(info.problem.ifEmpty { tr("Diese E-Mail ist verschlüsselt.") }, null, emptyList())
            else Body.parse(inner)
        body.security = info
        body.subject = info.protectedSubject.ifBlank { null }
        if (sender.isNotBlank()) keychain.learn(info, sender)
        return body
    }

    private val sessions = java.util.concurrent.ConcurrentHashMap<Long, io.github.veritasx1.limail.mail.OAuth.Session>()

    private fun client(account: Account): MailClient {
        val secret = vault.password(account.id) ?: throw LoginFailed(tr("Kein Passwort gesichert"))
        val provider = store.setting("oauth_${account.id}")?.takeIf { it.isNotBlank() }
            ?: return MailClient(account.imap, account.smtp, secret)
        // Signed in with Google/Microsoft (card a6a0b680): the vault holds the refresh token, not a password.
        val session = sessions[account.id]?.takeIf { it.refreshToken == secret } ?: io.github.veritasx1.limail.mail.OAuth.Session(provider, secret,
            config = oauthConfigs[provider] ?: io.github.veritasx1.limail.mail.OAuth.PROVIDERS.getValue(provider),
            client = oauthClients[provider] ?: io.github.veritasx1.limail.mail.OAuth.clients[provider],
            onNewRefresh = { vault.setPassword(account.id, it) }).also { sessions[account.id] = it }
        return MailClient(account.imap, account.smtp, "", token = session::accessToken)
    }

    /** Lines kept open per account (card 0762c67c) – see [MailClient.held]: one for reading, apart from the sync's, and
     *  one for keeping texts after it. Keyed by server and secret, so a changed password or server gets a new one. */
    private class Lines {
        val clients = java.util.concurrent.ConcurrentHashMap<Long, Pair<Int, MailClient>>()
        val closing = java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ScheduledFuture<*>>()
    }
    private val readers = Lines()
    private val markers = Lines()   // „gelesen“ on its own line: its sign-in never holds up the text (card bfd51268)
    private val fillers = Lines()
    private val syncers = Lines()
    private val idle = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "limail-lines").apply { isDaemon = true } }

    /** Runs [block] on the account's line in [lines]; [step] hears when it must sign in first (the screen says so). */
    private fun <T> on(lines: Lines, account: Account, step: (String) -> Unit = {}, fresh: () -> Unit = {}, block: (MailClient) -> T): T {
        val key = java.util.Objects.hash(account.imap, vault.password(account.id))
        val line = lines.clients[account.id]?.takeIf { it.first == key }?.second ?: run {
            lines.clients.remove(account.id)?.second?.release()
            client(account).also { lines.clients[account.id] = key to it }
        }
        lines.closing.remove(account.id)?.cancel(false)
        if (!line.holding) fresh()
        step(if (line.holding) tr("Text wird von {host} geladen …", "host" to account.imap.host)
            else tr("Verbindung zu {host} …", "host" to account.imap.host))
        return try { line.held { block(line) } } finally {
            // Idle for a while (the app closed, nothing opened): the line goes – the next mail signs in again.
            lines.closing[account.id] = idle.schedule({ line.release() }, READER_IDLE_S, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    private fun <T> reading(account: Account, step: (String) -> Unit = {}, block: (MailClient) -> T): T = on(readers, account, step, block = block)

    /** The next few texts for offline reading (card 0762c67c); true = more to come. Quietly stops at a problem. */
    override fun backfill(): Boolean {
        val sync = Sync(store, opener = ::open, client = ::client, log = { android.util.Log.i("LiMail-Abgleich", it) })
        if (othersDue) {   // the other mailboxes, after the inbox is on screen (card 761bc242)
            othersDue = false
            for (account in store.accounts().filter { it.enabled })
                runCatching { on(syncers, account) { sync.account(account, mail = it, scope = Sync.Scope.OTHERS) } }
            return true
        }
        return store.accounts().filter { it.enabled }.any { account ->
            runCatching { on(fillers, account) { sync.backfill(account, it) } > 0 }.getOrDefault(false)
        }
    }

    /** Closes the kept lines now – for the background workers, which end right after. */
    fun close() {
        for (lines in listOf(readers, markers, fillers, syncers)) lines.clients.values.forEach { it.second.release() }
        idle.shutdownNow()
    }

    /** Tests hand in their own provider endpoints and registrations. */
    var oauthConfigs: Map<String, io.github.veritasx1.limail.mail.OAuth.Config> = emptyMap()
    var oauthClients: Map<String, io.github.veritasx1.limail.mail.OAuth.Client> = emptyMap()

    override fun addOAuthAccount(provider: String, name: String, email: String, tokens: io.github.veritasx1.limail.mail.OAuth.Tokens): SetupResult {
        if (store.accounts().any { it.email.equals(email, ignoreCase = true) }) return SetupResult.Problem(tr("Dieser Account ist schon eingerichtet."))
        val refresh = tokens.refresh ?: return SetupResult.Problem(tr("Der Anbieter hat keine dauerhafte Anmeldung erlaubt. Bitte versuche es erneut."))
        val settings = discovery.find(email) ?: io.github.veritasx1.limail.mail.Providers.all.first {
            it.name == (if (provider == io.github.veritasx1.limail.mail.OAuth.GOOGLE) "Gmail" else "Outlook")
        }.settings(email, ServerSettings.Source.MX)
        try {
            MailClient(settings.imap, settings.smtp, "", token = { tokens.access }).verify()
        } catch (e: UntrustedServer) {
            return SetupResult.Untrusted(e)
        } catch (e: LoginFailed) {
            return SetupResult.Problem(tr("Der Mailserver hat die Anmeldung abgelehnt. Ist IMAP für dieses Konto eingeschaltet?"))
        } catch (e: MessagingException) {
            return SetupResult.Problem(tr("Keine Verbindung zu {host}.", "host" to settings.imap.host))
        }
        val id = store.addAccount(name.ifBlank { email.substringBefore('@') }, email, settings.imap, settings.smtp)
        store.setSetting("oauth_$id", provider)
        vault.setPassword(id, refresh)
        return SetupResult.Added(id)
    }

    /** Actions done without a connection, in order; stops at the first that still can't reach the server.
     *  [client]: the one [sync] keeps connected for the account. */
    private fun replay(account: Account, client: MailClient) {
        val waiting = store.pending(account.id)
        if (waiting.isEmpty()) return
        client.connected { replayWith(client, account, waiting) }
    }

    private fun replayWith(client: MailClient, account: Account, waiting: List<io.github.veritasx1.limail.data.MailStore.Pending>) {
        for (p in waiting) {
            try {
                when (p.kind) {
                    "bewegen" -> if (p.target == null) client.delete(p.mailbox, p.uid) else client.move(p.mailbox, p.uid, p.target)
                    "gelesen" -> client.setFlag(p.mailbox, p.uid, Flags.Flag.SEEN, p.on)
                    "markiert" -> client.setFlag(p.mailbox, p.uid, Flags.Flag.FLAGGED, p.on)
                }
            } catch (e: Exception) {
                // A kept line that broke meanwhile (card 761bc242) is „later“ too: held() tries again on a fresh one.
                if (later(e) || client.lineBroke(e)) throw e
                // The mail is gone on the server meanwhile, or similar: nothing more to do for this one.
            }
            store.done(p.id)
            if (p.kind == "bewegen") store.removeStandIn(account.id, p.id)   // the sync right after brings the real one
        }
    }

    /** Not reachable, or not the server we know (a foreign network): nothing was done – keep it for later. */
    private fun later(e: Throwable) = e is UntrustedServer || NoConnection.isCause(e) || NoConnection.isForeignServer(e)

    /** Runs [action] on the server; without a connection it is kept and done on the next sync. */
    private fun orLater(account: Account, mail: Stored, kind: String, target: String?, on: Boolean,
                        queued: (Long) -> Unit = {}, action: () -> Unit): String? = try {
        action(); null
    } catch (e: Exception) {
        if (!later(e)) throw e
        queued(store.queueAction(account.id, mail.mailbox, mail.header.uid, kind, target, on))
        null
    }

    /** New unread inbox mails found by the last [sync] (with their preview lines) – for the notifications. */
    var arrived: List<Stored> = emptyList()
        private set

    override fun sync(onInbox: () -> Unit): String? {
        val sync = Sync(store, opener = ::open, client = ::client, log = { android.util.Log.i("LiMail-Abgleich", it) })
        val found = mutableListOf<Stored>()
        var unreachable = 0
        val problems = store.accounts().filter { it.enabled }.mapNotNull { account ->
            try {
                // Card 761bc242: on a line kept open between syncs (signing in took 0.8–5.9 s at Gmail each time), one
                // sign-in for replay and sync together (card e6cda92e). The first command after a new line includes it.
                val start = System.nanoTime()
                found += on(syncers, account, fresh = { android.util.Log.i("LiMail-Abgleich", "Konto ${account.id} neue Leitung") }) { client ->
                    replay(account, client)  // first what was done offline – otherwise the server's old state would undo it here
                    sync.account(account, mail = client, onInbox = onInbox, scope = if (inboxFirst) Sync.Scope.INBOX else Sync.Scope.ALL).newInInbox
                }
                android.util.Log.i("LiMail-Abgleich", "Konto ${account.id} mit Leitung ${(System.nanoTime() - start) / 1_000_000} ms")
                null
            } catch (e: LoginFailed) {
                tr("{account}: Benutzername oder Passwort falsch", "account" to account.label)
            } catch (e: UntrustedServer) {
                // Usually a foreign network answering at a home server's address; nothing was sent to it.
                tr("{account}: Server nicht erreichbar (fremdes Netz?)", "account" to account.label)
            } catch (e: MessagingException) {
                if (NoConnection.isForeignServer(e)) tr("{account}: Server nicht erreichbar (fremdes Netz?)", "account" to account.label)
                else { unreachable++; tr("{account}: Keine Verbindung zum Server", "account" to account.label) }
            }
        }
        arrived = found
        if (inboxFirst) othersDue = true
        // Rules may have put forwards into the Postausgang: off they go now.
        if (store.outbox().isNotEmpty()) runCatching { io.github.veritasx1.limail.data.Outbox.flush(store, this) }
        // Simply no network: iOS says a calm grey „Offline“ – red stays for real problems (card 9d60c389). With a network
        // but a silent server (down, or its brake drops us) it says so instead (Michelle 07.10., card e6cda92e).
        if (problems.isNotEmpty() && unreachable == problems.size) return if (online()) SERVER_SILENT else OFFLINE
        return problems.joinToString("\n").ifEmpty { null }
    }

    /**
     * The mail to read – never a dead end (Olaf 06.10.: „Mail konnte nicht geladen werden … das darf uns nicht passieren“):
     * kept on the phone → at once, without any network. Otherwise fetched (big ones text-first) and kept. Problems come
     * as exceptions with a reason: NoConnection, LoginFailed, MailGone – the screen explains them and tries again.
     */
    override fun body(mail: Stored, step: (String) -> Unit): Body? {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return null
        store.raw(account.id, mail.mailbox, mail.header.uid)?.let { return keptSubject(mail, open(it, mail.header.fromAddress)) }
        try {
            if (mail.header.size > io.github.veritasx1.limail.data.Sync.OFFLINE_MAX_BYTES)
                return reading(account, step) { it.textOnly(mail.mailbox, mail.header.uid) } ?: throw io.github.veritasx1.limail.mail.MailGone()
            val raw = reading(account, step) { it.raw(mail.mailbox, mail.header.uid) } ?: throw io.github.veritasx1.limail.mail.MailGone()
            store.putRaw(account.id, mail.mailbox, mail.header.uid, raw)
            return keptSubject(mail, open(raw, mail.header.fromAddress))
        } catch (e: MessagingException) {
            if (NoConnection.isCause(e) || NoConnection.isForeignServer(e)) throw NoConnection(e)
            throw e
        } catch (e: UntrustedServer) {
            throw NoConnection(e, tr("Unter der Adresse von {host} hat sich ein fremder Server gemeldet (anderes Netz?).", "host" to account.imap.host))
        }
    }

    /** All of a big mail, attachments included – when one of them is tapped. */
    override fun full(mail: Stored): Body? {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return null
        val raw = reading(account) { it.raw(mail.mailbox, mail.header.uid) } ?: throw io.github.veritasx1.limail.mail.MailGone()
        return open(raw, mail.header.fromAddress)
    }

    override fun setSeen(mail: Stored, seen: Boolean) {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return
        store.setSeen(mail.account, mail.mailbox, mail.header.uid, seen)
        if (mail.header.uid < 0) return   // a stand-in (moved offline): the server knows it under its real place only
        orLater(account, mail, "gelesen", null, seen) { on(markers, account) { it.setFlag(mail.mailbox, mail.header.uid, Flags.Flag.SEEN, seen) } }
    }

    override fun move(mail: Stored, target: String?): String? {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return null
        if (mail.header.uid < 0) return moveStandIn(mail, target)
        return try {
            orLater(account, mail, "bewegen", target, false, queued = { id -> if (target != null) store.placeStandIn(mail, target, id) }) {
                if (target == null) client(account).delete(mail.mailbox, mail.header.uid)
                else rememberMoved(account.id, mail.mailbox, target, client(account).move(mail.mailbox, mail.header.uid, target))
            }
        } catch (e: MessagingException) {
            tr("Die E-Mail konnte nicht bewegt werden: {reason}", "reason" to e.plain())
        }
    }

    override fun searchServer(text: String, boxes: List<Pair<Long, String>>): Pair<List<Triple<Long, String, Long>>, Int> {
        val hits = mutableListOf<Triple<Long, String, Long>>()
        var fetched = 0
        for ((account, mailbox) in boxes) {
            val a = store.accounts().firstOrNull { it.id == account } ?: continue
            val client = client(a)
            val found = client.searchServer(mailbox, text)
            val known = store.list(listOf(account to mailbox), limit = Int.MAX_VALUE).map { it.header.uid }.toSet()
            val missing = found.filter { it !in known }
            if (missing.isNotEmpty()) {
                val headers = client.headersByUid(mailbox, missing)
                store.putHeaders(account, mailbox, headers)
                fetched += headers.size
                val byUid = headers.associateBy { it.uid }
                for ((uid, raw) in client.raws(mailbox, missing)) {   // whole: a preview, and readable offline
                    store.putRaw(account, mailbox, uid, raw)
                    runCatching { open(raw, byUid[uid]?.fromAddress.orEmpty()).preview() }.getOrNull()?.let { store.setPreview(account, mailbox, uid, it) }
                }
            }
            hits += found.map { Triple(account, mailbox, it) }
        }
        return hits to fetched
    }

    override fun loadOlder(account: Long, mailbox: String, limit: Int): Int {
        val a = store.accounts().firstOrNull { it.id == account } ?: return 0
        val oldest = store.oldestUid(account, mailbox) ?: return 0
        val headers = client(a).olderHeaders(mailbox, oldest, limit)
        store.putHeaders(account, mailbox, headers)
        if (headers.size < limit) store.setSetting("vollstaendig_${account}_$mailbox", "1")
        return headers.size
    }

    /** Many at once (card 060c36a4): per account and mailbox one connection and one UID MOVE. Offline: each waits as a
     *  pending move with its stand-in, exactly like a single one. */
    override fun moveMany(mails: List<Stored>, target: String?): String? {
        val (standIns, real) = mails.partition { it.header.uid < 0 }
        standIns.forEach { moveStandIn(it, target) }
        for ((key, group) in real.groupBy { it.account to it.mailbox }) {
            val account = store.accounts().firstOrNull { it.id == key.first } ?: continue
            try {
                val moved = client(account).moveMany(key.second, group.map { it.header.uid }, target)
                if (target != null) rememberMoved(account.id, key.second, target, moved)
            } catch (e: Exception) {
                if (!later(e)) return tr("Die E-Mails konnten nicht bewegt werden: {reason}", "reason" to ((e as? MessagingException)?.plain() ?: e.message.orEmpty()))
                for (m in group) {
                    val id = store.queueAction(account.id, m.mailbox, m.header.uid, "bewegen", target, false)
                    if (target != null) store.placeStandIn(m, target, id)
                }
            }
        }
        return null
    }

    /** (account, mailbox, old uid) → (target, new uid) from the server's COPYUID, for „Widerrufen“ (card 2b1e434b). */
    private val movedTo = java.util.LinkedHashMap<Triple<Long, String, Long>, Pair<String, Long>>()

    private fun rememberMoved(account: Long, mailbox: String, target: String, moved: Map<Long, Long>) = synchronized(movedTo) {
        moved.forEach { (old, new) -> movedTo[Triple(account, mailbox, old)] = target to new }
        while (movedTo.size > 500) movedTo.remove(movedTo.keys.first())   // only the last moves matter
    }

    /** Where [mail] is now in [target]: the server said it when moving (COPYUID); else by its Message-ID – a few tries,
     *  a server's search index may lag behind a move (Stalwart, Michelle 08.10.). */
    private fun newUid(client: io.github.veritasx1.limail.mail.MailClient, mail: Stored, target: String): Long? {
        val said = synchronized(movedTo) { movedTo.remove(Triple(mail.account, mail.mailbox, mail.header.uid)) }
        if (said != null && said.first == target) return said.second
        val id = mail.header.messageId ?: return null
        repeat(UNDO_SEARCH_TRIES) { attempt ->
            client.findMessage(target, id)?.let { return it }
            if (attempt + 1 < UNDO_SEARCH_TRIES) Thread.sleep(UNDO_SEARCH_PAUSE_MS)
        }
        return null
    }

    /** Widerrufen (card 2b1e434b, twin of backend.py undo_move): a move still waiting for a connection is simply taken back;
     *  else the mail is found at its new place by its Message-ID and comes home at once (in the list too). */
    override fun undoMove(moves: List<Pair<Stored, String>>): String? {
        for ((accountId, group) in moves.groupBy { it.first.account }) {
            val account = store.accounts().firstOrNull { it.id == accountId } ?: continue
            val waiting = store.pending(accountId).filter { it.kind == "bewegen" }.associateBy { it.mailbox to it.uid }
            val online = group.filter { (mail, target) ->
                val p = waiting[mail.mailbox to mail.header.uid]
                if (p != null && p.target == target) {
                    moveStandIn(mail.copy(mailbox = target, header = mail.header.copy(uid = -p.id)), mail.mailbox)
                    false
                } else true
            }
            if (online.isEmpty()) continue
            try {
                val client = client(account)
                val problem = client.connected {
                    for ((mail, target) in online) {
                        val id = mail.header.messageId
                        val uid = newUid(client, mail, target)
                            ?: return@connected tr("„{subject}“ lässt sich nicht widerrufen – die E-Mail ist nicht mehr dort.", "subject" to mail.header.subject)
                        val back = client.move(target, uid, mail.mailbox)
                        store.removeMail(accountId, target, uid)   // in case the sync had brought it there already
                        (back[uid] ?: id?.let { client.findMessage(mail.mailbox, it) })?.let { home ->
                            store.putHeaders(accountId, mail.mailbox, listOf(mail.header.copy(uid = home)))
                            store.setPreview(accountId, mail.mailbox, home, mail.preview)
                        }
                    }
                    null
                }
                if (problem != null) return problem
            } catch (e: Exception) {
                if (later(e)) return tr("Widerrufen geht nur mit Verbindung zum Server.")
                return tr("Die E-Mail konnte nicht bewegt werden: {reason}", "reason" to ((e as? MessagingException)?.plain() ?: e.message.orEmpty()))
            }
        }
        return null
    }

    /** A stand-in moved again before the sync: only the pending move changes – back home it is simply undone. */
    private fun moveStandIn(mail: Stored, target: String?): String? {
        val pending = store.pendingAction(-mail.header.uid) ?: return null
        when (target) {
            pending.mailbox -> { store.done(pending.id); store.restore(mail, pending) }
            null -> { store.retarget(pending.id, null); store.removeStandIn(mail.account, pending.id) }
            else -> {
                val text = store.keptTextOf(mail)
                store.retarget(pending.id, target); store.removeStandIn(mail.account, pending.id); store.placeStandIn(mail, target, pending.id, text)
            }
        }
        return null
    }

    override fun setFlagged(mail: Stored, flagged: Boolean): String? {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return null
        if (mail.header.uid < 0) return null   // a stand-in: kept here only until the sync
        return try {
            orLater(account, mail, "markiert", null, flagged) { client(account).setFlag(mail.mailbox, mail.header.uid, Flags.Flag.FLAGGED, flagged) }
        } catch (e: MessagingException) {
            tr("Die Markierung konnte nicht gesichert werden: {reason}", "reason" to e.plain())
        }
    }

    /** The mail as MIME – for sending, and (with lenient addresses) for the Entwürfe mailbox. */
    private fun message(client: MailClient, account: Account, draft: Draft, to: List<InternetAddress>, cc: List<InternetAddress>,
                        bcc: List<InternetAddress>) = client.newMessage().apply {
        setFrom(InternetAddress(account.email, account.name, "UTF-8"))
        if (to.isNotEmpty()) setRecipients(Message.RecipientType.TO, to.toTypedArray())
        if (cc.isNotEmpty()) setRecipients(Message.RecipientType.CC, cc.toTypedArray())
        if (bcc.isNotEmpty()) setRecipients(Message.RecipientType.BCC, bcc.toTypedArray())
        setSubject(draft.subject, "UTF-8")
        // Formatted: text and HTML side by side (multipart/alternative), so every mail program shows something good.
        fun textPart(): jakarta.mail.internet.MimeBodyPart = jakarta.mail.internet.MimeBodyPart().apply {
            if (draft.html == null) setText(draft.text, "UTF-8")
            else setContent(jakarta.mail.internet.MimeMultipart("alternative").apply {
                addBodyPart(jakarta.mail.internet.MimeBodyPart().apply { setText(draft.text, "UTF-8") })
                addBodyPart(jakarta.mail.internet.MimeBodyPart().apply {
                    setText("<!doctype html><html><body>" + lines(draft.html) + "</body></html>", "UTF-8", "html")
                })
            })
        }
        if (draft.files.isEmpty()) { if (draft.html == null) setText(draft.text, "UTF-8") else setContent(textPart().content as jakarta.mail.Multipart) }
        else setContent(jakarta.mail.internet.MimeMultipart().apply {
            addBodyPart(textPart())
            for (f in draft.files) {
                val bytes = store.attachment(f.id) ?: continue
                addBodyPart(jakarta.mail.internet.MimeBodyPart().apply {
                    dataHandler = jakarta.activation.DataHandler(jakarta.mail.util.ByteArrayDataSource(bytes, f.type.ifBlank { "application/octet-stream" }))
                    fileName = jakarta.mail.internet.MimeUtility.encodeText(f.name, "UTF-8", null)
                    disposition = jakarta.mail.Part.ATTACHMENT
                })
            }
        })
        sentDate = java.util.Date()
        draft.inReplyTo?.let { setHeader("In-Reply-To", it) }
        if (draft.references.isNotEmpty()) setHeader("References", draft.references.joinToString(" "))
    }

    override fun oneClickUnsubscribe(url: String): String? = try {
        val connection = (java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 15_000; readTimeout = 15_000; instanceFollowRedirects = false
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            // Nothing about the user beyond what the link itself carries: no cookies, a plain agent.
            setRequestProperty("User-Agent", "LiMail")
        }
        connection.outputStream.use { it.write("List-Unsubscribe=One-Click".toByteArray()) }
        val code = connection.responseCode
        connection.disconnect()
        if (code in 200..299 || code in 300..399) null else tr("Die Liste hat die Abmeldung abgelehnt (Fehler {code}).", "code" to code)
    } catch (e: java.io.IOException) {
        tr("Abmelden ging gerade nicht – keine Verbindung.")
    }

    override fun createMailbox(account: Long, name: String): String? {
        val a = store.accounts().firstOrNull { it.id == account } ?: return tr("Kein Account")
        return try {
            client(a).createMailbox(name); null
        } catch (e: MessagingException) {
            tr("Das Postfach konnte nicht angelegt werden: {reason}", "reason" to e.plain())
        }
    }

    override fun renameMailbox(account: Long, name: String, newName: String): String? {
        val a = store.accounts().firstOrNull { it.id == account } ?: return tr("Kein Account")
        return try {
            client(a).renameMailbox(name, newName); null
        } catch (e: MessagingException) {
            tr("Das Postfach konnte nicht umbenannt werden: {reason}", "reason" to e.plain())
        }
    }

    override fun deleteUids(account: Long, mailbox: String, uids: List<Long>?): String? {
        if (uids != null && uids.isEmpty()) return null
        val a = store.accounts().firstOrNull { it.id == account } ?: return tr("Kein Account")
        return try {
            client(a).deleteUids(mailbox, uids).forEach { store.removeMail(account, mailbox, it) }; null
        } catch (e: MessagingException) {
            tr("Die E-Mails konnten nicht gelöscht werden: {reason}", "reason" to e.plain())
        }
    }

    override fun setSpamKeyword(mail: Stored, spam: Boolean) {
        val a = store.accounts().firstOrNull { it.id == mail.account } ?: return
        if (mail.header.uid < 0) return
        runCatching {
            val c = client(a)
            c.setKeyword(mail.mailbox, mail.header.uid, if (spam) "\$Junk" else "\$NotJunk", true)
            c.setKeyword(mail.mailbox, mail.header.uid, if (spam) "\$NotJunk" else "\$Junk", false)
        }
    }

    override fun deleteMailbox(account: Long, name: String): String? {
        val a = store.accounts().firstOrNull { it.id == account } ?: return tr("Kein Account")
        return try {
            client(a).deleteMailbox(name); null
        } catch (e: MessagingException) {
            tr("Das Postfach konnte nicht gelöscht werden: {reason}", "reason" to e.plain())
        }
    }

    override fun saveDraft(draft: Draft): String? {
        val account = store.accounts().firstOrNull { it.id == draft.account } ?: return tr("Kein Account")
        val drafts = store.mailboxOf(account.id, Mailbox.Role.DRAFTS)
            ?: return tr("Dieser Account hat kein Postfach „Entwürfe“.")
        // A half-typed address is fine in a draft: keep what parses, the rest stays in the text field next time.
        fun loose(list: String) = list.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { runCatching { InternetAddress(it, false) }.getOrNull() }
        val client = client(account)
        return try {
            client.append(drafts, message(client, account, draft, loose(draft.to), loose(draft.cc), loose(draft.bcc)), Flags.Flag.DRAFT, Flags.Flag.SEEN)
            draft.saved?.let { old -> runCatching { client.delete(old.mailbox, old.header.uid) } }  // the newer copy replaces it
            null
        } catch (e: LoginFailed) {
            tr("Benutzername oder Passwort falsch.")
        } catch (e: MessagingException) {
            tr("Der Entwurf konnte nicht gesichert werden: {reason}", "reason" to e.plain())
        }
    }

    override fun setFlagColor(mail: Stored, color: Int): String? {
        val account = store.accounts().firstOrNull { it.id == mail.account } ?: return null
        return try {
            orLater(account, mail, "markiert", null, true) { client(account).setFlagColor(mail.mailbox, mail.header.uid, color) }
        } catch (e: MessagingException) {
            tr("Die Markierung konnte nicht gesichert werden: {reason}", "reason" to e.plain())
        }
    }

    override fun send(draft: Draft): String? {
        val account = store.accounts().firstOrNull { it.id == draft.account } ?: return tr("Kein Account")
        val (to, cc, bcc) = draft.recipients().getOrElse { return it.message }
        val client = client(account)
        if (draft.raw.isNotEmpty()) {
            // A newsletter mail: built already, sent byte for byte; the Bcc line never travels.
            val raw = store.attachment(draft.raw) ?: return null
            if (draft.copyOnly) {
                // The record of a newsletter sent one by one (card bc500c51): only into "Gesendet", never over SMTP.
                val sent = store.mailboxOf(account.id, Mailbox.Role.SENT)
                return try {
                    if (sent != null) client.append(sent, jakarta.mail.internet.MimeMessage(jakarta.mail.Session.getInstance(java.util.Properties()),
                        raw.inputStream()), jakarta.mail.Flags.Flag.SEEN)
                    store.removeAttachment(draft.raw); null
                } catch (e: MessagingException) {
                    if (NoConnection.isCause(e) || NoConnection.isForeignServer(e)) throw NoConnection(e)
                    tr("Die E-Mail konnte nicht gesendet werden: {reason}", "reason" to e.plain())
                }
            }
            val text = String(raw, Charsets.ISO_8859_1)
            val head = text.substringBefore("\r\n\r\n"); val body = text.substring(head.length)
            val wire = head.split(Regex("\r\n(?![ \t])")).filter { !it.lowercase().startsWith("bcc:") }.joinToString("\r\n") + body
            val sentBox = if (draft.noCopy) null else store.mailboxOf(account.id, Mailbox.Role.SENT)
            return try {
                client.sendRaw(wire.toByteArray(Charsets.ISO_8859_1), to + cc + bcc, sentBox, bcc.joinToString(", ") { it.address }.ifEmpty { null })
                store.removeAttachment(draft.raw); null
            } catch (e: LoginFailed) {
                tr("Benutzername oder Passwort falsch.")
            } catch (e: MessagingException) {
                if (NoConnection.isCause(e) || NoConnection.isForeignServer(e)) throw NoConnection(e)
                tr("Die E-Mail konnte nicht gesendet werden: {reason}", "reason" to e.plain())
            }
        }
        val message = message(client, account, draft, to, cc, bcc)
        val sent = store.mailboxOf(account.id, Mailbox.Role.SENT)
        keychain.autocryptHeader(account)?.let { message.setHeader("Autocrypt", jakarta.mail.internet.MimeUtility.fold("Autocrypt: ".length, it)) }
        val protectedRaw = if ((draft.sign || draft.encrypt) && keychain.enabled) {
            message.saveChanges()
            val out = java.io.ByteArrayOutputStream()
            message.writeTo(out, arrayOf("Bcc"))  // Bcc never goes over the wire (and so never into the signed/encrypted copy)
            try {
                keychain.protect(out.toByteArray(), account.id, draft.sign, draft.encrypt, (to + cc + bcc).map { it.address })
            } catch (e: io.github.veritasx1.limail.mail.Secure.SecureError) {
                return e.message
            }
        } else null
        return try {
            if (protectedRaw != null) client.sendRaw(protectedRaw, to + cc + bcc, sent, bcc.joinToString(", ") { it.toString() }.ifEmpty { null })
            else client.send(message, sent)
            draft.answers?.let { runCatching { client.setFlag(it.mailbox, it.header.uid, Flags.Flag.ANSWERED, true) } }
            draft.forwards?.let { runCatching { client.setKeyword(it.mailbox, it.header.uid, MailClient.FORWARDED, true) } }
            draft.saved?.let { runCatching { client.delete(it.mailbox, it.header.uid) } }  // sent: the draft is done
            draft.files.forEach { store.removeAttachment(it.id) }  // out: the waiting copies go
            null
        } catch (e: LoginFailed) {
            tr("Benutzername oder Passwort falsch.")
        } catch (e: UntrustedServer) {
            tr("Das Zertifikat von {host} hat sich geändert. Die E-Mail wurde nicht gesendet.", "host" to e.host)
        } catch (e: MessagingException) {
            if (NoConnection.isForeignServer(e)) throw NoConnection(e, tr("Unter der Adresse von {host} hat sich ein fremder Server gemeldet (anderes Netz?). Nichts wurde gesendet.", "host" to account.smtp.host))
            if (NoConnection.isCause(e)) throw NoConnection(e)  // the Postausgang keeps it and tries again
            tr("Die E-Mail konnte nicht gesendet werden: {reason}", "reason" to e.plain())
        }
    }

    override fun addAccount(name: String, email: String, password: String, manual: ManualServers?,
                            trusted: Map<String, String>): SetupResult {
        if (store.accounts().any { it.email.equals(email, ignoreCase = true) }) return SetupResult.Problem(tr("Dieser Account ist schon eingerichtet."))
        val candidates: List<ServerSettings> = if (manual != null) listOf(manualSettings(manual, email)) else {
            val found = discovery.find(email)
            if (found?.oauthOnly == true) return SetupResult.Problem(tr("Dieser Anbieter erlaubt die Anmeldung mit Passwort nicht mehr."))
            listOfNotNull(found) + if (found == null) discovery.guesses(email) else emptyList()
        }
        var reachedNone = true
        var problem = tr("Die Server für diese Adresse wurden nicht gefunden.")
        for (found in candidates) {
            val settings = found.copy(imap = found.imap.copy(pin = trusted[found.imap.host]), smtp = found.smtp.copy(pin = trusted[found.smtp.host]))
            try {
                MailClient(settings.imap, settings.smtp, password).verify()
                val id = store.addAccount(name, email, settings.imap, settings.smtp)
                vault.setPassword(id, password)
                return SetupResult.Added(id)
            } catch (e: UntrustedServer) {
                return SetupResult.Untrusted(e)
            } catch (e: LoginFailed) {
                // The server was right, the password not: no point in trying guesses after this.
                return SetupResult.Problem(if (settings.appPassword) tr("Anmeldung abgelehnt. Brauchst du ein App-Passwort?")
                    else tr("Benutzername oder Passwort falsch."))
            } catch (e: MessagingException) {
                if (found.source != ServerSettings.Source.GUESS) reachedNone = false
                problem = tr("Keine Verbindung zu {host}.", "host" to settings.imap.host)
            }
        }
        // Nothing known and no guess answered: ask for the servers, like Apple's manual form.
        return if (manual == null && reachedNone) SetupResult.NeedsServers else SetupResult.Problem(problem)
    }

    companion object {
        /** "host" or "host:port"; 143/587 mean STARTTLS, everything else TLS from the start (993/465 by default). */
        fun manualSettings(manual: ManualServers, email: String): ServerSettings {
            fun server(text: String, tls: Int, starttls: Int): Server {
                val host = text.trim().substringBefore(':')
                val port = text.trim().substringAfter(':', "").toIntOrNull() ?: tls
                return Server(host, port, if (port == starttls) Security.STARTTLS else Security.SSL, email)
            }
            return ServerSettings(server(manual.incoming, 993, 143), server(manual.outgoing, 465, 587), ServerSettings.Source.GUESS)
        }
    }
}
