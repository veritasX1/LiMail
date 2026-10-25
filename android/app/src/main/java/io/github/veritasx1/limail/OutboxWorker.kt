package io.github.veritasx1.limail

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.github.veritasx1.limail.data.Database
import io.github.veritasx1.limail.data.Outbox
import io.github.veritasx1.limail.data.Vault

/**
 * Olaf 06.10.2026: „offline arbeiten können und bei gefundener Verbindung dann automatisch im Hintergrund absenden“
 * (card 09869717). Android runs this only once the phone has a network; still nothing reachable → try again later.
 */
class OutboxWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val store = Database.shared(applicationContext)
        val done = runCatching { Outbox.flush(store, PhoneBackend(store, Vault(applicationContext))) }.getOrDefault(false)
        return if (done) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<OutboxWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("postausgang", ExistingWorkPolicy.KEEP, request)
        }

        /** „Später senden“: a run at that time (with a network); the phone has to be on – said honestly in the app. */
        fun scheduleAt(context: Context, at: Long) {
            val request = OneTimeWorkRequestBuilder<OutboxWorker>()
                .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("spaeter-$at", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
