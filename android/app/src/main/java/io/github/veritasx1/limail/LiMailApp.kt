package io.github.veritasx1.limail

import android.app.Application
import io.github.veritasx1.limail.i18n.I18n

/** Sets the language before any screen or notification builds its texts. */
class LiMailApp : Application() {
    override fun onCreate() {
        super.onCreate()
        I18n.init(this)
        // Konto-Erkennung (MX/SRV): dnsjava asks the DNS servers of the phone's current network, the ones Android uses –
        // never a fixed third-party resolver. Without this it fell back to 127.0.0.1 and the lookups silently found
        // nothing (Michelle 07.10., Transparenzbericht).
        runCatching { org.xbill.DNS.config.AndroidResolverConfigProvider.setContext(this) }
        // Debug builds only: which DNS servers that is (evidence for the Transparenzbericht via logcat). Off the main thread.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) Thread {
            runCatching { android.util.Log.d("LiMail", "DNS-Server: " + org.xbill.DNS.ResolverConfig.getCurrentConfig().servers()) }
        }.start()
        // Opened attachments are copied out for the viewer app only; nothing of them stays from last time.
        Attachments.clear(this)
        // Anmelden mit Google/Microsoft (card a6a0b680): LiMail's own registrations, if any (empty = switched off).
        // Hilfe und Rundgang (card 10a5a8ba): the shared texts.
        runCatching { assets.open("hilfe.json").use { io.github.veritasx1.limail.ui.HelpContent.load(it.readBytes().decodeToString()) } }
        // Newsletter-Werkstatt (card d716bc38): the shared Briefpapier.
        runCatching { assets.open("vorlagen.json").use { io.github.veritasx1.limail.mail.Newsletter.load(it.readBytes().decodeToString()) } }
        runCatching { assets.open("oauth_clients.json").use { io.github.veritasx1.limail.mail.OAuth.loadClients(it.readBytes().decodeToString()) } }
    }
}
