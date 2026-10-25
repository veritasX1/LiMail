package io.github.veritasx1.limail

import android.app.NotificationManager
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Card ab178f0e: one notification per new mail (sender, subject, two actions), a summary for several, "Nur von VIPs",
 *  and nothing when switched off. Invented mails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun store() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(MailStore.CALLBACK).build()))

    private fun mail(uid: Long, from: String, address: String, subject: String) = Stored(1, "INBOX",
        Header(uid, null, from, address, listOf("erika@beispiel.test"), subject, uid * 1000, false, false, false, 100), "Bis gleich!")

    @Test
    fun showsVipFiltersAndOff() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val store = store()
        store.addAccount("Erika", "erika@beispiel.test", Server("x", 993, Security.SSL, "a"), Server("x", 465, Security.SSL, "a"))
        val two = listOf(mail(1, "Lisa Muster", "lisa@beispiel.test", "Kaffee um drei?"), mail(2, "Shop", "news@shop.beispiel.test", "Rabatt"))

        Notifications.show(context, store, two)
        val shown = shadowOf(manager).allNotifications
        assertEquals(3, shown.size)  // two mails + the group summary
        val lisa = shown.first { it.extras.getString("android.title") == "Lisa Muster" }
        assertEquals("Kaffee um drei?", lisa.extras.getCharSequence("android.text").toString())
        assertEquals(2, lisa.actions.size)

        manager.cancelAll()
        store.setVip("lisa@beispiel.test", "Lisa Muster", true)
        store.setSetting("mitteilungen_vip", "1")
        Notifications.show(context, store, two)
        assertEquals(listOf("Lisa Muster"), shadowOf(manager).allNotifications.map { it.extras.getString("android.title") })

        manager.cancelAll()
        store.setSetting("mitteilungen", "0")
        Notifications.show(context, store, two)
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    /** Stummgeschaltete Konversation: no notification for new mails in it. */
    @Test
    fun mutedConversationStaysQuiet() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val store = store()
        store.addAccount("Erika", "erika@beispiel.test", Server("x", 993, Security.SSL, "a"), Server("x", 465, Security.SSL, "a"))
        store.setMuted("<verein@beispiel.test>", true)
        val loud = mail(1, "Lisa Muster", "lisa@beispiel.test", "Kaffee?")
        val quiet = mail(2, "Verein", "info@verein.beispiel.test", "Re: Re: Re: Sommerfest").let {
            it.copy(header = it.header.copy(thread = "<verein@beispiel.test>"))
        }
        Notifications.show(context, store, listOf(loud, quiet))
        assertEquals(listOf("Lisa Muster"), shadowOf(manager).allNotifications.map { it.extras.getString("android.title") })
    }

    /** Card 8224053e: „Benachrichtige mich“ – with „nur VIPs“ a reply in a watched conversation still notifies. */
    @Test
    fun watchedConversationNotifies() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val store = store()
        store.addAccount("Erika", "erika@beispiel.test", Server("x", 993, Security.SSL, "a"), Server("x", 465, Security.SSL, "a"))
        store.setSetting("mitteilungen_vip", "1")
        val reply = mail(1, "Bernd", "bernd@beispiel.test", "Re: Grillfest").let { it.copy(header = it.header.copy(thread = "<grill@beispiel.test>")) }
        Notifications.show(context, store, listOf(reply))
        assertEquals(0, shadowOf(manager).allNotifications.size)
        store.setWatched("<grill@beispiel.test>", true)
        Notifications.show(context, store, listOf(reply))
        assertEquals(listOf("Bernd"), shadowOf(manager).allNotifications.map { it.extras.getString("android.title") }.filter { it == "Bernd" })
    }
}
