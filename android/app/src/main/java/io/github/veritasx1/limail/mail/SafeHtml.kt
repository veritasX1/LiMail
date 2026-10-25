package io.github.veritasx1.limail.mail

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Cards 3360de7f and fcca25da: an HTML mail made safe to show – before it ever reaches the WebView.
 *
 * - Nothing runs: scripts, frames, plug-ins, forms, `on…` handlers and `javascript:` links are gone.
 * - Nothing phones home: tracking pixels (1 × 1, hidden, known tracker hosts) are removed for good; other remote
 *   images and CSS backgrounds are held back until the user taps "Bilder laden" (Apple: "Mail-Aktivitäten schützen",
 *   here without a proxy server – they simply are not loaded).
 * - Links lose their tracking parameters (utm_*, fbclid, gclid, mc_eid …).
 * - A Content-Security-Policy repeats all that, in case anything slipped through.
 */
object SafeHtml {
    private val HTTP_URL = Regex("""url\(\s*(['"]?)(http://[^'")\s]+)""", RegexOption.IGNORE_CASE)

    data class Prepared(
        val html: String,
        /** Remote images/backgrounds held back – the banner shows only when this is > 0. */
        val blocked: Int,
        /** Tracking pixels removed (never loaded, not even after "Bilder laden"). */
        val trackers: Int,
        /** Links that lost tracking parameters. */
        val cleanedLinks: Int,
        /** The mail sets its own colours: in dark mode it is shown as designed (on white), not recoloured. */
        val ownColors: Boolean,
        /** Images that came as http://, asked for over https:// instead (Olaf 07.10.) – never plain text over the net. A view
         *  that cannot load one of these says „nicht geladen: unverschlüsselte Verbindung“. */
        val upgraded: Set<String> = emptySet(),
    )

    private val DANGEROUS = "script, noscript, iframe, frame, frameset, object, embed, applet, form, input, button, select, textarea, " +
        "base, meta, link, portal, svg script, template"

    /** Hosts that exist to count opens – a selection of the common ones (newsletters, shops, CRMs). */
    private val TRACKER_HOSTS = listOf(
        "list-manage.com", "mailchimp.com", "mcusercontent.com/track", "sendgrid.net", "sendgrid.com", "mandrillapp.com", "mailgun.org",
        "mailgun.net", "sparkpostmail.com", "exacttarget.com", "exct.net", "rs6.net", "constantcontact.com", "hubspot.com", "hs-analytics.net",
        "hubspotlinks.com", "mktoresp.com", "mkt.com", "pardot.com", "salesforce.com/track", "klaviyo.com", "klclick.com", "emarsys.net",
        "doubleclick.net", "google-analytics.com", "googletagmanager.com", "facebook.com/tr", "bat.bing.com", "newsletter2go.com",
        "rapidmail.de", "cleverreach.com", "sendinblue.com", "brevo.com", "sib.com", "mjt.lu", "mailjet.com", "awstrack.me", "eloqua.com",
        "omtrdc.net", "2o7.net", "pixel.", "track.", "tracking.", "open.", "/open.", "/track/", "/pixel", "/o.gif", "/beacon",
    )

    private val TRACKING_PARAMS = Regex("^(utm_.*|fbclid|gclid|gclsrc|dclid|msclkid|yclid|twclid|igshid|mc_eid|mc_cid|_hsenc|_hsmi|" +
        "hsctatracking|mkt_tok|oly_anon_id|oly_enc_id|vero_id|vero_conv|wickedid|rb_clickid|s_cid|ef_id|_ke|trk|trkcampaign|sc_cid|" +
        "ss_source|ss_campaign_id|elqtrackid|elqtrack|cmpid|ncid)$", RegexOption.IGNORE_CASE)

    private val REMOTE = Regex("^(https?:)?//", RegexOption.IGNORE_CASE)
    private val CSS_URL = Regex("url\\(\\s*(['\"]?)\\s*((?:https?:)?//[^)'\"]*)\\1\\s*\\)", RegexOption.IGNORE_CASE)

    /** [failed]: pictures that did not come over https – left out, so no broken-picture sign stands there (Michelle 07.10.). */
    fun prepare(html: String, loadRemote: Boolean, dark: Boolean, failed: Set<String> = emptySet()): Prepared {
        val doc = Jsoup.parse(html)
        var blocked = 0
        var trackers = 0
        var cleaned = 0

        doc.select(DANGEROUS).remove()
        for (element in doc.getAllElements()) {
            for (attribute in element.attributes().asList()) {
                val key = attribute.key.lowercase()
                val value = attribute.value.trim()
                when {
                    key.startsWith("on") -> element.removeAttr(attribute.key)
                    key in setOf("href", "src", "action", "formaction", "background", "poster", "srcset", "xlink:href", "data") &&
                        value.lowercase().replace(Regex("\\s"), "").let { it.startsWith("javascript:") || it.startsWith("vbscript:") ||
                            (it.startsWith("data:") && !it.startsWith("data:image/")) } -> element.removeAttr(attribute.key)
                }
            }
        }

        // Tracking pixels: gone for good. Other remote images: held back unless the user said "Bilder laden".
        val upgraded = HashSet<String>()
        fun secure(url: String): String =
            if (url.startsWith("http://", ignoreCase = true)) ("https://" + url.substring(7)).also { upgraded += it } else url
        for (img in doc.select("img")) {
            val src = img.attr("src").trim()
            if (isTracker(img, src)) { img.remove(); trackers++; continue }
            img.removeAttr("srcset")
            if (REMOTE.containsMatchIn(src) && !loadRemote) {
                img.attr("data-limail-src", src).removeAttr("src")
                blocked++
            } else if (loadRemote) secure(src).let { if (it in failed) img.removeAttr("src") else img.attr("src", it) }
        }
        for (element in doc.select("[background]")) if (REMOTE.containsMatchIn(element.attr("background"))) {
            if (!loadRemote) { element.removeAttr("background"); blocked++ } else element.attr("background", secure(element.attr("background").trim()))
        }
        for (element in doc.select("picture source, video, audio, source")) {
            if (!loadRemote) { element.remove(); blocked++ }
        }
        // CSS backgrounds in style attributes and <style> blocks.
        for (element in doc.select("[style]")) {
            val style = element.attr("style")
            if (CSS_URL.containsMatchIn(style) && !loadRemote) {
                element.attr("style", CSS_URL.replace(style) { blocked++; "none" })
            }
        }
        for (style in doc.select("style")) {
            val css = style.data()
            // @import pulls in remote style sheets – those can track too.
            val withoutImports = css.replace(Regex("@import[^;]*;", RegexOption.IGNORE_CASE), "")
            val safe = if (loadRemote) withoutImports else CSS_URL.replace(withoutImports) { blocked++; "none" }
            if (safe != css) style.empty().appendChild(org.jsoup.nodes.DataNode(safe))
        }

        for (link in doc.select("a[href]")) {
            val href = link.attr("href")
            val clean = cleanLink(href)
            if (clean != href) { link.attr("href", clean); cleaned++ }
        }

        val ownColors = hasOwnColors(doc)
        head(doc, loadRemote, dark && !ownColors)
        if (loadRemote) {   // CSS url(http://…) too
            for (element in doc.select("[style]")) element.attr("style", element.attr("style").replace(HTTP_URL) { "url(" + it.groupValues[1] + secure(it.groupValues[2]) }) 
            // Only a sheet that changes is written anew, as plain data: html() read the CSS as HTML and destroyed it – our own
            // „img:not([src]){display:none}“ too, so a failed picture kept its broken sign (Michelle 07.10., fcca25da).
            for (style in doc.select("style")) {
                val css = style.data()
                val safe = css.replace(HTTP_URL) { "url(" + it.groupValues[1] + secure(it.groupValues[2]) }
                if (safe != css) style.empty().appendChild(org.jsoup.nodes.DataNode(safe))
            }
        }
        return Prepared(doc.outerHtml(), blocked, trackers, cleaned, ownColors, upgraded)
    }

    private fun isTracker(img: Element, src: String): Boolean {
        fun size(name: String) = img.attr(name).trim().removeSuffix("px").toIntOrNull()
            ?: Regex("(?i)$name\\s*:\\s*(\\d+)px").find(img.attr("style"))?.groupValues?.get(1)?.toIntOrNull()
        val w = size("width"); val h = size("height")
        if (w != null && h != null && w <= 2 && h <= 2) return true
        val style = img.attr("style").lowercase().replace(" ", "")
        if (REMOTE.containsMatchIn(src) && ("display:none" in style || "visibility:hidden" in style || Regex("opacity:0(\\.0*)?(;|$)").containsMatchIn(style) ||
                ("width:0" in style && "height:0" in style))) return true
        val lower = src.lowercase()
        return REMOTE.containsMatchIn(src) && TRACKER_HOSTS.any { it in lower }
    }

    /** The same link without tracking parameters; anything that isn't a plain web link stays as it is. */
    fun cleanLink(href: String): String {
        val question = href.indexOf('?')
        if (question < 0 || !href.lowercase().let { it.startsWith("http://") || it.startsWith("https://") }) return href
        val hash = href.indexOf('#', question).let { if (it < 0) href.length else it }
        val kept = href.substring(question + 1, hash).split('&').filter { part ->
            part.isNotEmpty() && !TRACKING_PARAMS.matches(part.substringBefore('=').let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) })
        }
        return href.substring(0, question) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + href.substring(hash)
    }

    /** Does the mail paint its own colours (newsletters)? Then Apple shows it unchanged – and so do we. */
    private fun hasOwnColors(doc: Document): Boolean {
        if (doc.select("[bgcolor], [color], font[color]").isNotEmpty()) return true
        val colour = Regex("(?i)(^|[;{\\s])(background(-color)?|color)\\s*:")
        if (doc.select("[style]").any { colour.containsMatchIn(it.attr("style")) }) return true
        return doc.select("style").any { colour.containsMatchIn(it.data()) }
    }

    private fun head(doc: Document, loadRemote: Boolean, recolour: Boolean) {
        val images = if (loadRemote) "data: cid: https:" else "data: cid:"   // never http: – see Prepared.upgraded
        doc.head().prependElement("meta").attr("http-equiv", "Content-Security-Policy")
            .attr("content", "default-src 'none'; img-src $images; style-src 'unsafe-inline'; font-src data:; media-src 'none'; form-action 'none'")
        doc.head().prependElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
        // Readable on a phone: nothing wider than the screen, long words wrap. Plain mails get the app's colours in dark mode.
        val base = "html{-webkit-text-size-adjust:100%}body{margin:0;padding:0 16px 16px;font-family:sans-serif;font-size:17px;line-height:1.4;" +
            "overflow-wrap:anywhere}img{max-width:100%;height:auto}table{max-width:100%!important}pre{white-space:pre-wrap}" +
            "img:not([src]){display:none}blockquote{margin:0 0 0 8px;padding-left:10px;border-left:2px solid #8e8e93}"
        val colours = if (recolour) "body{color:#fff;background:#000}a{color:#0a84ff}" else "body{background:#fff;color:#000}a{color:#007aff}"
        doc.head().appendElement("style").appendText(base + colours)
    }
}
