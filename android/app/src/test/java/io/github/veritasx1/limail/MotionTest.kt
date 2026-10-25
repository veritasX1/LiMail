package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card f97a1bd3 (Olaf 24.10.: „jeder wechsel … muss eine animation haben“) and card 59d926f2 (the sent sound). Invented mails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MotionTest {
    @get:org.junit.Rule
    val compose = createComposeRule()

    /** Weiter and Zurück move: frames in between with both pages, the new one coming from the right, no single-frame cut. */
    @Test
    fun pagesSlide() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val account = store.accounts().single().id
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.waitForIdle()
        val under = tr("Newsletter-Werkstatt")   // only on the Postfächer page
        compose.mainClock.autoAdvance = false
        // Where the title of the list stands, frame by frame (60 Hz), until it rests.
        fun track(frames: Int) = (1..frames).map {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(androidx.compose.ui.test.hasText("Testliste")).fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.left
        }
        compose.runOnIdle { model.open(Screen.Messages("Testliste", listOf(account to "INBOX"))) }
        val push = track(40)
        println("Weiter: $push")
        val first = push.indexOfFirst { it != null }
        assertTrue("the page comes in at most 2 frames after the tap: $push", first in 0..2)
        val moving = push.drop(first).filterNotNull()
        val rest = moving.last()
        // a slide, not a cut: from the right edge, every frame further left, at least 8 frames in between
        assertTrue("from the right: $push", moving.first() > rest + 200f)
        assertTrue("always further left: $push", moving.zipWithNext().all { (a, b) -> b <= a + 0.01f })
        assertTrue("frames in between: $push", moving.count { it > rest + 1f } >= 8)
        compose.onNodeWithText(under).assertDoesNotExist()   // at rest only the top page is composed

        compose.runOnIdle { model.back() }
        val pop = track(40)
        println("Zurück: $pop")
        val leaving = pop.takeWhile { it != null }.filterNotNull()
        assertTrue("back slides out to the right: $pop", leaving.size >= 8 && leaving.zipWithNext().all { (a, b) -> b >= a - 0.01f })
        compose.onNodeWithText(under).assertExists()
        compose.onNodeWithText("Testliste").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }

    /** A menu grows out of the button that opened it (iOS 27): small at first by the „…“ in the top right, then full size
     *  just below it, right-aligned; a tap beside it closes it again. */
    @Test
    fun menuGrowsFromButton() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val account = store.accounts().single().id
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.runOnIdle { model.open(Screen.Messages(tr("Eingang"), listOf(account to "INBOX"))) }
        compose.waitForIdle()
        val button = compose.onNodeWithContentDescription(tr("Mehr")).fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(tr("Mehr")).performClick()
        fun item() = compose.onAllNodes(androidx.compose.ui.test.hasText(tr("Listenansicht"))).fetchSemanticsNodes().singleOrNull()
        val sizes = (1..40).map { compose.mainClock.advanceTimeByFrame(); item()?.let { it.boundsInRoot.width } }
        println("Menü: $sizes")
        val atRest = item()!!.boundsInRoot
        val first = sizes.first { it != null }!!
        assertTrue("it starts small: $sizes", first < atRest.width * 0.6f)
        assertTrue("below the button: $atRest / $button", atRest.top >= button.bottom - 1f)
        assertTrue("right-aligned under it: $atRest / $button", atRest.right >= button.left && atRest.right <= button.right + 40f)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Eingang"), useUnmergedTree = true).performClick()   // beside the menu
        compose.waitForIdle()
        compose.onNodeWithText(tr("Listenansicht")).assertDoesNotExist()
    }

    /** The sound only once a mail has really left – not while „Senden widerrufen“ waits, not when it is taken back. */
    @Test
    fun soundOnlyWhenSent() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        var sounds = 0
        val later = mutableListOf<() -> Unit>()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() }, after = { _, run -> later += run },
            sentSound = { sounds++ })
        fun write() {
            model.compose()
            model.setDraft(model.draft.value!!.copy(to = "karl.beispiel@beispiel.test", subject = "Hallo", text = "Test"))
        }
        write()
        model.send()
        assertEquals(0, sounds)   // waiting out the seconds
        model.undoSend()
        later.removeAt(0)()
        assertEquals(0, sounds)   // taken back: nothing left
        model.discardDraft()
        write()
        model.send()
        later.removeAt(0)()
        assertEquals(1, sounds)
        model.sendSoundOn = false
        write()
        model.send()
        later.removeAt(0)()
        assertEquals(1, sounds)
    }
}
