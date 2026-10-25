package io.github.veritasx1.limail.mail

import java.net.URLDecoder

/** A mailto: address (RFC 6068) as other apps and web pages hand it over: "mailto:a@b?cc=…&subject=…&body=…". */
data class MailTo(val to: String, val cc: String, val bcc: String, val subject: String, val body: String) {
    companion object {
        fun parse(uri: String): MailTo? {
            if (!uri.startsWith("mailto:", ignoreCase = true)) return null
            val rest = uri.substring(7)
            val path = rest.substringBefore('?')
            val query = rest.substringAfter('?', "")
            fun dec(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
            val fields = HashMap<String, MutableList<String>>()
            for (part in query.split('&').filter { it.isNotEmpty() }) {
                val key = part.substringBefore('=').lowercase()
                fields.getOrPut(key) { mutableListOf() } += dec(part.substringAfter('=', ""))
            }
            fun all(k: String) = fields[k].orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
            val to = (dec(path).split(',').map { it.trim() }.filter { it.isNotEmpty() } + all("to")).joinToString(", ")
            return MailTo(to, all("cc").joinToString(", "), all("bcc").joinToString(", "),
                fields["subject"]?.firstOrNull().orEmpty(), fields["body"]?.firstOrNull()?.replace("\r\n", "\n").orEmpty())
        }
    }
}
