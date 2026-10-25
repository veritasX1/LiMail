package io.github.veritasx1.limail

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.Vault
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        /** True while the app is on screen: the background sync then leaves the work to the app (no double work, no banners). */
        @Volatile var visible = false
        /** Push found new mail while the app is open: the list refreshes (set by the activity). */
        @Volatile var newMail: (() -> Unit)? = null
    }

    /** Apple asks once, after the first account: "„LiMail“ möchte dir Mitteilungen senden". */
    private val askNotifications = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}

    /** Kontaktfotos: only after the user switched them on; refused = initials stay. */
    private val askContacts = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        io.github.veritasx1.limail.ui.ContactPhotos.clear(); model.version.intValue++
    }

    private fun maybeAskNotifications() {
        val store = model.store
        if (android.os.Build.VERSION.SDK_INT < 33 || store.accounts().isEmpty() || store.setting("mitteilungen_gefragt") == "1") return
        store.setSetting("mitteilungen_gefragt", "1")
        askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val reader = Executors.newSingleThreadExecutor()
    private val marker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var model: AppModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = Database.shared(this)
        val vault = Vault(this)
        model = AppModel(store, PhoneBackend(store, vault, online = { hasNetwork(applicationContext) }, inboxFirst = true), background = { worker.execute(it) }, main = { handler.post(it) },
            reading = { reader.execute(it) }, marking = { marker.execute(it) },
            after = { ms, run -> handler.postDelayed(run, ms) }, removePassword = vault::forget,
            outboxWaiting = { OutboxWorker.schedule(applicationContext) },
            fetchChanged = { SyncWorker.schedule(applicationContext, store); PushService.update(applicationContext, store) },
            planReminder = { m, at -> ReminderWorker.schedule(applicationContext, m.account, m.mailbox, m.header.uid, at) },
            planSend = { at -> OutboxWorker.scheduleAt(applicationContext, at) },
            askContacts = { askContacts.launch(android.Manifest.permission.READ_CONTACTS) },
            handOver = ::handOver,
            sentSound = { SentSound.play(this) },
            openUrl = { url -> runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } })
        SentSound.prepare(this)
        model.listLog = { android.util.Log.i("LiMail-Abgleich", it) }
        fromWidget(intent)
        fromOtherApp(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            androidx.compose.runtime.SideEffect { io.github.veritasx1.limail.ui.systemBarIcons(window, dark) }   // card 5015c530
            // Pressing answers at once like iOS (card f97a1bd3): small buttons dim, rows turn grey (systemGray4), both fade back.
            CompositionLocalProvider(LocalPalette provides Palette(dark), androidx.compose.foundation.LocalIndication provides
                li.material.LiDruckAnzeige(androidx.compose.ui.graphics.Color(if (dark) 0xFF3A3A3C else 0xFFD1D1D6), dark)) {
                // Back (key, button, the edge swipe) is the page stack's own: LiSeitenstapel in LiMailUi (card f97a1bd3).
                LiMailUi(model)
            }
        }
    }

    /**
     * Zusammenspiel (card 70d42583, docs/ZUSAMMENSPIEL.md): plain Android intents, so LiCal/LiNotes and every other
     * calendar or notes app can take it. The target shows it first; LiMail itself reads nothing of theirs.
     */
    private fun handOver(h: io.github.veritasx1.limail.data.Handover) {
        val intent = when (h) {
            is io.github.veritasx1.limail.data.Handover.Event -> Intent(Intent.ACTION_INSERT).setData(android.provider.CalendarContract.Events.CONTENT_URI)
                .putExtra(android.provider.CalendarContract.Events.TITLE, h.title)
                .putExtra(android.provider.CalendarContract.Events.DESCRIPTION, h.notes).apply {
                    h.begin?.let { b ->
                        putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, b)
                        putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, h.end ?: (b + if (h.allDay) 86_400_000L else 3_600_000L))
                        putExtra(android.provider.CalendarContract.EXTRA_EVENT_ALL_DAY, h.allDay)
                    }
                }
            is io.github.veritasx1.limail.data.Handover.Text -> Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, h.subject).putExtra(Intent.EXTRA_TEXT, h.text), io.github.veritasx1.limail.i18n.tr("Als Notiz teilen"))
        }
        runCatching { startActivity(intent) }.onFailure {
            android.widget.Toast.makeText(this, io.github.veritasx1.limail.i18n.tr("Keine passende App gefunden"), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Teilen and mailto: from other apps – a new mail with it, in the sheet; and the link back (limail://message/…). */
    private fun fromOtherApp(intent: Intent?) {
        intent ?: return
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "limail" && data.host == "message") {
            data.lastPathSegment?.let { model.openLink(it) }
            intent.data = null
            return
        }
        if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SENDTO, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)) return
        if (intent.action == Intent.ACTION_VIEW && data?.scheme != "mailto") return
        if (model.accounts().isEmpty()) return
        val mailto = data?.takeIf { it.scheme == "mailto" }?.let { io.github.veritasx1.limail.mail.MailTo.parse(it.toString()) }
        fun list(key: String) = intent.getStringArrayExtra(key)?.joinToString(", ").orEmpty()
        model.composeFrom(
            to = listOf(mailto?.to.orEmpty(), list(Intent.EXTRA_EMAIL)).filter { it.isNotBlank() }.joinToString(", "),
            cc = listOf(mailto?.cc.orEmpty(), list(Intent.EXTRA_CC)).filter { it.isNotBlank() }.joinToString(", "),
            bcc = listOf(mailto?.bcc.orEmpty(), list(Intent.EXTRA_BCC)).filter { it.isNotBlank() }.joinToString(", "),
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: mailto?.subject.orEmpty(),
            text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: mailto?.body.orEmpty())
        // Files (a note as PDF from LiNotes, photos …): read once, kept encrypted with the draft.
        val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
            androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            else listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java))
        for (uri in streams) runCatching {
            val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment ?: "Anhang"
            val type = contentResolver.getType(uri) ?: "application/octet-stream"
            contentResolver.openInputStream(uri)?.use { model.attach(name, type, it.readBytes()) }
        }
        intent.action = Intent.ACTION_MAIN  // handled: a turned screen must not open it twice
    }

    /** From the widget: open that mail, or a new one. */
    private fun fromWidget(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(MailWidget.EXTRA_NEW, false)) { intent.removeExtra(MailWidget.EXTRA_NEW); model.compose(); return }
        val uid = intent.getLongExtra(MailWidget.EXTRA_UID, -1)
        val box = intent.getStringExtra(MailWidget.EXTRA_MAILBOX)
        val account = intent.getLongExtra(MailWidget.EXTRA_ACCOUNT, -1)
        if (uid < 0 || box == null) return
        intent.removeExtra(MailWidget.EXTRA_UID)
        model.store.list(listOf(account to box), limit = 1000).firstOrNull { it.header.uid == uid }?.let { model.read(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        fromWidget(intent)
        fromOtherApp(intent)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        handedBack()
        if (model.accounts().isNotEmpty()) {
            model.refresh()
            SyncWorker.schedule(applicationContext, model.store)
            PushService.update(applicationContext, model.store)
            newMail = { handler.post { model.refresh() } }
            // Card 4da1fc23: while LiMail is open, new mail comes by itself (IMAP IDLE) – with Push chosen the service waits already
            if (SyncWorker.interval(model.store) != PushService.PUSH) openWatch.start()
            maybeAskNotifications()
            // Seen in the app: the notifications for it are old news.
            androidx.core.app.NotificationManagerCompat.from(this).cancelAll()
        }
    }

    private val openWatch by lazy { InboxWatch(applicationContext) { handler.post { if (visible) model.refresh() } } }

    /** The network is back (WLAN or mobile): unfinished loads try again, waiting mails go out. */
    private val network = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: android.net.Network) {
            handler.post { model.networkBack.intValue++; if (model.accounts().isNotEmpty()) model.refresh() }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(network) }
    }

    override fun onStop() {
        runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        super.onStop()
    }

    /** Back in front (card 303374c9): attachment copies handed to other apps have done their job. In onResume, not
     *  onStart: the share sheet is see-through, a cancelled one brings no onStart (Michelle 08.10.). A fresh copy is
     *  checked again after the grace time, if LiMail is still in front then. */
    private fun handedBack() {
        handler.removeCallbacks(checkHandedBack)
        Attachments.handedBack(applicationContext)?.let { handler.postDelayed(checkHandedBack, it) }
    }

    private val checkHandedBack = Runnable { if (visible) handedBack() }

    override fun onPause() {
        visible = false
        MailWidget.refresh(applicationContext)  // read, moved, deleted in the app: the widget follows
        newMail = null
        openWatch.stop()
        super.onPause()
    }
}
