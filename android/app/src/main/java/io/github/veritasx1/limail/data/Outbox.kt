package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.NoConnection
import io.github.veritasx1.limail.ui.Backend

/**
 * Sends what waits in the Postausgang (card 09869717) – from the app when it opens, and from the background
 * (OutboxWorker) as soon as the phone is online again. Oldest first; without a connection it stops and tries later.
 */
object Outbox {
    /** Returns true when everything left; false when the connection is still missing. */
    fun flush(store: MailStore, backend: Backend, sent: () -> Unit = {}): Boolean {
        val now = System.currentTimeMillis()
        for (q in store.outbox().filter { it.sendAt <= now }) {  // "Später senden": only once it is time
            val draft = DraftJson.decode(q.draft)
            if (draft == null) { store.unqueue(q.id); continue }
            val problem = try {
                backend.send(draft)
            } catch (e: NoConnection) {
                e.reason?.let { store.setQueueProblem(q.id, it) }
                return false
            }
            // Refused for good (wrong address, password …): it stays, with the reason, for the user to fix.
            if (problem == null) { store.unqueue(q.id); sent() } else store.setQueueProblem(q.id, problem)
        }
        return true
    }
}
