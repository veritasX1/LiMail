package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Body
import jakarta.mail.Session
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Properties

/** Card 901ef362: attachments come out of the mail already on the phone, byte for byte, with a sensible size. */
class BodyAttachmentTest {
    @Test
    fun bytesAndSize() {
        val file = ByteArray(30_000) { (it % 251).toByte() }  // invented content
        val message = MimeMessage(Session.getInstance(Properties())).apply {
            subject = "Ausleihliste"
            setContent(MimeMultipart().apply {
                addBodyPart(MimeBodyPart().apply { setText("Anbei die Liste.", "utf-8") })
                addBodyPart(MimeBodyPart().apply {
                    setContent(file, "application/pdf"); fileName = "Ausleihliste.pdf"; disposition = "attachment"; setHeader("Content-Transfer-Encoding", "base64")
                })
            })
            saveChanges()
        }
        val raw = java.io.ByteArrayOutputStream().also { message.writeTo(it) }.toByteArray()
        val body = Body.parse(raw)
        assertEquals("Ausleihliste.pdf", body.attachments.single().name)
        assertEquals("application/pdf", body.attachments.single().type)
        assertArrayEquals(file, body.bytes(0))
        // Roughly the file's size, not the 4/3 bigger base64 text.
        assertEquals(30_000.0, body.attachments.single().size.toDouble(), 1_500.0)
    }

    /** A broken mail is shown as its raw text – never "could not be loaded". */
    @Test
    fun brokenMailStillReadable() {
        val raw = "From: x\r\nContent-Type: multipart/mixed; boundary=\"nie-da\"\r\n\r\nHallo Erika, das Treffen ist um 10 Uhr.\r\n".toByteArray()
        val body = Body.parse(raw)
        org.junit.Assert.assertTrue(body.raw)
        org.junit.Assert.assertTrue(body.text!!.contains("Treffen ist um 10 Uhr"))
    }

    /** Mailing lists: both unsubscribe ways and One-Click are recognised. */
    @Test
    fun listUnsubscribe() {
        val raw = ("From: news@shop.beispiel.test\r\nList-Unsubscribe: <mailto:ab@shop.beispiel.test?subject=weg>, <https://shop.beispiel.test/ab?id=7>\r\n" +
            "List-Unsubscribe-Post: List-Unsubscribe=One-Click\r\nContent-Type: text/plain\r\n\r\nAngebote\r\n").toByteArray()
        val body = Body.parse(raw)
        assertEquals(listOf("mailto:ab@shop.beispiel.test?subject=weg", "https://shop.beispiel.test/ab?id=7"), body.unsubscribe)
        org.junit.Assert.assertTrue(body.oneClick)
    }
}
