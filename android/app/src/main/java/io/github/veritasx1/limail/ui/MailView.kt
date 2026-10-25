package io.github.veritasx1.limail.ui

import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import kotlin.math.roundToInt
import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn

/**
 * The HTML part of a mail in a closed-off WebView (card 3360de7f): the HTML is already cleaned by SafeHtml; here the
 * WebView itself also has no JavaScript, no files, no content providers, no Safe Browsing (that would ask Google
 * about every link) – and without "Bilder laden" not a single request leaves the phone.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MailWebView(html: String, loadRemote: Boolean, onLink: (String) -> Unit, modifier: Modifier = Modifier,
                /** A picture that did not load (its address as asked for) – for „nicht geladen: unverschlüsselte Verbindung“. */
                onImageFailed: (String) -> Unit = {}) {
    // The mail's text follows the system font size like everything else (card 83ba8165) – 200 % there is 200 % here.
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    AndroidView(modifier = modifier, factory = { context ->
        WebView(context).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                databaseEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setGeolocationEnabled(false)
                cacheMode = WebSettings.LOAD_NO_CACHE
                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
                loadWithOverviewMode = true
                useWideViewPort = true
                textZoom = 100
            }
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        }
    }, update = { web ->
        web.settings.textZoom = (fontScale * 100).roundToInt()
        web.settings.blockNetworkLoads = !loadRemote
        web.settings.loadsImagesAutomatically = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame) onLink(request.url.toString())
                return true  // never navigate inside the mail
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                // Aborted because the mail is shown anew: not a picture that failed.
                if (!request.isForMainFrame && error.description?.contains("ERR_ABORTED") != true) onImageFailed(request.url.toString())
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame) onImageFailed(request.url.toString())
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val scheme = request.url.scheme?.lowercase()
                // Only pictures from the web, only after "Bilder laden", only encrypted (Olaf 07.10.: http is asked for as
                // https by SafeHtml); everything else is answered with nothing.
                val allowed = loadRemote && scheme == "https" &&
                    request.method == "GET" && request.requestHeaders["Accept"]?.contains("image") != false
                return if (allowed) null else WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
            }
        }
        if (web.tag != html) {
            web.tag = html
            web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    })
}

/** One calm line above the mail: what was held back, what was removed. Tapping it offers to load. */
@Composable
fun RemoteBanner(blocked: Int, trackers: Int, onClick: () -> Unit) {
    val colors = palette()
    val lines = listOfNotNull(
        if (blocked > 0) tr("Entfernte Inhalte wurden blockiert.") else null,
        if (trackers > 0) trn("{n} Zählpixel entfernt.", "{n} Zählpixel entfernt.", trackers) else null,
    )
    if (lines.isEmpty()) return
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.cell)
        .clickable(enabled = blocked > 0, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(Glyph.Shield, colors.secondary, 18.dp)
        Spacer(Modifier.width(10.dp))
        BasicText(lines.joinToString(" "), style = style(14f, 400, colors.secondary), modifier = Modifier.weight(1f))
        if (blocked > 0) BasicText(tr("Laden"), style = style(15f, 600, colors.blue), modifier = Modifier.padding(start = 8.dp))
    }
}

/** "Link öffnen?": where it really goes (the domain big), then Öffnen or Abbrechen. */
@Composable
fun LinkSheet(url: String, onOpen: () -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: url
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    BasicText(host, style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    BasicText(url, style = style(13f, 400, colors.secondary).copy(textAlign = TextAlign.Center), maxLines = 3,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                Box(Modifier.fillMaxWidth().height(56.dp).clickable { onClose(); onOpen() }, contentAlignment = Alignment.Center) {
                    BasicText(tr("Im Browser öffnen"), style = style(20f, 400, colors.blue))
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(14.dp)).background(colors.cell).clickable(onClick = onClose),
                contentAlignment = Alignment.Center) {
                BasicText(tr("Abbrechen"), style = style(20f, 600, colors.blue))
            }
        }
    }
}

/**
 * Drucken (card 8519ff3f): the mail with its head (Von, An, Datum, Betreff) through Android's print service – which
 * also offers „Als PDF speichern“. Remote images only if they were allowed for reading; scripts never.
 */
fun printMail(context: android.content.Context, mail: io.github.veritasx1.limail.data.Stored, body: io.github.veritasx1.limail.mail.Body?, loadRemote: Boolean) {
    val h = mail.header
    fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    val head = "<div style=\"font-family:sans-serif;font-size:12px;border-bottom:1px solid #999;padding-bottom:8px;margin-bottom:12px\">" +
        "<b>" + esc(tr("Von: {value}", "value" to "${h.from} <${h.fromAddress}>")) + "</b><br>" +
        esc(tr("An: {names}", "names" to h.to.joinToString(", "))) + "<br>" +
        esc(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(h.date))) + "<br>" +
        "<b>" + esc(h.subject) + "</b></div>"
    val content = body?.html?.let { io.github.veritasx1.limail.mail.SafeHtml.prepare(it, loadRemote, dark = false).html }
        ?: "<pre style=\"white-space:pre-wrap;font-family:sans-serif\">" + esc(body?.text ?: mail.preview) + "</pre>"
    val html = content.replace(Regex("(?i)<body[^>]*>"), "$0$head").let { if (it.contains(head)) it else head + it }
    val web = WebView(context)
    web.settings.javaScriptEnabled = false
    web.settings.blockNetworkLoads = !loadRemote
    web.webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String?) {
            val printer = context.getSystemService(android.print.PrintManager::class.java)
            printer.print(h.subject.ifBlank { "E-Mail" }, view.createPrintDocumentAdapter(h.subject.ifBlank { "E-Mail" }),
                android.print.PrintAttributes.Builder().build())
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
    }
    web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
}
