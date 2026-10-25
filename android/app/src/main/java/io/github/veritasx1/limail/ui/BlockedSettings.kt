package io.github.veritasx1.limail.ui

import li.material.liBlattFlaeche
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr

/**
 * „Blockierter Absender“-Optionen like iOS 27 (Michelle and Olaf at the iPhone, 25.10., card f9219d89): „Absender
 * markieren“, then the two actions with a check mark. Same settings as Ubuntu's Spam › Blockiert.
 */
@Composable
fun BlockedOptionsScreen(model: AppModel, onClose: () -> Unit) = Elevated {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Einstellungen"), onClose, title = tr("„Blockierter Absender“-Optionen"))
            Section(null) {
                SwitchRow(tr("Absender markieren"), model.blockedMarked) { model.blockedMarked = it }
            }
            Section(tr("Aktionen"), footer = tr("E-Mails von blockierten Absendern werden als blockiert markiert und können entweder im Posteingang verbleiben oder automatisch in den Papierkorb bewegt werden.")) {
                ListRow(tr("Im Eingang lassen"), chevron = false, checked = !model.blockedToTrash) { model.blockedToTrash = false }
                ListRow(tr("In den Papierkorb bewegen"), chevron = false, checked = model.blockedToTrash, divider = false) { model.blockedToTrash = true }
            }
        }
    }
}

/** „Blockiert“ like iOS 27: the blocked senders, „Blockierten Kontakt hinzufügen“, tap to unblock. */
@Composable
fun BlockedListScreen(model: AppModel, onClose: () -> Unit) = Elevated {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var adding by remember { mutableStateOf(false) }
    var unblocking by remember { mutableStateOf<String?>(null) }
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Einstellungen"), onClose)
            LargeTitle(tr("Blockiert"))
            val blocked = model.blockedSenders()
            Section(null, footer = tr("Von blockierten Absendern bekommst du keine Mitteilungen; ihre E-Mails werden markiert oder landen im Papierkorb.")) {
                blocked.forEach { address -> ListRow(address, chevron = false) { unblocking = address } }
                ListRow(tr("Blockierten Kontakt hinzufügen …"), chevron = false, divider = false) { adding = true }
            }
        }
        li.material.LiErscheinen(unblocking) { address ->
            ActionSheet(listOf(tr("Absender freigeben") to { model.unblock(address) }), message = address) { unblocking = null }
        }
        li.material.LiErscheinen(adding, li.material.LiAuftrittArt.DIALOG) {
            MailboxSheet(tr("Blockierten Kontakt hinzufügen"), "", onSave = { model.block(it); adding = false },
                placeholder = tr("E-Mail-Adresse"), label = tr("E-Mail-Adresse")) { adding = false }
        }
    }
}
