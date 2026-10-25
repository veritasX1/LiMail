package io.github.veritasx1.limail

import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Moving, the trash and flags on the server (card 8d6cb793, f19f122a) – invented mails. */
class OrganizeTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    @Test
    fun moveTrashDeleteFlag() {
        val erika = "erika@beispiel.test"
        greenMail.setUser(erika, erika, "a")
        val mail = MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika),
            Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika), "a")
        mail.store { s -> listOf("Papierkorb", "Rezepte").forEach { s.getFolder(it).create(Folder.HOLDS_MESSAGES) } }
        for (subject in listOf("Apfelkuchen", "Werbung für Socken")) {
            mail.send(mail.newMessage().apply {
                setFrom(InternetAddress(erika)); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); this.subject = subject; setText("…", "utf-8")
            }, null)
        }
        greenMail.waitForIncomingEmail(5000, 2)
        val inbox = mail.headers("INBOX").associateBy { it.subject }

        mail.move("INBOX", inbox.getValue("Apfelkuchen").uid, "Rezepte")
        mail.move("INBOX", inbox.getValue("Werbung für Socken").uid, "Papierkorb")
        assertTrue(mail.headers("INBOX").isEmpty())
        assertEquals(listOf("Apfelkuchen"), mail.headers("Rezepte").map { it.subject })
        val trashed = mail.headers("Papierkorb").single()

        mail.setFlag("Rezepte", mail.headers("Rezepte").single().uid, Flags.Flag.FLAGGED, true)
        assertTrue(mail.headers("Rezepte").single().flagged)

        mail.delete("Papierkorb", trashed.uid)  // from the trash: gone for good
        assertTrue(mail.headers("Papierkorb").isEmpty())
    }

    /** "Postfach bearbeiten" (card 7592e633): renaming and deleting land on the server, the mails move along. */
    @Test
    fun renameAndDeleteMailbox() {
        val erika = "erika@beispiel.test"
        greenMail.setUser(erika, erika, "a")
        val mail = MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika),
            Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika), "a")
        mail.createMailbox("Verein Grün")
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress(erika)); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); subject = "Mitglieder"; setText("…", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 1)
        mail.move("INBOX", mail.headers("INBOX").single().uid, "Verein Grün")

        assertEquals("Verein Süd", mail.renameMailbox("Verein Grün", "Verein Süd"))
        val names = mail.mailboxes().map { it.name }
        assertTrue("Verein Süd" in names && "Verein Grün" !in names)
        assertEquals(listOf("Mitglieder"), mail.headers("Verein Süd").map { it.subject })

        mail.deleteMailbox("Verein Süd")
        assertTrue("Verein Süd" !in mail.mailboxes().map { it.name })
    }

    /** Cc and "has attachments" come with the list (BODYSTRUCTURE), without loading the mails. */
    @Test
    fun ccAndAttachments() {
        val erika = "erika@beispiel.test"
        greenMail.setUser(erika, erika, "a")
        val mail = MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika),
            Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika), "a")
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("carla@beispiel.test"))
            setRecipient(Message.RecipientType.CC, InternetAddress(erika)); subject = "Rezept anbei"
            setContent(jakarta.mail.internet.MimeMultipart().apply {
                addBodyPart(jakarta.mail.internet.MimeBodyPart().apply { setText("Hier das Rezept.", "utf-8") })
                addBodyPart(jakarta.mail.internet.MimeBodyPart().apply {
                    setContent("Mehl, Zucker, Äpfel".toByteArray(), "application/octet-stream"); fileName = "apfelkuchen.txt"; disposition = "attachment"
                })
            })
        }, null)
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); subject = "Nur Text"; setText("Hallo", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 2)
        val headers = mail.headers("INBOX").associateBy { it.subject }
        assertTrue(headers.getValue("Rezept anbei").attachments)
        assertEquals(listOf(erika), headers.getValue("Rezept anbei").cc)
        assertEquals(false, headers.getValue("Nur Text").attachments)
    }

    /** Flag colours as Apple stores them ($MailFlagBit0–2): set blue (4), read back as blue. */
    @Test
    fun flagColour() {
        val erika = "erika@beispiel.test"
        greenMail.setUser(erika, erika, "a")
        val mail = MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika),
            Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika), "a")
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress(erika)); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); subject = "Steuer"; setText("…", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 1)
        val uid = mail.headers("INBOX").single().uid
        mail.setFlagColor("INBOX", uid, 4)
        val h = mail.headers("INBOX").single()
        assertTrue(h.flagged)
        assertEquals(4, h.flagColor)
        mail.setFlagColor("INBOX", uid, 3)
        assertEquals(3, mail.headers("INBOX").single().flagColor)
        // Unflagged: the colour goes too, so the next flag does not bring back an old one (card 97fb02dd).
        mail.setFlag("INBOX", uid, jakarta.mail.Flags.Flag.FLAGGED, false)
        mail.headers("INBOX").single().let { assertTrue(!it.flagged); assertEquals(0, it.flagColor) }
    }
}
