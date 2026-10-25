package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Handover
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.data.When
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.MailTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Zusammenspiel (card 70d42583): dates found in a mail, mailto: from other apps, what goes to the calendar – invented texts. */
class HandoverTest {
    private val zone = ZoneId.of("Europe/Berlin")
    // Tuesday, 6 Oct 2026, 15:00
    private val now = LocalDateTime.of(2026, 10, 6, 15, 0).atZone(zone).toInstant().toEpochMilli()
    private fun at(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun dates() {
        assertEquals(at(2026, 10, 10, 18) to false, When.find("Wir grillen am Samstag ab 18 Uhr im Garten.", now, zone))
        assertEquals(at(2026, 10, 7, 9, 30) to false, When.find("Treffen morgen um 9:30", now, zone))
        assertEquals(at(2026, 10, 12) to true, When.find("Abgabe bis 12.10.", now, zone))
        assertEquals(at(2027, 3, 1, 14) to false, When.find("Termin am 1.3.2027 um 14 Uhr", now, zone))
        assertEquals(at(2027, 1, 5) to true, When.find("Neujahrsempfang 5.1.", now, zone))      // already past this year → next
        assertEquals(at(2026, 10, 6, 19) to false, When.find("Heute um 19 Uhr Probe", now, zone))
        assertEquals(at(2026, 10, 8, 19) to false, When.find("Thursday at 7 pm", now, zone))
        assertEquals(at(2026, 10, 6, 15) to false, When.find("Kaffee um drei?\nHast du heute Nachmittag Zeit?", now, zone))
        assertEquals(at(2026, 10, 9, 19, 30) to false, When.find("Freitag gegen halb acht", now, zone))
        assertEquals(at(2026, 10, 8, 18) to false, When.find("Donnerstag um 6 Uhr abends", now, zone))
        assertNull(When.find("Danke für die Fotos!", now, zone))
        assertNull(When.find("Heute war schön.", now, zone))  // "heute" without a time is no appointment
    }

    @Test
    fun mailto() {
        val m = MailTo.parse("mailto:karl@beispiel.test,lisa@beispiel.test?cc=paul@beispiel.test&subject=Grillfest%20am%20Samstag&body=Hallo%0D%0Azusammen")!!
        assertEquals("karl@beispiel.test, lisa@beispiel.test", m.to)
        assertEquals("paul@beispiel.test", m.cc)
        assertEquals("Grillfest am Samstag", m.subject)
        assertEquals("Hallo\nzusammen", m.body)
        assertEquals("a+b@beispiel.test", MailTo.parse("mailto:a+b@beispiel.test")!!.to)
        assertNull(MailTo.parse("https://beispiel.test"))
    }

    /** Card 2217fdc9: a span is start and end, not the last time plus one hour. */
    @Test
    fun spans() {
        fun span(text: String) = When.find(text, now, zone)?.let { (start, _) -> start to When.end(text, start, zone) }
        assertEquals(at(2026, 10, 6, 10) to at(2026, 10, 6, 14), span("Zustellung heute zwischen 10 und 14 Uhr"))
        assertEquals(at(2026, 10, 7, 10) to at(2026, 10, 7, 14), span("morgen von 10 bis 14 Uhr"))
        assertEquals(at(2026, 10, 7, 10) to at(2026, 10, 7, 14), span("Morgen 10–14 Uhr"))
        assertEquals(at(2026, 10, 7, 9, 30) to at(2026, 10, 7, 11), span("morgen 9:30-11 Uhr"))
        assertEquals(at(2026, 10, 9, 10) to at(2026, 10, 9, 14), span("Freitag von 10 bis 2 Uhr"))
        assertEquals(at(2026, 10, 10, 18) to null, span("Samstag ab 18 Uhr"))
    }

    @Test
    fun eventFromMail() {
        val mail = Stored(1, "INBOX", Header(7, "<grill-1@beispiel.test>", "Karl Beispiel", "karl@beispiel.test", listOf("erna@beispiel.test"),
            "Re: Grillfest", now, false, false, false, 900))
        val e = Handover.event(mail, Body("Wir grillen am Samstag ab 18 Uhr.\n\nAm 5.10. schrieb Erna:\n> Wann am Sonntag?", null, emptyList()), now, zone)
        assertEquals("Grillfest", e.title)
        assertEquals(at(2026, 10, 10, 18), e.begin)    // the own text counts, not the quoted Sunday
        assertTrue(e.notes.startsWith("Wir grillen am Samstag ab 18 Uhr."))
        assertTrue(e.notes.contains("limail://message/grill-1%40beispiel.test"))
        val n = Handover.note(mail, null)
        assertEquals("Re: Grillfest", n.subject)
    }
}
