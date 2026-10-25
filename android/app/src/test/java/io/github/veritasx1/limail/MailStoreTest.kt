package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailStoreTest {
    private lateinit var store: MailStore

    @Before
    fun open() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build())
        store = MailStore(helper)
    }

    private fun header(uid: Long, subject: String, from: String = "Bernd Beispiel", seen: Boolean = false, date: Long = uid * 1000) =
        Header(uid, "<$uid@beispiel.test>", from, "bernd@beispiel.test", listOf("erika@beispiel.test"), subject, date, seen, false, false, 1200)

    @Test
    fun accountsMailboxesAndMails() {
        val server = Server("imap.beispiel.test", 993, Security.SSL, "erika@beispiel.test")
        val id = store.addAccount("Erika", "erika@beispiel.test", server, server.copy(host = "smtp.beispiel.test", port = 465))
        assertEquals("smtp.beispiel.test", store.accounts().single().smtp.host)

        store.setMailboxes(id, listOf(Mailbox("INBOX", Mailbox.Role.INBOX, 2, 3), Mailbox("Alt", Mailbox.Role.OTHER, 0, 1)))
        store.putHeaders(id, "INBOX", listOf(header(1, "Rechnung Oktober", seen = true), header(2, "Grillfest am Samstag"), header(3, "Fotos vom Urlaub")))
        store.putHeaders(id, "Alt", listOf(header(1, "Altes")))
        assertEquals(listOf(3L, 2L, 1L), store.list(listOf(id to "INBOX")).map { it.header.uid })
        assertEquals(2, store.unread(id, "INBOX"))

        // The server says mail 2 is read now: flags change, the preview we made stays.
        store.setPreview(id, "INBOX", 2, "Wir grillen ab 18 Uhr im Garten")
        store.putHeaders(id, "INBOX", listOf(header(2, "Grillfest am Samstag", seen = true)))
        assertEquals(1, store.unread(id, "INBOX"))
        assertEquals(listOf(2L), store.search("garten").map { it.header.uid })

        // Search: words, prefixes, umlauts; nothing for a missing word.
        assertEquals(listOf(1L), store.search("rechn").map { it.header.uid })
        assertEquals(listOf(3L), store.search("Fotos Urlaub").map { it.header.uid })
        assertTrue(store.search("Kündigung").isEmpty())
        assertEquals(4, store.search("bernd").size)

        // A mailbox gone from the server takes its mails along, also out of the search.
        store.setMailboxes(id, listOf(Mailbox("INBOX", Mailbox.Role.INBOX, 1, 3)))
        assertEquals(listOf("INBOX"), store.mailboxes(id).map { it.name })
        assertEquals(3, store.search("bernd").size)

        // Deleted elsewhere: only mails inside the asked range go.
        store.removeMissing(id, "INBOX", 2L..3L, setOf(3L))
        assertEquals(listOf(3L, 1L), store.list(listOf(id to "INBOX")).map { it.header.uid })
        assertTrue(store.search("garten").isEmpty())

        // VIPs: by address, whatever its case; the VIP mailbox shows only their mails.
        store.setVip("Bernd@Beispiel.test", "Bernd Beispiel", true)
        assertEquals(mapOf("bernd@beispiel.test" to "Bernd Beispiel"), store.vips())
        assertEquals(listOf(3L, 1L), store.vipMails(listOf(id to "INBOX")).map { it.header.uid })
        store.setVip("bernd@beispiel.test", "", false)
        assertTrue(store.vips().isEmpty() && store.vipMails(listOf(id to "INBOX")).isEmpty())

        store.removeAccount(id)
        assertTrue(store.accounts().isEmpty() && store.search("bernd").isEmpty())
    }
}
