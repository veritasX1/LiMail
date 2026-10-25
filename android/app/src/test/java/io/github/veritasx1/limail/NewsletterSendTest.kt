package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Newsletter
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import jakarta.mail.Folder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Newsletter-Werkstatt end to end on the phone (card d716bc38): one by one with first names, Bcc, unsubscribing by answer. */
@RunWith(RobolectricTestRunner::class)
class NewsletterSendTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    @Test fun sendAndUnsubscribe() {
        val dir = listOf(File("../../shared/newsletter"), File("../shared/newsletter")).first { it.exists() }
        Newsletter.load(File(dir, "vorlagen.json").readText())
        for (u in listOf("erna", "erika", "bernd")) greenMail.setUser("$u@limail.test", "$u@limail.test", "pw")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = { port: Int -> Server("127.0.0.1", port, Security.PLAIN, "erna@limail.test") }
        val id = store.addAccount("Erna Vorstand", "erna@limail.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "pw").store { it.getFolder("Gesendet").create(Folder.HOLDS_MESSAGES) }
        val backend = PhoneBackend(store, Map().apply { setPassword(id, "pw") })
        val model = AppModel(store, backend, background = { it() }, main = { it() })
        backend.sync()
        val group = Newsletter.Group.new("Mitglieder").withText("Erika Beispiel <erika@limail.test>, bernd@limail.test").first.copy(anrede = "ihr Lieben")
        model.saveGroup(group)
        val doc = model.newNewsletter("verein")
        assertEquals(2, model.sendNewsletter(doc, group, store.accounts().single()))
        greenMail.waitForIncomingEmail(5000, 2)
        // GreenMail counts the record put into "Gesendet" (APPEND) as received too: only real deliveries here.
        val delivered = greenMail.receivedMessages.filter { it.getHeader("X-LiMail-Einzeln") == null }
        val texts = delivered.associate { m -> (m.allRecipients.first() as jakarta.mail.internet.InternetAddress).address to GreenMailUtil.getWholeMessage(m) }
        assertTrue(texts.getValue("erika@limail.test").contains("Hallo Erika"))
        assertTrue(texts.getValue("bernd@limail.test").contains("Hallo ihr Lieben"))
        assertTrue(texts.values.all { it.contains("List-Unsubscribe: <mailto:erna@limail.test?subject=Abmelden") && it.contains("Precedence: bulk") })
        assertTrue(store.outbox().isEmpty())
        // Card bc500c51 (Olaf 07.10.): "Gesendet" holds one record – everyone in To, the group, the general greeting; nobody got it.
        assertEquals(2, delivered.size)
        assertEquals(1, greenMail.receivedMessages.size - delivered.size)   // the record: in "Gesendet", sent to nobody
        val record = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "pw").store { s ->
            val f = s.getFolder("Gesendet"); f.open(Folder.READ_ONLY)
            try { f.messages.map { m -> java.io.ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray() } } finally { f.close(false) }
        }
        assertEquals(1, record.size)
        val parsed = io.github.veritasx1.limail.mail.Body.parse(record.single())
        assertEquals("Mitglieder", parsed.singly)
        assertTrue(parsed.unsubscribe.isEmpty())   // one's own record: no „Abmelden“
        val raw = String(record.single(), Charsets.UTF_8)
        assertTrue(raw.contains("erika@limail.test") && raw.contains("bernd@limail.test") && raw.contains("Hallo ihr Lieben"))
        // Bernd answers "Abmelden: …": after the next sync he is off the list; Bcc to the rest leaves no trace of names.
        MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, "bernd@limail.test"), Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, "bernd@limail.test"), "pw").let { b ->
            b.send(b.newMessage().apply {
                setFrom(jakarta.mail.internet.InternetAddress("bernd@limail.test")); setRecipients(jakarta.mail.Message.RecipientType.TO, "erna@limail.test")
                subject = "Abmelden: Vereinsnachrichten"; setText("Bitte nehmt mich aus der Liste.", "utf-8")
            }, null)
        }
        greenMail.waitForIncomingEmail(5000, 3)
        backend.sync()
        val after = model.groups().single()
        assertEquals(listOf("erika@limail.test"), after.active.map { it.adresse })
        assertEquals(1, model.sendNewsletter(doc.copy(einzeln = false), after, store.accounts().single()))
        greenMail.waitForIncomingEmail(5000, 5)
        val bcc = GreenMailUtil.getWholeMessage(greenMail.receivedMessages.last())
        assertFalse(bcc.contains("erika@limail.test") && bcc.contains("Bcc:"))
    }
}
