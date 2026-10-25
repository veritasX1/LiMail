package io.github.veritasx1.limail.mail

import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import java.util.Properties

/** An attachment as the message shows it (card 901ef362) – the bytes are read only when opened. */
data class Attachment(val name: String, val type: String, val size: Int, val inline: Boolean)

/** A mail taken apart for reading: plain text, HTML (shown in the closed-off WebView) and attachments. */
data class Body(val text: String?, val html: String?, val attachments: List<Attachment>) {
    /** The attachments' MIME parts, in the order of [attachments] – the mail is already on the phone, so opening one
     *  needs no second trip to the server. Not part of equality. */
    internal var parts: List<Part> = emptyList()

    /** The real subject from protected headers, when it differs from the outer one (card 035f022c). */
    var subject: String? = null

    /** LiMail's record of a newsletter sent one by one: the group it went to (card bc500c51). */
    var singly: String? = null
        internal set

    /** A part the parser could not see (card 9e95bde2) – then the raw text is shown. */
    internal var lost: Boolean = false

    /** False for a big mail loaded text-first: its attachments come from the server when tapped (see [Body.textFirst]). */
    var complete: Boolean = true
        internal set

    /** Mailing lists (card 4a9b50d5): List-Unsubscribe (mailto:/https: in <>) and whether One-Click (RFC 8058) works. */
    var unsubscribe: List<String> = emptyList()
        internal set
    var oneClick: Boolean = false
        internal set

    /** Verschlüsselung und Signatur (card a43b03f3): what the lock and seal line shows; null for an ordinary mail. */
    var security: Secure.Security? = null

    /** The mail could not be taken apart: [text] is its raw source, so it can still be read (never "konnte nicht geladen werden"). */
    var raw: Boolean = false
        internal set

    /** The bytes of attachment [index] (decoded from base64/quoted-printable). */
    fun bytes(index: Int): ByteArray? = parts.getOrNull(index)?.let { part -> runCatching { part.inputStream.use { it.readBytes() } }.getOrNull() }

    /** The list's preview lines (Apple: two by default): text, or the HTML's words, without quoted parts. */
    fun preview(length: Int = 240): String {
        val source = text ?: html?.let(::htmlToText) ?: return ""
        return source.lineSequence()
            .map { it.trim() }
            .filterNot { it.startsWith(">") }
            .takeWhile { !QUOTE_HEADER.matches(it) }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .take(length)
    }

    companion object {
        private val session: Session = Session.getInstance(Properties())

        /** "Am 4. Okt. 2026 um 10:00 schrieb …", "On Oct 4, 2026, … wrote:", "Le … a écrit :" – where the quote starts. */
        private val QUOTE_HEADER = Regex("^(am|on|le) .{4,120}(schrieb|wrote|a écrit)\\b.{0,160}:\\s*$|^(am|on|le) .{4,120}(wrote|a écrit)\\s*:?$",
            RegexOption.IGNORE_CASE)

        private val LOST = Regex("(?mi)^(--\\S+|content-type\\s*:)")

        /**
         * The attachment's real size, as the preview shows it (Michelle 07.10.: 27 KB in the mail, 25,2 KB in the preview):
         * base64 from its encoded length without the line breaks; small other parts counted exactly.
         */
        private fun decodedSize(part: Part): Int {
            val size = part.size
            if (size <= 0) return 0
            val base64 = (part as? jakarta.mail.internet.MimePart)?.encoding.equals("base64", true)
            // Up to 256 KB counted exactly (the „==“ padding made 51 of 49 bytes, Michelle 07.10.); bigger ones estimated –
            // base64 without its line breaks – so a 15 MB mail is not decoded just for its tile.
            if (size <= 256 * 1024) runCatching {
                part.inputStream.use { input -> var n = 0; val buf = ByteArray(8192); while (true) { val r = input.read(buf); if (r < 0) break; n += r }; n }
            }.getOrNull()?.let { return it }
            return if (base64) {
                val lines = (size + 77) / 78                  // 76 characters and CR LF each
                ((size - 2 * lines).coerceAtLeast(0) / 4) * 3
            } else size
        }

        fun parse(raw: ByteArray): Body {
            val body = runCatching { parse(MimeMessage(session, raw.inputStream())) }.getOrNull()
            // A part the parser could not see (card 9e95bde2): nothing may go missing without a word – the raw text, and the
            // attachments that could be read.
            if (body != null && body.lost) return Body(sourceText(raw), null, body.attachments).also { it.raw = true; it.parts = body.parts }
            if (body != null && (body.text != null || body.html != null || body.attachments.isNotEmpty())) return body
            // Broken or unusual MIME: show the mail's own text rather than nothing.
            return Body(sourceText(raw), null, emptyList()).also { it.raw = true }
        }

        /** The mail's own text, headers off, as readable as it gets. */
        private fun sourceText(raw: ByteArray): String {
            val source = String(raw, Charsets.UTF_8).let { if ('\uFFFD' in it) String(raw, java.nio.charset.Charset.forName("windows-1252")) else it }
            return source.substringAfter("\r\n\r\n", source.substringAfter("\n\n", source))
        }

        /** A big mail: only its text parts are fetched (IMAP sends parts one by one); attachments are listed, not loaded. */
        fun textFirst(message: jakarta.mail.Message): Body = parse(message as MimeMessage).also { it.complete = false; it.parts = emptyList() }

        fun parse(message: MimeMessage): Body {
            var text: String? = null
            var html: String? = null
            val attachments = mutableListOf<Attachment>()
            val parts = mutableListOf<Part>()
            var lost = false
            fun walk(part: Part) {
                val disposition = part.disposition?.lowercase()
                val name = part.fileName
                when {
                    part.isMimeType("multipart/*") -> {
                        val multipart = part.content as Multipart
                        // Before the first real boundary another boundary or a part's header: a boundary that was never
                        // announced – the parser would drop that part as preamble, silently (card 9e95bde2).
                        (multipart as? jakarta.mail.internet.MimeMultipart)?.let { if (it.count >= 0 && it.preamble?.let(LOST::containsMatchIn) == true) lost = true }
                        // multipart/alternative: the last part is the richest – but we keep both text and HTML.
                        for (i in 0 until multipart.count) walk(multipart.getBodyPart(i))
                    }
                    part.isMimeType("message/rfc822") && disposition != Part.ATTACHMENT -> walk(part.content as Part)
                    disposition == Part.ATTACHMENT || (name != null && !part.isMimeType("text/*")) -> {
                        attachments += Attachment(name ?: "Anhang", part.contentType.substringBefore(';').trim().lowercase(),
                            // The server's size is the encoded one; base64 is a third bigger than the file.
                            decodedSize(part),
                            disposition == Part.INLINE)
                        parts += part
                    }
                    part.isMimeType("text/plain") && text == null -> text = part.content as? String
                    part.isMimeType("text/html") && html == null -> html = part.content as? String
                }
            }
            runCatching { walk(message) }
            return Body(text, html, attachments).also { b ->
                b.parts = parts
                b.lost = lost
                b.singly = runCatching { message.getHeader("X-LiMail-Einzeln")?.firstOrNull() }.getOrNull()
                    ?.let { runCatching { jakarta.mail.internet.MimeUtility.decodeText(it) }.getOrDefault(it).trim() }?.ifBlank { null }
                b.unsubscribe = runCatching { message.getHeader("List-Unsubscribe") }.getOrNull()?.joinToString(",")
                    ?.let { Regex("<([^>]+)>").findAll(it).map { m -> m.groupValues[1].trim() }.toList() }.orEmpty()
                b.oneClick = runCatching { message.getHeader("List-Unsubscribe-Post") }.getOrNull()
                    ?.any { it.replace(" ", "").equals("List-Unsubscribe=One-Click", ignoreCase = true) } == true
            }
        }

        /** Words of an HTML mail for previews and search – not for showing it (that is the WebView's job). */
        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(style|script|head|title)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</h[1-6]>|</li>"), "\n")
            .replace(Regex("(?s)<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&zwnj;", "")
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
            .lines().joinToString("\n") { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
    }
}
