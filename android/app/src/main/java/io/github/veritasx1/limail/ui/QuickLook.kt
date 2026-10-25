package io.github.veritasx1.limail.ui

import li.material.liZoomFlaeche
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.veritasx1.limail.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Anhang-Vorschau (card 48c46926, Olaf 07.10.: „man muss nicht jedes mal eine extra app nutzen“): like Quick Look on the
 * iPhone and the attachment preview of LiNotes' Kanban cards – pictures, PDFs, text, audio and video inside LiMail, only
 * looked at (no editing). The share symbol hands it on; what it cannot show opens in another app on a tap.
 */
private const val TEXT_LIMIT = 1024 * 1024
private const val PDF_PAGE_LIMIT = 300
private val TEXT_TYPES = setOf("application/json", "application/xml", "application/x-yaml", "application/javascript",
    "application/x-sh", "application/sql", "application/csv", "text/csv")

fun lookKind(file: File, mime: String): String = when {
    mime.startsWith("image/") && !mime.contains("svg") -> "image"
    mime == "application/pdf" || file.extension.equals("pdf", ignoreCase = true) -> "pdf"
    file.extension.lowercase() in setOf("docx", "docm") || mime.startsWith("application/vnd.openxmlformats-officedocument.wordprocessingml") -> "docx"
    mime.startsWith("audio/") || mime.startsWith("video/") -> "media"
    mime.startsWith("text/") && mime != "text/html" || mime in TEXT_TYPES ||
        file.extension.lowercase() in setOf("txt", "csv", "log", "md", "json", "xml", "ics", "vcf") -> "text"
    else -> "other"
}

@Composable
fun QuickLookScreen(file: File, mime: String, name: String, onShare: () -> Unit, onOpenOther: () -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    var shareMenu by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(onBack = onClose)
    // Card 303374c9: the plain copy lives only as long as the preview shows it.
    DisposableEffect(file) { onDispose { io.github.veritasx1.limail.Attachments.release(file) } }
    Column(Modifier.liZoomFlaeche().fillMaxSize().background(colors.background)
        // Swallow touches, so nothing below reacts.
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                BasicText(tr("Fertig"), style = style(17f, 600, colors.blue), modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onClose).padding(horizontal = 8.dp, vertical = 10.dp))
            }
            Column(Modifier.weight(2f), horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(name, style = style(17f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicText(fileSize(file.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()), style = style(12f, 400, colors.secondary))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { shareMenu = true }
                    .semantics { contentDescription = tr("Teilen") }.padding(10.dp)) { GlyphIcon(Glyph.Share, colors.blue, 24.dp) }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (lookKind(file, mime)) {
                "image" -> ImageLook(file) { OtherLook(name, onOpenOther) }
                "pdf" -> PdfLook(file) { OtherLook(name, onOpenOther) }
                "media" -> MediaLook(file)
                "text" -> TextLook(file)
                "docx" -> DocxLook(file) { OtherLook(name, onOpenOther) }
                else -> OtherLook(name, onOpenOther)
            }
        }
    }
    li.material.LiErscheinen(shareMenu) { ActionSheet(listOf(tr("Teilen …") to onShare, tr("Mit anderer App öffnen …") to onOpenOther), message = name) { shareMenu = false } }
}

@Composable
private fun ImageLook(file: File, failed: @Composable () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, file) { value = withContext(Dispatchers.IO) { decodeSampled(file, 2560) } }
    val image = bitmap
    if (image == null) {
        // A broken file decodes to nothing: give it a moment before saying so.
        var gaveUp by remember(file) { mutableStateOf(false) }
        LaunchedEffect(file) { kotlinx.coroutines.delay(1500); gaveUp = true }
        if (gaveUp) failed()
        return
    }
    ZoomBox { Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
}

/** Two fingers zoom and move, a double tap goes back (or zooms in). */
@Composable
private fun ZoomBox(content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    Box(Modifier.fillMaxSize().clipToBounds()
        .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 8f)
                offset = if (scale == 1f) Offset.Zero else offset + pan
            }
        }
        .onSizeChanged { box = it }
        // A double tap zooms in around the tapped spot (it stayed in the middle – on a PDF only white showed, Michelle 07.10.).
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { at ->
                if (scale > 1f) { scale = 1f; offset = Offset.Zero } else {
                    scale = 2.5f
                    val center = Offset(box.width / 2f, box.height / 2f)
                    offset = (at - center) * (1f - scale)
                }
            })
        }) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }) { content() }
    }
}

private fun decodeSampled(file: File, max: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= max || bounds.outHeight / (sample * 2) >= max) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
} catch (error: Exception) {
    null
}

@Composable
private fun PdfLook(file: File, failed: @Composable () -> Unit) {
    val colors = palette()
    val lock = remember { Mutex() }   // PdfRenderer is not thread-safe: one page at a time
    val renderer by produceState<PdfRenderer?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) } catch (error: Exception) { null }
        }
    }
    var openFailed by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) { kotlinx.coroutines.delay(2000); if (renderer == null) openFailed = true }
    val pdf = renderer
    DisposableEffect(pdf) { onDispose { pdf?.let { kotlinx.coroutines.runBlocking { lock.withLock { it.close() } } } } }
    if (pdf == null) {
        if (openFailed) failed()
        return
    }
    val count = pdf.pageCount
    val sizes = remember(pdf) { List(count.coerceAtMost(PDF_PAGE_LIMIT)) { index -> pdf.openPage(index).use { it.width to it.height } } }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.grouped)) {
        val widthPx = with(LocalDensity.current) { (maxWidth - 24.dp).toPx() }.toInt().coerceIn(200, 1600)
        ZoomBox {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(sizes.size) { index ->
                    val (pageWidth, pageHeight) = sizes[index]
                    val page by produceState<Bitmap?>(null, pdf, index, widthPx) {
                        value = withContext(Dispatchers.IO) {
                            lock.withLock {
                                try {
                                    pdf.openPage(index).use { source ->
                                        val height = (widthPx.toLong() * pageHeight / pageWidth).toInt().coerceAtLeast(1)
                                        Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                                            bitmap.eraseColor(android.graphics.Color.WHITE)
                                            source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        }
                                    }
                                } catch (error: Exception) { null }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().aspectRatio(pageWidth.toFloat() / pageHeight).background(Color.White)) {
                        page?.let { Image(it.asImageBitmap(), tr("Seite {value}", "value" to (index + 1)), Modifier.fillMaxSize()) }
                    }
                }
                if (count > PDF_PAGE_LIMIT) item {
                    BasicText(tr("Die ersten {shown} von {count} Seiten – alle über „Teilen“ in einer anderen App.", "shown" to PDF_PAGE_LIMIT, "count" to count),
                        style = style(13f, 400, colors.secondary).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Word, read by LiMail itself (mail/Docx.kt): offline, macros never run; simplified, and it says so. */
@Composable
private fun DocxLook(file: File, failed: @Composable () -> Unit) {
    val colors = palette()
    val html by produceState<String?>(null, file, colors.dark) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                io.github.veritasx1.limail.mail.Docx.page(io.github.veritasx1.limail.mail.Docx.toHtml(file.readBytes()),
                    tr("Vereinfachte Ansicht – das Original mit allen Einzelheiten über „Teilen“ in einer anderen App."), colors.dark)
            }.getOrDefault("")
        }
    }
    when (val page = html) {
        null -> Unit
        "" -> failed()
        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            MailWebView(page, loadRemote = false, onLink = {}, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun TextLook(file: File) {
    val colors = palette()
    val text by produceState("", file) {
        value = withContext(Dispatchers.IO) {
            val bytes = file.inputStream().use { input -> input.readNBytesCompat(TEXT_LIMIT) }
            String(bytes, Charsets.UTF_8).let { if ('�' in it) String(bytes, java.nio.charset.Charset.forName("windows-1252")) else it }
        }
    }
    SelectionContainer {
        BasicText(text, style = style(15f, 400, colors.label).copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp))
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var read = 0
    while (read < limit) {
        val count = read(buffer, read, limit - read)
        if (count < 0) break
        read += count
    }
    return buffer.copyOf(read)
}

@Composable
private fun MediaLook(file: File) {
    AndroidView(factory = { context ->
        VideoView(context).apply {
            setVideoPath(file.path)
            val controller = MediaController(context)
            controller.setAnchorView(this)
            setMediaController(controller)
            setOnPreparedListener { controller.show(0) }
        }
    }, onRelease = { it.stopPlayback() }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun OtherLook(name: String, onOpenOther: () -> Unit) {
    val colors = palette()
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        GlyphIcon(Glyph.Paperclip, colors.secondary, 56.dp)
        Spacer(Modifier.height(14.dp))
        BasicText(name, style = style(20f, 600, colors.label).copy(textAlign = TextAlign.Center))
        Spacer(Modifier.height(6.dp))
        BasicText(tr("Für diese Datei gibt es keine Vorschau."), style = style(15f, 400, colors.secondary).copy(textAlign = TextAlign.Center))
        Spacer(Modifier.height(20.dp))
        Box(Modifier.clip(RoundedCornerShape(22.dp)).background(colors.blue).clickable(role = Role.Button, onClick = onOpenOther)
            .padding(horizontal = 22.dp, vertical = 12.dp)) {
            BasicText(tr("Mit anderer App öffnen …"), style = style(17f, 600, Color.White))
        }
    }
}
