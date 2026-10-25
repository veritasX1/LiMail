package io.github.veritasx1.limail

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Outbox
import io.github.veritasx1.limail.data.Vault
import java.util.concurrent.TimeUnit

/**
 * „Neue Daten laden“ (card 5da3fb2d): the phone itself looks for new mail every 15 minutes or every hour, only with a
 * network, and tells about it (Notifications). Also sends what waits in the Postausgang. No Google, no server of ours.
 */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (MainActivity.visible) return Result.success()  // the open app syncs by itself
        val store = Database.shared(applicationContext)
        if (store.accounts().isEmpty()) return Result.success()
        val backend = PhoneBackend(store, Vault(applicationContext))
        runCatching { Outbox.flush(store, backend) }
        runCatching { backend.sync() }
        Notifications.show(applicationContext, store, backend.arrived)
        MailWidget.refresh(applicationContext)
        // Then texts for reading offline (card 0762c67c) – up to 200 per look, like before.
        runCatching { repeat(8) { if (!backend.backfill()) return@runCatching } }
        backend.close()
        return Result.success()
    }

    companion object {
        /** Minutes between looks; 0 = Manuell. */
        fun interval(store: MailStore) = store.setting("abruf_minuten")?.toIntOrNull() ?: 15

        fun schedule(context: Context, store: MailStore) {
            val minutes = interval(store)
            val work = WorkManager.getInstance(context)
            // Manuell: nothing in the background. Push: the PushService listens; this stays as an hourly safety net.
            if (minutes == 0) { work.cancelUniqueWork("abgleich"); return }
            val every = if (minutes < 0) 60 else minutes
            val request = PeriodicWorkRequestBuilder<SyncWorker>(every.toLong(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            work.enqueueUniquePeriodicWork("abgleich", ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
