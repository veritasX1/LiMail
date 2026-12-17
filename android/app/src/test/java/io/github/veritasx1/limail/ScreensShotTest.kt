package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.veritasx1.limail.data.MailStore
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.i18n.trn
import io.github.veritasx1.limail.mail.Body
import io.github.veritasx1.limail.mail.Category
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.mail.Mailbox
import io.github.veritasx1.limail.mail.Security
import io.github.veritasx1.limail.mail.Server
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Backend
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.SetupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The first screens with invented mails (pictures with -Pshots=<folder>): mailboxes, list, a mail, Add Account. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ScreensShotTest {
    @get:Rule val compose = createComposeRule()
    private val out = System.getProperty("limail.shots")

    private fun shot(name: String) {
        compose.waitForIdle()
        if (out != null) compose.onRoot().captureRoboImage("$out/$name.png")
    }

    fun demoStore() = emptyStore().also(::demo)
    fun fake(): Backend = Fake(emptyMap())

    private fun emptyStore() = MailStore(FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext()).name(null).callback(MailStore.CALLBACK).build()))

    private val now = System.currentTimeMillis()
    private val hour = 3_600_000L

    /** Invented people and mails only. */
    private fun demo(store: MailStore) = demo(store, askedCategories = true)

    /** [askedCategories]: the "Posteingang ordnen?" sheet was answered already (only its own test shows it). */
    private fun demo(store: MailStore, askedCategories: Boolean) {
        if (askedCategories) store.setSetting("kategorien", "0")
        val server = Server("imap.beispiel.test", 993, Security.SSL, "erna@beispiel.test")
        val id = store.addAccount("Erna", "erna@beispiel.test", server, server)
        store.setMailboxes(id, listOf(
            Mailbox("INBOX", Mailbox.Role.INBOX, 3, 6), Mailbox("Entwürfe", Mailbox.Role.DRAFTS, 0, 1),
            Mailbox("Gesendet", Mailbox.Role.SENT, 0, 12), Mailbox("Spam", Mailbox.Role.JUNK, 0, 2),
            Mailbox("Papierkorb", Mailbox.Role.TRASH, 0, 4), Mailbox("Archiv", Mailbox.Role.ARCHIVE, 0, 30),
            Mailbox("Rezepte", Mailbox.Role.OTHER, 1, 8)))
        val mails = listOf(
            Triple("Gärtnerei Sonnenblume", tr("Ihre Bestellung ist unterwegs"), tr("Guten Tag, Ihre Tulpenzwiebeln wurden heute verschickt und kommen voraussichtlich am Donnerstag an.")),
            Triple("Karl Beispiel", tr("Grillfest am Samstag"), tr("Hallo Erna, wir grillen ab 18 Uhr im Garten. Bringst du deinen Kartoffelsalat mit? Kinder sind natürlich auch willkommen.")),
            Triple("Lisa Muster", tr("Fotos vom Ausflug"), tr("Hier sind die Bilder vom Sonntag am See. Das Foto mit dem Schwan ist mein Liebling!")),
            Triple("Stadtbücherei", tr("Erinnerung: Rückgabe in 3 Tagen"), tr("Bitte denken Sie an die Rückgabe von zwei Medien bis zum Freitag.")),
            Triple("Turnverein 1890", tr("Neue Kurszeiten ab November"), tr("Liebe Mitglieder, ab dem 1. November beginnt die Rückengymnastik schon um 9 Uhr.")),
            Triple("Paul Beispiel", tr("Re: Rezept für Apfelkuchen"), tr("Danke für das Rezept! Ich habe ihn gestern gebacken, er war sofort weg.")),
        )
        store.putHeaders(id, "INBOX", mails.mapIndexed { i, (from, subject, _) ->
            Header(100L - i, null, from, "${from.lowercase().replace(' ', '.')}@beispiel.test", listOf("erna@beispiel.test"), subject,
                now - listOf(1, 3, 26, 50, 100, 200)[i] * hour, seen = i !in listOf(0, 1, 3), flagged = i == 2, answered = false, size = 2000)
        })
        mails.forEachIndexed { i, (_, _, text) -> store.setPreview(id, "INBOX", 100L - i, text) }
    }

    private open class Fake(val texts: Map<Long, String>) : Backend {
        val seen = mutableListOf<Long>()
        var added: Triple<String, String, String>? = null
        var syncs = 0
        override fun sync(onInbox: () -> Unit): String? { syncs++; return null }
        override fun body(mail: Stored, step: (String) -> Unit) = Body(texts[mail.header.uid] ?: mail.preview, null,
            if (mail.header.uid == 97L) listOf(io.github.veritasx1.limail.mail.Attachment("Ausleihliste.pdf", "application/pdf", 245_000, false)) else emptyList())
        override fun setSeen(mail: Stored, seen: Boolean) { this.seen += mail.header.uid }
        override fun addAccount(name: String, email: String, password: String, manual: io.github.veritasx1.limail.ui.ManualServers?,
                                trusted: Map<String, String>): SetupResult {
            added = Triple(name, email, password)
            return SetupResult.Added(1)
        }
        val sent = mutableListOf<io.github.veritasx1.limail.mail.Draft>()
        var offline = false
        override fun send(draft: io.github.veritasx1.limail.mail.Draft): String? {
            if (offline) throw io.github.veritasx1.limail.mail.NoConnection(java.net.ConnectException("Netz weg"))
            sent += draft; return null
        }
        val moved = mutableListOf<Pair<Long, String?>>()
        override fun move(mail: Stored, target: String?): String? { moved += mail.header.uid to target; return null }
        override fun setFlagged(mail: Stored, flagged: Boolean): String? = null
        val created = mutableListOf<String>()
        override fun createMailbox(account: Long, name: String): String? { created += name; return null }
        val renamed = mutableListOf<Pair<String, String>>()
        override fun renameMailbox(account: Long, name: String, newName: String): String? { renamed += name to newName; return null }
        val deleted = mutableListOf<String>()
        override fun deleteMailbox(account: Long, name: String): String? { deleted += name; return null }
        val drafts = mutableListOf<io.github.veritasx1.limail.mail.Draft>()
        override fun saveDraft(draft: io.github.veritasx1.limail.mail.Draft): String? { drafts += draft; return null }
    }

    private fun show(model: AppModel, dark: Boolean) = compose.setContent {
        CompositionLocalProvider(LocalPalette provides Palette(dark)) { LiMailUi(model) }
    }

    /** Newsletter-Werkstatt (card d716bc38): overview, Briefpapier, a newsletter, its preview, a list. */
    @Test
    fun workshop() {
        val dir = listOf(java.io.File("../../shared/newsletter"), java.io.File("../shared/newsletter")).first { it.exists() }
        io.github.veritasx1.limail.mail.Newsletter.load(java.io.File(dir, "vorlagen.json").readText())
        val store = emptyStore().also(::demo)
        val model = AppModel(store, fake(), background = { it() }, main = { it() })
        val g = io.github.veritasx1.limail.mail.Newsletter.Group.new("Turnverein").withText("Karl Beispiel <karl@beispiel.test>, Lisa Muster <lisa@beispiel.test>, paul@beispiel.test").first
        model.saveGroup(g)
        show(model, false)
        compose.onNodeWithText(tr("Newsletter-Werkstatt")).performScrollTo().performClick()
        compose.onNodeWithText(tr("Neuer Newsletter …")).performClick()
        shot("w1-briefpapier")
        compose.onNodeWithText(tr("Verein")).performClick()
        shot("w2-newsletter")
        compose.onNodeWithText(tr("Vorschau")).performClick()
        compose.waitForIdle()
        shot("w3-vorschau")
        compose.onNodeWithText(tr("Fertig")).performClick()
        compose.onNodeWithText(tr("Senden …")).performClick()
        shot("w4-senden")
        val doc = model.newsletters().single()
        assertEquals("verein", doc.vorlage)
        compose.onNodeWithText(tr("Abbrechen")).assertDoesNotExist()
    }

    @Test
    fun light() = screens(false)

    @Test
    fun dark() = screens(true)

    private fun screens(dark: Boolean) {
        val suffix = if (dark) "-dunkel" else ""
        val store = emptyStore().also(::demo)
        val fake = Fake(mapOf(99L to tr("Hallo Erna,\n\nwir grillen am Samstag ab 18 Uhr im Garten. Bringst du deinen Kartoffelsalat mit?\n\nKinder sind natürlich auch willkommen.\n\nViele Grüße\nKarl")))
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        model.lastSync.value = now
        show(model, dark)
        shot("1-postfaecher$suffix")
        compose.onNodeWithText(tr("Eingang")).performClick()
        shot("2-eingang$suffix")
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        shot("3-nachricht$suffix")
        assertEquals(listOf(99L), fake.seen)
        // Reply: the menu, then the sheet with Re:, the sender and the quote; send it.
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        compose.onNodeWithText(tr("Allen antworten")).assertExists()
        compose.onNodeWithText(tr("Antworten")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput("Ja, gern! ")
        shot("4-antworten$suffix")
        compose.onNodeWithContentDescription(tr("Senden")).performClick()
        compose.waitForIdle()
        val reply = fake.sent.single()
        assertEquals(tr("Re: {subject}", "subject" to tr("Grillfest am Samstag")).let { "Re: " + tr("Grillfest am Samstag") }, reply.subject)
        assertEquals("karl.beispiel@beispiel.test", reply.to)
        assertTrue(reply.text.startsWith("Ja, gern! ") && reply.text.contains("> "))
        // Papierkorb: the mail leaves the list at once and goes to the trash; back in the inbox.
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(99L to "Papierkorb"), fake.moved)
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertDoesNotExist()
        // Bewegen: the sheet lists the mailboxes; "Rezepte" takes it.
        compose.onNodeWithText(tr("Fotos vom Ausflug")).performClick()
        compose.onNodeWithContentDescription(tr("Bewegen")).performClick()
        compose.onNodeWithText(tr("Nachricht bewegen")).assertExists()
        shot("5-bewegen$suffix")
        compose.onNodeWithText("Rezepte").performClick()
        compose.waitForIdle()
        assertEquals(98L to "Rezepte", fake.moved.last())
        // Markieren …: the seven colours; green flags the mail green.
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        compose.onNodeWithText(tr("Markieren …")).performClick()
        shot("23-markieren-farben$suffix")
        compose.onNodeWithContentDescription(tr("Grün")).performClick()
        compose.waitForIdle()
        assertEquals(3, store.list(listOf(store.accounts().single().id to "INBOX")).first { it.header.uid == 96L }.header.flagColor)
        compose.onNodeWithText(tr("Eingang")).performClick()
        // Zu VIP hinzufügen: the sender gets a star in the list, the mailboxes a VIP row.
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).performClick()
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        compose.onNodeWithText(tr("Zu VIP hinzufügen")).performClick()
        compose.onNodeWithText(tr("Eingang")).performClick()  // back to the list
        compose.waitForIdle()
        shot("6-vip$suffix")
        // In Werbung bewegen: into the junk mailbox ("Spam" on this server).
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        compose.onNodeWithText(tr("In „Spam“ bewegen")).performClick()
        compose.waitForIdle()
        assertEquals(96L to "Spam", fake.moved.last())
        compose.onNodeWithText(tr("Postfächer")).performClick()  // back from the inbox
        compose.onNodeWithText(tr("Postfächer")).assertExists()
        compose.onNodeWithText(tr("VIP")).assertExists()
        shot("7-postfaecher-vip$suffix")
        // Anhänge: a tile with name and size under the header.
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Erinnerung: Rückgabe in 3 Tagen")).performClick()
        compose.onNodeWithText("Ausleihliste.pdf").assertExists()
        compose.onNodeWithText(tr("{n} KB", "n" to 245)).assertExists()
        shot("11-anhang$suffix")
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Postfächer")).performClick()
        // Filter: on → only unread ("Gefiltert nach: Ungelesen"); add "Markiert" in the sheet; off again.
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithContentDescription(tr("Filter")).performClick()
        compose.onNodeWithText(tr("Paul Beispiel")).assertDoesNotExist()  // read
        compose.onNodeWithText(tr("Stadtbücherei")).assertExists()  // unread
        shot("9-filter$suffix")
        compose.onNodeWithText(tr("Gefiltert nach: {criteria}", "criteria" to tr("Ungelesen"))).performClick()
        compose.onNodeWithText(tr("Markiert")).performClick()
        shot("9-filter-blatt$suffix")
        compose.onNodeWithText(tr("Fertig")).performClick()
        compose.onNodeWithText(tr("Keine gefilterten E-Mails")).assertExists()  // nothing unread and flagged
        compose.onNodeWithContentDescription(tr("Filter aus")).performClick()
        compose.onNodeWithText(tr("Paul Beispiel")).assertExists()
        // Wischen: halb nach links zeigt Mehr · Markieren · Papierkorb; ganz nach links = Papierkorb; nach rechts = gelesen.
        compose.onNodeWithText(tr("Turnverein 1890")).assertDoesNotExist()
        compose.onNodeWithText(tr("Paul Beispiel")).performTouchInput { swipeLeft(startX = right - 5f, endX = right - 500f) }
        compose.waitForIdle()
        compose.onNodeWithText(tr("Mehr")).assertExists()
        shot("12-wischen$suffix")
        compose.onNodeWithText(tr("Paul Beispiel")).performTouchInput { swipeLeft(startX = right - 5f, endX = left + 5f) }
        compose.waitForIdle()
        assertEquals(95L to "Papierkorb", fake.moved.last())
        // Gedrückt halten: preview card + menu; "Markieren" from the menu.
        compose.onNodeWithText(tr("Stadtbücherei")).performTouchInput { longClick() }
        compose.onNodeWithText(tr("Allen antworten")).assertExists()
        shot("13-vorschau$suffix")
        compose.onNodeWithText(tr("Markieren")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Allen antworten")).assertDoesNotExist()
        compose.onNodeWithText(tr("Gärtnerei Sonnenblume")).performTouchInput { swipeRight(startX = left + 5f, endX = left + 400f) }
        compose.waitForIdle()
        assertTrue(100L in fake.seen)
        compose.onNodeWithText(tr("Postfächer")).performClick()
        // Suchen: results while typing (words as prefixes), open one, back to the results, then end the search.
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Suchen")).performClick()
        compose.onNodeWithText(tr("Alle Postfächer")).assertExists()
        compose.onNodeWithContentDescription(tr("Suchbegriff")).performTextInput("rückg")
        compose.waitForIdle()
        shot("8-suche$suffix")
        compose.onNodeWithText(tr("Erinnerung: Rückgabe in 3 Tagen")).performClick()
        compose.onNodeWithText(tr("Suchen")).performClick()  // the back button carries the list's title
        compose.onNodeWithText(tr("Erinnerung: Rückgabe in 3 Tagen")).assertExists()
        compose.onNodeWithContentDescription(tr("Suche beenden")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("rückg"), model.recentSearches.toList())
        compose.onNodeWithText(tr("Postfächer")).performClick()
    }

    /** Senden widerrufen: nothing leaves during the wait; undo brings the mail back; after the wait it goes. */
    @Test
    fun undoSend() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val waiting = mutableListOf<Pair<Long, () -> Unit>>()
        val model = AppModel(store, fake, background = { it() }, main = { it() }, after = { ms, run -> waiting += ms to run })
        show(model, false)
        model.compose()
        model.draft.value = model.draft.value!!.copy(to = "karl.beispiel@beispiel.test", subject = tr("Kartoffelsalat"), text = "Bringe ich mit!")
        model.send()
        compose.waitForIdle()
        assertTrue(fake.sent.isEmpty())
        assertEquals(10_000L, waiting.single().first)
        shot("10-senden-widerrufen")
        compose.onNodeWithText(tr("Senden widerrufen")).performClick()
        compose.waitForIdle()
        assertEquals(tr("Kartoffelsalat"), model.draft.value?.subject)
        waiting.single().second()  // the old timer fires: must not send the taken-back mail
        assertTrue(fake.sent.isEmpty())
        model.send()
        waiting.last().second()
        assertEquals(tr("Kartoffelsalat"), fake.sent.single().subject)
        assertEquals(null, model.pendingSend.value)
    }

    /** Einstellungen: preview lines, ask before deleting, undo delay – kept in the store. */
    @Test
    fun settings() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Einstellungen")).performScrollTo().performClick()
        shot("14-einstellungen")
        // „Rundgang erneut zeigen“ (Olaf 07.10.): the first-start tour once more, the account stays.
        compose.onNodeWithText(tr("Rundgang erneut zeigen")).performScrollTo().performClick()
        compose.onNodeWithText(tr("Willkommen bei LiMail")).assertExists()
        compose.runOnIdle { model.tourAgain.value = false }
        compose.onNodeWithText(tr("Einstellungen")).performScrollTo().performClick()
        // Card 12148c83: a mail account switched off for a while – kept, but not fetched nor shown; on again.
        compose.onAllNodesWithText("erna@beispiel.test", substring = true)[0].performClick()   // the account row (the signature names it too)
        compose.onNodeWithText(tr("Account vorübergehend ausschalten")).performClick()
        assertTrue(model.inboxes().isEmpty() && !model.accounts().single().enabled)
        compose.onNodeWithText(tr("{email} – aus", "email" to "erna@beispiel.test")).performClick()
        compose.onNodeWithText(tr("Account wieder einschalten")).performClick()
        assertTrue(model.accounts().single().enabled && model.inboxes().isNotEmpty())
        // TalkBack (card 7dd47acb): a switch says what it is and whether it is on – one node with role and state.
        val switch = androidx.compose.ui.test.hasText(tr("Vor dem Löschen fragen")) and androidx.compose.ui.test.isToggleable()
        compose.onNode(switch).performScrollTo().assertIsOff()
        assertEquals(androidx.compose.ui.semantics.Role.Switch,
            compose.onNode(switch).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Role])
        compose.onNode(switch).performClick().assertIsOn()
        assertTrue(model.askBeforeDeleting)
        compose.onNodeWithText(tr("Senden widerrufen")).performScrollTo().performClick()
        compose.onNodeWithText(tr("{n} Sekunden", "n" to 30)).performClick()
        assertEquals(30, model.undoSeconds)
        compose.onNodeWithText(tr("Vorschau")).performScrollTo().performClick()
        compose.onNodeWithText(tr("Keine")).performClick()
        assertEquals(0, model.previewLines)
        compose.onNodeWithContentDescription(tr("Signatur für {account}", "account" to "erna@beispiel.test")).performScrollTo().performTextInput("Viele Grüße\nErna")
        shot("14-einstellungen-signatur")
        compose.onNodeWithText(tr("Postfächer")).performScrollTo().performClick()  // back
        // The signature: under a new mail, above the quote in a reply.
        model.compose()
        assertEquals("\n\nViele Grüße\nErna", model.draft.value?.text)
        model.discardDraft()
        // Asking before deleting: Papierkorb shows a confirmation first.
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        assertTrue(fake.moved.isEmpty())
        compose.onNodeWithText(tr("In den Papierkorb")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(99L to "Papierkorb"), fake.moved)
    }

    /** Formatieren: "Aa" shows the format bar; bold makes the draft carry HTML. */
    @Test
    fun formatting() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        model.compose()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(tr("Formatieren")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performClick()
        compose.onNodeWithContentDescription(tr("Fett")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput("Wichtig")
        compose.waitForIdle()
        shot("25-formatieren")
        assertTrue(model.draft.value?.text?.contains("Wichtig") == true)
        assertTrue(model.draft.value?.html?.let { it.contains("<b>") || it.contains("font-weight") } == true)
    }

    /** One-Click (RFC 8058): after the one quiet request the banner says „abgemeldet“ at once (Michelle 07.10.: it stayed). */
    @Test
    fun oneClickUnsubscribeShowsDone() {
        val store = emptyStore().also(::demo)
        val posted = mutableListOf<String>()
        val fake = object : Fake(emptyMap()) {
            override fun body(mail: Stored, step: (String) -> Unit) = Body.parse(("From: Schuhe <news@schuhe.test>\r\n" +
                "List-Unsubscribe: <https://liste.schuhe.test/ab/123>\r\nList-Unsubscribe-Post: List-Unsubscribe=One-Click\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\nNeue Schuhe …\r\n").toByteArray())
            override fun oneClickUnsubscribe(url: String): String? { posted += url; return null }
        }
        // Like on the phone: the request runs later, its answer arrives after the sheet has closed.
        val later = mutableListOf<() -> Unit>()
        val model = AppModel(store, fake, background = { later += it }, main = { it() })
        show(model, false)
        fun runLater() { while (later.isNotEmpty()) later.removeAt(0)() }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.runOnIdle { runLater() }   // the mail's text
        compose.onNodeWithText(tr("Abmelden")).performClick()
        compose.onNodeWithText(tr("Von dieser Liste abmelden")).performClick()
        compose.waitForIdle()
        compose.runOnIdle { runLater() }   // the One-Click request answers
        compose.waitForIdle()
        assertEquals(listOf("https://liste.schuhe.test/ab/123"), posted)
        compose.onNodeWithText(tr("Von dieser Liste abgemeldet.")).assertExists()
    }

    /** Card f67644fd: with „Gelöschte E-Mails ins Archiv“ the reading bar's button says and shows „Archivieren“, no delete question. */
    @Test
    fun archiveModeButton() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        model.askBeforeDeleting = true
        model.setDiscardsToArchive(store.accounts().single().id, true)
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).assertDoesNotExist()
        compose.onNodeWithContentDescription(tr("Archivieren")).performClick()
        compose.waitForIdle()
        assertEquals(null, model.confirmTrash.value)
    }

    /** Card 9d60c389: „Eigene Zeit …“ is one iOS sheet – calendar and time wheels, the next full hour preset. */
    @Test
    fun customTimeSheet() {
        var picked = 0L
        compose.setContent {
            CompositionLocalProvider(LocalPalette provides Palette(false)) {
                io.github.veritasx1.limail.ui.TimeSheet(tr("Erinnern"), onPick = { picked = it }) {}
            }
        }
        compose.onNodeWithText(tr("Eigene Zeit …")).performClick()
        compose.onNodeWithText(tr("Uhrzeit")).assertExists()
        val inAWeek = java.time.LocalDate.now().plusDays(7)
        if (inAWeek.month != java.time.LocalDate.now().month) compose.onNodeWithContentDescription(tr("Nächster Monat")).performClick()
        compose.onNodeWithContentDescription(io.github.veritasx1.limail.ui.Dates.dayName(inAWeek)).performClick()
        shot("31-eigene-zeit")
        compose.onNodeWithText(tr("Fertig")).performClick()
        val at = java.time.Instant.ofEpochMilli(picked).atZone(java.time.ZoneId.systemDefault())
        assertEquals(inAWeek, at.toLocalDate())
        assertEquals(0, at.minute)
    }

    /** Card 4d70046d: Unterstrichen switches off again like Fett – only the first word arrives underlined. */
    @Test
    fun underlineOff() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        model.compose()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(tr("Formatieren")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performClick()
        compose.onNodeWithContentDescription(tr("Unterstrichen")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput("Eins")
        compose.onNodeWithContentDescription(tr("Unterstrichen")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput(" zwei")
        compose.waitForIdle()
        val html = model.draft.value?.html.orEmpty()
        assertTrue(html, Regex("(?s)<u>Eins</u>|text-decoration: ?underline[^>]*>Eins<").containsMatchIn(html))
        assertTrue(html, !Regex("(?s)(<u>[^<]*zwei)|(underline[^>]*>[^<]*zwei)").containsMatchIn(html))
    }

    /** Card 4d70046d: Enter in an empty list item ends the list, like Apple – the next line is plain text again. */
    @Test
    fun emptyListItemEndsList() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        model.compose()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(tr("Formatieren")).performClick()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performClick()
        compose.onNodeWithContentDescription(tr("Aufzählung")).performClick()
        val body = compose.onNodeWithContentDescription(tr("Text der E-Mail"))
        body.performTextInput("Milch"); body.performTextInput("\n"); body.performTextInput("Eier"); body.performTextInput("\n")
        body.performTextInput("\n"); body.performTextInput("Danach normal")
        compose.waitForIdle()
        val html = model.draft.value?.html.orEmpty()
        assertTrue(html, Regex("(?s)<li>[^<]*Milch.*<li>[^<]*Eier.*</ul>.*Danach normal").containsMatchIn(html))
        assertTrue(html, !Regex("(?s)<li>[^<]*Danach").containsMatchIn(html))
    }

    /** Entwürfe: what is typed survives a restart; "Entwurf sichern" hands it to the server; a mail in Entwürfe opens for writing. */
    @Test
    fun drafts() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        model.compose()
        compose.onNodeWithContentDescription(tr("Betreff")).performTextInput(tr("Kuchenrezept"))
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput("Zuerst die Butter …")
        compose.waitForIdle()
        // The app is closed mid-sentence: a new start brings the sheet back exactly as it was.
        val again = AppModel(store, fake, background = { it() }, main = { it() })
        assertEquals(tr("Kuchenrezept"), again.draft.value?.subject)
        assertEquals("Zuerst die Butter …", again.draft.value?.text)
        again.toString()
        model.attach("Rezept.pdf", "application/pdf", ByteArray(245_000))
        compose.waitForIdle()
        compose.onNodeWithText("Rezept.pdf").assertExists()
        shot("15-entwurf-anhang")
        // Abbrechen → Entwurf löschen / Entwurf sichern / Weiter bearbeiten.
        compose.onNodeWithText(tr("Abbrechen")).performClick()
        shot("15-entwurf-sichern")
        compose.onNodeWithText(tr("Entwurf sichern")).performClick()
        compose.waitForIdle()
        assertEquals(tr("Kuchenrezept"), fake.drafts.single().subject)
        assertEquals(null, model.draft.value)
        assertEquals(null, AppModel(store, fake, background = { it() }, main = { it() }).draft.value)  // nothing left open
        // A mail in Entwürfe: tapping opens it for writing, with the saved copy remembered (to replace or delete it).
        val id = store.accounts().single().id
        store.putHeaders(id, "Entwürfe", listOf(io.github.veritasx1.limail.mail.Header(7, null, "Erna", "erna@beispiel.test",
            listOf("karl.beispiel@beispiel.test"), tr("Kuchenrezept"), now, seen = true, flagged = false, answered = false, size = 300)))
        model.read(store.list(listOf(id to "Entwürfe")).single())
        compose.waitForIdle()
        assertEquals("karl.beispiel@beispiel.test", model.draft.value?.to)
        assertEquals(7L, model.draft.value?.saved?.header?.uid)
    }

    /** Postausgang: offline, the mail waits (and survives a restart); online again, it leaves by itself. */
    @Test
    fun outbox() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap()).apply { offline = true }
        var scheduled = 0
        val model = AppModel(store, fake, background = { it() }, main = { it() }, outboxWaiting = { scheduled++ })
        model.undoSeconds = 0
        show(model, false)
        model.compose()
        // Adressen vorschlagen: typing "kar" offers Karl from the inbox; a tap fills in name and address.
        compose.onNodeWithContentDescription(tr("An")).performTextInput("kar")
        compose.waitForIdle()
        shot("17-adressvorschlag")
        compose.onNodeWithText("Karl Beispiel").performClick()
        assertEquals("Karl Beispiel <karl.beispiel@beispiel.test>, ", model.draft.value?.to)
        model.setDraft(model.draft.value!!.copy(subject = tr("Zug verpasst"), text = "Komme eine Stunde später."))
        model.send()
        compose.waitForIdle()
        assertTrue(fake.sent.isEmpty())
        assertEquals(1, store.outbox().size)
        assertTrue(scheduled >= 1)
        assertEquals(null, AppModel(store, fake, background = { it() }, main = { it() }).draft.value)  // it is in the Postausgang, not lost
        compose.onNodeWithText(tr("Postausgang")).assertExists()
        shot("16-postausgang")
        compose.onNodeWithText(tr("Postausgang")).performClick()
        compose.onNodeWithText("karl.beispiel@beispiel.test", substring = true).assertExists()
        compose.onNodeWithText(tr("Postfächer")).performClick()
        // Online again: the next refresh sends it, the Postausgang disappears.
        fake.offline = false
        model.refresh()
        compose.waitForIdle()
        assertEquals(tr("Zug verpasst"), fake.sent.single().subject)
        assertTrue(store.outbox().isEmpty())
        compose.onNodeWithText(tr("Postausgang")).assertDoesNotExist()
    }

    /** Konversationen: a question and its two answers (one from Erna, in Gesendet) are one row with "3"; tapping shows all. */
    @Test
    fun conversations() {
        val store = emptyStore().also(::demo)
        val id = store.accounts().single().id
        val root = "<grill@beispiel.test>"
        fun h(uid: Long, from: String, address: String, subject: String, hours: Int, seen: Boolean) =
            Header(uid, "<$uid@beispiel.test>", from, address, listOf("erna@beispiel.test"), subject, now - hours * hour, seen, false, false, 900, thread = root)
        store.putHeaders(id, "INBOX", listOf(h(200, "Karl Beispiel", "karl.beispiel@beispiel.test", tr("Re: Grillfest am Samstag"), 0, false)))
        store.putHeaders(id, "Gesendet", listOf(h(201, "Erna", "erna@beispiel.test", tr("Re: Grillfest am Samstag"), 1, true)))
        store.putHeaders(id, "INBOX", listOf(Header(99, root, "Karl Beispiel", "karl.beispiel@beispiel.test", listOf("erna@beispiel.test"),
            tr("Grillfest am Samstag"), now - 3 * hour, true, false, true, 2000, thread = root)))
        store.setPreview(id, "INBOX", 200, tr("Super, dann bis Samstag! Ich bringe die Würstchen."))
        store.setPreview(id, "Gesendet", 201, tr("Klar, der Kartoffelsalat kommt mit."))
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("3").assertExists()
        shot("18-konversation-liste")
        compose.onNodeWithText(tr("Re: Grillfest am Samstag")).performClick()
        compose.onNodeWithText(trn("{n} E-Mail", "{n} E-Mails", 3)).assertExists()
        compose.onNodeWithText(tr("Ich")).assertExists()
        shot("18-konversation")
        // Card 8224053e (Michelle): „Benachrichtige mich“ in the conversation's reply menu too, like Apple.
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        shot("18-konversation-antworten")
        compose.onNodeWithText(tr("Benachrichtige mich")).performClick()
        assertTrue(root in store.watched())
        compose.onNodeWithContentDescription(tr("Antworten")).performClick()
        compose.onNodeWithText(tr("Nicht mehr benachrichtigen")).assertExists()
        // Card 5a571c1b: TalkBack says Apple's word for it in the list – „Mitteilungen an“.
        compose.runOnIdle { model.back() }
        compose.onNodeWithContentDescription(tr("Mitteilungen an"), substring = true).assertExists()
    }

    /** Kategorien (card 961b209e): the suggestion once, then the bar; each mail where the rules put it; a sender moved. */
    @Test
    fun categories() {
        val store = emptyStore().also { demo(it, askedCategories = false) }
        val id = store.accounts().single().id
        fun h(uid: Long, from: String, address: String, subject: String, hours: Int, signs: Category.Companion.Signs) =
            Header(uid, null, from, address, listOf("erna@beispiel.test"), subject, now - hours * hour, false, false, false, 900,
                category = Category.of(address, subject, signs))
        val list = Category.Companion.Signs(listUnsubscribe = true)
        store.putHeaders(id, "INBOX", listOf(
            h(300, "Gärtnerei Sonnenblume", "versand@gaertnerei.test", tr("Ihre Bestellung ist unterwegs"), 2, Category.Companion.Signs(autoSubmitted = "auto-generated")),
            h(301, "Schuhhaus Lauf", "angebote@schuhhaus.test", tr("Nur heute: 20 % auf Wanderschuhe"), 4, list),
            h(302, "Schuhhaus Lauf", "angebote@schuhhaus.test", tr("Neue Herbstmodelle eingetroffen – jetzt sichern"), 30, list),
            h(303, "Turnverein 1890", "verein@turnverein.test", tr("Vereinszeitung Oktober"), 6, list),
        ))
        store.putHeaders(id, "INBOX", listOf(Header(95L, null, "Turnverein 1890", "turnverein.1890@beispiel.test", listOf("erna@beispiel.test"),
            tr("Neue Kurszeiten ab November"), now - 100 * hour, true, false, false, 2000, category = Category.UPDATES)))
        store.setPreview(id, "INBOX", 300, tr("Ihre Tulpenzwiebeln sind auf dem Weg und kommen am Donnerstag."))
        store.setPreview(id, "INBOX", 301, tr("Wanderschuhe für jedes Wetter – nur heute reduziert."))
        store.setPreview(id, "INBOX", 302, tr("Die neuen Herbstmodelle sind da."))
        store.setPreview(id, "INBOX", 303, tr("Alles über das Sommerfest und die neuen Kurse."))
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Posteingang ordnen?")).assertExists()
        shot("40-kategorien-vorschlag")
        compose.onNodeWithText(tr("Einschalten")).performClick()
        // Primär: people only.
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertExists()
        compose.onNodeWithText(tr("Nur heute: 20 % auf Wanderschuhe")).assertDoesNotExist()
        shot("41-kategorien-primaer")
        compose.onNodeWithContentDescription(tr("Transaktionen"), substring = true).performClick()   // a symbol button (card 152271eb)
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).assertExists()
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertDoesNotExist()
        // Werbeaktionen, grouped by sender: the shoe shop is one row with 2.
        compose.onNodeWithContentDescription(tr("Werbung"), substring = true).performClick()   // a symbol button (card 152271eb)
        compose.onNodeWithText("2").assertExists()
        shot("42-kategorien-werbeaktionen")
        compose.onNodeWithText(tr("Nur heute: 20 % auf Wanderschuhe")).performClick()
        compose.onNodeWithText(tr("Neue Herbstmodelle eingetroffen – jetzt sichern")).assertExists()
        model.back()
        // The turn club's newsletter belongs to Primär for Erna: "Absender kategorisieren".
        compose.onNodeWithContentDescription(tr("Neuigkeiten"), substring = true).performClick()   // a symbol button (card 152271eb)
        val club = model.store.list(listOf(id to "INBOX")).first { it.header.uid == 303L }
        model.setCategory(club, Category.PRIMARY)
        compose.onNodeWithContentDescription(tr("Wichtiges"), substring = true).performClick()   // a symbol button (card 152271eb)
        compose.onNodeWithText(tr("Vereinszeitung Oktober")).assertExists()
        // ⋯ → Listenansicht: everything in one list again.
        compose.onNodeWithContentDescription(tr("Mehr")).performClick()
        compose.onNodeWithText(tr("Listenansicht")).performClick()
        compose.onNodeWithText(tr("Nur heute: 20 % auf Wanderschuhe")).assertExists()
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertExists()
    }

    /** Nachfassen (card 5907269d): Erna's question to Karl, unanswered for 4 days, is back on top; Karl's answer lets it go. Wichtig: Karl's question to Erna by name. */
    @Test
    fun followUpAndImportant() {
        val store = emptyStore().also(::demo)
        val id = store.accounts().single().id
        val day = 24 * hour
        fun sent(uid: Long, subject: String, days: Long) = Header(uid, "<f$uid@beispiel.test>", "Erna", "erna@beispiel.test",
            listOf("karl.beispiel@beispiel.test"), subject, now - days * day, true, false, false, 900)
        store.putHeaders(id, "Gesendet", listOf(sent(400, tr("Kuchen für Sonntag"), 4), sent(401, tr("Gartenschere"), 1), sent(402, tr("Danke!"), 5)))
        store.setPreview(id, "Gesendet", 400, tr("Hallo Karl, soll ich Apfel- oder Käsekuchen mitbringen? Gruß Erna"))
        store.setPreview(id, "Gesendet", 401, tr("Hast du meine Gartenschere noch?"))
        store.setPreview(id, "Gesendet", 402, tr("Danke für den schönen Abend."))
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() }, clock = { now })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Wichtig")).assertExists()
        compose.onAllNodesWithText(tr("Nachfassen"))[0].assertExists()  // the caption (the swipe action carries the word too)
        compose.onNodeWithText(tr("Kuchen für Sonntag")).assertExists()        // 4 days, a question
        compose.onNodeWithText(tr("Gartenschere")).assertDoesNotExist()        // only 1 day
        compose.onNodeWithText(tr("Danke!")).assertDoesNotExist()              // no question
        shot("43-nachfassen-wichtig")
        // Karl answers: the follow-up goes by itself.
        store.putHeaders(id, "INBOX", listOf(Header(500, "<a500@beispiel.test>", "Karl Beispiel", "karl.beispiel@beispiel.test",
            listOf("erna@beispiel.test"), tr("Re: Kuchen für Sonntag"), now - hour, false, false, false, 900, thread = "<f400@beispiel.test>")))
        model.version.intValue++
        compose.waitForIdle()
        compose.onNodeWithText(tr("Kuchen für Sonntag")).assertDoesNotExist()
        // Switched off: no section at all.
        store.putHeaders(id, "Gesendet", listOf(sent(403, tr("Fahrrad"), 6)))
        store.setPreview(id, "Gesendet", 403, tr("Brauchst du das Fahrrad noch?"))
        model.version.intValue++
        compose.onNodeWithText(tr("Fahrrad")).assertExists()
        model.followUpOn = false
        compose.waitForIdle()
        compose.onNodeWithText(tr("Fahrrad")).assertDoesNotExist()
    }

    /** Card 0e0e5931 (Michelle): an answer to an unread wichtig mail – the conversation stays one row, under Wichtig. */
    @Test
    fun importantConversationShownOnce() {
        val store = emptyStore().also(::demo)
        val id = store.accounts().single().id
        val thread = "<frist@beispiel.test>"
        store.putHeaders(id, "INBOX", listOf(Header(600, thread, "Amt", "amt@beispiel.test", listOf("erna@beispiel.test"),
            "Frist für Ihre Unterlagen", now - hour, false, false, false, 900, thread = thread)))
        store.setPreview(id, "INBOX", 600, "Bitte bis Freitag einreichen.")
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() }, clock = { now })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("Frist für Ihre Unterlagen").assertExists()
        store.putHeaders(id, "INBOX", listOf(Header(601, "<antwort@beispiel.test>", "Karl Beispiel", "karl.beispiel@beispiel.test",
            listOf("erna@beispiel.test"), "Re: Frist für Ihre Unterlagen", now - hour / 2, false, false, false, 900, thread = thread)))
        model.version.intValue++
        compose.waitForIdle()
        // One row for the conversation, under Wichtig – its newest wichtig mail (the answer has a Frist too), as on
        // Ubuntu (model.py conversations) and in Apple Mail; not a second row below.
        compose.onAllNodesWithText("Frist für Ihre Unterlagen", substring = true).assertCountEquals(1)
    }

    /** Intelligentes Postfach (card b5eaee95): made in Bearbeiten from a condition, then it lists what fits; a rule in Einstellungen. */
    @Test
    fun smartBoxAndRule() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Bearbeiten")).performClick()
        compose.onNodeWithText(tr("Neues intelligentes Postfach")).performScrollTo().performClick()
        compose.onNodeWithContentDescription(tr("Name")).performTextInput(tr("Bücherei"))
        compose.onNodeWithContentDescription(tr("Wert der Bedingung {n}", "n" to 1)).performTextInput("bücherei")
        shot("44-intelligentes-postfach")
        compose.onNodeWithText(tr("Sichern")).performClick()
        compose.onNodeWithText(tr("Fertig")).performClick()
        compose.onNodeWithText(tr("Bücherei")).performClick()
        compose.onNodeWithText(tr("Erinnerung: Rückgabe in 3 Tagen")).assertExists()
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertDoesNotExist()
        model.back()
        // A rule: Einstellungen › Regel hinzufügen.
        compose.onNodeWithText(tr("Einstellungen")).performScrollTo().performClick()
        compose.onNodeWithText(tr("Regel hinzufügen")).performScrollTo().performClick()
        compose.onNodeWithContentDescription(tr("Name")).performTextInput(tr("Verein"))
        compose.onNodeWithText(tr("Absender") + " ▾").performClick()
        compose.onNodeWithText(tr("Betreff")).performClick()
        compose.onNodeWithContentDescription(tr("Wert der Bedingung {n}", "n" to 1)).performTextInput(tr("Kurszeiten"))
        shot("45-regel")
        compose.onNodeWithText(tr("Sichern")).performClick()
        assertEquals(listOf(tr("Verein")), model.rules().map { it.name })
        assertEquals(tr("Kurszeiten"), model.rules().single().conditions.single().value)
    }

    /** Herunterziehen zum Aktualisieren (card e62988bf): in the list and in Postfächer a pull syncs; TalkBack has „Aktualisieren“. */
    @Test
    fun pullToRefresh() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        compose.onRoot().performTouchInput { swipeDown(startY = top + 300f, endY = top + 1300f, durationMillis = 600) }
        compose.waitForIdle()
        assertEquals(1, fake.syncs)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onRoot().performTouchInput { swipeDown(startY = top + 300f, endY = top + 1300f, durationMillis = 600) }
        compose.waitForIdle()
        assertEquals(2, fake.syncs)
        compose.onNodeWithText(tr("Eingang")).performTouchInput { swipeDown(startY = top, endY = top + 40f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(2, fake.syncs)   // a small tug is not enough
        compose.onAllNodes(hasCustomAction(tr("Aktualisieren")))[0].performCustomAction(tr("Aktualisieren"))
        assertEquals(3, fake.syncs)
        // Mid-pull, finger still down: the list follows, the indicator fills tick by tick.
        compose.onRoot().performTouchInput { down(Offset(centerX, top + 300f)); repeat(12) { moveBy(Offset(0f, 50f), 16) } }
        shot("30-herunterziehen")
        compose.onRoot().performTouchInput { up() }
    }

    private fun hasCustomAction(label: String) = androidx.compose.ui.test.SemanticsMatcher("has action $label") { node ->
        node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { null }?.any { a -> a.label == label } == true
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performCustomAction(label: String) {
        val action = fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnIdle { action.action() }
    }

    /** Bearbeiten: switch on the intelligent mailbox "Markiert", open it; create, rename and delete a mailbox (card 7592e633). */
    @Test
    fun editMailboxes() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Bearbeiten")).performClick()
        compose.onNodeWithText(tr("Markiert")).performClick()
        shot("19-postfaecher-bearbeiten")
        // By its action, not its place: scrolled to the end the row sits under the floating bottom bar.
        compose.onNodeWithText(tr("Neues Postfach")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithContentDescription(tr("Name des Postfachs")).performTextInput("Urlaub 2026")
        compose.onNodeWithText(tr("Sichern")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Urlaub 2026"), fake.created)
        // An own mailbox: tap → Postfach bearbeiten (name, Postfach löschen); the standard ones are not offered.
        compose.onNodeWithText(tr("Papierkorb")).assertDoesNotExist()
        compose.onNodeWithText("Rezepte").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        shot("19b-postfach-bearbeiten")
        compose.onNodeWithContentDescription(tr("Name des Postfachs")).performTextClearance()
        compose.onNodeWithContentDescription(tr("Name des Postfachs")).performTextInput("Backen")
        compose.onNodeWithText(tr("Sichern")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Rezepte" to "Backen"), fake.renamed)
        compose.onNodeWithText("Rezepte").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(tr("Postfach löschen")).performClick()
        shot("19c-postfach-loeschen")
        compose.onNodeWithText(tr("Löschen")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Rezepte"), fake.deleted)
        compose.onNodeWithText(tr("Fertig")).performClick()
        compose.onNodeWithText(tr("Markiert")).performClick()
        compose.onNodeWithText(tr("Fotos vom Ausflug")).assertExists()  // Lisa's flagged mail
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).assertDoesNotExist()
        assertTrue(model.favorites().first { it.first == AppModel.Favorite.FLAGGED }.second)
    }

    /** Lesen ohne Sackgasse: offline the mail shows what is known, the reason and "Erneut versuchen"; online again it loads. */
    @Test
    fun readingNeverDeadEnds() {
        val store = emptyStore().also(::demo)
        var offline = true
        val backend = object : Backend by Fake(emptyMap()) {
            override fun body(mail: Stored, step: (String) -> Unit): Body? {
                if (offline) throw io.github.veritasx1.limail.mail.NoConnection(java.net.UnknownHostException("imap.beispiel.test"))
                return Body("Hallo Erna, wir grillen ab 18 Uhr.", null, emptyList())
            }
        }
        val model = AppModel(store, backend, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.onNodeWithText(tr("Keine Verbindung zum Server. Der Text wird geladen, sobald das Gerät wieder online ist – im WLAN oder Mobilnetz.")).assertExists()
        compose.onNodeWithText(tr("Erneut versuchen")).assertExists()
        shot("20-offline-lesen")
        offline = false
        model.networkBack.intValue++  // the phone is online again
        compose.waitForIdle()
        compose.onNodeWithText("Hallo Erna, wir grillen ab 18 Uhr.").assertExists()
    }

    /** Nur ein Anhang, kein Textteil (DMARC-Bericht, card 65862a34): kein „Wird geladen“, der Anhang steht da. */
    @Test
    fun attachmentOnlyMailIsNotStuckLoading() {
        val store = emptyStore().also(::demo)
        val backend = object : Backend by Fake(emptyMap()) {
            override fun body(mail: Stored, step: (String) -> Unit) = Body.parse(("From: Bericht <bericht@beispiel.test>\r\n" +
                "MIME-Version: 1.0\r\nContent-Type: application/gzip; name=\"bericht.xml.gz\"\r\n" +
                "Content-Disposition: attachment; filename=\"bericht.xml.gz\"\r\nContent-Transfer-Encoding: base64\r\n\r\n" +
                "H4sIAAAAAAAAA8tIzcnJBwCGphA2BQAAAA==\r\n").toByteArray())
        }
        val model = AppModel(store, backend, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Wird geladen …")).assertDoesNotExist()
        compose.onNodeWithText(tr("Erneut versuchen")).assertDoesNotExist()
        compose.onNodeWithText("bericht.xml.gz", substring = true).assertExists()
    }

    /** Absender antippen → blockieren (banner, settings list, freigeben); Abmelden per Mail an die Liste. */
    @Test
    fun blockAndUnsubscribe() {
        val store = emptyStore().also(::demo)
        val fake = object : Fake(emptyMap()) {
            override fun body(mail: Stored, step: (String) -> Unit) = Body.parse(("From: Turnverein <info@turnverein.beispiel.test>\r\n" +
                "List-Unsubscribe: <mailto:abmelden@turnverein.beispiel.test?subject=Abmelden>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n" +
                "Liebe Mitglieder …\r\n").toByteArray())
        }
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.onNodeWithText(tr("Diese E-Mail kommt von einer Mailingliste.")).assertExists()
        shot("21-mailingliste")
        compose.onNodeWithText(tr("Abmelden")).performClick()
        // Card d26956c4: the sheet says first what will happen; afterwards the banner says it is done and offers nothing more.
        compose.onNodeWithText(tr("LiMail schickt eine Abmelde-E-Mail an {address}.", "address" to "abmelden@turnverein.beispiel.test")).assertExists()
        shot("21b-abmelden-frage")
        compose.onNodeWithText(tr("Von dieser Liste abmelden")).performClick()
        compose.waitForIdle()
        assertEquals("abmelden@turnverein.beispiel.test", fake.sent.single().to)
        assertEquals("Abmelden", fake.sent.single().subject)
        compose.onNodeWithText(tr("Von dieser Liste abgemeldet.")).assertExists()
        compose.onNodeWithText(tr("Diese E-Mail kommt von einer Mailingliste.")).assertDoesNotExist()
        assertTrue(model.isUnsubscribed(store.list(model.inboxes()).first { it.header.subject == "Neue Kurszeiten ab November" }))
        // Absender antippen → blockieren.
        compose.onNodeWithText("Turnverein 1890").performClick()
        compose.onNodeWithText(tr("Absender blockieren")).performClick()
        compose.onNodeWithText(tr("Dieser Absender ist blockiert.")).assertExists()
        assertEquals(listOf("turnverein.1890@beispiel.test"), model.blockedSenders())
        compose.onNodeWithText(tr("Freigeben")).performClick()
        assertTrue(model.blockedSenders().isEmpty())
        // Card 0912e71e: a recipient is its own tap target – its sheet is about that address, not the sender.
        val to = store.list(model.inboxes()).first { it.header.subject == "Neue Kurszeiten ab November" }.header.to.first()
        compose.onNodeWithText(to, substring = true).performClick()
        compose.onAllNodesWithText(to).assertCountEquals(2)   // in the header, and the sheet names whom it is about
        compose.onNodeWithText(tr("Zu VIP hinzufügen")).performClick()
        assertTrue(model.isVipAddress(to))
        assertTrue(!model.isVipAddress("turnverein.1890@beispiel.test"))
    }

    /** Bearbeiten in der Liste: select two, Markieren …→ Markieren; then one into the trash. */
    @Test
    fun selectMany() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Bearbeiten")).performClick()
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.onNodeWithText(trn("{n} ausgewählt", "{n} ausgewählt", 2)).assertExists()
        shot("22-auswaehlen")
        compose.onNodeWithText(tr("Markieren …")).performClick()
        compose.onNodeWithText(tr("Markieren")).performClick()
        compose.waitForIdle()
        val id = store.accounts().single().id
        val flagged = store.list(listOf(id to "INBOX")).filter { it.header.flagged }.map { it.header.uid }.toSet()
        assertEquals(setOf(98L, 99L, 100L), flagged)  // Lisa's mail was flagged before
        compose.onNodeWithText(tr("Bearbeiten")).performClick()
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.onNodeWithText(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(96L to "Papierkorb"), fake.moved)
    }

    /** Erinnern: a reminder that is due puts the mail on top with "Erinnerung"; Später senden: waits until its time. */
    @Test
    fun remindAndSendLater() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val planned = mutableListOf<Long>()
        val model = AppModel(store, fake, background = { it() }, main = { it() }, planReminder = { _, at -> planned += at }, planSend = { planned += it })
        val old = store.list(listOf(store.accounts().single().id to "INBOX")).first { it.header.uid == 95L }  // Paul, the oldest
        model.remind(old, System.currentTimeMillis() - 1000)  // already due
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Erinnerung")).assertExists()
        shot("24-erinnerung")
        assertEquals(95L, store.list(listOf(store.accounts().single().id to "INBOX")).first().header.uid)
        compose.onNodeWithText(tr("Postfächer")).performClick()
        // Später senden: tomorrow – queued with its time, not sent by a refresh now.
        model.compose()
        model.setDraft(model.draft.value!!.copy(to = "karl.beispiel@beispiel.test", subject = tr("Geburtstagsgrüße"), text = "Alles Gute!"))
        val tomorrow = System.currentTimeMillis() + 24 * hour
        model.sendLater(tomorrow)
        model.refresh()
        compose.waitForIdle()
        assertTrue(fake.sent.isEmpty())
        assertEquals(tomorrow, store.outbox().single().sendAt)
        assertTrue(tomorrow in planned)
        compose.onNodeWithText(tr("Später senden")).assertExists()
        shot("24-spaeter-senden")
    }

    /** Streichoptionen: left swipe set to "Archivieren" – a full swipe archives. */
    @Test
    fun swipeOptions() {
        val store = emptyStore().also(::demo)
        val fake = Fake(emptyMap())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        model.swipeLeft = AppModel.SwipeLeft.ARCHIVE
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Paul Beispiel")).performTouchInput { swipeLeft(startX = right - 5f, endX = left + 5f) }
        compose.waitForIdle()
        assertEquals(95L to "Archiv", fake.moved.single())
    }

    /** Suche mit Tokens: "Ungelesen" alone finds the unread mails; a person suggestion narrows to that sender. */
    @Test
    fun searchTokens() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithText(tr("Suchen")).performClick()
        compose.onNodeWithText(tr("Ungelesen")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).assertExists()
        compose.onNodeWithText(tr("Fotos vom Ausflug")).assertDoesNotExist()  // read
        compose.onNodeWithText(tr("Ungelesen")).performClick()  // off again
        compose.onNodeWithContentDescription(tr("Suchbegriff")).performTextInput("li")
        compose.waitForIdle()
        shot("26-suche-personen")
        compose.onNodeWithText("lisa.muster@beispiel.test").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Fotos vom Ausflug")).assertExists()
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).assertDoesNotExist()
    }

    /** Kontaktfotos on: every row starts with the person's picture – here colour initials (no contacts in the test). */
    @Test
    fun contactPhotosList() {
        val store = emptyStore().also(::demo)
        val model = AppModel(store, Fake(emptyMap()), background = { it() }, main = { it() })
        model.contactPhotos = true
        show(model, false)
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).assertExists()
        shot("27-kontaktfotos")
    }

    @Test
    fun addAccount() {
        val store = emptyStore()
        val fake = Fake(emptyMap())
        val dir = listOf(java.io.File("../../shared/hilfe"), java.io.File("../shared/hilfe")).first { it.exists() }
        io.github.veritasx1.limail.ui.HelpContent.load(java.io.File(dir, "hilfe.json").readText())
        val model = AppModel(store, fake, background = { it() }, main = { it() })
        assertTrue(model.setupOpen.value)
        show(model, false)
        // Rundgang (card 10a5a8ba): four pages on the very first start, then Add Account.
        shot("0-rundgang")
        repeat(3) { compose.onNodeWithText(tr("Weiter")).performClick() }
        compose.onAllNodesWithText(tr("Los geht's"))[1].performClick()  // [0] is the page title, [1] the button
        assertEquals("1", store.setting("rundgang_gesehen"))
        compose.onNodeWithText(tr("Anmelden")).assertIsNotEnabled()
        compose.onNodeWithContentDescription(tr("Name")).performTextInput("Erna Beispiel")
        compose.onNodeWithContentDescription(tr("E-Mail")).performTextInput("erna@gmail.com")
        compose.onNodeWithContentDescription(tr("Passwort")).performTextInput("abcd efgh ijkl mnop")
        compose.onNodeWithText(tr("Anmelden")).assertIsEnabled()
        shot("0-account$suffixLang")
        compose.onNodeWithText(tr("Anmelden")).performClick()
        compose.waitForIdle()
        assertEquals(Triple("Erna Beispiel", "erna@gmail.com", "abcd efgh ijkl mnop"), fake.added)
        assertEquals(false, model.setupOpen.value)
    }

    private val suffixLang = ""

    /** Nothing found for limail.test → servers by hand → "Identität des Servers …" → Fortfahren → added with the pin. */
    @Test
    fun manualServersAndUntrustedCertificate() {
        val certificate = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(TEST_CERT.byteInputStream())
            as java.security.cert.X509Certificate
        val calls = mutableListOf<Pair<io.github.veritasx1.limail.ui.ManualServers?, Map<String, String>>>()
        val backend = object : Backend {
            override fun sync(onInbox: () -> Unit): String? = null
            override fun body(mail: Stored, step: (String) -> Unit) = null
            override fun setSeen(mail: Stored, seen: Boolean) {}
            override fun addAccount(name: String, email: String, password: String, manual: io.github.veritasx1.limail.ui.ManualServers?,
                                    trusted: Map<String, String>): SetupResult {
                calls += manual to trusted
                return when {
                    manual == null -> SetupResult.NeedsServers
                    trusted.isEmpty() -> SetupResult.Untrusted(io.github.veritasx1.limail.mail.UntrustedServer("192.0.2.20", certificate))
                    else -> SetupResult.Added(1)
                }
            }
            override fun send(draft: io.github.veritasx1.limail.mail.Draft): String? = null
            override fun move(mail: Stored, target: String?): String? = null
            override fun setFlagged(mail: Stored, flagged: Boolean): String? = null
            override fun saveDraft(draft: io.github.veritasx1.limail.mail.Draft): String? = null
            override fun createMailbox(account: Long, name: String): String? = null
        }
        val model = AppModel(emptyStore().also { it.setSetting("rundgang_gesehen", "1") }, backend, background = { it() }, main = { it() })
        show(model, false)
        compose.onNodeWithContentDescription(tr("Name")).performTextInput("Erika Beispiel")
        compose.onNodeWithContentDescription(tr("E-Mail")).performTextInput("erika@limail.test")
        compose.onNodeWithContentDescription(tr("Passwort")).performTextInput("geheim")
        compose.onNodeWithText(tr("Anmelden")).performClick()
        assertTrue(model.setupManual.value)
        compose.onNodeWithText(tr("Anmelden")).assertIsNotEnabled()  // the servers are missing
        val hosts = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(tr("Hostname")))
        hosts[0].performTextInput("192.0.2.20:1993")
        hosts[1].performTextInput("192.0.2.20:1465")
        shot("0-account-manuell")
        compose.onNodeWithText(tr("Anmelden")).performClick()
        compose.onNodeWithText(tr("Identität des Servers kann nicht überprüft werden")).assertExists()
        compose.onNodeWithText(tr("Details")).performClick()
        compose.onNodeWithText(tr("Selbst ausgestellt")).assertExists()
        shot("0-account-zertifikat")
        compose.onNodeWithText(tr("Fortfahren")).performClick()
        compose.waitForIdle()
        assertEquals(false, model.setupOpen.value)
        val fingerprint = io.github.veritasx1.limail.mail.Trust.fingerprint(certificate)
        assertEquals(io.github.veritasx1.limail.ui.ManualServers("192.0.2.20:1993", "192.0.2.20:1465"), calls.last().first)
        assertEquals(mapOf("192.0.2.20" to fingerprint), calls.last().second)
    }

    companion object {
        /** The Pi test server's certificate (self-made, CN testmail.limail.test) – public, no secret. */
        val TEST_CERT = """
-----BEGIN CERTIFICATE-----
MIIBuTCCAWCgAwIBAgIUEsYPKlhHUG8OlKrn/ARcOfbTpRUwCgYIKoZIzj0EAwIw
HzEdMBsGA1UEAwwUdGVzdG1haWwubGltYWlsLnRlc3QwHhcNMjYxMDA1MTUzOTU3
WhcNMzYxMDAyMTUzOTU3WjAfMR0wGwYDVQQDDBR0ZXN0bWFpbC5saW1haWwudGVz
dDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABOojCEk6DVLLtJVoDFzcrVCVBfrr
8DEtaaJA2ektyrHJa4cMJnk7o3pUdYMNGM3ea2qOL4itugJJtHrKL+aDPvqjejB4
MB0GA1UdDgQWBBRO9OfjSEVKXw2QPbHA9cWuK2FzxjAfBgNVHSMEGDAWgBRO9Ofj
SEVKXw2QPbHA9cWuK2FzxjAPBgNVHRMBAf8EBTADAQH/MCUGA1UdEQQeMByCFHRl
c3RtYWlsLmxpbWFpbC50ZXN0hwTAqLIUMAoGCCqGSM49BAMCA0cAMEQCIBcbN6vB
/SXZS1aMLXvBKNMpN6P0deQtX2OMJg496xoiAiB+Es98lhs4lJytBCxx1ILdkY/l
++RvH1C3nNtDevisKw==
-----END CERTIFICATE-----
""".trim()
    }
}
