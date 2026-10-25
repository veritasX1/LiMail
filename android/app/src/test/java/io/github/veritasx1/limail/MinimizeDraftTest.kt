package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card 4feab07b: the compose sheet pulled down waits as a bar over the list, like the iPhone; a tap brings it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class MinimizeDraftTest {
    @get:Rule val compose = createComposeRule()

    private fun writing(): AppModel {
        val helper = ScreensShotTest()
        val model = AppModel(helper.demoStore(), helper.fake(), background = { it() }, main = { it() })
        // Written before the sheet opens: the editor starts from the draft.
        model.compose()
        model.setDraft(model.draft.value?.copy(to = "karl.beispiel@beispiel.test", subject = "Kuchen für Samstag"))
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        return model
    }

    // Pulled by the title row („Abbrechen“ sits in it).
    private fun pull(by: Float) = compose.onNodeWithText(tr("Abbrechen"))
        .performTouchInput { swipeDown(startY = centerY, endY = centerY + by) }

    @Test
    fun pullDownKeepsTheMailAsABar() {
        val model = writing()
        pull(900f)
        compose.waitForIdle()
        assertTrue(model.draftMinimized.value)
        assertEquals("karl.beispiel@beispiel.test", model.draft.value?.to)
        // Only the bar shows the subject now; a tap opens the sheet again.
        compose.onNodeWithText("Kuchen für Samstag").performClick()
        compose.waitForIdle()
        assertFalse(model.draftMinimized.value)
        assertEquals("Kuchen für Samstag", model.draft.value?.subject)
    }

    @Test
    fun aShortPullSpringsBack() {
        val model = writing()
        pull(100f)
        compose.waitForIdle()
        assertFalse(model.draftMinimized.value)
    }

    @Test
    fun aNewMailBringsTheWaitingOneBack() {
        val model = writing()
        pull(900f)
        compose.waitForIdle()
        compose.runOnIdle { model.compose() }
        assertFalse(model.draftMinimized.value)
        assertEquals("karl.beispiel@beispiel.test", model.draft.value?.to)   // nothing written is lost
    }

    @Test
    fun typedTextComesBackWithTheSheet() {
        val model = writing()
        compose.onNodeWithContentDescription(tr("Text der E-Mail")).performTextInput("Zuerst die Butter …")
        compose.waitForIdle()
        pull(900f)
        compose.waitForIdle()
        compose.onNodeWithText("Kuchen für Samstag").performClick()
        compose.waitForIdle()
        // The editor starts again from the kept draft – and must not write an empty text back.
        assertEquals("Zuerst die Butter …", model.draft.value?.text)
        compose.onNodeWithText("Zuerst die Butter …", substring = true).assertExists()
    }

    /** Michelle 08.10.: the bar lay over the status line („Gerade aktualisiert“) and cut off its upper half. Since iOS 18
     *  (09.10.) the status sits in the middle of the tool bar – the minimized mail stays clear above the bar. */
    @Test
    fun theBarLeavesTheStatusLineFree() {
        val model = writing()
        pull(900f)
        compose.waitForIdle()
        val bar = compose.onNodeWithText("Kuchen für Samstag").getBoundsInRoot()
        val button = compose.onAllNodesWithContentDescription(tr("Neue E-Mail")).onFirst().getBoundsInRoot()
        assertTrue("${bar.bottom} über ${button.top}", bar.bottom <= button.top - 8.dp)
        assertTrue(model.draftMinimized.value)
    }

    /** Michelle 08.10.: in the Postfächer „Einstellungen“ stayed half under the bar – every list leaves room for it. */
    @Test
    fun theLastRowScrollsAboveTheBar() {
        writing()
        pull(900f)
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).performTouchInput { repeat(6) { swipeUp() } }
        compose.waitForIdle()
        val bar = compose.onNodeWithText("Kuchen für Samstag").getBoundsInRoot()
        val last = compose.onNodeWithText(tr("Einstellungen")).getBoundsInRoot()
        assertTrue("${last.bottom} über ${bar.top}", last.bottom <= bar.top)
    }
}
