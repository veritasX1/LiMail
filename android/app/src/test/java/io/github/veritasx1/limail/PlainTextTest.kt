package io.github.veritasx1.limail

import io.github.veritasx1.limail.ui.linkedText
import io.github.veritasx1.limail.ui.quoteBlocks
import org.junit.Assert.assertEquals
import org.junit.Test

/** Card 1ac0db38: plain text in blocks by quote depth; links found and handed to LiMail's own link handling. */
class PlainTextTest {
    @Test
    fun blocksAndLinks() {
        val text = "Ja, ich komme.\n\nAm 05.10.2026 um 17:40 schrieb Bernd:\n> Wer bringt was mit?\n> > Salat?\n> Siehe www.beispiel.de\nGruß"
        assertEquals(listOf(0 to "Ja, ich komme.\n\nAm 05.10.2026 um 17:40 schrieb Bernd:", 1 to "Wer bringt was mit?", 2 to "Salat?",
            1 to "Siehe www.beispiel.de", 0 to "Gruß"), quoteBlocks(text))
        val opened = mutableListOf<String>()
        val linked = linkedText("Mehr unter https://lisoftware.de/limail/. Oder mailto:erika@limail.test", androidx.compose.ui.graphics.Color.Blue) { opened += it }
        val links = linked.getLinkAnnotations(0, linked.length).map { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag }
        assertEquals(listOf("https://lisoftware.de/limail/", "mailto:erika@limail.test"), links)
    }
}
