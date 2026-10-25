package io.github.veritasx1.limail

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.ui.Dates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Widgets (card 3d9689c6): LiMail on the home screen like Apple's Mail widget – Eingang, Ungelesen, VIP or any mailbox,
 * the newest mails with sender and subject; tapping one opens it. Only what is on the phone already: no network here.
 * Home screen only (never on the lock screen) – sender and subject are not for every passer-by.
 */
object WidgetData {
    /** What a widget shows: "eingang" (default), "ungelesen", "vip" or "box:<account>/<mailbox>". */
    fun sourceKey(widget: Int) = "widget_quelle_$widget"

    data class View(val title: String, val unread: Int, val mails: List<Stored>)

    fun view(store: MailStore, source: String?): View {
        val inboxes = store.accounts().filter { it.enabled }.mapNotNull { a ->
            store.mailboxes(a.id).firstOrNull { it.role == Mailbox.Role.INBOX }?.let { a.id to it.name }
        }
        return when {
            source == "ungelesen" -> store.list(inboxes, 200).filter { !it.header.seen }.let { View(tr("Ungelesen"), it.size, it) }
            source == "vip" -> store.vipMails(inboxes, 200).let { list -> View(tr("VIP"), list.count { !it.header.seen }, list) }
            source?.startsWith("box:") == true -> {
                val account = source.removePrefix("box:").substringBefore('/').toLongOrNull()
                val name = source.substringAfter('/')
                val box = account?.let { a -> store.mailboxes(a).firstOrNull { it.name == name } }
                if (account == null || box == null) view(store, null)
                else store.list(listOf(account to name), 200).let { list -> View(ui(box), list.count { !it.header.seen }, list) }
            }
            else -> store.list(inboxes, 200).let { list -> View(tr("Eingang"), list.count { !it.header.seen }, list) }
        }
    }

    private fun ui(box: Mailbox) = io.github.veritasx1.limail.ui.mailboxTitle(box)
}

class MailWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widget = runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }.getOrDefault(0)
        provideContent {
            // [refresh] sets a new stamp: reading it here recomposes a running widget, and the mails are read anew.
            @Suppress("UNUSED_VARIABLE") val stamp = currentState(STAMP)
            val view = runCatching {
                val store = Database.shared(context)
                WidgetData.view(store, store.setting(WidgetData.sourceKey(widget)))
            }.getOrNull()
            Content(context, view)
        }
    }

    @androidx.compose.runtime.Composable
    private fun Content(context: Context, view: WidgetData.View?) {
        val background = ColorProvider(day = Color.White, night = Color(0xFF1C1C1E))
        val label = ColorProvider(day = Color.Black, night = Color.White)
        val secondary = ColorProvider(day = Color(0xFF8A8A8E), night = Color(0xFF8D8D93))
        val blue = ColorProvider(day = Color(0xFF007AFF), night = Color(0xFF0A84FF))
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Column(GlanceModifier.fillMaxSize().background(background).cornerRadius(22.dp).padding(14.dp)) {
            Row(GlanceModifier.fillMaxWidth().clickable(actionStartActivity(open)), verticalAlignment = Alignment.CenterVertically) {
                Image(ImageProvider(R.drawable.ic_widget_mail), contentDescription = null, modifier = GlanceModifier.size(22.dp))
                Spacer(GlanceModifier.width(8.dp))
                Text(view?.title ?: "LiMail", style = TextStyle(color = label, fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight())
                if ((view?.unread ?: 0) > 0) Text(view!!.unread.toString(), style = TextStyle(color = blue, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.width(10.dp))
                Image(ImageProvider(R.drawable.ic_widget_compose), contentDescription = tr("Neue E-Mail"),
                    modifier = GlanceModifier.size(22.dp).clickable(actionStartActivity(Intent(open).putExtra(EXTRA_NEW, true))))
            }
            Spacer(GlanceModifier.height(6.dp))
            val mails = view?.mails.orEmpty()
            if (mails.isEmpty()) Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (view == null) tr("LiMail öffnen, um E-Mails zu sehen") else tr("Keine E-Mails"),
                    style = TextStyle(color = secondary, fontSize = 14.sp))
            } else LazyColumn(GlanceModifier.fillMaxSize()) {
                items(mails.take(20), itemId = { it.header.uid * 31 + it.account }) { m ->
                    val intent = Intent(open).putExtra(EXTRA_ACCOUNT, m.account).putExtra(EXTRA_MAILBOX, m.mailbox).putExtra(EXTRA_UID, m.header.uid)
                        .setData(android.net.Uri.parse("limail://mail/${m.account}/${m.header.uid}"))  // one PendingIntent per mail
                    Column(GlanceModifier.fillMaxWidth().padding(vertical = 5.dp).clickable(actionStartActivity(intent))) {
                        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (!m.header.seen) {
                                Box(GlanceModifier.size(8.dp).cornerRadius(4.dp).background(blue)) {}
                                Spacer(GlanceModifier.width(6.dp))
                            }
                            Text(m.header.from.ifBlank { m.header.fromAddress }, maxLines = 1,
                                style = TextStyle(color = label, fontSize = 14.sp, fontWeight = FontWeight.Bold), modifier = GlanceModifier.defaultWeight())
                            Text(Dates.list(m.header.date), style = TextStyle(color = secondary, fontSize = 12.sp))
                        }
                        Text(m.header.subject.ifBlank { tr("Kein Betreff") }, maxLines = 1, style = TextStyle(color = label, fontSize = 13.sp))
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_ACCOUNT = "widget_konto"
        const val EXTRA_MAILBOX = "widget_postfach"
        const val EXTRA_UID = "widget_uid"
        const val EXTRA_NEW = "widget_neu"

        /** After a sync, a push or reading in the app: every LiMail widget shows the new state. */
        private val STAMP = androidx.datastore.preferences.core.longPreferencesKey("stand")

        fun refresh(context: Context) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.Default).launch {
                runCatching {
                    for (id in GlanceAppWidgetManager(app).getGlanceIds(MailWidget::class.java)) {
                        updateAppWidgetState(app, id) { it[STAMP] = System.currentTimeMillis() }
                        MailWidget().update(app, id)
                    }
                }
            }
        }
    }
}

class MailWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MailWidget()
}
