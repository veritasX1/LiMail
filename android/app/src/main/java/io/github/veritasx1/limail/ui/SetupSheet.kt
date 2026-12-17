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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Providers

/**
 * Add Account (card 12148c83), like the iPhone's "Neuer Account": name, address, password – the
 * servers are found by themselves. Said honestly before trying: providers that need an app password,
 * and those LiMail cannot reach yet.
 */
@Composable
fun SetupSheet(model: AppModel) {
    val colors = palette()
    // Michelle 13.11. (Olaf's tablet): away to another app and back, name and address were gone – Android had ended LiMail
    // in the background. What one typed survives that now; the password stays only in memory (it is not handed to the system's
    // saved state), as on the iPhone.
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var incoming by rememberSaveable { mutableStateOf("") }
    var outgoing by rememberSaveable { mutableStateOf("") }
    val state = model.setupState.value
    val busy = state == SetupState.Busy
    val problem = (state as? SetupState.Problem)?.message
    val manual = model.setupManual.value
    val provider = Providers.byDomain(email.substringAfterLast('@', "").trim())
    val complete = name.isNotBlank() && email.trim().matches(Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) && password.isNotEmpty() && provider?.oauthOnly != true &&
        (!manual || (incoming.isNotBlank() && outgoing.isNotBlank()))
    fun submit() = model.addAccount(name.trim(), email.trim(), password, if (manual) ManualServers(incoming, outgoing) else null, description.trim())
    val firstAccount = model.accounts().isEmpty()
    // The back gesture is „Abbrechen“ – it closed the whole app before (card 90d0c20f).
    androidx.activity.compose.BackHandler(enabled = !firstAccount) { model.cancelSetup() }

    Box(Modifier.liBlattFlaeche().fillMaxSize().background(colors.grouped).windowInsetsPadding(WindowInsets.statusBars).imePadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!firstAccount) BasicText(tr("Abbrechen"), style = style(17f, 400, if (busy) colors.secondary else colors.blue),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !busy, role = androidx.compose.ui.semantics.Role.Button, onClick = model::cancelSetup)
                        .padding(vertical = 10.dp))
                Spacer(Modifier.weight(1f))
            }
            GlyphIcon(Glyph.Envelope, colors.blue, 64.dp, Modifier.align(Alignment.CenterHorizontally))
            BasicText(tr("E-Mail-Account hinzufügen"), style = style(28f, 700, colors.label).copy(textAlign = TextAlign.Center),
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp, start = 24.dp, end = 24.dp))
            BasicText(tr("LiMail findet die Server deines Anbieters selbst. Deine Daten bleiben auf diesem Gerät und gehen nur an deinen Mailserver."),
                style = style(15f, 400, colors.secondary).copy(textAlign = TextAlign.Center), modifier = Modifier.padding(horizontal = 32.dp, vertical = 10.dp))

            // Anmelden mit Google-/Microsoft-Konto (card a6a0b680): when LiMail has a registration for the address's provider.
            val oauthProvider = io.github.veritasx1.limail.mail.OAuth.providerFor(email.trim())?.takeIf { io.github.veritasx1.limail.mail.OAuth.available(it) }
            if (oauthProvider != null) {
                val providerName = io.github.veritasx1.limail.mail.OAuth.PROVIDERS.getValue(oauthProvider).name
                FilledButton(if (busy) tr("Im Browser anmelden …") else tr("Mit {name} anmelden", "name" to providerName),
                    enabled = !busy && email.contains('@'), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    model.signIn(oauthProvider, name.trim(), email.trim())
                }
                if (busy) BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(8.dp)).clickable { model.cancelSignIn() }.padding(10.dp))
            }
            Section(null, footer = when {
                provider?.oauthOnly == true && oauthProvider != null -> tr("{provider} erlaubt die Anmeldung nur im Browser – nutze den Knopf oben.", "provider" to provider.name)
                provider?.oauthOnly == true -> tr("{provider} erlaubt die Anmeldung nur über sein eigenes Verfahren. Das ist in dieser LiMail noch nicht eingerichtet.", "provider" to provider.name)
                provider?.appPassword == true -> tr("{provider}: Bei Anmeldung in zwei Schritten brauchst du ein App-Passwort. Du erstellst es in den Konto-Einstellungen von {provider}.", "provider" to provider.name)
                else -> null
            }) {
                Field(tr("Name"), name, tr("Erna Beispiel"), KeyboardType.Text) { name = it }
                Field(tr("E-Mail"), email, tr("name@beispiel.de"), KeyboardType.Email) { email = it.trim() }
                Field(tr("Passwort"), password, tr("Erforderlich"), KeyboardType.Password, secret = true) { password = it }
                // Like Apple: how the account is called in the mailboxes; empty = the provider, else the address (card 52d5c104).
                Field(tr("Beschreibung"), description, provider?.name ?: email.trim().ifBlank { tr("Optional") }, KeyboardType.Text, divider = false) { description = it }
            }
            if (manual) {
                Section(tr("Server für eintreffende E-Mails"), footer = tr("Hostname, bei Bedarf mit Port – z. B. imap.beispiel.de oder imap.beispiel.de:993")) {
                    Field(tr("Hostname"), incoming, tr("imap.beispiel.de"), KeyboardType.Uri, divider = false) { incoming = it.trim() }
                }
                Section(tr("Server für ausgehende E-Mails")) {
                    Field(tr("Hostname"), outgoing, tr("smtp.beispiel.de"), KeyboardType.Uri, divider = false) { outgoing = it.trim() }
                }
            }
            problem?.let {
                BasicText(it, style = style(15f, 400, colors.red), modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp)
                    .semantics { contentDescription = it })
            }
            FilledButton(if (busy) tr("Wird geprüft …") else tr("Anmelden"), enabled = complete && !busy,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp)) { submit() }
        }
        li.material.LiErscheinen(state as? SetupState.Untrusted, li.material.LiAuftrittArt.DIALOG) { state -> UntrustedDialog(state.server, onCancel = model::cancelUntrusted) {
            model.trustAndRetry(state.server) { submit() }
        } }
    }
}

/**
 * Apple's "Identität des Servers kann nicht überprüft werden": the user decides. "Details" shows who the
 * certificate names, who issued it, until when, and its fingerprint – what you compare with the
 * server's admin. "Fortfahren" trusts exactly this certificate for this account.
 */
@Composable
fun UntrustedDialog(server: io.github.veritasx1.limail.mail.UntrustedServer, onCancel: () -> Unit, onContinue: () -> Unit) {
    val colors = palette()
    var details by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().liAbdunkeln(androidx.compose.ui.graphics.Color(0x66000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.liDialogFlaeche().padding(36.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.cell)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp)) {
                BasicText(tr("Identität des Servers kann nicht überprüft werden"), style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                BasicText(tr("Die Identität von „{host}“ kann nicht von LiMail überprüft werden. Überprüfe die Details des Zertifikats, um fortzufahren.", "host" to server.host),
                    style = style(13f, 400, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth())
                if (details) {
                    Spacer(Modifier.height(12.dp))
                    val until = java.time.Instant.ofEpochMilli(server.validUntil).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                    for ((label, value) in listOf(
                        tr("Ausgestellt für") to server.subject,
                        tr("Ausgestellt von") to if (server.selfSigned) tr("Selbst ausgestellt") else server.issuer,
                        tr("Gültig bis") to Dates.numeric(until),
                        tr("Fingerabdruck (SHA-256)") to server.fingerprint,
                    )) {
                        BasicText(label, style = style(12f, 600, colors.secondary), modifier = Modifier.padding(top = 6.dp))
                        BasicText(value, style = style(12f, 400, colors.label, tabular = true))
                    }
                }
            }
            for ((text, weight, action) in listOf(
                Triple(tr("Fortfahren"), 400, onContinue),
                Triple(if (details) tr("Details ausblenden") else tr("Details"), 400) { details = !details },
                Triple(tr("Abbrechen"), 600, onCancel),
            )) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                Box(Modifier.fillMaxWidth().height(44.dp).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = action),
                    contentAlignment = Alignment.Center) {
                    BasicText(text, style = style(17f, weight, colors.blue))
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, placeholder: String, type: KeyboardType, secret: Boolean = false, divider: Boolean = true,
                  onChange: (String) -> Unit) {
    val colors = palette()
    Box(Modifier.fillMaxWidth().padding(start = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, style = style(17f, 400, colors.label), modifier = Modifier.width(96.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) BasicText(placeholder, style = style(17f, 400, colors.tertiary))
                BasicTextField(value, onChange, singleLine = true, textStyle = style(17f, 400, colors.label),
                    cursorBrush = SolidColor(colors.blue),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
            }
        }
        if (divider) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(colors.separator))
    }
}
