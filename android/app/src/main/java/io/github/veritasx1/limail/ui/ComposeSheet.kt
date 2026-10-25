package io.github.veritasx1.limail.ui

import li.material.spec
import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Draft

/**
 * Writing a mail, like the iPhone's compose sheet (card b78b1a60): "Abbrechen", the title, the blue
 * send arrow; An, a folded "Kopie/Blindkopie, Von" line that opens on a tap, Betreff, then the text.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ComposeSheet(model: AppModel, draft: Draft) {
    val colors = palette()
    val accounts = model.accounts().filter { it.enabled }
    val account = model.accounts().firstOrNull { it.id == draft.account }
    var choosingFrom by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(draft.cc.isNotBlank() || draft.bcc.isNotBlank()) }
    var askDiscard by remember { mutableStateOf(false) }
    var laterSheet by remember { mutableStateOf(false) }
    // Like Apple: a reply starts writing at the top of the text (above the quote), a new mail in "An:".
    // The text with formatting (card 4d70046d): a rich text state; replies start at the top (above the quote) like Apple.
    val rich = remember {
        com.mohamedrejeb.richeditor.model.RichTextState().apply {
            listEdges(this)
            if (draft.html != null) setHtml(draft.html) else setText(draft.text)
            selection = androidx.compose.ui.text.TextRange(0)
        }
    }
    var formatBar by remember { mutableStateOf(false) }
    var formatted by remember { mutableStateOf(draft.html != null) }
    androidx.compose.runtime.LaunchedEffect(rich) {
        androidx.compose.runtime.snapshotFlow { rich.annotatedString }.collect { _ ->
            // toText(), not annotatedString.text: the editor joins paragraphs with a space there – a reply went out as one
            // single line, quote and all (Michelle 07.10., card 1ac0db38).
            val plain = rich.toText().replace(WIDE_BULLET, "$1• ")   // the plain part keeps „• “ like Ubuntu (card 064892c6)
            val html = if (formatted) quotesToBlockquotes(rich.toHtml()) else null
            if (plain != model.draft.value?.text || html != model.draft.value?.html) model.setDraft(model.draft.value?.copy(text = plain, html = html))
        }
    }
    val bodyFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val toFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        runCatching { if (draft.to.isBlank()) toFocus.requestFocus() else bodyFocus.requestFocus() }
    }
    fun change(update: Draft.() -> Draft) { model.setDraft(model.draft.value?.update()) }
    // Anhängen (card c75ced07): photos through the system picker (no access to the whole gallery), files through
    // the system's file chooser. The bytes are read once and kept encrypted until the mail is out.
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun take(uris: List<android.net.Uri>) = scope.launch {
        for (uri in uris) {
            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { readUri(context, uri) } ?: continue
            model.attach(file.first, file.second, file.third)
        }
    }
    val photos = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia()) { take(it) }
    val files = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { take(it) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val canSend = draft.sendable && !model.sending.value
    // Pulled down by its title row (card 4feab07b): past 120 dp it shrinks to a bar over the list, like the iPhone.
    // The pull follows the finger 1:1; let go, the sheet springs back with the finger's speed, or goes down from
    // where it is (card f97a1bd3) – no jump back to the top.
    val pulled = remember { androidx.compose.animation.core.Animatable(0f) }
    val dpPx = androidx.compose.ui.platform.LocalDensity.current.density
    val minimizeAt = 120f * dpPx
    val pull = androidx.compose.foundation.gestures.rememberDraggableState { dy -> scope.launch { pulled.snapTo((pulled.value + dy).coerceAtLeast(0f)) } }

    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x33000000))) {
        // The pull sits before the offset (steady coordinates); the scrolling fields below take their own drags first.
        Column(Modifier.liBlattFlaeche().fillMaxSize()
            .draggable(pull, androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { speed ->
                // Apple: where it ends up is where the throw would carry it, not only where the finger let go
                if (pulled.value + speed * 0.1f > minimizeAt) { focusManager.clearFocus(); model.minimizeDraft() }
                else pulled.animateTo(0f, li.material.LiBewegung.SEITE_ABGEBROCHEN.spec(0.5f), speed)
            })
            .offset { androidx.compose.ui.unit.IntOffset(0, pulled.value.toInt()) }.windowInsetsPadding(WindowInsets.statusBars).padding(top = 10.dp)
            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(colors.background).imePadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp)
                // TalkBack cannot pull: the same as an action on the title row.
                .semantics { customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(tr("Minimieren")) { focusManager.clearFocus(); model.minimizeDraft(); true }) }
                .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) {
                        focusManager.clearFocus()  // the keyboard goes, so the choice below is visible
                        if (draft.isEmpty && draft.saved == null) model.discardDraft() else askDiscard = true
                    }.padding(vertical = 10.dp))
                BasicText(draft.subject.ifBlank { tr("Neue E-Mail") }, style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                // Verschlüsselung und Signatur (card a43b03f3): seal and lock, only for an account with a certificate or key.
                val kind = if (model.keychain.enabled) model.keychain.kind(draft.account) else null
                if (kind != null) {
                    val addresses = draft.recipients().getOrNull()?.let { (t, c, b) -> (t + c + b).map { it.address } }.orEmpty()
                    val lacking = runCatching { model.keychain.missing(kind, addresses) }.getOrDefault(addresses)
                    val canLock = addresses.isNotEmpty() && lacking.isEmpty()
                    if (draft.encrypt && !canLock) androidx.compose.runtime.SideEffect { change { copy(encrypt = false) } }
                    Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Switch) { change { copy(sign = !sign) } }
                        .semantics { contentDescription = if (draft.sign) tr("Signieren ist an") else tr("Signieren ist aus") },
                        contentAlignment = Alignment.Center) { GlyphIcon(Glyph.Seal, if (draft.sign) colors.blue else colors.tertiary, 22.dp) }
                    Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Switch) {
                        if (canLock) change { copy(encrypt = !encrypt) }
                        else model.sendProblem.value = if (addresses.isEmpty()) tr("Bitte gib mindestens einen Empfänger ein.")
                            else tr("Verschlüsseln nicht möglich – es fehlt ein Schlüssel für: {who}", "who" to lacking.joinToString(", "))
                    }.semantics { contentDescription = if (draft.encrypt) tr("Verschlüsseln ist an") else tr("Verschlüsseln ist aus") },
                        contentAlignment = Alignment.Center) {
                        GlyphIcon(Glyph.Lock, if (draft.encrypt) colors.blue else colors.tertiary, 22.dp)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                // Tap: send. Hold: "Später senden" (Apple).
                Box(Modifier.size(36.dp).clip(CircleShape).background(if (canSend) colors.blue else colors.fill)
                    .combinedClickable(enabled = canSend, role = Role.Button, onLongClickLabel = tr("Später senden"),
                        onLongClick = { focusManager.clearFocus(); laterSheet = true }, onClick = model::send)
                    .semantics { contentDescription = tr("Senden") },
                    contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.ArrowUp, if (canSend) Color.White else colors.tertiary, 20.dp)
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                AddressRow(tr("An:"), draft.to, Modifier.focusRequester(toFocus), suggest = model.store::suggestions, outside = model::outsideDomains) { change { copy(to = it) } }
                if (expanded) {
                    AddressRow(tr("Kopie:"), draft.cc, suggest = model.store::suggestions, outside = model::outsideDomains) { change { copy(cc = it) } }
                    AddressRow(tr("Blindkopie:"), draft.bcc, suggest = model.store::suggestions, outside = model::outsideDomains) { change { copy(bcc = it) } }
                    // Like Apple (card b5693086): with several accounts „Von:“ chooses who writes – the keyboard goes first, so the
                    // whole choice is in sight (Michelle 24.10.: a tap on an entry did nothing with the keyboard open).
                    StaticRow(tr("Von:"), account?.email.orEmpty(), if (accounts.size > 1) Modifier.clickable { focusManager.clearFocus(); keyboard?.hide(); choosingFrom = true } else Modifier)
                } else {
                    StaticRow(tr("Kopie/Blindkopie, Von:"), account?.email.orEmpty(), Modifier.clickable { expanded = true })
                }
                InputRow(tr("Betreff:"), draft.subject, KeyboardType.Text, KeyboardCapitalization.Sentences) { change { copy(subject = it) } }
                model.sendProblem.value?.let {
                    BasicText(it, style = style(15f, 400, colors.red), modifier = Modifier.padding(16.dp))
                }
                if (model.sending.value) BasicText(tr("Wird gesendet …"), style = style(15f, 400, colors.secondary), modifier = Modifier.padding(16.dp))
                draft.files.forEach { f ->
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.fill)
                        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.Paperclip, colors.secondary, 18.dp)
                        Spacer(Modifier.width(8.dp))
                        BasicText(f.name, style = style(15f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        BasicText(fileSize(f.size), style = style(13f, 400, colors.secondary), modifier = Modifier.padding(horizontal = 8.dp))
                        Box(Modifier.size(28.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = tr("Entfernen")) { model.detach(f) }
                            .semantics { contentDescription = tr("{name} entfernen", "name" to f.name) }, contentAlignment = Alignment.Center) {
                            GlyphIcon(Glyph.Close, colors.secondary, 14.dp)
                        }
                    }
                }
                if (draft.files.sumOf { it.size } > 20_000_000) BasicText(tr("Mehr als 20 MB – viele Server nehmen so große E-Mails nicht an."),
                    style = style(13f, 400, colors.orange), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                // Quotes like the reading view (Michelle 07.10., card 1ac0db38): a blue bar per level in the margin, the text
                // blue, the „>“ markers hidden – they stay in the text, so the mail still goes out as plain text with „> “.
                var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                val quoteBlue = colors.blue
                // Same geometry as PlainText.kt: per level a 2 dp bar and 10 dp space, the text indented behind them (76d133ef).
                val levelIndent = with(androidx.compose.ui.platform.LocalDensity.current) { QUOTE_STEP.toSp() }
                androidx.compose.runtime.LaunchedEffect(rich) {
                    androidx.compose.runtime.snapshotFlow { rich.annotatedString.text to rich.annotatedString.paragraphStyles.map { it.start to it.end } }
                        .distinctUntilChanged().collect { (text, paragraphs) -> styleQuotes(rich, text, paragraphs, quoteBlue, levelIndent) }
                }
                Box(Modifier.fillMaxWidth().heightIn(min = 240.dp).drawBehind {
                    val l = layout ?: return@drawBehind
                    val text = rich.annotatedString.text
                    for ((start, end) in rich.annotatedString.paragraphStyles.map { it.start to it.end }) {
                        val depth = quoteDepth(text, start, end).first
                        if (depth == 0 || start >= l.layoutInput.text.length) continue
                        val top = l.getLineTop(l.getLineForOffset(start)) + 16.dp.toPx()
                        val bottom = l.getLineBottom(l.getLineForOffset((end - 1).coerceIn(start, l.layoutInput.text.length - 1).coerceAtLeast(0))) + 16.dp.toPx()
                        repeat(depth.coerceAtMost(3)) { i ->
                            drawRect(quoteBlue, androidx.compose.ui.geometry.Offset((16.dp + QUOTE_STEP * i).toPx(), top), androidx.compose.ui.geometry.Size(2.dp.toPx(), bottom - top))
                        }
                    }
                }.padding(16.dp)) {
                    com.mohamedrejeb.richeditor.ui.BasicRichTextEditor(state = rich, textStyle = style(17f, 400, colors.label),
                        onTextLayout = { layout = it },
                        cursorBrush = SolidColor(colors.blue),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().focusRequester(bodyFocus).semantics { contentDescription = tr("Text der E-Mail") })
                }
            }
            // The bar under the text (above the keyboard), like Apple's: add a photo or a file.
            // "Aa": the format bar (Apple's), above the attach buttons.
            if (formatBar) Row(Modifier.fillMaxWidth().background(colors.grouped).padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                fun style(t: androidx.compose.ui.text.SpanStyle) { formatted = true; rich.toggleSpanStyle(t) }
                val cur = rich.currentSpanStyle
                listOf(
                    Triple("F", tr("Fett"), cur.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold) to {
                        style(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) },
                    Triple("K", tr("Kursiv"), cur.fontStyle == androidx.compose.ui.text.font.FontStyle.Italic) to {
                        style(androidx.compose.ui.text.SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) },
                    Triple("U", tr("Unterstrichen"), cur.textDecoration?.contains(androidx.compose.ui.text.style.TextDecoration.Underline) == true) to {
                        style(androidx.compose.ui.text.SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)) },
                    Triple("•", tr("Aufzählung"), rich.isUnorderedList) to { formatted = true; rich.toggleUnorderedList() },
                    Triple("1.", tr("Nummerierung"), rich.isOrderedList) to { formatted = true; rich.toggleOrderedList() },
                    // Zitatebene like the Mac's Format menu (card 1ac0db38): one „>“ more or less on every chosen line.
                    Triple("»", tr("Zitatebene erhöhen"), false) to { quoteLevel(rich, 1) },
                    Triple("«", tr("Zitatebene verringern"), false) to { quoteLevel(rich, -1) },
                ).forEach { (t, action) ->
                    val (label, name, on) = t
                    Box(Modifier.padding(2.dp).size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (on) colors.fill else Color.Transparent)
                        .clickable(role = Role.Button, onClick = action).semantics { contentDescription = name; selected = on }, contentAlignment = Alignment.Center) {
                        BasicText(label, style = style(18f, if (label == "F") 700 else 500, colors.label).copy(
                            fontStyle = if (label == "K") androidx.compose.ui.text.font.FontStyle.Italic else null,
                            textDecoration = if (label == "U") androidx.compose.ui.text.style.TextDecoration.Underline else null))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(colors.grouped).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { formatBar = !formatBar }
                    .semantics { contentDescription = tr("Formatieren") }, contentAlignment = Alignment.Center) {
                    BasicText("Aa", style = style(17f, 600, colors.blue))
                }
                listOf(Triple(Glyph.Photo, tr("Foto anhängen")) {
                    photos.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }, Triple(Glyph.Paperclip, tr("Datei anhängen")) { files.launch(arrayOf("*/*")) }).forEach { (glyph, label, action) ->
                    Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = action).semantics { contentDescription = label },
                        contentAlignment = Alignment.Center) { GlyphIcon(glyph, colors.blue, 22.dp) }
                }
            }
        }
        li.material.LiErscheinen(laterSheet) { TimeSheet(tr("Später senden"), note = tr("Das Gerät muss zu dieser Zeit eingeschaltet sein – LiMail nutzt keinen fremden Server dafür."),
            onPick = { model.sendLater(it) }) { laterSheet = false } }
        li.material.LiErscheinen(askDiscard) { DiscardDialog(onDiscard = { askDiscard = false; model.discardDraft() }, onSave = { askDiscard = false; model.keepDraft() },
            onKeep = { askDiscard = false }) }
        // The address once when it is the label too (Michelle 24.10.: „a@b – a@b“).
        li.material.LiErscheinen(choosingFrom) { ActionSheet(accounts.map { a -> (if (a.label == a.email) a.email else "${a.label} – ${a.email}") to { model.setDraftAccount(a.id) } },
            message = tr("Von")) { choosingFrom = false } }
    }
}

/** An address field with Apple's suggestions underneath while typing (from mails on the phone – card 91a6adad). */
@Composable
private fun AddressRow(label: String, value: String, field: Modifier = Modifier, suggest: (String) -> List<io.github.veritasx1.limail.data.MailStore.Person> = { emptyList() },
                       outside: (String) -> Boolean = { false }, onChange: (String) -> Unit) {
    val colors = palette()
    var focused by remember { mutableStateOf(false) }
    InputRow(label, value, KeyboardType.Email, KeyboardCapitalization.None, field.onFocusChanged { focused = it.isFocused }, outside, onChange)
    // The part being typed: after the last comma.
    val typed = value.substringAfterLast(',').trim()
    val people = remember(typed, focused) { if (focused && typed.length >= 1 && !typed.contains('>')) suggest(typed) else emptyList() }
    people.forEach { p ->
        Column(Modifier.fillMaxWidth().clickable {
            val done = value.substringBeforeLast(',', "").let { if (it.isBlank()) "" else "$it, " }
            onChange(done + (if (p.name.isNotBlank()) "${p.name} <${p.address}>" else p.address) + ", ")
        }.padding(horizontal = 16.dp, vertical = 8.dp)) {
            BasicText(p.name.ifBlank { p.address }, style = style(17f, 600, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.name.isNotBlank()) BasicText(p.address, style = style(15f, 400, colors.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun InputRow(label: String, value: String, type: KeyboardType, capitalization: KeyboardCapitalization,
                     field: Modifier = Modifier, outside: (String) -> Boolean = { false }, onChange: (String) -> Unit) {
    val colors = palette()
    Box(Modifier.fillMaxWidth().padding(start = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, style = style(17f, 400, colors.secondary))
            Spacer(Modifier.width(6.dp))
            BasicTextField(value, onChange, singleLine = true, textStyle = style(17f, 400, colors.label), cursorBrush = SolidColor(colors.blue),
                keyboardOptions = KeyboardOptions(keyboardType = type, capitalization = capitalization, autoCorrectEnabled = type == KeyboardType.Text),
                // iOS „Adressen markieren“ (card 2aa72fd5): every address outside one's own domains in red.
                visualTransformation = { text ->
                    val marked = androidx.compose.ui.text.buildAnnotatedString {
                        append(text.text)
                        var pos = 0
                        for (part in text.text.split(',', ';')) {
                            if (outside(part)) addStyle(androidx.compose.ui.text.SpanStyle(color = colors.red), pos, pos + part.length)
                            pos += part.length + 1
                        }
                    }
                    androidx.compose.ui.text.input.TransformedText(marked, androidx.compose.ui.text.input.OffsetMapping.Identity)
                },
                modifier = Modifier.weight(1f).then(field).semantics { contentDescription = label.trimEnd(':') })
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(colors.separator))
    }
}

@Composable
private fun StaticRow(label: String, value: String, modifier: Modifier = Modifier) {
    val colors = palette()
    Box(modifier.fillMaxWidth().padding(start = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, style = style(17f, 400, colors.secondary))
            Spacer(Modifier.width(6.dp))
            BasicText(value, style = style(17f, 400, colors.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(colors.separator))
    }
}

/** Apple asks before a written mail is thrown away (saving drafts follows with card b78b1a60's draft part). */
@Composable
private fun DiscardDialog(onDiscard: () -> Unit, onSave: () -> Unit, onKeep: () -> Unit) = Elevated {
    val colors = palette()
    // Apple's three choices when cancelling a mail: Entwurf löschen (red), Entwurf sichern – and Abbrechen to go on writing.
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).imePadding().windowInsetsPadding(WindowInsets.navigationBars),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().padding(10.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell)) {
                Box(Modifier.fillMaxWidth().height(56.dp).clickable(role = Role.Button, onClick = onDiscard), contentAlignment = Alignment.Center) {
                    BasicText(tr("Entwurf löschen"), style = style(20f, 400, colors.red))
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                Box(Modifier.fillMaxWidth().height(56.dp).clickable(role = Role.Button, onClick = onSave), contentAlignment = Alignment.Center) {
                    BasicText(tr("Entwurf sichern"), style = style(20f, 400, colors.blue))
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(14.dp)).background(colors.cell)
                .clickable(role = Role.Button, onClick = onKeep), contentAlignment = Alignment.Center) {
                BasicText(tr("Weiter bearbeiten"), style = style(20f, 600, colors.blue))
            }
        }
    }
}

/** Name, type and bytes of a picked photo or file. */
private fun readUri(context: android.content.Context, uri: android.net.Uri): Triple<String, String, ByteArray>? = runCatching {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment ?: "Anhang"
    val type = resolver.getType(uri) ?: "application/octet-stream"
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    Triple(name, type, bytes)
}.getOrNull()


/** One „>“ more or less at the start of every line the selection touches (card 1ac0db38) – twin of compose.py's quote_level. */
fun quoteLevel(rich: com.mohamedrejeb.richeditor.model.RichTextState, step: Int) {
    val text = rich.annotatedString.text
    val selection = rich.selection
    // The editor keeps paragraphs apart by their paragraph styles (its text joins them with a space, not a line break).
    val paragraphs = rich.annotatedString.paragraphStyles.map { it.start to it.end }.ifEmpty { listOf(0 to text.length) }
    val starts = paragraphs.filter { (start, end) -> end >= selection.min && start <= selection.max }.map { it.first }.distinct().sorted()
    for (start in starts.reversed()) {
        val first = text.getOrNull(start)
        if (step > 0) rich.addTextAtIndex(start, if (first == '>') ">" else "> ")
        else if (first == '>') rich.removeTextRange(androidx.compose.ui.text.TextRange(start, start + if (text.getOrNull(start + 1) == ' ') 2 else 1))
    }
}


/** (depth, length of the „> > “ markers) of the paragraph [start, end). */
fun quoteDepth(text: String, start: Int, end: Int): Pair<Int, Int> {
    val marker = Regex("^((?:>\\s?)+)").find(text.substring(start.coerceAtMost(text.length), end.coerceIn(start, text.length)))?.value.orEmpty()
    return marker.count { it == '>' } to marker.length
}

private val HIDDEN = androidx.compose.ui.text.SpanStyle(color = Color.Transparent, fontSize = androidx.compose.ui.unit.TextUnit(1f, androidx.compose.ui.unit.TextUnitType.Sp))

/** Room per quote level, like the reading view: a 2 dp bar and 10 dp space. */
val QUOTE_STEP = 12.dp

/**
 * Colors quoted paragraphs, hides their markers, indents them behind their bars ([indent] per level), and takes all of
 * it away again when a paragraph is no quote (any more).
 */
fun styleQuotes(rich: com.mohamedrejeb.richeditor.model.RichTextState, text: String, paragraphs: List<Pair<Int, Int>>, blue: Color,
                indent: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified) {
    val quoteStyle = androidx.compose.ui.text.SpanStyle(color = blue)
    for ((start, end) in paragraphs) {
        if (end <= start || end > text.length) continue
        val (depth, markers) = quoteDepth(text, start, end)
        val all = androidx.compose.ui.text.TextRange(start, end)
        if (indent != androidx.compose.ui.unit.TextUnit.Unspecified) indentParagraph(rich, start, indent * depth.coerceAtMost(3))
        if (depth == 0) {
            if (rich.getSpanStyle(all).color == blue) rich.removeSpanStyle(quoteStyle, all)
            rich.removeSpanStyle(HIDDEN, all)
            continue
        }
        rich.addSpanStyle(HIDDEN, androidx.compose.ui.text.TextRange(start, start + markers))
        if (start + markers < end) rich.addSpanStyle(quoteStyle, androidx.compose.ui.text.TextRange(start + markers, end))
    }
}

/** The editor sets paragraph styles only through the selection: put it into the paragraph for a moment, then back. */
private fun indentParagraph(rich: com.mohamedrejeb.richeditor.model.RichTextState, start: Int, width: androidx.compose.ui.unit.TextUnit) {
    val wanted = androidx.compose.ui.text.style.TextIndent(width, width)
    if (rich.getParagraphStyle(androidx.compose.ui.text.TextRange(start)).textIndent == wanted) return
    if (width.value == 0f && rich.getParagraphStyle(androidx.compose.ui.text.TextRange(start)).textIndent == null) return
    val selection = rich.selection
    rich.selection = androidx.compose.ui.text.TextRange(start)
    rich.addParagraphStyle(androidx.compose.ui.text.ParagraphStyle(textIndent = wanted))
    rich.selection = selection
}

/**
 * A formatted reply's quote as real <blockquote type="cite"> like Apple Mail, not „&gt;“ text (card 10679108, twin of
 * Ubuntu's buffer_to_html): every top-level block starting with „>“ markers goes into one blockquote per level.
 */
/** Bullets and numbers share one marker edge and one text edge, like Apple Mail and Ubuntu (Michelle 08.10., card 064892c6):
 *  the editor puts „•“ further in than „1.“ – its indent goes down by that much, one space more after the bullet makes up
 *  for „1.“ being wider than „•“. */
fun listEdges(rich: com.mohamedrejeb.richeditor.model.RichTextState) {
    rich.config.unorderedListIndent = BULLET_INDENT
    rich.config.unorderedListStyleType = com.mohamedrejeb.richeditor.paragraph.type.UnorderedListStyleType.from("• ")
}

const val BULLET_INDENT = 19
private val WIDE_BULLET = Regex("(?m)^(\\s*)•  ")

fun quotesToBlockquotes(html: String): String {
    val doc = org.jsoup.Jsoup.parseBodyFragment(html)
    val blocks = doc.body().children().toList()
    // re-serialized in any case: the editor writes HTML5 entities like „&comma;“ that many mail apps show as text (card c422ee85)
    if (blocks.none { quoteMarker(it) != null }) return doc.body().html()
    val out = org.jsoup.nodes.Element("div")
    val stack = mutableListOf(out)
    for (block in blocks) {
        val marker = quoteMarker(block)
        val level = marker?.second?.count { it == '>' } ?: 0
        while (stack.size - 1 > level) stack.removeAt(stack.size - 1)
        while (stack.size - 1 < level) stack += stack.last().appendElement("blockquote").attr("type", "cite")
        marker?.let { (node, text) -> node.text(node.wholeText.removePrefix(text)) }
        if (marker != null) cleanQuoteLook(block)
        stack.last().appendChild(block)   // moves it out of the parsed body
    }
    return out.html()
}

/**
 * Takes away what only the editor's quote look needs (card d5312637): the hidden 1 px marker spans (a spam sign in
 * other mail programs), the fixed blue and the indent – the blockquote does that now, the reader's program draws it.
 */
private fun cleanQuoteLook(block: org.jsoup.nodes.Element) {
    for (element in listOf(block) + block.select("[style]")) {
        val kept = element.attr("style").split(';').map { it.trim() }.filter { it.isNotEmpty() }.filterNot {
            val name = it.substringBefore(':').trim().lowercase()
            name == "text-indent" || name == "font-size" && it.contains("1.0px") || name == "color"
        }
        if (kept.isEmpty()) element.removeAttr("style") else element.attr("style", kept.joinToString(";"))
    }
    for (span in block.select("span").reversed()) {
        if (span.attributesSize() == 0) { if (span.childNodeSize() == 0) span.remove() else span.unwrap() }
    }
}

/** The block's first text and its „> > “ markers, or null when it is no quote. */
private fun quoteMarker(block: org.jsoup.nodes.Element): Pair<org.jsoup.nodes.TextNode, String>? {
    val first = generateSequence(block as org.jsoup.nodes.Node) { it.childNodes().firstOrNull() }.filterIsInstance<org.jsoup.nodes.TextNode>().firstOrNull()
        ?: return null
    val marker = Regex("^(?:> ?)+").find(first.wholeText)?.value ?: return null
    return first to marker
}
