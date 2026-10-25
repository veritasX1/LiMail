package io.github.veritasx1.limail

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.ui.Glyph
import io.github.veritasx1.limail.ui.LargeTitle
import io.github.veritasx1.limail.ui.ListRow
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.NavBar
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.Section
import io.github.veritasx1.limail.ui.mailboxTitle
import io.github.veritasx1.limail.ui.palette

/** "Widget bearbeiten" (card 3d9689c6): which mails the widget shows. Leaving without a choice keeps "Eingang". */
class WidgetSetup : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val widget = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widget == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
        val store = Database.shared(this)
        setContent {
            val dark = isSystemInDarkTheme()
            androidx.compose.runtime.SideEffect { io.github.veritasx1.limail.ui.systemBarIcons(window, dark) }   // card 5015c530
            CompositionLocalProvider(LocalPalette provides Palette(dark)) {
                SetupList(store, store.setting(WidgetData.sourceKey(widget)) ?: "eingang") { source ->
                    store.setSetting(WidgetData.sourceKey(widget), source)
                    MailWidget.refresh(this)
                    finish()
                }
            }
        }
    }
}

@Composable
fun SetupList(store: MailStore, current: String, onPick: (String) -> Unit) {
    val colors = palette()
    Column(Modifier.fillMaxSize().background(colors.grouped).verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
        NavBar(null, {})
        LargeTitle(tr("Widget"))
        Section(tr("Anzeigen")) {
            ListRow(tr("Eingang"), Glyph.Inbox, checked = current == "eingang", chevron = false) { onPick("eingang") }
            ListRow(tr("Ungelesen"), Glyph.Envelope, checked = current == "ungelesen", chevron = false) { onPick("ungelesen") }
            ListRow(tr("VIP"), Glyph.Star, checked = current == "vip", chevron = false, divider = false) { onPick("vip") }
        }
        for (account in store.accounts()) {
            val boxes = store.mailboxes(account.id).filter { it.role != Mailbox.Role.INBOX }
            if (boxes.isEmpty()) continue
            Section(account.label) {
                boxes.forEachIndexed { i, box ->
                    val key = "box:${account.id}/${box.name}"
                    ListRow(mailboxTitle(box), Glyph.Folder, checked = current == key, chevron = false, divider = i < boxes.lastIndex) { onPick(key) }
                }
            }
        }
    }
}
