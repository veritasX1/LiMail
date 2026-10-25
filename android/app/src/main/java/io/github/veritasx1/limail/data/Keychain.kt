package io.github.veritasx1.limail.data

import io.github.veritasx1.limail.mail.Secure

/**
 * Who has which key (card a43b03f3) – twin of linux/limail/crypto.py, same settings keys. The own S/MIME identity and
 * OpenPGP key per account, certificates of others (kept from their signed mails, like Apple Mail), others' OpenPGP keys
 * (Autocrypt or imported) – all inside the encrypted database. A Profi-Funktion: off until the user switches it on.
 */
class Keychain(private val store: MailStore, anchorSource: () -> Set<java.security.cert.X509Certificate> = { Secure.systemAnchors() }) {
    private val anchorSet by lazy(anchorSource)
    private fun anchors() = anchorSet

    val enabled: Boolean get() = store.setting("profi_verschluesselung") == "1"
    val autocrypt: Boolean get() = store.setting("autocrypt") != "0"

    /** S/MIME when the account has a certificate, else OpenPGP when it has a key; the user's choice when it has both. */
    fun kind(account: Long): String? {
        val chosen = store.setting("verfahren_$account")
        val smime = identity(account) != null
        val pgp = store.ownPgp(account) != null
        return when {
            chosen == Secure.SMIME && smime || chosen == Secure.PGP && pgp -> chosen
            smime -> Secure.SMIME
            pgp -> Secure.PGP
            else -> null
        }
    }

    fun defaults(account: Long): Pair<Boolean, Boolean> =
        Pair((store.setting("signieren_$account") ?: "1") == "1", store.setting("verschluesseln_$account") == "1")

    // ---------- S/MIME ----------

    fun identity(account: Long): Secure.SmimeIdentity? =
        store.identity(account)?.let { (cert, key) -> runCatching { Secure.SmimeIdentity.fromPem(cert, key) }.getOrNull() }

    fun importP12(account: Long, data: ByteArray, password: String): Secure.SmimeIdentity {
        val id = Secure.importP12(data, password)
        store.setIdentity(account, id.certPem, id.keyPem)
        return id
    }

    fun removeIdentity(account: Long) = store.setIdentity(account, null, null)

    // ---------- OpenPGP ----------

    fun ownPgp(account: Long) = store.ownPgp(account)?.let { runCatching { Secure.readSecret(it) }.getOrNull() }

    fun pgpFingerprint(account: Long): String? = ownPgp(account)?.let { Secure.pgpFingerprint(it) }

    fun createPgp(account: Account): String {
        val key = Secure.pgpGenerate(account.name, account.email)
        store.setOwnPgp(account.id, Secure.armor(key).toByteArray())
        store.setSetting("pgp_${account.id}", Secure.pgpFingerprint(key))
        return Secure.pgpFingerprint(key)
    }

    fun removePgp(account: Long) { store.setOwnPgp(account, null); store.setSetting("pgp_$account", "") }

    fun publicKey(account: Long): String? = ownPgp(account)?.let { Secure.armor(Secure.pgpPublic(it)) }

    /** Takes in public keys (an imported file or an Autocrypt header); returns their fingerprints. */
    fun importPublic(data: ByteArray): List<String> {
        val ring = Secure.readPublic(data)
        val fpr = Secure.pgpFingerprint(ring)
        store.putPgpKey(fpr, Secure.addressesOf(ring), ring.encoded)
        return listOf(fpr)
    }

    private fun othersFor(address: String) = store.pgpKeysFor(address).mapNotNull { runCatching { Secure.readPublic(it) }.getOrNull() }

    // ---------- reading ----------

    fun keys(): Secure.Keys {
        if (!enabled) return Secure.Keys(anchors = anchors())
        val accounts = store.accounts()
        val own = accounts.mapNotNull { a -> ownPgp(a.id)?.let { it to Secure.protector(null) } }
        val others = store.pgpKeys().mapNotNull { runCatching { Secure.readPublic(it) }.getOrNull() }
        return Secure.Keys(accounts.mapNotNull { identity(it.id) }, Secure.PgpKeys(own, others), anchors())
    }

    /** A good S/MIME signature: keep the certificate, so the next mail to this person can be encrypted. */
    fun learn(info: Secure.Security, sender: String) {
        if (info.kind == Secure.SMIME && info.signatureOk && info.signerCert != null) {
            val cert = runCatching { Secure.readCert(info.signerCert) }.getOrNull() ?: return
            if (sender.lowercase() in Secure.certAddresses(cert)) store.rememberCertificate(sender, Secure.pem("CERTIFICATE", cert.encoded))
        }
    }

    fun learnAutocrypt(value: String?, sender: String) {
        if (!enabled || !autocrypt) return
        val (keydata, _) = Secure.parseAutocrypt(value, sender) ?: return
        runCatching { importPublic(keydata) }
    }

    // ---------- writing ----------

    fun missing(kind: String, addresses: List<String>): List<String> = addresses.map { it.lowercase() }.filter { a ->
        when (kind) {
            Secure.SMIME -> store.certificate(a) == null
            else -> othersFor(a).none { Secure.canEncryptTo(it) }
        }
    }

    fun protect(raw: ByteArray, account: Long, sign: Boolean, encrypt: Boolean, addresses: List<String>): ByteArray {
        val kind = kind(account) ?: throw Secure.SecureError("Für diesen Account ist kein Zertifikat und kein Schlüssel eingerichtet.")
        if (encrypt) missing(kind, addresses).takeIf { it.isNotEmpty() }?.let {
            throw Secure.SecureError("Für diese Empfänger fehlt ein Schlüssel: " + it.joinToString(", "))
        }
        return if (kind == Secure.SMIME) Secure.protect(raw, kind, sign, encrypt, smime = identity(account),
            recipientCerts = addresses.mapNotNull { a -> store.certificate(a)?.let { Secure.readCert(it) } })
        else Secure.protect(raw, kind, sign, encrypt, pgpKey = ownPgp(account)?.let { it to Secure.protector(null) },
            pgpRecipients = addresses.flatMap { a -> othersFor(a).filter { Secure.canEncryptTo(it) }.take(1) })
    }

    /** Every outgoing mail of a PGP account carries its public key (Autocrypt), so replies can be encrypted. */
    fun autocryptHeader(account: Account): String? {
        if (!enabled || !autocrypt || kind(account.id) != Secure.PGP) return null
        val key = ownPgp(account.id) ?: return null
        return Secure.autocryptHeader(account.email, Secure.pgpPublic(key).encoded)
    }
}
