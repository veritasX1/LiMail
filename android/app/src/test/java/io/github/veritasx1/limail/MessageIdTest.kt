package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.PrivateMimeMessage
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Card e87da5a5: a Message-ID gives nothing away – random, the sender's domain, no host name, and no network lookup. */
class MessageIdTest {
    private fun id(): String {
        val m = PrivateMimeMessage(Session.getInstance(java.util.Properties()))
        m.setFrom(InternetAddress("erna@beispiel.test")); m.setText("…", "utf-8")
        m.saveChanges()
        return m.getHeader("Message-ID").single()
    }

    @Test
    fun randomWithSenderDomain() {
        val a = id(); val b = id()
        assertTrue(a, Regex("<[0-9A-F-]{36}@beispiel\\.test>").matches(a))
        assertNotEquals(a, b)
        val host = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrDefault("")
        assertTrue(host.isEmpty() || !a.contains(host, ignoreCase = true))
    }

    @Test
    fun newsletterToo() {
        val raw = io.github.veritasx1.limail.mail.Newsletter.buildMail(
            io.github.veritasx1.limail.mail.Newsletter.Doc(id = "t", titel = "Test"), io.github.veritasx1.limail.mail.Newsletter.Context(),
            "Erna", "erna@beispiel.test", "bernd@beispiel.test").decodeToString()
        assertTrue(Regex("Message-ID: <[0-9A-F-]{36}@beispiel\\.test>").containsMatchIn(raw))
    }
}
