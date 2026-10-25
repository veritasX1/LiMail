package io.github.veritasx1.limail

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.data.Vault
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Mailbox

/**
 * Mitteilungen bei neuen Mails (card ab178f0e), like Apple: sender as title, subject and the first words; "Als gelesen"
 * and "Papierkorb" right in the notification. Settings: on/off, only VIPs. Nothing goes through Google – the phone
 * itself looked for the mail (SyncWorker).
 */
object Notifications {
    private const val CHANNEL = "neue_mails"
    private const val GROUP = "limail_neu"
    const val ACTION = "io.github.veritasx1.limail.MITTEILUNG"

    fun enabled(store: MailStore) = store.setting("mitteilungen") != "0"
    fun vipOnly(store: MailStore) = store.setting("mitteilungen_vip") == "1"

    private fun channel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Neue E-Mails"), NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun id(m: Stored) = ("${m.account}/${m.mailbox}/${m.header.uid}").hashCode()

    fun show(context: Context, store: MailStore, mails: List<Stored>) {
        if (mails.isEmpty() || !enabled(store)) return
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val labels = store.accounts().associate { it.id to it.label }
        val vips = store.vips().keys
        val muted = store.muted()
        val watched = store.watched()
        // „Benachrichtige mich“ (card 8224053e): replies in a watched conversation notify even with „nur VIPs“.
        val shown = (if (vipOnly(store)) mails.filter { it.header.fromAddress.lowercase() in vips || it.header.thread in watched } else mails)
            .filter { it.header.thread == null || it.header.thread !in muted }  // stummgeschaltete Konversationen bleiben still
        if (shown.isEmpty()) return
        channel(context)
        val manager = NotificationManagerCompat.from(context)
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        for (m in shown.take(10)) {
            fun action(kind: String, label: String) = NotificationCompat.Action(0, label, PendingIntent.getBroadcast(context, id(m) + kind.hashCode(),
                Intent(context, NotificationActions::class.java).setAction(ACTION).putExtra("art", kind).putExtra("konto", m.account)
                    .putExtra("postfach", m.mailbox).putExtra("uid", m.header.uid), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_mitteilung)
                .setContentTitle(m.header.from.ifBlank { m.header.fromAddress })
                .setSubText(labels.takeIf { it.size > 1 }?.get(m.account))   // with several accounts: which one (card 52d5c104)
                .setContentText(m.header.subject.ifBlank { tr("Kein Betreff") })
                .setStyle(NotificationCompat.BigTextStyle().bigText(listOf(m.header.subject, m.preview).filter { it.isNotBlank() }.joinToString("\n")))
                .setWhen(m.header.date).setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                // The lock screen shows only "Neue E-Mail" – no sender, no subject (privacy first).
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_mitteilung)
                    .setContentTitle(tr("Neue E-Mail")).build())
                .setGroup(GROUP).setAutoCancel(true).setContentIntent(open)
                .addAction(action("gelesen", tr("Als gelesen markieren")))
                .addAction(action("papierkorb", tr("Papierkorb")))
                .build()
            runCatching { manager.notify(id(m), n) }
        }
        if (shown.size > 1) runCatching {
            manager.notify(GROUP.hashCode(), NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_mitteilung)
                .setContentTitle(tr("{n} neue E-Mails", "n" to shown.size)).setGroup(GROUP).setGroupSummary(true).setAutoCancel(true)
                .setContentIntent(open).build())
        }
    }

    fun cancel(context: Context, m: Stored) = NotificationManagerCompat.from(context).cancel(id(m))
}

/** "Als gelesen markieren" / "Papierkorb" from a notification – done in the background, the app need not open. */
class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getLongExtra("konto", -1); val mailbox = intent.getStringExtra("postfach") ?: return
        val uid = intent.getLongExtra("uid", -1); val kind = intent.getStringExtra("art") ?: return
        val pending = goAsync()
        Thread {
            try {
                val store = Database.shared(context)
                val mail = store.list(listOf(account to mailbox), limit = Int.MAX_VALUE).firstOrNull { it.header.uid == uid }
                if (mail != null) {
                    val backend = PhoneBackend(store, Vault(context))
                    when (kind) {
                        "gelesen" -> runCatching { backend.setSeen(mail, true) }
                        "papierkorb" -> {
                            val trash = store.mailboxOf(account, Mailbox.Role.TRASH)
                            store.removeMail(account, mailbox, uid)
                            runCatching { backend.move(mail, trash) }
                        }
                    }
                    Notifications.cancel(context, mail)
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
