package io.github.veritasx1.limail.mail

import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSAlgorithm
import org.bouncycastle.cms.CMSEnvelopedData
import org.bouncycastle.cms.CMSEnvelopedDataGenerator
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.KeyAgreeRecipientInformation
import org.bouncycastle.cms.KeyTransRecipientInformation
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder
import org.bouncycastle.cms.jcajce.JceKeyAgreeEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyAgreeRecipientInfoGenerator
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.key.OpenPgpFingerprint
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.pgpainless.util.Passphrase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Verschlüsselung und Signatur (card a43b03f3) – twin of linux/limail/mail/secure.py: S/MIME as Apple Mail does it
 * (CMS with Bouncy Castle) and OpenPGP (PGP/MIME, RFC 3156) with Autocrypt (PGPainless). Standard formats, byte-exact
 * MIME handling, so Thunderbird, Apple Mail, K-9 and the Ubuntu app read LiMail's mails and LiMail reads theirs.
 * The shared test mails in shared/secure/ (made by the Ubuntu app) prove it.
 */
object Secure {
    const val SMIME = "SMIME"
    const val PGP = "PGP"

    private val bc = BouncyCastleProvider()

    class SecureError(message: String) : Exception(message)

    /** What the mail view shows (Apple: lock and seal with a check mark). */
    data class Security(
        val kind: String? = null,
        val encrypted: Boolean = false,
        val decrypted: Boolean = false,
        val signed: Boolean = false,
        val signatureOk: Boolean = false,
        val trusted: Boolean = false,
        val signer: String = "",
        val signerCert: ByteArray? = null,
        val problem: String = "",
        /** PGP: signed with a key LiMail does not know – not checkable, not „ungültig“ (card 96c93a75). */
        val unknownKey: Boolean = false,
        /** Not checked at all: Verschlüsselung und Signatur is off (card 96c93a75) – grey „nicht geprüft“, not red. */
        val unchecked: Boolean = false,
        /** The real subject from protected headers (Thunderbird: outer „...“, card 035f022c). */
        val protectedSubject: String = "",
    ) {
        val any: Boolean get() = encrypted || signed
        override fun equals(other: Any?) = other is Security && other.kind == kind && other.encrypted == encrypted && other.decrypted == decrypted &&
            other.signed == signed && other.signatureOk == signatureOk && other.trusted == trusted && other.signer == signer
        override fun hashCode() = listOf(kind, encrypted, decrypted, signed, signatureOk, trusted, signer).hashCode()
    }

    // ---------- MIME, byte-exact ----------

    fun crlf(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 64)
        for (i in data.indices) {
            if (data[i] == '\n'.code.toByte() && (i == 0 || data[i - 1] != '\r'.code.toByte())) out.write('\r'.code)
            out.write(data[i].toInt())
        }
        return out.toByteArray()
    }

    private fun latin(b: ByteArray) = String(b, Charsets.ISO_8859_1)
    private fun bytes(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** (head, body) of a MIME entity, byte for byte. */
    fun splitHead(entity: ByteArray): Pair<ByteArray, ByteArray> {
        val text = latin(entity)
        val m = Regex("\r?\n\r?\n").find(text) ?: return entity to ByteArray(0)
        return bytes(text.substring(0, m.range.first)) to bytes(text.substring(m.range.last + 1))
    }

    /** The raw parts of a multipart body exactly as signed (RFC 1847: the CRLF before a delimiter belongs to it). */
    fun parts(body: ByteArray, boundary: String): List<ByteArray> {
        val pieces = latin(body).split(Regex("(?:\r?\n)?--" + Regex.escape(boundary) + "(?:--)?[ \t]*\r?\n?"))
        return (if (pieces.size > 2) pieces.subList(1, pieces.size - 1) else pieces.drop(1)).map(::bytes)
    }

    /** Header lines of an entity (unfolded) – name in lower case → value. */
    private fun headerLines(head: ByteArray): List<String> = latin(head).split(Regex("\r\n(?![ \t])"))

    data class ContentType(val type: String, val params: Map<String, String>)

    fun contentType(entity: ByteArray): ContentType {
        val line = headerLines(splitHead(entity).first).firstOrNull { it.lowercase().startsWith("content-type:") }
            ?.substringAfter(':')?.replace(Regex("\r\n[ \t]+"), " ")?.trim() ?: return ContentType("text/plain", emptyMap())
        val type = line.substringBefore(';').trim().lowercase()
        val params = Regex(";\\s*([A-Za-z0-9_.-]+)\\s*=\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|[^;\\s]+)").findAll(line)
            .associate { m -> m.groupValues[1].lowercase() to (m.groupValues[3].ifEmpty { m.groupValues[2] }) }
        return ContentType(type, params)
    }

    private fun boundary() = "=_limail_" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)

    private fun b64Lines(data: ByteArray) = bytes(Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(data))

    private fun unb64(data: ByteArray): ByteArray = Base64.getMimeDecoder().decode(data)

    // ---------- S/MIME ----------

    class SmimeIdentity(val cert: X509Certificate, val key: PrivateKey) {
        val certPem: ByteArray get() = pem("CERTIFICATE", cert.encoded)
        val keyPem: ByteArray get() = pem("PRIVATE KEY", key.encoded)

        companion object {
            fun fromPem(certPem: ByteArray, keyPem: ByteArray): SmimeIdentity {
                val cert = readCert(certPem)
                val der = unpem(keyPem)
                val spec = java.security.spec.PKCS8EncodedKeySpec(der)
                val key = runCatching { java.security.KeyFactory.getInstance("RSA").generatePrivate(spec) }
                    .getOrElse { java.security.KeyFactory.getInstance("EC").generatePrivate(spec) }
                return SmimeIdentity(cert, key)
            }
        }
    }

    fun pem(kind: String, der: ByteArray): ByteArray =
        ("-----BEGIN $kind-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $kind-----\n").toByteArray()

    private fun unpem(pem: ByteArray): ByteArray =
        Base64.getMimeDecoder().decode(String(pem).lines().filter { !it.startsWith("-----") }.joinToString(""))

    fun readCert(pemOrDer: ByteArray): X509Certificate {
        val der = if (String(pemOrDer.take(30).toByteArray(), Charsets.ISO_8859_1).contains("BEGIN")) unpem(pemOrDer) else pemOrDer
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    /** A .p12/.pfx from a certificate authority → identity; a wrong password says so in words. */
    fun importP12(data: ByteArray, password: String): SmimeIdentity {
        val store = try {
            KeyStore.getInstance("PKCS12", bc).apply { load(ByteArrayInputStream(data), password.toCharArray()) }
        } catch (e: Exception) {
            throw SecureError("Das Passwort passt nicht zu dieser Zertifikatsdatei – oder sie ist beschädigt.")
        }
        val alias = store.aliases().toList().firstOrNull { store.isKeyEntry(it) }
            ?: throw SecureError("In der Datei fehlt der private Schlüssel oder das Zertifikat.")
        val key = store.getKey(alias, password.toCharArray()) as PrivateKey
        val cert = store.getCertificate(alias) as X509Certificate
        // A plain JCA key (not the BC class), so it survives being written as PKCS#8 and read back.
        val plain = java.security.KeyFactory.getInstance(key.algorithm.let { if (it == "ECDSA") "EC" else it })
            .generatePrivate(java.security.spec.PKCS8EncodedKeySpec(key.encoded))
        return SmimeIdentity(readCert(cert.encoded), plain)
    }

    /** The e-mail addresses a certificate is for (subjectAltName rfc822Name, else the subject's E=). */
    fun certAddresses(cert: X509Certificate): List<String> {
        val holder = X509CertificateHolder(cert.encoded)
        val out = mutableListOf<String>()
        holder.getExtension(Extension.subjectAlternativeName)?.let { ext ->
            GeneralNames.getInstance(ext.parsedValue).names.filter { it.tagNo == GeneralName.rfc822Name }
                .forEach { out += it.name.toString().lowercase() }
        }
        holder.subject.getRDNs(BCStyle.EmailAddress).forEach { out += it.first.value.toString().lowercase() }
        return out.distinct()
    }

    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    private fun signatureAlgorithm(key: PrivateKey) = if (key.algorithm == "RSA") "SHA256withRSA" else "SHA256withECDSA"

    fun smimeSign(inner: ByteArray, id: SmimeIdentity): Pair<String, ByteArray> {
        val data = crlf(inner)
        val gen = CMSSignedDataGenerator()
        gen.addSignerInfoGenerator(JcaSignerInfoGeneratorBuilder(JcaDigestCalculatorProviderBuilder().setProvider(bc).build())
            .build(JcaContentSignerBuilder(signatureAlgorithm(id.key)).setProvider(bc).build(id.key), id.cert))
        gen.addCertificates(JcaCertStore(listOf(id.cert)))
        val der = gen.generate(CMSProcessableByteArray(data), false).encoded
        val b = boundary()
        val out = ByteArrayOutputStream()
        out.write(bytes("This is a cryptographically signed message in MIME format.\r\n\r\n--$b\r\n"))
        out.write(data)
        out.write(bytes("\r\n--$b\r\nContent-Type: application/pkcs7-signature; name=\"smime.p7s\"\r\nContent-Transfer-Encoding: base64\r\n" +
            "Content-Disposition: attachment; filename=\"smime.p7s\"\r\nContent-Description: S/MIME Cryptographic Signature\r\n\r\n"))
        out.write(b64Lines(der))
        out.write(bytes("\r\n--$b--\r\n"))
        return "multipart/signed; protocol=\"application/pkcs7-signature\"; micalg=sha-256; boundary=\"$b\"" to out.toByteArray()
    }

    /** CMS enveloped data with AES-256 – RSA certificates by key transport, EC certificates by ECDH key agreement. */
    fun smimeEncrypt(inner: ByteArray, recipients: List<X509Certificate>): ByteArray {
        val gen = CMSEnvelopedDataGenerator()
        for (cert in recipients) {
            if (cert.publicKey is ECPublicKey) {
                val params = (cert.publicKey as ECPublicKey).params
                val ephemeral = KeyPairGenerator.getInstance("EC", bc).apply { initialize(params) }.generateKeyPair()
                gen.addRecipientInfoGenerator(JceKeyAgreeRecipientInfoGenerator(CMSAlgorithm.ECDH_SHA256KDF, ephemeral.private, ephemeral.public,
                    CMSAlgorithm.AES256_WRAP).addRecipient(cert).setProvider(bc))
            } else {
                gen.addRecipientInfoGenerator(JceKeyTransRecipientInfoGenerator(cert).setProvider(bc))
            }
        }
        return gen.generate(CMSProcessableByteArray(crlf(inner)), JceCMSContentEncryptorBuilder(CMSAlgorithm.AES256_CBC).setProvider(bc).build()).encoded
    }

    fun smimeDecrypt(der: ByteArray, id: SmimeIdentity): ByteArray {
        val holder = X509CertificateHolder(id.cert.encoded)
        for (info in CMSEnvelopedData(der).recipientInfos.recipients) {
            if (!info.rid.match(holder)) continue
            val recipient = when (info) {
                is KeyTransRecipientInformation -> JceKeyTransEnvelopedRecipient(id.key).setProvider(bc)
                is KeyAgreeRecipientInformation -> JceKeyAgreeEnvelopedRecipient(id.key).setProvider(bc)
                else -> continue
            }
            return runCatching { info.getContent(recipient) }.getOrNull() ?: continue
        }
        throw SecureError("Diese E-Mail ist für ein anderes Zertifikat verschlüsselt.")
    }

    /** (content_ok, trusted, signer certificate). */
    fun smimeVerify(data: ByteArray, signatureDer: ByteArray, anchors: Set<X509Certificate>): Triple<Boolean, Boolean, X509Certificate?> =
        verifySigned(CMSSignedData(CMSProcessableByteArray(data), signatureDer), anchors)

    private fun verifySigned(signed: CMSSignedData, anchors: Set<X509Certificate>): Triple<Boolean, Boolean, X509Certificate?> {
        val converter = JcaX509CertificateConverter().setProvider(bc)
        for (signer in signed.signerInfos.signers) {
            @Suppress("UNCHECKED_CAST")
            val holder = signed.certificates.getMatches(signer.sid as org.bouncycastle.util.Selector<X509CertificateHolder>).firstOrNull()
                ?: continue
            val cert = readCert(converter.getCertificate(holder).encoded)
            val ok = runCatching { signer.verify(JcaSimpleSignerInfoVerifierBuilder().setProvider(bc).build(holder)) }.getOrDefault(false)
            val chain = signed.certificates.getMatches(null).map { readCert(it.encoded) }
            return Triple(ok, ok && trusted(cert, chain, anchors), cert)
        }
        return Triple(false, false, null)
    }

    /** Does an authority vouch for this certificate (the phone's, or the given ones in tests)? Revocation is not asked
     *  (that would tell an outside server whom one writes with). */
    fun trusted(cert: X509Certificate, chain: List<X509Certificate>, anchors: Set<X509Certificate>): Boolean = runCatching {
        if (anchors.isEmpty()) return false
        val path = CertificateFactory.getInstance("X.509").generateCertPath(
            listOf(cert) + chain.filter { it != cert && anchors.none { a -> a.encoded.contentEquals(it.encoded) } })
        val params = PKIXParameters(anchors.map { TrustAnchor(it, null) }.toSet()).apply { isRevocationEnabled = false }
        CertPathValidator.getInstance("PKIX").validate(path, params)
        true
    }.getOrDefault(false)

    fun systemAnchors(): Set<X509Certificate> = runCatching {
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().flatMap { it.acceptedIssuers.toList() }.toSet()
    }.getOrDefault(emptySet())

    // ---------- OpenPGP (PGPainless) ----------

    fun pgpGenerate(name: String, address: String): PGPSecretKeyRing =
        PGPainless.generateKeyRing().modernKeyRing(if (name.isNotBlank()) "$name <$address>" else "<$address>")

    fun pgpFingerprint(ring: PGPSecretKeyRing): String = OpenPgpFingerprint.of(ring).toString()
    fun pgpFingerprint(ring: PGPPublicKeyRing): String = OpenPgpFingerprint.of(ring).toString()

    fun pgpPublic(ring: PGPSecretKeyRing): PGPPublicKeyRing = PGPainless.extractCertificate(ring) as PGPPublicKeyRing

    fun armor(ring: PGPSecretKeyRing): String = PGPainless.asciiArmor(ring)
    fun armor(ring: PGPPublicKeyRing): String = PGPainless.asciiArmor(ring)

    fun readSecret(data: ByteArray): PGPSecretKeyRing = PGPainless.readKeyRing().secretKeyRing(data)
        ?: throw SecureError("Das ist kein geheimer OpenPGP-Schlüssel.")

    fun readPublic(data: ByteArray): PGPPublicKeyRing = runCatching { PGPainless.readKeyRing().publicKeyRing(data) }.getOrNull()
        ?: throw SecureError("Das ist kein OpenPGP-Schlüssel.")

    fun canEncryptTo(ring: PGPPublicKeyRing): Boolean = runCatching { PGPainless.inspectKeyRing(ring).isUsableForEncryption }.getOrDefault(false)

    fun addressesOf(ring: PGPPublicKeyRing): List<String> = ring.publicKey.userIDs.asSequence()
        .map { uid -> Regex("<([^>]+)>").find(uid)?.groupValues?.get(1) ?: uid }.map { it.trim().lowercase() }.toList()

    class PgpKeys(val own: List<Pair<PGPSecretKeyRing, SecretKeyRingProtector>>, val others: List<PGPPublicKeyRing>) {
        val certs: List<PGPPublicKeyRing> get() = others + own.map { pgpPublic(it.first) }
    }

    fun protector(passphrase: String?): SecretKeyRingProtector =
        if (passphrase == null) SecretKeyRingProtector.unprotectedKeys() else SecretKeyRingProtector.unlockAnyKeyWith(Passphrase.fromPassword(passphrase))

    private fun armorSignature(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ArmoredOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    fun pgpSign(inner: ByteArray, key: PGPSecretKeyRing, protector: SecretKeyRingProtector): Pair<String, ByteArray> {
        val data = crlf(inner)
        val sink = ByteArrayOutputStream()
        val stream = PGPainless.encryptAndOrSign().onOutputStream(sink).withOptions(ProducerOptions.sign(
            SigningOptions.get().addDetachedSignature(protector, key, DocumentSignatureType.BINARY_DOCUMENT)).setAsciiArmor(false))
        stream.write(data)
        stream.close()
        val signature = stream.result.detachedSignatures.flatten().first()
        val b = boundary()
        val out = ByteArrayOutputStream()
        out.write(bytes("This is an OpenPGP/MIME signed message (RFC 4880 and 3156)\r\n--$b\r\n"))
        out.write(data)
        out.write(bytes("\r\n--$b\r\nContent-Type: application/pgp-signature; name=\"signature.asc\"\r\n" +
            "Content-Description: OpenPGP digital signature\r\nContent-Disposition: attachment; filename=\"signature.asc\"\r\n\r\n"))
        out.write(crlf(armorSignature(signature.encoded)))
        out.write(bytes("\r\n--$b--\r\n"))
        return "multipart/signed; micalg=pgp-sha256; protocol=\"application/pgp-signature\"; boundary=\"$b\"" to out.toByteArray()
    }

    private fun <K, V> org.pgpainless.util.MultiMap<K, V>.flatten(): List<V> = values().flatten()

    fun pgpEncrypt(inner: ByteArray, recipients: List<PGPPublicKeyRing>, signWith: Pair<PGPSecretKeyRing, SecretKeyRingProtector>?): Pair<String, ByteArray> {
        val encryption = EncryptionOptions.encryptCommunications()
        recipients.forEach { encryption.addRecipient(it) }
        val options = if (signWith != null) ProducerOptions.signAndEncrypt(encryption,
            SigningOptions.get().addInlineSignature(signWith.second, signWith.first, DocumentSignatureType.BINARY_DOCUMENT))
        else ProducerOptions.encrypt(encryption)
        val sink = ByteArrayOutputStream()
        val stream = PGPainless.encryptAndOrSign().onOutputStream(sink).withOptions(options.setAsciiArmor(true))
        stream.write(crlf(inner))
        stream.close()
        val b = boundary()
        val out = ByteArrayOutputStream()
        out.write(bytes("This is an OpenPGP/MIME encrypted message (RFC 4880 and 3156)\r\n--$b\r\n" +
            "Content-Type: application/pgp-encrypted\r\nContent-Description: PGP/MIME version identification\r\n\r\nVersion: 1\r\n\r\n" +
            "--$b\r\nContent-Type: application/octet-stream; name=\"encrypted.asc\"\r\n" +
            "Content-Description: OpenPGP encrypted message\r\nContent-Disposition: inline; filename=\"encrypted.asc\"\r\n\r\n"))
        out.write(crlf(sink.toByteArray()))
        out.write(bytes("\r\n--$b--\r\n"))
        return "multipart/encrypted; protocol=\"application/pgp-encrypted\"; boundary=\"$b\"" to out.toByteArray()
    }

    private fun signerAddress(keys: PgpKeys, keyIds: Collection<Long>): String =
        keys.certs.firstOrNull { ring -> keyIds.any { id -> ring.getPublicKey(id) != null } }?.let { addressesOf(it).firstOrNull() }.orEmpty()

    /** (ok, signer address). */
    const val UNKNOWN_KEY = "Der Schlüssel des Absenders ist LiMail noch nicht bekannt – die Signatur lässt sich nicht prüfen. Mit Autocrypt kommt er mit seiner nächsten E-Mail, sonst lässt er sich in den Einstellungen importieren."

    /** Whether one of the keys we know made [signature] (its issuer key id) – false: we simply cannot check it. */
    fun knowsSigner(signature: ByteArray, keys: PgpKeys): Boolean = runCatching {
        val factory = org.bouncycastle.openpgp.PGPObjectFactory(org.bouncycastle.openpgp.PGPUtil.getDecoderStream(ByteArrayInputStream(signature)),
            org.bouncycastle.openpgp.operator.jcajce.JcaKeyFingerprintCalculator())
        val ids = generateSequence { factory.nextObject() }.filterIsInstance<org.bouncycastle.openpgp.PGPSignatureList>()
            .flatMap { list -> list.map { it.keyID } }.toSet()
        ids.any { id -> keys.certs.any { it.getPublicKey(id) != null } || keys.own.any { (ring, _) -> ring.getPublicKey(id) != null } }
    }.getOrDefault(true)

    fun pgpVerify(data: ByteArray, signature: ByteArray, keys: PgpKeys): Pair<Boolean, String> = runCatching {
        val stream = PGPainless.decryptAndOrVerify().onInputStream(ByteArrayInputStream(data)).withOptions(
            ConsumerOptions.get().addVerificationOfDetachedSignatures(ByteArrayInputStream(signature)).also { o -> keys.certs.forEach { o.addVerificationCert(it) } })
        stream.readBytes()
        stream.close()
        val meta = stream.metadata
        val good = meta.verifiedDetachedSignatures
        (good.isNotEmpty()) to signerAddress(keys, good.map { it.signingKey.subkeyId })
    }.getOrDefault(false to "")

    /** (plain, signer, signature ok) – SecureError when it is not for one of our keys. */
    fun pgpDecrypt(armored: ByteArray, keys: PgpKeys): Triple<ByteArray, String, Boolean> {
        val options = ConsumerOptions.get()
        keys.certs.forEach { options.addVerificationCert(it) }
        keys.own.forEach { (ring, protector) -> options.addDecryptionKey(ring, protector) }
        return try {
            val stream = PGPainless.decryptAndOrVerify().onInputStream(ByteArrayInputStream(armored)).withOptions(options)
            val plain = stream.readBytes()
            stream.close()
            val meta = stream.metadata
            val good = meta.verifiedInlineSignatures
            Triple(plain, signerAddress(keys, good.map { it.signingKey.subkeyId }), good.isNotEmpty())
        } catch (e: Exception) {
            throw SecureError("Diese E-Mail ist für einen anderen Schlüssel verschlüsselt.")
        }
    }

    // ---------- Autocrypt (Level 1) ----------

    fun autocryptHeader(address: String, keydata: ByteArray, preferMutual: Boolean = false): String {
        val b64 = Base64.getEncoder().encodeToString(keydata)
        return "addr=$address;" + (if (preferMutual) " prefer-encrypt=mutual;" else "") + " keydata=" + b64.chunked(64).joinToString(" ")
    }

    /** (keydata, prefer mutual) when valid and for the sender's own address. */
    fun parseAutocrypt(value: String?, sender: String): Pair<ByteArray, Boolean>? {
        if (value.isNullOrBlank()) return null
        val attrs = value.replace(Regex("\\s+"), " ").trim().split(Regex(";\\s*")).associate {
            it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim()
        }
        if (attrs["addr"]?.lowercase() != sender.lowercase() || "keydata" !in attrs) return null
        if (attrs.keys.any { it !in setOf("addr", "keydata", "prefer-encrypt", "type") && !it.startsWith("_") }) return null
        val key = runCatching { Base64.getDecoder().decode(attrs.getValue("keydata").replace(" ", "")) }.getOrNull() ?: return null
        return key to (attrs["prefer-encrypt"] == "mutual")
    }

    // ---------- protecting an outgoing message ----------

    /** Turns the finished MIME bytes into signed and/or encrypted bytes; the outer headers (From, To, Subject …) stay. */
    fun protect(raw: ByteArray, kind: String, sign: Boolean, encrypt: Boolean, smime: SmimeIdentity? = null,
                recipientCerts: List<X509Certificate> = emptyList(), pgpKey: Pair<PGPSecretKeyRing, SecretKeyRingProtector>? = null,
                pgpRecipients: List<PGPPublicKeyRing> = emptyList()): ByteArray {
        val (head, body) = splitHead(crlf(raw))
        val lines = headerLines(head)
        val contentLines = lines.filter { it.lowercase().startsWith("content-") }
        var outer = lines.filter { !it.lowercase().startsWith("content-") && !it.lowercase().startsWith("mime-version") }
        var inner = bytes(contentLines.joinToString("\r\n") + "\r\n\r\n") + body
        var type: String
        var newBody: ByteArray
        val extra = mutableListOf("MIME-Version: 1.0")
        if (kind == SMIME) {
            val id = smime ?: throw SecureError("Für diesen Account ist kein Zertifikat eingerichtet.")
            type = ""; newBody = inner
            if (sign) {
                val (t, b) = smimeSign(inner, id)
                type = t; newBody = b
                inner = bytes("Content-Type: $t\r\n\r\n") + b
            }
            if (encrypt) {
                type = "application/pkcs7-mime; smime-type=enveloped-data; name=\"smime.p7m\""
                newBody = b64Lines(smimeEncrypt(inner, recipientCerts + id.cert))
                extra += listOf("Content-Type: $type", "Content-Transfer-Encoding: base64", "Content-Disposition: attachment; filename=\"smime.p7m\"")
            } else extra += "Content-Type: $type"
        } else {
            val key = pgpKey ?: throw SecureError("Für diesen Account ist kein OpenPGP-Schlüssel eingerichtet.")
            if (encrypt) {
                // Protected headers like Thunderbird (card 035f022c): the real Subject, From, To … travel inside, encrypted;
                // outside the subject is only „...“.
                val hidden = outer.filter { it.substringBefore(':').trim().lowercase() in PROTECTED }
                val marked = contentLines.map { if (it.lowercase().startsWith("content-type:")) "$it; protected-headers=\"v1\"" else it }
                inner = bytes((marked + hidden).joinToString("\r\n") + "\r\n\r\n") + body
                outer = outer.map { if (it.lowercase().startsWith("subject:")) "Subject: ..." else it }
            }
            val (t, b) = if (encrypt) pgpEncrypt(inner, pgpRecipients + listOf<PGPPublicKeyRing>(pgpPublic(key.first)), if (sign) key else null) else pgpSign(inner, key.first, key.second)
            type = t; newBody = b
            extra += "Content-Type: $type"
        }
        return bytes((outer + extra).joinToString("\r\n") + "\r\n\r\n") + newBody
    }

    // ---------- reading ----------

    class Keys(val smime: List<SmimeIdentity> = emptyList(), val pgp: PgpKeys? = null, val anchors: Set<X509Certificate> = emptySet())

    fun isSecure(raw: ByteArray): Boolean {
        val ct = contentType(crlf(raw))
        return ct.type in setOf("multipart/signed", "multipart/encrypted", "application/pkcs7-mime", "application/x-pkcs7-mime")
    }

    /** (inner entity with the outer headers, Security). Unknown or broken: the mail as it is, with a problem in words. */
    private val PROTECTED = setOf("subject", "from", "to", "cc", "reply-to", "date", "followup-to")

    fun unwrap(raw: ByteArray, keys: Keys, depth: Int = 0): Pair<ByteArray, Security> {
        val entity = crlf(raw)
        val (outerHead, body) = splitHead(entity)
        val ct = contentType(entity)
        if (depth > 3) return raw to Security()

        // Protected headers (protected-headers="v1": Thunderbird, K-9, Delta Chat; card 035f022c): the inner Subject, From,
        // To … win – the outer ones are only placeholders („...“).
        var protectedSubject = ""
        fun rebuild(inner: ByteArray): ByteArray {
            val (ih, ib) = splitHead(crlf(inner))
            val innerAll = headerLines(ih)
            val innerLines = innerAll.filter { it.lowercase().startsWith("content-") }
            val protected = if (innerLines.any { "protected-headers" in it.lowercase() })
                innerAll.filter { it.substringBefore(':').trim().lowercase() in PROTECTED } else emptyList()
            val names = protected.map { it.substringBefore(':').trim().lowercase() }.toSet()
            val keep = headerLines(outerHead).filter { !it.lowercase().startsWith("content-") && !it.lowercase().startsWith("mime-version") &&
                it.substringBefore(':').trim().lowercase() !in names }
            protected.firstOrNull { it.lowercase().startsWith("subject:") }?.let { line ->
                val value = line.substringAfter(':').replace(Regex("\r\n[ \t]+"), " ").trim()
                protectedSubject = runCatching { jakarta.mail.internet.MimeUtility.decodeText(value) }.getOrDefault(value)
            }
            return bytes((keep + protected + "MIME-Version: 1.0" + innerLines).joinToString("\r\n") + "\r\n\r\n") + ib
        }
        fun withSubject(info: Security) = if (protectedSubject.isNotEmpty()) info.copy(protectedSubject = protectedSubject) else info

        when {
            ct.type == "multipart/signed" -> {
                val pieces = parts(body, ct.params["boundary"].orEmpty())
                if (pieces.size < 2) return raw to Security(signed = true, problem = "Die Signatur ist unvollständig.")
                val data = pieces[0]
                val sigBody = splitHead(pieces[1]).second
                val protocol = ct.params["protocol"].orEmpty().lowercase()
                var info = Security(signed = true)
                if (protocol in setOf("application/pkcs7-signature", "application/x-pkcs7-signature")) {
                    val (ok, trusted, cert) = runCatching { smimeVerify(data, unb64(sigBody), keys.anchors) }.getOrDefault(Triple(false, false, null))
                    info = info.copy(kind = SMIME, signatureOk = ok, trusted = trusted, signerCert = cert?.encoded,
                        signer = cert?.let { certAddresses(it).firstOrNull() ?: it.subjectX500Principal.name }.orEmpty())
                } else if (protocol == "application/pgp-signature") {
                    info = if (keys.pgp == null) info.copy(kind = PGP, unchecked = true,
                        problem = "Die Signatur wurde nicht geprüft: „Verschlüsselung und Signatur“ ist in den Einstellungen aus.") else {
                        val (ok, who) = pgpVerify(data, sigBody, keys.pgp)
                        val unknown = !ok && !knowsSigner(sigBody, keys.pgp)
                        info.copy(kind = PGP, signatureOk = ok, trusted = ok, signer = who, unknownKey = unknown,
                            problem = if (unknown) UNKNOWN_KEY else "")
                    }
                }
                val (inner, more) = unwrap(rebuild(data), keys, depth + 1)
                info = withSubject(merge(info, more))
                if (!info.signatureOk && info.problem.isEmpty())
                    info = info.copy(problem = "Die Signatur passt nicht zum Inhalt – die E-Mail wurde unterwegs verändert oder ist gefälscht.")
                return inner to info
            }
            ct.type == "application/pkcs7-mime" || ct.type == "application/x-pkcs7-mime" -> {
                val der = runCatching { unb64(body) }.getOrNull() ?: return raw to Security(kind = SMIME, problem = "Die verschlüsselte E-Mail ist beschädigt.")
                if (ct.params["smime-type"]?.lowercase() == "signed-data") {
                    val signed = runCatching { CMSSignedData(der) }.getOrNull() ?: return raw to Security(kind = SMIME, signed = true, problem = "Die Signatur ist beschädigt.")
                    val (ok, trusted, cert) = verifySigned(signed, keys.anchors)
                    val content = signed.signedContent?.content as? ByteArray ?: return raw to Security(kind = SMIME, signed = true, problem = "Die Signatur ist beschädigt.")
                    val (inner, more) = unwrap(rebuild(content), keys, depth + 1)
                    return inner to withSubject(merge(Security(kind = SMIME, signed = true, signatureOk = ok, trusted = trusted, signerCert = cert?.encoded,
                        signer = cert?.let { certAddresses(it).firstOrNull() }.orEmpty()), more))
                }
                var problem = "Für diese verschlüsselte E-Mail fehlt dein Zertifikat in LiMail."
                for (id in keys.smime) {
                    val plain = try { smimeDecrypt(der, id) } catch (e: SecureError) { problem = e.message.orEmpty(); continue } catch (e: Exception) { continue }
                    val (inner, more) = unwrap(rebuild(plain), keys, depth + 1)
                    return inner to withSubject(merge(Security(kind = SMIME, encrypted = true, decrypted = true), more))
                }
                return raw to Security(kind = SMIME, encrypted = true, problem = problem)
            }
            ct.type == "multipart/encrypted" && ct.params["protocol"]?.lowercase() == "application/pgp-encrypted" -> {
                val pieces = parts(body, ct.params["boundary"].orEmpty())
                if (pieces.size < 2 || keys.pgp == null || keys.pgp.own.isEmpty())
                    return raw to Security(kind = PGP, encrypted = true, problem = "Für diese verschlüsselte E-Mail fehlt dein OpenPGP-Schlüssel in LiMail.")
                val (plain, signer, ok) = try {
                    pgpDecrypt(splitHead(pieces[1]).second, keys.pgp)
                } catch (e: SecureError) {
                    return raw to Security(kind = PGP, encrypted = true, problem = e.message.orEmpty())
                }
                var info = Security(kind = PGP, encrypted = true, decrypted = true)
                if (signer.isNotEmpty() || ok) info = info.copy(signed = true, signatureOk = ok, trusted = ok, signer = signer)
                val (inner, more) = unwrap(rebuild(plain), keys, depth + 1)
                return inner to withSubject(merge(info, more))
            }
        }
        return raw to Security()
    }

    /** A signature inside an encrypted mail (sign, then encrypt) counts for the whole mail. */
    private fun merge(outer: Security, inner: Security): Security {
        var o = outer
        if (inner.signed && !o.signed) o = o.copy(signed = true, signatureOk = inner.signatureOk, trusted = inner.trusted, signer = inner.signer,
            signerCert = inner.signerCert, unknownKey = inner.unknownKey, unchecked = inner.unchecked)
        if (inner.encrypted) o = o.copy(encrypted = true, decrypted = o.decrypted || inner.decrypted)
        return o.copy(kind = o.kind ?: inner.kind, problem = o.problem.ifEmpty { inner.problem },
            protectedSubject = o.protectedSubject.ifEmpty { inner.protectedSubject })
    }
}
