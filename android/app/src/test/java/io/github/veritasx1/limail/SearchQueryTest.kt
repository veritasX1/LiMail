package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.SearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Card f9219d89 (Olaf: „besser als Apple“): UND/ODER/NICHT, header fields, quotes, a date range – the same cases as
 *  Ubuntu's test_suche_und_oder_nicht_kopfzeilen_datum. Invented mails only. */
class SearchQueryTest {
    private fun day(d: Int, m: Int) = LocalDate.of(2023, m, d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun h(from: String, to: String, subject: String, date: Long) = Header(1, null, from, from.substringBefore(' ').lowercase() + "@x",
        listOf(to), subject, date, true, false, false, 1)
    private val mails = listOf(
        h("Anne Riemann", "user@x", "Yosemite und Yellowstone", day(5, 4)),
        h("Anne Riemann", "user@x", "Yosemite Yellowstone Teton", day(6, 4)),
        h("Bernd Beispiel", "anne@x", "Yosemite Fotos", day(1, 5)),
        h("Carla Probe", "user@x", "Herbst fest im Verein", day(20, 4)))

    private fun found(text: String) = SearchQuery.parse(text).let { q -> mails.filter { q.matches(it, "") }.map { it.subject }.sorted() }

    @Test
    fun operatorsFieldsQuotesDates() {
        assertEquals(listOf("Yosemite und Yellowstone"), found("yosemite UND yellowstone NICHT teton"))
        assertEquals(listOf("Yosemite und Yellowstone"), found("yosemite yellowstone -teton"))
        assertEquals(listOf("Yosemite Fotos", "Yosemite Yellowstone Teton"), found("teton ODER fotos"))
        assertEquals(listOf("Yosemite und Yellowstone"), found("von: „Anne Riemann“ NICHT teton"))
        assertEquals(listOf("Yosemite Fotos"), found("an: anne"))
        assertEquals(listOf("Herbst fest im Verein"), found("betreff:\"herbst fest\""))
        assertEquals(listOf("Yosemite Yellowstone Teton", "Yosemite und Yellowstone"), found("02.04.23 bis 19.04.23"))
        assertEquals(listOf("Yosemite und Yellowstone"), found("yosemite 02.04.23 bis 19.04.23 NICHT teton"))
        assertEquals(listOf("yosemite"), SearchQuery.parse("yosemite NICHT teton").words())
        assertFalse(SearchQuery.parse("yosemite fotos").advanced)   // plain words: the index alone, as before
        assertFalse(SearchQuery.parse("Hinweis: morgen").advanced)
        assertTrue(SearchQuery.parse("vacances ET photos SAUF 2019").advanced)
    }
}
