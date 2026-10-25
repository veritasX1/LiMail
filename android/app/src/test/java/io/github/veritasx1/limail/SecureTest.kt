package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Secure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Verschlüsselung und Signatur (card a43b03f3): the phone opens what the Ubuntu app signed and encrypted
 * (shared/secure/, made by linux/tests/make_secure_fixtures.py), and its own mails go the other way
 * (build/secure-out/, checked by linux/tests/test_secure.py). Invented people and keys only.
 */
@RunWith(RobolectricTestRunner::class)
class SecureTest {
    private val dir = listOf(File("../../shared/secure"), File("../shared/secure")).first { it.exists() }
    private fun file(name: String) = File(dir, name).readBytes()
    private val cases = JSONObject(File(dir, "faelle.json").readText())
    private val ca = Secure.readCert(file("ca.pem"))
    private val erika = Secure.importP12(file("erika.p12"), "test")
    private val bernd = Secure.importP12(file("bernd.p12"), "test")
    private val annaPgp = Secure.readSecret(file("erika-pgp-geheim.asc"))
    private val berndPgp = Secure.readSecret(file("bernd-pgp-geheim.asc"))
    private val annaProtector = Secure.protector("pass-erika")
    private val berndProtector = Secure.protector("pass-bernd")

    private fun text(raw: ByteArray) = Body.parse(raw)

    @Test fun ubuntuSmimeSignedIsTrustedAndIntact() {
        val (inner, info) = Secure.unwrap(file("smime-signiert.eml"), Secure.Keys(anchors = setOf(ca)))
        assertTrue(info.toString(), info.signed && info.signatureOk && info.trusted)
        assertEquals("erika@limail.test", info.signer)
        val body = text(inner)
        assertTrue(body.text!!.contains("Blumentopf"))
        assertEquals("plan.pdf", body.attachments.single().name)
        // Without the authority: intact, but nobody vouches for it.
        val (_, unknown) = Secure.unwrap(file("smime-signiert.eml"), Secure.Keys())
        assertTrue(unknown.signatureOk && !unknown.trusted)
        // One letter changed in transit: the signature no longer fits.
        val tampered = String(file("smime-signiert.eml"), Charsets.ISO_8859_1).replace("Blumentopf", "Blumenbeet").toByteArray(Charsets.ISO_8859_1)
        val (_, bad) = Secure.unwrap(tampered, Secure.Keys(anchors = setOf(ca)))
        assertTrue(bad.signed && !bad.signatureOk && bad.problem.contains("verändert"))
    }

    @Test fun ubuntuSmimeEncryptedOpensWithBerndsEcCertificate() {
        val (inner, info) = Secure.unwrap(file("smime-verschluesselt.eml"), Secure.Keys(listOf(bernd), anchors = setOf(ca)))
        assertTrue(info.toString(), info.encrypted && info.decrypted && info.signed && info.signatureOk && info.trusted)
        assertTrue(text(inner).text!!.contains(cases.getString("text").lines()[2]))
        // Erika can read her own sent copy (encrypted to herself too); Erna-like strangers cannot.
        assertTrue(Secure.unwrap(file("smime-verschluesselt.eml"), Secure.Keys(listOf(erika))).second.decrypted)
        val (_, none) = Secure.unwrap(file("smime-verschluesselt.eml"), Secure.Keys())
        assertTrue(none.encrypted && !none.decrypted && none.problem.isNotEmpty())
    }

    @Test fun ubuntuPgpSignedAndEncrypted() {
        val annaPublic = Secure.readPublic(file("erika-pgp-oeffentlich.asc"))
        val (inner, info) = Secure.unwrap(file("pgp-signiert.eml"), Secure.Keys(pgp = Secure.PgpKeys(emptyList(), listOf(annaPublic))))
        assertTrue(info.toString(), info.signed && info.signatureOk)
        assertEquals("erika@limail.test", info.signer)
        assertTrue(text(inner).text!!.contains("Blumentopf"))
        val keys = Secure.Keys(pgp = Secure.PgpKeys(listOf(berndPgp to berndProtector), listOf(annaPublic)))
        val (inner2, info2) = Secure.unwrap(file("pgp-verschluesselt.eml"), keys)
        assertTrue(info2.toString(), info2.encrypted && info2.decrypted && info2.signed && info2.signatureOk)
        val body = text(inner2)
        assertTrue(body.text!!.contains("Blumentopf"))
        assertEquals("plan.pdf", body.attachments.single().name)
    }

    private fun mime(subject: String) = (
        "From: Erika Beispiel <erika@limail.test>\r\nTo: bernd@limail.test\r\nSubject: $subject\r\nDate: Tue, 06 Oct 2026 20:00:00 +0200\r\n" +
            "Message-ID: <$subject@limail.test>\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Transfer-Encoding: 8bit\r\n\r\nGrüße vom Handy – geheim!\r\n").toByteArray()

    @Test fun phoneRoundTripsAndFilesForUbuntu() {
        val out = File("build/secure-out").apply { mkdirs() }
        val smime = Secure.protect(mime("android-smime"), Secure.SMIME, sign = true, encrypt = true, smime = erika, recipientCerts = listOf(bernd.cert))
        assertFalse(String(smime).contains("geheim"))
        val (inner, info) = Secure.unwrap(smime, Secure.Keys(listOf(bernd), anchors = setOf(ca)))
        assertTrue(info.toString(), info.decrypted && info.signatureOk && info.trusted)
        assertTrue(text(inner).text!!.contains("Grüße vom Handy"))
        File(out, "android-smime.eml").writeBytes(smime)
        File(out, "android-smime-signiert.eml").writeBytes(Secure.protect(mime("android-signiert"), Secure.SMIME, sign = true, encrypt = false, smime = erika))

        val berndPublic = Secure.pgpPublic(berndPgp)
        val pgp = Secure.protect(mime("android-pgp"), Secure.PGP, sign = true, encrypt = true, pgpKey = annaPgp to annaProtector,
            pgpRecipients = listOf(berndPublic))
        assertFalse(String(pgp).contains("geheim"))
        val (inner2, info2) = Secure.unwrap(pgp, Secure.Keys(pgp = Secure.PgpKeys(listOf(berndPgp to berndProtector), listOf(Secure.pgpPublic(annaPgp)))))
        assertTrue(info2.toString(), info2.decrypted && info2.signatureOk)
        assertEquals("erika@limail.test", info2.signer)
        assertTrue(text(inner2).text!!.contains("Grüße vom Handy"))
        File(out, "android-pgp.eml").writeBytes(pgp)
        File(out, "android-pgp-signiert.eml").writeBytes(Secure.protect(mime("android-pgp-signiert"), Secure.PGP, sign = true, encrypt = false,
            pgpKey = annaPgp to annaProtector))
    }

    @Test fun freshKeysAndAutocrypt() {
        val key = Secure.pgpGenerate("Erna Muster", "erna@limail.test")
        val public = Secure.pgpPublic(key)
        assertEquals(listOf("erna@limail.test"), Secure.addressesOf(public))
        assertTrue(Secure.canEncryptTo(public))
        val header = Secure.autocryptHeader("erna@limail.test", public.encoded)
        val (keydata, mutual) = Secure.parseAutocrypt(header, "erna@limail.test")!!
        assertEquals(Secure.pgpFingerprint(public), Secure.pgpFingerprint(Secure.readPublic(keydata)))
        assertFalse(mutual)
        assertNull(Secure.parseAutocrypt(header, "mallory@evil.test"))
        assertNotNull(Secure.armor(key))
    }

    /** Card 035f022c: protected headers (Thunderbird) – outside „...“, the real subject inside the encrypted part. */
    @Test fun protectedSubjectReplacesPlaceholder() {
        val key = Secure.pgpGenerate("Erika Beispiel", "erika@limail.test")
        val hidden = ("Content-Type: multipart/mixed; boundary=\"P\"; protected-headers=\"v1\"\r\nSubject: Treffen am Samstag\r\n" +
            "From: Erika Beispiel <erika@limail.test>\r\n\r\n--P\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nGeheim.\r\n--P--\r\n").toByteArray()
        val (ctype, body) = Secure.pgpEncrypt(hidden, listOf(Secure.pgpPublic(key)), null)
        val outer = ("From: erika@limail.test\r\nTo: erika@limail.test\r\nSubject: ...\r\nMIME-Version: 1.0\r\nContent-Type: $ctype\r\n\r\n").toByteArray() + body
        val (inner, info) = Secure.unwrap(outer, Secure.Keys(pgp = Secure.PgpKeys(listOf(key to Secure.protector(null)), emptyList())))
        assertTrue(info.toString(), info.decrypted && info.protectedSubject == "Treffen am Samstag")
        val text = String(inner, Charsets.UTF_8)
        assertTrue(text.contains("Subject: Treffen am Samstag") && !text.contains("Subject: ..."))
        assertEquals("Geheim.", io.github.veritasx1.limail.mail.Body.parse(inner).text!!.trim())
    }

    /** Card 035f022c: what LiMail encrypts hides its subject like Thunderbird – „...“ outside, the real one inside. */
    @Test fun sendsProtectedSubject() {
        val key = Secure.pgpGenerate("Erika Beispiel", "erika@limail.test")
        val raw = ("From: Erika Beispiel <erika@limail.test>\r\nTo: erika@limail.test\r\nSubject: Vertraulich: Treffen\r\nMIME-Version: 1.0\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n\r\nGeheim.\r\n").toByteArray()
        val sent = Secure.protect(raw, Secure.PGP, sign = true, encrypt = true, pgpKey = key to Secure.protector(null))
        val text = String(sent, Charsets.ISO_8859_1)
        assertTrue(text.contains("\r\nSubject: ...\r\n") && !text.contains("Vertraulich"))
        val (_, info) = Secure.unwrap(sent, Secure.Keys(pgp = Secure.PgpKeys(listOf(key to Secure.protector(null)), emptyList())))
        assertEquals("Vertraulich: Treffen", info.protectedSubject)
        assertTrue(info.decrypted && info.signatureOk)
    }

    @Test fun wrongP12PasswordSaysSo() {
        val error = runCatching { Secure.importP12(file("erika.p12"), "falsch") }.exceptionOrNull()
        assertTrue(error is Secure.SecureError && error.message!!.contains("Passwort"))
        assertEquals(listOf("erika@limail.test"), Secure.certAddresses(erika.cert))
        val again = Secure.SmimeIdentity.fromPem(erika.certPem, erika.keyPem)
        assertEquals(erika.cert, again.cert)
    }
}
