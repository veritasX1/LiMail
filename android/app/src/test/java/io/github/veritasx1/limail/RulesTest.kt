package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.Condition
import io.github.veritasx1.limail.data.DraftJson
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Rule
import io.github.veritasx1.limail.data.RuleAction
import io.github.veritasx1.limail.data.Rules
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.data.Sync
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule as JRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Regeln und Intelligente Postfächer (card b5eaee95) – invented mails on a GreenMail server. */
@RunWith(RobolectricTestRunner::class)
class RulesTest {
    @get:JRule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private val erika = "erika@beispiel.test"
    private val imap = Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika)
    private val smtp = Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika)

    private fun store() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))

    @Test
    fun conditions() {
        val now = System.currentTimeMillis()
        fun mail(from: String, subject: String, attach: Boolean = false, seen: Boolean = false, hoursAgo: Int = 1) = Stored(1, "INBOX",
            Header(1, null, from.substringBefore('@'), from, listOf(erika), subject, now - hoursAgo * 3_600_000L, seen, false, false, 100, attachments = attach),
            preview = "Liebe Erika, anbei das Protokoll.")
        val ctx = Rules.Context(setOf("karl@beispiel.test"), { Category.PRIMARY }, now)
        val verein = Rule("1", "Verein", all = true, conditions = listOf(Condition(Condition.Field.FROM, Condition.Op.ENDS, "@turnverein.test"),
            Condition(Condition.Field.ATTACHMENT)))
        assertTrue(Rules.matches(verein, mail("vorstand@turnverein.test", "Protokoll", attach = true), ctx))
        assertFalse(Rules.matches(verein, mail("vorstand@turnverein.test", "Protokoll"), ctx))       // "alle": the attachment is missing
        assertTrue(Rules.matches(verein.copy(all = false), mail("vorstand@turnverein.test", "Protokoll"), ctx))  // "eine" is enough
        val notNews = Rule("2", "x", true, listOf(Condition(Condition.Field.SUBJECT, Condition.Op.NOT_CONTAINS, "newsletter")))
        assertTrue(Rules.matches(notNews, mail("a@b.test", "Hallo"), ctx))
        assertFalse(Rules.matches(notNews, mail("a@b.test", "Newsletter Oktober"), ctx))
        assertTrue(Rules.matches(Rule("3", "x", true, listOf(Condition(Condition.Field.VIP))), mail("karl@beispiel.test", "Hi"), ctx))
        assertTrue(Rules.matches(Rule("4", "x", true, listOf(Condition(Condition.Field.CONTENT, value = "protokoll"))), mail("a@b.test", "Hi"), ctx))
        // Empty text conditions never match everything by accident.
        assertFalse(Rules.matches(Rule("5", "x", true, listOf(Condition(Condition.Field.SUBJECT))), mail("a@b.test", "Hi"), ctx))
        // Kept and read back unchanged.
        val r = verein.copy(actions = listOf(RuleAction(RuleAction.Kind.MOVE, "Verein"), RuleAction(RuleAction.Kind.FLAG, "4")), on = false)
        assertEquals(listOf(r), Rules.decode(Rules.encode(listOf(r))))
    }

    /** A rule acts on mails arriving after it – not on the old inbox at the first sync – on the server and on the phone. */
    @Test
    fun ruleOnNewMail() {
        greenMail.setUser(erika, erika, "geheim")
        val client = MailClient(imap, smtp, "geheim")
        client.store { s -> s.getFolder("Rechnungen").create(Folder.HOLDS_MESSAGES) }
        fun send(from: String, subject: String) = client.send(client.newMessage().apply {
            setFrom(InternetAddress(from)); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); this.subject = subject; setText("Hallo Erika.", "utf-8")
        }, null)
        send("stadtwerke@beispiel.test", "Rechnung September")
        greenMail.waitForIncomingEmail(5000, 1)
        val store = store()
        val id = store.addAccount("Erika", erika, imap, smtp)
        val account = store.accounts().single()
        store.setSetting(Rules.RULES, Rules.encode(listOf(
            Rule("r1", "Rechnungen ablegen", true, listOf(Condition(Condition.Field.SUBJECT, value = "rechnung")),
                listOf(RuleAction(RuleAction.Kind.FLAG, "4"), RuleAction(RuleAction.Kind.MOVE, "Rechnungen"))),
            Rule("r2", "Karl weiterleiten", true, listOf(Condition(Condition.Field.FROM, value = "karl@")),
                listOf(RuleAction(RuleAction.Kind.FORWARD, "bernd@beispiel.test"))),
            Rule("r3", "Aus", true, listOf(Condition(Condition.Field.SUBJECT, value = "grill")), listOf(RuleAction(RuleAction.Kind.TRASH)), on = false),
        )))
        val sync = Sync(store) { MailClient(it.imap, it.smtp, "geheim") }
        sync.account(account)
        // First sync: the old bill stays in the inbox.
        assertEquals(listOf("Rechnung September"), client.headers("INBOX").map { it.subject })

        send("stadtwerke@beispiel.test", "Rechnung Oktober")
        send("karl@beispiel.test", "Grillfest")
        greenMail.waitForIncomingEmail(5000, 3)
        val result = sync.account(account)
        // Moved and flagged blue on the server, gone from the inbox here, no notification for it.
        val moved = client.headers("Rechnungen").single()
        assertEquals("Rechnung Oktober", moved.subject)
        assertTrue(moved.flagged); assertEquals(4, moved.flagColor)
        assertFalse(store.list(listOf(id to "INBOX")).any { it.header.subject == "Rechnung Oktober" })
        assertEquals(listOf("Grillfest"), result.newInInbox.map { it.header.subject })
        // Karl's mail is forwarded through the Postausgang; the switched-off rule did nothing.
        val queued = store.outbox().single()
        val draft = DraftJson.decode(queued.draft)!!
        assertEquals("bernd@beispiel.test", draft.to)
        assertTrue(draft.subject.contains("Grillfest"))
        assertTrue(client.headers("INBOX").any { it.subject == "Grillfest" })
    }
}
