package io.github.veritasx1.limail.ui

import li.material.liBlattFlaeche
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import org.json.JSONObject

/**
 * Hilfe und Rundgang (card 10a5a8ba) – twin of linux/limail/help.py: the same texts (shared/hilfe/hilfe.json, copied into
 * the assets), translated through the shared catalogue. Entries marked "nur: ubuntu" are left out on the phone.
 */
object HelpContent {
    @Volatile var json: JSONObject = JSONObject()

    fun load(text: String) { json = runCatching { JSONObject(text) }.getOrDefault(JSONObject()) }

    fun sections(): List<Pair<String, List<Pair<String, String>>>> {
        val a = json.optJSONArray("abschnitte") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val s = a.getJSONObject(i)
            val e = s.optJSONArray("eintraege") ?: return@mapNotNull null
            val entries = (0 until e.length()).map { e.getJSONObject(it) }.filter { it.optString("nur").let { n -> n.isEmpty() || n == "android" } }
                .map { tr(it.getString("titel")) to tr(it.getString("text")) }
            if (entries.isEmpty()) null else tr(s.getString("titel")) to entries
        }
    }

    fun tour(): List<Triple<String, String, String>> {
        val a = json.optJSONArray("rundgang") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).let { p -> Triple(p.optString("symbol"), tr(p.getString("titel")), tr(p.getString("text"))) } }
    }
}

@Composable
fun HelpScreen(onClose: () -> Unit) = Elevated {
    val colors = palette()
    var open by remember { mutableStateOf<String?>(null) }
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Einstellungen"), onClose)
            LargeTitle(tr("Hilfe"))
            HelpContent.sections().forEach { (title, entries) ->
                Section(title) {
                    entries.forEachIndexed { i, (question, answer) ->
                        val key = title + question
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = if (open == key) null else key }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BasicText(question, style = style(17f, 400, colors.label), modifier = Modifier.weight(1f))
                                BasicText(if (open == key) "−" else "+", style = style(20f, 400, colors.blue))
                            }
                            AnimatedVisibility(open == key) {
                                BasicText(answer, style = style(15f, 400, colors.secondary), modifier = Modifier.padding(top = 8.dp))
                            }
                        }
                        if (i < entries.lastIndex) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                    }
                }
            }
        }
    }
}

/** Four short pages on the very first start; "Los geht's" leads to Add Account. */
@Composable
fun TourScreen(onDone: () -> Unit) = Elevated {
    val colors = palette()
    val pages = HelpContent.tour()
    var index by remember { mutableStateOf(0) }
    if (pages.isEmpty()) { onDone(); return@Elevated }
    val (symbol, title, text) = pages[index]
    val glyph = when (symbol) { "schutz" -> Glyph.Shield; "ordnung" -> Glyph.Flag; "start" -> Glyph.Compose; else -> Glyph.Envelope }
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
        BasicText(tr("Überspringen"), style = style(17f, 400, colors.blue), modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)
            .clickable(onClick = onDone).padding(8.dp))
        Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            GlyphIcon(glyph, colors.blue, 84.dp)
            Spacer(Modifier.height(24.dp))
            BasicText(title, style = style(28f, 700, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(12.dp))
            BasicText(text, style = style(17f, 400, colors.secondary).copy(textAlign = TextAlign.Center))
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                pages.indices.forEach { i -> Box(Modifier.size(8.dp).clip(CircleShape).background(if (i == index) colors.blue else colors.fill)) }
            }
            FilledButton(if (index == pages.lastIndex) tr("Los geht's") else tr("Weiter"), modifier = Modifier.heightIn(min = 50.dp)) {
                if (index == pages.lastIndex) onDone() else index++
            }
        }
    }
}


/** „Quelltext zeigen“ (card 70468439): the mail as it came, every header line, selectable – a Profi-Funktion. */
@Composable
fun SourceScreen(source: Pair<String, Int>?, onClose: () -> Unit) = Elevated {
    val colors = palette()
    androidx.activity.compose.BackHandler(onBack = onClose)
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Zurück"), onClose)
            LargeTitle(tr("Quelltext"))
            if (source == null) {
                BasicText(tr("Der Quelltext ist noch nicht auf dem Gerät. Öffne die E-Mail einmal mit Netz."), style = style(15f, 400, colors.secondary),
                    modifier = Modifier.padding(16.dp))
            } else {
                val (raw, size) = source
                // Folded header lines begin with a space; the wrap broke right there and drew an empty line (Michelle 07.10.) –
                // leading spaces become non-breaking ones.
                val text = raw.replace("\r\n", "\n").lines().joinToString("\n") { line ->
                    val lead = line.takeWhile { it == ' ' || it == '\t' }
                    "\u00A0".repeat(lead.length) + line.substring(lead.length)
                }
                if (size > raw.toByteArray().size) BasicText(tr("Gekürzt: die ersten {shown} von {all} KB.", "shown" to raw.toByteArray().size / 1024,
                    "all" to size / 1024), style = style(13f, 400, colors.secondary), modifier = Modifier.padding(horizontal = 16.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    BasicText(text, style = style(12f, 400, colors.label).copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        modifier = Modifier.padding(16.dp))
                }
            }
        }
    }
}


/**
 * Lizenzen (Michelle 07.10., card 91b79ccc) – like Apple's Einstellungen › Info › Rechtliches: LiMail's own licence and
 * every library shipped in it, with its full text (SQLCipher asks for it on such a page). From shared/lizenzen.
 */
@Composable
fun LicensesScreen(onClose: () -> Unit) = Elevated {
    val colors = palette()
    val context = androidx.compose.ui.platform.LocalContext.current
    val data = remember {
        runCatching { org.json.JSONObject(context.assets.open("lizenzen.json").use { it.readBytes().decodeToString() }) }.getOrNull()
    }
    var showing by remember { mutableStateOf<Pair<String, String>?>(null) }
    androidx.activity.compose.BackHandler { if (showing != null) showing = null else onClose() }
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {   // Leisten-Regel (5015c530)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            val open = showing
            if (open != null) {
                NavBar(tr("Lizenzen"), { showing = null })
                LargeTitle(open.first)
                androidx.compose.foundation.text.selection.SelectionContainer {
                    BasicText(open.second, style = style(13f, 400, colors.label),   // Systemschrift wie iOS „Rechtliches“ (Michelle 08.10.)
                        modifier = Modifier.padding(16.dp))
                }
                return@Column
            }
            NavBar(tr("Einstellungen"), onClose)
            LargeTitle(tr("Lizenzen"))
            if (data == null) { BasicText(tr("Die Lizenzliste fehlt."), style = style(15f, 400, colors.secondary), modifier = Modifier.padding(16.dp)); return@Column }
            val texts = data.getJSONObject("texts")
            val app = data.getJSONObject("app")
            Section(null, footer = tr("LiMail ist freie Software: Sie dürfen es unter den Bedingungen der GNU General Public License, Version 3 oder später, weitergeben und verändern.")) {
                ListRow("LiMail – GPL-3.0", value = app.optString("copyright"), divider = false) { showing = "LiMail – GPL-3.0" to texts.optString(app.getString("text")) }
            }
            val libs = data.getJSONArray("android")
            Section(tr("Mitgelieferte Bibliotheken")) {
                for (i in 0 until libs.length()) {
                    val lib = libs.getJSONObject(i)
                    // Opens the licence text – so a chevron like every row that leads somewhere (Michelle 0d43f902)
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { showing = lib.getString("name") to texts.optString(lib.getString("text")) }
                        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            BasicText(lib.getString("name"), style = style(17f, 400, colors.label))
                            BasicText(listOf(lib.getString("version"), lib.getString("license")).filter { it.isNotEmpty() }.joinToString(" · "),   // no „– ·“ without a version (40bc456e)
                            style = style(13f, 400, colors.secondary))
                            BasicText(tr(lib.getString("use")), style = style(13f, 400, colors.secondary))
                        }
                        GlyphIcon(Glyph.Chevron, colors.tertiary, 16.dp, Modifier.padding(start = 6.dp))
                    }
                    if (i < libs.length() - 1) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
            }
        }
    }
}
