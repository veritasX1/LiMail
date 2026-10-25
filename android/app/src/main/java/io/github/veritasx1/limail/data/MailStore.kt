package io.github.veritasx1.limail.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.json.JSONArray

data class Account(
    val id: Long,
    val name: String,
    val email: String,
    val imap: Server,
    val smtp: Server,
    /** Apple: an account can be switched off for a while without removing it. */
    val enabled: Boolean = true,
    /** Apple's „Beschreibung“ (card 52d5c104): the user's own name for the account; null = the default [label]. */
    val description: String? = null,
) {
    /** What the screens call the account – the [description], else the provider (Gmail, iCloud …), else the address. [name]
     *  is the sender's name in From, the same for all of a person's accounts (Michelle 24.10.: two „LiSoftware“). */
    val label: String get() = description?.takeIf { it.isNotBlank() } ?: io.github.veritasx1.limail.mail.Providers.byImapHost(imap.host) ?: email
}

/** A mail in the list: the server's header plus where it lives; [remindAt]: "Erinnern" time (0 = none). */
data class Stored(val account: Long, val mailbox: String, val header: Header, val preview: String = "", val remindAt: Long = 0)

/**
 * Everything LiMail keeps on the phone, in one SQLite database. In the app the database is SQLCipher
 * (encrypted, key from [Vault]); tests use plain SQLite through the same [SupportSQLiteOpenHelper].
 * Search runs over a full-text index (FTS4 – in Android's SQLite and in SQLCipher alike).
 */
class MailStore(private val helper: SupportSQLiteOpenHelper) {
    private val db: SupportSQLiteDatabase get() = helper.writableDatabase

    fun addAccount(name: String, email: String, imap: Server, smtp: Server): Long = db.insert("konten", SQLiteDatabase.CONFLICT_ABORT,
        ContentValues().apply {
            put("name", name); put("adresse", email); put("imap", imap.encode()); put("smtp", smtp.encode()); put("aktiv", 1)
        })

    fun accounts(): List<Account> = db.query("SELECT id, name, adresse, imap, smtp, aktiv FROM konten ORDER BY id").use { c ->
        c.rows { Account(c.getLong(0), c.getString(1), c.getString(2), decode(c.getString(3)), decode(c.getString(4)), c.getInt(5) == 1) }
    }.map { it.copy(description = setting("beschreibung_${it.id}")) }

    /** Apple's „Beschreibung“ (card 52d5c104); blank = back to the default. */
    fun setDescription(account: Long, description: String) = setSetting("beschreibung_$account", description.trim())

    fun setEnabled(account: Long, enabled: Boolean) {
        db.update("konten", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("aktiv", if (enabled) 1 else 0) }, "id = ?", arrayOf(account))
    }

    fun removeAccount(account: Long) = db.transaction {
        db.delete("mails", "konto = ?", arrayOf(account))
        db.delete("postfaecher", "konto = ?", arrayOf(account))
        db.delete("postausgang", "konto = ?", arrayOf(account))
        db.delete("vormerkungen", "konto = ?", arrayOf(account))
        db.delete("konten", "id = ?", arrayOf(account))
    }

    /** The server's list of mailboxes replaces ours; mails of vanished mailboxes go with them. */
    fun setMailboxes(account: Long, boxes: List<Mailbox>) = db.transaction {
        val names = boxes.map { it.name }.toSet()
        for (old in mailboxes(account).map { it.name }) if (old !in names) {
            db.delete("mails", "konto = ? AND postfach = ?", arrayOf(account, old))
            db.delete("postfaecher", "konto = ? AND name = ?", arrayOf(account, old))
        }
        for (box in boxes) db.insert("postfaecher", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
            put("konto", account); put("name", box.name); put("rolle", box.role.name); put("ungelesen", box.unread); put("gesamt", box.total)
        })
    }

    fun mailboxes(account: Long): List<Mailbox> =
        db.query("SELECT name, rolle, ungelesen, gesamt FROM postfaecher WHERE konto = ? ORDER BY name", arrayOf(account)).use { c ->
            c.rows { Mailbox(c.getString(0), Mailbox.Role.valueOf(c.getString(1)), c.getInt(2), c.getInt(3)) }
        }

    /** Merges fetched headers: new mails are added, known ones get the server's flags (their preview stays).
     *  No INSERT OR REPLACE: that deletes the row without the delete trigger and would leave the search index stale. */
    fun putHeaders(account: Long, mailbox: String, headers: List<Header>) = db.transaction {
        for (h in headers) {
            val thread = conversationOf(account, h)
            val flags = ContentValues().apply {
                put("gelesen", h.seen.int()); put("markiert", h.flagged.int()); put("beantwortet", answeredBits(h))
                put("kopie", JSONArray(h.cc).toString()); put("anhang", h.attachments.int())
                thread?.let { put("verlauf", it) }
                put("farbe", h.flagColor)
                put("kategorie", h.category.ordinal)
                // The server's date wins for known rows too: rows from before the switch to INTERNALDATE (card 152271eb)
                // still held the Date header's time and stood out of order.
                put("datum", h.date)
            }
            val changed = db.update("mails", SQLiteDatabase.CONFLICT_NONE, flags, "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, h.uid))
            if (changed == 0) db.insert("mails", SQLiteDatabase.CONFLICT_IGNORE, ContentValues(flags).apply {
                put("konto", account); put("postfach", mailbox); put("uid", h.uid); put("message_id", h.messageId)
                put("absender", h.from); put("absender_adresse", h.fromAddress); put("an", JSONArray(h.to).toString())
                put("betreff", h.subject); put("groesse", h.size); put("gesehen", System.currentTimeMillis())
            })
        }
    }

    /** The oldest server UID kept for a mailbox – where „Ältere nachladen“ goes on. One number, not every row read and
     *  decrypted for it (card 45ec0bca: up to 20 000 rows held the database while the list scrolled). */
    fun oldestUid(account: Long, mailbox: String): Long? =
        db.query("SELECT MIN(uid) FROM mails WHERE konto = ? AND postfach = ? AND uid > 0", arrayOf(account, mailbox)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    /** A mailbox's mails below [uid] (card 45ec0bca): what „Ältere nachladen“ just brought, to go onto the list's end –
     *  not the whole list read and decrypted again for 200 more. */
    /** The mails newer than [uid] – a new mail put on top of a big list without reading it all (card 761bc242). */
    fun listAbove(account: Long, mailbox: String, uid: Long): List<Stored> =
        db.query("SELECT $COLUMNS FROM mails WHERE konto = ? AND postfach = ? AND uid > ? ORDER BY datum DESC, uid DESC",
            arrayOf(account, mailbox, uid)).use { c -> c.rows { c.stored() } }

    fun listBelow(account: Long, mailbox: String, uid: Long, limit: Int = -1): List<Stored> =
        db.query("SELECT $COLUMNS FROM mails WHERE konto = ? AND postfach = ? AND uid > 0 AND uid < ? ORDER BY datum DESC, uid DESC LIMIT $limit",
            arrayOf(account, mailbox, uid)).use { c -> c.rows { c.stored() } }

    /**
     * The conversation of a mail coming in (card d863895f, like Apple: any known reference counts). Its own guess is the
     * first ID of References; if a mail it refers to is here, that mail's conversation wins – and conversations that
     * began under another of its IDs (a cut References, an answer that came first) join it. Twin of store.conversation_of.
     */
    private fun conversationOf(account: Long, h: Header): String? {
        val ids = (listOfNotNull(h.thread) + h.related).filter { it != h.messageId }.distinct()
        if (ids.isEmpty()) return h.thread
        val known = ids.firstNotNullOfOrNull { id ->
            db.query("SELECT coalesce(verlauf, message_id) FROM mails WHERE konto = ? AND message_id = ? LIMIT 1", arrayOf<Any>(account, id))
                .use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } ?: h.thread ?: return null
        // Answers that came first carry this mail's own ID as their conversation – they join too.
        val others = (ids + listOfNotNull(h.messageId)).filter { it != known }
        if (others.isNotEmpty()) db.execSQL("UPDATE mails SET verlauf = ? WHERE konto = ? AND verlauf IN (${others.joinToString { "?" }})",
            (listOf<Any>(known, account) + others).toTypedArray())
        return known
    }

    /** Mails the server no longer has (deleted elsewhere) – only among the UIDs we asked about. */
    /** All rows of a mailbox gone (new UIDVALIDITY); the kept texts go along by trigger. */
    fun clearMailbox(account: Long, mailbox: String) {
        db.delete("mails", "konto = ? AND postfach = ?", arrayOf(account, mailbox))
    }

    fun removeMissing(account: Long, mailbox: String, asked: LongRange, present: Set<Long>) = db.transaction {
        db.query("SELECT uid FROM mails WHERE konto = ? AND postfach = ? AND uid BETWEEN ? AND ?",
            arrayOf(account, mailbox, asked.first, asked.last)).use { c ->
            c.rows { c.getLong(0) }
        }.filter { it !in present }.forEach { uid ->
            db.delete("mails", "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
        }
    }

    /** The real subject of an encrypted mail (protected headers) instead of the outer placeholder (card 035f022c). */
    fun setSubject(account: Long, mailbox: String, uid: Long, subject: String) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("betreff", subject) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    fun setPreview(account: Long, mailbox: String, uid: Long, preview: String) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("vorschau", preview) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    /** Gone from this mailbox right away (moved or deleted); the next sync brings it where it went. */
    fun removeMail(account: Long, mailbox: String, uid: Long) {
        // The kept text goes with the row (trigger) – held a moment in memory for an offline move's stand-in.
        raw(account, mailbox, uid)?.let { text -> synchronized(lastRemoved) { lastRemoved[Triple(account, mailbox, uid)] = text } }
        db.delete("mails", "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    private val lastRemoved = object : LinkedHashMap<Triple<Long, String, Long>, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<Long, String, Long>, ByteArray>?) = size > 20
    }

    fun keptTextOf(mail: Stored) = keptText(mail.account, mail.mailbox, mail.header.uid)

    private fun keptText(account: Long, mailbox: String, uid: Long): ByteArray? =
        raw(account, mailbox, uid) ?: synchronized(lastRemoved) { lastRemoved.remove(Triple(account, mailbox, uid)) }

    /** Flags of known mails as the server has them now (card 4da1fc23) – the rest of each row stays as it is. */
    fun putFlags(account: Long, mailbox: String, states: List<MailClient.FlagState>) = db.transaction {
        for (f in states) db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply {
            put("gelesen", f.seen.int()); put("markiert", f.flagged.int())
            put("beantwortet", f.answered.int() or (if (f.forwarded) 2 else 0)); put("farbe", f.flagColor)
        }, "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, f.uid))
    }

    fun setFlagColor(account: Long, mailbox: String, uid: Long, color: Int) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("markiert", 1); put("farbe", color) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    fun setFlagged(account: Long, mailbox: String, uid: Long, flagged: Boolean) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("markiert", flagged.int()) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    fun setSeen(account: Long, mailbox: String, uid: Long, seen: Boolean) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("gelesen", seen.int()) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    /** Newest first, over any set of mailboxes ("Alle Eingänge" passes every inbox). */
    fun list(boxes: List<Pair<Long, String>>, limit: Int = 500): List<Stored> {
        if (boxes.isEmpty()) return emptyList()
        val where = boxes.joinToString(" OR ") { "(konto = ? AND postfach = ?)" }
        val args = boxes.flatMap { listOf(it.first, it.second) }.toTypedArray()
        // A reminder that is due puts the mail back on top (Apple: "Erinnern"), at the time it came due.
        val now = System.currentTimeMillis()
        return db.query("SELECT $COLUMNS FROM mails WHERE $where ORDER BY CASE WHEN erinnern > 0 AND erinnern <= $now THEN erinnern ELSE datum END DESC, uid DESC LIMIT $limit",
            args).use { c -> c.rows { c.stored() } }
    }

    /**
     * Whether the search index matches the mails (card 598d1afb): every mail has its entry, and the newest ones are found by
     * a word of their subject. Never FTS4's own 'integrity-check' – it answers „corrupt“, and Android's error handler then
     * deletes the whole database (found in the test).
     */
    fun searchIntact(sample: Int = 20): Boolean = runCatching {
        val missing = db.query("SELECT count(*) FROM mails WHERE rowid NOT IN (SELECT docid FROM suche_docsize)").use { c -> c.moveToFirst(); c.getLong(0) }
        if (missing > 0) return@runCatching false
        val newest = db.query("SELECT rowid, betreff FROM mails ORDER BY datum DESC LIMIT $sample").use { c -> c.rows { c.getLong(0) to c.getString(1) } }
        newest.all { (rowid, subject) ->
            val word = subject.split(Regex("[^\\p{L}\\p{N}]+")).firstOrNull { it.length >= 3 } ?: return@all true
            db.query("SELECT 1 FROM suche WHERE suche MATCH ? AND docid = ?", arrayOf<Any>("betreff:$word", rowid)).use { it.moveToFirst() }
        }
    }.getOrDefault(true)

    /** Tests only: the index loses its entries without the mails knowing (as it happened on the phone). */
    internal fun breakSearchForTest() { db.execSQL("DELETE FROM suche WHERE docid IN (SELECT rowid FROM mails)") }

    /** Builds the search index anew from the mails – cheap (headers and previews only). */
    fun rebuildSearch() { db.execSQL("INSERT INTO suche(suche) VALUES('rebuild')") }

    /** Full-text search over sender, subject and preview, newest first (card d3453ff7). */
    fun search(text: String, limit: Int = 200, boxes: List<Pair<Long, String>>? = null): List<Stored> {
        // Each typed word as a prefix ("rechn" finds "Rechnung"). One with dots, @, slashes or dashes inside is split like the
        // index does, but as a phrase: „100/100“ finds „100/100“, not every mail with a 100 in it (Michelle 07.10., f6474aa1).
        val match = text.trim().split(Regex("\\s+")).mapNotNull { typed ->
            val parts = typed.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            when (parts.size) { 0 -> null; 1 -> "${parts[0]}*"; else -> "\"" + parts.joinToString(" ") + "*\"" }
        }.joinToString(" ")
        if (match.isEmpty()) return emptyList()
        // "Aktuelles Postfach": only these mailboxes; null = all of them.
        val within = boxes?.takeIf { it.isNotEmpty() }?.joinToString(" OR ", " AND (", ")") { "(m.konto = ? AND m.postfach = ?)" } ?: ""
        val args: Array<Any> = (listOf<Any>(match) + (boxes ?: emptyList()).flatMap { listOf<Any>(it.first, it.second) }).toTypedArray()
        val found = db.query("SELECT ${COLUMNS.split(", ").joinToString(", ") { "m.$it" }} FROM mails m JOIN suche s ON s.docid = m.rowid " +
            "WHERE suche MATCH ?$within ORDER BY m.datum DESC, m.uid DESC LIMIT $limit", args).use { c -> c.rows { c.stored() } }
        if (found.isNotEmpty()) return found
        // Nothing in the index: look in the mails themselves (card 598d1afb – the index had lost moved mails). Every typed
        // word must be in sender, address, subject or preview.
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val like = words.joinToString(" AND ") { "(absender LIKE ? OR absender_adresse LIKE ? OR betreff LIKE ? OR vorschau LIKE ?)" }
        val within2 = boxes?.takeIf { it.isNotEmpty() }?.joinToString(" OR ", " AND (", ")") { "(konto = ? AND postfach = ?)" } ?: ""
        val args2: Array<Any> = (words.flatMap { w -> List(4) { "%" + w.replace("%", "").replace("_", "") + "%" } } +
            (boxes ?: emptyList()).flatMap { listOf<Any>(it.first, it.second) }).toTypedArray()
        return db.query("SELECT $COLUMNS FROM mails WHERE $like$within2 ORDER BY datum DESC, uid DESC LIMIT $limit", args2).use { c -> c.rows { c.stored() } }
    }

    // --- VIPs (card f19f122a): senders by address, across all accounts, like Apple ---

    fun vips(): Map<String, String> = db.query("SELECT adresse, name FROM vips ORDER BY name COLLATE NOCASE").use { c ->
        c.rows { c.getString(0) to c.getString(1) }
    }.toMap()

    fun setVip(address: String, name: String, vip: Boolean) {
        val key = address.trim().lowercase()
        if (vip) db.insert("vips", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("adresse", key); put("name", name.ifBlank { key }) })
        else db.delete("vips", "adresse = ?", arrayOf(key))
    }

    /** The VIP mailbox: mails from VIPs in the given mailboxes (all inboxes), newest first. */
    fun vipMails(boxes: List<Pair<Long, String>>, limit: Int = 500): List<Stored> {
        if (boxes.isEmpty()) return emptyList()
        val where = boxes.joinToString(" OR ") { "(konto = ? AND postfach = ?)" }
        val args = boxes.flatMap { listOf(it.first, it.second) }.toTypedArray()
        return db.query("SELECT $COLUMNS FROM mails WHERE ($where) AND lower(absender_adresse) IN (SELECT adresse FROM vips) " +
            "ORDER BY datum DESC, uid DESC LIMIT $limit", args).use { c -> c.rows { c.stored() } }
    }

    // --- remote content (card fcca25da): "immer für diesen Absender laden" ---

    fun remoteAllowed(address: String): Boolean =
        db.query("SELECT 1 FROM bilder_erlaubt WHERE adresse = ?", arrayOf(address.trim().lowercase())).use { it.moveToFirst() }

    fun setRemoteAllowed(address: String, allowed: Boolean) {
        val key = address.trim().lowercase()
        if (allowed) db.insert("bilder_erlaubt", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("adresse", key) })
        else db.delete("bilder_erlaubt", "adresse = ?", arrayOf(key))
    }

    // --- settings (card 1d817f45): small values, in the same encrypted database ---

    fun setting(key: String): String? = db.query("SELECT wert FROM einstellungen WHERE schluessel = ?", arrayOf(key)).use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

    fun setSetting(key: String, value: String) {
        db.insert("einstellungen", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("schluessel", key); put("wert", value) })
    }

    // --- Postausgang (card 09869717): mails written without a connection wait here, encrypted, until they can leave ---

    /** [sendAt]: "Später senden" – not before this time (0 = as soon as possible). */
    data class Queued(val id: Long, val account: Long, val draft: String, val problem: String?, val sendAt: Long = 0)

    fun queue(account: Long, draft: String, sendAt: Long = 0): Long = db.insert("postausgang", SQLiteDatabase.CONFLICT_ABORT, ContentValues().apply {
        put("konto", account); put("entwurf", draft); put("angelegt", System.currentTimeMillis()); put("senden_um", sendAt)
    })

    fun outbox(): List<Queued> = db.query("SELECT id, konto, entwurf, fehler, senden_um FROM postausgang ORDER BY id").use { c ->
        c.rows { Queued(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getLong(4)) }
    }

    fun unqueue(id: Long) { db.delete("postausgang", "id = ?", arrayOf(id)) }

    fun setSendAt(id: Long, at: Long) {
        db.update("postausgang", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("senden_um", at) }, "id = ?", arrayOf(id))
    }

    fun setQueueProblem(id: Long, problem: String?) {
        db.update("postausgang", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("fehler", problem) }, "id = ?", arrayOf(id))
    }

    // --- offline (card 09869717): whole mails kept for reading without a connection; actions waiting for one ---

    fun putRaw(account: Long, mailbox: String, uid: Long, raw: ByteArray) {
        db.insert("texte", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
            put("konto", account); put("postfach", mailbox); put("uid", uid); put("roh", raw)
        })
    }

    fun raw(account: Long, mailbox: String, uid: Long): ByteArray? =
        db.query("SELECT roh FROM texte WHERE konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid)).use { c ->
            if (c.moveToFirst()) c.getBlob(0) else null
        }

    /** UID → size of every mail kept for a mailbox (card 4da1fc23): what a sync needs to know of them, without reading
     *  and decoding whole rows. */
    fun sizes(account: Long, mailbox: String): Map<Long, Int> =
        db.query("SELECT uid, groesse FROM mails WHERE konto = ? AND postfach = ?", arrayOf(account, mailbox)).use { c ->
            HashMap<Long, Int>(c.count).apply { while (c.moveToNext()) put(c.getLong(0), c.getInt(1)) }
        }

    /** The UIDs whose whole mail is kept – one query instead of one [hasRaw] per mail. */
    fun rawUids(account: Long, mailbox: String): Set<Long> =
        db.query("SELECT uid FROM texte WHERE konto = ? AND postfach = ?", arrayOf(account, mailbox)).use { c ->
            HashSet<Long>(c.count).apply { while (c.moveToNext()) add(c.getLong(0)) }
        }

    fun hasRaw(account: Long, mailbox: String, uid: Long): Boolean =
        db.query("SELECT 1 FROM texte WHERE konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid)).use { it.moveToFirst() }

    /** What to do on the server: "bewegen" (ziel = mailbox, null = delete for good), "gelesen"/"markiert" (an = 1/0). */
    data class Pending(val id: Long, val account: Long, val mailbox: String, val uid: Long, val kind: String, val target: String?, val on: Boolean)

    fun queueAction(account: Long, mailbox: String, uid: Long, kind: String, target: String? = null, on: Boolean = false): Long =
        db.insert("vormerkungen", SQLiteDatabase.CONFLICT_ABORT, ContentValues().apply {
            put("konto", account); put("postfach", mailbox); put("uid", uid); put("art", kind); put("ziel", target); put("an", on.int())
        })

    fun pendingAction(id: Long): Pending? =
        db.query("SELECT id, konto, postfach, uid, art, ziel, an FROM vormerkungen WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) Pending(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getString(4), c.getString(5), c.getInt(6) == 1) else null
        }

    fun retarget(action: Long, target: String?) {
        db.update("vormerkungen", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("ziel", target) }, "id = ?", arrayOf(action))
    }

    /**
     * Moved while offline (card 0817df06): like Apple the mail shows in its new place at once – a stand-in with
     * uid = -action (server UIDs are positive) and its kept text, until the sync brings the real one.
     */
    fun placeStandIn(mail: Stored, target: String, action: Long, text: ByteArray? = keptText(mail.account, mail.mailbox, mail.header.uid)) {
        val uid = -action
        putHeaders(mail.account, target, listOf(mail.header.copy(uid = uid)))
        setPreview(mail.account, target, uid, mail.preview)
        text?.let { putRaw(mail.account, target, uid, it) }
    }

    fun removeStandIn(account: Long, action: Long) {
        db.delete("mails", "konto = ? AND uid = ?", arrayOf(account, -action))
        db.delete("texte", "konto = ? AND uid = ?", arrayOf(account, -action))
    }

    /** Back to where it was on the server: the mail as it was (the stand-in goes). */
    fun restore(mail: Stored, pending: Pending) {
        putHeaders(mail.account, pending.mailbox, listOf(mail.header.copy(uid = pending.uid)))
        setPreview(mail.account, pending.mailbox, pending.uid, mail.preview)
        keptText(mail.account, mail.mailbox, mail.header.uid)?.let { putRaw(mail.account, pending.mailbox, pending.uid, it) }
        removeStandIn(mail.account, pending.id)
    }

    fun pending(account: Long): List<Pending> =
        db.query("SELECT id, konto, postfach, uid, art, ziel, an FROM vormerkungen WHERE konto = ? ORDER BY id", arrayOf(account)).use { c ->
            c.rows { Pending(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getString(4), c.getString(5), c.getInt(6) == 1) }
        }

    fun done(action: Long) { db.delete("vormerkungen", "id = ?", arrayOf(action)) }

    // --- attachments of mails being written (card c75ced07), encrypted like everything else ---

    fun putAttachment(id: String, bytes: ByteArray) {
        db.insert("entwurf_anhaenge", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("id", id); put("daten", bytes) })
    }

    fun attachment(id: String): ByteArray? = db.query("SELECT daten FROM entwurf_anhaenge WHERE id = ?", arrayOf(id)).use { c ->
        if (c.moveToFirst()) c.getBlob(0) else null
    }

    fun removeAttachment(id: String) { db.delete("entwurf_anhaenge", "id = ?", arrayOf(id)) }

    // --- Adressen vorschlagen (card 91a6adad): only from mails on the phone; people written to often come first ---

    data class Person(val name: String, val address: String)

    /** The name the mails here give this address (as sender), else nothing. */
    fun nameOf(address: String): String =
        db.query("SELECT absender FROM mails WHERE lower(absender_adresse) = ? AND absender != '' ORDER BY datum DESC LIMIT 1",
            arrayOf(address.lowercase())).use { c -> if (c.moveToFirst()) c.getString(0).takeIf { !it.contains('@') }.orEmpty() else "" }

    fun suggestions(typed: String, limit: Int = 6): List<Person> {
        val t = typed.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val counts = HashMap<String, Int>(); val names = HashMap<String, String>()
        fun note(name: String, address: String, weight: Int) {
            val a = address.trim().lowercase()
            if (!a.contains('@')) return
            counts[a] = (counts[a] ?: 0) + weight
            if (name.isNotBlank() && !name.contains('@')) names.putIfAbsent(a, name.trim())
        }
        val like = "%$t%"
        db.query("SELECT absender, absender_adresse FROM mails WHERE lower(absender) LIKE ? OR lower(absender_adresse) LIKE ?", arrayOf(like, like)).use { c ->
            while (c.moveToNext()) note(c.getString(0), c.getString(1), 1)
        }
        // Addresses we wrote to (the "an" lists of sent mails) count more – they are the people one writes to.
        val sent = db.query("SELECT konto, name FROM postfaecher WHERE rolle = 'SENT'").use { c -> c.rows { c.getLong(0) to c.getString(1) } }
        for ((account, box) in sent) db.query("SELECT an FROM mails WHERE konto = ? AND postfach = ? AND lower(an) LIKE ?", arrayOf(account, box, like)).use { c ->
            while (c.moveToNext()) JSONArray(c.getString(0)).let { a -> for (i in 0 until a.length()) note("", a.getString(i), 3) }
        }
        // Like Apple (card 8d63ae6d): every typed word must begin a word of the name or the address – „er“ finds Erna, not Bernd.
        val typedWords = t.split(Regex("\\s+"))
        fun words(a: String) = (names[a].orEmpty().lowercase().split(Regex("[\\s,.()\"']+")) + a.split(Regex("[@._+\\-]+"))).filter { it.isNotEmpty() }
        fun fits(a: String) = words(a).let { w -> typedWords.all { typedWord -> w.any { it.startsWith(typedWord) } } }
        fun atStart(a: String) = a.startsWith(t) || names[a].orEmpty().lowercase().startsWith(t)
        return counts.entries.filter { fits(it.key) }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { atStart(it.key) }.thenByDescending { it.value }.thenBy { it.key })
            .take(limit).map { Person(names[it.key].orEmpty(), it.key) }
    }

    /** A whole conversation across the account's mailboxes (inbox, sent, archive …), oldest first; copies (same Message-ID) once. */
    fun conversation(account: Long, thread: String): List<Stored> =
        db.query("SELECT $COLUMNS FROM mails WHERE konto = ? AND (verlauf = ? OR message_id = ?) ORDER BY datum, uid", arrayOf(account, thread, thread)).use { c ->
            c.rows { c.stored() }   // same second (the server's arrival time): the later UID came later (card e12171df)
        }.distinctBy { it.header.messageId ?: "${it.mailbox}/${it.header.uid}" }

    /** One mail by its place (a server search hit), or null. */
    fun get(account: Long, mailbox: String, uid: Long): Stored? =
        db.query("SELECT $COLUMNS FROM mails WHERE konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid)).use { c ->
            if (c.moveToFirst()) c.stored() else null
        }

    /** A conversation's mails in one mailbox – every copy (card 060c36a4: a mail sent to oneself is in Inbox and Sent with
     *  the same Message-ID; [conversation] keeps one, so moving it from here missed the other). */
    fun conversationIn(account: Long, mailbox: String, thread: String): List<Stored> =
        db.query("SELECT $COLUMNS FROM mails WHERE konto = ? AND postfach = ? AND (verlauf = ? OR message_id = ?) ORDER BY datum",
            arrayOf(account, mailbox, thread, thread)).use { c -> c.rows { c.stored() } }

    /** How many mails each conversation of the account has (copies counted once). */
    fun threadSizes(account: Long): Map<String, Int> =
        db.query("SELECT verlauf, COUNT(DISTINCT coalesce(message_id, postfach || uid)) FROM mails WHERE konto = ? AND verlauf IS NOT NULL GROUP BY verlauf",
            arrayOf(account)).use { c -> c.rows { c.getString(0) to c.getInt(1) } }.toMap()

    // --- Absender blockieren (card 4a9b50d5): their mails go straight to the trash, like Apple ---

    /** Senders the user put into another category ("Absender kategorisieren"), by address in lower case. */
    fun senderCategories(): Map<String, Category> = db.query("SELECT adresse, kategorie FROM kategorie_absender").use { c ->
        c.rows { c.getString(0) to Category.entries.getOrElse(c.getInt(1)) { Category.PRIMARY } } }.toMap()

    fun setSenderCategory(address: String, category: Category) {
        db.insert("kategorie_absender", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
            put("adresse", address.trim().lowercase()); put("kategorie", category.ordinal)
        })
    }

    /** Nachfassen: sent mails the user said "Erledigt" to (by Message-ID, else mailbox/UID). */
    fun followUpsDone(): Set<String> = db.query("SELECT schluessel FROM nachfassen_erledigt").use { c -> c.rows { c.getString(0) } }.toSet()

    fun setFollowUpDone(key: String) {
        db.insert("nachfassen_erledigt", SQLiteDatabase.CONFLICT_IGNORE, ContentValues().apply { put("schluessel", key) })
    }

    /** A mail by its Message-ID (the link back from a note or an appointment, card 70d42583). */
    fun byMessageId(id: String): Stored? {
        val bare = id.trim('<', '>', ' ')
        return db.query("SELECT $COLUMNS FROM mails WHERE message_id = ? OR message_id = ? ORDER BY datum DESC LIMIT 1", arrayOf("<$bare>", bare))
            .use { c -> if (c.moveToFirst()) c.stored() else null }
    }

    /** The mailbox for a role: the own choice first („Postfach-Verhalten“, card f9219d89, same keys as Ubuntu), else the one
     *  the server named. „-“ is „Keine“ (only for the trash: deleted mails go for good at once). */
    fun mailboxOf(account: Long, role: Mailbox.Role): String? {
        val choice = setting("postfach_${role.name}_$account")
        val boxes = mailboxes(account)
        if (choice == "-") return null
        if (!choice.isNullOrEmpty() && boxes.any { it.name == choice }) return choice
        return boxes.firstOrNull { it.role == role }?.name
    }

    /** UIDs of the mails first seen in [mailbox] before [beforeMs] (card 06ad5f68) – never by their arrival on the server. */
    fun seenBefore(account: Long, mailbox: String, beforeMs: Long): List<Long> =
        db.query("SELECT uid FROM mails WHERE konto = ? AND postfach = ? AND gesehen > 0 AND gesehen < ?", arrayOf(account, mailbox, beforeMs))
            .use { c -> c.rows { c.getLong(0) } }

    /** true (the user said „Spam“), false („Kein Spam“) or null (nothing learned) for a sender – same table as Ubuntu. */
    fun spamVerdict(address: String): Boolean? =
        db.query("SELECT spam FROM spam_urteil WHERE adresse = ?", arrayOf(address.trim().lowercase())).use { c ->
            if (c.moveToFirst()) c.getInt(0) == 1 else null
        }

    fun setSpamVerdict(address: String, spam: Boolean) {
        val key = address.trim().lowercase()
        if (key.isNotEmpty()) db.insert("spam_urteil", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("adresse", key); put("spam", if (spam) 1 else 0) })
    }

    fun blocked(): Set<String> = db.query("SELECT adresse FROM blockiert").use { c -> c.rows { c.getString(0) } }.toSet()

    fun setBlocked(address: String, blocked: Boolean) {
        val key = address.trim().lowercase()
        if (blocked) db.insert("blockiert", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("adresse", key) })
        else db.delete("blockiert", "adresse = ?", arrayOf(key))
    }

    // --- Erinnern (card 0882e45c) ---

    fun setReminder(account: Long, mailbox: String, uid: Long, at: Long) {
        db.update("mails", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply { put("erinnern", at) },
            "konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid))
    }

    fun reminder(account: Long, mailbox: String, uid: Long): Long =
        db.query("SELECT erinnern FROM mails WHERE konto = ? AND postfach = ? AND uid = ?", arrayOf(account, mailbox, uid)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }

    /** Mails with a reminder (the "Erinnern" mailbox), soonest first. */
    fun reminded(): List<Stored> = db.query("SELECT $COLUMNS FROM mails WHERE erinnern > 0 ORDER BY erinnern").use { c -> c.rows { c.stored() } }

    // --- Stummschalten (card bc332491): conversations without notifications ---

    fun muted(): Set<String> = db.query("SELECT verlauf FROM stumm").use { c -> c.rows { c.getString(0) } }.toSet()

    /** „Benachrichtige mich“ (card 8224053e): conversations whose replies always notify – a setting, one per line. */
    fun watched(): Set<String> = setting("benachrichtigen").orEmpty().split('\n').filter { it.isNotEmpty() }.toSet()

    fun setWatched(thread: String, on: Boolean) {
        setSetting("benachrichtigen", (if (on) watched() + thread else watched() - thread).sorted().joinToString("\n"))
    }

    fun setMuted(thread: String, muted: Boolean) {
        if (muted) db.insert("stumm", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("verlauf", thread) })
        else db.delete("stumm", "verlauf = ?", arrayOf(thread))
    }

    // --- Verschlüsselung und Signatur (card a43b03f3) ---

    fun identity(account: Long): Pair<ByteArray, ByteArray>? =
        db.query("SELECT zertifikat, schluessel FROM identitaeten WHERE konto = ?", arrayOf(account)).use { c ->
            if (c.moveToFirst()) c.getBlob(0) to c.getBlob(1) else null
        }

    fun setIdentity(account: Long, cert: ByteArray?, key: ByteArray?) {
        if (cert == null || key == null) db.delete("identitaeten", "konto = ?", arrayOf(account))
        else db.insert("identitaeten", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("konto", account); put("zertifikat", cert); put("schluessel", key) })
    }

    fun certificate(address: String): ByteArray? =
        db.query("SELECT pem FROM zertifikate WHERE adresse = ?", arrayOf(address.trim().lowercase())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun rememberCertificate(address: String, pem: ByteArray) {
        db.insert("zertifikate", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
            put("adresse", address.trim().lowercase()); put("pem", pem); put("gesehen", System.currentTimeMillis())
        })
    }

    fun certificates(): List<Pair<String, ByteArray>> =
        db.query("SELECT adresse, pem FROM zertifikate ORDER BY adresse").use { c -> c.rows { c.getString(0) to c.getBlob(1) } }

    fun forgetCertificate(address: String) { db.delete("zertifikate", "adresse = ?", arrayOf(address.trim().lowercase())) }

    fun ownPgp(account: Long): ByteArray? =
        db.query("SELECT geheim FROM pgp_eigen WHERE konto = ?", arrayOf(account)).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun setOwnPgp(account: Long, secret: ByteArray?) {
        if (secret == null) db.delete("pgp_eigen", "konto = ?", arrayOf(account))
        else db.insert("pgp_eigen", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("konto", account); put("geheim", secret) })
    }

    fun putPgpKey(fingerprint: String, addresses: List<String>, key: ByteArray) {
        db.insert("pgp_fremd", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply {
            put("fingerabdruck", fingerprint); put("adressen", addresses.joinToString(",")); put("schluessel", key); put("gesehen", System.currentTimeMillis())
        })
    }

    fun pgpKeys(): List<ByteArray> = db.query("SELECT schluessel FROM pgp_fremd").use { c -> c.rows { c.getBlob(0) } }

    /** Others' OpenPGP keys for the settings list (card 96c93a75): fingerprint → addresses. */
    fun pgpKeyList(): List<Pair<String, String>> = db.query("SELECT fingerabdruck, adressen FROM pgp_fremd ORDER BY adressen").use { c ->
        c.rows { c.getString(0) to c.getString(1) }
    }

    fun forgetPgpKey(fingerprint: String) { db.delete("pgp_fremd", "fingerabdruck = ?", arrayOf(fingerprint)) }

    fun pgpKeysFor(address: String): List<ByteArray> = db.query("SELECT schluessel FROM pgp_fremd WHERE ',' || adressen || ',' LIKE ?",
        arrayOf("%," + address.trim().lowercase() + ",%")).use { c -> c.rows { c.getBlob(0) } }

    // --- Newsletter-Werkstatt (card d716bc38) ---

    fun newsletters(): List<String> = db.query("SELECT inhalt FROM newsletter ORDER BY geaendert DESC").use { c -> c.rows { c.getString(0) } }

    fun saveNewsletter(id: String, content: String) {
        db.insert("newsletter", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("id", id); put("inhalt", content); put("geaendert", System.currentTimeMillis()) })
    }

    fun deleteNewsletter(id: String) { db.delete("newsletter", "id = ?", arrayOf(id)) }

    fun groups(): List<String> = db.query("SELECT inhalt FROM gruppen").use { c -> c.rows { c.getString(0) } }

    fun saveGroup(id: String, content: String) {
        db.insert("gruppen", SQLiteDatabase.CONFLICT_REPLACE, ContentValues().apply { put("id", id); put("inhalt", content) })
    }

    fun deleteGroup(id: String) { db.delete("gruppen", "id = ?", arrayOf(id)) }

    /** Everyone LiMail knows from the mails on the phone (senders, and whom one wrote to) – for filling a group. */
    fun people(limit: Int = 500): List<Person> {
        val seen = LinkedHashMap<String, Person>()
        db.query("SELECT absender, absender_adresse FROM mails ORDER BY datum DESC").use { c ->
            while (c.moveToNext()) {
                val address = c.getString(1)
                if ('@' in address) seen.putIfAbsent(address.lowercase(), Person(c.getString(0).takeIf { '@' !in it }.orEmpty(), address))
            }
        }
        val sent = db.query("SELECT konto, name FROM postfaecher WHERE rolle = 'SENT'").use { c -> c.rows { c.getLong(0) to c.getString(1) } }
        for ((account, box) in sent) db.query("SELECT an FROM mails WHERE konto = ? AND postfach = ?", arrayOf(account, box)).use { c ->
            while (c.moveToNext()) JSONArray(c.getString(0)).let { a -> for (i in 0 until a.length()) a.getString(i).let { seen.putIfAbsent(it.lowercase(), Person("", it)) } }
        }
        return seen.values.take(limit)
    }

    fun unread(account: Long, mailbox: String): Int =
        db.query("SELECT COUNT(*) FROM mails WHERE konto = ? AND postfach = ? AND gelesen = 0", arrayOf(account, mailbox)).use { c ->
            c.moveToFirst(); c.getInt(0)
        }

    private fun Cursor.stored(): Stored = Stored(getLong(0), getString(1), Header(
        uid = getLong(2), messageId = getString(3), from = getString(4), fromAddress = getString(5),
        to = JSONArray(getString(6)).let { a -> List(a.length()) { a.getString(it) } }, subject = getString(7), date = getLong(8),
        seen = getInt(9) == 1, flagged = getInt(10) == 1, answered = getInt(11) and 1 != 0, forwarded = getInt(11) and 2 != 0, size = getInt(12),
        cc = JSONArray(getString(14)).let { a -> List(a.length()) { a.getString(it) } }, attachments = getInt(15) == 1,
        thread = getString(16), flagColor = getInt(17),
        category = Category.entries.getOrElse(getInt(19)) { Category.PRIMARY },
    ), getString(13), getLong(18))

    private inline fun <T> Cursor.rows(read: () -> T): List<T> {
        val out = ArrayList<T>(count)
        while (moveToNext()) out += read()
        return out
    }

    private inline fun SupportSQLiteDatabase.transaction(block: () -> Unit) {
        beginTransaction()
        try { block(); setTransactionSuccessful() } finally { endTransaction() }
    }

    private fun Boolean.int() = if (this) 1 else 0
    /** Column „beantwortet“ holds two bits (card ba83cec1): 1 answered, 2 forwarded – no new column, old rows stay right.
     *  Twin of store._answered. */
    private fun answeredBits(h: Header) = h.answered.int() or (if (h.forwarded) 2 else 0)

    companion object {
        private const val COLUMNS = "konto, postfach, uid, message_id, absender, absender_adresse, an, betreff, datum, gelesen, markiert, beantwortet, groesse, vorschau, kopie, anhang, verlauf, farbe, erinnern, kategorie"

        const val VERSION = 18

        /** The schema; a new version adds steps here (never changes old ones). */
        val CALLBACK = object : SupportSQLiteOpenHelper.Callback(VERSION) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE konten (id INTEGER PRIMARY KEY, name TEXT NOT NULL, adresse TEXT NOT NULL, imap TEXT NOT NULL, smtp TEXT NOT NULL, aktiv INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE postfaecher (konto INTEGER NOT NULL, name TEXT NOT NULL, rolle TEXT NOT NULL, ungelesen INTEGER NOT NULL, gesamt INTEGER NOT NULL, PRIMARY KEY (konto, name))")
                db.execSQL("CREATE TABLE mails (konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, message_id TEXT, " +
                    "absender TEXT NOT NULL, absender_adresse TEXT NOT NULL, an TEXT NOT NULL, betreff TEXT NOT NULL, datum INTEGER NOT NULL, " +
                    "gelesen INTEGER NOT NULL, markiert INTEGER NOT NULL, beantwortet INTEGER NOT NULL, groesse INTEGER NOT NULL, vorschau TEXT NOT NULL DEFAULT '', " +
                    "UNIQUE (konto, postfach, uid))")
                db.execSQL("CREATE INDEX mails_datum ON mails (konto, postfach, datum DESC)")
                // The search index follows the table through triggers (an external-content FTS4 table).
                db.execSQL("CREATE VIRTUAL TABLE suche USING fts4(content='mails', absender, absender_adresse, betreff, vorschau, tokenize=unicode61)")
                db.execSQL("CREATE TRIGGER mails_ai AFTER INSERT ON mails BEGIN INSERT INTO suche(docid, absender, absender_adresse, betreff, vorschau) VALUES (new.rowid, new.absender, new.absender_adresse, new.betreff, new.vorschau); END")
                db.execSQL("CREATE TRIGGER mails_bd BEFORE DELETE ON mails BEGIN DELETE FROM suche WHERE docid = old.rowid; END")
                db.execSQL("CREATE TRIGGER mails_bu BEFORE UPDATE ON mails BEGIN DELETE FROM suche WHERE docid = old.rowid; END")
                db.execSQL("CREATE TRIGGER mails_au AFTER UPDATE ON mails BEGIN INSERT INTO suche(docid, absender, absender_adresse, betreff, vorschau) VALUES (new.rowid, new.absender, new.absender_adresse, new.betreff, new.vorschau); END")
                onUpgrade(db, 1, VERSION)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                if (oldVersion < 2) db.execSQL("CREATE TABLE vips (adresse TEXT PRIMARY KEY, name TEXT NOT NULL)")
                if (oldVersion < 3) db.execSQL("CREATE TABLE bilder_erlaubt (adresse TEXT PRIMARY KEY)")
                if (oldVersion < 4) {
                    db.execSQL("ALTER TABLE mails ADD COLUMN kopie TEXT NOT NULL DEFAULT '[]'")
                    db.execSQL("ALTER TABLE mails ADD COLUMN anhang INTEGER NOT NULL DEFAULT 0")
                }
                if (oldVersion < 5) db.execSQL("CREATE TABLE einstellungen (schluessel TEXT PRIMARY KEY, wert TEXT NOT NULL)")
                if (oldVersion < 6) db.execSQL("CREATE TABLE postausgang (id INTEGER PRIMARY KEY, konto INTEGER NOT NULL, entwurf TEXT NOT NULL, " +
                    "angelegt INTEGER NOT NULL, fehler TEXT)")
                if (oldVersion < 7) {
                    db.execSQL("CREATE TABLE texte (konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, roh BLOB NOT NULL, PRIMARY KEY (konto, postfach, uid))")
                    db.execSQL("CREATE TABLE vormerkungen (id INTEGER PRIMARY KEY, konto INTEGER NOT NULL, postfach TEXT NOT NULL, uid INTEGER NOT NULL, " +
                        "art TEXT NOT NULL, ziel TEXT, an INTEGER NOT NULL)")
                    // A mail that goes takes its kept text along.
                    db.execSQL("CREATE TRIGGER mails_texte AFTER DELETE ON mails BEGIN DELETE FROM texte WHERE konto = old.konto AND postfach = old.postfach AND uid = old.uid; END")
                }
                if (oldVersion < 8) db.execSQL("CREATE TABLE entwurf_anhaenge (id TEXT PRIMARY KEY, daten BLOB NOT NULL)")
                if (oldVersion < 9) {
                    db.execSQL("ALTER TABLE mails ADD COLUMN verlauf TEXT")
                    db.execSQL("UPDATE mails SET verlauf = message_id")  // older mails: each its own until the next sync knows better
                    db.execSQL("CREATE INDEX mails_verlauf ON mails (konto, verlauf)")
                }
                if (oldVersion < 10) db.execSQL("CREATE TABLE blockiert (adresse TEXT PRIMARY KEY)")
                if (oldVersion < 11) db.execSQL("ALTER TABLE mails ADD COLUMN farbe INTEGER NOT NULL DEFAULT 0")
                if (oldVersion < 12) {
                    db.execSQL("ALTER TABLE mails ADD COLUMN erinnern INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE postausgang ADD COLUMN senden_um INTEGER NOT NULL DEFAULT 0")
                }
                if (oldVersion < 13) db.execSQL("CREATE TABLE stumm (verlauf TEXT PRIMARY KEY)")
                if (oldVersion < 14) {
                    db.execSQL("ALTER TABLE mails ADD COLUMN kategorie INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("CREATE TABLE kategorie_absender (adresse TEXT PRIMARY KEY, kategorie INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE nachfassen_erledigt (schluessel TEXT PRIMARY KEY)")
                }
                if (oldVersion < 15) {
                    // Verschlüsselung und Signatur (card a43b03f3) – same tables as the Ubuntu app, plus the OpenPGP keys
                    // (Ubuntu keeps those in GnuPG): own secret keys and others' public keys, all inside the encrypted database.
                    db.execSQL("CREATE TABLE identitaeten (konto INTEGER PRIMARY KEY, zertifikat BLOB NOT NULL, schluessel BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE zertifikate (adresse TEXT PRIMARY KEY, pem BLOB NOT NULL, gesehen INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE pgp_eigen (konto INTEGER PRIMARY KEY, geheim BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE pgp_fremd (fingerabdruck TEXT PRIMARY KEY, adressen TEXT NOT NULL, schluessel BLOB NOT NULL, gesehen INTEGER NOT NULL)")
                }
                if (oldVersion < 16) {
                    // Newsletter-Werkstatt (card d716bc38): newsletters and recipient groups as JSON, same as the Ubuntu app.
                    db.execSQL("CREATE TABLE newsletter (id TEXT PRIMARY KEY, inhalt TEXT NOT NULL, geaendert INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE gruppen (id TEXT PRIMARY KEY, inhalt TEXT NOT NULL)")
                }
                // Konversation über jede bekannte Referenz (card d863895f): a mail is looked up by its Message-ID.
                if (oldVersion < 17) db.execSQL("CREATE INDEX mails_nachricht ON mails (konto, message_id)")
                if (oldVersion < 18) {
                    // Postfach-Verhalten und Spam wie Ubuntu (card f9219d89): ab wann eine Mail in IHREM Postfach liegt – INTERNALDATE
                    // bleibt beim Bewegen gleich, „endgültig löschen nach 1 Tag“ nähme sonst eine alte Mail sofort mit (card 06ad5f68);
                    // was schon da ist, zählt ab jetzt. Und was „Spam“/„Kein Spam“ je Absender beigebracht hat.
                    db.execSQL("ALTER TABLE mails ADD COLUMN gesehen INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE mails SET gesehen = ${System.currentTimeMillis()}")
                    db.execSQL("CREATE TABLE spam_urteil (adresse TEXT PRIMARY KEY, spam INTEGER NOT NULL)")
                }
            }
        }

        // host|port|security|pin|username – the user name last, it may contain anything; pin empty = none.
        private fun Server.encode() = "$host|$port|${security.name}|${pin.orEmpty()}|$username"
        private fun decode(text: String): Server = text.split("|", limit = 5).let {
            Server(it[0], it[1].toInt(), Security.valueOf(it[2]), it[4], it[3].ifEmpty { null })
        }
    }
}
