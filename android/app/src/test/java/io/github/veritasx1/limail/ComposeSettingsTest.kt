package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 2aa72fd5 – „Einstellungen – Rest“ like iOS: Blindkopie an mich, Kennzeichnung An/Kopie, Zitatebene, Adressen markieren. */
@RunWith(RobolectricTestRunner::class)
class ComposeSettingsTest {
    @Test
    fun composeSettings() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        val passwords = object : io.github.veritasx1.limail.data.Passwords {
            override fun password(account: Long) = "a"
            override fun setPassword(account: Long, password: String) {}
            override fun forget(account: Long) {}
        }
        val model = AppModel(store, PhoneBackend(store, passwords), background = { it() }, main = { it() })
        // Immer Blindkopie an mich – once.
        model.compose(); assertEquals("", model.draft.value?.bcc)
        model.alwaysBccMe = true; model.compose(); assertEquals("erika@limail.test", model.draft.value?.bcc)
        // Kennzeichnung An/Kopie.
        val h = Header(1, "<k@x>", "Bernd", "b@x", listOf("Erika@limail.test"), "Hallo", 1, true, false, false, 1)
        val direct = Stored(erika, "INBOX", h); val copy = Stored(erika, "INBOX", h.copy(to = listOf("x@y"), cc = listOf("erika@limail.test")))
        assertNull(model.toCcMark(direct))
        model.markToCc = true
        assertEquals("An" to "Kopie", model.toCcMark(direct) to model.toCcMark(copy))
        // Zitatebene erhöhen (on by default).
        val original = io.github.veritasx1.limail.mail.Body("Hallo Erika", null, emptyList())
        model.reply(direct, original); assertTrue(model.draft.value!!.text.contains("> Hallo Erika"))
        model.quoteLevel = false; model.reply(direct, original); assertFalse(model.draft.value!!.text.contains("> "))
        // Adressen markieren.
        assertFalse(model.outsideDomains("bernd@fremd.example"))
        model.markDomains = "limail.test, @firma.de"
        assertTrue(model.outsideDomains("Bernd <bernd@fremd.example>"))
        assertFalse(model.outsideDomains("erna@limail.test")); assertFalse(model.outsideDomains("chef@mail.firma.de"))
    }
}
