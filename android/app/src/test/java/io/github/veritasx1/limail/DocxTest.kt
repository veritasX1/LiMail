package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Docx
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 48c46926: Word read by LiMail itself – twin of test_docx_reader (same invented file from tools/testmaterial.py). */
@RunWith(RobolectricTestRunner::class)
class DocxTest {
    @Test
    fun readsInvitation() {
        val html = Docx.toHtml(javaClass.classLoader!!.getResourceAsStream("einladung.docx")!!.readBytes())
        for (part in listOf("<h1>Einladung zum Herbstfest</h1>", "<b>Samstag, 17. Oktober</b>", "<i>erfundene Testdatei</i>", "<u>bitte nicht antworten</u>",
            "<ul>", "<ol>", "<li>Tombola</li>", "<table>", "<td><p>15:00</p></td>", "src=\"data:image/png;base64,")) assertTrue(part, part in html)
        assertTrue("tracker.example" !in html && "MAKRO" !in html)
        assertTrue("default-src 'none'" in Docx.page(html, "Hinweis", false))
    }

    @Test
    fun hostileFilesAreRefused() {
        fun zipped(name: String, data: String) = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { z -> z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(data.toByteArray()); z.closeEntry() }
        }.toByteArray()
        for (bad in listOf("kein zip".toByteArray(), zipped("word/document.xml", "<!DOCTYPE x [<!ENTITY a \"aaaa\">]><x>&a;</x>"),
            zipped("andere.xml", "<x/>"))) {
            try { Docx.toHtml(bad); fail("angenommen") } catch (e: Docx.NotReadable) { }
        }
    }
}
