package io.github.veritasx1.limail.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import io.github.veritasx1.limail.data.Account
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Rule
import io.github.veritasx1.limail.data.Rules
import io.github.veritasx1.limail.data.Smart
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Mailbox

/** What the screens need from the outside world – the phone's real one, or a fixed one in tests. */
interface Backend {
    /** Whether the device has a network at all – a silent server is then not „Offline“ (card e6cda92e). */
    fun online(): Boolean = true
    /** Brings all accounts up to date; returns a problem in words, or null. [onInbox]: the inboxes are through, the rest
     *  is still syncing (card 4da1fc23) – the list can show the new mail already. */
    fun sync(onInbox: () -> Unit = {}): String?
    /** [step] hears what it is doing while the user waits (Olaf 24.10.: „informieren, was gerade passiert“). */
    fun body(mail: Stored, step: (String) -> Unit = {}): Body?
    /** After a sync: the next few mails still without text, kept for reading offline; true = more to come (card 0762c67c). */
    fun backfill(): Boolean = false
    /** RFC 8058 One-Click: a single POST to the list's own https address, nothing else sent. Problem in words, or null. */
    fun oneClickUnsubscribe(url: String): String? = tr("Abmelden ist hier nicht möglich.")
    /** All of a big mail (attachments included), when an attachment of a text-first mail is opened. */
    fun full(mail: Stored): Body? = body(mail) {}
    fun setSeen(mail: Stored, seen: Boolean)
    /** Add Account: find the servers (or take [manual]), check the password, keep it in the vault.
     *  [trusted]: host → certificate fingerprint the user accepted in the "Fortfahren" dialog. */
    fun addAccount(name: String, email: String, password: String, manual: ManualServers? = null,
                   trusted: Map<String, String> = emptyMap()): SetupResult
    /** Sends and keeps a copy in "Gesendet"; returns a problem in words, or null. */
    fun send(draft: io.github.veritasx1.limail.mail.Draft): String?
    /** Creates a mailbox on the account's server. Problem in words, or null. */
    fun createMailbox(account: Long, name: String): String?
    /** "Postfach bearbeiten": renames on the server. Problem in words, or null. */
    fun renameMailbox(account: Long, name: String, newName: String): String? = tr("Das geht hier nicht.")
    /** "Postfach löschen": the mailbox and its mails, on the server. Problem in words, or null. */
    fun deleteMailbox(account: Long, name: String): String? = tr("Das geht hier nicht.")
    /** Saves [draft] into the account's Entwürfe mailbox, replacing its earlier saved copy. Problem in words, or null. */
    fun saveDraft(draft: io.github.veritasx1.limail.mail.Draft): String?
    /** Moves to [target]; null = delete for good. Returns a problem in words, or null. */
    fun move(mail: Stored, target: String?): String?
    /** „Auf dem Server suchen“ (card c26feba4): hits in [boxes] as (account, mailbox, uid), and how many were not here yet. */
    fun searchServer(text: String, boxes: List<Pair<Long, String>>): Pair<List<Triple<Long, String, Long>>, Int> = emptyList<Triple<Long, String, Long>>() to 0
    /** Ältere E-Mails nachladen (card c26feba4): the next [limit] below the oldest one here; how many came (fewer = complete). */
    fun loadOlder(account: Long, mailbox: String, limit: Int = 200): Int = 0
    /** Widerrufen (card 2b1e434b): each (mail as it was, target) back from target to its old mailbox. Problem in words, or null. */
    fun undoMove(moves: List<Pair<Stored, String>>): String? = tr("Das geht hier nicht.")
    /** Many at once (card 060c36a4) – the phone does it over one connection per mailbox. Problem in words, or null. */
    fun moveMany(mails: List<Stored>, target: String?): String? = mails.firstNotNullOfOrNull { move(it, target) }
    fun setFlagged(mail: Stored, flagged: Boolean): String?
    /** Endgültig löschen (card f9219d89): [uids] in [mailbox], null = all of it – on the server and here. Problem in words, or null. */
    fun deleteUids(account: Long, mailbox: String, uids: List<Long>?): String? = tr("Das geht hier nicht.")
    /** \$Junk / \$NotJunk on the server (Apple, Thunderbird, Gmail) – only a hint for other devices; failing is fine. */
    fun setSpamKeyword(mail: Stored, spam: Boolean) {}
    /** Flag in one of Apple's seven colours. Problem in words, or null. */
    fun setFlagColor(mail: Stored, color: Int): String? = setFlagged(mail, true)
    /** After the browser sign-in (card a6a0b680): the provider's servers, checked with the token; the refresh token kept. */
    fun addOAuthAccount(provider: String, name: String, email: String, tokens: io.github.veritasx1.limail.mail.OAuth.Tokens): SetupResult =
        SetupResult.Problem(tr("Unbekannter Fehler"))
}

/** Apple's manual form: incoming and outgoing host, optionally "host:port". */
data class ManualServers(val incoming: String, val outgoing: String)

sealed interface SetupResult {
    data class Added(val account: Long) : SetupResult
    data class Problem(val message: String) : SetupResult
    /** Nothing found for the domain: the sheet asks for the servers, like Apple. */
    data object NeedsServers : SetupResult
    /** "Identität des Servers kann nicht überprüft werden": ask, then try again with the certificate trusted. */
    data class Untrusted(val server: io.github.veritasx1.limail.mail.UntrustedServer) : SetupResult
}

/** What the setup sheet shows besides its fields. */
sealed interface SetupState {
    data object Idle : SetupState
    data object Busy : SetupState
    data class Problem(val message: String) : SetupState
    data class Untrusted(val server: io.github.veritasx1.limail.mail.UntrustedServer) : SetupState
}

/** One place on the navigation stack (iPhone: Postfächer → Eingang → Nachricht). */
sealed interface Screen {
    data object Mailboxes : Screen
    /** [vip]: only mails from VIPs in [boxes] (the VIP mailbox); [smart]: an intelligent mailbox (only mails matching it). */
    data class Messages(val title: String, val boxes: List<Pair<Long, String>>, val vip: Boolean = false,
                        val smart: AppModel.Filter? = null, val remind: Boolean = false, val sender: String? = null,
                        /** An own intelligent mailbox (card b5eaee95) by its id. */
                        val smartBox: String? = null) : Screen
    data class Reading(val mail: Stored) : Screen
    /** The Postausgang: mails waiting for a connection. */
    data object Outbox : Screen
    /** One conversation (card 41202ed2). */
    data class Thread(val account: Long, val key: String, val title: String) : Screen
    /** Newsletter-Werkstatt (card d716bc38): the overview, one newsletter, one recipient list. */
    data object Workshop : Screen
    data class NewsletterEdit(val id: String) : Screen
    data class GroupEdit(val id: String) : Screen
}

/**
 * The app's state for the screens. Work with the network runs through [background]; results come
 * back through [main], so tests can run both on the spot.
 */
class AppModel(
    val store: MailStore,
    private val backend: Backend,
    private val background: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** What the user opened (a mail, an attachment) – its own worker, never behind a sync (card 0762c67c). */
    private val reading: (() -> Unit) -> Unit = background,
    /** „Gelesen“ to the server – its own worker, so opening an unread mail never waits behind it (card bfd51268). */
    private val marking: (() -> Unit) -> Unit = reading,
    /** Runs on the main thread after a delay in ms ("Senden widerrufen"); tests run it at once. */
    private val after: (Long, () -> Unit) -> Unit = { _, run -> run() },
    /** Forgets an account's password in the vault (removing an account). */
    private val removePassword: (Long) -> Unit = {},
    /** Something waits in the Postausgang: the phone sends it in the background once it is online (WorkManager). */
    private val outboxWaiting: () -> Unit = {},
    /** "Neue Daten laden" changed: plan the background look anew. */
    private val fetchChanged: () -> Unit = {},
    /** Plans (or with 0 cancels) the reminder notification for a mail. */
    private val planReminder: (Stored, Long) -> Unit = { _, _ -> },
    /** The time – tests move it on ("after three days"). */
    val clock: () -> Long = System::currentTimeMillis,
    /** Plans a send run at that time ("Später senden"). */
    private val planSend: (Long) -> Unit = {},
    /** Asks Android once for the contacts (only when the user switches on Kontaktfotos). */
    private val askContacts: () -> Unit = {},
    /** Zusammenspiel (card 70d42583): hands a Termin or a text to LiCal, LiNotes or any app – only on the user's tap. */
    private val handOver: (io.github.veritasx1.limail.data.Handover) -> Unit = {},
    /** Opens an address in the user's browser (the Google/Microsoft sign-in, card a6a0b680). */
    private val openUrl: (String) -> Unit = {},
    /** „E-Mail gesendet“ (card 59d926f2): the short sound and a light tap – only once a mail has really left. */
    private val sentSound: () -> Unit = {},
) {
    val stack = mutableStateListOf<Screen>(Screen.Mailboxes)
    /** Grows with every change of the stored mails, so lists read the store again. */
    val version = mutableIntStateOf(0)
    val syncing = mutableStateOf(false)
    val lastSync = mutableStateOf<Long?>(null)
    val problem = mutableStateOf<String?>(null)
    val setupOpen = mutableStateOf(store.accounts().isEmpty())

    val screen: Screen get() = stack.last()

    fun accounts(): List<Account> = store.accounts()

    fun inboxes(): List<Pair<Long, String>> = accounts().filter { it.enabled }.flatMap { account ->
        store.mailboxes(account.id).filter { it.role == Mailbox.Role.INBOX }.map { account.id to it.name }
    }

    fun open(screen: Screen) {
        if (screen is Screen.Messages) filterKept = null   // another mailbox: the kept one goes (fb4d3996)
        stack += screen
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** The title the back button shows (iOS: the previous screen's title). */
    fun backTitle(): String? = if (screen is Screen.Reading && search.value != null) tr("Suchen") else when (val previous = stack.getOrNull(stack.size - 2)) {
        null -> null
        Screen.Mailboxes -> tr("Postfächer")
        is Screen.Messages -> previous.title
        is Screen.Reading -> previous.mail.header.subject
        Screen.Outbox -> tr("Postausgang")
        is Screen.Thread -> previous.title
        Screen.Workshop -> tr("Newsletter")
        is Screen.NewsletterEdit -> tr("Newsletter")
        is Screen.GroupEdit -> tr("Liste")
    }

    /** A refresh asked for while one runs (new mail came meanwhile): it runs once more right after. */
    private var again = false

    /** Timestamps of the list's way from the sync's signal to the screen (card 761bc242, for Michelle's film) – numbers only. */
    var listLog: (String) -> Unit = {}

    fun refresh() {
        if (syncing.value) { again = true; return }
        flushOutbox()
        syncing.value = true
        background {
            val result = runCatching { backend.sync { main { version.intValue++; listLog("Liste: Signal im Hauptthread, Version ${version.intValue}") } } }
                .getOrElse { it.message ?: tr("Unbekannter Fehler") }
            if (result == null) runCatching { cleanByAge() }
            main {
                syncing.value = false
                problem.value = result
                if (result == null) notice.value = null
                if (result == null) lastSync.value = System.currentTimeMillis()
                version.intValue++
                listLog("Liste: Abgleich fertig im Hauptthread, Version ${version.intValue}")
                if (again) { again = false; refresh() } else keepTexts()
            }
        }
    }

    /** Texts for offline reading, a few at a time after the sync – each step queues anew, so a move or the next sync
     *  never waits long behind it (card 0762c67c). */
    private fun keepTexts(): Unit = background {
        val more = runCatching { backend.backfill() }.getOrDefault(false)
        main { if (more && !syncing.value) keepTexts() }
    }

    fun read(mail: Stored) {
        if (mailboxOf(mail, Mailbox.Role.DRAFTS) == mail.mailbox) { continueDraft(mail); return }
        if (filterOn.value) filterKept = keptKey(mail)   // stays in „Ungelesen“ until another one is opened (fb4d3996)
        open(Screen.Reading(mail))
        if (!mail.header.seen) marking {
            runCatching { backend.setSeen(mail, true) }
            main { version.intValue++ }
        }
    }

    /** Grows whenever the phone is online again (MainActivity listens): a mail that could not load tries again by itself. */
    val networkBack = mutableIntStateOf(0)

    /** Loads a mail to read. [done] gets the body, or null and the reason in plain words – never just "failed". */
    fun body(mail: Stored, step: (String) -> Unit = {}, done: (Body?, String?) -> Unit) = reading {
        val result = runCatching { backend.body(mail) { s -> main { step(s) } } }
        main {
            val problem = result.exceptionOrNull()?.let(::why) ?: if (result.getOrNull() == null) why(io.github.veritasx1.limail.mail.MailGone()) else null
            done(result.getOrNull(), problem)
        }
    }

    fun full(mail: Stored, done: (Body?, String?) -> Unit) = reading {
        val result = runCatching { backend.full(mail) }
        main { done(result.getOrNull(), result.exceptionOrNull()?.let(::why)) }
    }

    /** What went wrong, so that a person understands it – and what happens next. */
    fun why(e: Throwable): String = when (e) {
        is io.github.veritasx1.limail.mail.NoConnection -> e.reason?.let { "$it " + tr("Neuer Versuch, sobald das Netz wieder da ist.") }
            ?: if (!backend.online()) tr("Offline. Der Text wird geladen, sobald das Gerät wieder online ist – im WLAN oder Mobilnetz.")
            else tr("Keine Verbindung zum Server. Der Text wird geladen, sobald das Gerät wieder online ist – im WLAN oder Mobilnetz.")
        is io.github.veritasx1.limail.mail.LoginFailed -> tr("Der Server hat die Anmeldung abgelehnt. Bitte prüfe das Passwort des Accounts in den Einstellungen.")
        is io.github.veritasx1.limail.mail.MailGone -> tr("Diese E-Mail gibt es auf dem Server nicht mehr – sie wurde woanders gelöscht oder verschoben.")
        is OutOfMemoryError -> tr("Diese E-Mail ist zu groß für den Speicher des Geräts.")
        else -> tr("Der Server hat einen Fehler gemeldet: {reason}", "reason" to (e.message ?: e.javaClass.simpleName))
    }

    val setupState = mutableStateOf<SetupState>(SetupState.Idle)
    /** Shown once discovery found nothing: the sheet then asks for the servers. */
    val setupManual = mutableStateOf(false)
    private val trusted = mutableMapOf<String, String>()

    /** Apple's „Beschreibung“ (card 52d5c104); blank = the provider or the address again. */
    fun setAccountDescription(account: Account, description: String) { store.setDescription(account.id, description); version.intValue++ }

    fun addAccount(name: String, email: String, password: String, manual: ManualServers? = null, description: String = "") {
        setupState.value = SetupState.Busy
        val pins = trusted.toMap()
        background {
            val result = runCatching { backend.addAccount(name, email, password, manual, pins) }
                .getOrElse { SetupResult.Problem(it.message ?: tr("Unbekannter Fehler")) }
            main {
                when (result) {
                    is SetupResult.Added -> {
                        if (description.isNotBlank()) store.setDescription(result.account, description)
                        setupState.value = SetupState.Idle; setupOpen.value = false; setupManual.value = false; trusted.clear(); refresh()
                    }
                    is SetupResult.Problem -> setupState.value = SetupState.Problem(result.message)
                    SetupResult.NeedsServers -> {
                        setupManual.value = true
                        setupState.value = SetupState.Problem(tr("Die Server wurden nicht gefunden. Bitte gib sie ein."))
                    }
                    is SetupResult.Untrusted -> setupState.value = SetupState.Untrusted(result.server)
                }
            }
        }
    }

    /** The browser sign-in waiting for its answer – a new attempt or "Abbrechen" gives it up. */
    @Volatile private var signingIn: io.github.veritasx1.limail.mail.OAuth.Flow? = null

    /** "Mit Google/Microsoft anmelden": the sign-in happens in the browser; LiMail waits for the answer at 127.0.0.1. */
    fun signIn(provider: String, name: String, email: String) {
        setupState.value = SetupState.Busy
        background {
            val result = try {
                val flow = io.github.veritasx1.limail.mail.OAuth.Flow(provider, email)
                signingIn?.close(); signingIn = flow
                main { openUrl(flow.url) }
                val tokens = flow.await(cancelled = { signingIn !== flow })
                backend.addOAuthAccount(provider, name, email, tokens)
            } catch (e: io.github.veritasx1.limail.mail.OAuth.OAuthError) {
                SetupResult.Problem(e.message ?: tr("Unbekannter Fehler"))
            }
            main {
                when (result) {
                    is SetupResult.Added -> { setupState.value = SetupState.Idle; setupOpen.value = false; refresh() }
                    is SetupResult.Problem -> setupState.value = SetupState.Problem(result.message)
                    is SetupResult.Untrusted -> setupState.value = SetupState.Untrusted(result.server)
                    SetupResult.NeedsServers -> setupState.value = SetupState.Problem(tr("Die Server wurden nicht gefunden. Bitte gib sie ein."))
                }
            }
        }
    }

    /** „Abbrechen“ in Add Account (card 90d0c20f): like Apple, back to the settings it was opened from; nothing kept. */
    fun cancelSetup() {
        if (store.accounts().isEmpty() || setupState.value == SetupState.Busy) return
        setupState.value = SetupState.Idle; setupManual.value = false; trusted.clear()
        setupOpen.value = false; settingsOpen.value = true
    }

    fun cancelSignIn() { signingIn?.close(); signingIn = null; setupState.value = SetupState.Idle }

    /** "Fortfahren": trust exactly this certificate for its host and try again. */
    fun trustAndRetry(server: io.github.veritasx1.limail.mail.UntrustedServer, retry: () -> Unit) {
        trusted[server.host] = server.fingerprint
        retry()
    }

    fun cancelUntrusted() {
        setupState.value = SetupState.Idle
    }

    // --- organising (cards 8d6cb793, f19f122a) ---

    fun mailboxOf(mail: Stored, role: Mailbox.Role): String? = store.mailboxOf(mail.account, role)

    /** iOS „Adressen markieren“ (card 2aa72fd5): one's own domains (setting „adressen_markieren“, same as Ubuntu). */
    var markDomains: String
        get() = store.setting("adressen_markieren").orEmpty()
        set(value) { store.setSetting("adressen_markieren", value.trim()); version.intValue++ }

    /** True when own domains are listed and this address is in none of them – shown red while writing. */
    fun outsideDomains(address: String): Boolean {
        val domains = markDomains.split(Regex("[,;\\s]+")).map { it.trim().lowercase().removePrefix("@") }.filter { it.isNotEmpty() }
        val host = Regex("@([\\w.-]+)").find(address)?.groupValues?.get(1)?.lowercase() ?: return false
        return domains.isNotEmpty() && domains.none { host == it || host.endsWith(".$it") }
    }

    /** iOS „Kennzeichnung An/Kopie“ (card 2aa72fd5): „An“ for a direct recipient, „Kopie“ in Cc – only when on. Same setting as Ubuntu. */
    var markToCc: Boolean
        get() = store.setting("kennzeichnung_an_kopie") == "1"
        set(value) { store.setSetting("kennzeichnung_an_kopie", if (value) "1" else "0"); version.intValue++ }

    fun toCcMark(mail: Stored): String? = toCcMarker()(mail)

    /** toCcMark for a whole list: the setting and the accounts read once, not per row while scrolling (card 45ec0bca). */
    fun toCcMarker(): (Stored) -> String? {
        if (!markToCc) return { null }
        val mine = accounts().associate { it.id to it.email }
        return { mail ->
            mine[mail.account]?.let { me ->
                when {
                    mail.header.to.any { it.equals(me, ignoreCase = true) } -> tr("An")
                    mail.header.cc.any { it.equals(me, ignoreCase = true) } -> tr("Kopie")
                    else -> null
                }
            }
        }
    }

    /** iOS „Zitatebene erhöhen“, on by default (card 2aa72fd5). Same setting as Ubuntu. */
    var quoteLevel: Boolean
        get() = store.setting("zitatebene") != "0"
        set(value) { store.setSetting("zitatebene", if (value) "1" else "0"); version.intValue++ }

    var alwaysBccMe: Boolean
        get() = store.setting("blindkopie_an_mich") == "1"
        set(value) { store.setSetting("blindkopie_an_mich", if (value) "1" else "0"); version.intValue++ }

    /** Apple's „Gelöschte E-Mails bewegen in: Archiv“ per account (Michelle 07.10., card 8d6cb793) – same setting as Ubuntu. */
    fun discardsToArchive(account: Long) = store.setting("verwerfen_$account") == "archiv"

    fun setDiscardsToArchive(account: Long, on: Boolean) {
        store.setSetting("verwerfen_$account", if (on) "archiv" else "papierkorb")
        version.intValue++
    }

    /** Papierkorb: into the trash; already there, Apple deletes it for good. The list updates at once. An account set to
     *  „Archiv“ archives instead (not from the trash or the archive itself). */
    fun trash(mail: Stored) = undoable {
        if (discardsToArchive(mail.account) && mailboxOf(mail, Mailbox.Role.TRASH) != mail.mailbox && canArchive(mail)) { archive(mail); return@undoable }
        val trash = mailboxOf(mail, Mailbox.Role.TRASH)
        moveTo(mail, if (trash == null || trash == mail.mailbox) null else trash)
    }

    /** Archivieren like Apple (Michelle 07.10., card 8d6cb793): always offered; a server without an archive mailbox gets one
     *  („Archive“) on the first use, then the mail goes there. */
    fun archive(mail: Stored) = undoable {
        val target = mailboxOf(mail, Mailbox.Role.ARCHIVE)
        if (target == mail.mailbox) return@undoable
        if (target != null) { moveTo(mail, target); return@undoable }
        undoNew?.add(mail to ARCHIVE_NAME)
        store.removeMail(mail.account, mail.mailbox, mail.header.uid)
        version.intValue++
        if ((screen as? Screen.Reading)?.mail == mail) back()
        background {
            val problem = runCatching { backend.createMailbox(mail.account, ARCHIVE_NAME) ?: backend.moveMany(listOf(mail), ARCHIVE_NAME) }
                .getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem else refresh() }
        }
    }

    fun canArchive(mail: Stored) = mailboxOf(mail, Mailbox.Role.ARCHIVE) != mail.mailbox

    fun moveTo(mail: Stored, target: String?) = undoable {
        if (target != null) undoNew?.add(mail to target)
        store.removeMail(mail.account, mail.mailbox, mail.header.uid)
        version.intValue++
        if ((screen as? Screen.Reading)?.mail == mail) back()
        background {
            val problem = runCatching { backend.move(mail, target) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem else refresh() }
        }
    }

    /** "In Werbung bewegen"; in the junk mailbox the same place says "Keine Werbung" and moves it back to the inbox. */
    fun isJunk(mail: Stored) = mailboxOf(mail, Mailbox.Role.JUNK) == mail.mailbox

    fun junk(mail: Stored) = undoable {
        val spam = !isJunk(mail)
        val target = mailboxOf(mail, if (spam) Mailbox.Role.JUNK else Mailbox.Role.INBOX) ?: return@undoable
        // Like Ubuntu (card f9219d89): remembered per sender, and told to the server for the other devices.
        store.setSpamVerdict(mail.header.fromAddress, spam)
        background { backend.setSpamKeyword(mail, spam) }
        moveTo(mail, target)
    }

    // --- Postfach-Verhalten je Account (card f9219d89, iOS: Account › Erweitert) – same keys as Ubuntu ---

    /** The own choice („-“ = Keine) or null (the server's). */
    fun roleBoxChoice(account: Long, role: Mailbox.Role): String? = store.setting("postfach_${role.name}_$account")?.ifEmpty { null }

    fun setRoleBox(account: Long, role: Mailbox.Role, name: String?) {
        store.setSetting("postfach_${role.name}_$account", name.orEmpty())
        version.intValue++
    }

    /** Mailboxes that may take a role: trash and junk never the inbox, drafts, sent or archive (card 06ad5f68). */
    fun roleBoxCandidates(account: Long, role: Mailbox.Role): List<String> = store.mailboxes(account)
        .filter { role != Mailbox.Role.TRASH && role != Mailbox.Role.JUNK || it.role !in NEVER_EMPTIED }.map { it.name }

    fun deleteAfterDays(account: Long, role: Mailbox.Role): Int = store.setting("loeschen_${role.name}_$account")?.toIntOrNull() ?: 0

    fun setDeleteAfterDays(account: Long, role: Mailbox.Role, days: Int) {
        store.setSetting("loeschen_${role.name}_$account", days.toString())
        version.intValue++
    }

    /** What is erased for good can no longer be taken back – its „Widerrufen“ goes too (Michelle 25.10., Ubuntu twin). */
    private fun forgetUndo(account: Long, name: String) {
        undoMoves.value = undoMoves.value.filterNot { (m, target) -> m.account == account && target == name }
    }

    /** „Alle löschen“ in the trash or junk: everything in it for good, on the server too. */
    fun emptyMailbox(account: Long, name: String) {
        if (store.mailboxes(account).firstOrNull { it.name == name }?.role in NEVER_EMPTIED) return
        forgetUndo(account, name)
        background {
            val problem = runCatching { backend.deleteUids(account, name, null) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem; version.intValue++ }
        }
    }

    /** „Gelöschte E-Mails entfernen“ / Spam after a day, a week, a month – at most every 6 hours per account, and only what
     *  LiMail has known in that mailbox for so long (card 06ad5f68). Runs on the background thread after a sync. */
    private fun cleanByAge() {
        val now = System.currentTimeMillis()
        for (a in accounts().filter { it.enabled }) {
            if (now - (store.setting("aufgeraeumt_${a.id}")?.toLongOrNull() ?: 0L) < 6 * 3600_000L) continue
            store.setSetting("aufgeraeumt_${a.id}", now.toString())
            for (role in listOf(Mailbox.Role.JUNK, Mailbox.Role.TRASH)) {
                val days = deleteAfterDays(a.id, role)
                val box = store.mailboxOf(a.id, role) ?: continue
                if (days <= 0 || store.mailboxes(a.id).firstOrNull { it.name == box }?.role in NEVER_EMPTIED) continue
                val uids = store.seenBefore(a.id, box, now - days * 86_400_000L)
                if (uids.isNotEmpty()) main { forgetUndo(a.id, box) }
                backend.deleteUids(a.id, box, uids)
            }
        }
    }

    fun canJunk(mail: Stored) = mailboxOf(mail, Mailbox.Role.JUNK) != null

    // VIPs live only on the phone (Apple keeps them in iCloud; we keep nothing anywhere else).
    fun isVip(mail: Stored) = mail.header.fromAddress.lowercase() in store.vips()

    fun toggleVip(mail: Stored) {
        store.setVip(mail.header.fromAddress, mail.header.from, !isVip(mail))
        version.intValue++
    }

    // --- settings (card 1d817f45) ---

    val settingsOpen = mutableStateOf(false)
    /** „Rundgang erneut zeigen“ (Olaf 07.10.): the first-start tour once more, without wiping the app's data. */
    val tourAgain = mutableStateOf(false)

    /** Vorschau: lines of the mail under the subject, 0–5 (Apple: 2). */
    var previewLines: Int
        get() = store.setting("vorschau_zeilen")?.toIntOrNull() ?: 2
        set(value) { store.setSetting("vorschau_zeilen", value.toString()); version.intValue++ }

    /** Neue Daten laden: minutes between background looks (15, 60) or 0 = Manuell (only when the app opens). */
    var fetchMinutes: Int
        get() = store.setting("abruf_minuten")?.toIntOrNull() ?: 15
        set(value) { store.setSetting("abruf_minuten", value.toString()); version.intValue++; fetchChanged() }

    /** „Ton beim Senden“ (card 59d926f2), on from the start like Apple's „Gesendete E-Mail“. */
    var sendSoundOn: Boolean
        get() = store.setting("ton_gesendet") != "0"
        set(value) { store.setSetting("ton_gesendet", if (value) "1" else "0"); version.intValue++ }

    var notificationsOn: Boolean
        get() = store.setting("mitteilungen") != "0"
        set(value) { store.setSetting("mitteilungen", if (value) "1" else "0"); version.intValue++ }

    var notificationsVipOnly: Boolean
        get() = store.setting("mitteilungen_vip") == "1"
        set(value) { store.setSetting("mitteilungen_vip", if (value) "1" else "0"); version.intValue++ }

    /** Nach Konversation ordnen (Apple: on). */
    var byConversation: Boolean
        get() = store.setting("konversationen") != "0"
        set(value) { store.setSetting("konversationen", if (value) "1" else "0"); version.intValue++ }

    /** Gelesene E-Mails reduzieren (card e12171df, Apple: on): read mails of a conversation as one line, tap to open. */
    var collapseRead: Boolean
        get() = store.setting("gelesene_reduzieren") != "0"
        set(value) { store.setSetting("gelesene_reduzieren", if (value) "1" else "0"); version.intValue++ }

    /** Neueste E-Mail oben (card e12171df): the iPhone starts with it off – the oldest on top; the Mac (Ubuntu) with it on. */
    var newestOnTop: Boolean
        get() = store.setting("neueste_oben") == "1"
        set(value) { store.setSetting("neueste_oben", if (value) "1" else "0"); version.intValue++ }

    /** One row per conversation: its newest mail in this list, and how many mails the conversation has. */
    fun conversations(mails: List<Stored>): List<Pair<Stored, Int>> {
        if (!byConversation) return mails.map { it to 1 }
        val sizes = mails.map { it.account }.distinct().associateWith { store.threadSizes(it) }
        val seen = HashSet<String>()
        return mails.mapNotNull { m ->
            val key = m.header.thread ?: return@mapNotNull m to 1
            if (!seen.add("${m.account}|$key")) null else m to (sizes[m.account]?.get(key) ?: 1)
        }
    }

    // ---------- Posteingang mit Kategorien (card 961b209e) ----------

    /** null = never asked (the suggestion sheet shows once), then the user's choice. Off from the start (Olaf 05.10.). */
    var categoriesOn: Boolean?
        get() = store.setting("kategorien")?.let { it == "1" }
        set(value) { store.setSetting("kategorien", if (value == true) "1" else "0"); version.intValue++ }

    /** Nach Absender gruppieren: outside Primär one row per sender (Apple's digests). */
    var groupBySender: Boolean
        get() = store.setting("nach_absender") != "0"
        set(value) { store.setSetting("nach_absender", if (value) "1" else "0"); version.intValue++ }

    /** The chosen category; null = Alle E-Mails. Kept while the app runs. */
    val category = mutableStateOf<Category?>(Category.PRIMARY)

    /** An inbox list (one or all inboxes) – the only lists with categories, as on Apple. */
    fun isInboxList(screen: Screen.Messages) = !screen.vip && screen.smart == null && !screen.remind && screen.sender == null && screen.smartBox == null &&
        screen.boxes.isNotEmpty() && screen.boxes.all { (account, box) -> store.mailboxes(account).any { it.name == box && it.role == Mailbox.Role.INBOX } }

    /** The sender's own choice first, VIPs always Primär, else what the rules said. */
    fun categoryOf(mail: Stored, senders: Map<String, Category> = store.senderCategories(), vips: Set<String> = store.vips().keys): Category {
        return io.github.veritasx1.limail.data.Rules.category(mail, senders, vips)
    }

    fun inCategory(mails: List<Stored>, category: Category?): List<Stored> {
        if (category == null) return mails
        val senders = store.senderCategories(); val vips = store.vips().keys
        return mails.filter { categoryOf(it, senders, vips) == category }
    }

    /** Absender kategorisieren: all mails of this sender, now and later. */
    fun setCategory(mail: Stored, category: Category) {
        store.setSenderCategory(mail.header.fromAddress, category)
        version.intValue++
    }

    fun categoryLabel(c: Category) = when (c) {
        Category.PRIMARY -> tr("Wichtiges")
        Category.TRANSACTIONS -> tr("Transaktionen")
        Category.UPDATES -> tr("Neuigkeiten")
        Category.PROMOTIONS -> tr("Werbung")
    }

    /** One row per sender (newest mail first) with how many mails they sent here. */
    fun bySender(mails: List<Stored>): List<Pair<Stored, Int>> {
        val counts = mails.groupingBy { it.header.fromAddress.lowercase() }.eachCount()
        val seen = HashSet<String>()
        return mails.filter { seen.add(it.header.fromAddress.lowercase()) }.map { it to (counts[it.header.fromAddress.lowercase()] ?: 1) }
    }

    fun openSender(mail: Stored, boxes: List<Pair<Long, String>>) =
        open(Screen.Messages(mail.header.from.ifBlank { mail.header.fromAddress }, boxes, sender = mail.header.fromAddress.lowercase()))

    // ---------- Regeln und Intelligente Postfächer (card b5eaee95) ----------

    fun rules(): List<Rule> = Rules.decode(store.setting(Rules.RULES))

    /** Adds or replaces (same id) a rule; rules act on mails arriving from now on. */
    fun saveRule(rule: Rule) {
        val list = rules()
        store.setSetting(Rules.RULES, Rules.encode(if (list.any { it.id == rule.id }) list.map { if (it.id == rule.id) rule else it } else list + rule))
        version.intValue++
    }

    fun deleteRule(rule: Rule) {
        store.setSetting(Rules.RULES, Rules.encode(rules().filter { it.id != rule.id }))
        version.intValue++
    }

    /** Own intelligent mailboxes: a name and conditions (kept as rules without actions). */
    fun smartBoxes(): List<Rule> = Rules.decode(store.setting(Rules.SMART_BOXES))

    fun saveSmartBox(box: Rule) {
        val list = smartBoxes()
        store.setSetting(Rules.SMART_BOXES, Rules.encode(if (list.any { it.id == box.id }) list.map { if (it.id == box.id) box else it } else list + box))
        version.intValue++
    }

    fun deleteSmartBox(box: Rule) {
        store.setSetting(Rules.SMART_BOXES, Rules.encode(smartBoxes().filter { it.id != box.id }))
        version.intValue++
    }

    /** Every mail on the phone that fits – all accounts and mailboxes but Entwürfe, Spam and Papierkorb; live with [version]. */
    fun smartBoxMails(id: String): List<Stored> {
        val box = smartBoxes().firstOrNull { it.id == id } ?: return emptyList()
        val boxes = accounts().flatMap { a ->
            store.mailboxes(a.id).filter { it.role !in setOf(Mailbox.Role.DRAFTS, Mailbox.Role.JUNK, Mailbox.Role.TRASH) }.map { a.id to it.name }
        }
        val senders = store.senderCategories(); val vips = store.vips().keys
        val ctx = Rules.Context(vips, { Rules.category(it, senders, vips) }, clock())
        return store.list(boxes, limit = 3000).filter { Rules.matches(box, it, ctx) }
    }

    fun openSmartBox(box: Rule) = open(Screen.Messages(box.name, inboxes(), smartBox = box.id))

    /** All mailbox names a rule can move to (Archiv, own folders) – by name, as rules work for every account. */
    fun ruleTargets(): List<String> = accounts().flatMap { a ->
        store.mailboxes(a.id).filter { it.role == Mailbox.Role.ARCHIVE || it.role == Mailbox.Role.OTHER }.map { it.name }
    }.distinct().sorted()

    /** A target as the mailbox list names it – „Archiv“, not the server's „Archive“ (Michelle 07.10.). */
    fun ruleTargetTitle(name: String): String =
        accounts().firstNotNullOfOrNull { a -> store.mailboxes(a.id).firstOrNull { it.name == name } }?.let(::mailboxTitle) ?: name

    // ---------- Nachfassen und Priorität nach Regeln (card 5907269d) ----------

    /** Nachfassvorschläge (Apple: on). */
    var followUpOn: Boolean
        get() = store.setting("nachfassen") != "0"
        set(value) { store.setSetting("nachfassen", if (value) "1" else "0"); version.intValue++ }

    /** Wichtige E-Mails oben: VIPs, Fristen and Termine, questions to me by name. */
    var priorityOn: Boolean
        get() = store.setting("wichtig_oben") != "0"
        set(value) { store.setSetting("wichtig_oben", if (value) "1" else "0"); version.intValue++ }

    private fun textOf(mail: Stored): String =
        store.raw(mail.account, mail.mailbox, mail.header.uid)?.let { raw ->
            runCatching { Body.parse(raw).let { it.text ?: it.html?.let(Body::htmlToText) } }.getOrNull()
        } ?: mail.preview

    private fun followUpKey(mail: Stored) = mail.header.messageId ?: "${mail.account}/${mail.mailbox}/${mail.header.uid}"

    /**
     * Sent mails of these accounts that asked something, are 3–14 days old and got no answer yet: they come back to the
     * top of the inbox. An answer (any mail of the conversation from someone else, after it) lets them go by themselves.
     */
    fun followUps(boxes: List<Pair<Long, String>>): List<Stored> {
        if (!followUpOn) return emptyList()
        val now = clock(); val day = 86_400_000L
        val done = store.followUpsDone()
        return boxes.map { it.first }.distinct().flatMap { account ->
            val me = accounts().firstOrNull { it.id == account }?.email?.lowercase() ?: return@flatMap emptyList()
            val sent = store.mailboxOf(account, Mailbox.Role.SENT) ?: return@flatMap emptyList()
            store.list(listOf(account to sent), limit = 300).filter { m ->
                val age = now - m.header.date
                age >= Smart.FOLLOW_UP_DAYS * day && age <= Smart.FOLLOW_UP_UNTIL_DAYS * day && followUpKey(m) !in done &&
                    m.header.to.any { it.lowercase() != me } &&
                    (m.header.thread ?: m.header.messageId)?.let { t ->
                        store.conversation(account, t).none { it.header.date > m.header.date && it.header.fromAddress.lowercase() != me }
                    } != false &&
                    Smart.asksQuestion(textOf(m))
            }
        }.sortedByDescending { it.header.date }
    }

    fun followUpDone(mail: Stored) {
        store.setFollowUpDone(followUpKey(mail))
        version.intValue++
    }

    /** Wichtig as the list shows it (card 84671f71, like Apple Mail): a mail read there keeps its place until the mailbox
     *  is left or the user pulls to refresh – no row jumps away under the finger. [list] is the mailbox shown; with
     *  [top] false (no Wichtig there) it only notes the change. Twin of model.important_kept. Called off the main thread. */
    @Synchronized
    fun importantKept(list: Any, mails: List<Stored>, top: Boolean): List<Stored> {
        if (keptImportant.first != list) keptImportant = list to emptySet()
        if (!top) return emptyList()
        val now = priority(mails).map { keyOf(it) }.toSet()
        val kept = if (priorityOn) keptImportant.second else emptySet()
        val shown = mails.filter { keyOf(it) in now || keyOf(it) in kept }
        keptImportant = list to shown.map { keyOf(it) }.toSet()
        return shown
    }

    /** The user pulls to refresh: what was read leaves Wichtig now. */
    @Synchronized
    fun forgetKeptImportant() { keptImportant = null to emptySet() }

    private var keptImportant: Pair<Any?, Set<String>> = null to emptySet()
    private fun keyOf(m: Stored) = "${m.account}/${m.mailbox}/${m.header.uid}"

    /** Wichtig: unread, from the last two days, and from a VIP, with a Frist or Termin, or a question to me by name. */
    fun priority(mails: List<Stored>): List<Stored> {
        if (!priorityOn) return emptyList()
        val since = clock() - Smart.PRIORITY_HOURS * 3_600_000L
        val vips = store.vips().keys
        val names = accounts().associate { it.id to it.name }
        return mails.filter { m ->
            !m.header.seen && m.header.date >= since && (m.header.fromAddress.lowercase() in vips || run {
                val text = textOf(m)
                Smart.hasDeadline(m.header.subject, text) || (Smart.asksQuestion(text) && Smart.mentions(text, names[m.account].orEmpty()))
            })
        }.take(3)
    }

    fun openConversation(mail: Stored) {
        val key = mail.header.thread ?: return read(mail)
        open(Screen.Thread(mail.account, key, mail.header.subject.ifBlank { tr("Kein Betreff") }))
    }

    /** Kontaktfotos (card 6a3bf51c): photos from the own contacts in the list and the mail – off from the start. */
    var contactPhotos: Boolean
        get() = store.setting("kontaktfotos") == "1"
        set(value) { store.setSetting("kontaktfotos", if (value) "1" else "0"); if (value) askContacts(); version.intValue++ }

    /** Vor dem Löschen fragen (Apple: off). */
    /** iOS „Blockierter Absender“-Optionen (Michelle/Olaf am iPhone 25.10., card f9219d89) – same keys as Ubuntu:
     *  „Absender markieren“ shows the mark and the banner; the action keeps the mails in the inbox or moves them to the trash. */
    var blockedMarked: Boolean
        get() = store.setting("blockiert_markieren") != "0"
        set(value) { store.setSetting("blockiert_markieren", if (value) "1" else "0"); version.intValue++ }

    var blockedToTrash: Boolean
        get() = store.setting("blockiert_aktion") != "markieren"
        set(value) { store.setSetting("blockiert_aktion", if (value) "papierkorb" else "markieren"); version.intValue++ }

    /** „Blockierten Kontakt hinzufügen“: an address typed in. */
    fun block(address: String) {
        val clean = address.trim()
        if ('@' !in clean) return
        store.setBlocked(clean, true); version.intValue++
    }

    var askBeforeDeleting: Boolean
        get() = store.setting("vor_loeschen_fragen") == "1"
        set(value) { store.setSetting("vor_loeschen_fragen", if (value) "1" else "0"); version.intValue++ }

    /** A mail waiting for "Löschen?" when [askBeforeDeleting] is on. */
    val confirmTrash = mutableStateOf<Stored?>(null)

    /** Every Papierkorb button and swipe goes through here. */
    fun requestTrash(mail: Stored) {
        // Archiving is not deleting: Apple asks only before a real delete (card f67644fd).
        val archives = discardsToArchive(mail.account) && mailboxOf(mail, Mailbox.Role.TRASH) != mail.mailbox && canArchive(mail)
        if (askBeforeDeleting && !archives) confirmTrash.value = mail else trash(mail)
    }

    fun setAccountEnabled(account: Account, enabled: Boolean) {
        store.setEnabled(account.id, enabled)
        version.intValue++
        if (enabled) refresh()
    }

    fun removeAccount(account: Account) {
        store.removeAccount(account.id)
        removePassword(account.id)
        version.intValue++
        if (store.accounts().isEmpty()) { stack.clear(); stack += Screen.Mailboxes; settingsOpen.value = false; setupOpen.value = true }
    }

    // --- filter button (card 76265d7e) ---

    /** Apple's "Gefiltert nach" criteria; chosen ones all apply (and). Only what the phone knows without the server. */
    enum class Filter { UNREAD, FLAGGED, TO_ME, CC_ME, ATTACHMENTS, VIP, TODAY }

    val filterOn = mutableStateOf(false)
    /** "Ungelesen" by default, like Apple. Kept while the app runs. */
    val filters = mutableStateOf(setOf(Filter.UNREAD))

    fun toggleFilter() { filterOn.value = !filterOn.value; filterKept = null }

    /** Fehler fb4d3996 (Olaf): the mail opened from a filtered list stays in it although it is read now – until another
     *  one is opened or the filter or the mailbox changes, like Apple (twin of Ubuntu's Model._filter_kept). */
    private var filterKept: String? = null
    private fun keptKey(m: Stored) = "${m.account}/${m.mailbox}/${m.header.uid}"

    /** Filter "Accounts" (only with several): which accounts' mails; empty = all. */
    val filterAccounts = mutableStateOf<Set<Long>>(emptySet())

    fun setFilterAccount(account: Long, on: Boolean) {
        filterAccounts.value = if (on) filterAccounts.value + account else filterAccounts.value - account
    }

    // --- Streichoptionen (card a22a0387): what a swipe does ---

    enum class SwipeLeft { TRASH, ARCHIVE }
    enum class SwipeRight { SEEN, FLAG }

    var swipeLeft: SwipeLeft
        get() = runCatching { SwipeLeft.valueOf(store.setting("wischen_links")!!) }.getOrDefault(SwipeLeft.TRASH)
        set(value) { store.setSetting("wischen_links", value.name); version.intValue++ }

    var swipeRight: SwipeRight
        get() = runCatching { SwipeRight.valueOf(store.setting("wischen_rechts")!!) }.getOrDefault(SwipeRight.SEEN)
        set(value) { store.setSetting("wischen_rechts", value.name); version.intValue++ }

    fun setFilter(filter: Filter, on: Boolean) {
        val next = if (on) filters.value + filter else filters.value - filter
        filters.value = next.ifEmpty { setOf(Filter.UNREAD) }
        filterKept = null
    }

    fun filtered(mails: List<Stored>): List<Stored> {
        if (!filterOn.value) return mails
        val vips = if (Filter.VIP in filters.value) store.vips().keys else emptySet()
        val me = accounts().associate { it.id to it.email.lowercase() }
        val today = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val only = filterAccounts.value
        val kept = filterKept
        return mails.filter { m ->
            (only.isEmpty() || m.account in only) && (keptKey(m) == kept || filters.value.all { f ->
                when (f) {
                    Filter.UNREAD -> !m.header.seen
                    Filter.FLAGGED -> m.header.flagged
                    Filter.TO_ME -> m.header.to.any { me[m.account]?.let { addr -> addr in it.lowercase() } == true }
                    Filter.CC_ME -> m.header.cc.any { me[m.account]?.let { addr -> addr in it.lowercase() } == true }
                    Filter.ATTACHMENTS -> m.header.attachments
                    Filter.VIP -> m.header.fromAddress.lowercase() in vips
                    Filter.TODAY -> m.header.date >= today
                }
            })
        }
    }

    fun filterLabel(f: Filter) = when (f) {
        Filter.UNREAD -> tr("Ungelesen")
        Filter.FLAGGED -> tr("Markiert")
        Filter.TO_ME -> tr("An mich")
        Filter.CC_ME -> tr("Kopie an mich")
        Filter.ATTACHMENTS -> tr("Nur mit Anhängen")
        Filter.VIP -> tr("Nur von VIPs")
        Filter.TODAY -> tr("Nur heute")
    }

    // --- Postfächer-Übersicht (card 7592e633): favourites to show and their order, intelligent mailboxes ---

    enum class Favorite { ALL_INBOXES, VIP, UNREAD, FLAGGED, TODAY, ATTACHMENTS, TO_ME, REMIND }

    fun favoriteTitle(f: Favorite) = when (f) {
        Favorite.ALL_INBOXES -> tr("Alle Eingänge")
        Favorite.VIP -> tr("VIP")
        Favorite.UNREAD -> tr("Ungelesen")
        Favorite.FLAGGED -> tr("Markiert")
        Favorite.TODAY -> tr("Heute")
        Favorite.ATTACHMENTS -> tr("Anhänge")
        Favorite.TO_ME -> tr("An mich")
        Favorite.REMIND -> tr("Erinnern")
    }

    /** All favourites in the user's order; [shown] says which are on. Apple's start: Alle Eingänge, VIP. */
    fun favorites(): List<Pair<Favorite, Boolean>> {
        val saved = store.setting("favoriten")?.split(",")?.mapNotNull { e ->
            val on = !e.startsWith("-"); runCatching { Favorite.valueOf(e.removePrefix("-")) }.getOrNull()?.let { it to on }
        }.orEmpty()
        val base = saved.ifEmpty { listOf(Favorite.ALL_INBOXES to true, Favorite.VIP to true) }
        return base + Favorite.entries.filter { f -> base.none { it.first == f } }.map { it to false }
    }

    fun setFavorites(list: List<Pair<Favorite, Boolean>>) {
        store.setSetting("favoriten", list.joinToString(",") { (f, on) -> if (on) f.name else "-${f.name}" })
        version.intValue++
    }

    /** Mails of an intelligent mailbox: across every inbox (Markiert: across all mailboxes but trash and junk). */
    fun smartMails(smart: Filter): List<Stored> {
        val boxes = if (smart == Filter.FLAGGED) accounts().filter { it.enabled }.flatMap { a ->
            store.mailboxes(a.id).filter { it.role != Mailbox.Role.TRASH && it.role != Mailbox.Role.JUNK }.map { a.id to it.name }
        } else inboxes()
        val saved = filters.value; val on = filterOn.value
        filters.value = setOf(smart); filterOn.value = true
        return try { filtered(store.list(boxes)) } finally { filters.value = saved; filterOn.value = on }
    }

    fun openFavorite(f: Favorite) = when (f) {
        Favorite.ALL_INBOXES -> open(Screen.Messages(tr("Alle Eingänge"), inboxes()))
        Favorite.VIP -> open(Screen.Messages(tr("VIP"), inboxes(), vip = true))
        Favorite.UNREAD -> open(Screen.Messages(favoriteTitle(f), inboxes(), smart = Filter.UNREAD))
        Favorite.FLAGGED -> open(Screen.Messages(favoriteTitle(f), inboxes(), smart = Filter.FLAGGED))
        Favorite.TODAY -> open(Screen.Messages(favoriteTitle(f), inboxes(), smart = Filter.TODAY))
        Favorite.ATTACHMENTS -> open(Screen.Messages(favoriteTitle(f), inboxes(), smart = Filter.ATTACHMENTS))
        Favorite.TO_ME -> open(Screen.Messages(favoriteTitle(f), inboxes(), smart = Filter.TO_ME))
        Favorite.REMIND -> open(Screen.Messages(favoriteTitle(f), inboxes(), remind = true))
    }

    /** "Neues Postfach" on the account's server, then a sync shows it. */
    fun createMailbox(account: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        background {
            val problem = runCatching { backend.createMailbox(account, clean) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem else refresh() }
        }
    }

    /** "Postfach bearbeiten" → Sichern with a new name; the sync then shows it under that name (card 7592e633). */
    fun renameMailbox(account: Long, name: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty() || clean == name.substringAfterLast('/').substringAfterLast('.')) return
        background {
            val problem = runCatching { backend.renameMailbox(account, name, clean) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem else refresh() }
        }
    }

    /** "Postfach löschen": gone on the server with its mails; the sync takes it off the list. */
    fun deleteMailbox(account: Long, name: String) {
        background {
            val problem = runCatching { backend.deleteMailbox(account, name) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main {
                if (problem != null) this.problem.value = problem
                else {
                    store.setMailboxes(account, store.mailboxes(account).filter { it.name != name })
                    version.intValue++; refresh()
                }
            }
        }
    }

    // --- search (card d3453ff7) ---

    /** The open search: where it was started ([here] = that mailbox, null from the mailboxes) and what is typed. */
    data class Search(val here: Screen.Messages?, val text: String = "", val everywhere: Boolean = true,
                      /** Tokens like Apple's: properties (Ungelesen, Markiert, Mit Anhang, Heute) and one person. */
                      val tokens: Set<Filter> = emptySet(), val person: io.github.veritasx1.limail.data.MailStore.Person? = null)

    val search = mutableStateOf<Search?>(null)
    /** "Zuletzt gesucht": only while the app runs – searches are not kept anywhere. */
    val recentSearches = mutableStateListOf<String>()

    /** „Top-Treffer“ for this search (see [topHitsOf]). */
    fun topHits(s: Search, found: List<Stored>): List<Stored> = topHitsOf(searchWords(s.text).joinToString(" "), found)

    /** What is highlighted (card f9219d89): with operators only the words searched for, not „UND“ or a negated word. */
    fun searchWords(text: String): List<String> = io.github.veritasx1.limail.mail.SearchQuery.parse(text).let { q ->
        if (q.advanced) q.words() else text.split(Regex("\\s+")).filter { it.isNotEmpty() } }

    fun startSearch() {
        val here = screen as? Screen.Messages
        // Like Apple: "Alle Postfächer" first; the scope bar switches to the mailbox it was started from.
        search.value = Search(here, everywhere = true)
    }

    /** What „Auf dem Server suchen“ found, per search text – shown with the results while the app runs (card c26feba4). */
    private val serverHits = HashMap<String, Set<Triple<Long, String, Long>>>()
    val searchingServer = mutableStateOf(false)
    /** After a server search: how many more came (null = not searched yet for this text). */
    val serverFound = mutableStateOf<Pair<String, Int>?>(null)

    /** „Auf dem Server suchen“, like Apple's search reaching the server – only on the user's tap. */
    fun searchServer(s: Search) {
        val text = s.text.trim()
        val query = io.github.veritasx1.limail.mail.SearchQuery.parse(text)
        val asked = if (query.advanced) query.serverText() else text   // the words only, not „UND“/„NICHT“ (card f9219d89)
        if (asked.isEmpty() || searchingServer.value) return
        val boxes = if (!s.everywhere && s.here != null && s.here.boxes.isNotEmpty()) s.here.boxes
            else accounts().filter { it.enabled }.flatMap { a ->
                store.mailboxes(a.id).filter { it.role != Mailbox.Role.TRASH && it.role != Mailbox.Role.JUNK }.map { a.id to it.name } }
        searchingServer.value = true
        background {
            val result = runCatching { backend.searchServer(asked, boxes) }
            main {
                searchingServer.value = false
                result.onSuccess { (hits, came) -> serverHits[text] = hits.toSet(); serverFound.value = text to came; version.intValue++ }
                    .onFailure { problem.value = it.message ?: tr("Unbekannter Fehler") }
            }
        }
    }

    fun results(s: Search): List<Stored> {
        if (s.text.isBlank() && s.tokens.isEmpty() && s.person == null) return emptyList()
        val boxes = if (s.everywhere || s.here == null) null else s.here.boxes
        val query = io.github.veritasx1.limail.mail.SearchQuery.parse(s.text)
        // Words through the full-text index; only tokens: every mail in the scope (all mailboxes but trash and junk).
        val local = if (query.advanced) queryResults(query, boxes, s.text.trim())
            else if (s.text.isNotBlank()) store.search(s.text, limit = 500, boxes = boxes) else null
        val extra = if (query.advanced) emptyList() else serverHits[s.text.trim()].orEmpty().filter { boxes == null || (it.first to it.second) in boxes }
        val found = if (local != null) {
            val have = local.map { Triple(it.account, it.mailbox, it.header.uid) }.toSet()
            (local + extra.filter { it !in have }.mapNotNull { store.get(it.first, it.second, it.third) }).sortedByDescending { it.header.date }
        } else store.list(boxes ?: accounts().filter { it.enabled }.flatMap { a ->
                store.mailboxes(a.id).filter { it.role != Mailbox.Role.TRASH && it.role != Mailbox.Role.JUNK }.map { a.id to it.name } })
        val scoped = if (s.here?.vip == true && !s.everywhere) found.filter { isVip(it) } else found
        val who = s.person?.address?.lowercase()
        return scoped.filter { m ->
            (who == null || m.header.fromAddress.lowercase() == who || m.header.to.any { it.lowercase() == who }) &&
                (s.tokens.isEmpty() || matchesAll(m, s.tokens))
        }
    }

    /** UND/ODER/NICHT, header fields and a date (card f9219d89, twin of Ubuntu's _query_results): per OR group the index finds
     *  the candidates by the positive words, the rest is checked on the mail; without such words all mails in the scope. */
    private fun queryResults(q: io.github.veritasx1.limail.mail.SearchQuery, boxes: List<Pair<Long, String>>?, text: String): List<Stored> {
        val scope = boxes ?: accounts().filter { it.enabled }.flatMap { a ->
            store.mailboxes(a.id).filter { it.role != Mailbox.Role.TRASH && it.role != Mailbox.Role.JUNK }.map { a.id to it.name } }
        val found = LinkedHashMap<Triple<Long, String, Long>, Stored>()
        for (group in q.groups.ifEmpty { listOf(emptyList()) }) {
            val plain = q.plain(group)
            val candidates = if (plain.isNotEmpty()) store.search(plain.joinToString(" ") { it.words.joinToString(" ") }, limit = 2000, boxes = boxes)
                else store.list(scope, limit = 5000)
            for (m in candidates) {
                val k = Triple(m.account, m.mailbox, m.header.uid)
                if (k !in found && q.inRange(m.header.date) && q.groupMatches(group, m.header, m.preview)) found[k] = m
            }
        }
        // „Auf dem Server suchen“ found the first group's words somewhere in the text (card c26feba4).
        for (k in serverHits[text].orEmpty()) {
            if (k in found || boxes != null && (k.first to k.second) !in boxes) continue
            val m = store.get(k.first, k.second, k.third) ?: continue
            if (q.inRange(m.header.date) && q.groups.isNotEmpty() && q.groupMatches(q.groups[0], m.header, m.preview, serverFound = true)) found[k] = m
        }
        return found.values.sortedWith(compareByDescending<Stored> { it.header.date }.thenByDescending { it.header.uid })
    }

    /** The same criteria as the filter button, for search tokens. */
    private fun matchesAll(m: Stored, wanted: Set<Filter>): Boolean {
        val me = accounts().associate { it.id to it.email.lowercase() }
        val today = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val vips = store.vips().keys
        return wanted.all { f ->
            when (f) {
                Filter.UNREAD -> !m.header.seen
                Filter.FLAGGED -> m.header.flagged
                Filter.TO_ME -> m.header.to.any { me[m.account]?.let { a -> a in it.lowercase() } == true }
                Filter.CC_ME -> m.header.cc.any { me[m.account]?.let { a -> a in it.lowercase() } == true }
                Filter.ATTACHMENTS -> m.header.attachments
                Filter.VIP -> m.header.fromAddress.lowercase() in vips
                Filter.TODAY -> m.header.date >= today
            }
        }
    }

    /** A result was opened: remember the words (newest first, five at most). */
    fun rememberSearch(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        recentSearches.remove(t); recentSearches.add(0, t)
        while (recentSearches.size > 5) recentSearches.removeAt(recentSearches.lastIndex)
    }

    fun endSearch() { search.value = null }

    // --- reading safely (cards 3360de7f, fcca25da) ---

    /** Mails whose remote images the user loaded once ("Laden") – until the app closes, like Apple. */
    private val loadedOnce = mutableStateListOf<Stored>()

    /** Einstellungen › Datenschutz (card 49e45530, like iOS): on from the start. */
    var blockRemote: Boolean
        get() = store.setting("entfernte_blockieren") != "0"
        set(value) { store.setSetting("entfernte_blockieren", if (value) "1" else "0"); version.intValue++ }

    fun remoteAllowed(mail: Stored) = !blockRemote || mail in loadedOnce || store.remoteAllowed(mail.header.fromAddress)

    fun loadRemote(mail: Stored, always: Boolean) {
        if (always) store.setRemoteAllowed(mail.header.fromAddress, true) else loadedOnce += mail
        version.intValue++
    }

    /** A tapped link waiting for "Öffnen" (the sheet shows where it really goes). */
    val pendingLink = mutableStateOf<String?>(null)

    /** mailto: opens a new mail right here; everything else asks first. */
    fun link(url: String) {
        if (url.startsWith("mailto:", ignoreCase = true)) {
            val account = defaultAccount() ?: return
            val address = java.net.URLDecoder.decode(url.substringAfter(':').substringBefore('?'), "UTF-8")
            val subject = Regex("(?i)[?&]subject=([^&]*)").find(url)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            sendProblem.value = null
            setDraft(io.github.veritasx1.limail.mail.Draft(account.id, to = address, subject = subject))
        } else {
            pendingLink.value = io.github.veritasx1.limail.mail.SafeHtml.cleanLink(url)
        }
    }

    /** Swipe right in the list: gelesen ↔ ungelesen, the list stays where it is. */
    fun toggleSeen(mail: Stored) {
        val seen = !mail.header.seen
        store.setSeen(mail.account, mail.mailbox, mail.header.uid, seen)
        version.intValue++
        background {
            runCatching { backend.setSeen(mail, seen) }
            main { version.intValue++ }
        }
    }

    /** Shown open in a conversation (card e12171df): read, like the iPhone – here and on the server. */
    fun markSeen(mail: Stored) {
        if (mail.header.seen) return
        store.setSeen(mail.account, mail.mailbox, mail.header.uid, true)
        version.intValue++
        background {
            runCatching { backend.setSeen(mail, true) }
            main { version.intValue++ }
        }
    }

    fun markUnread(mail: Stored) {
        store.setSeen(mail.account, mail.mailbox, mail.header.uid, false)
        version.intValue++
        if ((screen as? Screen.Reading)?.mail == mail) back()
        background {
            runCatching { backend.setSeen(mail, false) }
            main { version.intValue++ }
        }
    }

    /** The colour the plain "Markieren" uses: the one chosen last (Apple: orange at first). */
    var lastFlagColor: Int
        get() = store.setting("markierung_farbe")?.toIntOrNull() ?: 1
        set(value) { store.setSetting("markierung_farbe", value.toString()) }

    fun flagWith(mail: Stored, color: Int) {
        lastFlagColor = color
        store.setFlagColor(mail.account, mail.mailbox, mail.header.uid, color)
        version.intValue++
        background {
            val problem = runCatching { backend.setFlagColor(mail, color) }.getOrElse { it.message }
            main { problem?.let { this.problem.value = it } }
        }
    }

    fun toggleFlag(mail: Stored) {
        if (!mail.header.flagged) { flagWith(mail, lastFlagColor); return }
        val flagged = !mail.header.flagged
        store.setFlagged(mail.account, mail.mailbox, mail.header.uid, flagged)
        version.intValue++
        background {
            val problem = runCatching { backend.setFlagged(mail, flagged) }.getOrElse { it.message }
            main { problem?.let { this.problem.value = it } }
        }
    }

    // --- writing (cards b78b1a60, bf1c20d0) ---

    /** The mail being written; null = no compose sheet. */
    val draft = mutableStateOf<io.github.veritasx1.limail.mail.Draft?>(
        store.setting(OPEN_DRAFT)?.takeIf { it.isNotEmpty() }?.let(io.github.veritasx1.limail.data.DraftJson::decode))
    val sending = mutableStateOf(false)
    val sendProblem = mutableStateOf<String?>(null)

    /** Who writes a new mail, like Apple (card b5693086): the account of the mail being read, else of the mailbox open now
     *  (one account's), else the Standard-Account (same setting as Ubuntu), else the first. */
    fun defaultAccount(): Account? {
        val all = accounts().filter { it.enabled }
        val here = (screen as? Screen.Reading)?.mail?.account
            ?: (screen as? Screen.Messages)?.boxes?.map { it.first }?.distinct()?.singleOrNull()
            ?: store.setting("standard_konto")?.toLongOrNull()
        return all.firstOrNull { it.id == here } ?: all.firstOrNull()
    }

    /** „Von:“ (card b5693086): another account sends – its signature takes the old one's place and „Blindkopie an mich“
     *  follows, like Apple. */
    fun setDraftAccount(id: Long) {
        val d = draft.value ?: return
        if (d.account == id) return
        val oldSig = signature(d.account).trimEnd(); val newSig = signature(id).trimEnd()
        val text = when {
            oldSig.isNotBlank() && d.text.contains(oldSig) -> d.text.replaceFirst(oldSig, newSig)
            newSig.isNotBlank() -> "\n\n" + newSig + d.text
            else -> d.text
        }
        val oldMe = accounts().firstOrNull { it.id == d.account }?.email
        val newMe = accounts().firstOrNull { it.id == id }?.email
        val bcc = if (alwaysBccMe && oldMe != null && newMe != null)
            d.bcc.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.equals(oldMe, ignoreCase = true) }.plus(newMe).distinct().joinToString(", ")
            else d.bcc
        setDraft(d.copy(account = id, text = text, bcc = bcc))
    }

    // --- Anhängen (card c75ced07) ---

    fun attach(name: String, type: String, bytes: ByteArray) {
        val d = draft.value ?: return
        val id = java.util.UUID.randomUUID().toString()
        store.putAttachment(id, bytes)
        setDraft(d.copy(files = d.files + io.github.veritasx1.limail.mail.Draft.Attached(id, name, type, bytes.size)))
    }

    fun detach(file: io.github.veritasx1.limail.mail.Draft.Attached) {
        val d = draft.value ?: return
        store.removeAttachment(file.id)
        setDraft(d.copy(files = d.files - file))
    }

    /** A received mail's attachments into a draft (Weiterleiten, a saved draft opened again). */
    private fun withFiles(d: io.github.veritasx1.limail.mail.Draft, body: Body?): io.github.veritasx1.limail.mail.Draft {
        if (body == null) return d
        val files = body.attachments.mapIndexedNotNull { i, a ->
            val bytes = body.bytes(i) ?: return@mapIndexedNotNull null
            val id = java.util.UUID.randomUUID().toString()
            store.putAttachment(id, bytes)
            io.github.veritasx1.limail.mail.Draft.Attached(id, a.name, a.type, bytes.size)
        }
        return d.copy(files = d.files + files)
    }

    private fun dropFiles(d: io.github.veritasx1.limail.mail.Draft?) = d?.files?.forEach { store.removeAttachment(it.id) }

    // --- Auswählen und Sammelaktionen (card 5a769cc0) ---

    /** A row stands for its whole conversation in this mailbox (like Apple: acting on a thread acts on all its mails here). */
    fun expand(rows: List<Stored>): List<Stored> = rows.flatMap { m ->
        val key = m.header.thread
        if (!byConversation || key == null) listOf(m) else store.conversationIn(m.account, m.mailbox, key).ifEmpty { listOf(m) }
    }.distinctBy { "${it.account}/${it.mailbox}/${it.header.uid}" }

    fun flagAll(mails: List<Stored>, on: Boolean) = mails.filter { it.header.flagged != on }.forEach { toggleFlag(it) }
    fun seenAll(mails: List<Stored>, seen: Boolean) = mails.filter { it.header.seen != seen }.forEach { toggleSeen(it) }
    /** Papierkorb for many: each into its account's trash (already there: for good) – grouped, one server job (card 060c36a4). */
    fun trashAll(mails: List<Stored>) = undoable { trashEach(mails) }

    private fun trashEach(mails: List<Stored>) = mails.filter { m ->
        val archiving = discardsToArchive(m.account) && mailboxOf(m, Mailbox.Role.TRASH) != m.mailbox && canArchive(m)
        if (archiving) archive(m)
        !archiving
    }.groupBy { m ->
        val trash = mailboxOf(m, Mailbox.Role.TRASH)
        if (trash == null || trash == m.mailbox) null else trash
    }.forEach { (target, group) -> moveAll(group, target) }

    /** What Apple creates when a server has no archive mailbox (both apps find its role by the name too). */
    val ARCHIVE_NAME = "Archive"

    /** The mailboxes moved to last, newest first (same setting as Ubuntu: „zuletzt_bewegt“). */
    fun recentTargets(): List<String> = store.setting("zuletzt_bewegt").orEmpty().split("\n").filter { it.isNotBlank() }

    fun rememberTarget(name: String) {
        store.setSetting("zuletzt_bewegt", (listOf(name) + recentTargets().filter { it != name }).take(5).joinToString("\n"))
    }

    /** Ältere E-Mails nachladen (card c26feba4): a single real mailbox that may have more on the server than here. */
    fun canLoadOlder(screen: Screen.Messages): Boolean = screen.boxes.size == 1 && !screen.vip && screen.smart == null && !screen.remind &&
        screen.smartBox == null && screen.sender == null && store.setting("vollstaendig_${screen.boxes[0].first}_${screen.boxes[0].second}") != "1"

    val loadingOlder = mutableStateOf(false)

    /** Older mails came in at the end of a list (card 45ec0bca): only that list works itself out again, off the main
     *  thread – not the whole app with a dozen database questions on the main thread, as after [version]. */
    val olderLoaded = mutableIntStateOf(0)

    /** At the end of the list, like Apple: the next 200, quietly in the background. */
    /** The newest [listLimit] mails of a plain list (card ba83cec1, 50 000 mails): LIST_PAGE more each time its end is
     *  reached, like Apple – every mail here can be reached, the first picture does not wait for all. Twin of model.mails. */
    // --- Sortieren nach (Olaf 25.10.: „wir wollen besser als apple sein“) – the iPhone has none; same keys as Ubuntu ---

    enum class SortBy(val key: String) { ATTACHMENTS("anhaenge"), DATE("datum"), FLAGGED("markierung"), FROM("von"), SIZE("groesse"),
        SUBJECT("betreff"), TO("an"), UNREAD("ungelesen") }

    var sortBy: SortBy
        get() = SortBy.entries.firstOrNull { it.key == store.setting("sortieren") } ?: SortBy.DATE
        set(value) { store.setSetting("sortieren", value.key); version.intValue++ }

    /** Like the Mac a choice of its own; by default descending (by date: newest on top). */
    var sortAscending: Boolean
        get() = store.setting("sortieren_richtung") == "auf"
        set(value) { store.setSetting("sortieren_richtung", if (value) "auf" else "ab"); version.intValue++ }

    /** Rows as the list has them (newest first) – in the chosen order; among equals the newest stays first. */
    fun <T> sortedRows(rows: List<Pair<Stored, T>>): List<Pair<Stored, T>> {
        val by = sortBy
        if (by == SortBy.DATE) return if (sortAscending) rows.reversed() else rows
        val prefix = Regex("^(\\s*(re|aw|wg|fw|fwd)\\s*:\\s*)+", RegexOption.IGNORE_CASE)
        // „Aufsteigend“ for Anhänge, Markierung, Ungelesen: the ones with attachment, flagged, unread first (like Ubuntu).
        val order: Comparator<Pair<Stored, T>> = when (by) {
            SortBy.ATTACHMENTS -> compareBy { !it.first.header.attachments }
            SortBy.FLAGGED -> compareBy { !it.first.header.flagged }
            SortBy.UNREAD -> compareBy { it.first.header.seen }
            SortBy.SIZE -> compareBy { it.first.header.size }
            SortBy.FROM -> compareBy { it.first.header.from.ifBlank { it.first.header.fromAddress }.lowercase() }
            SortBy.SUBJECT -> compareBy { it.first.header.subject.replace(prefix, "").lowercase() }
            SortBy.TO -> compareBy { it.first.header.to.firstOrNull().orEmpty().lowercase() }
            SortBy.DATE -> compareBy { 0 }
        }
        // sortedWith is stable both ways: among equals the newest stays first.
        return rows.sortedWith(if (sortAscending) order else order.reversed())
    }

    fun sortLabel(by: SortBy) = when (by) {
        SortBy.ATTACHMENTS -> tr("Anhänge"); SortBy.DATE -> tr("Datum"); SortBy.FLAGGED -> tr("Markierung"); SortBy.FROM -> tr("Von")
        SortBy.SIZE -> tr("Größe"); SortBy.SUBJECT -> tr("Betreff"); SortBy.TO -> tr("An"); SortBy.UNREAD -> tr("Ungelesen")
    }

    fun listMails(screen: Screen.Messages): List<Stored> {
        val limit = listLimit(screen)
        val mails = store.list(screen.boxes, limit = limit)
        synchronized(listFull) { if (mails.size >= limit) listFull.add(screen) else listFull.remove(screen) }
        return mails
    }

    fun listLimit(screen: Screen.Messages): Int = synchronized(listFull) { listLimits[screen] ?: listPage }

    /** The list grew by the mails below its oldest (Screens' grow): whether more are here than it shows now. */
    fun noteListFull(screen: Screen.Messages, more: Boolean) { synchronized(listFull) { if (more) listFull.add(screen) else listFull.remove(screen) } }

    /** A list shows its newest mails in steps of this (twin of model.LIST_PAGE); tests make it small. */
    var listPage = 5000
    private val listLimits = mutableMapOf<Screen.Messages, Int>()
    private val listFull = mutableSetOf<Screen.Messages>()

    fun loadOlder(screen: Screen.Messages) {
        // First the next ones already here (card ba83cec1), then the server's older ones.
        val more = synchronized(listFull) { listFull.remove(screen).also { if (it) listLimits[screen] = (listLimits[screen] ?: listPage) + listPage } }
        if (more) { olderLoaded.intValue++; return }
        if (loadingOlder.value || !canLoadOlder(screen)) return
        loadingOlder.value = true
        val (account, box) = screen.boxes[0]
        background {
            val problem = runCatching { backend.loadOlder(account, box); null }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { loadingOlder.value = false; olderLoaded.intValue++; problem?.let { this.problem.value = it } }
        }
    }

    /** Bewegen for many: gone here at once, then one job on the server and one sync – not one per mail (card 060c36a4). */
    fun moveAll(mails: List<Stored>, target: String?) = undoable {
        if (mails.isEmpty()) return@undoable
        if (target != null) undoNew?.addAll(mails.map { it to target })
        mails.forEach { store.removeMail(it.account, it.mailbox, it.header.uid) }
        version.intValue++
        if ((screen as? Screen.Reading)?.mail in mails) back()
        background {
            val problem = runCatching { backend.moveMany(mails, target) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { if (problem != null) this.problem.value = problem else refresh() }
        }
    }
    fun junkAll(mails: List<Stored>) = undoable { mails.filter { canJunk(it) && !isJunk(it) }.forEach { junk(it) } }

    // --- Widerrufen (card 2b1e434b, twin of model.py) ---

    /** The last moves as (mail as it was, target) – one user action, undone as a whole. While set, „Widerrufen“ shows. */
    val undoMoves = mutableStateOf<List<Pair<Stored, String>>>(emptyList())
    private var undoDepth = 0
    private var undoNew: MutableList<Pair<Stored, String>>? = null
    /** Where the mails were moved – „Widerrufen“ shows only there, not over a mail or sheet opened afterwards. */
    var undoScreen: Screen? = null
        private set

    /** One user action is undone as a whole – „Löschen“ may archive some mails and trash others. */
    private inline fun undoable(block: () -> Unit) {
        val outer = undoDepth == 0
        if (outer) undoNew = mutableListOf()
        undoDepth++
        try {
            block()
        } finally {
            undoDepth--
            if (outer) {
                val moves = undoNew.orEmpty()
                undoNew = null
                if (moves.isNotEmpty()) {
                    undoScreen = screen
                    undoMoves.value = moves
                    after(UNDO_MILLIS) { if (undoMoves.value === moves) dismissUndo() }   // like a toast: a few seconds
                }
            }
        }
    }

    /** What „Widerrufen“ would take back, for the bar after a move – or null. */
    fun undoTitle(): String? {
        val moves = undoMoves.value
        val (mail, target) = moves.firstOrNull() ?: return null
        val n = moves.size
        val box = store.mailboxes(mail.account).firstOrNull { it.name == target }
        return when {
            box?.role == Mailbox.Role.TRASH -> trn("In den Papierkorb gelegt", "{n} E-Mails in den Papierkorb gelegt", n)
            box?.role == Mailbox.Role.ARCHIVE || target == ARCHIVE_NAME -> trn("Archiviert", "{n} E-Mails archiviert", n)
            else -> trn("Bewegt nach „{box}“", "{n} E-Mails bewegt nach „{box}“", n, "box" to (box?.let { mailboxTitle(it) } ?: target))
        }
    }

    /** Why „Widerrufen“ did not work – shown in the same capsule, not as red text under the list (Michelle 08.10.). */
    val undoProblem = mutableStateOf<String?>(null)

    fun dismissUndo() { undoMoves.value = emptyList(); undoProblem.value = null }

    /** Widerrufen: the last moved mails back where they were – after the move itself (one background worker, in order). */
    fun undoMove(): Boolean {
        val moves = undoMoves.value
        if (moves.isEmpty()) return false
        undoMoves.value = emptyList()
        background {
            val problem = runCatching { backend.undoMove(moves) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main {
                if (problem != null) {
                    undoScreen = screen
                    undoProblem.value = problem
                    after(UNDO_MILLIS) { if (undoProblem.value === problem) undoProblem.value = null }
                }
                version.intValue++
            }
        }
        return true
    }

    // --- Benachrichtige mich (card 8224053e) ---

    fun isWatched(mail: Stored) = mail.header.thread?.let { it in store.watched() } == true

    /** Apple's „Benachrichtige mich“: a reply in this conversation always brings a Mitteilung; it ends a mute. */
    fun toggleWatch(mail: Stored) {
        val key = mail.header.thread ?: mail.header.messageId ?: return
        val on = !isWatched(mail)
        store.setWatched(key, on)
        if (on) store.setMuted(key, false)
        notice.value = if (on) tr("Du bekommst eine Mitteilung, sobald in dieser Konversation eine Antwort eintrifft.") else null
        version.intValue++
    }

    // --- Stummschalten (card bc332491) ---

    fun isMuted(mail: Stored) = mail.header.thread?.let { it in store.muted() } == true

    fun toggleMute(mail: Stored) {
        val key = mail.header.thread ?: mail.header.messageId ?: return
        val on = !isMuted(mail)
        store.setMuted(key, on)
        if (on) store.setWatched(key, false)   // muted and watched at once makes no sense
        notice.value = if (on) tr("Konversation stummgeschaltet – keine Mitteilungen mehr dafür.") else null
        version.intValue++
    }

    // --- Erinnern (card 0882e45c), Später senden (card f27e3d9d) ---

    fun remind(mail: Stored, at: Long) {
        store.setReminder(mail.account, mail.mailbox, mail.header.uid, at)
        planReminder(mail, at)
        notice.value = if (at > 0) tr("Erinnerung {when}.", "when" to Dates.reminder(at)) else null
        version.intValue++
    }

    fun remindedMails(): List<Stored> = store.reminded()

    /** Später senden: the mail waits in the Postausgang until [at], then leaves by itself (the phone must be on). */
    fun sendLater(at: Long) {
        val outgoing = draft.value ?: return
        outgoing.recipients().exceptionOrNull()?.let { sendProblem.value = it.message; return }
        store.queue(outgoing.account, io.github.veritasx1.limail.data.DraftJson.encode(outgoing), sendAt = at)
        setDraft(null)
        planSend(at)
        notice.value = tr("Wird {when} gesendet.", "when" to Dates.reminder(at))
        version.intValue++
    }

    // --- Absender blockieren, Abmelden (card 4a9b50d5), Absender antippen (card 327742e8) ---

    fun isBlocked(mail: Stored) = isBlockedAddress(mail.header.fromAddress)
    fun isBlockedAddress(address: String) = address.lowercase() in store.blocked()

    fun setBlocked(mail: Stored, blocked: Boolean) = setBlockedAddress(mail.header.fromAddress, mail.header.from, blocked)

    fun setBlockedAddress(address: String, name: String, blocked: Boolean) {
        store.setBlocked(address, blocked)
        notice.value = if (blocked) tr("{sender} ist blockiert. Neue E-Mails davon landen direkt im Papierkorb.", "sender" to name.ifBlank { address })
            else null
        version.intValue++
    }

    /** Where a search hit lives: the mailbox's name (and the account's, with several) – Eingang and Gesendet look apart. */
    fun placeOf(mail: Stored): String {
        val box = store.mailboxes(mail.account).firstOrNull { it.name == mail.mailbox }
        val title = box?.let { io.github.veritasx1.limail.ui.mailboxTitle(it) } ?: mail.mailbox
        return if (accounts().size > 1) "$title – ${accounts().firstOrNull { it.id == mail.account }?.label.orEmpty()}" else title
    }

    fun isVipAddress(address: String) = address.lowercase() in store.vips()

    fun toggleVipAddress(address: String, name: String) {
        store.setVip(address, name.ifBlank { address }, !isVipAddress(address))
        version.intValue++
    }

    /** A name for an address the mails here already gave (a recipient line has only addresses). */
    fun knownName(address: String): String = store.nameOf(address)

    fun blockedSenders(): List<String> = store.blocked().sorted()
    fun unblock(address: String) { store.setBlocked(address, false); version.intValue++ }

    /**
     * "Abmelden": One-Click (RFC 8058) when the list offers it – one quiet request, as Apple does; else a mail to the
     * list's unsubscribe address; else its web page, after asking (the link sheet). Always only on the user's tap.
     */
    fun unsubscribe(mail: Stored, body: Body) {
        val https = body.unsubscribe.firstOrNull { it.startsWith("https://", ignoreCase = true) }
        val mailto = body.unsubscribe.firstOrNull { it.startsWith("mailto:", ignoreCase = true) }
        when {
            https != null && body.oneClick -> background {
                val problem = runCatching { backend.oneClickUnsubscribe(https) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
                main {
                    if (problem == null) markUnsubscribed(mail)
                    notice.value = problem ?: tr("Abgemeldet. Von dieser Liste kommen keine E-Mails mehr."); problem?.let { this.problem.value = it }
                }
            }
            mailto != null -> {
                val address = java.net.URLDecoder.decode(mailto.substringAfter(':').substringBefore('?'), "UTF-8")
                val subject = Regex("(?i)[?&]subject=([^&]*)").find(mailto)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: "unsubscribe"
                transmit(io.github.veritasx1.limail.mail.Draft(mail.account, to = address, subject = subject, text = "unsubscribe"))
                markUnsubscribed(mail)
                notice.value = tr("Abmeldung gesendet.")
            }
            https != null -> pendingLink.value = https   // a web page: only the user knows whether it worked there
        }
    }

    /** Unsubscribed from this sender's list (card d26956c4) – kept, so the banner says so instead of offering it again. */
    fun isUnsubscribed(mail: Stored) = store.setting("abgemeldet_${mail.header.fromAddress.lowercase()}") != null

    private fun markUnsubscribed(mail: Stored) {
        store.setSetting("abgemeldet_${mail.header.fromAddress.lowercase()}", System.currentTimeMillis().toString())
        version.intValue++
    }

    /** What „Abmelden“ will do, said before (Apple's sheet names it too). */
    fun unsubscribeWhat(body: Body): String {
        val https = body.unsubscribe.firstOrNull { it.startsWith("https://", ignoreCase = true) }
        val mailto = body.unsubscribe.firstOrNull { it.startsWith("mailto:", ignoreCase = true) }
        val host = https?.let { runCatching { java.net.URI(it).host }.getOrNull() }.orEmpty()
        return when {
            https != null && body.oneClick -> tr("LiMail schickt der Liste eine Abmelde-Anfrage ({host}). Sonst wird nichts übertragen.", "host" to host)
            mailto != null -> tr("LiMail schickt eine Abmelde-E-Mail an {address}.",
                "address" to java.net.URLDecoder.decode(mailto.substringAfter(':').substringBefore('?'), "UTF-8"))
            else -> tr("Die Abmeldeseite der Liste wird geöffnet ({host}).", "host" to host)
        }
    }

    // --- Signatur (card 0755077a): per account, empty from the start; above the quote in replies, like Apple ---

    fun signature(account: Long): String = store.setting("signatur_$account").orEmpty()

    fun setSignature(account: Long, text: String) { store.setSetting("signatur_$account", text); version.intValue++ }

    /** Verschlüsselung und Signatur (card a43b03f3): what LiMail knows about keys – same store, no extra state. */
    val keychain = io.github.veritasx1.limail.data.Keychain(store)

    /** The account's signature above the quote (Apple), and its Signieren/Verschlüsseln defaults (card a43b03f3). */
    private fun signed(d: io.github.veritasx1.limail.mail.Draft): io.github.veritasx1.limail.mail.Draft {
        val sig = signature(d.account).trimEnd()
        var out = if (sig.isBlank()) d else d.copy(text = "\n\n" + sig + d.text.ifEmpty { "" })
        // „Immer Blindkopie an mich“ like iOS (card 2aa72fd5): one's own address in Blindkopie, once. Same setting as Ubuntu.
        val me = accounts().firstOrNull { it.id == out.account }?.email
        if (alwaysBccMe && me != null && !out.bcc.contains(me, ignoreCase = true))
            out = out.copy(bcc = listOf(out.bcc.trim(), me).filter { it.isNotEmpty() }.joinToString(", "))
        if (keychain.enabled && keychain.kind(out.account) != null) {
            val (sign, encrypt) = keychain.defaults(out.account)
            out = out.copy(sign = sign || out.sign, encrypt = encrypt || out.encrypt)
        }
        return out
    }

    /** Pulled down (card 4feab07b): the mail being written waits as a bar over the list, like the iPhone. */
    val draftMinimized = mutableStateOf(false)

    fun minimizeDraft() { if (draft.value != null) draftMinimized.value = true }

    /** A tap on the bar – and any new mail while one waits: the waiting one comes back first, so nothing written is lost. */
    fun restoreDraft(): Boolean {
        if (!draftMinimized.value || draft.value == null) return false
        draftMinimized.value = false
        return true
    }

    fun compose() {
        if (restoreDraft()) return
        val account = defaultAccount() ?: return
        sendProblem.value = null
        setDraft(signed(io.github.veritasx1.limail.mail.Draft(account.id)))
    }

    fun reply(mail: Stored, body: Body?, all: Boolean = false) {
        if (restoreDraft()) return
        val me = accounts().firstOrNull { it.id == mail.account }?.email ?: return
        sendProblem.value = null
        val reply = io.github.veritasx1.limail.mail.Draft.reply(mail, body, me, all, quoteLevel = quoteLevel)
        // An encrypted mail is answered encrypted (Apple does the same).
        setDraft(signed(if (body?.security?.encrypted == true) reply.copy(sign = true, encrypt = true) else reply))
    }

    // --- Zusammenspiel (card 70d42583) ---

    fun makeEvent(mail: Stored, body: Body?) = handOver(io.github.veritasx1.limail.data.Handover.event(mail, body, clock()))

    fun shareAsNote(mail: Stored, body: Body?) = handOver(io.github.veritasx1.limail.data.Handover.note(mail, body))

    /** From another app (Teilen, mailto:): a new mail with what came – shown in the sheet, nothing is sent by itself. */
    fun composeFrom(to: String, cc: String, bcc: String, subject: String, text: String) {
        if (restoreDraft()) return
        val account = defaultAccount() ?: return
        sendProblem.value = null
        val d = signed(io.github.veritasx1.limail.mail.Draft(account.id, to = to, cc = cc, bcc = bcc, subject = subject))
        setDraft(d.copy(text = text + d.text))
    }

    fun openLink(messageId: String) { store.byMessageId(messageId)?.let { read(it) } }

    fun forward(mail: Stored, body: Body?) {
        if (restoreDraft()) return
        sendProblem.value = null
        setDraft(withFiles(signed(io.github.veritasx1.limail.mail.Draft.forward(mail, body)), body))
    }

    // --- Entwürfe (card 2896be5c) ---

    /** Every change to the mail being written goes through here and is kept in the encrypted database at once. */
    fun setDraft(d: io.github.veritasx1.limail.mail.Draft?, keep: Boolean = true) {
        draft.value = d
        if (d == null) draftMinimized.value = false
        if (keep) store.setSetting(OPEN_DRAFT, d?.let(io.github.veritasx1.limail.data.DraftJson::encode) ?: "")
    }

    /** "Entwurf löschen": gone here and, if it was saved before, from the server's Entwürfe too. */
    fun discardDraft() {
        val gone = draft.value
        dropFiles(gone)
        setDraft(null)
        sendProblem.value = null
        gone?.saved?.let { saved -> background { runCatching { backend.move(saved, null) }; main { refresh() } } }
    }

    /** "Entwurf sichern": into the account's Entwürfe mailbox (replacing the earlier copy); open it there to go on. */
    fun keepDraft() {
        val kept = draft.value ?: return
        setDraft(null)
        sendProblem.value = null
        background {
            val problem = runCatching { backend.saveDraft(kept) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main {
                if (problem == null) { dropFiles(kept); refresh() }  // the server copy has them now
                else { setDraft(kept); sendProblem.value = problem }  // not saved on the server: it stays open, nothing lost
            }
        }
    }

    /** „Neue E-Mail“ held down (card 4d25a26e): the list of drafts, like the iPhone. */
    val draftsOpen = mutableStateOf(false)

    /** The newest saved drafts of all accounts (Entwürfe), for that list. */
    fun recentDrafts(limit: Int = 12): List<Stored> =
        store.list(accounts().filter { it.enabled }.mapNotNull { a -> store.mailboxOf(a.id, Mailbox.Role.DRAFTS)?.let { a.id to it } },
            limit = limit)

    fun openDraft(mail: Stored) { draftsOpen.value = false; continueDraft(mail) }

    /** A mail in Entwürfe opens for writing, like Apple – not for reading. */
    private fun continueDraft(mail: Stored) {
        if (restoreDraft()) return
        val h = mail.header
        background {
            val body = runCatching { backend.body(mail) }.getOrNull()
            main {
                sendProblem.value = null
                setDraft(withFiles(io.github.veritasx1.limail.mail.Draft(mail.account, to = h.to.joinToString(", "), cc = h.cc.joinToString(", "),
                    subject = h.subject, text = body?.let { it.text ?: it.html?.let(Body::htmlToText) }.orEmpty(), saved = mail), body))
            }
        }
    }

    // --- Senden widerrufen (card f27e3d9d) ---

    /** Seconds the mail waits before it really leaves – Apple: 10 by default (0 = off, up to 30). */
    /** Profi-Funktion „Quelltext zeigen“ (card 70468439): off from the start – iOS has none, the Mac calls it „Rohquelle“. */
    var showSource: Boolean
        get() = store.setting("profi_quelltext") == "1"
        set(value) { store.setSetting("profi_quelltext", if (value) "1" else "0"); version.intValue++ }

    /** The mail as it came, every header line – as far as it is kept on the phone (first [limit] bytes; the rest is said). */
    fun sourceOf(mail: Stored, limit: Int = 256 * 1024): Pair<String, Int>? {
        val raw = store.raw(mail.account, mail.mailbox, mail.header.uid) ?: store.keptTextOf(mail) ?: return null
        val part = raw.copyOf(minOf(raw.size, limit))
        val text = String(part, Charsets.UTF_8).let { if ('\uFFFD' in it) String(part, java.nio.charset.Charset.forName("windows-1252")) else it }
        return text to raw.size
    }

    var undoSeconds: Int
        get() = store.setting("senden_widerrufen")?.toIntOrNull() ?: 10
        set(value) { store.setSetting("senden_widerrufen", value.toString()); version.intValue++ }
    /** The mail waiting out those seconds; while set, "Senden widerrufen" shows at the bottom. */
    val pendingSend = mutableStateOf<io.github.veritasx1.limail.mail.Draft?>(null)
    private var sendTicket = 0

    fun send() {
        val outgoing = draft.value ?: return
        outgoing.recipients().exceptionOrNull()?.let { sendProblem.value = it.message; return }
        sendProblem.value = null
        setDraft(null, keep = false)  // stays in the database until it has really left: a crash in between loses nothing
        if (undoSeconds <= 0) { transmit(outgoing); return }
        pendingSend.value = outgoing
        val ticket = ++sendTicket
        after(undoSeconds * 1000L) {
            if (ticket == sendTicket && pendingSend.value === outgoing) {
                pendingSend.value = null
                transmit(outgoing)
            }
        }
    }

    /** "Senden widerrufen": nothing left the phone – the mail opens again as it was. */
    fun undoSend() {
        val waiting = pendingSend.value ?: return
        sendTicket++
        pendingSend.value = null
        setDraft(waiting)
    }

    // --- Postausgang (card 09869717) ---

    val notice = mutableStateOf<String?>(null)

    fun outbox(): List<MailStore.Queued> = store.outbox()

    /** No connection: the mail waits encrypted in the Postausgang and leaves by itself once the phone is online. */
    private fun queue(outgoing: io.github.veritasx1.limail.mail.Draft, reason: String? = null) {
        val id = store.queue(outgoing.account, io.github.veritasx1.limail.data.DraftJson.encode(outgoing))
        reason?.let { store.setQueueProblem(id, it) }
        if (draft.value == null) store.setSetting(OPEN_DRAFT, "")
        notice.value = tr("Keine Verbindung. Die E-Mail liegt im Postausgang und wird gesendet, sobald du online bist.")
        version.intValue++
        outboxWaiting()
    }

    /** Sends what waits, oldest first (on every refresh; the background worker does the same). */
    fun flushOutbox() {
        if (store.outbox().isEmpty()) return
        background {
            var sent = 0
            val done = runCatching { io.github.veritasx1.limail.data.Outbox.flush(store, backend) { sent++ } }.getOrDefault(false)
            main { version.intValue++; if (!done) outboxWaiting(); if (sent > 0 && sendSoundOn) sentSound() }
        }
    }

    /** „Später senden“ (card 9d60c389): another time, at once, or not at all – like Apple's Send Later list. */
    fun rescheduleQueued(q: MailStore.Queued, at: Long) {
        store.setSendAt(q.id, at)
        planSend(at)
        notice.value = tr("Wird {when} gesendet.", "when" to Dates.reminder(at))
        version.intValue++
    }

    fun sendQueuedNow(q: MailStore.Queued) {
        store.setSendAt(q.id, 0)
        version.intValue++
        flushOutbox()
    }

    fun deleteQueued(q: MailStore.Queued) {
        store.unqueue(q.id)
        version.intValue++
    }

    /** A mail in the Postausgang opens for writing (it leaves the queue; sending puts it back if still offline). */
    fun editQueued(q: MailStore.Queued) {
        val d = io.github.veritasx1.limail.data.DraftJson.decode(q.draft) ?: return
        store.unqueue(q.id)
        version.intValue++
        sendProblem.value = q.problem
        setDraft(d)
    }

    private fun transmit(outgoing: io.github.veritasx1.limail.mail.Draft) {
        sending.value = true
        background {
            val problem = try {
                backend.send(outgoing)
            } catch (e: io.github.veritasx1.limail.mail.NoConnection) {
                main { sending.value = false; queue(outgoing, e.reason) }
                return@background
            } catch (e: Exception) {
                e.message ?: tr("Unbekannter Fehler")
            }
            main {
                sending.value = false
                if (problem == null) {
                    if (draft.value == null) store.setSetting(OPEN_DRAFT, "")
                    if (sendSoundOn) sentSound()
                    refresh()
                } else {
                    // Not sent: the mail comes back with the reason, nothing is lost.
                    setDraft(outgoing)
                    sendProblem.value = problem
                }
            }
        }
    }

    // --- Newsletter-Werkstatt (card d716bc38) ---

    fun newsletters(): List<io.github.veritasx1.limail.mail.Newsletter.Doc> =
        store.newsletters().mapNotNull { runCatching { io.github.veritasx1.limail.mail.Newsletter.Doc.fromJson(it) }.getOrNull() }

    fun newsletter(id: String) = newsletters().firstOrNull { it.id == id }

    fun saveNewsletter(doc: io.github.veritasx1.limail.mail.Newsletter.Doc) { store.saveNewsletter(doc.id, doc.toJson()); version.intValue++ }

    fun deleteNewsletter(doc: io.github.veritasx1.limail.mail.Newsletter.Doc) {
        doc.bausteine.filter { it.bild.isNotEmpty() }.forEach { store.removeAttachment(it.bild) }
        store.deleteNewsletter(doc.id); version.intValue++
    }

    fun groups(): List<io.github.veritasx1.limail.mail.Newsletter.Group> =
        store.groups().mapNotNull { runCatching { io.github.veritasx1.limail.mail.Newsletter.Group.fromJson(it) }.getOrNull() }.sortedBy { it.name.lowercase() }

    fun group(id: String) = groups().firstOrNull { it.id == id }

    fun saveGroup(g: io.github.veritasx1.limail.mail.Newsletter.Group) { store.saveGroup(g.id, g.toJson()); version.intValue++ }

    fun deleteGroup(g: io.github.veritasx1.limail.mail.Newsletter.Group) { store.deleteGroup(g.id); version.intValue++ }

    fun newNewsletter(templateId: String): io.github.veritasx1.limail.mail.Newsletter.Doc {
        val doc = io.github.veritasx1.limail.mail.Newsletter.new(templateId).copy(gruppe = groups().firstOrNull()?.id.orEmpty(),
            konto = defaultAccount()?.id ?: 0)
        saveNewsletter(doc)
        return doc
    }

    fun newsletterContext(doc: io.github.veritasx1.limail.mail.Newsletter.Doc, group: io.github.veritasx1.limail.mail.Newsletter.Group?,
                          account: Account, vorname: String = "") = io.github.veritasx1.limail.mail.Newsletter.Context(
        vorname = vorname, anredeAlle = group?.anrede ?: "zusammen", absenderName = account.name, absenderAdresse = account.email,
        gruppe = group?.name.orEmpty(), abmelden = io.github.veritasx1.limail.mail.Newsletter.unsubscribeLink(account.email, doc.titel),
        hinweis = tr("Du bekommst diese E-Mail, weil du in der Liste „{gruppe}“ von {absender} stehst."), abmeldenText = tr("Abmelden"))

    fun newsletterImages(doc: io.github.veritasx1.limail.mail.Newsletter.Doc): Map<String, Pair<String, ByteArray>> =
        doc.bausteine.filter { it.art == "bild" && it.bild.isNotEmpty() }.mapNotNull { b ->
            store.attachment(b.bild)?.let { b.bild to (io.github.veritasx1.limail.mail.Newsletter.imageType(it) to it) }
        }.toMap()

    fun addNewsletterImage(bytes: ByteArray): String {
        val id = java.util.UUID.randomUUID().toString()
        store.putAttachment(id, io.github.veritasx1.limail.mail.Newsletter.scaleImage(bytes))
        return id
    }

    /** Into the Postausgang – one mail per person (with their first name) or one with Bcc. Returns how many mails, or a
     *  problem in words. Only the first of many personal mails is kept in "Gesendet". */
    /** Builds and queues off the main thread (card e87da5a5: building on it crashed), then tells [onDone] – count or problem. */
    fun sendNewsletterLater(doc: io.github.veritasx1.limail.mail.Newsletter.Doc, group: io.github.veritasx1.limail.mail.Newsletter.Group?,
                            account: Account?, onDone: (Any) -> Unit) {
        sending.value = true
        background {
            val result = runCatching { sendNewsletter(doc, group, account) }.getOrElse { it.message ?: tr("Unbekannter Fehler") }
            main { sending.value = false; onDone(result) }
        }
    }

    fun sendNewsletter(doc: io.github.veritasx1.limail.mail.Newsletter.Doc, group: io.github.veritasx1.limail.mail.Newsletter.Group?, account: Account?): Any {
        if (account == null) return tr("Kein Account")
        val people = group?.active.orEmpty()
        if (people.isEmpty()) return tr("In dieser Liste steht niemand (oder alle haben sich abgemeldet).")
        val images = newsletterImages(doc)
        val N = io.github.veritasx1.limail.mail.Newsletter
        val subject = doc.betreff.ifBlank { doc.titel }
        val mails = if (doc.einzeln) people.map { m ->
            val to = if (m.name.isNotBlank()) "\"${m.name}\" <${m.adresse}>" else m.adresse
            Triple(io.github.veritasx1.limail.mail.Draft(account.id, to = to, subject = subject, noCopy = true),
                N.buildMail(doc, newsletterContext(doc, group, account, N.firstName(m.name)), account.name, account.email, to, images = images), Unit)
        } + run {
            // Card bc500c51 (Olaf 07.10.): "Gesendet" keeps one record instead – never sent, To: everyone, the general greeting,
            // „X-LiMail-Einzeln: <group>“; LiMail shows „Einzeln gesendet an N Personen aus …“ with the list.
            val everyone = people.joinToString(", ") { m -> if (m.name.isNotBlank()) "\"${m.name}\" <${m.adresse}>" else m.adresse }
            // One's own record: no List-Unsubscribe, so no „Abmelden“ banner on it (Michelle 07.10.).
            val record = N.buildMail(doc, newsletterContext(doc, group, account), account.name, account.email, everyone, images = images).let { raw ->
                val text = String(raw, Charsets.ISO_8859_1)
                val head = text.substringBefore("\r\n\r\n")
                (head.split(Regex("\r\n(?![ \t])")).filterNot { it.lowercase().startsWith("list-unsubscribe") }.joinToString("\r\n") +
                    text.substring(head.length)).toByteArray(Charsets.ISO_8859_1)
            }
            val head = "X-LiMail-Einzeln: " + jakarta.mail.internet.MimeUtility.encodeText(group!!.name, "UTF-8", "Q") + "\r\n"
            listOf(Triple(io.github.veritasx1.limail.mail.Draft(account.id, to = account.email, subject = subject, copyOnly = true),
                head.toByteArray(Charsets.US_ASCII) + record, Unit))
        } else listOf(Triple(io.github.veritasx1.limail.mail.Draft(account.id, to = account.email, bcc = people.joinToString(", ") { it.adresse },
            subject = doc.betreff.ifBlank { doc.titel }),
            N.buildMail(doc, newsletterContext(doc, group, account), account.name, account.email, account.email, people.map { it.adresse }, images), Unit))
        for ((draft, raw, _) in mails) {
            val id = java.util.UUID.randomUUID().toString()
            store.putAttachment(id, raw)
            store.queue(account.id, io.github.veritasx1.limail.data.DraftJson.encode(draft.copy(raw = id)))
        }
        version.intValue++
        flushOutbox()
        return mails.count { !it.first.copyOnly }
    }

    private companion object {
        const val OPEN_DRAFT = "offener_entwurf"
        /** Never a trash or junk mailbox, never emptied by „Alle löschen“ or a deadline (card 06ad5f68). */
        val NEVER_EMPTIED = setOf(Mailbox.Role.INBOX, Mailbox.Role.DRAFTS, Mailbox.Role.SENT, Mailbox.Role.ARCHIVE)
    }
}

/** Like the Mac/iPhone (card 9d60c389): „Top-Treffer“ – every word at a word start in sender or subject, newest first,
 *  at most three – only when there are more than three hits in all. The twin of Ubuntu's search_rows. */
fun topHitsOf(text: String, found: List<Stored>): List<Stored> {
    val words = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty() || found.size <= 3) return emptyList()
    return found.filter { m ->
        val hay = "${m.header.from} ${m.header.fromAddress} ${m.header.subject}".lowercase()
        words.all { w -> Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(w)).containsMatchIn(hay) }
    }.take(3)
}

