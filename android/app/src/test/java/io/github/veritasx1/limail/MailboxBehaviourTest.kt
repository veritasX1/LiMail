package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card f9219d89 on the phone (twin of Ubuntu's test_postfach_verhalten_und_endgueltig_loeschen): Postfachverhalten per
 *  account, „Alle löschen“, and „Gelöschte E-Mails entfernen“ counted from the deleting – never from the mail's arrival
 *  (card 06ad5f68). Invented mails only. */
@RunWith(RobolectricTestRunner::class)
class MailboxBehaviourTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    private fun server(port: Int) = Server("127.0.0.1", port, Security.PLAIN, "erika@beispiel.test")

    private fun MailClient.put(subject: String) = append("INBOX", newMessage().apply {
        setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
        this.subject = subject; setText("…", "utf-8")
    })

    @Test
    fun behaviourEmptyAndDeadline() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(
            ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build())
        val store = MailStore(helper)
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { s -> listOf("Trash", "Ablage").forEach { s.getFolder(it).create(Folder.HOLDS_MESSAGES) } }
        listOf("Eins", "Zwei", "Drei", "Vier").forEach { mail.put(it) }
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = AppModel(store, backend, background = { it() }, main = { it() }, after = { _, _ -> })
        assertNull(backend.sync())
        fun inbox(subject: String) = store.list(listOf(erika to "INBOX")).first { it.header.subject == subject }

        // Own choice per role; the inbox is never offered as trash or junk.
        assertFalse("INBOX" in model.roleBoxCandidates(erika, Mailbox.Role.TRASH))
        model.setRoleBox(erika, Mailbox.Role.ARCHIVE, "Ablage")
        model.archive(inbox("Eins"))
        assertEquals(listOf("Eins"), mail.headers("Ablage").map { it.subject })

        // „Keine“: deleted for good at once.
        model.setRoleBox(erika, Mailbox.Role.TRASH, "-")
        model.trash(inbox("Zwei"))
        assertTrue(mail.headers("Trash").isEmpty() && mail.headers("INBOX").none { it.subject == "Zwei" })
        model.setRoleBox(erika, Mailbox.Role.TRASH, null)

        // „Alle löschen“ takes its „Widerrufen“ along.
        model.trash(inbox("Drei"))
        assertEquals("In den Papierkorb gelegt", model.undoTitle())
        model.emptyMailbox(erika, "Trash")
        assertTrue(mail.headers("Trash").isEmpty())
        assertNull(model.undoTitle())

        // Deadline: a mail just deleted stays, however old it is; one in the trash for longer than the deadline goes.
        model.trash(inbox("Vier"))
        mail.put("Fünf"); assertNull(backend.sync())
        model.trash(store.list(listOf(erika to "INBOX")).first { it.header.subject == "Fünf" })
        model.setDeleteAfterDays(erika, Mailbox.Role.TRASH, 1)
        model.refresh()   // the sync brings the trash; the deadline runs after it
        assertEquals(setOf("Vier", "Fünf"), mail.headers("Trash").map { it.subject }.toSet())
        helper.writableDatabase.execSQL("UPDATE mails SET gesehen = 1 WHERE postfach = 'Trash' AND betreff = 'Vier'")
        store.setSetting("aufgeraeumt_$erika", "0")
        model.refresh()
        assertEquals(listOf("Fünf"), mail.headers("Trash").map { it.subject })
        // Never the inbox, even when it was chosen as trash before.
        mail.put("Sechs"); assertNull(backend.sync())
        model.setRoleBox(erika, Mailbox.Role.TRASH, "INBOX")
        helper.writableDatabase.execSQL("UPDATE mails SET gesehen = 1")
        store.setSetting("aufgeraeumt_$erika", "0")
        model.refresh()
        model.emptyMailbox(erika, "INBOX")
        assertEquals(listOf("Sechs"), mail.headers("INBOX").map { it.subject })
    }
    /** Fehler fb4d3996 (Olaf): in „Ungelesen“ the opened mail stays until another one is opened or the mailbox changes. */
    @Test
    fun openedMailStaysInUnreadFilter() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(
            ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build())
        val store = MailStore(helper)
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        listOf("Eins", "Zwei").forEach { mail.put(it) }
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = AppModel(store, backend, background = { it() }, main = { it() }, after = { _, _ -> })
        assertNull(backend.sync())
        fun shown() = model.filtered(store.list(listOf(erika to "INBOX"))).map { it.header.subject }.sorted()
        model.toggleFilter()
        assertEquals(listOf("Eins", "Zwei"), shown())
        val eins = store.list(listOf(erika to "INBOX")).first { it.header.subject == "Eins" }
        model.read(eins)
        assertEquals(listOf("Eins", "Zwei"), shown())          // read, but open: stays
        model.read(store.list(listOf(erika to "INBOX")).first { it.header.subject == "Zwei" })
        assertEquals(listOf("Zwei"), shown())                  // the next one opened: the first goes
        model.toggleFilter(); model.toggleFilter()
        assertEquals(emptyList<String>(), shown())             // filter changed: the second goes too
    }
    /** Sortieren nach (Olaf 25.10. „besser als apple“): column and direction, equals keep the newest first. */
    @Test
    fun sortBy() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(
            ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build())
        val store = MailStore(helper)
        val model = AppModel(store, PhoneBackend(store, Map()), background = { it() }, main = { it() }, after = { _, _ -> })
        fun m(from: String, subject: String, size: Int, seen: Boolean, date: Long) = io.github.veritasx1.limail.data.Stored(1, "INBOX",
            io.github.veritasx1.limail.mail.Header(date, null, from, "${from.lowercase()}@x", emptyList(), subject, date, seen, false, false, size)) to 1
        val rows = listOf(m("Bernd", "Zitrone", 200, true, 3), m("Anne", "Birne", 100, false, 2), m("Carla", "Re: Apfel", 300, true, 1))
        fun names() = model.sortedRows(rows).map { it.first.header.from }
        assertEquals(listOf("Bernd", "Anne", "Carla"), names())
        model.sortBy = AppModel.SortBy.FROM; model.sortAscending = true
        assertEquals(listOf("Anne", "Bernd", "Carla"), names())
        model.sortBy = AppModel.SortBy.SUBJECT
        assertEquals(listOf("Carla", "Anne", "Bernd"), names())
        model.sortBy = AppModel.SortBy.SIZE; model.sortAscending = false
        assertEquals(listOf("Carla", "Bernd", "Anne"), names())
        model.sortBy = AppModel.SortBy.UNREAD; model.sortAscending = true
        assertEquals(listOf("Anne", "Bernd", "Carla"), names())
        model.sortBy = AppModel.SortBy.DATE
        assertEquals(listOf("Carla", "Anne", "Bernd"), names())
    }
}
