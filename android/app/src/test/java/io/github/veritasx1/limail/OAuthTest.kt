package io.github.veritasx1.limail

import com.icegreen.greenmail.junit4.GreenMailRule
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.veritasx1.limail.mail.MailClient
import io.github.veritasx1.limail.mail.OAuth
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/** Anmelden mit Google-/Microsoft-Konto (card a6a0b680) on the phone: browser sign-in with PKCE and state, XOAUTH2 for SMTP
 *  (GreenMail) and IMAP (a minimal server that only listens to the sign-in), tokens renewed and rotated. Invented users. */
@RunWith(RobolectricTestRunner::class)
class OAuthTest {
    @get:Rule
    val greenMail = GreenMailRule(ServerSetupTest.SMTP)

    /** In the role of Google/Microsoft: /auth answers like a browser after signing in, /token checks PKCE. Plain sockets. */
    private class Provider : AutoCloseable {
        val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val base get() = "http://127.0.0.1:${socket.localPort}"
        val codes = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()   // code → (challenge, redirect)
        @Volatile var rotate = false
        @Volatile var expires = 3600
        @Volatile var refreshes = 0
        val refreshTokens: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        private fun form(text: String) = text.split("&").filter { "=" in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { s.use { handle(it) } }
                }
            }
        }

        private fun handle(s: java.net.Socket) {
            val input = s.getInputStream().bufferedReader()
            val request = input.readLine() ?: return
            var length = 0
            while (true) { val h = input.readLine() ?: break; if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toInt() }
            val out = s.getOutputStream()
            val (method, target) = request.split(' ').let { it[0] to it[1] }
            if (method == "GET" && target.startsWith("/auth")) {
                val q = form(target.substringAfter('?'))
                val code = "code-" + codes.size
                codes[code] = q.getValue("code_challenge") to q.getValue("redirect_uri")
                out.write(("HTTP/1.1 302 Found\r\nLocation: " + q.getValue("redirect_uri") + "?code=$code&state=" + q.getValue("state") +
                    "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                return
            }
            val f = form(String(CharArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }))
            val (status, body) = when (f["grant_type"]) {
                "authorization_code" -> {
                    val (challenge, redirect) = codes.remove(f["code"]) ?: ("" to "")
                    val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(f["code_verifier"].orEmpty().toByteArray()))
                    if (proof != challenge || redirect != f["redirect_uri"]) 400 to """{"error":"invalid_grant"}"""
                    else { refreshTokens += "refresh-1"; 200 to """{"access_token":"tok-erika","refresh_token":"refresh-1","expires_in":$expires}""" }
                }
                "refresh_token" -> if (f["refresh_token"] !in refreshTokens) 400 to """{"error":"invalid_grant"}""" else {
                    refreshes++
                    val next = if (rotate) "refresh-${refreshes + 1}".also { refreshTokens.clear(); refreshTokens += it } else null
                    200 to ("""{"access_token":"tok-erika","expires_in":$expires""" + (next?.let { ""","refresh_token":"$it"""" } ?: "") + "}")
                }
                else -> 400 to """{"error":"unsupported_grant_type"}"""
            }
            val bytes = body.toByteArray()
            out.write(("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + bytes)
        }

        fun config() = OAuth.Config("Testanbieter", "$base/auth", "$base/token", listOf("mail"), emptyMap(), emptySet(), emptyList())
        override fun close() = socket.close()
    }

    private fun browse(url: String) = runCatching {
        (URL(url).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = true; connectTimeout = 5000; readTimeout = 5000 }.inputStream.readBytes()
    }

    @Test fun signInWithPkceAndRenewal() = Provider().use { p ->
        val flow = OAuth.Flow("test", "erika@limail.test", p.config(), OAuth.Client("limail-test"))
        assertTrue(flow.redirect.startsWith("http://127.0.0.1:"))
        thread { Thread.sleep(200); browse(flow.url) }
        val tokens = flow.await(timeoutMs = 10_000)
        assertEquals("tok-erika", tokens.access)
        assertEquals("refresh-1", tokens.refresh)
        // Expired at once and rotated (like Microsoft): the session renews and hands on the new refresh token.
        p.expires = 1; p.rotate = true
        var kept: String? = null
        val session = OAuth.Session("test", "refresh-1", p.config(), OAuth.Client("limail-test")) { kept = it }
        session.accessToken(); session.accessToken()
        assertEquals(2, p.refreshes)
        assertEquals("refresh-3", kept)
        // Revoked at the provider: said in words.
        p.refreshTokens.clear()
        val error = runCatching { session.accessToken() }.exceptionOrNull()
        assertTrue(error?.message.orEmpty(), error is OAuth.OAuthError && error.message!!.contains("abgelaufen"))
    }

    @Test fun notConfiguredIsHonest() {
        OAuth.clients = emptyMap()
        assertTrue(!OAuth.available(OAuth.GOOGLE))
        assertTrue(runCatching { OAuth.Flow(OAuth.GOOGLE) }.exceptionOrNull() is OAuth.OAuthError)
        assertEquals(OAuth.MICROSOFT, OAuth.providerFor("chef@firma.de", listOf("firma-de.mail.protection.outlook.com.")))
        assertEquals(OAuth.GOOGLE, OAuth.providerFor("max@gmail.com"))
    }

    @Test fun xoauth2ForSmtpAndImap() {
        // SMTP: GreenMail checks XOAUTH2 (the token stands where a password would).
        greenMail.setUser("erika@limail.test", "erika@limail.test", "tok-erika")
        val smtp = Server("127.0.0.1", ServerSetupTest.SMTP.port, Security.PLAIN, "erika@limail.test")
        // IMAP: a minimal server that records how LiMail signs in.
        val heard = mutableListOf<String>()
        val imapSocket = ServerSocket(0)
        thread(isDaemon = true) {
            imapSocket.accept().use { s ->
                val input = s.getInputStream().bufferedReader(); val out = s.getOutputStream()
                fun say(line: String) { out.write((line + "\r\n").toByteArray()); out.flush() }
                say("* OK [CAPABILITY IMAP4rev1 AUTH=XOAUTH2 SASL-IR] test")
                while (true) {
                    val line = input.readLine() ?: break
                    val tag = line.substringBefore(' ')
                    val cmd = line.substringAfter(' ').uppercase()
                    when {
                        cmd.startsWith("CAPABILITY") -> { say("* CAPABILITY IMAP4rev1 AUTH=XOAUTH2 SASL-IR"); say("$tag OK") }
                        cmd.startsWith("AUTHENTICATE XOAUTH2") -> {
                            val payload = line.split(' ').getOrNull(3) ?: run { say("+ "); input.readLine() }
                            heard += String(Base64.getDecoder().decode(payload))
                            say("$tag OK authenticated")
                        }
                        cmd.startsWith("LIST") -> { say("* LIST (\\HasNoChildren) \"/\" INBOX"); say("$tag OK") }
                        cmd.startsWith("STATUS") || cmd.startsWith("EXAMINE") || cmd.startsWith("SELECT") -> {
                            say("* STATUS INBOX (MESSAGES 0 UNSEEN 0)"); say("* 0 EXISTS"); say("$tag OK")
                        }
                        cmd.startsWith("LOGOUT") -> { say("* BYE"); say("$tag OK"); break }
                        else -> say("$tag OK")
                    }
                }
            }
        }
        val client = MailClient(Server("127.0.0.1", imapSocket.localPort, Security.PLAIN, "erika@limail.test"), smtp, "", token = { "tok-erika" })
        client.mailboxes()
        assertEquals(listOf("user=erika@limail.test\u0001auth=Bearer tok-erika\u0001\u0001"), heard)
        val message = client.newMessage().apply {
            setFrom(jakarta.mail.internet.InternetAddress("erika@limail.test")); setRecipients(jakarta.mail.Message.RecipientType.TO, "erika@limail.test")
            subject = "Per XOAUTH2"; setText("Hallo", "utf-8")
        }
        client.send(message, null)
        greenMail.waitForIncomingEmail(5000, 1)
        assertEquals("Per XOAUTH2", greenMail.receivedMessages.single().subject)
    }
}
