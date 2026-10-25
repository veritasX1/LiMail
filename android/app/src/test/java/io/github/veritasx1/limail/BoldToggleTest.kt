package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.ComposeSheet
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Card dba32d15 (Michelle 07.10.): „F“ tapped a second time must switch bold off – the next words are plain again.
 *  (Typed here like a keyboard commits text; Michelle's finding came from `adb input text`, key by key.) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class BoldToggleTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun secondTapEndsBold() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        model.compose()
        val draft = model.draft.value!!
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { ComposeSheet(model, draft) } }
        val text = compose.onNodeWithContentDescription(tr("Text der E-Mail"))
        text.performClick()
        text.performTextInput("Ja ")
        compose.onNodeWithContentDescription(tr("Formatieren")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(tr("Fett")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        text.performTextInput("gerne")
        compose.onNodeWithContentDescription(tr("Fett")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.onNodeWithContentDescription(tr("Fett")).assertIsNotSelected()   // the button no longer shows bold as on
        text.performTextInput(", bis dann.")
        compose.waitForIdle()
        val html = model.draft.value!!.html.orEmpty()
        assertTrue(html, Regex("<(b|strong)>gerne</(b|strong)>").containsMatchIn(html) || "font-weight: bold\">gerne<" in html.replace("; ", "; "))
        assertTrue(html, !Regex("<(b|strong)>[^<]*bis dann").containsMatchIn(html) && !Regex("bold[^>]*>[^<]*bis dann").containsMatchIn(html))
    }
}
