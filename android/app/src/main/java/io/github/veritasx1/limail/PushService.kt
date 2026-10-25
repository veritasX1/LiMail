package io.github.veritasx1.limail

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Vault
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox
import java.util.concurrent.Executors

/**
 * „Neue Daten laden: Push“ (card 5da3fb2d) without Google: one open connection per account to the user's own server
 * (IMAP IDLE). The server says when mail arrives; the phone then syncs and notifies. Android requires a visible,
 * silent notification for this ("LiMail wartet auf neue E-Mails") – that is why Push is a choice, not the default.
 */
class PushService : Service() {
    private val sync = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Push"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mitteilung)
            .setContentTitle(tr("LiMail wartet auf neue E-Mails")).setOngoing(true).setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN).build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(1, n)
        listen()
        return START_STICKY
    }

    private val watch by lazy { InboxWatch(this) { sync.execute { check(Database.shared(this), Vault(this)) } } }

    private fun listen() = watch.start()

    private fun check(store: MailStore, vault: Vault) {
        // The open app watches and syncs by itself (InboxWatch): a second sync here, with its own sign-in and 200 texts
        // after it, ran beside the app's and slowed both down (card 761bc242, 42 s at Gmail).
        if (MainActivity.visible) return
        val backend = PhoneBackend(store, vault)
        runCatching { backend.sync() }
        MailWidget.refresh(applicationContext)
        if (!MainActivity.visible) Notifications.show(this, store, backend.arrived)
        else MainActivity.newMail?.invoke()   // opened meanwhile
        // Then texts for reading offline (card 0762c67c) – up to 200 per look, like before.
        runCatching { repeat(8) { if (!backend.backfill()) return@runCatching } }
        backend.close()
    }

    override fun onDestroy() {
        watch.stop()
        sync.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "push"
        const val PUSH = -1

        fun update(context: Context, store: MailStore) {
            val intent = Intent(context, PushService::class.java)
            if (SyncWorker.interval(store) == PUSH && store.accounts().isNotEmpty()) runCatching { context.startForegroundService(intent) }
            else context.stopService(intent)
        }
    }
}

/**
 * Waits on each account's inbox for new mail (IMAP IDLE) and calls [onNew] when some arrives – for [PushService], and
 * while LiMail is open (card 4da1fc23: a new mail stood there only after pulling down; Apple Mail shows it by itself).
 * One connection per account, its own; reconnects after a lost line, waiting a little longer each time.
 */
class InboxWatch(private val context: Context, private val onNew: () -> Unit) {
    @Volatile private var running = false
    /** Each [start] is a new round: threads of an earlier one (still ending after a quick stop/start) leave on their own. */
    @Volatile private var round = 0
    private val threads = mutableListOf<Thread>()
    private val wakes = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Starts once; a second call while it waits does nothing. */
    @Synchronized fun start() {
        if (running) return
        running = true
        val mine = ++round
        val going = { running && round == mine }
        threads.clear()
        val store = Database.shared(context)
        val vault = Vault(context)
        for (account in store.accounts().filter { it.enabled }) {
            val inbox = store.mailboxes(account.id).firstOrNull { it.role == Mailbox.Role.INBOX }?.name ?: "INBOX"
            threads += Thread({
                var wait = 30_000L
                while (going()) {
                    var wake: (() -> Unit)? = null
                    try {
                        val password = vault.password(account.id) ?: return@Thread
                        MailClient(account.imap, account.smtp, password).idle(inbox, going, onWaiting = { w -> wake = w; wakes += w }) { onNew() }
                        wait = 30_000L
                    } catch (e: Exception) {
                        // No network, server restart …: wait a little longer each time (up to 10 minutes), then again.
                        runCatching { Thread.sleep(wait) }
                        wait = (wait * 2).coerceAtMost(600_000L)
                    } finally {
                        wake?.let { wakes -= it }
                    }
                }
            }, "postfach-${account.id}").apply { isDaemon = true; start() }
        }
    }

    /** Ends every wait: the connections close, nothing stays open in the background. */
    @Synchronized fun stop() {
        if (!running) return
        running = false
        // wake on another thread: the IDLE answer comes over the network
        Thread { wakes.forEach { runCatching { it() } } }.apply { isDaemon = true; start() }
        threads.forEach { it.interrupt() }
    }
}

/** After a restart of the phone, Push starts again by itself (only if chosen). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = Database.shared(context)
        PushService.update(context, store)
        SyncWorker.schedule(context, store)
    }
}
