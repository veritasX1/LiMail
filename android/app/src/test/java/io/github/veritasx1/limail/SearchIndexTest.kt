package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 598d1afb: mails that were moved (offline stand-ins, back again, synced) must stay findable. */
@RunWith(RobolectricTestRunner::class)
class SearchIndexTest {
    @Test
    fun movedMailsStayFindable() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        fun h(uid: Long, n: Int, date: Long = n.toLong()) = Header(uid, "<h$n@x>", "Hundert", "h@x", emptyList(), "Hundert ($n/100)", date, true, false, false, 1)
        store.putHeaders(erika, "INBOX", (95..100).map { h(it.toLong(), it) })
        (95..100).forEach { store.setPreview(erika, "INBOX", it.toLong(), "Hallo Erika, das ist eine erfundene Testmail.") }
        store.putRaw(erika, "INBOX", 100, "Subject: x\r\n\r\nText".toByteArray())
        // Offline move to Archive (stand-in), back home, then the sync brings the real one with a new UID and a new date.
        val m100 = store.list(listOf(erika to "INBOX")).first { it.header.uid == 100L }
        store.removeMail(erika, "INBOX", 100)
        store.placeStandIn(m100, "Archive", 7)
        store.restore(store.list(listOf(erika to "Archive")).single(), io.github.veritasx1.limail.data.MailStore.Pending(7, erika, "INBOX", 100, "bewegen", "Archive", false))
        store.putHeaders(erika, "INBOX", listOf(h(100, 100, 500)))       // the sync: date rewritten (e40d837)
        store.removeMail(erika, "INBOX", 99)
        store.putHeaders(erika, "Rezepte", listOf(h(320, 99, 400)))     // moved online
        store.setPreview(erika, "Rezepte", 320, "Hallo Erika, das ist eine erfundene Testmail.")
        store.setSubject(erika, "INBOX", 98, "Hundert (98/100)")       // the protected-headers path (035f022c)
        repeat(3) { store.putHeaders(erika, "INBOX", (95..98).map { h(it.toLong(), it, it + 1000L) }) }   // more syncs
        assertTrue("Suchindex beschädigt", store.searchIntact())
        for (n in 95..100) assertEquals("$n/100", 1, store.search("$n/100").size)
    }

    /** A broken index (simulated) is found by the check, the search still finds by itself, and rebuild repairs it. */
    @Test
    fun brokenIndexIsRepairedAndSearchFallsBack() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        store.putHeaders(erika, "INBOX", listOf(Header(100, "<h@x>", "Hundert", "h@x", emptyList(), "Hundert (100/100)", 1, true, false, false, 1)))
        store.breakSearchForTest()
        assertTrue(!store.searchIntact())
        assertEquals(listOf("Hundert (100/100)"), store.search("100/100").map { it.header.subject })   // the fallback
        assertEquals(1, store.list(listOf(erika to "INBOX")).size)   // the mails are untouched by the check
        store.rebuildSearch()
        assertTrue(store.searchIntact())
        assertEquals(1, store.search("hundert").size)
    }
}
