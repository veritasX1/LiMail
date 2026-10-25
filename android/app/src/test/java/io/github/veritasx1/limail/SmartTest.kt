package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Smart
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nachfassen und Priorität (card 5907269d): the plain rules – invented texts. */
class SmartTest {
    @Test
    fun questions() {
        assertTrue(Smart.asksQuestion("Hallo Karl,\nkommst du am Samstag?\nGruß Erna"))
        assertFalse(Smart.asksQuestion("Hallo Karl,\nich komme am Samstag.\nGruß Erna"))
        // A question only in the quoted mail below is not mine.
        assertFalse(Smart.asksQuestion("Ja, gerne.\n\nAm 3. Okt. 2026 schrieb Karl Beispiel:\n> Kommst du?"))
        assertFalse(Smart.asksQuestion("Gerne.\n> Kommst du?"))
        // Nor a "?" inside a link.
        assertFalse(Smart.asksQuestion("Hier das Formular: https://beispiel.test/form?id=3"))
    }

    @Test
    fun priority() {
        assertTrue(Smart.hasDeadline("Unterlagen", "Bitte bis Freitag zurückschicken, die Frist endet dann."))
        assertTrue(Smart.hasDeadline("Termin beim Zahnarzt", ""))
        assertFalse(Smart.hasDeadline("Fotos vom Ausflug", "Hier sind die Bilder vom Sonntag."))
        // Only whole words / word starts (card 2a849691) – a greeting or an English word is no deadline.
        assertFalse(Smart.hasDeadline("Schön war's", "Bis zum nächsten Mal!"))
        assertFalse(Smart.hasDeadline("Report", "Please determine the cause."))
        assertTrue(Smart.hasDeadline("", "Bitte bis zum 15.10. zurück"))
        assertTrue(Smart.hasDeadline("Fristende Freitag", ""))
        assertTrue(Smart.mentions("Liebe Erna, hast du Zeit?", "Erna Beispiel"))
        assertFalse(Smart.mentions("Lieber Ernst, hast du Zeit?", "Erna"))
    }
}
