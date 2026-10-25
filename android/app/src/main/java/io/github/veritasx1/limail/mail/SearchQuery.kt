package io.github.veritasx1.limail.mail

import java.time.LocalDate
import java.time.ZoneId

/**
 * Suchen besser als das iPhone (Olaf 25.10.: „wir sollte da besser sein als apple“, card f9219d89) – the twin of Ubuntu's
 * searchquery.py: UND, ODER, NICHT in capitals (also AND/OR/NOT, ET/OU/SAUF and „-wort“), „von:“, „an:“, „kopie:“,
 * „betreff:“, words in quotes as one, a date range „02.04.23 bis 19.04.23“. ODER binds weaker than UND. Without any of it
 * the full-text index searches alone, as before.
 */
data class SearchQuery(
    /** OR groups, each a list of terms that must all hold. */
    val groups: List<List<Term>>,
    val since: Long = 0,
    val until: Long = 0,
    /** Operators, header fields, quotes or a date – else the index searches alone, as before. */
    val advanced: Boolean = false,
) {
    data class Term(val words: List<String>, val field: String = "", val negated: Boolean = false)

    /** What is highlighted and makes top hits: the words searched for, without operators and negated ones. */
    fun words(): List<String> = groups.flatten().filter { !it.negated }.flatMap { it.words }

    /** The words of a group the full-text index can find first (positive, without a header field). */
    fun plain(group: List<Term>) = group.filter { !it.negated && it.field.isEmpty() }

    /** What „Auf dem Server suchen“ asks: the positive words of the first group. */
    fun serverText(): String = groups.firstOrNull()?.let { g -> plain(g).joinToString(" ") { it.words.joinToString(" ") } }.orEmpty()

    fun inRange(date: Long) = !(since > 0 && date < since || until > 0 && date >= until)

    /** [serverFound]: the server found the positive words somewhere in the text already – then only negated words and header
     *  fields count (the preview here does not know the rest of the mail). */
    fun groupMatches(group: List<Term>, h: Header, preview: String, serverFound: Boolean = false): Boolean =
        group.all { t -> (serverFound && !t.negated && t.field.isEmpty()) || has(t.words, hay(h, preview, t.field)) != t.negated }

    fun matches(h: Header, preview: String): Boolean = inRange(h.date) && (groups.isEmpty() || groups.any { groupMatches(it, h, preview) })

    companion object {
        private val AND = setOf("UND", "AND", "ET")
        private val OR = setOf("ODER", "OR", "OU")
        private val NOT = setOf("NICHT", "NOT", "SAUF")
        private val FIELDS = mapOf("von" to "from", "from" to "from", "de" to "from", "an" to "to", "to" to "to", "à" to "to",
            "kopie" to "cc", "cc" to "cc", "betreff" to "subject", "subject" to "subject", "objet" to "subject")
        private const val DATE = """\d{1,2}\.\d{1,2}\.(?:\d{4}|\d{2})?"""
        private val RANGE = Regex("""(?<!\S)($DATE)\s+(?:bis|to|-|–)\s+($DATE)(?!\S)""", RegexOption.IGNORE_CASE)
        private val TOKEN = Regex("""(-?)(?:([\p{L}\p{N}_]+):\s*)?(?:"([^"]*)"|„([^“”"]*)[“”"]|(\S+))""")

        private fun date(text: String, end: Boolean): Long {
            val parts = text.split(".")
            val year = parts.getOrNull(2).orEmpty()
            val y = if (year.isEmpty()) LocalDate.now().year else year.toInt() + if (year.length == 2) 2000 else 0
            val d = runCatching { LocalDate.of(y, parts[1].toInt(), parts[0].toInt()) }.getOrNull() ?: return 0
            return (if (end) d.plusDays(1) else d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }

        private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

        fun parse(input: String): SearchQuery {
            var text = input
            var since = 0L
            var until = 0L
            var advanced = false
            RANGE.find(text)?.let { r ->
                since = date(r.groupValues[1], false); until = date(r.groupValues[2], true)
                text = text.removeRange(r.range).let { " $it " }
                advanced = true
            }
            val groups = mutableListOf<List<Term>>()
            var group = mutableListOf<Term>()
            var negateNext = false
            for (m in TOKEN.findAll(text)) {
                val minus = m.groups[1]?.value.orEmpty()
                val name = m.groups[2]?.value
                val quoted = m.groups[3]?.value ?: m.groups[4]?.value
                var raw = quoted ?: m.groups[5]?.value.orEmpty()
                if (name == null && quoted == null) {
                    when (raw) {
                        in AND -> { advanced = true; continue }
                        in OR -> { advanced = true; if (group.isNotEmpty()) groups += group; group = mutableListOf(); negateNext = false; continue }
                        in NOT -> { advanced = true; negateNext = true; continue }
                    }
                }
                val key = FIELDS[name?.lowercase()].orEmpty()
                if (name != null && key.isEmpty()) raw = "$name:$raw"   // not a known header: „uhr:12“ is an ordinary word
                val w = words(raw)
                if (w.isNotEmpty()) {
                    val term = Term(w, key, negated = minus.isNotEmpty() || negateNext)
                    advanced = advanced || term.negated || key.isNotEmpty() || quoted != null
                    group += term
                }
                negateNext = false
            }
            if (group.isNotEmpty()) groups += group
            return SearchQuery(groups, since, until, advanced)
        }

        /** Like the index: each word at a word start, a sequence of words together. */
        private fun has(words: List<String>, hay: String): Boolean =
            Regex("(?<![\\p{L}\\p{N}])" + words.joinToString("[^\\p{L}\\p{N}]+") { Regex.escape(it) }).containsMatchIn(hay)

        private fun hay(h: Header, preview: String, field: String) = when (field) {
            "from" -> "${h.from} ${h.fromAddress}"
            "to" -> h.to.joinToString(" ")
            "cc" -> h.cc.joinToString(" ")
            "subject" -> h.subject
            else -> "${h.from} ${h.fromAddress} ${h.subject} $preview"
        }.lowercase()
    }
}
