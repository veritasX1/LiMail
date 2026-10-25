package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.data.Sync
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Draft
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Folder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Writing and replying end to end against GreenMail (invented people): delivered, copy in "Gesendet",
 *  the answered mail marked, and the reply carries In-Reply-To. */
@RunWith(RobolectricTestRunner::class)
class SendTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    private fun server(user: String, port: Int) = Server("127.0.0.1", port, Security.PLAIN, user)

    @Test
    fun sendAndReply() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        greenMail.setUser("bernd@beispiel.test", "bernd@beispiel.test", "b")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika Beispiel", "erika@beispiel.test", server("erika@beispiel.test", ServerSetupTest.IMAP.port),
            server("erika@beispiel.test", ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        MailClient(server("erika@beispiel.test", ServerSetupTest.IMAP.port), server("erika@beispiel.test", ServerSetupTest.SMTP.port), "a")
            .store { it.getFolder("Gesendet").create(Folder.HOLDS_MESSAGES) }
        val backend = PhoneBackend(store, passwords)
        val sync = Sync(store) { MailClient(it.imap, it.smtp, passwords.password(it.id)!!) }
        sync.account(store.accounts().single())
        assertEquals(Mailbox.Role.SENT, store.mailboxes(erika).single { it.name == "Gesendet" }.role)

        // A new mail to Bernd.
        assertNull(backend.send(Draft(erika, to = "Bernd <bernd@beispiel.test>", subject = "Grillfest", text = "Kommst du am Samstag?")))
        greenMail.waitForIncomingEmail(5000, 1)
        val bernd = MailClient(server("bernd@beispiel.test", ServerSetupTest.IMAP.port), server("bernd@beispiel.test", ServerSetupTest.SMTP.port), "b")
        val received = bernd.headers("INBOX").single()
        assertEquals("Erika Beispiel", received.from)
        assertEquals("Grillfest", received.subject)

        // Bernd answers; Erika syncs, replies to the answer.
        val m = bernd.newMessage().apply {
            setFrom(jakarta.mail.internet.InternetAddress("bernd@beispiel.test", "Bernd Beispiel"))
            setRecipients(jakarta.mail.Message.RecipientType.TO, "erika@beispiel.test")
            subject = "Re: Grillfest"; setText("Ja, ich komme.", "utf-8")
        }
        bernd.send(m, null)
        greenMail.waitForIncomingEmail(5000, 2)
        sync.account(store.accounts().single())
        val answer = store.list(listOf(erika to "INBOX")).single()
        val body = Body.parse(MailClient(store.accounts().single().imap, store.accounts().single().smtp, "a").raw("INBOX", answer.header.uid)!!)
        val reply = Draft.reply(answer, body, "erika@beispiel.test").let { it.copy(text = "Prima!" + it.text) }
        assertNull(backend.send(reply))
        greenMail.waitForIncomingEmail(5000, 3)

        val last = greenMail.getReceivedMessagesForDomain("bernd@beispiel.test").last()
        assertEquals("Re: Grillfest", last.subject)
        assertEquals(answer.header.messageId, last.getHeader("In-Reply-To")?.single())
        assertTrue((last.content as String).contains("> Ja, ich komme."))
        // Copies in "Gesendet", and the answered mail is marked.
        sync.account(store.accounts().single())
        assertEquals(listOf("Re: Grillfest", "Grillfest"), store.list(listOf(erika to "Gesendet")).map { it.header.subject })
        assertTrue(store.list(listOf(erika to "INBOX")).single().header.answered)
        // Card ba83cec1: forwarded too – \$Forwarded on the server like Apple, the reply arrow stays (both bits).
        val forward = Draft.forward(store.list(listOf(erika to "INBOX")).single(), body).copy(to = "bernd@beispiel.test")
        assertEquals(answer.header.uid, io.github.veritasx1.limail.data.DraftJson.decode(io.github.veritasx1.limail.data.DraftJson.encode(forward))!!.forwards!!.header.uid)
        assertNull(backend.send(forward))
        greenMail.waitForIncomingEmail(5000, 4)
        sync.account(store.accounts().single())
        store.list(listOf(erika to "INBOX")).single().header.let { assertTrue(it.answered && it.forwarded) }
        // Konversationen: Bernd's answer and Erika's reply to it (from "Gesendet") are one conversation.
        val thread = store.list(listOf(erika to "INBOX")).single().header.thread!!
        assertEquals(listOf("Re: Grillfest", "Re: Grillfest"), store.conversation(erika, thread).map { it.header.subject })
        // Both reach the server within one second, and INTERNALDATE knows only seconds: which comes first is not fixed.
        assertEquals(setOf("INBOX", "Gesendet"), store.conversation(erika, thread).map { it.mailbox }.toSet())
    }

    /** Entwürfe: saved into the drafts mailbox, a second save replaces the first, sending removes it. */
    @Test
    fun draftsSavedReplacedAndGoneAfterSending() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        greenMail.setUser("bernd@beispiel.test", "bernd@beispiel.test", "b")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika Beispiel", "erika@beispiel.test", server("erika@beispiel.test", ServerSetupTest.IMAP.port),
            server("erika@beispiel.test", ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        MailClient(server("erika@beispiel.test", ServerSetupTest.IMAP.port), server("erika@beispiel.test", ServerSetupTest.SMTP.port), "a")
            .store { s -> listOf("Entwürfe", "Gesendet").forEach { s.getFolder(it).create(Folder.HOLDS_MESSAGES) } }
        val backend = PhoneBackend(store, passwords)
        val sync = Sync(store) { MailClient(it.imap, it.smtp, passwords.password(it.id)!!) }
        sync.account(store.accounts().single())

        // Half-typed address: still saved.
        assertNull(backend.saveDraft(Draft(erika, to = "bernd@beispiel.test, kar", subject = "Einkaufsliste", text = "Milch")))
        sync.account(store.accounts().single())
        val first = store.list(listOf(erika to "Entwürfe")).single()
        assertEquals("Einkaufsliste", first.header.subject)

        // Saving again replaces the first copy (also on the phone: the older UID is gone after the sync).
        assertNull(backend.saveDraft(Draft(erika, to = "bernd@beispiel.test", subject = "Einkaufsliste", text = "Milch, Eier", saved = first)))
        sync.account(store.accounts().single())
        val second = store.list(listOf(erika to "Entwürfe")).single()
        assertTrue(second.header.uid != first.header.uid)

        // Sent: the draft is gone, the mail arrived.
        assertNull(backend.send(Draft(erika, to = "bernd@beispiel.test", subject = "Einkaufsliste", text = "Milch, Eier, Brot", saved = second)))
        greenMail.waitForIncomingEmail(5000, 1)
        sync.account(store.accounts().single())
        assertTrue(store.list(listOf(erika to "Entwürfe")).isEmpty())
        val bernd = MailClient(server("bernd@beispiel.test", ServerSetupTest.IMAP.port), server("bernd@beispiel.test", ServerSetupTest.SMTP.port), "b")
        assertEquals(listOf("Einkaufsliste"), bernd.headers("INBOX").map { it.subject })
    }

    /** No server reachable: send says "try later" (NoConnection) instead of failing – the Postausgang keeps the mail. */
    @Test
    fun unreachableServerMeansNoConnection() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        // Port 9 on this machine: nothing listens there.
        val erika = store.addAccount("Erika Beispiel", "erika@beispiel.test", server("erika@beispiel.test", 9), server("erika@beispiel.test", 9))
        passwords.setPassword(erika, "a")
        val backend = PhoneBackend(store, passwords)
        try {
            backend.send(Draft(erika, to = "bernd@beispiel.test", subject = "Hallo", text = "…"))
            org.junit.Assert.fail("expected NoConnection")
        } catch (e: io.github.veritasx1.limail.mail.NoConnection) {
            // expected
        }
        store.queue(erika, io.github.veritasx1.limail.data.DraftJson.encode(Draft(erika, to = "bernd@beispiel.test", subject = "Hallo")))
        assertEquals(false, io.github.veritasx1.limail.data.Outbox.flush(store, backend))
        assertEquals(1, store.outbox().size)  // still waiting, nothing lost
    }

    /** Anhängen: the file arrives byte for byte, named as attached; afterwards its waiting copy is gone. */
    @Test
    fun attachmentArrives() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        greenMail.setUser("bernd@beispiel.test", "bernd@beispiel.test", "b")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika Beispiel", "erika@beispiel.test", server("erika@beispiel.test", ServerSetupTest.IMAP.port),
            server("erika@beispiel.test", ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        val photo = ByteArray(50_000) { (it * 7 % 256).toByte() }  // invented bytes, no real photo
        store.putAttachment("f1", photo)
        val draft = Draft(erika, to = "bernd@beispiel.test", subject = "Foto vom Ausflug", text = "Anbei!",
            files = listOf(Draft.Attached("f1", "Schwan am See.jpg", "image/jpeg", photo.size)))
        assertNull(PhoneBackend(store, passwords).send(draft))
        greenMail.waitForIncomingEmail(5000, 1)
        val bernd = MailClient(server("bernd@beispiel.test", ServerSetupTest.IMAP.port), server("bernd@beispiel.test", ServerSetupTest.SMTP.port), "b")
        val received = Body.parse(bernd.raw("INBOX", bernd.headers("INBOX").single().uid)!!)
        assertEquals("Anbei!", received.text?.trim())
        assertEquals("Schwan am See.jpg", received.attachments.single().name)
        org.junit.Assert.assertArrayEquals(photo, received.bytes(0))
        assertNull(store.attachment("f1"))
    }

    /** Formatieren: a formatted mail leaves as text + HTML (multipart/alternative). */
    @Test
    fun formattedMailHasTextAndHtml() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        greenMail.setUser("bernd@beispiel.test", "bernd@beispiel.test", "b")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server("erika@beispiel.test", ServerSetupTest.IMAP.port), server("erika@beispiel.test", ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        assertNull(PhoneBackend(store, passwords).send(Draft(erika, to = "bernd@beispiel.test", subject = "Einkauf",
            text = "Bitte Milch mitbringen", html = "<p>Bitte <b>Milch</b> mitbringen</p>")))
        greenMail.waitForIncomingEmail(5000, 1)
        val bernd = MailClient(server("bernd@beispiel.test", ServerSetupTest.IMAP.port), server("bernd@beispiel.test", ServerSetupTest.SMTP.port), "b")
        val body = Body.parse(bernd.raw("INBOX", bernd.headers("INBOX").single().uid)!!)
        assertEquals("Bitte Milch mitbringen", body.text?.trim())
        assertTrue(body.html!!.contains("<b>Milch</b>"))
    }
}
