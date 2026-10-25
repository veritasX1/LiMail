package io.github.veritasx1.limail

import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.mail.UntrustedServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/** A server with a self-made certificate (GreenMail's own, like the test server on the Pi):
 *  LiMail asks first, connects once that exact certificate is trusted, and asks again if it changes. */
class TrustTest {
    companion object {
        private var removed: List<Pair<java.security.Provider, Int>> = emptyList()

        /** Robolectric tests in the same JVM install Conscrypt first; GreenMail's TLS server cannot start
         *  on it (unknown cipher suites). Only for this test, the JVM's own TLS is used. */
        @org.junit.BeforeClass @JvmStatic
        fun plainJavaTls() {
            removed = java.security.Security.getProviders().withIndex()
                .filter { (_, p) -> p.name.contains("Conscrypt", ignoreCase = true) }.map { (i, p) -> p to i + 1 }
            removed.forEach { (p, _) -> java.security.Security.removeProvider(p.name) }
        }

        @org.junit.AfterClass @JvmStatic
        fun restore() {
            removed.forEach { (p, position) -> java.security.Security.insertProviderAt(p, position) }
        }
    }

    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTPS_IMAPS.map { setup -> setup.createCopy().apply { setServerStartupTimeout(20_000L) } }.toTypedArray())

    private val erika = "erika@beispiel.test"

    private fun client(pin: String?) = MailClient(
        Server("127.0.0.1", ServerSetupTest.IMAPS.port, Security.SSL, erika, pin),
        Server("127.0.0.1", ServerSetupTest.SMTPS.port, Security.SSL, erika, pin),
        "geheim",
    )

    private fun untrusted(pin: String?): UntrustedServer = try {
        client(pin).verify()
        fail("should ask about the certificate"); throw IllegalStateException()
    } catch (e: UntrustedServer) {
        e
    }

    @Test
    fun askThenTrustExactlyThisCertificate() {
        greenMail.setUser(erika, erika, "geheim")
        val asked = untrusted(null)
        assertEquals("127.0.0.1", asked.host)
        assertTrue(asked.fingerprint.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
        client(asked.fingerprint).verify()  // "Fortfahren": IMAP and SMTP both connect
        assertEquals(1, client(asked.fingerprint).mailboxes().count { it.name == "INBOX" })
        // A different certificate later (here: a different pin) asks again instead of connecting.
        val other = "00:" + asked.fingerprint.substring(3)
        assertEquals(asked.fingerprint, untrusted(other).fingerprint)
    }
}
