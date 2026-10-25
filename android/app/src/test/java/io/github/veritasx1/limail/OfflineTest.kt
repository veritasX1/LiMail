package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 09869717 (Olaf: „offline arbeiten können“): mails readable without the server; actions done offline
 *  wait and happen on the next sync – invented mails only. */
@RunWith(RobolectricTestRunner::class)
class OfflineTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    private fun server(port: Int) = Server("127.0.0.1", port, Security.PLAIN, "erika@beispiel.test")

    /** A switchable cable to the test server: off = nothing answers at its port (Flugmodus), the server keeps its mails. */
    private class Cable(private val to: Int) {
        private var listener = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        val port = listener.localPort
        @Volatile var connections = 0   // each one is a sign-in
        private val open = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
        init { serve() }
        private fun serve() = Thread {
            val l = listener
            while (!l.isClosed) {
                val inner = runCatching { l.accept() }.getOrNull() ?: break
                val outer = java.net.Socket("127.0.0.1", to)
                connections++
                open += inner; open += outer
                fun pipe(a: java.net.Socket, b: java.net.Socket) = Thread {
                    runCatching { a.getInputStream().copyTo(b.getOutputStream()) }; runCatching { a.close() }; runCatching { b.close() }
                }.apply { isDaemon = true; start() }
                pipe(inner, outer); pipe(outer, inner)
            }
        }.apply { isDaemon = true; start() }
        fun off() { listener.close(); synchronized(open) { open.forEach { runCatching { it.close() } }; open.clear() } }
        fun on() { listener = java.net.ServerSocket(port, 50, java.net.InetAddress.getLoopbackAddress()); serve() }
    }

    /** Card e6cda92e: no answer from the server is „Offline“ only without a network – with one it is „Server nicht erreichbar“. */
    @Test
    fun silentServerIsNotOffline() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(9), server(9))   // nobody listens there
        passwords.setPassword(erika, "a")
        assertEquals(OFFLINE, PhoneBackend(store, passwords, online = { false }).sync())
        assertEquals(SERVER_SILENT, PhoneBackend(store, passwords, online = { true }).sync())
    }

    private fun memoryStore() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))

    /** Card e6cda92e: the line drops mid-sync – one sign-in more for the rest, not one per command (twin of Ubuntu's test). */
    @Test
    fun signsInOnceMoreAfterADrop() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val cable = Cable(ServerSetupTest.IMAP.port)
        val mail = MailClient(server(cable.port), server(ServerSetupTest.SMTP.port), "a")
        mail.connected {
            mail.mailboxes()
            cable.off(); cable.on()
            val before = cable.connections
            runCatching { mail.mailboxes() }   // the broken one may fail
            repeat(3) { mail.mailboxes() }
            assertEquals(1, cable.connections - before)
        }
        cable.off()
    }

    /** Card e6cda92e: offline actions waiting, then the sync – both on one connection, one sign-in (twin of Ubuntu's test). */
    @Test
    fun replayAndSyncShareOneLogin() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val cable = Cable(ServerSetupTest.IMAP.port)
        val store = memoryStore()
        val passwords = Map()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(cable.port), server(ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("bahn@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Fahrplan"; setText("Abfahrt 7:12 Gleis 3", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 1)
        val backend = PhoneBackend(store, passwords)
        assertNull(backend.sync())
        store.queueAction(erika, "INBOX", store.list(listOf(erika to "INBOX")).single().header.uid, "gelesen", null, true)
        val before = cable.connections
        assertNull(backend.sync())
        // Not even one new sign-in: the line of the first sync is still open (card 761bc242).
        assertEquals(0, cable.connections - before)
        assertTrue(store.pending(erika).isEmpty())
        assertTrue(mail.headers("INBOX").single().seen)
        cable.off()
    }

    /** Card e6cda92e: a wrong password used to fail each waiting action alone – not "later", so each was dropped as done. */
    @Test
    fun offlineActionsKeptOnWrongPassword() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = memoryStore()
        val passwords = Map()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        store.queueAction(erika, "INBOX", 1, "gelesen", null, true)
        passwords.setPassword(erika, "falsch")
        assertTrue(PhoneBackend(store, passwords).sync() != null)
        assertEquals(1, store.pending(erika).size)
    }

    @Test
    fun readOfflineAndCatchUpLater() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val passwords = Map()
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        passwords.setPassword(erika, "a")
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { it.getFolder("Papierkorb").create(Folder.HOLDS_MESSAGES) }
        for (subject in listOf("Fahrplan", "Werbung")) mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("bahn@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            this.subject = subject; setText("Abfahrt 7:12 Gleis 3", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 2)
        val backend = PhoneBackend(store, passwords)
        assertNull(backend.sync())
        val inbox = store.list(listOf(erika to "INBOX")).associateBy { it.header.subject }
        assertTrue(store.hasRaw(erika, "INBOX", inbox.getValue("Fahrplan").header.uid))  // kept during the sync

        // An action the server could not take (offline): waits, and the next sync does it first.
        store.removeMail(erika, "INBOX", inbox.getValue("Werbung").header.uid)
        store.queueAction(erika, "INBOX", inbox.getValue("Werbung").header.uid, "bewegen", "Papierkorb")

        // Server gone: the kept mail still reads.
        val offline = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val id = offline.addAccount("Erika", "erika@beispiel.test", server(9), server(9))
        offline.putRaw(id, "INBOX", 1, store.raw(erika, "INBOX", inbox.getValue("Fahrplan").header.uid)!!)
        val read = PhoneBackend(offline, Map(mutableMapOf(id to "a"))).body(io.github.veritasx1.limail.data.Stored(id, "INBOX",
            inbox.getValue("Fahrplan").header.copy(uid = 1)))
        assertTrue(read!!.text!!.contains("Gleis 3"))

        assertNull(backend.sync())
        assertEquals(listOf("Fahrplan"), mail.headers("INBOX").map { it.subject })
        assertEquals(listOf("Werbung"), mail.headers("Papierkorb").map { it.subject })
        assertTrue(store.pending(erika).isEmpty())
        assertEquals(listOf("Fahrplan"), store.list(listOf(erika to "INBOX")).map { it.header.subject })
    }

    /** Card 0817df06: moved offline, the mail is in the trash at once (a stand-in); back again offline it simply stays;
     *  online the sync puts the real one there – nothing twice, nothing jumping back. */
    @Test
    fun movedOfflineShowsAtOnce() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val cable = Cable(ServerSetupTest.IMAP.port)
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(cable.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { it.getFolder("Papierkorb").create(Folder.HOLDS_MESSAGES) }
        for (subject in listOf("Und Kuchen?", "Fahrplan")) mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("erna@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            this.subject = subject; setText("Bring bitte Kuchen mit.", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 2)
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        assertNull(backend.sync())
        fun box(name: String) = store.list(listOf(erika to name)).map { it.header.subject }
        val cake = store.list(listOf(erika to "INBOX")).first { it.header.subject == "Und Kuchen?" }

        cable.off()   // Flugmodus
        store.removeMail(erika, "INBOX", cake.header.uid)   // what the app does at once
        assertNull(backend.move(cake, "Papierkorb"))
        assertEquals(listOf("Und Kuchen?"), box("Papierkorb"))
        val standIn = store.list(listOf(erika to "Papierkorb")).single()
        assertTrue(standIn.header.uid < 0)
        assertTrue(backend.body(standIn)!!.text!!.contains("Kuchen"))   // readable offline in its new place

        // Back to the inbox, still offline: the pending move is simply undone.
        store.removeMail(erika, "Papierkorb", standIn.header.uid)
        assertNull(backend.move(standIn, "INBOX"))
        assertTrue(store.pending(erika).isEmpty() && box("Papierkorb").isEmpty())
        assertEquals(cake.header.uid, store.list(listOf(erika to "INBOX")).first { it.header.subject == "Und Kuchen?" }.header.uid)

        // Into the trash once more, then online: the server does it, the stand-in gives way to the real mail.
        store.removeMail(erika, "INBOX", cake.header.uid)
        assertNull(backend.move(cake, "Papierkorb"))
        cable.on()
        assertNull(backend.sync())
        assertEquals(listOf("Und Kuchen?"), mail.headers("Papierkorb").map { it.subject })
        val trashed = store.list(listOf(erika to "Papierkorb")).single()
        assertTrue(trashed.header.uid > 0)
        assertEquals(listOf("Fahrplan"), box("INBOX"))
        assertTrue(store.pending(erika).isEmpty())
    }

    /** Card 060c36a4: many mails move over one connection (not one each, with a sync in between), and an own mailbox
     *  like „Rezepte“ is synced like the standard ones – it showed „Keine E-Mails“ before. */
    @Test
    fun moveManyAndOwnMailbox() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.createMailbox("Rezepte")
        for (i in 1..6) mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("hundert@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Hundert ($i/6)"; setText("Nr. $i", "utf-8")
        }, null)
        greenMail.waitForIncomingEmail(5000, 6)
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        assertNull(backend.sync())
        val inbox = store.list(listOf(erika to "INBOX"))
        assertEquals(6, inbox.size)
        val started = System.nanoTime()
        assertNull(backend.moveMany(inbox, "Rezepte"))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertEquals(6, mail.headers("Rezepte").size)
        assertTrue(mail.headers("INBOX").isEmpty())
        assertNull(backend.sync())
        assertEquals(6, store.list(listOf(erika to "Rezepte")).size)   // the own mailbox is synced and shows them
    }

    /** Card c26feba4: the sync keeps the newest 200; at the end of the list the next ones come – here the last 50 – and
     *  then the mailbox counts as complete; the next sync leaves the older ones alone. */
    @Test
    fun loadOlderMails() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        for (i in 0 until 250) mail.append("INBOX", mail.newMessage().apply {
            setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Nr. %03d".format(i); setText("…", "utf-8"); sentDate = java.util.Date(1_700_000_000_000L + i * 60_000L)
        })
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        assertNull(backend.sync())
        fun inbox() = store.list(listOf(erika to "INBOX"), limit = Int.MAX_VALUE)
        assertEquals(200, inbox().size)
        assertEquals(50, backend.loadOlder(erika, "INBOX", 200))
        assertEquals(250, inbox().size)
        assertTrue(inbox().any { it.header.subject == "Nr. 000" })
        assertEquals("1", store.setting("vollstaendig_${erika}_INBOX"))
        assertNull(backend.sync())
        assertEquals(250, inbox().size)
    }

    /** Michelle 07.10. (card 8d6cb793): without an archive mailbox on the server, Archivieren still works – like Apple it
     *  creates „Archive“ on the first use and moves the mail there. */
    @Test
    fun archiveCreatesArchive() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.append("INBOX", mail.newMessage().apply {
            setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Erledigt"; setText("…", "utf-8")
        })
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = io.github.veritasx1.limail.ui.AppModel(store, backend, background = { it() }, main = { it() })
        assertNull(backend.sync())
        val m = store.list(listOf(erika to "INBOX")).single()
        assertTrue(model.canArchive(m))
        model.archive(m)
        assertEquals(listOf("Erledigt"), mail.headers("Archive").map { it.subject })
        assertTrue(mail.headers("INBOX").isEmpty())
        assertEquals(listOf("Erledigt"), store.list(listOf(erika to "Archive")).map { it.header.subject })
        // „Gelöschte E-Mails ins Archiv“: the Papierkorb button archives for this account.
        mail.append("INBOX", mail.newMessage().apply {
            setFrom(InternetAddress("bernd@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Auch erledigt"; setText("…", "utf-8")
        })
        assertNull(backend.sync())
        model.setDiscardsToArchive(erika, true)
        model.trash(store.list(listOf(erika to "INBOX")).single())
        assertEquals(setOf("Erledigt", "Auch erledigt"), mail.headers("Archive").map { it.subject }.toSet())
    }

    /** Card c26feba4: an old mail beyond the newest 200 is not here – „Auf dem Server suchen“ brings it whole. */
    @Test
    fun searchOnServerFindsOlder() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        fun put(subject: String, text: String, at: Long) = mail.append("INBOX", mail.newMessage().apply {
            setFrom(InternetAddress("erna@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            this.subject = subject; setText(text, "utf-8"); sentDate = java.util.Date(at)
        })
        put("Vogelhäuschen", "Der Zebrafink ist zurück.", 1_600_000_000_000L)
        for (i in 0 until 210) put("Nr. $i", "…", 1_700_000_000_000L + i * 60_000L)
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        val model = io.github.veritasx1.limail.ui.AppModel(store, backend, background = { it() }, main = { it() })
        assertNull(backend.sync())
        val search = io.github.veritasx1.limail.ui.AppModel.Search(null, text = "Zebrafink")
        assertTrue(model.results(search).isEmpty())
        model.searchServer(search)
        assertEquals("Zebrafink" to 1, model.serverFound.value)
        assertEquals(listOf("Vogelhäuschen"), model.results(search).map { it.header.subject })
        assertTrue(store.hasRaw(erika, "INBOX", model.results(search).single().header.uid))   // readable offline
    }

    /** Notifications tell only about mail that arrived after the first sync – no flood after setting up an account. */    /** Notifications tell only about mail that arrived after the first sync – no flood after setting up an account. */    /** Notifications tell only about mail that arrived after the first sync – no flood after setting up an account. */    /** Notifications tell only about mail that arrived after the first sync – no flood after setting up an account. */    /** Notifications tell only about mail that arrived after the first sync – no flood after setting up an account. */
    @Test
    fun onlyReallyNewMailIsNews() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        fun deliver(subject: String) = mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("lisa@beispiel.test", "Lisa Muster")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            this.subject = subject; setText("Bis gleich!", "utf-8")
        }, null)
        deliver("Alte Mail")
        greenMail.waitForIncomingEmail(5000, 1)
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        assertNull(backend.sync())
        assertTrue(backend.arrived.isEmpty())  // first sync: nothing to announce
        deliver("Kaffee um drei?")
        greenMail.waitForIncomingEmail(5000, 2)
        assertNull(backend.sync())
        assertEquals(listOf("Kaffee um drei?"), backend.arrived.map { it.header.subject })
        assertEquals("Lisa Muster", backend.arrived.single().header.from)
        assertTrue(backend.arrived.single().preview.contains("Bis gleich"))
        assertNull(backend.sync())
        assertTrue(backend.arrived.isEmpty())  // told once
    }

    /** Push: while waiting on the server (IMAP IDLE), a new mail is reported within seconds. */
    @Test
    fun idleReportsNewMail() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        val arrived = java.util.concurrent.CountDownLatch(1)
        var running = true
        val waiter = Thread { runCatching { mail.idle("INBOX", { running }) { arrived.countDown() } } }.apply { isDaemon = true; start() }
        Thread.sleep(1500)  // the IDLE is waiting now
        mail.send(mail.newMessage().apply {
            setFrom(InternetAddress("lisa@beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Gleich da"; setText("…", "utf-8")
        }, null)
        assertTrue("IDLE did not report the new mail", arrived.await(15, java.util.concurrent.TimeUnit.SECONDS))
        running = false
        waiter.interrupt()
    }

    /** Blocked sender: a new mail goes to the trash on the server during the sync, and is not announced. */
    @Test
    fun blockedSenderToTrash() {
        greenMail.setUser("erika@beispiel.test", "erika@beispiel.test", "a")
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val erika = store.addAccount("Erika", "erika@beispiel.test", server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val mail = MailClient(server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port), "a")
        mail.store { it.getFolder("Papierkorb").create(Folder.HOLDS_MESSAGES) }
        fun deliver(from: String, subject: String) = mail.send(mail.newMessage().apply {
            setFrom(InternetAddress(from)); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test")); this.subject = subject; setText("…", "utf-8")
        }, null)
        deliver("lisa@beispiel.test", "Hallo")
        greenMail.waitForIncomingEmail(5000, 1)
        val backend = PhoneBackend(store, Map(mutableMapOf(erika to "a")))
        assertNull(backend.sync())
        store.setBlocked("Werbung@Spam.beispiel.test", true)
        deliver("werbung@spam.beispiel.test", "Jetzt kaufen!")
        greenMail.waitForIncomingEmail(5000, 2)
        assertNull(backend.sync())
        assertTrue(backend.arrived.isEmpty())
        assertEquals(listOf("Hallo"), mail.headers("INBOX").map { it.subject })
        assertEquals(listOf("Jetzt kaufen!"), mail.headers("Papierkorb").map { it.subject })
        // Also when the server already filed it under Werbung – like Apple (Olaf 07.10.).
        mail.createMailbox("Spam")
        mail.append("Spam", mail.newMessage().apply {
            setFrom(InternetAddress("werbung@spam.beispiel.test")); setRecipient(Message.RecipientType.TO, InternetAddress("erika@beispiel.test"))
            subject = "Noch mehr!"; setText("…", "utf-8")
        })
        assertNull(backend.sync())
        assertTrue(mail.headers("Spam").isEmpty())
        assertEquals(setOf("Jetzt kaufen!", "Noch mehr!"), mail.headers("Papierkorb").map { it.subject }.toSet())
    }
}
