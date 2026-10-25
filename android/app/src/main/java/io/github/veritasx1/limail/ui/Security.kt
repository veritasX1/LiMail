package io.github.veritasx1.limail.ui

import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.data.Account
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Secure

/**
 * Verschlüsselung und Signatur (card a43b03f3) on the phone: the lock/seal line in a mail, the switches in the compose
 * sheet and the "Sicherheit" section of the settings. Twin of the Ubuntu app's reader/compose/preferences parts.
 */

/** Apple's line under the head: lock (encrypted) and seal with a check mark (signed), in words; a tap shows details. */
@Composable
fun SecurityLine(info: Secure.Security) {
    val colors = palette()
    var details by remember(info) { mutableStateOf(false) }
    val bad = (info.signed && !info.signatureOk && !info.unknownKey && !info.unchecked) || (info.encrypted && !info.decrypted)
    // Not checked or key unknown: grey seal – green only for a signature that was really checked (Michelle 07.10.).
    val neutral = info.signed && !info.signatureOk && (info.unchecked || info.unknownKey) && !(info.encrypted && !info.decrypted)
    val tint = if (bad) colors.red else if (neutral) colors.secondary else colors.green
    val words = buildList {
        if (info.encrypted) add(if (info.decrypted) tr("Verschlüsselt") else tr("Verschlüsselt – nicht lesbar"))
        if (info.signed) add(when {
            !info.signatureOk && info.unchecked -> tr("Signiert – nicht geprüft")
            !info.signatureOk && info.unknownKey -> tr("Signiert – Schlüssel unbekannt")
            !info.signatureOk -> tr("Signatur ungültig")
            info.trusted -> tr("Signiert von {who}", "who" to info.signer.ifBlank { "?" })
            else -> tr("Signiert von {who} (nicht bestätigt)", "who" to info.signer.ifBlank { "?" })
        })
    }
    val method = when (info.kind) { Secure.SMIME -> "S/MIME"; Secure.PGP -> "OpenPGP"; else -> "" }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .clickable(role = Role.Button, onClickLabel = tr("Details")) { details = !details }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (info.encrypted) GlyphIcon(Glyph.Lock, tint, 18.dp, Modifier.padding(end = 6.dp))
        if (info.signed) GlyphIcon(Glyph.Seal, tint, 18.dp, Modifier.padding(end = 6.dp))
        BasicText((words + listOfNotNull(method.ifEmpty { null })).joinToString(" · "), style = style(14f, 500, if (bad) colors.red else colors.secondary))
    }
    if (details) {
        val lines = buildList {
            if (info.problem.isNotEmpty()) add(info.problem)
            if (info.signed && info.signatureOk && !info.trusted)
                add(tr("Der Inhalt ist unverändert, aber keine bekannte Stelle bestätigt, dass der Schlüssel wirklich zu {who} gehört.", "who" to info.signer))
            info.signerCert?.let { der ->
                runCatching { Secure.readCert(der) }.getOrNull()?.let { cert ->
                    add(tr("Ausgestellt für: {value}", "value" to cert.subjectX500Principal.name))
                    add(tr("Ausgestellt von: {value}", "value" to cert.issuerX500Principal.name))
                    add(tr("Gültig bis: {value}", "value" to java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY).format(cert.notAfter)))
                    add(tr("Fingerabdruck (SHA-256):") + " " + Secure.fingerprint(cert))
                }
            }
            if (info.encrypted && info.decrypted) add(tr("Nur du und die Empfänger können diese E-Mail lesen – auch der Mailserver nicht."))
        }
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.cell).padding(12.dp)) {
            lines.forEach { BasicText(it, style = style(13f, 400, colors.secondary), modifier = Modifier.padding(vertical = 2.dp)) }
        }
    }
}

/** A small question with one text field (password, name) – like iOS's alert with a text field. */
@Composable
fun PromptSheet(title: String, placeholder: String, action: String, secret: Boolean = false, message: String? = null,
                onDone: (String) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    var text by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).clickable(onClick = onClose).imePadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.liDialogFlaeche().padding(32.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell).clickable(enabled = false) {}) {
            BasicText(title, style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth().padding(top = 18.dp, start = 16.dp, end = 16.dp))
            message?.let { BasicText(it, style = style(13f, 400, colors.secondary).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) }
            Box(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.grouped).padding(10.dp)) {
                if (text.isEmpty()) BasicText(placeholder, style = style(17f, 400, colors.tertiary))
                androidx.compose.foundation.text.BasicTextField(text, { text = it }, singleLine = true, textStyle = style(17f, 400, colors.label),
                    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.blue),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = placeholder })
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue))
                }
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(colors.separator))
                Box(Modifier.weight(1f).fillMaxHeight().clickable { onDone(text) }, contentAlignment = Alignment.Center) {
                    BasicText(action, style = style(17f, 600, colors.blue))
                }
            }
        }
    }
}

/** Einstellungen › Sicherheit: off from the start (Tante Erna); on → per account certificate or key, defaults, Autocrypt. */
@Composable
fun SecuritySection(model: AppModel) {
    val colors = palette()
    // The switch and the rows below read the store, not Compose state: reading the version redraws them after a change –
    // without it the switch stayed off however often it was tapped (Michelle 07.10., card ab04cbed).
    @Suppress("UNUSED_VARIABLE") val version = model.version.intValue
    val keychain = model.keychain
    val context = androidx.compose.ui.platform.LocalContext.current
    var importFor by remember { mutableStateOf<Account?>(null) }
    var p12 by remember { mutableStateOf<ByteArray?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val pickP12 = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        p12 = uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() }
        if (p12 == null) importFor = null
    }
    val pickKey = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val data = uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() } ?: return@rememberLauncherForActivityResult
        notice = runCatching { keychain.importPublic(data); tr("Schlüssel importiert.") }.getOrElse { it.message }
        model.version.intValue++
    }
    Section(tr("Verschlüsselung und Signatur"), footer = tr("Profi-Funktion: E-Mails signieren und verschlüsseln mit S/MIME (wie Apple Mail) oder OpenPGP (wie Thunderbird). Ab Werk aus – für die meisten nicht nötig.")) {
        SwitchRow(tr("Verschlüsselung und Signatur"), keychain.enabled) { on ->
            model.store.setSetting("profi_verschluesselung", if (on) "1" else "0"); model.version.intValue++
        }
    }
    if (!keychain.enabled) return
    model.accounts().forEach { a ->
        Section(a.email) {
            val id = keychain.identity(a.id)
            if (id != null) ListRow(tr("S/MIME-Zertifikat"), value = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY).format(id.cert.notAfter),
                chevron = false) { keychain.removeIdentity(a.id); model.version.intValue++ }
            else ListRow(tr("S/MIME-Zertifikat importieren …"), chevron = false) { importFor = a; pickP12.launch(arrayOf("application/x-pkcs12", "*/*")) }
            val fpr = keychain.pgpFingerprint(a.id)
            if (fpr != null) ListRow(tr("OpenPGP-Schlüssel teilen …"), value = fpr.takeLast(8).chunked(4).joinToString(" "), chevron = false) {
                keychain.publicKey(a.id)?.let { key ->
                    context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, key)
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, tr("Mein öffentlicher OpenPGP-Schlüssel")), null))
                }
            } else ListRow(tr("OpenPGP-Schlüssel erzeugen"), chevron = false) {
                notice = runCatching { keychain.createPgp(a); tr("Schlüssel erzeugt.") }.getOrElse { it.message }
                model.version.intValue++
            }
            if (id != null || fpr != null) {
                val (sign, encrypt) = keychain.defaults(a.id)
                SwitchRow(tr("Neue E-Mails signieren"), sign, divider = true) { model.store.setSetting("signieren_${a.id}", if (it) "1" else "0"); model.version.intValue++ }
                SwitchRow(tr("Neue E-Mails verschlüsseln, wenn möglich"), encrypt) { model.store.setSetting("verschluesseln_${a.id}", if (it) "1" else "0"); model.version.intValue++ }
            }
        }
    }
    Section(tr("Schlüssel anderer"), footer = tr("OpenPGP-Schlüssel reisen in den E-Mails mit – so kann man ohne Schlüsselserver verschlüsselt antworten.")) {
        SwitchRow(tr("Autocrypt"), keychain.autocrypt, divider = true) { model.store.setSetting("autocrypt", if (it) "1" else "0"); model.version.intValue++ }
        ListRow(tr("Öffentlichen OpenPGP-Schlüssel importieren …"), chevron = false,
            divider = model.store.certificates().isNotEmpty() || model.store.pgpKeyList().isNotEmpty()) {
            pickKey.launch(arrayOf("application/pgp-keys", "text/plain", "*/*"))
        }
        val certs = model.store.certificates()
        val pgp = model.store.pgpKeyList()   // they were kept but not listed (Michelle 07.10., card 96c93a75)
        certs.forEachIndexed { i, (address, _) ->
            ListRow(address, value = "S/MIME", chevron = false, divider = i < certs.lastIndex || pgp.isNotEmpty()) { model.store.forgetCertificate(address); model.version.intValue++ }
        }
        pgp.forEachIndexed { i, (fingerprint, addresses) ->
            ListRow(addresses.replace(",", ", "), value = "OpenPGP " + fingerprint.takeLast(8).chunked(4).joinToString(" "), chevron = false,
                divider = i < pgp.lastIndex) { model.store.forgetPgpKey(fingerprint); model.version.intValue++ }
        }
    }
    notice?.let { BasicText(it, style = style(13f, 400, colors.secondary), modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp)) }
    val target = importFor
    li.material.LiErscheinen(target?.takeIf { p12 != null }, li.material.LiAuftrittArt.DIALOG) { target -> PromptSheet(tr("Passwort der Zertifikatsdatei"), tr("Passwort"), tr("Importieren"), secret = true,
        onDone = { pw ->
            notice = runCatching {
                val identity = keychain.importP12(target.id, p12!!, pw)
                if (target.email.lowercase() !in Secure.certAddresses(identity.cert)) tr("Achtung: Das Zertifikat gilt nicht für {address}.", "address" to target.email)
                else tr("Zertifikat importiert.")
            }.getOrElse { it.message }
            importFor = null; p12 = null; model.version.intValue++
        }, onClose = { importFor = null; p12 = null }) }
    Spacer(Modifier.height(0.dp))
}
