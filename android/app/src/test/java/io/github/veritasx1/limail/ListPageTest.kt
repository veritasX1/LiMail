package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card ba83cec1 (50 000 mails): the list showed only the newest 20 000 – older ones here could not be reached. Now it
 *  shows [AppModel.listPage] at a time and the next ones when the end is reached, like Apple. Twin of the Ubuntu test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListPageTest {
    @Test
    fun listShowsEveryMailPageByPage() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val now = System.currentTimeMillis()
        store.putHeaders(id, "Archiv", (1L..7L).map { uid ->
            Header(uid, "<n$uid@beispiel.test>", "Bernd", "bernd@beispiel.test", listOf("erika@beispiel.test"), "Nachricht $uid",
                now - uid * 60_000, true, false, false, 300) })
        store.setSetting("vollstaendig_${id}_Archiv", "1")   // nothing older on the server
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        model.listPage = 3
        val screen = Screen.Messages("Archiv", listOf(id to "Archiv"))
        assertEquals(3, model.listMails(screen).size)
        model.loadOlder(screen)                                 // the end of the list: the next ones already here
        assertEquals(6, model.listMails(screen).size)
        model.loadOlder(screen)
        assertEquals((1L..7L).toList(), model.listMails(screen).map { it.header.uid })
        model.loadOlder(screen)                                 // all here, the server has no more: stays
        assertEquals(7, model.listMails(screen).size)
    }
}
