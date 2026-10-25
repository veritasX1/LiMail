package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 2b1e434b (Michelle, Richard 07.10.): no „Rückgängig“ after moving or deleting – now „Widerrufen“ brings the mails
 *  back, on the server too (twin of Ubuntu's test_undo_move_*). Invented mails only. */
@RunWith(RobolectricTestRunner::class)
class UndoMoveTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    private fun server(port: Int) = Server("127.0.0.1", port, Security.PLAIN, "erika@beispiel.test")

    private fun memoryStore() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))

    private fun MailClient.put(subject: String) = append("INBOX", newMessage().apply {
        setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
        this.subject = subject; setText("…", "utf-8")
    })

    @Test
    fun archiveAndTrashUndone() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = memoryStore()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { it.getFolder("Trash").create(Folder.HOLDS_MESSAGES) }
        listOf("Kuchen 0", "Kuchen 1", "Re: Kuchen 0").forEach { mail.put(it) }
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = AppModel(store, backend, background = { it() }, main = { it() }, after = { _, _ -> })   // „Widerrufen“ stays
        assertNull(backend.sync())
        assertNull(model.undoTitle())
        assertFalse(model.undoMove())   // nothing done yet

        val first = store.list(listOf(erika to "INBOX")).first { it.header.subject == "Kuchen 0" }
        model.archive(first)   // the server has no archive yet: LiMail makes one, like Apple
        assertEquals(listOf("Kuchen 0"), mail.headers("Archive").map { it.subject })
        assertEquals("Archiviert", model.undoTitle())
        assertTrue(model.undoMove())
        assertTrue(mail.headers("Archive").isEmpty())
        assertEquals(3, mail.headers("INBOX").size)
        val home = store.list(listOf(erika to "INBOX")).filter { it.header.subject == "Kuchen 0" }
        assertEquals(1, home.size)   // at once in the list, with its new UID
        assertNotEquals(first.header.uid, home.single().header.uid)
        assertFalse(model.undoMove())   // undone once

        model.trashAll(store.list(listOf(erika to "INBOX")).filter { it.header.subject.startsWith("Kuchen") })
        assertEquals(2, mail.headers("Trash").size)
        assertEquals("2 E-Mails in den Papierkorb gelegt", model.undoTitle())
        model.undoMove()
        assertTrue(mail.headers("Trash").isEmpty())
        assertEquals(setOf("Kuchen 0", "Kuchen 1", "Re: Kuchen 0"), store.list(listOf(erika to "INBOX")).map { it.header.subject }.toSet())
    }

    /** Michelle 08.10. (Stalwart): the server's search did not find the moved mail yet – „nicht mehr dort“. The new UID comes
     *  from the server's COPYUID answer; here a mail without any Message-ID, so only COPYUID can find it. */
    @Test
    fun undoneByCopyuidWithoutMessageId() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = memoryStore()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { it.getFolder("Trash").create(Folder.HOLDS_MESSAGES) }
        val raw = "From: bernd@beispiel.test\r\nTo: erika@beispiel.test\r\nSubject: Entity-Test 2\r\n\r\nOhne Message-ID.\r\n"
        // Straight to the folder: MailClient.append would save it and so give it a Message-ID.
        mail.store { it.getFolder("INBOX").appendMessages(arrayOf(jakarta.mail.internet.MimeMessage(null as jakarta.mail.Session?, raw.byteInputStream()))) }
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = AppModel(store, backend, background = { it() }, main = { it() }, after = { _, _ -> })
        assertNull(backend.sync())
        val m = store.list(listOf(erika to "INBOX")).single()
        assertNull(m.header.messageId)
        model.trash(m)
        assertEquals(1, mail.headers("Trash").size)
        model.undoMove()
        assertNull(model.undoProblem.value)
        assertNull(model.problem.value)
        assertTrue(mail.headers("Trash").isEmpty())
        assertEquals(listOf("Entity-Test 2"), mail.headers("INBOX").map { it.subject })
    }

    @Test
    fun undoneWhileOffline() {
        val store = memoryStore()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(9), server(9))   // nobody listens: Flugmodus
        store.setMailboxes(erika, listOf(io.github.veritasx1.limail.mail.Mailbox("INBOX", io.github.veritasx1.limail.mail.Mailbox.Role.INBOX, 0, 1),
            io.github.veritasx1.limail.mail.Mailbox("Trash", io.github.veritasx1.limail.mail.Mailbox.Role.TRASH, 0, 0)))
        val header = io.github.veritasx1.limail.mail.Header(uid = 7, messageId = "<behalten@x>", from = "Bernd", fromAddress = "bernd@beispiel.test",
            to = listOf("erika@beispiel.test"), subject = "Doch behalten", date = 1, seen = true, flagged = false, answered = false, size = 1)
        store.putHeaders(erika, "INBOX", listOf(header))
        val model = AppModel(store, PhoneBackend(store, Map(mutableMapOf(erika to "a"))), background = { it() }, main = { it() }, after = { _, _ -> })
        model.trash(store.list(listOf(erika to "INBOX")).single())
        assertEquals(1, store.pending(erika).size)
        assertEquals(1, store.list(listOf(erika to "Trash")).size)
        model.undoMove()
        assertTrue(store.pending(erika).isEmpty())
        assertTrue(store.list(listOf(erika to "Trash")).isEmpty())
        assertEquals(listOf(7L), store.list(listOf(erika to "INBOX")).map { it.header.uid })
    }
}
