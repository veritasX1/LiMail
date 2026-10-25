package io.github.veritasx1.limail

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.i18n.tr
import java.util.concurrent.TimeUnit

/**
 * „Erinnern“ (card 0882e45c): at the chosen time the mail is back on top of its mailbox (the list orders by it) and
 * a notification says so. All on the phone – no server of ours keeps the time.
 */
class ReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val account = inputData.getLong("konto", -1); val mailbox = inputData.getString("postfach") ?: return Result.success()
        val uid = inputData.getLong("uid", -1)
        val store = Database.shared(applicationContext)
        val mail = store.list(listOf(account to mailbox), limit = Int.MAX_VALUE).firstOrNull { it.header.uid == uid } ?: return Result.success()
        if (mail.remindAt == 0L) return Result.success()  // taken back meanwhile
        MainActivity.newMail?.invoke()
        if (!Notifications.enabled(store)) return Result.success()
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Erinnerungen"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(applicationContext, 1, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            NotificationManagerCompat.from(applicationContext).notify(("erinnern/$account/$mailbox/$uid").hashCode(),
                NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(R.drawable.ic_mitteilung)
                    .setContentTitle(tr("Erinnerung: {sender}", "sender" to mail.header.from.ifBlank { mail.header.fromAddress }))
                    .setContentText(mail.header.subject).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setPublicVersion(NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(R.drawable.ic_mitteilung)
                        .setContentTitle(tr("Erinnerung")).build())
                    .setAutoCancel(true).setContentIntent(open).build())
        }
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "erinnern"

        fun schedule(context: Context, account: Long, mailbox: String, uid: Long, at: Long) {
            val name = "erinnern-$account-$mailbox-$uid"
            if (at <= 0) { WorkManager.getInstance(context).cancelUniqueWork(name); return }
            val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .setInputData(Data.Builder().putLong("konto", account).putString("postfach", mailbox).putLong("uid", uid).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
