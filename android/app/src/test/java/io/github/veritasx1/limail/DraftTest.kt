package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.mail.Draft
import io.github.veritasx1.limail.mail.Header
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class DraftTest {
    private val mail = Stored(1, "INBOX", Header(7, "<abc@beispiel.test>", "Bernd Beispiel", "bernd@beispiel.test",
        listOf("erika@beispiel.test", "carla@beispiel.test"), "Grillfest", 1_790_000_000_000L, true, false, false, 900))

    @Test
    fun replyLikeApple() {
        val draft = Draft.reply(mail, io.github.veritasx1.limail.mail.Body("Wer bringt was mit?\n\nBernd", null, emptyList()), "erika@beispiel.test")
        assertEquals("Re: Grillfest", draft.subject)
        assertEquals("bernd@beispiel.test", draft.to)
        assertEquals("", draft.cc)
        assertEquals("<abc@beispiel.test>", draft.inReplyTo)
        assertTrue(draft.text, draft.text.contains("schrieb Bernd Beispiel <bernd@beispiel.test>:\n\n> Wer bringt was mit?\n>\n> Bernd"))
        // Reply All: everyone else, never oneself.
        assertEquals("carla@beispiel.test", Draft.reply(mail, null, "ERIKA@beispiel.test", all = true).cc)
        // No "Re: Re:" and no "Re: AW:".
        assertEquals("AW: Grillfest", Draft.replySubject("AW: Grillfest"))
        assertEquals("Fwd: Grillfest", Draft.forward(mail, null).subject)
        // The forward header like Apple: Von / Betreff / Datum / An (card bf1c20d0).
        assertTrue(Draft.forward(mail, null, ZoneId.of("Europe/Berlin")).text.contains(
            "Von: Bernd Beispiel <bernd@beispiel.test>\nBetreff: Grillfest\nDatum: 21.09.2026 um 16:13\nAn: erika@beispiel.test, carla@beispiel.test"))
        assertEquals("Am 21.09.2026 um 16:13 schrieb Bernd Beispiel <bernd@beispiel.test>:", Draft.quoteHeader(mail, ZoneId.of("Europe/Berlin")))
    }

    @Test
    fun addresses() {
        assertTrue(Draft(1, to = "a@b.de, Carla <c@d.de>").sendable)
        assertFalse(Draft(1).sendable)
        assertFalse(Draft(1, to = "kein-at-zeichen").sendable)
        assertEquals("„kein-at-zeichen“ ist keine gültige E-Mail-Adresse.", Draft(1, to = "a@b.de; kein-at-zeichen").recipients().exceptionOrNull()?.message)
    }
}
