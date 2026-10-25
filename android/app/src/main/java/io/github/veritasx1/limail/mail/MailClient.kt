package io.github.veritasx1.limail.mail

import jakarta.mail.AuthenticationFailedException
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.Store
import jakarta.mail.UIDFolder
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.eclipse.angus.mail.imap.IMAPFolder
import java.util.Properties

/** One mail as the list shows it (card ba83cec1) – the body is loaded only when opened. */
/**
 * A mail whose Message-ID gives nothing away (card e87da5a5): Jakarta's own asks InetAddress.getLocalHost() – a network
 * lookup (crashes on the main thread) that also puts the phone's name into every mail. Ours: random, with the sender's
 * domain, like Apple's.
 */
class PrivateMimeMessage(session: jakarta.mail.Session) : MimeMessage(session) {
    override fun updateMessageID() {
        val domain = (from?.firstOrNull() as? InternetAddress)?.address?.substringAfter('@', "")?.takeIf { it.isNotBlank() } ?: "limail.invalid"
        setHeader("Message-ID", "<" + java.util.UUID.randomUUID().toString().uppercase() + "@" + domain + ">")
    }
}

data class Header(
    val uid: Long,
    val messageId: String?,
    val from: String,
    val fromAddress: String,
    val to: List<String>,
    val subject: String,
    val date: Long,
    val seen: Boolean,
    val flagged: Boolean,
    val answered: Boolean,
    val size: Int,
    /** Cc addresses (filter "Kopie an mich"). */
    val cc: List<String> = emptyList(),
    /** Has real attachments – known from the server's BODYSTRUCTURE, without loading the mail (paperclip, filter). */
    val attachments: Boolean = false,
    /** The conversation it belongs to (card 41202ed2): the first Message-ID of its References, else what it answers, else its own. */
    val thread: String? = null,
    /** Flag colour (card 97fb02dd), Apple's numbering: 0 red, 1 orange, 2 yellow, 3 green, 4 blue, 5 purple, 6 grey. */
    val flagColor: Int = 0,
    /** Posteingang mit Kategorien (card 961b209e): what the rules in [Category] make of it. */
    val category: Category = Category.PRIMARY,
    /** Every Message-ID it refers to (References, In-Reply-To) – not kept; the store finds the conversation by any it knows
     *  (card d863895f: a mail whose References were cut lost the first one and stood alone). */
    val related: List<String> = emptyList(),
    /** Keyword \$Forwarded, as Apple Mail and Thunderbird set it (card ba83cec1). */
    val forwarded: Boolean = false,
)

/** A mailbox on the server with its role (Apple shows Inbox, Drafts, Sent … with their own names and symbols). */
data class Mailbox(val name: String, val role: Role, val unread: Int, val total: Int,
                   /** Only a view of mails that live elsewhere – Gmail's „Alle Nachrichten“, „Wichtig“, „Markiert“ (\All,
                    *  \Important, \Flagged): synced seldom (card 761bc242). Known from LIST only, not kept. */
                   val virtual: Boolean = false) {
    enum class Role { INBOX, DRAFTS, SENT, JUNK, TRASH, ARCHIVE, OTHER }
}

class LoginFailed(message: String) : Exception(message)

/** The mail is no longer on the server (deleted or moved elsewhere). */
class MailGone : Exception("mail gone")

/** The server could not be reached at all (no network, no DNS, timeout) – unlike a refusal, this is worth trying again later. */
class NoConnection(cause: Throwable, val reason: String? = null) : Exception(cause.message, cause) {
    companion object {
        fun isCause(e: Throwable): Boolean = generateSequence(e) { it.cause }.any {
            it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException ||
                it is java.net.NoRouteToHostException || it is java.net.SocketException
        }

        /** A server answered, but not with the certificate we know – e.g. a home server's address on a foreign network.
         *  Nothing is sent to it; trying again later is safe, because every attempt checks the certificate again. */
        fun isForeignServer(e: Throwable): Boolean = generateSequence(e) { it.cause }.any {
            it is javax.net.ssl.SSLHandshakeException || it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException
        }
    }
}

/**
 * Talks IMAP and SMTP with the user's own servers (Jakarta Mail). Nothing else: no proxy, no push
 * service, no LiMail server. Blocking calls – run them off the main thread.
 */
class MailClient(private val imap: Server, private val smtp: Server, private val password: String,
                 /** Signed in with Google/Microsoft (card a6a0b680): gives a fresh access token – then XOAUTH2 instead of the password. */
                 private val token: (() -> String)? = null) {

    /** The password, or the OAuth access token (asked for at each connection; it renews itself shortly before it runs out). */
    private fun secret(): String = token?.let {
        try { it() } catch (e: OAuth.OAuthError) { throw LoginFailed(e.message ?: "") }
    } ?: password

    private val imapTrust = Trust.Recording(imap.pin)
    private val smtpTrust = Trust.Recording(smtp.pin)

    private fun properties(): Properties = Properties().apply {
        fun put(protocol: String, server: Server, trust: Trust.Recording) {
            put("mail.$protocol.host", server.host)
            put("mail.$protocol.port", server.port.toString())
            put("mail.$protocol.connectiontimeout", "15000")
            put("mail.$protocol.timeout", "30000")
            put("mail.$protocol.writetimeout", "30000")
            if (server.security != Security.PLAIN) {
                // Certificates are always checked – by the phone's authorities, or against the one the user
                // trusted (then the name in it does not matter: it is exactly that certificate).
                put("mail.$protocol.ssl.socketFactory", Trust.socketFactory(trust))
                put("mail.$protocol.ssl.checkserveridentity", (server.pin == null).toString())
                // STARTTLS is required, never optional.
                if (server.security == Security.STARTTLS) put("mail.$protocol.starttls.required", "true")
            }
        }
        put("imaps", imap, imapTrust); put("imap", imap, imapTrust)
        put("smtps", smtp, smtpTrust); put("smtp", smtp, smtpTrust)
        put("mail.smtp.auth", "true"); put("mail.smtps.auth", "true")
        // EHLO without the phone's name – servers write it into every mail's „Received“ line (card e87da5a5).
        put("mail.smtp.localhost", "[127.0.0.1]"); put("mail.smtps.localhost", "[127.0.0.1]")
        if (token != null) listOf("imap", "imaps", "smtp", "smtps").forEach { put("mail.$it.auth.mechanisms", "XOAUTH2") }
        // Tell the server which features we use; QRESYNC/CONDSTORE are switched on when offered.
        put("mail.imap.partialfetch", "false"); put("mail.imaps.partialfetch", "false")
        // Fetching a mail (previews, opening it) never marks it read by itself – LiMail sets \Seen on purpose.
        put("mail.imap.peek", "true"); put("mail.imaps.peek", "true")
    }

    private val session: Session by lazy { Session.getInstance(properties()) }

    private fun imapProtocol() = if (imap.security == Security.SSL) "imaps" else "imap"
    private fun smtpProtocol() = if (smtp.security == Security.SSL) "smtps" else "smtp"

    /** The connection [connected] keeps open – then [store] uses it instead of signing in again. */
    @Volatile private var shared: Store? = null
    /** Inside [connected]: commands use [shared] (or open a new one once it broke) instead of one sign-in each. */
    @Volatile private var keeping = false

    /**
     * One sign-in for a whole run of commands (a sync): without it every command opened its own connection – six
     * logins per 15-minute check, over 2,000 a day on the test server (07.10.). Nested calls just use the open one.
     * Signs in at once, so a wrong password fails before the first command. One thread per instance: nothing here
     * locks. Never call [idle] inside – it would hold the kept connection for as long as it waits.
     */
    fun <T> connected(block: () -> T): T {
        if (keeping) return block()
        shared = open()
        keeping = true
        return try { block() } finally {
            keeping = false
            shared?.let { runCatching { it.close() } }
            shared = null
        }
    }

    /**
     * The reader's line (card 0762c67c): stays open between commands while the app is open, like Apple's – opening a
     * mail is then one FETCH instead of TLS and sign-in (≈ 3.6 s at Gmail). A line kept long may have been closed by
     * the server meanwhile: then once more on a fresh one (reading and flags are safe to repeat). [release] closes it.
     */
    @Synchronized fun <T> held(block: () -> T): T {
        val reused = shared != null
        // Signed in at once, like [connected]: a wrong password fails before the first command, not as its answer.
        if (!reused) shared = open()
        keeping = true
        return try { block() } catch (e: Exception) {
            if (reused && dropped(e)) block() else throw e
        }
    }

    /** Whether [held] has a line open now – otherwise the next command signs in first. */
    val holding: Boolean get() = shared != null

    /** Closes what [held] kept open (the app is idle). */
    @Synchronized fun release() {
        keeping = false
        shared?.let { runCatching { it.close() } }
        shared = null
    }

    /** Opens the store (or uses the one [connected] keeps); a wrong password becomes [LoginFailed] so the sheet can say exactly that. */
    fun <T> store(block: (Store) -> T): T {
        if (keeping) {
            // The kept one broke before: sign in once more, then keep that (card e6cda92e).
            val store = shared ?: open().also { shared = it }
            return try { block(store) } catch (e: Exception) {
                // Card e6cda92e: the line dropped mid-sync. Not retried (a move or append might have gone through);
                // the next command signs in once and the rest of the sync keeps that. No isConnected() per command:
                // each one costs a NOOP.
                if (dropped(e)) { shared = null; runCatching { store.close() } }
                throw e
            }
        }
        val store = open()
        return try { block(store) } finally { runCatching { store.close() } }
    }

    /** Whether [e] says the line broke (not the server's answer) – then nothing was done, it can be tried again. */
    fun lineBroke(e: Throwable) = dropped(e)

    /** A broken line, as Jakarta reports it – IllegalStateException is its "Not connected" once the store closed. */
    private fun dropped(e: Throwable) = generateSequence(e) { it.cause }.any {
        it is jakarta.mail.StoreClosedException || it is jakarta.mail.FolderClosedException || it is IllegalStateException ||
            it is org.eclipse.angus.mail.iap.ConnectionException || it is java.io.IOException
    }

    private fun open(): Store {
        val store = session.getStore(imapProtocol())
        try {
            store.connect(imap.host, imap.port, imap.username, secret())
        } catch (e: AuthenticationFailedException) {
            throw LoginFailed(e.message ?: "")
        } catch (e: MessagingException) {
            imapTrust.rejected?.let { throw UntrustedServer(imap.host, it) }
            throw e
        }
        return store
    }

    /** Checks both servers like Apple's "Weiter" in Add Account: sign in to IMAP and SMTP, send nothing. */
    fun verify() {
        store { }
        val transport = session.getTransport(smtpProtocol())
        try {
            transport.connect(smtp.host, smtp.port, smtp.username, secret())
        } catch (e: AuthenticationFailedException) {
            throw LoginFailed(e.message ?: "")
        } catch (e: MessagingException) {
            smtpTrust.rejected?.let { throw UntrustedServer(smtp.host, it) }
            throw e
        } finally {
            runCatching { transport.close() }
        }
    }

    /** Every mailbox with its counts: LIST, then the STATUS of all of them in one round trip ([statuses]). */
    fun mailboxes(): List<Mailbox> = connected {
        val (names, status) = overview(emptyList())
        names.map { b -> status[b.name]?.let { b.copy(unread = it.unread, total = it.total) } ?: b }
    }

    /**
     * One mailbox's STATUS (card 761bc242). [counts] changes with every new, gone or read mail – per mailbox, also at
     * Gmail, whose HIGHESTMODSEQ ([modseq], 0 without CONDSTORE) counts for the whole account (Michelle 24.10.).
     */
    data class BoxStatus(val total: Int, val unread: Int, val uidNext: Long, val uidValidity: Long, val modseq: Long) {
        val counts: String get() = "$total/$unread/$uidNext/$uidValidity"
    }

    /** Why the last [overview]/[statuses] got no STATUS for a mailbox: „NO [NONEXISTENT]“ and the like (for the log). */
    @Volatile var statusProblems: Map<String, String> = emptyMap()
        private set

    /** The STATUS of several mailboxes in one round trip – see [overview]. */
    fun statuses(names: List<String>): Map<String, BoxStatus> = if (names.isEmpty()) emptyMap() else pipelined(false, names).second

    /**
     * Which mailboxes there are (LIST) and the STATUS of the [known] ones – all in one round trip (card 761bc242: one
     * after the other took ≈ 250 ms each at Gmail). A mailbox new since then gets its STATUS in a second one.
     */
    fun overview(known: List<String>): Pair<List<Mailbox>, Map<String, BoxStatus>> = connected {
        val (listed, status) = pipelined(true, known)
        val missing = listed!!.map { it.name }.filter { it !in status }
        listed to (if (missing.isEmpty()) status else status + statuses(missing))
    }

    /** Sends LIST (when [list]) and a STATUS for each of [names] at once, then reads the answers (pipelining). A mailbox
     *  the server refuses is left out. */
    private fun pipelined(list: Boolean, names: List<String>): Pair<List<Mailbox>?, Map<String, BoxStatus>> = store { store ->
        val condstore = (store as? org.eclipse.angus.mail.imap.IMAPStore)?.hasCapability("CONDSTORE") == true
        val items = if (condstore) "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY HIGHESTMODSEQ)" else "(MESSAGES UNSEEN UIDNEXT UIDVALIDITY)"
        @Suppress("UNCHECKED_CAST")
        (store.getFolder("INBOX") as IMAPFolder).doCommand { p ->
            val open = mutableSetOf<String>()
            val tagOf = HashMap<String, String>()
            if (list) open += p.writeCommand("LIST", org.eclipse.angus.mail.iap.Argument().apply { writeString(""); writeString("*") })
            // Names as Angus writes them: plain UTF-8 once the server switched it on (Gmail offers UTF8=ACCEPT), modified
            // UTF-7 otherwise – encoding them always made Gmail answer NO for „[Gmail]/Entwürfe“ (Michelle 24.10.).
            val utf8 = p.supportsUtf8()
            for (name in names) open += p.writeCommand("STATUS", org.eclipse.angus.mail.iap.Argument().apply {
                if (utf8) writeString(name, Charsets.UTF_8) else writeString(org.eclipse.angus.mail.imap.protocol.BASE64MailboxEncoder.encode(name))
                writeAtom(items)
            }).also { tagOf[it] = name }
            val problems = HashMap<String, String>()
            // The answer names the mailbox as on the wire or decoded – „[Gmail]/Entwürfe“ is „[Gmail]/Entw&APw-rfe“ there,
            // and was never matched (Michelle 24.10.: „kein STATUS“ on every sync). Both are looked up.
            val wanted = names.toSet()
            val wire = names.associateBy { org.eclipse.angus.mail.imap.protocol.BASE64MailboxEncoder.encode(it) }
            fun nameOf(m: String) = if (m in wanted) m else wire[m] ?: wire[org.eclipse.angus.mail.imap.protocol.BASE64MailboxEncoder.encode(m)]
                ?: org.eclipse.angus.mail.imap.protocol.BASE64MailboxDecoder.decode(m).takeIf { it in wanted } ?: m
            val boxes = if (list) mutableListOf<Mailbox>() else null
            val out = HashMap<String, BoxStatus>()
            while (open.isNotEmpty()) {
                val r = p.readResponse()
                if (r.isTagged) {
                    open.remove(r.tag)
                    // Why a mailbox got no STATUS – the answer and its code only (the rest names the mailbox).
                    if (!r.isOK) tagOf[r.tag]?.let { problems[it] = (if (r.isNO) "NO" else if (r.isBAD) "BAD" else "?") +
                        (Regex("^\\s*(\\[[^]]*])").find(r.rest)?.groupValues?.get(1)?.let { c -> " $c" } ?: "") }
                    continue
                }
                if (r !is org.eclipse.angus.mail.imap.protocol.IMAPResponse) continue
                if (r.keyEquals("STATUS")) {
                    val st = org.eclipse.angus.mail.imap.protocol.Status(r)
                    out[nameOf(st.mbox)] = BoxStatus(st.total, st.unseen, st.uidnext, st.uidvalidity, maxOf(st.highestmodseq, 0))
                } else if (r.keyEquals("LIST") && boxes != null) {
                    val info = org.eclipse.angus.mail.imap.protocol.ListInfo(r)
                    val attrs = info.attrs.toSet()
                    if (info.canOpen) boxes += Mailbox(info.name, role(info.name, attrs), 0, 0,
                        virtual = attrs.any { it.equals("\\All", true) || it.equals("\\Important", true) || it.equals("\\Flagged", true) })
                }
            }
            statusProblems = problems
            boxes to out
        } as Pair<List<Mailbox>?, Map<String, BoxStatus>>
    }

    /** Flags changed since [modseq] (CONDSTORE: UID FETCH 1:* (FLAGS) (CHANGEDSINCE …)) – usually none, a few bytes. */
    fun changedSince(mailbox: String, modseq: Long): List<FlagState> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            changedSinceOn(folder, modseq)
        } finally {
            folder.close(false)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun changedSinceOn(folder: IMAPFolder, modseq: Long): List<FlagState> = folder.doCommand { p ->
        val answers = p.command("UID FETCH 1:* (UID FLAGS) (CHANGEDSINCE $modseq)", null)
        p.handleResult(answers.last())
        answers.filterIsInstance<org.eclipse.angus.mail.imap.protocol.FetchResponse>().mapNotNull { r ->
            val uid = r.getItem(org.eclipse.angus.mail.imap.protocol.UID::class.java)?.uid ?: return@mapNotNull null
            flagState(uid, r.getItem(org.eclipse.angus.mail.imap.protocol.FLAGS::class.java) ?: Flags())
        }
    } as List<FlagState>

    private fun flagState(folder: IMAPFolder, m: Message) = flagState(folder.getUID(m), m.flags)

    private fun flagState(uid: Long, flags: Flags): FlagState {
        val user = flags.userFlags.toSet()
        return FlagState(uid, flags.contains(Flags.Flag.SEEN), flags.contains(Flags.Flag.FLAGGED), flags.contains(Flags.Flag.ANSWERED),
            user.any { it.equals(FORWARDED, ignoreCase = true) },
            COLOR_BITS.withIndex().sumOf { (i, k) -> if (k in user) 1 shl i else 0 }.coerceIn(0, 6))
    }

    /** The newest [limit] mails of a mailbox, newest first. */
    fun headers(mailbox: String, limit: Int = 200): List<Header> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val count = folder.messageCount
            if (count == 0) return@store emptyList()
            val messages = folder.getMessages(maxOf(1, count - limit + 1), count)
            folder.fetch(messages, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.SIZE); add(UIDFolder.FetchProfileItem.UID)
                add(FetchProfile.Item.CONTENT_INFO)  // BODYSTRUCTURE: attachments yes/no, no bodies
                add("References"); add("In-Reply-To"); add("Subject")  // which conversation
                add("List-Unsubscribe"); add("List-Id"); add("Precedence"); add("Auto-Submitted")  // which category
            })
            messages.map { header(folder, it) }.sortedWith(compareByDescending<Header> { it.date }.thenByDescending { it.uid })
        } finally {
            folder.close(false)
        }
    }

    /** Ältere E-Mails nachladen (card c26feba4): the [limit] mails just older than [belowUid], newest first – first only the
     *  UIDs below (cheap even for big mailboxes), then those headers. Twin of Ubuntu's older_headers. */
    fun olderHeaders(mailbox: String, belowUid: Long, limit: Int = 200): List<Header> = store { store ->
        if (belowUid <= 1) return@store emptyList()
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val all = folder.getMessagesByUID(1, belowUid - 1)
            folder.fetch(all, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
            val chosen = all.filter { folder.getUID(it) < belowUid }.sortedBy { folder.getUID(it) }.takeLast(limit).toTypedArray()
            if (chosen.isEmpty()) return@store emptyList()
            folder.fetch(chosen, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.SIZE); add(UIDFolder.FetchProfileItem.UID)
                add(FetchProfile.Item.CONTENT_INFO)
                add("References"); add("In-Reply-To"); add("Subject")
                add("List-Unsubscribe"); add("List-Id"); add("Precedence"); add("Auto-Submitted")
            })
            chosen.map { header(folder, it) }.sortedWith(compareByDescending<Header> { it.date }.thenByDescending { it.uid })
        } finally {
            folder.close(false)
        }
    }

    /** „Auf dem Server suchen“ (card c26feba4): UIDs of mails holding every word (subject, sender or text), at most [limit]. */
    fun searchServer(mailbox: String, text: String, limit: Int = 200): List<Long> = store { store ->
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return@store emptyList()
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val term = jakarta.mail.search.AndTerm(words.map { w ->
                jakarta.mail.search.OrTerm(arrayOf(jakarta.mail.search.SubjectTerm(w), jakarta.mail.search.FromStringTerm(w), jakarta.mail.search.BodyTerm(w)))
            }.toTypedArray<jakarta.mail.search.SearchTerm>())
            folder.search(term).map { folder.getUID(it) }.sorted().takeLast(limit)
        } finally {
            folder.close(false)
        }
    }

    /**
     * Only new mails came (card 761bc242): they follow the [oldTotal] known ones, so their headers come in ONE fetch by
     * position – no UID lookup first (Gmail ≈ 250 ms per command). UIDs below [uidNext] are left out, in case one went
     * meanwhile. Flags changed elsewhere are asked after the list shows the new rows ([changedSince]).
     */
    fun arrivedSince(mailbox: String, oldTotal: Int, uidNext: Long): List<Header> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val count = folder.messageCount
            if (count <= oldTotal) return@store emptyList()
            val messages = folder.getMessages(oldTotal + 1, count)
            folder.fetch(messages, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.SIZE); add(UIDFolder.FetchProfileItem.UID)
                add(FetchProfile.Item.CONTENT_INFO)
                add("References"); add("In-Reply-To"); add("Subject")
                add("List-Unsubscribe"); add("List-Id"); add("Precedence"); add("Auto-Submitted")
            })
            messages.filter { folder.getUID(it) >= uidNext }.map { header(folder, it) }
                .sortedWith(compareByDescending<Header> { it.date }.thenByDescending { it.uid })
        } finally {
            folder.close(false)
        }
    }

    /** Headers of these UIDs (the server search's hits that are not here yet). */
    fun headersByUid(mailbox: String, uids: List<Long>): List<Header> = if (uids.isEmpty()) emptyList() else store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val messages = folder.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
            folder.fetch(messages, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.SIZE); add(UIDFolder.FetchProfileItem.UID)
                add(FetchProfile.Item.CONTENT_INFO)
                add("References"); add("In-Reply-To"); add("Subject")
                add("List-Unsubscribe"); add("List-Id"); add("Precedence"); add("Auto-Submitted")
            })
            messages.map { header(folder, it) }
        } finally {
            folder.close(false)
        }
    }

    /** What a mail's flags say now – for mails the phone already knows, without fetching their headers again. */
    data class FlagState(val uid: Long, val seen: Boolean, val flagged: Boolean, val answered: Boolean, val forwarded: Boolean, val flagColor: Int)

    /**
     * A sync's look at a mailbox (card 4da1fc23: pulling took ≈ 4 s for one short mail): UID and flags of the newest
     * [limit] mails – a few bytes each – and whole headers (envelope, structure, list lines) only for UIDs not in
     * [known]. Before, all [limit] headers came again on every sync, in every mailbox. One SELECT for both.
     */
    fun changes(mailbox: String, limit: Int, known: Set<Long>): Pair<List<FlagState>, List<Header>> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val count = folder.messageCount
            if (count == 0) return@store emptyList<FlagState>() to emptyList()
            val messages = folder.getMessages(maxOf(1, count - limit + 1), count)
            folder.fetch(messages, FetchProfile().apply { add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            val states = messages.map { flagState(folder, it) }
            val fresh = messages.filter { folder.getUID(it) !in known }.toTypedArray()
            if (fresh.isNotEmpty()) folder.fetch(fresh, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.SIZE)
                add(FetchProfile.Item.CONTENT_INFO)
                add("References"); add("In-Reply-To"); add("Subject")
                add("List-Unsubscribe"); add("List-Id"); add("Precedence"); add("Auto-Submitted")
            })
            states to fresh.map { header(folder, it) }.sortedWith(compareByDescending<Header> { it.date }.thenByDescending { it.uid })
        } finally {
            folder.close(false)
        }
    }

    /** The whole mail (MIME) by UID – parsed by [Body] for reading. */
    fun raw(mailbox: String, uid: Long): ByteArray? = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            val message = folder.getMessageByUID(uid) ?: return@store null
            java.io.ByteArrayOutputStream().also { message.writeTo(it) }.toByteArray()
        } finally {
            folder.close(false)
        }
    }

    /** A big mail's text without its attachments: Jakarta Mail fetches each MIME part only when read, so the
     *  attachments stay on the server until they are opened. */
    fun textOnly(mailbox: String, uid: Long): Body? = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            folder.getMessageByUID(uid)?.let { Body.textFirst(it) }
        } finally {
            folder.close(false)
        }
    }

    /** Several whole mails in one connection (previews after a sync). */
    fun raws(mailbox: String, uids: List<Long>): Map<Long, ByteArray> = if (uids.isEmpty()) emptyMap() else store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            folder.getMessagesByUID(uids.toLongArray()).filterNotNull().associate { message ->
                folder.getUID(message) to java.io.ByteArrayOutputStream().also { message.writeTo(it) }.toByteArray()
            }
        } finally {
            folder.close(false)
        }
    }

    fun setFlag(mailbox: String, uid: Long, flag: Flags.Flag, on: Boolean) = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            val m = folder.getMessageByUID(uid) ?: return@store
            m.setFlag(flag, on)
            // Unflagged: the colour goes too, or an old one comes back with the next flag (Michelle 07.10., card 97fb02dd).
            if (flag == Flags.Flag.FLAGGED && !on) COLOR_BITS.forEach { m.setFlags(Flags(it), false) }
        } finally {
            folder.close(false)
        }
    }

    /** A keyword such as \$Forwarded (card ba83cec1). */
    fun setKeyword(mailbox: String, uid: Long, keyword: String, on: Boolean) = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            folder.getMessageByUID(uid)?.setFlags(Flags(keyword), on)
        } finally {
            folder.close(false)
        }
    }

    /** Flag in a colour (keywords as Apple sets them) – also sets \Flagged. */
    fun setFlagColor(mailbox: String, uid: Long, color: Int) = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            val m = folder.getMessageByUID(uid) ?: return@store
            COLOR_BITS.forEachIndexed { i, k -> m.setFlags(Flags(k), (color shr i) and 1 == 1) }
            m.setFlag(Flags.Flag.FLAGGED, true)
        } finally {
            folder.close(false)
        }
    }

    /** Moves a mail to another mailbox (IMAP MOVE where the server has it, else copy + delete). Returns {old uid: new uid}
     *  from the server's COPYUID – empty when it does not say; „Widerrufen“ finds the mail by it (card 2b1e434b). */
    fun move(mailbox: String, uid: Long, target: String): Map<Long, Long> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            val message = folder.getMessageByUID(uid) ?: return@store emptyMap()
            moveWithUids(store, folder, arrayOf(message), target)
        } finally {
            folder.close(true)
        }
    }

    /** MOVE (or COPY + \Deleted) with UIDPLUS: the new UIDs as the server tells them (twin of client.py _copyuid). */
    private fun moveWithUids(store: Store, folder: IMAPFolder, messages: Array<Message>, target: String): Map<Long, Long> {
        val old = messages.map { folder.getUID(it) }
        val to = store.getFolder(target)
        val new = if ((store as org.eclipse.angus.mail.imap.IMAPStore).hasCapability("MOVE")) folder.moveUIDMessages(messages, to)
            else folder.copyUIDMessages(messages, to).also { folder.setFlags(messages, Flags(Flags.Flag.DELETED), true) }
        return old.zip(new.orEmpty().toList()).mapNotNull { (o, n) -> n?.let { o to it.uid } }.toMap()
    }

    /** UID of the mail with exactly this Message-ID in [mailbox] (the newest of several), or null – „Widerrufen“ finds a moved
     *  mail at its new place this way (card 2b1e434b; twin of client.py find_message). */
    fun findMessage(mailbox: String, messageId: String): Long? = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        try {
            // SEARCH HEADER matches parts too – only the exact Message-ID counts.
            folder.search(jakarta.mail.search.HeaderTerm("Message-ID", messageId))
                .filter { (it as? MimeMessage)?.messageID?.trim() == messageId }
                .maxOfOrNull { folder.getUID(it) }
        } finally {
            folder.close(false)
        }
    }

    /** Several mails of one mailbox at once, over one connection (UID MOVE with a set) – card 060c36a4; null = delete for good. */
    fun moveMany(mailbox: String, uids: List<Long>, target: String?): Map<Long, Long> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            val messages = folder.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
            if (messages.isEmpty()) return@store emptyMap()
            if (target == null) { folder.setFlags(messages, Flags(Flags.Flag.DELETED), true); emptyMap() }
            else moveWithUids(store, folder, messages, target)
        } finally {
            folder.close(true)
        }
    }

    /** „Alle löschen“ / „Gelöschte E-Mails entfernen“ (card f9219d89): [uids] for good, null = everything in [mailbox]. Which
     *  ones are old enough only LiMail knows (card 06ad5f68), so never by the server's date. Returns the deleted UIDs. */
    fun deleteUids(mailbox: String, uids: List<Long>?): List<Long> = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            val messages = (if (uids == null) folder.messages else folder.getMessagesByUID(uids.toLongArray())).filterNotNull().toTypedArray()
            if (messages.isEmpty()) return@store emptyList()
            val gone = messages.map { folder.getUID(it) }
            folder.setFlags(messages, Flags(Flags.Flag.DELETED), true)
            gone
        } finally {
            folder.close(true)  // expunge
        }
    }

    /** Deletes for good (only from the trash, as Apple does). */
    fun delete(mailbox: String, uid: Long) = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_WRITE)
        try {
            folder.getMessageByUID(uid)?.setFlag(Flags.Flag.DELETED, true)
        } finally {
            folder.close(true)  // expunge
        }
    }

    /** Sends and, like Apple, keeps a copy in the Sent mailbox (unless the server does that itself). */
    fun send(message: MimeMessage, sentMailbox: String?) {
        message.saveChanges()
        val transport = session.getTransport(smtpProtocol())
        try {
            transport.connect(smtp.host, smtp.port, smtp.username, secret())
            transport.sendMessage(message, message.allRecipients)
        } catch (e: AuthenticationFailedException) {
            throw LoginFailed(e.message ?: "")
        } catch (e: MessagingException) {
            smtpTrust.rejected?.let { throw UntrustedServer(smtp.host, it) }
            throw e
        } finally {
            runCatching { transport.close() }
        }
        // The mail is out. A failing copy into "Gesendet" must not look like a failed send (it would go twice).
        if (sentMailbox != null) runCatching {
            store { store ->
                val folder = store.getFolder(sentMailbox)
                message.setFlag(Flags.Flag.SEEN, true)
                folder.appendMessages(arrayOf(message))
            }
        }
    }

    /**
     * Sends finished bytes – signed or encrypted mails must leave exactly as they were made (no re-encoding).
     * [bcc]: the Bcc line for the own copy in "Gesendet" only; it never goes over the wire.
     */
    fun sendRaw(raw: ByteArray, recipients: List<InternetAddress>, sentMailbox: String?, bcc: String? = null) {
        val message = MimeMessage(session, raw.inputStream())
        val transport = session.getTransport(smtpProtocol())
        try {
            transport.connect(smtp.host, smtp.port, smtp.username, secret())
            transport.sendMessage(message, recipients.toTypedArray())
        } catch (e: AuthenticationFailedException) {
            throw LoginFailed(e.message ?: "")
        } catch (e: MessagingException) {
            smtpTrust.rejected?.let { throw UntrustedServer(smtp.host, it) }
            throw e
        } finally {
            runCatching { transport.close() }
        }
        if (sentMailbox != null) runCatching {
            val copy = if (bcc.isNullOrBlank()) message else MimeMessage(session, ("Bcc: $bcc\r\n").toByteArray().plus(raw).inputStream())
            store { store ->
                copy.setFlag(Flags.Flag.SEEN, true)
                store.getFolder(sentMailbox).appendMessages(arrayOf(copy))
            }
        }
    }

    /**
     * Push (card 5da3fb2d): waits on the server for new mail (IMAP IDLE) and calls [onNew] when some arrives. Returns
     * when [running] turns false or the connection ends (the caller reconnects). Every [refreshMinutes] the wait is
     * renewed, as servers end an IDLE after about 30 minutes. Its own connection: never inside [connected].
     */
    fun idle(mailbox: String, running: () -> Boolean, refreshMinutes: Long = 20, onWaiting: (wake: () -> Unit) -> Unit = {},
             onNew: () -> Unit) = store { store ->
        val folder = store.getFolder(mailbox) as IMAPFolder
        folder.open(Folder.READ_ONLY)
        // [wake] ends the running IDLE from another thread (any command does); with [running] false the loop then stops.
        onWaiting { runCatching { folder.messageCount } }
        folder.addMessageCountListener(object : jakarta.mail.event.MessageCountAdapter() {
            override fun messagesAdded(e: jakarta.mail.event.MessageCountEvent) = onNew()
        })
        val renew = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        // Any other command on the folder ends the running IDLE; the loop then starts a fresh one.
        renew.scheduleWithFixedDelay({ runCatching { folder.messageCount } }, refreshMinutes, refreshMinutes, java.util.concurrent.TimeUnit.MINUTES)
        try {
            while (running() && folder.isOpen) folder.idle()
        } finally {
            renew.shutdownNow()
            runCatching { folder.close(false) }
        }
    }

    /** "Neues Postfach": creates it on the server (below [parent] if given). */
    fun createMailbox(name: String, parent: String? = null) = store { store ->
        val folder = if (parent == null) store.getFolder(name) else store.getFolder(parent).getFolder(name)
        if (!folder.exists()) folder.create(Folder.HOLDS_MESSAGES)
        folder.isSubscribed = true
    }

    /** "Postfach bearbeiten" → name: renamed in place (same parent). Returns the new full name. */
    fun renameMailbox(name: String, newName: String): String = store { store ->
        val folder = store.getFolder(name)
        val parent = folder.parent
        val target = if (parent == null || parent.fullName.isEmpty()) store.getFolder(newName) else parent.getFolder(newName)
        if (target.exists()) throw MessagingException("„$newName“ gibt es schon")
        runCatching { folder.isSubscribed = false }
        if (!folder.renameTo(target)) throw MessagingException("RENAME abgelehnt")
        runCatching { target.isSubscribed = true }
        target.fullName
    }

    /** "Postfach löschen": the mailbox and every mail in it, on the server. */
    fun deleteMailbox(name: String) = store { store ->
        val folder = store.getFolder(name)
        runCatching { folder.isSubscribed = false }
        if (folder.exists() && !folder.delete(true)) throw MessagingException("DELETE abgelehnt")
    }

    /** Puts a message into a mailbox (a draft into Entwürfe) with the given flags. */
    fun append(mailbox: String, message: MimeMessage, vararg flags: Flags.Flag) = store { store ->
        message.saveChanges()
        flags.forEach { message.setFlag(it, true) }
        store.getFolder(mailbox).appendMessages(arrayOf(message))
    }

    fun newMessage(): MimeMessage = PrivateMimeMessage(session)

    companion object {
        /** Special-use attributes (RFC 6154) first, then the usual names in several languages. */
        fun role(name: String, attributes: Set<String>): Mailbox.Role {
            if (name.equals("INBOX", ignoreCase = true)) return Mailbox.Role.INBOX
            val a = attributes.map { it.lowercase() }
            when {
                "\\drafts" in a -> return Mailbox.Role.DRAFTS
                "\\sent" in a -> return Mailbox.Role.SENT
                "\\junk" in a -> return Mailbox.Role.JUNK
                "\\trash" in a -> return Mailbox.Role.TRASH
                "\\archive" in a -> return Mailbox.Role.ARCHIVE
            }
            val leaf = name.substringAfterLast('/').substringAfterLast('.').lowercase()
            return when (leaf) {
                "drafts", "entwürfe", "entwurf", "brouillons" -> Mailbox.Role.DRAFTS
                "sent", "sent items", "sent messages", "gesendet", "gesendete objekte", "envoyés", "messages envoyés" -> Mailbox.Role.SENT
                "junk", "spam", "junk e-mail", "werbung", "indésirables" -> Mailbox.Role.JUNK
                "trash", "deleted items", "deleted messages", "papierkorb", "gelöschte objekte", "corbeille" -> Mailbox.Role.TRASH
                "archive", "archiv", "archives" -> Mailbox.Role.ARCHIVE
                else -> Mailbox.Role.OTHER
            }
        }

        private fun header(folder: IMAPFolder, message: Message): Header {
            val from = message.from?.firstOrNull() as? InternetAddress
            return Header(
                uid = folder.getUID(message),
                messageId = (message as? MimeMessage)?.messageID,
                from = from?.personal?.takeIf { it.isNotBlank() } ?: from?.address.orEmpty(),
                fromAddress = from?.address.orEmpty(),
                to = message.getRecipients(Message.RecipientType.TO)?.mapNotNull { (it as? InternetAddress)?.address }.orEmpty(),
                subject = eightBit(runCatching { message.getHeader("Subject")?.firstOrNull() }.getOrNull()) ?: message.subject.orEmpty(),
                // Like Apple Mail: the date the server received it (INTERNALDATE) – arrival order, even when a sender's
                // clock or Date header says otherwise (Michelle 07.10., card 152271eb); the Date header only without it.
                date = (message.receivedDate ?: message.sentDate)?.time ?: 0L,
                seen = message.isSet(Flags.Flag.SEEN),
                flagged = message.isSet(Flags.Flag.FLAGGED),
                answered = message.isSet(Flags.Flag.ANSWERED),
                size = message.size,
                cc = message.getRecipients(Message.RecipientType.CC)?.mapNotNull { (it as? InternetAddress)?.address }.orEmpty(),
                attachments = runCatching { hasAttachments(message) }.getOrDefault(false),
                thread = threadOf(message),
                related = relatedOf(message),
                flagColor = flagColorOf(message),
                category = Category.of(from?.address.orEmpty(), message.subject.orEmpty(), signsOf(message)),
                forwarded = runCatching { message.flags.userFlags.any { it.equals(FORWARDED, ignoreCase = true) } }.getOrDefault(false),
            )
        }

        private fun signsOf(message: Message) = runCatching {
            fun line(name: String) = message.getHeader(name)?.firstOrNull()
            Category.Companion.Signs(listUnsubscribe = line("List-Unsubscribe") != null, listId = line("List-Id") != null,
                precedence = line("Precedence"), autoSubmitted = line("Auto-Submitted"))
        }.getOrDefault(Category.Companion.Signs())

        /**
         * Raw 8-bit bytes in a header (no RFC 2047 – against the rules but common): UTF-8 if they are, else Windows-1252,
         * like Apple, instead of „���“ (card 9e95bde2). The header lines hold such bytes one char each; null: nothing to mend.
         */
        fun eightBit(raw: String?): String? {
            if (raw == null || raw.any { it.code > 0xFF } || raw.none { it.code > 0x7F }) return null
            val bytes = raw.toByteArray(Charsets.ISO_8859_1)
            val text = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
                ?: String(bytes, java.nio.charset.Charset.forName("windows-1252"))
            return runCatching { jakarta.mail.internet.MimeUtility.decodeText(jakarta.mail.internet.MimeUtility.unfold(text)) }.getOrDefault(text).trim()
        }

        /** Apple Mail keeps the flag colour as three IMAP keywords – the same here, so both apps show the same colour. */
        val COLOR_BITS = listOf("\$MailFlagBit0", "\$MailFlagBit1", "\$MailFlagBit2")
        const val FORWARDED = "\$Forwarded"

        fun flagColorOf(message: Message): Int = runCatching {
            val user = message.flags.userFlags.toSet()
            COLOR_BITS.withIndex().sumOf { (i, k) -> if (k in user) 1 shl i else 0 }.coerceIn(0, 6)
        }.getOrDefault(0)

        private val ID = Regex("<[^<>\\s]+>")

        fun threadOf(message: Message): String? {
            val references = message.getHeader("References")?.joinToString(" ")?.let { ID.findAll(it).map { m -> m.value }.toList() }.orEmpty()
            val inReplyTo = message.getHeader("In-Reply-To")?.firstOrNull()?.let { ID.find(it)?.value }
            return references.firstOrNull() ?: inReplyTo ?: (message as? MimeMessage)?.messageID
        }

        /** What it answers first, then References from the newest back (card d863895f). */
        fun relatedOf(message: Message): List<String> {
            val references = message.getHeader("References")?.joinToString(" ")?.let { ID.findAll(it).map { m -> m.value }.toList() }.orEmpty()
            val inReplyTo = message.getHeader("In-Reply-To")?.firstOrNull()?.let { ID.find(it)?.value }
            return (listOfNotNull(inReplyTo) + references.reversed()).distinct()
        }

        /** Walks the BODYSTRUCTURE the fetch brought along (IMAP answers it without sending the parts). */
        private fun hasAttachments(part: jakarta.mail.Part): Boolean = when {
            part.isMimeType("multipart/*") -> (part.content as jakarta.mail.Multipart).let { m -> (0 until m.count).any { hasAttachments(m.getBodyPart(it)) } }
            part.disposition.equals(jakarta.mail.Part.ATTACHMENT, ignoreCase = true) -> true
            else -> part.fileName != null && !part.isMimeType("text/*") && !part.disposition.equals(jakarta.mail.Part.INLINE, ignoreCase = true)
        }
    }
}

/** A connection problem in words for the user, not a stack trace. */
fun MessagingException.plain(): String = generateSequence(this as Throwable) { it.cause }.last().message ?: message.orEmpty()
