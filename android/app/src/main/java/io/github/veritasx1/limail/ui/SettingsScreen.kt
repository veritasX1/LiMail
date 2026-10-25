package io.github.veritasx1.limail.ui

import li.material.spec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.data.Account
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn

/**
 * Einstellungen like iOS (card 1d817f45): a grouped list – accounts, the message list, messages, sending. Only what
 * LiMail can do today; more joins as the features come. "Tante Erna zuerst": few switches, sensible defaults.
 */
@Composable
fun SettingsScreen(model: AppModel) {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var choose by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Account?>(null) }
    var describing by remember { mutableStateOf<Account?>(null) }
    var behaviour by remember { mutableStateOf<Account?>(null) }
    var blockedPage by remember { mutableStateOf<String?>(null) }
    var ruleEdit by remember { mutableStateOf<Pair<io.github.veritasx1.limail.data.Rule?, Boolean>?>(null) }
    var help by remember { mutableStateOf(false) }
    var licenses by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Postfächer"), { model.settingsOpen.value = false })
            LargeTitle(tr("Einstellungen"))
            val accounts = model.accounts()
            Section(tr("Accounts")) {
                accounts.forEach { account ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { removing = account }.padding(start = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            BasicText(account.label, style = style(17f, 400, colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            BasicText(if (account.enabled) account.email else tr("{email} – aus", "email" to account.email),
                                style = style(15f, 400, colors.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        GlyphIcon(Glyph.Chevron, colors.tertiary, 16.dp, Modifier.padding(end = 14.dp))
                    }
                    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
                ListRow(tr("Account hinzufügen"), divider = false) { model.settingsOpen.value = false; model.setupOpen.value = true }
            }
            Section(tr("Neue Daten laden"), footer = tr("Das Gerät schaut selbst nach neuen E-Mails – ohne Umweg über fremde Server. Push: sofort, mit einer stillen Daueranzeige. Seltener schont den Akku.")) {
                ListRow(tr("Abrufen"), value = fetchLabel(model.fetchMinutes), divider = false) { choose = "abruf" }
            }
            Section(tr("Mitteilungen"), footer = tr("Auf dem Sperrbildschirm steht nur „Neue E-Mail“, ohne Absender und Betreff.")) {
                SwitchRow(tr("Mitteilungen erlauben"), model.notificationsOn, divider = model.notificationsOn) { model.notificationsOn = it }
                if (model.notificationsOn) SwitchRow(tr("Nur von VIPs"), model.notificationsVipOnly) { model.notificationsVipOnly = it }
            }
            Section(tr("Nachrichtenliste")) {
                val n = model.previewLines
                ListRow(tr("Vorschau"), value = if (n == 0) tr("Keine") else trn("{n} Zeile", "{n} Zeilen", n)) { choose = "vorschau" }
                SwitchRow(tr("Kennzeichnung An/Kopie"), model.markToCc, divider = true) { model.markToCc = it }
                ListRow(tr("Nach links streichen"), value = if (model.swipeLeft == AppModel.SwipeLeft.ARCHIVE) tr("Archivieren") else tr("Papierkorb")) { choose = "links" }
                ListRow(tr("Nach rechts streichen"), value = if (model.swipeRight == AppModel.SwipeRight.FLAG) tr("Markieren") else tr("Gelesen/Ungelesen")) { choose = "rechts" }
                SwitchRow(tr("Kontaktfotos"), model.contactPhotos) { model.contactPhotos = it }
            }
            Section(tr("Konversationen"), footer = tr("Antworten erscheinen zusammen mit der ursprünglichen E-Mail als eine Zeile.")) {
                SwitchRow(tr("Nach Konversation ordnen"), model.byConversation, divider = true) { model.byConversation = it }
                SwitchRow(tr("Gelesene E-Mails reduzieren"), model.collapseRead, divider = true) { model.collapseRead = it }
                SwitchRow(tr("Neueste E-Mail oben"), model.newestOnTop, divider = true) { model.newestOnTop = it }
                // iOS 27 (Michelle/Olaf 25.10.): both rows sit here, under Konversationen.
                ListRow(tr("„Blockierter Absender“-Optionen"), value = if (model.blockedToTrash) tr("In den Papierkorb bewegen") else tr("Im Eingang lassen")) {
                    blockedPage = "optionen" }
                ListRow(tr("Blockiert"), value = model.blockedSenders().size.takeIf { it > 0 }?.toString(), divider = false) { blockedPage = "liste" }
            }
            Section(tr("Nachrichten")) {
                SwitchRow(tr("Vor dem Löschen fragen"), model.askBeforeDeleting, divider = true) { model.askBeforeDeleting = it }
                SwitchRow(tr("Ton beim Senden"), model.sendSoundOn) { model.sendSoundOn = it }
            }
            // Datenschutz like iOS (card 49e45530): on from the start, the user decides.
            Section(tr("Datenschutz"), footer = tr("Bilder aus dem Internet lädt LiMail erst auf deinen Wunsch – so erfährt kein Absender, ob und wann du seine E-Mail öffnest. Zählpixel werden immer entfernt, unverschlüsselte Bilder nie geladen.")) {
                SwitchRow(tr("Entfernte Inhalte blockieren"), model.blockRemote) { model.blockRemote = it }
            }
            val rules = model.rules()
            Section(tr("Regeln"), footer = tr("Wenn eine neue E-Mail passt, wird sie bewegt, markiert, als gelesen markiert oder weitergeleitet – auf dem Gerät, beim Abrufen.")) {
                rules.forEach { r -> ListRow(r.name, value = if (r.on) null else tr("Aus")) { ruleEdit = r to true } }
                ListRow(tr("Regel hinzufügen"), chevron = false, divider = false) { ruleEdit = null to true }
            }
            Section(tr("Schlau ohne KI"), footer = tr("Wichtig: ungelesene E-Mails von VIPs, mit Fristen oder Terminen oder mit einer Frage an dich stehen oben. Nachfassen: deine Frage ohne Antwort kommt nach drei Tagen wieder nach oben. Feste Regeln, nur auf dem Gerät.")) {
                SwitchRow(tr("Wichtige oben"), model.priorityOn, divider = true) { model.priorityOn = it }
                SwitchRow(tr("Nachfassvorschläge"), model.followUpOn) { model.followUpOn = it }
            }
            // „Verfassen“ like iOS (card 2aa72fd5).
            Section(tr("Verfassen")) {
                SwitchRow(tr("Zitatebene erhöhen"), model.quoteLevel, divider = true) { model.quoteLevel = it }
                SwitchRow(tr("Immer Blindkopie an mich"), model.alwaysBccMe, divider = true) { model.alwaysBccMe = it }
                // iOS „Adressen markieren“: own domains – every other recipient shows red while writing.
                var domains by remember { mutableStateOf(model.markDomains) }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    BasicText(tr("Adressen markieren"), style = style(17f, 400, colors.label))
                    Box(Modifier.padding(top = 4.dp)) {
                        if (domains.isEmpty()) BasicText(tr("Eigene Domains, z. B. firma.de"), style = style(15f, 400, colors.tertiary))
                        androidx.compose.foundation.text.BasicTextField(domains, { domains = it; model.markDomains = it }, singleLine = true,
                            textStyle = style(15f, 400, colors.secondary), cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.blue),
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Adressen markieren") })
                    }
                }
            }
            Section(tr("Signatur"), footer = tr("Steht unter jeder neuen E-Mail und über dem Zitat in Antworten. Leer = keine Signatur.")) {
                accounts.forEachIndexed { i, account ->
                    var text by remember(account.id) { mutableStateOf(model.signature(account.id)) }
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) {
                        // Like Apple (card 152271eb): each account's own field, named, three lines high – never a blank white bar.
                        BasicText(account.email, style = style(13f, 400, colors.secondary), modifier = Modifier.padding(bottom = 4.dp))
                        Box {
                            if (text.isEmpty()) BasicText(tr("Keine Signatur"), style = style(17f, 400, colors.tertiary))
                            androidx.compose.foundation.text.BasicTextField(text, { text = it; model.setSignature(account.id, it) },
                                textStyle = style(17f, 400, colors.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.blue), minLines = 3,
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Signatur für {account}", "account" to account.email) })
                        }
                    }
                    if (i < accounts.lastIndex) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
                }
            }
            SecuritySection(model)
            Section(tr("Profi-Funktionen"), footer = tr("Zeigt im Menü einer E-Mail ihren vollständigen Quelltext mit allen Kopfzeilen – wie „Rohquelle“ am Mac. Ab Werk aus.")) {
                SwitchRow(tr("Quelltext zeigen"), model.showSource) { model.showSource = it }
            }
            Section(tr("Senden"), footer = tr("So lange kannst du eine gesendete E-Mail noch zurückholen. Sie wartet so lange auf dem Gerät.")) {
                val s = model.undoSeconds
                ListRow(tr("Senden widerrufen"), value = if (s == 0) tr("Aus") else tr("{n} Sekunden", "n" to s), divider = false) { choose = "widerrufen" }
            }
            // Hilfe on its own at the end, apart from the settings groups (card 152271eb).
            Section(null, Modifier.padding(top = 24.dp)) {
                ListRow(tr("Hilfe")) { help = true }
                ListRow(tr("Lizenzen")) { licenses = true }
                ListRow(tr("Rundgang erneut zeigen"), divider = false) { model.settingsOpen.value = false; model.tourAgain.value = true }
            }
        }
        li.material.LiErscheinen(choose) { choice -> when (choice) {
            "vorschau" -> ActionSheet((0..5).map { n ->
                (if (n == 0) tr("Keine") else trn("{n} Zeile", "{n} Zeilen", n)) to { model.previewLines = n }
            }) { choose = null }
            "links" -> ActionSheet(listOf(tr("Papierkorb") to { model.swipeLeft = AppModel.SwipeLeft.TRASH },
                tr("Archivieren") to { model.swipeLeft = AppModel.SwipeLeft.ARCHIVE })) { choose = null }
            "rechts" -> ActionSheet(listOf(tr("Gelesen/Ungelesen") to { model.swipeRight = AppModel.SwipeRight.SEEN },
                tr("Markieren") to { model.swipeRight = AppModel.SwipeRight.FLAG })) { choose = null }
            "abruf" -> ActionSheet(listOf(-1, 15, 60, 0).map { m -> fetchLabel(m) to { model.fetchMinutes = m } }) { choose = null }
            "widerrufen" -> ActionSheet(listOf(0, 10, 20, 30).map { s ->
                (if (s == 0) tr("Aus") else tr("{n} Sekunden", "n" to s)) to { model.undoSeconds = s }
            }) { choose = null }
        } }
        li.material.LiErscheinen(ruleEdit) { (r, _) -> RuleEditor(model, r, smart = false) { ruleEdit = null } }
        li.material.LiErscheinen(help) { HelpScreen { help = false } }
        li.material.LiErscheinen(licenses) { LicensesScreen { licenses = false } }
        li.material.LiErscheinen(blockedPage) { page ->
            if (page == "optionen") BlockedOptionsScreen(model) { blockedPage = null } else BlockedListScreen(model) { blockedPage = null } }
        li.material.LiErscheinen(behaviour) { account -> MailboxBehaviourScreen(model, account) { behaviour = null } }
        li.material.LiErscheinen(removing) { account ->
            // Like iOS: a mail account can be switched off for a while (kept, not fetched, not shown) or removed (card 12148c83).
            ActionSheet(listOf(
                // Apple's „Beschreibung“ (card 52d5c104): how the account is called in the mailboxes – not the sender's name.
                tr("Beschreibung ändern …") to { describing = account },
                // iOS: Account › Erweitert › Postfach-Verhalten (card f9219d89) – „Gelöschte E-Mails bewegen nach“ lives there now.
                tr("Postfach-Verhalten …") to { behaviour = account },
                (if (account.enabled) tr("Account vorübergehend ausschalten") else tr("Account wieder einschalten")) to { model.setAccountEnabled(account, !account.enabled) },
                tr("„{name}“ von diesem Gerät entfernen", "name" to account.email) to { model.removeAccount(account) },
            ), message = account.email, destructive = setOf(tr("„{name}“ von diesem Gerät entfernen", "name" to account.email))) { removing = null }
        }
        li.material.LiErscheinen(describing, li.material.LiAuftrittArt.DIALOG) { account ->
            MailboxSheet(tr("Beschreibung"), account.description.orEmpty(), onSave = { model.setAccountDescription(account, it); describing = null },
                placeholder = account.copy(description = null).label, label = tr("Beschreibung des Accounts")) { describing = null }
        }
    }
}

private fun fetchLabel(minutes: Int) = when (minutes) {
    -1 -> tr("Push")
    0 -> tr("Manuell")
    60 -> tr("Stündlich")
    else -> tr("Alle {n} Minuten", "n" to minutes)
}

/** A row with an iOS switch (green when on). */
@Composable
fun SwitchRow(title: String, on: Boolean, divider: Boolean = false, onChange: (Boolean) -> Unit) {
    val colors = palette()
    // The thumb glides and the colour blends (card f97a1bd3) – LiMaterial's springs, not Compose's defaults.
    val knob by animateFloatAsState(if (on) 1f else 0f, li.material.LiBewegung.LINSE_EINRASTEN.spec(0.001f), label = "switch")
    val track by androidx.compose.animation.animateColorAsState(if (on) colors.green else colors.fill, li.material.LiBewegung.GLATT.spec(), label = "track")
    Box {
        // toggleable: click, role and state on one node – TalkBack hears „…, Ein, Schalter“ (card 7dd47acb).
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .semantics { stateDescription = if (on) tr("Ein") else tr("Aus") }
            .padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, style = style(17f, 400, colors.label), modifier = Modifier.weight(1f))
            Box(Modifier.width(51.dp).height(31.dp).clip(CircleShape).background(track)) {
                Box(Modifier.padding(2.dp).offset(x = (20 * knob).dp).size(27.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White))
            }
        }
        if (divider) Box(Modifier.align(Alignment.BottomStart).padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
    }
    Spacer(Modifier.height(0.dp))
}
