package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Sync
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMultipart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Sync from a GreenMail server (invented mails) into the store, and the preview lines. */
@RunWith(RobolectricTestRunner::class)
class SyncTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private val erika = "erika@beispiel.test"
    private val imap = Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika)
    private val smtp = Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika)

    private fun store() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))

    @Test
    fun syncPreviewsFlagsAndDeletions() {
        greenMail.setUser(erika, erika, "geheim")
        val client = MailClient(imap, smtp, "geheim")
        fun send(subject: String, build: (jakarta.mail.internet.MimeMessage) -> Unit) {
            val m = client.newMessage()
            m.setFrom(InternetAddress("newsletter@laden.test", "Gartenladen")); m.setRecipient(Message.RecipientType.TO, InternetAddress(erika))
            m.subject = subject; build(m); client.send(m, null)
        }
        send("Herbstangebote") { m ->
            m.setContent(MimeMultipart("alternative",
                MimeBodyPart().apply { setText("Nur Text", "utf-8") },
                MimeBodyPart().apply { setContent("<html><head><style>p{}</style></head><body><p>Tulpen&nbsp;&amp; Narzissen</p><p>jetzt 20&#37; günstiger</p></body></html>", "text/html; charset=utf-8") }))
        }
        send("Re: Grillfest") { m ->
            m.setText("Ich bringe Salat mit.\n\nAm 4. Okt. 2026 um 10:00 schrieb Erika:\n> Wer bringt was mit?\n", "utf-8")
        }
        send("Rechnung") { m ->
            m.setContent(MimeMultipart(
                MimeBodyPart().apply { setText("Anbei die Rechnung.", "utf-8") },
                MimeBodyPart().apply { setContent(byteArrayOf(37, 80, 68, 70), "application/pdf"); fileName = "rechnung.pdf"; disposition = "attachment" }))
        }
        greenMail.waitForIncomingEmail(5000, 3)

        val store = store()
        val id = store.addAccount("Erika", erika, imap, smtp)
        val account = store.accounts().single()
        val sync = Sync(store) { MailClient(it.imap, it.smtp, "geheim") }
        assertEquals(3, sync.account(account).newMails)
        val list = store.list(listOf(id to "INBOX"))
        assertEquals(3, list.size)
        assertEquals(listOf("Rechnung"), store.search("anbei").map { it.header.subject })
        assertEquals(listOf("Re: Grillfest"), store.search("salat").map { it.header.subject })
        assertTrue("the quote is not in the preview", store.search("bringt").isEmpty())
        assertEquals(listOf("Herbstangebote"), store.search("nur text").map { it.header.subject })

        // Read and deleted on another device: the next sync shows it, and nothing is new.
        client.store { s ->
            val inbox = s.getFolder("INBOX"); inbox.open(Folder.READ_WRITE)
            inbox.messages.first { it.subject == "Herbstangebote" }.setFlag(Flags.Flag.SEEN, true)
            inbox.messages.first { it.subject == "Rechnung" }.setFlag(Flags.Flag.DELETED, true)
            inbox.close(true)
        }
        assertEquals(0, sync.account(account).newMails)
        assertEquals(listOf("Re: Grillfest", "Herbstangebote"), store.list(listOf(id to "INBOX")).map { it.header.subject }.sortedDescending())
        assertEquals(1, store.unread(id, "INBOX"))
        assertTrue(store.search("anbei").isEmpty())
    }

    /** Card 4da1fc23: a sync fetches whole headers only for new mails, takes flags of known ones, and says when the inbox is through. */
    @Test
    fun onlyNewHeadersAndInboxFirst() {
        greenMail.setUser(erika, erika, "geheim")
        val client = MailClient(imap, smtp, "geheim")
        fun send(subject: String) {
            val m = client.newMessage()
            m.setFrom(InternetAddress("erna@beispiel.test", "Erna")); m.setRecipient(Message.RecipientType.TO, InternetAddress(erika))
            m.subject = subject; m.setText("Kurz.", "utf-8"); client.send(m, null)
        }
        send("Eins"); send("Zwei")
        greenMail.waitForIncomingEmail(5000, 2)
        val store = store()
        val id = store.addAccount("Erika", erika, imap, smtp)
        val account = store.accounts().single()
        val sync = Sync(store) { MailClient(it.imap, it.smtp, "geheim") }
        var inboxDone = 0
        assertEquals(2, sync.account(account, onInbox = { inboxDone++ }).newMails)
        assertEquals(1, inboxDone)

        // The first known mail read elsewhere, one new one: only that one comes whole, the flag follows.
        val (states, fresh) = client.changes("INBOX", 200, store.list(listOf(id to "INBOX")).map { it.header.uid }.toSet())
        assertEquals(2, states.size); assertTrue(fresh.isEmpty())
        client.store { s ->
            val inbox = s.getFolder("INBOX"); inbox.open(Folder.READ_WRITE)
            inbox.messages.first { it.subject == "Eins" }.setFlag(Flags.Flag.SEEN, true)
            inbox.close(false)
        }
        send("Drei")
        greenMail.waitForIncomingEmail(5000, 3)
        var unreadAtInbox = -1
        val result = sync.account(account, onInbox = { unreadAtInbox = store.unread(id, "INBOX") })
        assertEquals(1, result.newMails)
        assertEquals(listOf("Drei"), result.newInInbox.map { it.header.subject })
        assertEquals("the new mail and the read flag are there when the inbox is through", 2, unreadAtInbox)
        val list = store.list(listOf(id to "INBOX")).associateBy { it.header.subject }
        assertTrue(list.getValue("Eins").header.seen)
        assertEquals("Kurz.", list.getValue("Drei").preview.trim())
    }

    /** Card 0762c67c: a sync fetches only the new mails whole – older ones still without text come after it by backfill,
     *  a few at a time; the reader's line stays open between mails and opens again after [MailClient.release]. */
    @Test
    fun newTextsFirstThenBackfill() {
        greenMail.setUser(erika, erika, "geheim")
        val client = MailClient(imap, smtp, "geheim")
        fun send(subject: String) {
            val m = client.newMessage()
            m.setFrom(InternetAddress("erna@beispiel.test", "Erna")); m.setRecipient(Message.RecipientType.TO, InternetAddress(erika))
            m.subject = subject; m.setText("Kurz.", "utf-8"); client.send(m, null)
        }
        send("Alt 1"); send("Alt 2"); send("Alt 3")
        greenMail.waitForIncomingEmail(5000, 3)
        val store = store()
        val id = store.addAccount("Erika", erika, imap, smtp)
        val account = store.accounts().single()
        // Known without their text – as after a sync that left them for later.
        store.putHeaders(id, "INBOX", client.headers("INBOX"))
        send("Neu")
        greenMail.waitForIncomingEmail(5000, 4)
        val sync = Sync(store) { MailClient(it.imap, it.smtp, "geheim") }
        assertEquals(1, sync.account(account).newMails)
        val uid = store.list(listOf(id to "INBOX")).associate { it.header.subject to it.header.uid }
        assertEquals("the sync fetched more than the new mail whole", setOf(uid.getValue("Neu")), store.rawUids(id, "INBOX"))
        val reader = MailClient(imap, smtp, "geheim")
        assertEquals(2, reader.held { sync.backfill(account, reader, limit = 2) })
        assertTrue(reader.holding)
        assertEquals(1, reader.held { sync.backfill(account, reader, limit = 2) })
        reader.release()
        assertTrue(!reader.holding)
        assertEquals(0, reader.held { sync.backfill(account, reader, limit = 2) })
        assertEquals(uid.values.toSet(), store.rawUids(id, "INBOX"))
        assertTrue(reader.held { reader.raw("INBOX", uid.getValue("Alt 1")) } != null)
        reader.release()
    }

    /** Card 761bc242 (Michelle 24.10.): „[Gmail]/Entwürfe“ – a name with an umlaut, „Entw&APw-rfe“ on the wire – got no
     *  STATUS from the pipelined round and was opened on every sync. */
    @Test
    fun statusOfMailboxWithUmlaut() {
        greenMail.setUser(erika, erika, "geheim")
        val client = MailClient(imap, smtp, "geheim")
        client.createMailbox("Entwürfe")
        val (boxes, status) = client.overview(listOf("INBOX", "Entwürfe"))
        assertTrue(boxes.any { it.name == "Entwürfe" })
        assertEquals(setOf("INBOX", "Entwürfe"), status.keys)
        assertEquals(setOf("Entwürfe"), client.statuses(listOf("Entwürfe")).keys)
    }

    @Test
    fun bodyPartsAndPreview() {
        val html = "<p>Hallo&nbsp;Welt</p><div>Zweite&#8203; Zeile</div><script>alert(1)</script>"
        assertEquals("Hallo Welt\nZweite​ Zeile", Body.htmlToText(html).trim().lines().filter { it.isNotBlank() }.joinToString("\n"))
        val body = Body("Danke!\n\nOn Oct 4, 2026, at 10:00, Bernd wrote:\n> alt", null, emptyList())
        assertEquals("Danke!", body.preview())
        assertEquals("Le 4 oct. 2026 à 10:00, Bernd a écrit :".let { Body("Merci\n$it\n> vieux", null, emptyList()).preview() }, "Merci")
    }
}
