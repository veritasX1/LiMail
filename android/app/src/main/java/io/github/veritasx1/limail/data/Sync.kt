package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox

/**
 * Brings one account up to date (card 5da3fb2d): the server's mailboxes, the newest headers of the
 * mailboxes the user sees most, and preview lines for new mails. The server stays the truth – flags
 * changed elsewhere come back, mails deleted elsewhere go.
 */
class Sync(private val store: MailStore,
           /** The backend's way to open a mail – it also opens signed and encrypted ones (card a43b03f3). */
           private val opener: (ByteArray, String) -> Body = { raw, _ -> Body.parse(raw) },
           /** Each step and its time (card 761bc242) – roles and numbers only, never names; the phone writes it to logcat. */
           private val log: (String) -> Unit = {},
           private val client: (Account) -> MailClient) {

    /** [newInInbox]: mails that arrived in the inbox since the last sync – what a notification tells about. */
    data class Result(val newMails: Int, val mailboxes: Int, val newInInbox: List<Stored> = emptyList())

    /** [depth]: how many of the newest mails per mailbox are kept on the phone. [mail]: a client already connected
     *  (the backend's, which replayed offline actions on it first). */
    /** [onInbox]: the inboxes are done – the list can show new mail before the other mailboxes are through. */
    /** What a sync does (card 761bc242): the open app the [INBOX] first, the [OTHERS] after it; the background all. */
    enum class Scope { INBOX, OTHERS, ALL }

    fun account(account: Account, depth: Int = 200, roles: Set<Mailbox.Role> = DEFAULT_ROLES, mail: MailClient = client(account),
                onInbox: () -> Unit = {}, scope: Scope = Scope.ALL): Result {
        return mail.connected { accountWith(mail, account, depth, roles, onInbox, scope) }
    }

    /** Runs [step] and logs how long it took. */
    private inline fun <T> timed(what: String, step: () -> T): T {
        val start = System.nanoTime()
        return step().also { log("$what ${(System.nanoTime() - start) / 1_000_000} ms") }
    }

    private fun accountWith(mail: MailClient, account: Account, depth: Int, roles: Set<Mailbox.Role>, onInbox: () -> Unit, scope: Scope): Result {
        val start = System.nanoTime()
        try { return accountTimed(mail, account, depth, roles, onInbox, scope) }
        finally { log("Konto ${account.id} $scope gesamt ${(System.nanoTime() - start) / 1_000_000} ms") }
    }

    private fun accountTimed(mail: MailClient, account: Account, depth: Int, roles: Set<Mailbox.Role>, onInbox: () -> Unit, scope: Scope): Result {
        val begun = System.nanoTime()
        var fresh = 0
        val inbox = mutableListOf<Stored>()
        // Card 761bc242 (Olaf: „blitzschnell“): which mailboxes there are (LIST) and the STATUS of each, all in one round
        // trip – then the inbox first (card 4da1fc23), then only the mailboxes whose counts changed. Every few minutes a
        // sweep also asks the others for flags changed elsewhere.
        val known = store.mailboxes(account.id)
        val sweptAt = store.setting("rundgang_${account.id}")?.toLongOrNull() ?: 0L
        val sweep = scope != Scope.INBOX && System.currentTimeMillis() - sweptAt !in 0..SWEEP_EVERY_MS
        val (boxes, status) = timed("LIST + STATUS ×${known.size}") { mail.overview(known.filter { it.role in roles }.map { it.name }) }
        val wanted = boxes.filter { it.role in roles }
        store.setMailboxes(account.id, boxes.map { b -> status[b.name]?.let { b.copy(unread = it.unread, total = it.total) } ?: b })
        if (sweep) store.setSetting("rundgang_${account.id}", System.currentTimeMillis().toString())
        val ordered = wanted.sortedBy { if (it.role == Mailbox.Role.INBOX) 0 else 1 }.filter {
            when (scope) { Scope.INBOX -> it.role == Mailbox.Role.INBOX; Scope.OTHERS -> it.role != Mailbox.Role.INBOX; Scope.ALL -> true }
        }
        ordered.forEachIndexed { i, box ->
            val label = if (box.role == Mailbox.Role.INBOX) "Eingang" else "Postfach $i (${box.role}${if (box.virtual) ", virtuell" else ""})"
            // Gmail's views of mails that live elsewhere change with every new mail – asked only on a sweep.
            if (box.virtual && !sweep) { log("$label: bis zum Rundgang"); return@forEachIndexed }
            // The inbox's new rows show as soon as their headers are here – texts and previews follow (Michelle 24.10.).
            var told = false
            val shown = if (box.role == Mailbox.Role.INBOX) ({ log("Eingang sichtbar ${(System.nanoTime() - begun) / 1_000_000} ms"); told = true; onInbox() }) else ({})
            fresh += timed(label) { box(mail, account, box, status[box.name], boxes, depth, inbox, sweep, shown) }
            if (box.role == Mailbox.Role.INBOX && !told) onInbox()
        }
        if (scope != Scope.OTHERS && ordered.none { it.role == Mailbox.Role.INBOX }) onInbox()
        return Result(fresh, boxes.size, inbox.map { m -> store.list(listOf(m.account to m.mailbox), limit = 500).firstOrNull { it.header.uid == m.header.uid } ?: m })
    }

    /**
     * One mailbox up to date; returns how many mails were new in it. New inbox mails worth a notification go to [inbox].
     * Card 761bc242: the same counts as after the last sync = no mail came, went or was read there. Flags changed
     * elsewhere then come by CHANGEDSINCE (a few bytes) – in the inbox always, in the other mailboxes on a [sweep];
     * Gmail's HIGHESTMODSEQ is for the whole account, so it alone says nothing about one mailbox (Michelle 24.10.).
     */
    private fun box(mail: MailClient, account: Account, box: Mailbox, status: MailClient.BoxStatus?, boxes: List<Mailbox>, depth: Int,
                    inbox: MutableList<Stored>, sweep: Boolean, shown: () -> Unit = {}): Int {
        val stand = "stand_${account.id}_${box.name}"
        val seqKey = "modseq_${account.id}_${box.name}"
        val seq = store.setting(seqKey)?.toLongOrNull()
        val look = box.role == Mailbox.Role.INBOX || sweep
        val before = store.setting(stand)
        val n = when {
            status == null || status.counts != before -> {
                // Which number changed (MESSAGES/UNSEEN/UIDNEXT/UIDVALIDITY) – only numbers, for the measurement.
                log(if (status == null) "  kein STATUS (${mail.statusProblems[box.name] ?: "keine Antwort"})" else "  geändert: ${before ?: "–"} → ${status.counts}")
                // Only additions (as many more mails as UIDNEXT rose, same UIDVALIDITY): just the new headers and the
                // flags changed since – not the 200 flags again (card 761bc242).
                var old = before?.split('/')?.mapNotNull { it.toLongOrNull() }
                if (status != null && old != null && old.size == 4 && old[3] != 0L && status.uidValidity != 0L && old[3] != status.uidValidity) {
                    // New UIDVALIDITY (the mailbox was made anew): the old UIDs mean nothing now – a new mail with a reused
                    // UID would inherit an old one's head, text and „gesehen“ and fall under the deadline at once (Michelle, 06ad5f68).
                    log("  UIDVALIDITY ${old[3]} → ${status.uidValidity}: Postfach neu gelesen")
                    store.clearMailbox(account.id, box.name)
                    old = null
                }
                val added = status != null && old != null && old.size == 4 && seq != null && status.modseq > 0 &&
                    old[3] == status.uidValidity && status.total - old[0] == status.uidNext - old[2] && status.total > old[0]
                if (added) {
                    val n = boxChanged(mail, account, box, boxes, depth, inbox, emptyList<MailClient.FlagState>() to
                        mail.arrivedSince(box.name, old!![0].toInt(), old[2]), shown)
                    // Flags changed elsewhere meanwhile – after the new rows are on screen.
                    val here = store.sizes(account.id, box.name).keys
                    store.putFlags(account.id, box.name, mail.changedSince(box.name, seq!!).filter { it.uid in here })
                    n
                } else boxChanged(mail, account, box, boxes, depth, inbox, shown = shown)
            }
            !look -> { log("  unverändert"); return 0 }   // its modseq stays: the next sweep asks from there
            status.modseq > 0 && seq != null -> {
                if (status.modseq != seq) {
                    val changed = mail.changedSince(box.name, seq)
                    val here = store.sizes(account.id, box.name).keys
                    store.putFlags(account.id, box.name, changed.filter { it.uid in here })
                    log("  nur Markierungen: ${changed.size}")
                } else log("  unverändert")
                0
            }
            else -> boxChanged(mail, account, box, boxes, depth, inbox)   // without CONDSTORE flags only show in a full look
        }
        // Only now: a sync broken off in between does it again next time.
        status?.let { store.setSetting(stand, it.counts); store.setSetting(seqKey, it.modseq.toString()) }
        return n
    }

    /** [delta]: only additions – (changed flags, new headers) from [MailClient.arrivedSince]; nothing went then.
     *  [shown]: the new headers are in the store (the list can show them). */
    private fun boxChanged(mail: MailClient, account: Account, box: Mailbox, boxes: List<Mailbox>, depth: Int, inbox: MutableList<Stored>,
                           delta: Pair<List<MailClient.FlagState>, List<io.github.veritasx1.limail.mail.Header>>? = null, shown: () -> Unit = {}): Int {
        val sizes = store.sizes(account.id, box.name)
        val known = sizes.keys
        // The very first look at a mailbox only learns what is there; from then on whatever comes is new – even if the
        // mailbox was empty the first time.
        val seenBefore = known.isNotEmpty() || store.setting("abgeglichen_${account.id}_${box.name}") == "1"
        // Only the flags of mails already here, whole headers only for new ones (card 4da1fc23).
        val (states, new) = delta ?: mail.changes(box.name, depth, known)
        store.putHeaders(account.id, box.name, new)
        store.putFlags(account.id, box.name, states.filter { it.uid in known })
        if (delta == null) {
            // Mails gone from the server go here too. Fewer than [depth] mails = the whole mailbox came, so every older
            // UID can be checked; otherwise only from the oldest asked-about one on (older ones were not asked about).
            val uids = states.map { it.uid }
            val from = if (states.size < depth) 0L else uids.min()
            store.removeMissing(account.id, box.name, from..Long.MAX_VALUE, uids.toSet())
        }
        // Newsletter-Werkstatt (card d716bc38): an answer "Abmelden: …" takes the person off the lists by itself.
        if (box.role == Mailbox.Role.INBOX && seenBefore) new.filter { io.github.veritasx1.limail.mail.Newsletter.isUnsubscribe(it.subject) }
            .forEach { io.github.veritasx1.limail.mail.Newsletter.unsubscribeEverywhere(store, it.fromAddress) }
        // Blocked senders: their new mails go to the trash at once (on the server too) – never a notification.
        // Same keys as Ubuntu (card f9219d89): „blockiert_filter“ off = nothing happens; „blockiert_aktion“ = „markieren“ keeps them
        // in the inbox with a banner (no notification either), else they go to the trash.
        val blocked = if (store.setting("blockiert_filter") == "0") emptySet() else store.blocked()
        val trash = store.mailboxOf(account.id, Mailbox.Role.TRASH)
        if ((box.role == Mailbox.Role.INBOX || box.role == Mailbox.Role.JUNK) && blocked.isNotEmpty() && trash != null &&
            store.setting("blockiert_aktion") != "markieren") {   // also from Werbung, like Apple (Olaf 07.10.)
            for (h in new.filter { it.fromAddress.lowercase() in blocked }) {
                if (runCatching { mail.move(box.name, h.uid, trash) }.isSuccess) store.removeMail(account.id, box.name, h.uid)
            }
        }
        // The list may show the new rows now (blocked senders' mails are gone already); texts and previews follow.
        if (new.isNotEmpty()) shown()
        // The whole mail is fetched once: its preview line, and the mail itself kept (encrypted) for reading offline
        // (card 09869717). Here only the new ones, a few at a time so the first are readable at once; older ones still
        // without text come after the sync, by [backfill] (card 0762c67c: 200 per mailbox here made a Gmail sync 6¾ min
        // long, and a new mail's text waited for all of them).
        val newByUid = new.associateBy { it.uid }
        val textsFrom = System.nanoTime()
        if (new.isNotEmpty()) log("  Texte holen: ${new.size}")
        for (chunk in new.filter { it.size <= OFFLINE_MAX_BYTES }.map { it.uid }.chunked(FILL_CHUNK)) {
            val raws = runCatching { mail.raws(box.name, chunk) }.getOrDefault(emptyMap())
            for ((uid, raw) in raws) {
                store.putRaw(account.id, box.name, uid, raw)
                newByUid[uid]?.let { h ->
                    val opened = runCatching { opener(raw, h.fromAddress) }.getOrNull()
                    store.setPreview(account.id, box.name, uid, opened?.let { runCatching { it.preview() }.getOrNull() }.orEmpty())
                    opened?.subject?.let { store.setSubject(account.id, box.name, uid, it) }   // protected headers (card 035f022c)
                }
            }
        }
        if (new.isNotEmpty()) log("  Texte gespeichert nach ${(System.nanoTime() - textsFrom) / 1_000_000} ms")
        // Regeln (card b5eaee95): on new inbox mails, once their text is known. Not on a first sync – setting up an
        // account must not move a whole old inbox around.
        val handled = if (box.role == Mailbox.Role.INBOX && seenBefore && new.isNotEmpty())
            applyRules(account, mail, boxes, box.name, new.filter { it.fromAddress.lowercase() !in blocked }.map { it.uid }) else emptyMap()
        // A first sync of a mailbox (nothing known yet) is not "new mail" – no flood of notifications after setup.
        if (!seenBefore) store.setSetting("abgeglichen_${account.id}_${box.name}", "1")
        if (box.role == Mailbox.Role.INBOX && seenBefore)
            inbox += new.filter { !it.seen && it.fromAddress.lowercase() !in blocked && handled[it.uid] != true }
                .map { Stored(account.id, box.name, it) }
        return new.size
    }

    /**
     * Keeps the next few mails still without text for reading offline (card 0762c67c) – the inbox first, newest first,
     * big ones left out. Returns how many came; 0 = all of this account is here. Small steps, so whatever the user does
     * in between gets its turn.
     */
    fun backfill(account: Account, mail: MailClient, roles: Set<Mailbox.Role> = DEFAULT_ROLES, limit: Int = FILL_CHUNK): Int {
        val boxes = store.mailboxes(account.id).filter { it.role in roles }.sortedBy { if (it.role == Mailbox.Role.INBOX) 0 else 1 }
        for (box in boxes) {
            val kept = store.rawUids(account.id, box.name)
            val wanted = store.sizes(account.id, box.name).filter { (uid, size) -> uid > 0 && uid !in kept && size <= OFFLINE_MAX_BYTES }
                .keys.sortedDescending().take(limit)
            if (wanted.isEmpty()) continue
            val raws = mail.raws(box.name, wanted)
            for ((uid, raw) in raws) store.putRaw(account.id, box.name, uid, raw)
            // Gone on the server meanwhile: the next sync removes them; until then not asked for again and again.
            if (raws.isNotEmpty()) return raws.size
        }
        return 0
    }

    /**
     * Runs the switched-on rules over these new mails. Returns per UID whether the mail is out of sight now (moved,
     * in the trash or marked read – then no notification); a mail matching no rule is not in the map.
     */
    private fun applyRules(account: Account, mail: MailClient, boxes: List<Mailbox>, box: String, uids: List<Long>): Map<Long, Boolean> {
        val rules = Rules.decode(store.setting(Rules.RULES)).filter { it.on && it.actions.isNotEmpty() }
        if (rules.isEmpty() || uids.isEmpty()) return emptyMap()
        val senders = store.senderCategories(); val vips = store.vips().keys
        val ctx = Rules.Context(vips, { Rules.category(it, senders, vips) })
        val stored = store.list(listOf(account.id to box), limit = 1000).associateBy { it.header.uid }
        val out = HashMap<Long, Boolean>()
        for (uid in uids) {
            val m = stored[uid] ?: continue
            val actions = rules.filter { Rules.matches(it, m, ctx) }.flatMap { it.actions }
            if (actions.isEmpty()) continue
            var gone = false
            var moved = false
            // Marks and forwards first, then at most one move – after that the mail is elsewhere.
            for (a in actions.sortedBy { it.kind == RuleAction.Kind.MOVE || it.kind == RuleAction.Kind.TRASH }) {
                if (moved) break
                runCatching {
                    when (a.kind) {
                        RuleAction.Kind.READ -> { mail.setFlag(box, uid, jakarta.mail.Flags.Flag.SEEN, true); store.setSeen(account.id, box, uid, true); gone = true }
                        RuleAction.Kind.FLAG -> {
                            val color = a.value.toIntOrNull()?.coerceIn(0, 6) ?: 0
                            mail.setFlag(box, uid, jakarta.mail.Flags.Flag.FLAGGED, true); mail.setFlagColor(box, uid, color)
                            store.setFlagged(account.id, box, uid, true); store.setFlagColor(account.id, box, uid, color)
                        }
                        RuleAction.Kind.FORWARD -> if (a.value.isNotBlank()) {
                            // Weiterleiten: the text goes into the Postausgang and leaves with the next send (attachments stay).
                            val body = store.raw(account.id, box, uid)?.let(Body::parse)
                            val draft = io.github.veritasx1.limail.mail.Draft.forward(m, body).copy(account = account.id, to = a.value.trim())
                            store.queue(account.id, DraftJson.encode(draft))
                        }
                        RuleAction.Kind.MOVE, RuleAction.Kind.TRASH -> {
                            val target = if (a.kind == RuleAction.Kind.TRASH) store.mailboxOf(account.id, Mailbox.Role.TRASH)
                                else boxes.firstOrNull { it.name == a.value }?.name
                            if (target != null && target != box) {
                                mail.move(box, uid, target); store.removeMail(account.id, box, uid); gone = true; moved = true
                            }
                        }
                    }
                }
            }
            out[uid] = gone
        }
        return out
    }

    companion object {
        // Every mailbox, the own ones too (card 060c36a4: „Rezepte“ stayed empty) – like Apple.
        val DEFAULT_ROLES = Mailbox.Role.entries.toSet()
        const val PREVIEWS = 50
        /** How often the sync also looks for flags changed elsewhere in the mailboxes besides the inbox (card 761bc242). */
        const val SWEEP_EVERY_MS = 10 * 60_000L
        /** Mails per FETCH when keeping texts for offline reading – on any network (Olaf: „immer arbeitsfähig“) – small,
         *  so each lands soon and the line is free again (card 0762c67c). */
        const val FILL_CHUNK = 25
        /** Mails up to this size are kept for offline reading; bigger ones (large attachments) load when opened. */
        const val OFFLINE_MAX_BYTES = 2_000_000
    }
}
