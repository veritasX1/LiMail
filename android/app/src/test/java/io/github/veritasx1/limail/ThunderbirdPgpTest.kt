package io.github.veritasx1.limail

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.veritasx1.limail.data.Keychain
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Passwords
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 96c93a75: a good PGP/MIME signature from Thunderbird (signed part multipart/mixed, key via Autocrypt) is good here too. */
@RunWith(RobolectricTestRunner::class)
class ThunderbirdPgpTest {
    private class Map : Passwords {
        override fun password(account: Long) = "pw"
        override fun setPassword(account: Long, password: String) {}
        override fun forget(account: Long) {}
    }

    @Test
    fun goodThunderbirdSignature() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        val erika = store.addAccount("Erika", "erika@limail.test", server, server)
        store.setSetting("profi_verschluesselung", "1")
        val keychain = Keychain(store)
        runCatching { keychain.createPgp(store.accounts().single()) }
        val backend = PhoneBackend(store, Map(), keychain = keychain)
        val raw = javaClass.classLoader!!.getResourceAsStream("thunderbird-pgp-signiert.eml")!!.readBytes()
        val body = backend.open(raw, "bernd@limail.test")
        val info = body.security!!
        println("SICHERHEIT: $info")
        assertTrue(info.toString(), info.signed && info.signatureOk)
        assertTrue(body.text.orEmpty().contains("Testmail aus Thunderbird"))
    }

    /** Without the sender's key (Autocrypt off, never imported): „Schlüssel unbekannt“ – not the red „ungültig“. */
    @Test
    fun unknownKeyIsNotInvalid() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        store.addAccount("Erika", "erika@limail.test", server, server)
        store.setSetting("profi_verschluesselung", "1")
        store.setSetting("autocrypt", "0")
        val keychain = Keychain(store)
        runCatching { keychain.createPgp(store.accounts().single()) }
        val raw = javaClass.classLoader!!.getResourceAsStream("thunderbird-pgp-signiert.eml")!!.readBytes()
        val info = PhoneBackend(store, Map(), keychain = keychain).open(raw, "bernd@limail.test").security!!
        assertTrue(info.toString(), info.signed && !info.signatureOk && info.unknownKey && info.problem.contains("nicht bekannt"))
    }

    /** Verschlüsselung und Signatur off (Michelle's retest): nothing checked – grey „nicht geprüft“, not red „ungültig“. */
    @Test
    fun switchedOffIsUnchecked() {
        val store = MailStore(FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))
        val server = Server("127.0.0.1", 9, Security.PLAIN, "erika@limail.test")
        store.addAccount("Erika", "erika@limail.test", server, server)
        val raw = javaClass.classLoader!!.getResourceAsStream("thunderbird-pgp-signiert.eml")!!.readBytes()
        val info = PhoneBackend(store, Map(), keychain = Keychain(store)).open(raw, "bernd@limail.test").security!!
        assertTrue(info.toString(), info.signed && !info.signatureOk && info.unchecked && info.problem.contains("nicht geprüft"))
    }
}
