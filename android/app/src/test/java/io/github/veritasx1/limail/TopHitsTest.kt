package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Card 9d60c389: „Top-Treffer“ like Ubuntu and the Mac – word start in sender or subject, at most three, only beyond three hits. */
class TopHitsTest {
    private fun mail(uid: Long, from: String, subject: String) =
        Stored(1, "INBOX", Header(uid, "<$uid@x>", from, "${from.lowercase().replace(' ', '.')}@beispiel.test", emptyList(), subject, 0, true, false, false, 1), "")

    @Test
    fun topHits() {
        val found = listOf(mail(1, "Gärtnerei", "Rechnung Oktober"), mail(2, "Bernd", "Re: deine Rechnung"), mail(3, "Erna", "Kuchen"),
            mail(4, "Stadtwerke", "Ihre Rechnung"), mail(5, "Lisa", "Vorrechnung"))
        val search = AppModel.Search(null, text = "rechnung")
        assertEquals(listOf(1L, 2L, 4L), topHits(search, found).map { it.header.uid })   // „Vorrechnung“: not at a word start
        assertEquals(emptyList<Stored>(), topHits(search, found.take(3)))               // three or fewer: no section
    }

    private fun topHits(s: AppModel.Search, found: List<Stored>) = io.github.veritasx1.limail.ui.topHitsOf(s.text, found)
}
