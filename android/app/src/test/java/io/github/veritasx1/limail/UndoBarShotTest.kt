package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.veritasx1.limail.data.Stored
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.Backend
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 2b1e434b: after deleting, „In den Papierkorb gelegt · Widerrufen“ over the bottom bar; tapping it brings the mail back.
 *  Opening another mail lets the chance pass – the bar never lies over a sheet. Invented mails only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class UndoBarShotTest {
    @get:Rule val compose = createComposeRule()
    private val out = System.getProperty("limail.shots")
    private fun shot(name: String) { if (out != null) compose.onRoot().captureRoboImage("$out/$name.png") }

    @Test
    fun undoBarAfterTrash() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val undone = mutableListOf<List<Pair<Long, String>>>()
        var failing: String? = null
        val backend = object : Backend by helper.fake() {
            override fun undoMove(moves: List<Pair<Stored, String>>): String? { undone += moves.map { it.first.header.uid to it.second }; return failing }
        }
        val later = mutableListOf<() -> Unit>()   // the bar's few seconds: run only when the test says so
        val model = AppModel(store, backend, background = { it() }, main = { it() }, after = { _, run -> later += run })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        compose.onNodeWithText(tr("Eingang")).performClick()
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("In den Papierkorb gelegt")).assertExists()
        shot("40-widerrufen")
        compose.onNodeWithText(tr("Widerrufen")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(listOf(99L to "Papierkorb")), undone)
        compose.onNodeWithText(tr("Widerrufen")).assertDoesNotExist()

        // Moved again, then another mail opened: the bar is gone, „Widerrufen“ is no longer offered.
        compose.onNodeWithText(tr("Fotos vom Ausflug")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Widerrufen")).assertExists()
        compose.onNodeWithText(tr("Neue Kurszeiten ab November")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Widerrufen")).assertDoesNotExist()
        assertEquals(emptyList<Pair<Any, Any>>(), model.undoMoves.value)

        // Michelle 08.10.: when it does not work, the reason shows in the same capsule – not as red text under the list.
        failing = tr("„{subject}“ lässt sich nicht widerrufen – die E-Mail ist nicht mehr dort.", "subject" to "Grillfest")
        compose.runOnIdle { model.back() }
        compose.onNodeWithText(tr("Ihre Bestellung ist unterwegs")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Widerrufen")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(failing!!).assertExists()
        compose.onNodeWithText(tr("Widerrufen")).assertDoesNotExist()
        assertEquals(null, model.problem.value)
        shot("40-widerrufen-fehler")
        failing = null
        compose.onNodeWithText(tr("„{subject}“ lässt sich nicht widerrufen – die E-Mail ist nicht mehr dort.", "subject" to "Grillfest")).performClick()
        compose.waitForIdle()

        // After the few seconds the bar goes by itself.
        compose.onNodeWithText(tr("Erinnerung: Rückgabe in 3 Tagen")).performClick()
        compose.onNodeWithContentDescription(tr("Papierkorb")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Widerrufen")).assertExists()
        later.toList().forEach { it() }
        compose.waitForIdle()
        compose.onNodeWithText(tr("Widerrufen")).assertDoesNotExist()
    }
}
