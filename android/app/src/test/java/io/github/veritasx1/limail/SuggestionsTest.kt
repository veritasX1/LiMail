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

/** Card 8d63ae6d: like Apple, a typed word must begin a word of the name or the address – „er“ finds Erna, not Bernd. */
@RunWith(RobolectricTestRunner::class)
class SuggestionsTest {
    @Test
    fun byWordStart() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        listOf("Bernd Beispiel" to "bernd@limail.test", "Erika Beispiel" to "erika@limail.test", "Erna Beispiel" to "erna@limail.test")
            .forEachIndexed { i, (name, address) ->
                store.putHeaders(erika, "INBOX", listOf(Header(i + 1L, "<s$i@x>", name, address, emptyList(), "Hallo", 0, true, false, false, 1)))
            }
        fun names(typed: String) = store.suggestions(typed).map { it.name }
        assertEquals(listOf("Erna Beispiel"), names("e"))
        assertEquals(listOf("Erna Beispiel"), names("er"))
        assertEquals("Bernd Beispiel", names("be").first())
        assertEquals(setOf("Bernd Beispiel", "Erika Beispiel", "Erna Beispiel"), names("be").toSet())
        assertEquals(listOf("Erna Beispiel"), names("erna bei"))
        assertTrue(names("rn").isEmpty())
        assertTrue(names("limail").isNotEmpty())   // a word of the address counts too
    }

    /** Card 060c36a4: a mail sent to oneself is in Inbox and Sent with one Message-ID – the conversation in this mailbox
     *  has every copy (moving from „Rezepte“ left one behind). */
    @Test
    fun conversationInOneMailbox() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        val h = Header(7, "<selbst@x>", "Erika", "erika@limail.test", listOf("erika@limail.test"), "Push-Messung", 2, true, false, false, 1, thread = "<selbst@x>")
        store.putHeaders(erika, "Sent", listOf(h.copy(uid = 3, date = 1)))
        store.putHeaders(erika, "INBOX", listOf(h, h.copy(uid = 8, messageId = "<antwort@x>", date = 3)))
        assertEquals(listOf(7L, 8L), store.conversationIn(erika, "INBOX", "<selbst@x>").map { it.header.uid })
    }

    /** Card 152271eb: a row stored before the switch to INTERNALDATE held the Date header's time – the next sync gives it
     *  the server's date, so „90“ (arrived a second later) no longer stands under „89“. */
    @Test
    fun knownMailsTakeTheServerDate() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        val h = Header(264, "<h90@x>", "Hundert", "h@x", emptyList(), "Hundert (90/100)", 32, true, false, false, 1)
        store.putHeaders(erika, "INBOX", listOf(h, h.copy(uid = 267, messageId = "<h89@x>", subject = "Hundert (89/100)")))
        store.putHeaders(erika, "INBOX", listOf(h.copy(date = 33)))
        assertEquals(listOf("Hundert (90/100)", "Hundert (89/100)"), store.list(listOf(erika to "INBOX")).map { it.header.subject })
    }

    /** Card f6474aa1: „100/100“ is a phrase – it finds the one „Hundert (100/100)“, not every mail with a 100 in it. */
    @Test
    fun wordWithSlashIsAPhrase() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        store.putHeaders(erika, "INBOX", (95L..100L).map { i -> Header(i, "<h$i@x>", "Hundert", "h@x", emptyList(), "Hundert ($i/100)", i, true, false, false, 1) })
        assertEquals(listOf("Hundert (100/100)"), store.search("100/100").map { it.header.subject })
        assertEquals(6, store.search("hundert").size)
    }
}
