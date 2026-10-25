package io.github.veritasx1.limail.mail

import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.I18n
import io.github.veritasx1.limail.i18n.tr
import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import java.time.Instant
import java.time.ZoneId

/** A mail being written (card b78b1a60): who, what, and – for replies – what it answers (card bf1c20d0). */
data class Draft(
    val account: Long,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val text: String = "",
    /** Message-ID of the answered mail, and the chain before it: the receiver's app keeps the conversation together. */
    val inReplyTo: String? = null,
    val references: List<String> = emptyList(),
    /** The answered mail (account, mailbox, uid) – marked "beantwortet" once sent, like Apple. */
    val answers: Stored? = null,
    /** This draft's saved copy in the server's Entwürfe mailbox – replaced on the next save, deleted once sent. */
    val saved: Stored? = null,
    /** Attached photos and files (card c75ced07); their bytes wait encrypted in the database under [Attached.id]. */
    val files: List<Attached> = emptyList(),
    /** Formatted text (card 4d70046d) as HTML; null = plain text only. [text] always holds the plain words too. */
    val html: String? = null,
    /** Verschlüsselung und Signatur (card a43b03f3). */
    val sign: Boolean = false,
    val encrypt: Boolean = false,
    /** A finished mail (newsletter): attachment id of its bytes – sent exactly as it is. */
    val raw: String = "",
    /** No copy into "Gesendet" (the mails of a newsletter sent one by one). */
    val noCopy: Boolean = false,
    /** Never sent: only kept in "Gesendet" – the record of a newsletter sent one by one (card bc500c51). */
    val copyOnly: Boolean = false,
    /** The forwarded mail – marked \$Forwarded once sent, like Apple (card ba83cec1). */
    val forwards: Stored? = null,
) {
    data class Attached(val id: String, val name: String, val type: String, val size: Int)

    val isEmpty: Boolean get() = to.isBlank() && cc.isBlank() && bcc.isBlank() && subject.isBlank() && text.isBlank() && files.isEmpty()

    /** Every recipient parsed; a wrong address names itself, so the sheet can show it. */
    fun recipients(): Result<Triple<List<InternetAddress>, List<InternetAddress>, List<InternetAddress>>> = runCatching {
        Triple(parse(to), parse(cc), parse(bcc))
    }

    val sendable: Boolean get() = recipients().getOrNull()?.let { (t, c, b) -> (t + c + b).isNotEmpty() } == true

    companion object {
        fun parse(list: String): List<InternetAddress> {
            val parts = list.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            return parts.map { part ->
                try {
                    InternetAddress(part, true).also { it.validate() }
                } catch (e: AddressException) {
                    throw AddressException(tr("„{address}“ ist keine gültige E-Mail-Adresse.", "address" to part))
                }
            }
        }

        /** "Re: …" once – not "Re: Re: …"; also understands the German "AW:" and French "RE:". */
        fun replySubject(subject: String): String =
            if (Regex("^\\s*(re|aw|antw|réf)\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(subject)) subject else "Re: $subject"

        fun forwardSubject(subject: String): String =
            if (Regex("^\\s*(fwd?|wg|tr)\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(subject)) subject else "Fwd: $subject"

        /** Apple's quote header: "Am 05.10.2026 um 17:40 schrieb Bernd Beispiel <bernd@…>:". */
        /** Day and clock of a mail as the quote and forward headers write them („05.10.2026“, „17:40“). */
        private fun dayAndTime(millis: Long, zone: ZoneId): Pair<String, String> {
            val at = Instant.ofEpochMilli(millis).atZone(zone)
            val date = when (I18n.language()) {
                "en" -> "%d/%d/%d".format(at.monthValue, at.dayOfMonth, at.year)
                else -> "%02d.%02d.%04d".format(at.dayOfMonth, at.monthValue, at.year)
            }
            val time = when (I18n.language()) {
                "en" -> "%d:%02d %s".format((at.hour + 11) % 12 + 1, at.minute, if (at.hour < 12) "AM" else "PM")
                else -> "%02d:%02d".format(at.hour, at.minute)
            }
            return date to time
        }

        fun quoteHeader(mail: Stored, zone: ZoneId = ZoneId.systemDefault()): String {
            val who = if (mail.header.from.isNotBlank() && mail.header.from != mail.header.fromAddress)
                "${mail.header.from} <${mail.header.fromAddress}>" else mail.header.fromAddress
            val (date, time) = dayAndTime(mail.header.date, zone)
            return tr("Am {date} um {time} schrieb {who}:", "date" to date, "time" to time, "who" to who)
        }

        fun quote(text: String): String = text.trimEnd().lines().joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }

        /** Reply (to the sender) or Reply All (also everyone else, without oneself), with the quoted text below. */
        /** [quoteLevel] false: iOS „Zitatebene erhöhen“ off – the original below as it is, without „>“ (card 2aa72fd5). */
        fun reply(mail: Stored, body: Body?, me: String, all: Boolean = false, quoteLevel: Boolean = true): Draft {
            val h = mail.header
            val others = if (all) h.to.filter { !it.equals(me, ignoreCase = true) && !it.equals(h.fromAddress, ignoreCase = true) } else emptyList()
            val original = body?.let { it.text ?: it.html?.let(Body::htmlToText) }.orEmpty()
            return Draft(
                account = mail.account,
                to = h.fromAddress,
                cc = others.joinToString(", "),
                subject = replySubject(h.subject),
                text = "\n\n" + quoteHeader(mail) + "\n\n" + (if (quoteLevel) quote(original) else original.trimEnd()),
                inReplyTo = h.messageId,
                references = listOfNotNull(h.messageId),
                answers = mail,
            )
        }

        fun forward(mail: Stored, body: Body?, zone: ZoneId = ZoneId.systemDefault()): Draft {
            val h = mail.header
            val (date, time) = dayAndTime(h.date, zone)
            val original = body?.let { it.text ?: it.html?.let(Body::htmlToText) }.orEmpty()
            val head = listOf(
                tr("Anfang der weitergeleiteten Nachricht:"),
                "",
                tr("Von: {value}", "value" to "${h.from} <${h.fromAddress}>"),
                tr("Betreff: {value}", "value" to h.subject),
                // Like Apple: Von / Betreff / Datum / An (Michelle 07.10., card bf1c20d0).
                tr("Datum: {value}", "value" to tr("{date} um {time}", "date" to date, "time" to time)),
                tr("An: {value}", "value" to h.to.joinToString(", ")),
            ).joinToString("\n")
            return Draft(account = mail.account, subject = forwardSubject(h.subject), text = "\n\n$head\n\n$original", forwards = mail)
        }
    }
}
