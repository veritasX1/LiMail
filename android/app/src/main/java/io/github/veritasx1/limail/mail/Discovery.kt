package io.github.veritasx1.limail.mail

import org.w3c.dom.Element
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

/** How a connection is protected: TLS from the first byte (993, 465) or upgraded with STARTTLS (143, 587). */
enum class Security {
    SSL, STARTTLS,
    /** Unprotected – only for the test server inside the unit tests; never offered or discovered. */
    PLAIN,
}

/** [pin]: SHA-256 of the one certificate the user chose to trust (see [Trust]); null = the phone's authorities. */
data class Server(val host: String, val port: Int, val security: Security, val username: String, val pin: String? = null)

/** Incoming (IMAP) and outgoing (SMTP) server of one account, and where we learned them. */
data class ServerSettings(
    val imap: Server,
    val smtp: Server,
    val source: Source,
    /** The provider wants an app password (two-factor accounts) – the setup sheet says so. */
    val appPassword: Boolean = false,
    /** The provider only allows its own sign-in (OAuth), not planned before 0.2 – said honestly. */
    val oauthOnly: Boolean = false,
) {
    enum class Source { BUILT_IN, MX, AUTOCONFIG, SRV, GUESS }
}

/**
 * Finds the mail servers for an address, like Apple's "Add Account" (card 12148c83).
 *
 * Privacy first: the well-known providers are built in, so nobody learns which provider the user has.
 * After that LiMail asks only the user's own domain (its autoconfig file, its DNS) – never a directory
 * service such as Mozilla's ISPDB. Each step is a function so tests run without a network.
 */
class Discovery(
    private val fetch: (String) -> String? = ::httpsGet,
    private val mx: (String) -> List<String> = Dns::mx,
    private val srv: (String) -> List<Pair<String, Int>> = Dns::srv,
) {
    fun find(address: String): ServerSettings? {
        val email = address.trim()
        val domain = email.substringAfterLast('@', "").lowercase()
        if (domain.isEmpty() || '.' !in domain) return null
        Providers.byDomain(domain)?.let { return it.settings(email, ServerSettings.Source.BUILT_IN) }
        autoconfig(domain, email)?.let { return it }
        // A domain of its own at a known host (Google Workspace, IONOS, mailbox.org …): its MX tells.
        for (host in runCatching { mx(domain) }.getOrDefault(emptyList())) {
            Providers.byMx(host.lowercase().trimEnd('.'))?.let { return it.settings(email, ServerSettings.Source.MX) }
        }
        fromSrv(domain, email)?.let { return it }
        return null
    }

    /** The guesses the setup sheet tries one by one when nothing above knew the domain. */
    fun guesses(address: String): List<ServerSettings> {
        val email = address.trim()
        val domain = email.substringAfterLast('@').lowercase()
        return listOf("imap.$domain" to "smtp.$domain", "mail.$domain" to "mail.$domain").map { (imap, smtp) ->
            ServerSettings(Server(imap, 993, Security.SSL, email), Server(smtp, 465, Security.SSL, email), ServerSettings.Source.GUESS)
        }
    }

    private fun autoconfig(domain: String, email: String): ServerSettings? {
        val urls = listOf(
            // The address encoded: a raw „+“ becomes a space, „&“ or „#“ cut the parameter (Michelle 2dd41117)
            "https://autoconfig.$domain/mail/config-v1.1.xml?emailaddress=" + java.net.URLEncoder.encode(email, "UTF-8").replace("%40", "@"),
            "https://$domain/.well-known/autoconfig/mail/config-v1.1.xml",
        )
        for (url in urls) {
            val xml = runCatching { fetch(url) }.getOrNull() ?: continue
            parseAutoconfig(xml, email)?.let { return it }
        }
        return null
    }

    private fun fromSrv(domain: String, email: String): ServerSettings? {
        fun first(service: String) = runCatching { srv("$service._tcp.$domain") }.getOrDefault(emptyList())
            .firstOrNull { it.first.isNotBlank() && it.first != "." }
        val imap = first("_imaps")?.let { Server(it.first.trimEnd('.'), it.second, Security.SSL, email) }
            ?: first("_imap")?.let { Server(it.first.trimEnd('.'), it.second, Security.STARTTLS, email) }
        val smtp = first("_submissions")?.let { Server(it.first.trimEnd('.'), it.second, Security.SSL, email) }
            ?: first("_submission")?.let { Server(it.first.trimEnd('.'), it.second, Security.STARTTLS, email) }
        return if (imap != null && smtp != null) ServerSettings(imap, smtp, ServerSettings.Source.SRV) else null
    }

    companion object {
        /** Mozilla's autoconfig format (also what providers publish themselves). Plain-text servers are left out. */
        fun parseAutoconfig(xml: String, email: String): ServerSettings? {
            val doc = runCatching {
                DocumentBuilderFactory.newInstance().apply {
                    // No outside entities or DTDs: the file comes from the network.
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    isExpandEntityReferences = false
                }.newDocumentBuilder().parse(xml.byteInputStream())
            }.getOrNull() ?: return null
            val local = email.substringBefore('@')
            val domain = email.substringAfterLast('@')
            fun server(tag: String, type: String): Server? {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val e = nodes.item(i) as Element
                    if (e.getAttribute("type") != type) continue
                    fun text(name: String) = e.getElementsByTagName(name).item(0)?.textContent?.trim().orEmpty()
                    val security = when (text("socketType").uppercase()) {
                        "SSL" -> Security.SSL
                        "STARTTLS" -> Security.STARTTLS
                        else -> continue
                    }
                    val host = text("hostname").replace("%EMAILDOMAIN%", domain)
                    val port = text("port").toIntOrNull() ?: continue
                    val user = text("username").replace("%EMAILADDRESS%", email).replace("%EMAILLOCALPART%", local)
                        .replace("%EMAILDOMAIN%", domain).ifEmpty { email }
                    if (host.isNotEmpty()) return Server(host, port, security, user)
                }
                return null
            }
            val imap = server("incomingServer", "imap") ?: return null
            val smtp = server("outgoingServer", "smtp") ?: return null
            return ServerSettings(imap, smtp, ServerSettings.Source.AUTOCONFIG)
        }

        fun httpsGet(url: String): String? {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false  // a redirect could leave https or the domain
            return try {
                if (connection.responseCode != 200) null
                else connection.inputStream.use { it.readLimited(256 * 1024) }
            } finally {
                connection.disconnect()
            }
        }

        private fun InputStream.readLimited(limit: Int): String? {
            val bytes = readNBytes(limit + 1)
            return if (bytes.size > limit) null else bytes.decodeToString()
        }
    }
}

/** DNS questions through dnsjava (MX and SRV are not in Android's resolver API). */
object Dns {
    /** dnsjava reads the network's DNS servers once and keeps them; read when no network was up yet, it would stay on
     *  127.0.0.1 for the whole process (Michelle 07.10.). So: the current network's servers before every question. */
    private fun fresh() = runCatching { org.xbill.DNS.ResolverConfig.refresh(); org.xbill.DNS.Lookup.refreshDefault() }

    fun mx(domain: String): List<String> =
        (org.xbill.DNS.Lookup(domain.also { fresh() }, org.xbill.DNS.Type.MX).run() ?: emptyArray())
            .filterIsInstance<org.xbill.DNS.MXRecord>().sortedBy { it.priority }.map { it.target.toString(true) }

    fun srv(name: String): List<Pair<String, Int>> =
        (org.xbill.DNS.Lookup(name.also { fresh() }, org.xbill.DNS.Type.SRV).run() ?: emptyArray())
            .filterIsInstance<org.xbill.DNS.SRVRecord>().sortedWith(compareBy({ it.priority }, { -it.weight }))
            .map { it.target.toString(true) to it.port }
}
