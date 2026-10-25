package io.github.veritasx1.limail.data

/**
 * Nachfassen und Priorität nach Regeln (card 5907269d) – "schlau ohne KI": plain rules over the mail's own text,
 * on the device. Nothing is guessed by a model, nothing leaves the phone.
 */
object Smart {
    /** Days after which an unanswered question comes back to the top (Apple: about three). */
    const val FOLLOW_UP_DAYS = 3
    /** Older questions are let go – nobody wants a reminder about last month. */
    const val FOLLOW_UP_UNTIL_DAYS = 14
    /** A mail counts as "wichtig" this long after it came. */
    const val PRIORITY_HOURS = 48

    private val QUOTE_START = Regex("^(>|-{2,}\\s*(Original|Ursprüngliche)|(Am|On|Le) .{4,120}(schrieb|wrote|a écrit)\\b|Von: |From: |De : )",
        RegexOption.IGNORE_CASE)

    /** What the sender wrote themselves: up to the first quote ("Am … schrieb", "> …") or signature ("-- "). */
    fun ownText(text: String): String = text.lineSequence()
        .takeWhile { line -> !QUOTE_START.containsMatchIn(line.trimStart()) && line.trimEnd() != "--" }
        .joinToString("\n")

    /** A question to someone: a "?" in the own text (not in a link). */
    fun asksQuestion(text: String): Boolean = ownText(text).split(Regex("\\s+")).any { word ->
        '?' in word && !word.startsWith("http") && !word.contains("://")
    }

    private val DEADLINES = listOf(
        "dringend", "eilig", "frist", "bis morgen", "bis heute", "heute noch", "bis spätestens", "spätestens", "bis zum", "bis ende",
        "termin", "deadline", "rückmeldung bis", "bitte bis", "letzte erinnerung", "mahnung",
        "urgent", "asap", "due ", "by tomorrow", "by today", "by end of", "until ", "appointment", "reminder",
        "avant le", "d'ici", "rendez-vous",
    )

    /** Fristen und Termine in subject or text. */
    fun hasDeadline(subject: String, text: String): Boolean =
        DEADLINE.containsMatchIn((subject + " " + ownText(text)).lowercase() + " ")

    // Each word only at a word's start (Richard 07.10., card 2a849691: „determine“ is no Termin) – German compounds like
    // „Fristende“ still count; „bis zum“ only before a date („Bis zum nächsten Mal!“ is a greeting). Twin of rules.py.
    private val DEADLINE = Regex(DEADLINES.joinToString("|") { "(?<![\\p{L}\\p{N}])" + if (it == "bis zum") "bis zum \\d" else Regex.escape(it) })

    /** The own first name as a word in the text ("Liebe Erna, …"). */
    fun mentions(text: String, name: String): Boolean {
        val first = name.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.length >= 2 } ?: return false
        return Regex("(?<![\\p{L}])" + Regex.escape(first) + "(?![\\p{L}])", RegexOption.IGNORE_CASE).containsMatchIn(ownText(text))
    }
}
