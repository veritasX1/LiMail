package io.github.veritasx1.limail.mail

import org.json.JSONArray
import org.json.JSONObject

/**
 * Newsletter-Werkstatt (card d716bc38) – twin of linux/limail/newsletter.py; both make byte-identical HTML from the shared
 * templates (shared/newsletter/vorlagen.json; NewsletterTest compares with shared/newsletter/beispiel-*). Mail-safe HTML
 * (tables, inline styles), a plain-text part, no remote images, no tracking pixels, always a way to unsubscribe.
 */
object Newsletter {
    data class Template(val id: String, val name: String, val description: String, val colors: Map<String, String>,
                        val titleFont: String, val textFont: String, val radius: Int, val head: String, val divider: String, val example: JSONObject)

    data class Block(val art: String, val text: String = "", val link: String = "", val bild: String = "", val alt: String = "") {
        fun toJson(): JSONObject = JSONObject().apply {
            put("art", art)
            if (text.isNotEmpty()) put("text", text); if (link.isNotEmpty()) put("link", link)
            if (bild.isNotEmpty()) put("bild", bild); if (alt.isNotEmpty()) put("alt", alt)
        }
    }

    data class Doc(val id: String, val titel: String, val unterzeile: String = "", val vorlage: String = "schlicht",
                   val bausteine: List<Block> = emptyList(), val betreff: String = "", val gruppe: String = "", val konto: Long = 0,
                   val einzeln: Boolean = true) {
        fun toJson(): String = JSONObject().put("id", id).put("titel", titel).put("unterzeile", unterzeile).put("vorlage", vorlage)
            .put("bausteine", JSONArray(bausteine.map { it.toJson() })).put("betreff", betreff).put("gruppe", gruppe)
            .put("konto", konto).put("einzeln", einzeln).toString()

        companion object {
            fun fromJson(text: String): Doc {
                val o = JSONObject(text)
                val blocks = o.optJSONArray("bausteine") ?: JSONArray()
                return Doc(o.getString("id"), o.optString("titel"), o.optString("unterzeile"), o.optString("vorlage", "schlicht"),
                    (0 until blocks.length()).map { i -> blocks.getJSONObject(i).let { b ->
                        Block(b.optString("art"), b.optString("text"), b.optString("link"), b.optString("bild"), b.optString("alt")) } },
                    o.optString("betreff"), o.optString("gruppe"), o.optLong("konto"), o.optBoolean("einzeln", true))
            }
        }
    }

    data class Context(
        val vorname: String = "",
        val anredeAlle: String = "zusammen",
        val absenderName: String = "",
        val absenderAdresse: String = "",
        val gruppe: String = "",
        val abmelden: String = "",
        val bilder: Map<String, String> = emptyMap(),
        val hinweis: String = "Du bekommst diese E-Mail, weil du in der Liste „{gruppe}“ von {absender} stehst.",
        val abmeldenText: String = "Abmelden",
    )

    @Volatile var templates: List<Template> = emptyList()

    fun load(json: String) {
        val list = JSONObject(json).getJSONArray("vorlagen")
        templates = (0 until list.length()).map { i ->
            val t = list.getJSONObject(i)
            val f = t.getJSONObject("farben")
            val s = t.getJSONObject("schrift")
            Template(t.getString("id"), t.getString("name"), t.optString("beschreibung"), f.keys().asSequence().associateWith { f.getString(it) },
                s.getString("titel"), s.getString("text"), t.optInt("radius", 0), t.optString("kopf", "links"), t.optString("trenner", "linie"),
                t.optJSONObject("beispiel") ?: JSONObject())
        }
    }

    fun template(id: String): Template? = templates.firstOrNull { it.id == id } ?: templates.firstOrNull()

    fun new(templateId: String = "schlicht", id: String = java.util.UUID.randomUUID().toString()): Doc {
        val t = template(templateId) ?: return Doc(id, "")
        val ex = t.example
        val blocks = ex.optJSONArray("bausteine") ?: JSONArray()
        // The template's example in the user's language (the catalogue translates it).
        fun local(text: String) = if (text.isEmpty()) "" else io.github.veritasx1.limail.i18n.tr(text)
        return Doc(id, local(ex.optString("titel")), local(ex.optString("unterzeile")), t.id, (0 until blocks.length()).map { i ->
            blocks.getJSONObject(i).let { Block(it.optString("art"), local(it.optString("text")), it.optString("link"), it.optString("bild"), it.optString("alt")) }
        }, local(ex.optString("titel")))
    }

    fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun safeLink(link: String): String = link.trim().let { if (Regex("(?i)^(https?://|mailto:)").containsMatchIn(it)) it else "" }

    private fun fill(text: String, ctx: Context) = text.replace("{vorname}", ctx.vorname.ifEmpty { ctx.anredeAlle })

    private fun paragraphs(text: String, style: String): String =
        text.trim().split(Regex("\n\\s*\n")).filter { it.isNotBlank() }.joinToString("") { p ->
            "<p style=\"$style\">" + p.split("\n").joinToString("<br>") { esc(it) } + "</p>"
        }

    /** (html, text) of one mail. */
    fun render(doc: Doc, ctx: Context, template: Template? = template(doc.vorlage)): Pair<String, String> {
        val t = template ?: return "" to ""
        val f = t.colors
        val r = t.radius
        val bodyFont = "font-family:${t.textFont};"
        val titleFont = "font-family:${t.titleFont};"
        val align = if (t.head == "zentriert") "center" else "left"
        val textStyle = "margin:0 0 14px 0;${bodyFont}font-size:16px;line-height:1.55;color:${f["text"]};"
        val out = StringBuilder()
        out.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<meta name=\"color-scheme\" content=\"light\"><title>${esc(doc.titel)}</title></head>")
        out.append("<body style=\"margin:0;padding:0;background:${f["seite"]};\">")
        out.append("<table role=\"presentation\" width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" border=\"0\" bgcolor=\"${f["seite"]}\" " +
            "style=\"background:${f["seite"]};\"><tr><td align=\"center\" style=\"padding:24px 12px;\">")
        out.append("<table role=\"presentation\" width=\"600\" cellspacing=\"0\" cellpadding=\"0\" border=\"0\" bgcolor=\"${f["karte"]}\" " +
            "style=\"width:100%;max-width:600px;background:${f["karte"]};border-radius:${r}px;overflow:hidden;\">")
        val border = if (t.head == "linie") "border-bottom:3px solid ${f["akzent"]};" else ""
        out.append("<tr><td align=\"$align\" bgcolor=\"${f["kopf_hg"]}\" style=\"background:${f["kopf_hg"]};padding:28px 32px 22px 32px;$border\">")
        out.append("<h1 style=\"margin:0;${titleFont}font-size:28px;line-height:1.2;font-weight:bold;color:${f["kopf_text"]};\">${esc(doc.titel)}</h1>")
        if (doc.unterzeile.isNotEmpty())
            out.append("<p style=\"margin:6px 0 0 0;${bodyFont}font-size:14px;color:${f["kopf_text"]};opacity:0.8;\">${esc(doc.unterzeile)}</p>")
        out.append("</td></tr>")
        out.append("<tr><td style=\"padding:26px 32px 8px 32px;\">")
        for (b in doc.bausteine) when (b.art) {
            "ueberschrift" -> out.append("<h2 style=\"margin:22px 0 10px 0;${titleFont}font-size:20px;line-height:1.3;color:${f["akzent"]};\">" +
                "${esc(fill(b.text, ctx))}</h2>")
            "text" -> out.append(paragraphs(fill(b.text, ctx), textStyle))
            "bild" -> ctx.bilder[b.bild]?.takeIf { it.isNotEmpty() }?.let { src ->
                out.append("<p style=\"margin:8px 0 16px 0;text-align:center;\"><img src=\"${esc(src)}\" alt=\"${esc(b.alt)}\" width=\"536\" " +
                    "style=\"display:block;width:100%;max-width:536px;height:auto;border:0;border-radius:${minOf(r, 12)}px;\"></p>")
                if (b.text.isNotEmpty()) out.append("<p style=\"margin:-8px 0 16px 0;${bodyFont}font-size:13px;color:${f["gedimmt"]};text-align:center;\">" +
                    "${esc(fill(b.text, ctx))}</p>")
            }
            "knopf" -> {
                val link = safeLink(b.link)
                if (link.isNotEmpty() && b.text.isNotEmpty()) out.append(
                    "<table role=\"presentation\" cellspacing=\"0\" cellpadding=\"0\" border=\"0\" align=\"$align\" style=\"margin:10px 0 18px 0;\">" +
                        "<tr><td bgcolor=\"${f["akzent"]}\" style=\"background:${f["akzent"]};border-radius:${minOf(r, 24)}px;\">" +
                        "<a href=\"${esc(link)}\" style=\"display:inline-block;padding:12px 22px;${bodyFont}font-size:16px;" +
                        "font-weight:bold;color:${f["akzent_text"]};text-decoration:none;\">${esc(fill(b.text, ctx))}</a></td></tr></table>")
            }
            "trenner" -> out.append(when {
                t.divider.startsWith("ornament:") -> "<p style=\"margin:18px 0;text-align:center;font-size:18px;color:${f["akzent"]};\">${esc(t.divider.substring(9))}</p>"
                t.divider == "punkte" -> "<p style=\"margin:18px 0;text-align:center;font-size:18px;letter-spacing:8px;color:${f["akzent"]};\">• • •</p>"
                else -> "<hr style=\"border:0;border-top:1px solid ${f["linie"]};margin:22px 0;\">"
            })
        }
        out.append("</td></tr>")
        val sender = ctx.absenderName.ifEmpty { ctx.absenderAdresse }
        val reason = ctx.hinweis.replace("{gruppe}", ctx.gruppe).replace("{absender}", sender)
        out.append("<tr><td style=\"padding:16px 32px 26px 32px;border-top:1px solid ${f["linie"]};\">")
        out.append("<p style=\"margin:0;${bodyFont}font-size:12px;line-height:1.5;color:${f["gedimmt"]};\">${esc(sender)}" +
            (if (ctx.absenderName.isNotEmpty() && ctx.absenderAdresse.isNotEmpty())
                " · <a href=\"mailto:${esc(ctx.absenderAdresse)}\" style=\"color:${f["gedimmt"]};\">${esc(ctx.absenderAdresse)}</a>" else "") + "</p>")
        out.append("<p style=\"margin:6px 0 0 0;${bodyFont}font-size:12px;line-height:1.5;color:${f["gedimmt"]};\">${esc(reason)}" +
            (if (ctx.abmelden.isNotEmpty()) " <a href=\"${esc(ctx.abmelden)}\" style=\"color:${f["akzent"]};\">${esc(ctx.abmeldenText)}</a>" else "") + "</p>")
        out.append("</td></tr></table></td></tr></table></body></html>")
        return out.toString() to plain(doc, ctx, reason)
    }

    private fun plain(doc: Doc, ctx: Context, reason: String): String {
        val lines = mutableListOf(doc.titel)
        if (doc.unterzeile.isNotEmpty()) lines += doc.unterzeile
        lines += ""
        for (b in doc.bausteine) when (b.art) {
            "ueberschrift" -> lines += listOf("", fill(b.text, ctx).uppercase(), "")
            "text" -> lines += listOf(fill(b.text, ctx).trim(), "")
            "knopf" -> if (safeLink(b.link).isNotEmpty()) lines += listOf("${fill(b.text, ctx)}: ${safeLink(b.link)}", "")
            "bild" -> if (b.text.isNotEmpty()) lines += listOf("[${fill(b.text, ctx)}]", "")
            "trenner" -> lines += listOf("———", "")
        }
        lines += listOf("--", ctx.absenderName.ifEmpty { ctx.absenderAdresse }, reason)
        if (ctx.abmelden.isNotEmpty()) lines += "${ctx.abmeldenText}: ${ctx.abmelden}"
        return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim() + "\n"
    }

    /** Like Python's urllib.parse.quote: letters, digits, "_.-~/" stay, everything else %XX of its UTF-8 bytes. */
    fun quote(text: String): String = buildString {
        for (byte in text.toByteArray()) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "_.-~/") append(ch) else append("%%%02X".format(c))
        }
    }

    /** A plain mailto – no list server, no counting: the person answers, the sender takes them off the list. */
    fun unsubscribeLink(address: String, title: String) =
        "mailto:$address?subject=${quote("Abmelden: $title")}&body=${quote("Bitte nehmt mich aus der Liste.")}"

    fun firstName(name: String): String {
        var n = name.trim().trim('"')
        if (n.isEmpty() || '@' in n) return ""
        if (',' in n) n = n.substringAfter(',').trim()
        return n.split(Regex("\\s+")).first()
    }

    // ---------- Empfängergruppen ----------

    data class Member(val name: String, val adresse: String, val abgemeldet: Boolean = false)

    data class Group(val id: String, val name: String, val anrede: String = "zusammen", val mitglieder: List<Member> = emptyList()) {
        val active: List<Member> get() = mitglieder.filter { !it.abgemeldet }

        fun toJson(): String = JSONObject().put("id", id).put("name", name).put("anrede", anrede).put("mitglieder", JSONArray(mitglieder.map { m ->
            JSONObject().put("name", m.name).put("adresse", m.adresse).apply { if (m.abgemeldet) put("abgemeldet", true) } })).toString()

        /** Adds what was pasted: one person per line or comma-separated, "Erika Beispiel <erika@…>" or just the address. */
        fun withText(text: String): Pair<Group, Int> {
            val known = mitglieder.map { it.adresse.lowercase() }.toMutableSet()
            val added = mutableListOf<Member>()
            for (part in text.split(Regex("[,;\n]")).map { it.trim() }.filter { it.isNotEmpty() }) {
                val m = Regex("^(.*?)<([^>]+)>$").find(part)
                val (name, address) = if (m != null) m.groupValues[1].trim().trim('"') to m.groupValues[2].trim() else "" to part
                if ('@' !in address || '.' !in address.substringAfterLast('@') || ' ' in address || address.lowercase() in known) continue
                known += address.lowercase(); added += Member(name, address)
            }
            return copy(mitglieder = mitglieder + added) to added.size
        }

        companion object {
            fun new(name: String) = Group(java.util.UUID.randomUUID().toString(), name)
            fun fromJson(text: String): Group {
                val o = JSONObject(text)
                val a = o.optJSONArray("mitglieder") ?: JSONArray()
                return Group(o.getString("id"), o.optString("name"), o.optString("anrede", "zusammen"), (0 until a.length()).map { i ->
                    a.getJSONObject(i).let { Member(it.optString("name"), it.getString("adresse"), it.optBoolean("abgemeldet")) } })
            }
        }
    }

    private val UNSUBSCRIBE = Regex("^\\s*((re|aw|antw)\\s*:\\s*)*abmelden\\s*:", RegexOption.IGNORE_CASE)

    fun isUnsubscribe(subject: String) = UNSUBSCRIBE.containsMatchIn(subject)

    /** Takes the address off every group (kept as "abgemeldet", so it is not added again by accident). */
    fun unsubscribeEverywhere(store: io.github.veritasx1.limail.data.MailStore, address: String): List<String> {
        val changed = mutableListOf<String>()
        for (text in store.groups()) {
            val g = runCatching { Group.fromJson(text) }.getOrNull() ?: continue
            if (g.mitglieder.none { it.adresse.equals(address, true) && !it.abgemeldet }) continue
            val updated = g.copy(mitglieder = g.mitglieder.map { if (it.adresse.equals(address, true)) it.copy(abgemeldet = true) else it })
            store.saveGroup(g.id, updated.toJson()); changed += g.name
        }
        return changed
    }

    /** One finished mail: text and HTML side by side, pictures inside (cid:), List-Unsubscribe, Precedence: bulk. */
    fun buildMail(doc: Doc, ctx: Context, senderName: String, senderAddress: String, to: String, bcc: List<String> = emptyList(),
                  images: Map<String, Pair<String, ByteArray>> = emptyMap()): ByteArray {
        val session = jakarta.mail.Session.getInstance(java.util.Properties())
        val cids = images.keys.associateWith { "$it@limail" }
        val (html, text) = render(doc, ctx.copy(bilder = cids.mapValues { "cid:${it.value}" }))
        val message = PrivateMimeMessage(session)
        message.setFrom(jakarta.mail.internet.InternetAddress(senderAddress, senderName.ifBlank { null }, "UTF-8"))
        message.setRecipients(jakarta.mail.Message.RecipientType.TO, jakarta.mail.internet.InternetAddress.parse(to))
        if (bcc.isNotEmpty()) message.setRecipients(jakarta.mail.Message.RecipientType.BCC, bcc.joinToString(","))
        message.setSubject(doc.betreff.ifBlank { doc.titel }, "UTF-8")
        message.sentDate = java.util.Date()
        if (ctx.abmelden.isNotEmpty()) message.setHeader("List-Unsubscribe", "<${ctx.abmelden}>")
        message.setHeader("Precedence", "bulk")
        message.setHeader("User-Agent", "LiMail")
        val alternative = jakarta.mail.internet.MimeMultipart("alternative")
        alternative.addBodyPart(jakarta.mail.internet.MimeBodyPart().apply { setText(text, "UTF-8") })
        val related = jakarta.mail.internet.MimeMultipart("related")
        related.addBodyPart(jakarta.mail.internet.MimeBodyPart().apply { setText(html, "UTF-8", "html") })
        for ((key, image) in images) related.addBodyPart(jakarta.mail.internet.MimeBodyPart().apply {
            dataHandler = jakarta.activation.DataHandler(jakarta.mail.util.ByteArrayDataSource(image.second, image.first))
            setHeader("Content-ID", "<${cids.getValue(key)}>")
            disposition = jakarta.mail.Part.INLINE
        })
        alternative.addBodyPart(jakarta.mail.internet.MimeBodyPart().apply { setContent(related) })
        message.setContent(alternative)
        message.saveChanges()
        return java.io.ByteArrayOutputStream().also { message.writeTo(it) }.toByteArray()
    }

    /** Big photos made mail-sized (JPEG, at most 1200 px wide). */
    fun scaleImage(data: ByteArray, maxWidth: Int = 1200): ByteArray = runCatching {
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size) ?: return data
        if (bitmap.width <= maxWidth && data.size < 400_000) return data
        val scaled = if (bitmap.width > maxWidth) android.graphics.Bitmap.createScaledBitmap(bitmap, maxWidth, bitmap.height * maxWidth / bitmap.width, true) else bitmap
        java.io.ByteArrayOutputStream().also { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }.getOrDefault(data)

    fun imageType(data: ByteArray): String = when {
        data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() -> "image/jpeg"
        data.size > 4 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() -> "image/png"
        data.size > 3 && data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte() -> "image/gif"
        data.size > 12 && String(data, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
        else -> "application/octet-stream"
    }
}
