package io.github.veritasx1.limail

import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Backend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cards 0762c67c, bfd51268 (Michelle 24.10.): opening a mail never waits – not behind the sync, not behind „gelesen“
 *  going to the server (which may have to sign in first). Invented mails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadingFirstTest {
    @Test
    fun textComesBeforeSyncAndSeen() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        store.putHeaders(id, "INBOX", listOf(Header(901, "<neu@beispiel.test>", "Bernd", "bernd@beispiel.test",
            listOf("erna@beispiel.test"), "Gerade angekommen", System.currentTimeMillis(), false, false, false, 300)))
        val steps = mutableListOf<String>()
        val backend = object : Backend by helper.fake() {
            override fun body(mail: Stored, step: (String) -> Unit): Body? {
                step("Text wird von imap.beispiel.test geladen …")
                return Body("Hallo Erna", null, emptyList())
            }
        }
        val stuck = mutableListOf<() -> Unit>()   // the sync and the server's „gelesen“ never get their turn here
        val model = AppModel(store, backend, background = { stuck += it }, main = { it() }, reading = { it() },
            marking = { stuck += it })
        val mail = store.list(listOf(id to "INBOX")).first { it.header.uid == 901L }
        model.refresh()
        model.read(mail)
        var text: String? = null
        model.body(mail, step = { steps += it }) { b, _ -> text = b?.text }
        assertEquals("Hallo Erna", text)
        assertEquals(listOf("Text wird von imap.beispiel.test geladen …"), steps)
        assertTrue("sync and „gelesen“ are waiting, not done before", stuck.size >= 2)
    }
}
