package io.github.veritasx1.limail.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where account passwords live – the [Vault] on the phone, a plain map in tests. */
interface Passwords {
    fun password(account: Long): String?
    fun setPassword(account: Long, password: String)
    fun forget(account: Long)
}

/**
 * Secrets on the phone: the database key and the account passwords. Each is sealed with AES-GCM by a
 * key that lives in the Android Keystore and never leaves it; only the sealed bytes are stored (in a
 * private file that is excluded from backups, see res/xml/no_backup.xml).
 */
class Vault(context: Context) : Passwords {
    private val prefs = context.getSharedPreferences("tresor", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }

    private fun seal(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain))
    }

    private fun open(sealed: String): ByteArray {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    /** The key of the mail database: made once at random, then always the same. */
    fun databaseKey(): ByteArray {
        prefs.getString("datenbank", null)?.let { return open(it) }
        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("datenbank", seal(fresh)).commit()
        return fresh
    }

    override fun password(account: Long): String? = prefs.getString("konto-$account", null)?.let { String(open(it)) }

    override fun setPassword(account: Long, password: String) {
        prefs.edit().putString("konto-$account", seal(password.toByteArray())).commit()
    }

    override fun forget(account: Long) {
        prefs.edit().remove("konto-$account").commit()
    }

    private companion object {
        const val ALIAS = "limail-tresor"
    }
}
