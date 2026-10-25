package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.mail.Header
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card e12171df: Apple's conversation settings – „Gelesene E-Mails reduzieren“ (on) and „Neueste E-Mail oben“ (off on the
 *  iPhone). Invented mails only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ConversationSettingsTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val hour = 3_600_000L
    private val to = tr("An: {names}", "names" to "erna@beispiel.test")

    private fun conversation(): AppModel {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val id = store.accounts().single().id
        val root = "<wandern@beispiel.test>"
        fun h(uid: Long, subject: String, hours: Int, seen: Boolean) = Header(uid, if (uid == 300L) root else "<$uid@beispiel.test>",
            "Karl Beispiel", "karl.beispiel@beispiel.test", listOf("erna@beispiel.test"), subject, now - hours * hour, seen, false, false, 900, thread = root)
        store.putHeaders(id, "INBOX", listOf(h(300, "Wanderung", 5, true), h(301, "Re: Wanderung", 3, true), h(302, "Re: Wanderung", 1, false)))
        store.setPreview(id, "INBOX", 300, "Erste Frage zur Wanderung")
        store.setPreview(id, "INBOX", 301, "Zweite Nachricht, schon gelesen")
        store.setPreview(id, "INBOX", 302, "Neueste Antwort, noch ungelesen\n\n> Zitierte Frage von vorhin")
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        this.store = store
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText("Re: Wanderung").performClick()
        compose.waitForIdle()
        return model
    }

    private lateinit var store: io.github.veritasx1.limail.data.MailStore

    private fun top(text: String) = compose.onNodeWithText(text).getBoundsInRoot().top
    private fun open() = compose.onAllNodesWithText(to).fetchSemanticsNodes().size

    @Test
    fun readMailsFoldedOldestOnTop() {
        conversation()
        // Like the iPhone from the start: the oldest on top, only the newest (unread) one open.
        assertTrue(top("Erste Frage zur Wanderung") < top("Neueste Antwort, noch ungelesen"))
        assertEquals(1, open())
        // A folded one opens with a tap, in place.
        compose.onNodeWithText("Erste Frage zur Wanderung").performClick()
        compose.waitForIdle()
        assertEquals(2, open())
    }

    /** Michelle 08.10.: shown open, the unread mail counts as read (like the iPhone) – and quotes have their bar, not „>“. */
    @Test
    fun openMeansReadAndQuotesHaveBars() {
        conversation()
        val newest = store.list(listOf(store.accounts().single().id to "INBOX"), limit = 50).first { it.header.uid == 302L }
        assertTrue(newest.header.seen)
        compose.onNodeWithText("Zitierte Frage von vorhin").assertExists()
        assertEquals(0, compose.onAllNodesWithText("> ", substring = true).fetchSemanticsNodes().size)
        // Read now, it stays open – the newest one anyway.
        assertEquals(1, open())
    }

    @Test
    fun bothSettingsSwitchedTheOtherWay() {
        val model = conversation()
        compose.runOnIdle { model.collapseRead = false; model.newestOnTop = true }
        compose.waitForIdle()
        assertEquals(3, open())
        assertTrue(top("Neueste Antwort, noch ungelesen") < top("Erste Frage zur Wanderung"))
    }
}
