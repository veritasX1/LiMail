package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.MailClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Card 9e95bde2 (Michelle's broken test mail): nothing goes missing without a word, umlauts in a raw 8-bit header stay. */
class BrokenMailTest {
    @Test
    fun lostPartShowsRawText() {
        val raw = ("Content-Type: multipart/mixed; boundary=\"A\"\r\n\r\n--B\r\nContent-Type: text/plain\r\n\r\nVerlorener Text\r\n" +
            "--A\r\nContent-Type: application/pdf; name=\"x.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERg==\r\n--A--\r\n").toByteArray()
        val b = Body.parse(raw)
        assertTrue(b.raw)
        assertTrue(b.text!!.contains("Verlorener Text"))
        assertEquals(listOf("x.pdf"), b.attachments.map { it.name })
        val ok = Body.parse(("Content-Type: multipart/alternative; boundary=\"X\"\r\n\r\nThis is a multi-part message in MIME format.\r\n" +
            "--X\r\nContent-Type: text/plain\r\n\r\nHallo\r\n--X--\r\n").toByteArray())
        assertTrue(!ok.raw)
        assertEquals("Hallo", ok.text!!.trim())
    }

    @Test
    fun eightBitHeaders() {
        // Header lines hold raw bytes one char each (ISO-8859-1): Latin-1 bytes, UTF-8 bytes, clean ASCII.
        assertEquals("Kaputte Testmail äöü", MailClient.eightBit(String(byteArrayOf(*"Kaputte Testmail ".toByteArray(), 0xe4.toByte(), 0xf6.toByte(), 0xfc.toByte()), Charsets.ISO_8859_1)))
        assertEquals("Grüße aus Köln", MailClient.eightBit(String("Grüße aus Köln".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)))
        assertNull(MailClient.eightBit("=?utf-8?q?Gr=C3=BC=C3=9Fe?="))   // nothing to mend: Jakarta decodes it as always
    }

    /** Michelle 07.10.: a 49-byte file in base64 („==“ at the end) is 49 bytes in the tile too, as in the preview. */
    @Test
    fun smallAttachmentSizeIsExact() {
        val file = "Einkaufsliste (erfunden)\n- Brot\n- Äpfel\n- Käse\n".toByteArray()
        val b64 = java.util.Base64.getMimeEncoder().encodeToString(file)
        val raw = ("Content-Type: multipart/mixed; boundary=\"A\"\r\n\r\n--A\r\nContent-Type: text/plain\r\n\r\nHallo\r\n" +
            "--A\r\nContent-Type: text/plain; name=\"einkaufsliste.txt\"\r\nContent-Disposition: attachment; filename=\"einkaufsliste.txt\"\r\n" +
            "Content-Transfer-Encoding: base64\r\n\r\n$b64\r\n--A--\r\n").toByteArray()
        assertEquals(file.size, Body.parse(raw).attachments.single().size)
    }
}
