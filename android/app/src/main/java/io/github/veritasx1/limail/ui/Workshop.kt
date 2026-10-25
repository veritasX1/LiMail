package io.github.veritasx1.limail.ui

import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn
import io.github.veritasx1.limail.mail.Newsletter

/**
 * Newsletter-Werkstatt (card d716bc38) on the phone – twin of the Ubuntu app's werkstatt window: the overview (newsletters
 * and recipient lists), one newsletter (Briefpapier, blocks, preview, send) and one list (people, paste, take from mails).
 */

private fun colorOf(hex: String) = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color.Gray)

private fun blockName(art: String) = when (art) {
    "ueberschrift" -> tr("Überschrift"); "text" -> tr("Text"); "bild" -> tr("Bild"); "knopf" -> tr("Knopf"); else -> tr("Trenner")
}

@Composable
private fun Swatches(t: Newsletter.Template, size: Int = 14) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf("kopf_hg", "akzent", "seite").forEach { key ->
            Box(Modifier.size(size.dp).clip(RoundedCornerShape(4.dp)).background(colorOf(t.colors[key] ?: "#888888")))
        }
    }
}

@Composable
fun WorkshopScreen(model: AppModel) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var picking by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars).padding(bottom = 40.dp)) {
            NavBar(model.backTitle(), model::back)
            LargeTitle(tr("Newsletter"))
            BasicText(tr("Briefpapier von familiär bis Kanzlei, Empfängerlisten zum Bearbeiten, Versand einzeln oder als Blindkopie – nie mit Zählpixeln."),
                style = style(15f, 400, colors.secondary), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            val docs = model.newsletters()
            Section(tr("Newsletter")) {
                docs.forEach { d ->
                    ListRow(d.titel.ifBlank { tr("Ohne Titel") }, Glyph.Envelope, value = Newsletter.template(d.vorlage)?.name?.let { tr(it) }) { model.open(Screen.NewsletterEdit(d.id)) }
                }
                ListRow(tr("Neuer Newsletter …"), chevron = false, divider = false) { picking = true }
            }
            val groups = model.groups()
            Section(tr("Empfängerlisten"), footer = tr("Wer auf den Abmeldelink antwortet, wird in der Liste automatisch als abgemeldet markiert.")) {
                groups.forEach { g -> ListRow(g.name.ifBlank { tr("Ohne Namen") }, value = trn("{n} Person", "{n} Personen", g.active.size)) { model.open(Screen.GroupEdit(g.id)) } }
                ListRow(tr("Neue Empfängerliste"), chevron = false, divider = false) {
                    val g = Newsletter.Group.new(tr("Neue Liste")); model.saveGroup(g); model.open(Screen.GroupEdit(g.id))
                }
            }
        }
        li.material.LiErscheinen(picking) { TemplatePicker(current = null, onPick = { id -> picking = false; model.open(Screen.NewsletterEdit(model.newNewsletter(id).id)) }) { picking = false } }
    }
}

/** The ten kinds of Briefpapier as cards with their colours. */
@Composable
fun TemplatePicker(current: String?, onPick: (String) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x33000000))) {
        Column(Modifier.liBlattFlaeche().fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).padding(top = 10.dp)
            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(colors.grouped)) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onClose).padding(vertical = 10.dp))
                BasicText(tr("Briefpapier"), style = style(17f, 600, colors.label))
            }
            Column(Modifier.verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
                Newsletter.templates.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { t ->
                            val on = t.id == current
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(colors.cell)
                                .clickable(role = Role.Button) { onPick(t.id) }.padding(12.dp).semantics { contentDescription = tr(t.name) + ". " + tr(t.description) }) {
                                // A tiny letterhead: page colour, card, head band in the template's colours.
                                Box(Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(8.dp)).background(colorOf(t.colors["seite"] ?: "#eee")).padding(8.dp)) {
                                    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(minOf(t.radius, 10).dp)).background(colorOf(t.colors["karte"] ?: "#fff"))) {
                                        Box(Modifier.fillMaxWidth().height(22.dp).background(colorOf(t.colors["kopf_hg"] ?: "#ddd")))
                                        Box(Modifier.padding(6.dp).width(44.dp).height(6.dp).clip(CircleShape).background(colorOf(t.colors["text"] ?: "#333").copy(alpha = 0.35f)))
                                        Box(Modifier.padding(start = 6.dp).width(30.dp).height(8.dp).clip(RoundedCornerShape(3.dp)).background(colorOf(t.colors["akzent"] ?: "#07f")))
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                BasicText(tr(t.name) + if (on) " ✓" else "", style = style(15f, 600, colors.label))
                                BasicText(tr(t.description), style = style(12f, 400, colors.secondary), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TextBox(value: String, placeholder: String, multiline: Boolean = false, onChange: (String) -> Unit) {
    val colors = palette()
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.grouped).padding(10.dp)) {
        if (value.isEmpty()) BasicText(placeholder, style = style(16f, 400, colors.tertiary))
        BasicTextField(value, onChange, singleLine = !multiline, textStyle = style(16f, 400, colors.label), cursorBrush = SolidColor(colors.blue),
            modifier = Modifier.fillMaxWidth().heightIn(min = if (multiline) 72.dp else 0.dp).semantics { contentDescription = placeholder })
    }
}

@Composable
fun NewsletterEditScreen(model: AppModel, id: String) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var doc by remember(id) { mutableStateOf(model.newsletter(id)) }
    val current = doc ?: run { model.back(); return }
    var picking by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var imageFor by remember { mutableStateOf(-1) }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun update(d: Newsletter.Doc) { doc = d; model.saveNewsletter(d) }
    fun updateBlock(i: Int, b: Newsletter.Block) = update(current.copy(bausteine = current.bausteine.toMutableList().also { it[i] = b }))
    val pickImage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        val i = imageFor; imageFor = -1
        val bytes = uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() } ?: return@rememberLauncherForActivityResult
        val block = current.bausteine.getOrNull(i) ?: return@rememberLauncherForActivityResult
        if (block.bild.isNotEmpty()) model.store.removeAttachment(block.bild)
        updateBlock(i, block.copy(bild = model.addNewsletterImage(bytes)))
    }
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars).imePadding().padding(bottom = 110.dp)) {
            NavBar(model.backTitle(), model::back, trailing = tr("Entfernen")) { deleting = true }
            LargeTitle(current.titel.ifBlank { tr("Ohne Titel") })
            Section(null) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextBox(current.titel, tr("Titel")) { update(current.copy(titel = it)) }
                    TextBox(current.unterzeile, tr("Unterzeile")) { update(current.copy(unterzeile = it)) }
                    TextBox(current.betreff, tr("Betreff")) { update(current.copy(betreff = it)) }
                }
            }
            val t = Newsletter.template(current.vorlage)
            Section(tr("Briefpapier")) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { picking = true }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    t?.let { Swatches(it) }
                    Spacer(Modifier.width(10.dp))
                    BasicText(t?.name?.let { tr(it) }.orEmpty(), style = style(17f, 400, colors.label), modifier = Modifier.weight(1f))
                    GlyphIcon(Glyph.Chevron, colors.tertiary, 16.dp)
                }
            }
            Section(tr("Bausteine"), footer = tr("{vorname} wird beim Einzelversand durch den Vornamen ersetzt – beim gemeinsamen Versand durch die Anrede der Liste (zum Beispiel „zusammen“).")) {
                current.bausteine.forEachIndexed { i, b ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BasicText(blockName(b.art), style = style(13f, 600, colors.secondary), modifier = Modifier.weight(1f))
                            for ((label, step) in listOf("↑" to -1, "↓" to 1)) BasicText(label, style = style(18f, 500, colors.blue),
                                modifier = Modifier.clip(CircleShape).clickable(onClickLabel = if (step < 0) tr("Nach oben") else tr("Nach unten")) {
                                    val j = i + step
                                    if (j in current.bausteine.indices) update(current.copy(bausteine = current.bausteine.toMutableList().also { l -> l[i] = l[j].also { l[j] = l[i] } }))
                                }.padding(horizontal = 10.dp, vertical = 4.dp))
                            BasicText("✕", style = style(16f, 500, colors.red), modifier = Modifier.clip(CircleShape).clickable(onClickLabel = tr("Entfernen")) {
                                if (b.bild.isNotEmpty()) model.store.removeAttachment(b.bild)
                                update(current.copy(bausteine = current.bausteine.filterIndexed { k, _ -> k != i }))
                            }.padding(horizontal = 10.dp, vertical = 4.dp))
                        }
                        Spacer(Modifier.height(4.dp))
                        when (b.art) {
                            "ueberschrift" -> TextBox(b.text, tr("Überschrift")) { updateBlock(i, b.copy(text = it)) }
                            "text" -> TextBox(b.text, tr("Text"), multiline = true) { updateBlock(i, b.copy(text = it)) }
                            "bild" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                BasicText(if (b.bild.isEmpty()) tr("Bild wählen …") else tr("Anderes Bild …"), style = style(16f, 500, colors.blue),
                                    modifier = Modifier.clickable {
                                        imageFor = i
                                        pickImage.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }.padding(vertical = 6.dp))
                                TextBox(b.text, tr("Bildunterschrift (wahlweise)")) { updateBlock(i, b.copy(text = it)) }
                                TextBox(b.alt, tr("Beschreibung für Menschen, die das Bild nicht sehen")) { updateBlock(i, b.copy(alt = it)) }
                            }
                            "knopf" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextBox(b.text, tr("Beschriftung")) { updateBlock(i, b.copy(text = it)) }
                                TextBox(b.link, "https://… " + tr("oder") + " mailto:…") { updateBlock(i, b.copy(link = it)) }
                            }
                            else -> BasicText(tr("Eine Linie oder Verzierung – je nach Briefpapier."), style = style(14f, 400, colors.secondary))
                        }
                    }
                    Box(Modifier.padding(start = 12.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
                ListRow(tr("Baustein hinzufügen"), chevron = false, divider = false) { adding = true }
            }
        }
        Toolbar(Modifier.align(Alignment.BottomCenter)) {
            ToolbarTextButton(tr("Vorschau")) { preview = true }
            ToolbarTextButton(tr("Senden …")) { sending = true }
        }
        li.material.LiErscheinen(picking) { TemplatePicker(current.vorlage, onPick = { picking = false; update(current.copy(vorlage = it)) }) { picking = false } }
        li.material.LiErscheinen(adding) { ActionSheet(listOf("ueberschrift", "text", "bild", "knopf", "trenner").map { art ->
            blockName(art) to { update(current.copy(bausteine = current.bausteine + Newsletter.Block(art, text = when (art) {
                "ueberschrift" -> tr("Überschrift"); "knopf" -> tr("Mehr erfahren"); else -> "" }))) }
        }) { adding = false } }
        if (preview) NewsletterPreview(model, current) { preview = false }
        li.material.LiErscheinen(sending) { SendNewsletterSheet(model, current, onDone = { result ->
            sending = false
            model.notice.value = if (result is Int) trn("{n} E-Mail liegt im Postausgang und geht gleich hinaus.", "{n} E-Mails liegen im Postausgang und gehen gleich hinaus.", result)
                else result.toString()
            if (result is Int) model.back()
        }) { sending = false } }
        li.material.LiErscheinen(deleting) { tr("„{name}“ löschen", "name" to current.titel.ifBlank { tr("Ohne Titel") }).let { label ->
            ActionSheet(listOf(label to { model.deleteNewsletter(current); model.back() }), destructive = setOf(label)) { deleting = false }
        } }
    }
}

/** The preview: the mail as people will see it, with "Erika" for {vorname}; light or dark surroundings. */
@Composable
fun NewsletterPreview(model: AppModel, doc: Newsletter.Doc, onClose: () -> Unit) = Elevated {
    val colors = palette()
    var dark by remember { mutableStateOf(false) }
    val account = model.accounts().firstOrNull { it.id == doc.konto } ?: model.defaultAccount()
    val group = model.group(doc.gruppe)
    val html = remember(doc, account?.id, group) {
        if (account == null) "" else {
            val images = model.newsletterImages(doc).mapValues { (_, v) -> "data:${v.first};base64," + java.util.Base64.getEncoder().encodeToString(v.second) }
            Newsletter.render(doc, model.newsletterContext(doc, group, account, if (doc.einzeln) "Erika" else "").copy(bilder = images)).first
        }
    }
    Box(Modifier.fillMaxSize().background(if (dark) Color.Black else colors.grouped)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(tr("Fertig"), style = style(17f, 600, colors.blue), modifier = Modifier.clickable(onClick = onClose).padding(vertical = 10.dp))
                Spacer(Modifier.weight(1f))
                listOf(false to tr("Hell"), true to tr("Dunkel")).forEach { (d, label) ->
                    BasicText(label, style = style(15f, if (dark == d) 600 else 400, if (dark == d) colors.label else colors.secondary),
                        modifier = Modifier.clip(CircleShape).background(if (dark == d) colors.cell else Color.Transparent).clickable { dark = d }.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
            MailWebView(html, loadRemote = false, onLink = {}, modifier = Modifier.fillMaxSize())
        }
    }
}

/** "Senden": to which list, one by one or all at once in Bcc – then into the Postausgang. */
@Composable
fun SendNewsletterSheet(model: AppModel, doc: Newsletter.Doc, onDone: (Any) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val groups = model.groups()
    val accounts = model.accounts().filter { it.enabled }
    var group by remember { mutableStateOf(groups.firstOrNull { it.id == doc.gruppe } ?: groups.firstOrNull()) }
    var account by remember { mutableStateOf(accounts.firstOrNull { it.id == doc.konto } ?: accounts.firstOrNull()) }
    var single by remember { mutableStateOf(doc.einzeln) }
    var choosing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(colors.cell).clickable(enabled = false) {}.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(tr("„{name}“ senden", "name" to doc.titel.ifBlank { tr("Ohne Titel") }), style = style(17f, 600, colors.label))
            if (groups.isEmpty()) BasicText(tr("Lege zuerst eine Empfängerliste an."), style = style(15f, 400, colors.red))
            else Row(Modifier.fillMaxWidth().clickable { choosing = true }.padding(vertical = 6.dp)) {
                BasicText(tr("An die Liste"), style = style(16f, 400, colors.label), modifier = Modifier.weight(1f))
                BasicText("${group?.name.orEmpty()} (${group?.active?.size ?: 0})", style = style(16f, 400, colors.blue))
            }
            listOf(true to tr("Einzeln – jede Person bekommt ihre eigene E-Mail mit ihrem Vornamen"), false to tr("Gemeinsam – eine E-Mail, alle in Blindkopie")).forEach { (v, label) ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { single = v }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(if (single == v) colors.blue else colors.fill), contentAlignment = Alignment.Center) {
                        if (single == v) Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                    }
                    Spacer(Modifier.width(10.dp))
                    BasicText(label, style = style(15f, 400, colors.label))
                }
            }
            BasicText(tr("Keine Zählpixel, keine gezählten Links. Unten in jeder E-Mail steht, wie man sich abmeldet."), style = style(13f, 400, colors.secondary))
            FilledButton(tr("Senden"), enabled = group != null && account != null) {
                val d = doc.copy(gruppe = group?.id.orEmpty(), konto = account?.id ?: 0, einzeln = single)
                model.saveNewsletter(d)
                model.sendNewsletterLater(d, group, account, onDone)
            }
        }
        li.material.LiErscheinen(choosing) { ActionSheet(groups.map { g -> "${g.name} (${g.active.size})" to { group = g } }) { choosing = false } }
    }
}

@Composable
fun GroupEditScreen(model: AppModel, id: String) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var group by remember(id) { mutableStateOf(model.group(id)) }
    val g = group ?: run { model.back(); return }
    var pasting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var memberSheet by remember { mutableStateOf<Newsletter.Member?>(null) }
    fun update(n: Newsletter.Group) { group = n; model.saveGroup(n) }
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars).imePadding().padding(bottom = 40.dp)) {
            NavBar(model.backTitle(), model::back, trailing = tr("Entfernen")) { deleting = true }
            LargeTitle(g.name.ifBlank { tr("Ohne Namen") })
            Section(null) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextBox(g.name, tr("Name der Liste")) { update(g.copy(name = it)) }
                    TextBox(g.anrede, tr("Anrede für alle (statt Vorname)")) { update(g.copy(anrede = it)) }
                }
            }
            Section(trn("{n} Person", "{n} Personen", g.active.size)) {
                g.mitglieder.forEach { m ->
                    ListRow(m.name.ifBlank { m.adresse }, value = if (m.abgemeldet) tr("abgemeldet") else if (m.name.isNotBlank()) m.adresse else null, chevron = false) { memberSheet = m }
                }
                ListRow(tr("Adressen einfügen …"), chevron = false) { pasting = true }
                ListRow(tr("Aus E-Mails übernehmen …"), chevron = false, divider = false) { picking = true }
            }
        }
        li.material.LiErscheinen(memberSheet) { m ->
            ActionSheet(listOfNotNull(
                if (m.abgemeldet) tr("Wieder aufnehmen") to { update(g.copy(mitglieder = g.mitglieder.map { if (it == m) it.copy(abgemeldet = false) else it })) } else null,
                tr("Aus der Liste entfernen") to { update(g.copy(mitglieder = g.mitglieder - m)) },
            )) { memberSheet = null }
        }
        li.material.LiErscheinen(pasting, li.material.LiAuftrittArt.DIALOG) { PasteSheet(onAdd = { text -> val (n, count) = g.withText(text); update(n); pasting = false
            model.notice.value = trn("{n} Person hinzugefügt.", "{n} Personen hinzugefügt.", count) }) { pasting = false } }
        li.material.LiErscheinen(picking) { PeopleSheet(model, g, onAdd = { chosen -> update(g.copy(mitglieder = g.mitglieder + chosen.map { Newsletter.Member(it.name, it.address) })); picking = false }) { picking = false } }
        li.material.LiErscheinen(deleting) { tr("„{name}“ löschen", "name" to g.name).let { label ->
            ActionSheet(listOf(label to { model.deleteGroup(g); model.back() }), destructive = setOf(label)) { deleting = false }
        } }
    }
}

@Composable
private fun PasteSheet(onAdd: (String) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    var text by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).clickable(onClick = onClose).imePadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.liDialogFlaeche().padding(24.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell).clickable(enabled = false) {}) {
            BasicText(tr("Adressen einfügen"), style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
            BasicText(tr("Eine Person pro Zeile oder durch Kommas getrennt – „Erika Beispiel <erika@beispiel.de>“ oder nur die Adresse."),
                style = style(13f, 400, colors.secondary).copy(textAlign = TextAlign.Center), modifier = Modifier.padding(16.dp, 6.dp))
            Box(Modifier.padding(16.dp)) { TextBox(text, "erika@beispiel.de", multiline = true) { text = it } }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClose), contentAlignment = Alignment.Center) { BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue)) }
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(colors.separator))
                Box(Modifier.weight(1f).fillMaxHeight().clickable { onAdd(text) }, contentAlignment = Alignment.Center) { BasicText(tr("Hinzufügen"), style = style(17f, 600, colors.blue)) }
            }
        }
    }
}

/** People LiMail knows from the mails on the phone – only from here, no access to the address book needed. */
@Composable
private fun PeopleSheet(model: AppModel, group: Newsletter.Group, onAdd: (List<io.github.veritasx1.limail.data.MailStore.Person>) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val inList = group.mitglieder.map { it.adresse.lowercase() }.toSet()
    val people = remember { model.store.people().filter { it.address.lowercase() !in inList } }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var filter by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x33000000))) {
        Column(Modifier.liBlattFlaeche().fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).padding(top = 10.dp)
            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(colors.grouped)) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onClose).padding(vertical = 10.dp))
                BasicText(tr("Aus E-Mails übernehmen"), style = style(17f, 600, colors.label))
                BasicText(tr("Übernehmen"), style = style(17f, 600, if (chosen.isEmpty()) colors.tertiary else colors.blue),
                    modifier = Modifier.align(Alignment.CenterEnd).clickable(enabled = chosen.isNotEmpty()) { onAdd(people.filter { it.address in chosen }) }.padding(vertical = 10.dp))
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { TextBox(filter, tr("Suchen")) { filter = it } }
            Column(Modifier.verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)) {
                Section(null) {
                    val shown = people.filter { filter.isBlank() || filter.lowercase() in (it.name + " " + it.address).lowercase() }
                    shown.forEachIndexed { i, p ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) {
                            chosen = if (p.address in chosen) chosen - p.address else chosen + p.address
                        }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                BasicText(p.name.ifBlank { p.address }, style = style(16f, 400, colors.label))
                                if (p.name.isNotBlank()) BasicText(p.address, style = style(13f, 400, colors.secondary))
                            }
                            if (p.address in chosen) GlyphIcon(Glyph.Check, colors.blue, 20.dp)
                        }
                        if (i < shown.lastIndex) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                    }
                    if (shown.isEmpty()) BasicText(tr("Keine weiteren Adressen in deinen E-Mails."), style = style(15f, 400, colors.secondary), modifier = Modifier.padding(16.dp))
                }
            }
        }
    }
}
