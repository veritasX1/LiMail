package io.github.veritasx1.limail.mail

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Anmelden mit Google-/Microsoft-Konto (card a6a0b680) – twin of linux/limail/mail/oauth.py. OAuth 2.0 for native apps
 * (RFC 8252): the sign-in happens in the user's own browser, never inside LiMail; the answer comes back to 127.0.0.1 on
 * the phone (loopback) and is bound to this attempt by PKCE (RFC 7636) and a random state. IMAP/SMTP then use XOAUTH2.
 * Only the refresh token is kept (in the vault, like a password). The app registrations come from the shared
 * oauth_clients.json; empty = switched off, and the setup sheet suggests an app password as before.
 */
object OAuth {
    const val GOOGLE = "google"
    const val MICROSOFT = "microsoft"

    data class Config(val name: String, val auth: String, val token: String, val scopes: List<String>, val extra: Map<String, String>,
                      val domains: Set<String>, val mx: List<String>)

    val PROVIDERS = mapOf(
        GOOGLE to Config("Google", "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token",
            listOf("https://mail.google.com/"), mapOf("access_type" to "offline", "prompt" to "consent"),
            setOf("gmail.com", "googlemail.com"), listOf(".google.com", ".googlemail.com")),
        MICROSOFT to Config("Microsoft", "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
            "https://login.microsoftonline.com/common/oauth2/v2.0/token",
            listOf("https://outlook.office.com/IMAP.AccessAsUser.All", "https://outlook.office.com/SMTP.Send", "offline_access"),
            mapOf("prompt" to "select_account"), setOf("outlook.com", "outlook.de", "hotmail.com", "hotmail.de", "live.com", "live.de", "msn.com"),
            listOf(".protection.outlook.com")),
    )

    data class Client(val id: String, val secret: String? = null)

    class OAuthError(message: String) : Exception(message)

    /** The registrations (assets/oauth_clients.json, copied at build time from the Ubuntu app). */
    @Volatile var clients: Map<String, Client> = emptyMap()

    fun loadClients(json: String) {
        clients = runCatching {
            val o = JSONObject(json)
            PROVIDERS.keys.mapNotNull { key ->
                o.optJSONObject(key)?.let { c -> c.optString("client_id").takeIf { it.isNotBlank() }?.let { key to Client(it, c.optString("client_secret").ifBlank { null }) } }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun available(provider: String) = provider in PROVIDERS && clients[provider] != null

    fun providerFor(email: String, mx: List<String> = emptyList()): String? {
        val domain = email.substringAfterLast('@').lowercase()
        PROVIDERS.forEach { (k, p) -> if (domain in p.domains) return k }
        for (host in mx) PROVIDERS.forEach { (k, p) -> if (p.mx.any { host.lowercase().trimEnd('.').endsWith(it) }) return k }
        return null
    }

    data class Tokens(val access: String, val refresh: String?, val expiresAt: Long)

    private fun random(bytes: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun post(url: String, fields: Map<String, String>): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"; connection.doOutput = true; connection.connectTimeout = 20_000; connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "LiMail")
        try {
            connection.outputStream.use { it.write(fields.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray()) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            if (code !in 200..299) {
                if (json.optString("error") == "invalid_grant") throw OAuthError("Die Anmeldung ist abgelaufen oder wurde widerrufen. Bitte melde dich erneut an.")
                throw OAuthError("Der Anbieter hat die Anmeldung abgelehnt (${json.optString("error").ifEmpty { code.toString() }}).")
            }
            return json
        } catch (e: java.io.IOException) {
            throw OAuthError("Keine Verbindung zum Anbieter.")
        } finally {
            connection.disconnect()
        }
    }

    /** One sign-in: [url] for the browser, then [await] for the tokens. */
    class Flow(val provider: String, private val loginHint: String = "", private val config: Config = PROVIDERS.getValue(provider),
               private val client: Client? = clients[provider]) {
        private val verifier = random(48)
        private val state = random(18)
        private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
        val redirect = "http://127.0.0.1:${socket.localPort}/"

        init {
            if (client == null) { socket.close(); throw OAuthError("Die Anmeldung mit ${config.name} ist in dieser LiMail noch nicht eingerichtet.") }
        }

        val url: String get() {
            val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
            val params = linkedMapOf("client_id" to client!!.id, "redirect_uri" to redirect, "response_type" to "code",
                "scope" to config.scopes.joinToString(" "), "state" to state, "code_challenge" to challenge, "code_challenge_method" to "S256") + config.extra +
                (if (loginHint.isNotBlank()) mapOf("login_hint" to loginHint) else emptyMap())
            return config.auth + "?" + params.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
        }

        /** Waits for the browser's return (up to [timeoutMs]); [cancelled] gives up early. */
        fun await(timeoutMs: Long = 600_000, cancelled: () -> Boolean = { false }): Tokens {
            val end = System.currentTimeMillis() + timeoutMs
            val answer: Map<String, String>
            try {
                while (true) {
                    if (cancelled() || System.currentTimeMillis() > end) throw OAuthError("Die Anmeldung wurde nicht abgeschlossen.")
                    val s = try { socket.accept() } catch (e: java.net.SocketTimeoutException) { continue }
                    val line = s.getInputStream().bufferedReader().readLine().orEmpty()   // GET /?code=…&state=… HTTP/1.1
                    val query = line.substringAfter("?", "").substringBefore(" ")
                    val got = query.split("&").filter { "=" in it }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    val page = "<!doctype html><meta charset=utf-8><title>LiMail</title><body style='font:16px sans-serif;margin:2em'><h2>LiMail</h2><p>" +
                        (if ("code" in got) "Angemeldet. Du kannst zu LiMail zurückkehren." else "Die Anmeldung wurde abgebrochen.") + "</p>"
                    val bytes = page.toByteArray()
                    s.getOutputStream().use { it.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + bytes) }
                    s.close()
                    if (got.isEmpty()) continue   // a favicon request or similar
                    answer = got
                    break
                }
            } finally {
                runCatching { socket.close() }
            }
            if (answer["state"] != state) throw OAuthError("Die Antwort passt nicht zu dieser Anmeldung – sie wurde verworfen.")
            val code = answer["code"] ?: throw OAuthError(if (answer["error"] in setOf(null, "access_denied")) "Die Anmeldung wurde abgebrochen." else "Der Anbieter meldet: ${answer["error"]}")
            val fields = mutableMapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "client_id" to client!!.id,
                "code_verifier" to verifier)
            client.secret?.let { fields["client_secret"] = it }
            val body = post(config.token, fields)
            val access = body.optString("access_token").ifEmpty { throw OAuthError("Der Anbieter hat keinen Zugang ausgestellt.") }
            return Tokens(access, body.optString("refresh_token").ifEmpty { null }, System.currentTimeMillis() + body.optLong("expires_in", 3600) * 1000)
        }

        fun close() = runCatching { socket.close() }
    }

    /** Access tokens for one account, renewed from the refresh token shortly before they run out. */
    class Session(private val provider: String, @Volatile var refreshToken: String, private val config: Config = PROVIDERS.getValue(provider),
                  private val client: Client? = clients[provider], private val onNewRefresh: (String) -> Unit = {}) {
        private var access: String? = null
        private var until = 0L

        @Synchronized fun accessToken(): String {
            access?.let { if (System.currentTimeMillis() < until - 60_000) return it }
            val c = client ?: throw OAuthError("Die Anmeldung mit ${config.name} ist in dieser LiMail nicht eingerichtet.")
            val fields = mutableMapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to c.id, "scope" to config.scopes.joinToString(" "))
            c.secret?.let { fields["client_secret"] = it }
            val body = post(config.token, fields)
            val token = body.getString("access_token")
            access = token
            until = System.currentTimeMillis() + body.optLong("expires_in", 3600) * 1000
            body.optString("refresh_token").takeIf { it.isNotBlank() && it != refreshToken }?.let {
                // Microsoft hands out a new refresh token now and then: keep it, the old one stops working.
                refreshToken = it; onNewRefresh(it)
            }
            return token
        }
    }

    fun xoauth2(user: String, access: String) = "user=$user\u0001auth=Bearer $access\u0001\u0001"
}
