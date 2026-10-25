package io.github.veritasx1.limail.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** The app's mail database: SQLCipher, so the mails are encrypted on the phone (key: [Vault]). */
object Database {
    @Volatile private var shared: MailStore? = null

    /** One store for the whole app – the screens and the background sender share it (one SQLCipher connection). */
    fun shared(context: Context): MailStore = shared ?: synchronized(this) { shared ?: open(context.applicationContext).also { shared = it } }

    fun open(context: Context): MailStore {
        System.loadLibrary("sqlcipher")
        val factory = SupportOpenHelperFactory(Vault(context).databaseKey())
        val helper = factory.create(SupportSQLiteOpenHelper.Configuration.builder(context).name("post.db").callback(MailStore.CALLBACK).build())
        return MailStore(helper).also { store ->
            // Card 598d1afb: moved mails could no longer be found on the phone. If the search index does not match the mails,
            // it is built anew (headers and previews only – quick). In the background, logged without any content.
            Thread {
                if (!store.searchIntact()) {
                    android.util.Log.w("LiMail", "Suchindex passte nicht zu den E-Mails – neu aufgebaut")
                    runCatching { store.rebuildSearch() }
                }
            }.start()
        }
    }
}
