package io.github.veritasx1.limail

import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Category.Companion.Signs
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Posteingang mit Kategorien (card 961b209e): the rules, and the header lines coming with the list – invented mails. */
class CategoryTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private val list = Signs(listUnsubscribe = true)

    @Test
    fun rules() {
        // People stay Primär – also when they mention a parcel or being on the way.
        assertEquals(Category.PRIMARY, Category.of("karl@beispiel.test", "Bin unterwegs, Paket bringe ich mit", Signs()))
        // A bill is a transaction, from anyone.
        assertEquals(Category.TRANSACTIONS, Category.of("karl@beispiel.test", "Rechnung Gartenarbeit", Signs()))
        assertEquals(Category.TRANSACTIONS, Category.of("versand@shop.test", "Ihr Paket ist unterwegs", Signs(autoSubmitted = "auto-generated")))
        assertEquals(Category.TRANSACTIONS, Category.of("noreply@shop.test", "Your order has shipped", Signs()))
        // Mailing lists: offers are Werbeaktionen, the rest Updates.
        assertEquals(Category.PROMOTIONS, Category.of("news@shop.test", "Nur heute: 20 % auf alles", list))
        assertEquals(Category.PROMOTIONS, Category.of("hallo@shop.test", "Dein Gutschein wartet", list))
        assertEquals(Category.UPDATES, Category.of("verein@beispiel.test", "Neue Kurszeiten ab November", list))
        // Michelle 07.10.: a parcel service without list headers or a no-reply address.
        assertEquals(Category.TRANSACTIONS, Category.of("paketdienst@beispiel.test", "Ihre Sendung ist unterwegs", Signs()))
        assertEquals(Category.UPDATES, Category.of("notifications@forum.test", "Neue Antwort in deinem Thema", Signs()))
        assertEquals(Category.UPDATES, Category.of("x@liste.test", "Protokoll der Sitzung", Signs(precedence = "bulk")))
        // Codes are wanted now: Primär, even from a machine.
        assertEquals(Category.PRIMARY, Category.of("noreply@bank.test", "Ihr Sicherheitscode", list))
        // "Auto-Submitted: no" is a person.
        assertEquals(Category.PRIMARY, Category.of("lisa@beispiel.test", "Fotos vom Ausflug", Signs(autoSubmitted = "no")))
    }

    /** The header lines arrive with the list (no mail body loaded) and decide the category. */
    @Test
    fun fromServer() {
        val erika = "erika@beispiel.test"
        greenMail.setUser(erika, erika, "a")
        val mail = MailClient(Server("127.0.0.1", ServerSetupTest.IMAP.port, Security.PLAIN, erika),
            Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, erika), "a")
        fun send(from: String, subject: String, vararg lines: Pair<String, String>) = mail.send(mail.newMessage().apply {
            setFrom(InternetAddress(from)); setRecipient(Message.RecipientType.TO, InternetAddress(erika)); this.subject = subject
            setText("…", "utf-8"); lines.forEach { (k, v) -> setHeader(k, v) }
        }, null)
        send("karl@beispiel.test", "Grillfest am Samstag")
        send("verein@beispiel.test", "Neue Kurszeiten", "List-Id" to "<verein.beispiel.test>")
        send("angebote@shop.test", "Sommer-Sale: 30 % Rabatt", "List-Unsubscribe" to "<mailto:weg@shop.test>")
        send("shop@shop.test", "Ihre Bestellung ist unterwegs", "Auto-Submitted" to "auto-generated")
        greenMail.waitForIncomingEmail(5000, 4)
        val got = mail.headers("INBOX").associate { it.subject to it.category }
        assertEquals(Category.PRIMARY, got["Grillfest am Samstag"])
        assertEquals(Category.UPDATES, got["Neue Kurszeiten"])
        assertEquals(Category.PROMOTIONS, got["Sommer-Sale: 30 % Rabatt"])
        assertEquals(Category.TRANSACTIONS, got["Ihre Bestellung ist unterwegs"])
    }
}
