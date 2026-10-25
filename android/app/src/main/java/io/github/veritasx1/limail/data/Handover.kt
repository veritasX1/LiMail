package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.Body
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Zusammenspiel LiMail · LiCal · LiNotes (card 70d42583; docs/ZUSAMMENSPIEL.md): what leaves LiMail, only on the user's
 * tap and as a preview the target app shows before anything is kept. Standard Android intents, so other apps work too.
 */
sealed interface Handover {
    /** A new appointment (ACTION_INSERT) – [begin] null: the calendar picks; [allDay] when only a date was found. */
    data class Event(val title: String, val notes: String, val begin: Long?, val allDay: Boolean, val end: Long? = null) : Handover
    /** Text for a note or any app (ACTION_SEND text/plain). */
    data class Text(val subject: String, val text: String) : Handover

    companion object {
        /** The way back into LiMail from a note or an appointment: opens this mail if it is on the phone. */
        fun link(mail: Stored): String? = mail.header.messageId?.trim('<', '>', ' ')?.takeIf { it.isNotBlank() }
            ?.let { "limail://message/" + java.net.URLEncoder.encode(it, "UTF-8") }

        private fun origin(mail: Stored): String {
            val from = mail.header.from.ifBlank { mail.header.fromAddress }
            return listOfNotNull("— " + io.github.veritasx1.limail.i18n.tr("E-Mail von {name}: {subject}", "name" to from, "subject" to mail.header.subject),
                link(mail)).joinToString("\n")
        }

        fun event(mail: Stored, body: Body?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Event {
            val text = body?.let { it.text ?: it.html?.let(Body::htmlToText) }?.trim() ?: mail.preview
            val own = Smart.ownText(text)
            // Subject and own text together: "Kaffee um drei?" + "heute Nachmittag" is today at 15:00.
            val words = mail.header.subject + "\n" + own
            val found = When.find(words, now, zone)
            return Event(mail.header.subject.replace(Regex("^\\s*((re|aw|fwd?|wg)\\s*:\\s*)+", RegexOption.IGNORE_CASE), "").trim(),
                (own.trim() + "\n\n" + origin(mail)).trim(), found?.first, found?.second ?: false,
                found?.takeIf { !it.second }?.let { When.end(words, it.first, zone) })
        }

        fun note(mail: Stored, body: Body?): Text {
            val text = body?.let { it.text ?: it.html?.let(Body::htmlToText) }?.trim() ?: mail.preview
            return Text(mail.header.subject, text + "\n\n" + origin(mail))
        }
    }
}

/** Dates and times in German (and simple English) words: "am Samstag um 18 Uhr", "12.10.", "morgen ab 9:30". No AI. */
object When {
    private val DAYS = mapOf(
        "montag" to DayOfWeek.MONDAY, "dienstag" to DayOfWeek.TUESDAY, "mittwoch" to DayOfWeek.WEDNESDAY, "donnerstag" to DayOfWeek.THURSDAY,
        "freitag" to DayOfWeek.FRIDAY, "samstag" to DayOfWeek.SATURDAY, "sonnabend" to DayOfWeek.SATURDAY, "sonntag" to DayOfWeek.SUNDAY,
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
    )
    private val DATE = Regex("(?<!\\d)(\\d{1,2})\\.(\\d{1,2})\\.(\\d{2,4})?")
    private val TIME = Regex("(?:um|ab|gegen|at|from)?\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:uhr|h\\b|am|pm)", RegexOption.IGNORE_CASE)
    /** A span (card 2217fdc9): „zwischen 10 und 14 Uhr“, „von 10 bis 14 Uhr“, „10–14 Uhr“, „9:30-11 Uhr“. */
    private val RANGE = Regex("(?:zwischen|von|from|between)?\\s*(?<!\\d)(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:uhr\\s*)?(?:und|bis|and|to|-|–)\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:uhr|h\\b)",
        RegexOption.IGNORE_CASE)
    private val TIME_PLAIN = Regex("(?:um|ab|gegen)\\s+(\\d{1,2})[:.](\\d{2})(?!\\d)", RegexOption.IGNORE_CASE)

    private val NUMBERS = mapOf("eins" to 1, "ein" to 1, "zwei" to 2, "drei" to 3, "vier" to 4, "fünf" to 5, "sechs" to 6, "sieben" to 7,
        "acht" to 8, "neun" to 9, "zehn" to 10, "elf" to 11, "zwölf" to 12)
    private val WORD_TIME = Regex("(?:um|ab|gegen)\\s+(halb\\s+)?(${NUMBERS.keys.joinToString("|")})(?!\\p{L})")

    /** The end of a span in [text] on [start]'s day (card 2217fdc9), or null – then the calendar takes one hour. */
    fun end(text: String, start: Long, zone: ZoneId): Long? {
        val lower = text.lowercase()
        val m = RANGE.find(lower) ?: return null
        val begin = Instant.ofEpochMilli(start).atZone(zone)
        var h = m.groupValues[3].toInt(); val min = m.groupValues[4].toIntOrNull() ?: 0
        if (h < begin.hour && h < 12) h += 12          // „von 10 bis 2 Uhr“: afternoon
        if (h !in 0..23 || min !in 0..59) return null
        val end = begin.toLocalDate().atTime(h, min).atZone(zone)
        return end.toInstant().toEpochMilli().takeIf { it > start }
    }

    /** The first date (and time) in [text]: start in ms and whether it is all-day (no time found). Null when no date is in it. */
    fun find(text: String, now: Long, zone: ZoneId): Pair<Long, Boolean>? {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val lower = text.lowercase()
        var day: LocalDate? = null
        DATE.find(lower)?.let { m ->
            val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
            val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            runCatching { LocalDate.of(y ?: today.year, mo, d) }.getOrNull()?.let { date ->
                day = if (y == null && date.isBefore(today)) date.plusYears(1) else date
            }
        }
        if (day == null) {
            val words = Regex("\\p{L}+").findAll(lower).map { it.value }.toList()
            day = when {
                "übermorgen" in words -> today.plusDays(2)
                "morgen" in words || "tomorrow" in words -> today.plusDays(1)
                "heute" in words || "today" in words -> if (TIME.containsMatchIn(lower) || TIME_PLAIN.containsMatchIn(lower)) today else null
                else -> words.firstNotNullOfOrNull { DAYS[it] }?.let { today.with(TemporalAdjusters.next(it)) }
            }
        }
        val later = Regex("nachmittag|abend|abends|afternoon|evening").containsMatchIn(lower)
        val t = RANGE.find(lower)?.let { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toIntOrNull() ?: 0
            if (later && h < 12) h += 12
            if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
        } ?: (TIME.find(lower) ?: TIME_PLAIN.find(lower))?.let { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
            if ((m.value.lowercase().endsWith("pm") || later) && h < 12) h += 12
            if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
        } ?: WORD_TIME.find(lower)?.let { m ->
            // "um drei", "gegen halb acht": in words people mean the daytime – 1 to 7 is afternoon or evening.
            var h = NUMBERS.getValue(m.groupValues[2]); var min = 0
            if (m.groupValues[1].startsWith("halb")) { h -= 1; min = 30 }
            if (h < 8 || later) h += 12
            if (h in 0..23) LocalTime.of(h % 24, min) else null
        }
        val date = day ?: if (t != null && WORD_TIME.containsMatchIn(lower) && "heute" in lower) today else return null
        val start = date.atTime(t ?: LocalTime.MIDNIGHT).atZone(zone).toInstant().toEpochMilli()
        return start to (t == null)
    }
}
