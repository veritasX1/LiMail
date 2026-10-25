package io.github.veritasx1.limail.mail

/**
 * The common providers, built in so that finding the servers asks nobody (see [Discovery]).
 * Settings from each provider's own help pages; checked 2026-10.
 */
data class Provider(
    val name: String,
    val domains: Set<String>,
    val imap: Pair<String, Int>,
    val smtp: Pair<String, Int>,
    val smtpSecurity: Security = Security.SSL,
    /** Hosts of the provider's MX records, for domains of one's own hosted there. */
    val mx: List<String> = emptyList(),
    val appPassword: Boolean = false,
    val oauthOnly: Boolean = false,
) {
    fun settings(email: String, source: ServerSettings.Source) = ServerSettings(
        Server(imap.first, imap.second, Security.SSL, email),
        Server(smtp.first, smtp.second, smtpSecurity, email),
        source, appPassword, oauthOnly,
    )
}

object Providers {
    /** The provider whose IMAP server this is – the default „Beschreibung“ of an account (card 52d5c104). */
    fun byImapHost(host: String): String? = all.firstOrNull { it.imap.first.equals(host, ignoreCase = true) }?.name

    val all = listOf(
        Provider("GMX", setOf("gmx.de", "gmx.net", "gmx.at", "gmx.ch", "gmx.eu"), "imap.gmx.net" to 993, "mail.gmx.net" to 587,
            Security.STARTTLS, mx = listOf(".gmx.net")),
        Provider("GMX.com", setOf("gmx.com", "gmx.us", "gmx.co.uk", "gmx.fr"), "imap.gmx.com" to 993, "mail.gmx.com" to 587, Security.STARTTLS),
        Provider("WEB.DE", setOf("web.de"), "imap.web.de" to 993, "smtp.web.de" to 587, Security.STARTTLS, mx = listOf(".web.de")),
        Provider("Telekom", setOf("t-online.de", "magenta.de"), "secureimap.t-online.de" to 993, "securesmtp.t-online.de" to 465,
            mx = listOf(".t-online.de")),
        Provider("Posteo", setOf("posteo.de", "posteo.net", "posteo.eu", "posteo.at", "posteo.ch", "posteo.org", "posteo.be",
            "posteo.us", "posteo.uk", "posteo.nl", "posteo.fi", "posteo.es", "posteo.it", "posteo.mx", "posteo.ie", "posteo.dk",
            "posteo.com.br", "posteo.cl", "posteo.co", "posteo.gl", "posteo.jp", "posteo.af", "posteo.ca"),
            "posteo.de" to 993, "posteo.de" to 587, Security.STARTTLS, mx = listOf(".posteo.de")),
        Provider("mailbox.org", setOf("mailbox.org"), "imap.mailbox.org" to 993, "smtp.mailbox.org" to 465, mx = listOf(".mailbox.org")),
        Provider("freenet", setOf("freenet.de"), "mx.freenet.de" to 993, "mx.freenet.de" to 587, Security.STARTTLS, mx = listOf(".freenet.de")),
        Provider("IONOS", setOf("online.de", "onlinehome.de", "ionos.de"), "imap.ionos.de" to 993, "smtp.ionos.de" to 465,
            mx = listOf(".kundenserver.de", ".ionos.de", ".ionos.com")),
        Provider("Gmail", setOf("gmail.com", "googlemail.com"), "imap.gmail.com" to 993, "smtp.gmail.com" to 465,
            mx = listOf(".google.com", ".googlemail.com"), appPassword = true),
        Provider("iCloud", setOf("icloud.com", "me.com", "mac.com"), "imap.mail.me.com" to 993, "smtp.mail.me.com" to 587,
            Security.STARTTLS, mx = listOf(".icloud.com"), appPassword = true),
        Provider("Yahoo", setOf("yahoo.com", "yahoo.de", "yahoo.fr", "yahoo.co.uk", "ymail.com"), "imap.mail.yahoo.com" to 993,
            "smtp.mail.yahoo.com" to 465, mx = listOf(".yahoodns.net"), appPassword = true),
        Provider("AOL", setOf("aol.com", "aol.de"), "imap.aol.com" to 993, "smtp.aol.com" to 465, appPassword = true),
        // Microsoft turned off passwords for IMAP on its own addresses: only its sign-in works (0.2).
        Provider("Outlook", setOf("outlook.com", "outlook.de", "hotmail.com", "hotmail.de", "live.com", "live.de", "msn.com"),
            "outlook.office365.com" to 993, "smtp-mail.outlook.com" to 587, Security.STARTTLS,
            mx = listOf(".protection.outlook.com"), oauthOnly = true),
    )

    fun byDomain(domain: String): Provider? = all.firstOrNull { domain.lowercase() in it.domains }

    fun byMx(host: String): Provider? = all.firstOrNull { provider -> provider.mx.any { host.endsWith(it) } }
}
