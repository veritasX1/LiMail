package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.SetupSheet
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Michelle 13.11. (Olaf's tablet): away to another app and back – Android had ended LiMail, „E-Mail-Account hinzufügen“ came
 *  back empty. Name and address survive that now; the password is kept only in memory, as on the iPhone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class SetupRestoreTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun nameAndAddressSurviveAndroidEndingTheApp() {
        val h = ScreensShotTest()
        val model = AppModel(h.demoStore(), h.fake(), background = { it() }, main = { it() })
        val restore = StateRestorationTester(compose)
        restore.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { SetupSheet(model) } }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("Erna Test")
        fields[1].performTextInput("erna@beispiel.test")
        fields[2].performTextInput("geheim123")
        restore.emulateSavedInstanceStateRestore()
        assertTrue(compose.onAllNodesWithText("Erna Test").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("erna@beispiel.test").fetchSemanticsNodes().isNotEmpty())
        compose.onAllNodes(hasSetTextAction())[2].assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}
