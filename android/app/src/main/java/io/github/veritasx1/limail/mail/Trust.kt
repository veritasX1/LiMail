package io.github.veritasx1.limail.mail

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** The server's certificate could not be verified – what Apple's "Identität des Servers kann nicht
 *  überprüft werden" shows: who it claims to be, who issued it, until when, and its fingerprint. */
class UntrustedServer(val host: String, val certificate: X509Certificate) : Exception("untrusted certificate for $host") {
    val fingerprint: String get() = Trust.fingerprint(certificate)
    val subject: String get() = certificate.subjectX500Principal.name
    val issuer: String get() = certificate.issuerX500Principal.name
    val validUntil: Long get() = certificate.notAfter.time
    val selfSigned: Boolean get() = certificate.subjectX500Principal == certificate.issuerX500Principal
}

/**
 * Who LiMail trusts: the phone's certificate authorities, as everywhere – or, after the user said
 * "Fortfahren" in the dialog, exactly the one certificate they saw (pinned by its SHA-256). A pinned
 * account trusts nothing else, so a different certificate later asks again.
 */
object Trust {
    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString(":") { "%02X".format(it) }

    /** Remembers the server's certificate when the check fails, so the caller can ask the user. */
    class Recording(private val pin: String?) : X509TrustManager {
        var rejected: X509Certificate? = null
            private set

        private val system: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull() ?: throw CertificateException("no certificate")
            if (pin != null) {
                if (fingerprint(leaf) == pin) return
                rejected = leaf
                throw CertificateException("certificate changed")
            }
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                rejected = leaf
                throw e
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            throw CertificateException("no client certificates")

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    fun socketFactory(manager: Recording): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory
}
