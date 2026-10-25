package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card 84671f71 (Michelle 08.10., like Apple Mail): a Wichtig mail that is read keeps its place at the top until the
 *  mailbox is left or the user pulls to refresh – before, it jumped away at once. Twin of the Ubuntu test. Invented mails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeptImportantTest {
    @Test
    fun readImportantMailKeepsItsPlace() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        store.putHeaders(id, "INBOX", listOf(Header(900, "<frist@beispiel.test>", "Bernd", "bernd@beispiel.test",
            listOf("erna@beispiel.test"), "Frist für Ihre Unterlagen", System.currentTimeMillis(), false, false, false, 300)))
        store.setPreview(id, "INBOX", 900, "Bitte bis Freitag einreichen.")
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        val inbox = "Eingang"
        fun mails() = store.list(listOf(id to "INBOX"))
        fun wichtig(list: Any = inbox) = model.importantKept(list, mails(), top = list == inbox).map { it.header.uid }
        assertTrue(900L in wichtig())
        store.setSeen(id, "INBOX", 900, true)
        assertTrue(900L in wichtig())                       // read – still in its place
        assertEquals(emptyList<Long>(), wichtig("Gesendet"))  // another mailbox …
        assertFalse(900L in wichtig())                      // … and back: an ordinary row now
        store.setSeen(id, "INBOX", 900, false)
        assertTrue(900L in wichtig())
        store.setSeen(id, "INBOX", 900, true)
        model.forgetKeptImportant()                         // pulled to refresh
        assertFalse(900L in wichtig())
    }
}
