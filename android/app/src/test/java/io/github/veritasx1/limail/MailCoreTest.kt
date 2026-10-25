package io.github.veritasx1.limail

import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.mail.Discovery
import io.github.veritasx1.limail.mail.LoginFailed
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.mail.ServerSettings
import jakarta.mail.Flags
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The mail core against GreenMail – a server inside the test with invented mails, never real ones. */
class MailCoreTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private val erika = "erika@beispiel.test"
    private val bernd = "bernd@beispiel.test"

    private fun client(user: String = erika, password: String = "geheim") = MailClient(
        Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, user),
        Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, user),
        password,
    )

    @Test
    fun signInListAndRead() {
        greenMail.setUser(erika, erika, "geheim")
        greenMail.setUser(bernd, bernd, "auch")
        val sender = client(bernd, "auch")
        for (i in 1..3) {
            val m = sender.newMessage()
            m.setFrom(InternetAddress(bernd, "Bernd Beispiel"))
            m.setRecipient(Message.RecipientType.TO, InternetAddress(erika))
            m.subject = "Gruß Nummer $i"
            m.setText("Hallo Erika, das ist Mail $i.", "utf-8")
            m.sentDate = java.util.Date(1_790_000_000_000L + i * 60_000L)
            sender.send(m, sentMailbox = null)
        }
        greenMail.waitForIncomingEmail(5000, 3)

        val mail = client()
        mail.verify()
        val boxes = mail.mailboxes()
        assertEquals(Mailbox.Role.INBOX, boxes.single { it.name == "INBOX" }.role)
        assertEquals(3, boxes.single { it.name == "INBOX" }.unread)

        val headers = mail.headers("INBOX")
        assertEquals(listOf("Gruß Nummer 3", "Gruß Nummer 2", "Gruß Nummer 1"), headers.map { it.subject })
        assertEquals("Bernd Beispiel", headers.first().from)
        assertEquals(bernd, headers.first().fromAddress)
        assertTrue(headers.none { it.seen })

        mail.setFlag("INBOX", headers.first().uid, Flags.Flag.SEEN, true)
        mail.setFlag("INBOX", headers.first().uid, Flags.Flag.FLAGGED, true)
        val again = mail.headers("INBOX").first()
        assertTrue(again.seen && again.flagged)
        assertEquals(2, mail.mailboxes().single { it.name == "INBOX" }.unread)

        val raw = String(mail.raw("INBOX", headers.last().uid)!!)
        assertTrue(raw.contains("Gruß Nummer 1") || raw.contains("=?"))
    }

    @Test(expected = LoginFailed::class)
    fun wrongPasswordSaysSo() {
        greenMail.setUser(erika, erika, "geheim")
        client(password = "falsch").verify()
    }

    @Test
    fun sentCopyLandsInSent() {
        greenMail.setUser(erika, erika, "geheim")
        val mail = client()
        mail.store { it.getFolder("Gesendet").create(jakarta.mail.Folder.HOLDS_MESSAGES) }
        val m = mail.newMessage()
        m.setFrom(InternetAddress(erika)); m.setRecipient(Message.RecipientType.TO, InternetAddress(erika))
        m.subject = "An mich selbst"; m.setText("Notiz", "utf-8")
        mail.send(m, sentMailbox = "Gesendet")
        val sent = mail.headers("Gesendet").single()
        assertEquals("An mich selbst", sent.subject)
        assertTrue(sent.seen)
        assertEquals(Mailbox.Role.SENT, mail.mailboxes().single { it.name == "Gesendet" }.role)
    }

    @Test
    fun builtInProvidersAskNobody() {
        val nobody = Discovery(fetch = { error("no network for $it") }, mx = { error("no DNS") }, srv = { error("no DNS") })
        val gmx = nobody.find("erna@gmx.de")!!
        assertEquals("imap.gmx.net", gmx.imap.host)
        assertEquals(Security.STARTTLS, gmx.smtp.security)
        assertEquals(ServerSettings.Source.BUILT_IN, gmx.source)
        assertTrue(nobody.find("erna@gmail.com")!!.appPassword)
        assertTrue(nobody.find("erna@hotmail.de")!!.oauthOnly)
        assertNull(Discovery(fetch = { null }, mx = { emptyList() }, srv = { emptyList() }).find("keine-adresse"))
    }

    @Test
    fun ownDomainAtKnownHostViaMx() {
        val d = Discovery(fetch = { null }, mx = { listOf("mx00.kundenserver.de.") }, srv = { emptyList() })
        val s = d.find("info@familie-beispiel.de")!!
        assertEquals("imap.ionos.de", s.imap.host)
        assertEquals("info@familie-beispiel.de", s.imap.username)
        assertEquals(ServerSettings.Source.MX, s.source)
    }

    @Test
    fun autoconfigOfTheDomainItself() {
        val xml = """<?xml version="1.0"?>
            <clientConfig version="1.1"><emailProvider id="beispiel.test">
              <incomingServer type="pop3"><hostname>pop.beispiel.test</hostname><port>995</port><socketType>SSL</socketType></incomingServer>
              <incomingServer type="imap"><hostname>plain.beispiel.test</hostname><port>143</port><socketType>plain</socketType></incomingServer>
              <incomingServer type="imap"><hostname>imap.%EMAILDOMAIN%</hostname><port>993</port><socketType>SSL</socketType><username>%EMAILLOCALPART%</username></incomingServer>
              <outgoingServer type="smtp"><hostname>smtp.beispiel.test</hostname><port>587</port><socketType>STARTTLS</socketType><username>%EMAILADDRESS%</username></outgoingServer>
            </emailProvider></clientConfig>"""
        val asked = mutableListOf<String>()
        val d = Discovery(fetch = { url -> asked += url; if (url.startsWith("https://autoconfig.beispiel.test/")) xml else null },
            mx = { emptyList() }, srv = { emptyList() })
        val s = d.find("erika@beispiel.test")!!
        assertEquals(Server("imap.beispiel.test", 993, Security.SSL, "erika"), s.imap)
        assertEquals(Server("smtp.beispiel.test", 587, Security.STARTTLS, "erika@beispiel.test"), s.smtp)
        assertTrue("only the domain itself is asked", asked.all { "beispiel.test" in it.substringBefore('?') })
    }

    @Test
    fun srvRecords() {
        val d = Discovery(fetch = { null }, mx = { emptyList() }, srv = { name ->
            when (name) {
                "_imaps._tcp.beispiel.test" -> listOf("mail.beispiel.test." to 993)
                "_submission._tcp.beispiel.test" -> listOf("mail.beispiel.test." to 587)
                else -> emptyList()
            }
        })
        val s = d.find("erika@beispiel.test")!!
        assertEquals(Server("mail.beispiel.test", 993, Security.SSL, "erika@beispiel.test"), s.imap)
        assertEquals(Security.STARTTLS, s.smtp.security)
    }

    @Test
    fun mailboxRolesByNameAndAttribute() {
        assertEquals(Mailbox.Role.SENT, MailClient.role("Ordner.Gesendet", emptySet()))
        assertEquals(Mailbox.Role.TRASH, MailClient.role("[Gmail]/Papierkorb", setOf("\\Trash")))
        assertEquals(Mailbox.Role.JUNK, MailClient.role("Spam", emptySet()))
        assertEquals(Mailbox.Role.OTHER, MailClient.role("Rechnungen", emptySet()))
    }
}
