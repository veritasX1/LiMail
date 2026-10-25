package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Newsletter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Newsletter-Werkstatt (card d716bc38): the phone makes exactly the HTML and text the Ubuntu app made (shared/newsletter/beispiel-*). */
@RunWith(RobolectricTestRunner::class)
class NewsletterTest {
    private val dir = listOf(File("../../shared/newsletter"), File("../shared/newsletter")).first { it.exists() }

    init { Newsletter.load(File(dir, "vorlagen.json").readText()) }

    @Test fun everyTemplateMatchesTheUbuntuApp() {
        assertEquals(10, Newsletter.templates.size)
        for (t in Newsletter.templates) {
            val doc = Newsletter.new(t.id, id = "beispiel").let {
                it.copy(bausteine = it.bausteine + Newsletter.Block("bild", text = "Ein Bild & seine <Bildunterschrift>", bild = "bild-1", alt = "Beispielbild"))
            }
            val ctx = Newsletter.Context(vorname = "Erika", absenderName = "Erna Beispiel", absenderAdresse = "erna@beispiel.de", gruppe = "Freundeskreis",
                abmelden = Newsletter.unsubscribeLink("erna@beispiel.de", doc.titel), bilder = mapOf("bild-1" to "cid:bild-1@limail"))
            val (html, text) = Newsletter.render(doc, ctx)
            assertEquals(t.id, File(dir, "beispiel-${t.id}.html").readText(), html)
            assertEquals(t.id, File(dir, "beispiel-${t.id}.txt").readText(), text)
        }
    }

    @Test fun nothingPhonesHome() {
        val doc = Newsletter.new("it").copy(bausteine = listOf(Newsletter.Block("knopf", "Böse", "javascript:alert(1)"),
            Newsletter.Block("text", "<script>x</script>")))
        val (html, _) = Newsletter.render(doc, Newsletter.Context())
        assertFalse(html.contains("javascript:") || html.contains("<script>") || html.contains("http://") && !html.contains("https://"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertEquals("Erika", Newsletter.firstName("Beispiel, Erika"))
        assertEquals("", Newsletter.firstName("erika@beispiel.de"))
        val round = Newsletter.Doc.fromJson(doc.toJson())
        assertEquals(doc, round)
    }
}
