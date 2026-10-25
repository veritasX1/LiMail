package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.data.Keychain
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.Draft
import io.github.veritasx1.limail.mail.Secure
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Verschlüsselung und Signatur end to end on the phone (card a43b03f3): two LiMails, a test server, invented people. */
@RunWith(RobolectricTestRunner::class)
class SecureSendTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP_IMAP)

    private class Map(val m: MutableMap<Long, String> = mutableMapOf()) : Passwords {
        override fun password(account: Long) = m[account]
        override fun setPassword(account: Long, password: String) { m[account] = password }
        override fun forget(account: Long) { m.remove(account) }
    }

    private val dir = listOf(File("../../shared/secure"), File("../shared/secure")).first { it.exists() }
    private val ca = Secure.readCert(File(dir, "ca.pem").readBytes())

    private class Phone(val store: MailStore, val backend: PhoneBackend, val account: Long)

    private fun phone(user: String, password: String): Phone {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = { port: Int -> Server("127.0.0.1", port, Security.PLAIN, user) }
        val id = store.addAccount(user.substringBefore('@').replaceFirstChar { it.uppercase() }, user, server(ServerSetupTest.IMAP.port), server(ServerSetupTest.SMTP.port))
        val passwords = Map().apply { setPassword(id, password) }
        store.setSetting("profi_verschluesselung", "1")
        return Phone(store, PhoneBackend(store, passwords, keychain = Keychain(store) { setOf(ca) }), id)
    }

    @Test fun smimeCertificateLearntThenEncryptedReply() {
        greenMail.setUser("erika@limail.test", "erika@limail.test", "a")
        greenMail.setUser("bernd@limail.test", "bernd@limail.test", "b")
        val erika = phone("erika@limail.test", "a")
        val bernd = phone("bernd@limail.test", "b")
        erika.backend.keychain.importP12(erika.account, File(dir, "erika.p12").readBytes(), "test")
        bernd.backend.keychain.importP12(bernd.account, File(dir, "bernd.p12").readBytes(), "test")
        erika.backend.sync(); bernd.backend.sync()

        val first = erika.backend.send(Draft(erika.account, to = "bernd@limail.test", subject = "Geheim", text = "x", encrypt = true))
        assertTrue(first!!.contains("bernd@limail.test"))   // no certificate of Bernd yet
        assertNull(bernd.backend.send(Draft(bernd.account, to = "erika@limail.test", subject = "Mein Zertifikat", text = "Hallo Erika", sign = true)))
        greenMail.waitForIncomingEmail(5000, 1)
        erika.backend.sync()
        val signed = erika.store.list(listOf(erika.account to "INBOX")).single()
        val body = erika.backend.body(signed)!!
        assertTrue(body.security.toString(), body.security!!.signed && body.security!!.signatureOk && body.security!!.trusted)
        assertNotNull(erika.store.certificate("bernd@limail.test"))

        // A blind copy to someone without a certificate: refused, rather than sending it to Erna unencrypted.
        val refused = erika.backend.send(Draft(erika.account, to = "bernd@limail.test", bcc = "erna@limail.test", subject = "Geheim",
            text = "x", sign = true, encrypt = true))
        assertTrue(refused!!.contains("erna@limail.test"))
        // Signed only, with a blind copy: the Bcc line stays off the wire (and out of the signed part).
        assertNull(erika.backend.send(Draft(erika.account, to = "bernd@limail.test", bcc = "erna@limail.test", subject = "Signiert mit Bcc",
            text = "Gruß", sign = true)))
        greenMail.waitForIncomingEmail(5000, 3)
        val signedWire = greenMail.receivedMessages.map { GreenMailUtil.getWholeMessage(it) }.last { it.contains("Subject: Signiert mit Bcc") }
        assertFalse("Bcc must not travel", signedWire.contains("erna@limail.test"))
        assertNull(erika.backend.send(Draft(erika.account, to = "bernd@limail.test", subject = "Geheim",
            text = "Der Schlüssel liegt unter der Matte.", sign = true, encrypt = true)))
        greenMail.waitForIncomingEmail(5000, 4)
        val wire = greenMail.receivedMessages.map { GreenMailUtil.getWholeMessage(it) }.last { it.contains("Subject: Geheim") }
        assertFalse(wire.contains("Matte"))
        bernd.backend.sync()
        val got = bernd.store.list(listOf(bernd.account to "INBOX")).single { it.header.subject == "Geheim" }
        assertTrue(got.preview, got.preview.startsWith("Der Schlüssel"))
        val opened = bernd.backend.body(got)!!
        assertTrue(opened.security.toString(), opened.security!!.encrypted && opened.security!!.decrypted && opened.security!!.signatureOk)
        assertTrue(opened.text!!.contains("Matte"))
    }

    @Test fun pgpAutocryptThenEncryptedReply() {
        greenMail.setUser("erika@limail.test", "erika@limail.test", "a")
        greenMail.setUser("bernd@limail.test", "bernd@limail.test", "b")
        val erika = phone("erika@limail.test", "a")
        val bernd = phone("bernd@limail.test", "b")
        erika.backend.keychain.createPgp(erika.store.accounts().single())
        bernd.backend.keychain.createPgp(bernd.store.accounts().single())
        erika.backend.sync(); bernd.backend.sync()
        assertNull(erika.backend.send(Draft(erika.account, to = "bernd@limail.test", subject = "Hallo", text = "Hallo Bernd")))
        greenMail.waitForIncomingEmail(5000, 1)
        assertTrue(GreenMailUtil.getWholeMessage(greenMail.receivedMessages.last()).contains("Autocrypt: addr=erika@limail.test;"))
        bernd.backend.sync()
        bernd.backend.body(bernd.store.list(listOf(bernd.account to "INBOX")).single())
        assertEquals(emptyList<String>(), bernd.backend.keychain.missing(Secure.PGP, listOf("erika@limail.test")))
        assertNull(bernd.backend.send(Draft(bernd.account, to = "erika@limail.test", subject = "Re: Hallo", text = "Ganz geheim zurück", sign = true, encrypt = true)))
        greenMail.waitForIncomingEmail(5000, 2)
        assertFalse(GreenMailUtil.getWholeMessage(greenMail.receivedMessages.last()).contains("geheim zur"))
        erika.backend.sync()
        val m = erika.store.list(listOf(erika.account to "INBOX")).single { it.header.subject == "Re: Hallo" }
        val opened = erika.backend.body(m)!!
        assertTrue(opened.security.toString(), opened.security!!.kind == Secure.PGP && opened.security!!.decrypted)
        assertTrue(opened.text!!.contains("Ganz geheim zurück"))
    }
}
