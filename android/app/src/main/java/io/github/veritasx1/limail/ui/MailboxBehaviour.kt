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
import io.github.veritasx1.limail.data.Account
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Mailbox

/** Never, a day, a week, a month – Apple's choices for „Entfernen“. */
private val DAYS = listOf(0, 1, 7, 30)

private fun daysLabel(days: Int) = when (days) {
    1 -> tr("Nach einem Tag")
    7 -> tr("Nach einer Woche")
    30 -> tr("Nach einem Monat")
    else -> tr("Nie")
}

/**
 * Postfachverhalten like iOS (Account › Erweitert, card f9219d89): which mailbox takes drafts, sent, junk, deleted and
 * archived mails, and when deleted mails and junk go for good. Same settings as Ubuntu's Accounts tab.
 */
@Composable
fun MailboxBehaviourScreen(model: AppModel, account: Account, onClose: () -> Unit) = Elevated {
    val colors = palette()
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    var choose by remember { mutableStateOf<Mailbox.Role?>(null) }
    var deadline by remember { mutableStateOf<Mailbox.Role?>(null) }
    val roles = listOf(Mailbox.Role.DRAFTS, Mailbox.Role.SENT, Mailbox.Role.JUNK, Mailbox.Role.TRASH, Mailbox.Role.ARCHIVE)
    // As the mailbox list names it (Michelle 0.2b: not the server's „Sent Items“, „Deleted Items“).
    fun shown(name: String) = model.store.mailboxes(account.id).firstOrNull { it.name == name }?.let { mailboxTitle(it) }
        ?: name.substringAfterLast('/').substringAfterLast('.')
    // iOS 27 (Michelle 25.10.): the value is the mailbox's name, the one the server named when nothing was chosen.
    fun choiceLabel(role: Mailbox.Role): String = when (val c = model.roleBoxChoice(account.id, role)) {
        "-" -> tr("Keine")
        else -> (c ?: model.store.mailboxOf(account.id, role))?.let { name -> shown(name) } ?: tr("Keine")
    }
    // iOS: „Entwürfe / Gelöscht / Archiv“ – Gesendet and Spam where the server has them.
    fun roleLabel(role: Mailbox.Role) = if (role == Mailbox.Role.TRASH) tr("Gelöscht") else mailboxTitle(Mailbox("", role, 0, 0))
    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).statusBarEdge(colors.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            NavBar(tr("Einstellungen"), onClose, title = tr("Postfach-Verhalten"))
            Section(tr("Postfach-Verhalten")) {
                roles.forEachIndexed { i, role ->
                    ListRow(roleLabel(role), value = choiceLabel(role),
                        divider = i < roles.lastIndex) { choose = role }
                }
            }
            // iOS 27 (Michelle/Olaf 25.10.): right under the mailboxes – same setting as „Gelöschte E-Mails ins Archiv“ before.
            Section(tr("Gelöschte E-Mails bewegen nach:")) {
                val archive = model.discardsToArchive(account.id)
                ListRow(tr("Gelöscht"), chevron = false, checked = !archive) { model.setDiscardsToArchive(account.id, false) }
                ListRow(tr("Archiv"), chevron = false, checked = archive, divider = false) { model.setDiscardsToArchive(account.id, true) }
            }
            Section(tr("Gelöschte E-Mails"), footer = tr("Gezählt wird ab dem Löschen. Endgültig gelöschte E-Mails sind auch auf dem Server weg.")) {
                ListRow(tr("Endgültig löschen"), value = daysLabel(model.deleteAfterDays(account.id, Mailbox.Role.TRASH)), divider = false) {
                    deadline = Mailbox.Role.TRASH }
            }
            Section(tr("Spam")) {
                ListRow(tr("Spam löschen"), value = daysLabel(model.deleteAfterDays(account.id, Mailbox.Role.JUNK)), divider = false) {
                    deadline = Mailbox.Role.JUNK }
            }
        }
        li.material.LiErscheinen(choose) { role ->
            val names = model.roleBoxCandidates(account.id, role)
            ActionSheet(listOf(tr("Automatisch") to { model.setRoleBox(account.id, role, null) }) +
                names.map { name -> shown(name) to { model.setRoleBox(account.id, role, name) } } +
                (if (role == Mailbox.Role.TRASH) listOf(tr("Keine") to { model.setRoleBox(account.id, role, "-") }) else emptyList()),
                message = roleLabel(role)) { choose = null }
        }
        li.material.LiErscheinen(deadline) { role ->
            ActionSheet(DAYS.map { d -> daysLabel(d) to { model.setDeleteAfterDays(account.id, role, d) } }) { deadline = null }
        }
    }
}
