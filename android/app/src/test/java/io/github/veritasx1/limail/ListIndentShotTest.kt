package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.ComposeSheet
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 064892c6 (Michelle 08.10.): bullets and numbers in the compose sheet – one marker edge and one text edge. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ListIndentShotTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun bulletsAndNumbers() {
        val helper = ScreensShotTest()
        val model = AppModel(helper.demoStore(), helper.fake(), background = { it() }, main = { it() })
        model.compose()
        model.setDraft(model.draft.value!!.copy(text = "", html = "<p>Für Samstag:</p><ul><li>Kuchen</li><li>Kaffee und Tee für alle Gäste, die am Nachmittag vorbeikommen und bis zum Abend bleiben</li></ul>" +
            "<p>Ablauf:</p><ol><li>Aufbauen</li><li>Aufräumen, danach den Garten wieder in Ordnung bringen und die Stühle zurückstellen</li></ol>"))
        val draft = model.draft.value!!
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { ComposeSheet(model, draft) } }
        compose.waitForIdle()
        System.getProperty("limail.shots")?.let { captureScreenRoboImage("$it/62-verfassen-listen.png") }
        // The plain part keeps „• “ like Ubuntu – the wider gap is only how the editor shows it.
        val text = model.draft.value!!.text
        org.junit.Assert.assertTrue(text, "\n• Kuchen" in text && "•  " !in text && "\n1. Aufbauen" in text)
        // Text edge: „Kuchen“ and „Aufbauen“ start at the same place (within 2 px).
        val layoutBullet = compose.onNodeWithContentDescription(io.github.veritasx1.limail.i18n.tr("Text der E-Mail"))
            .fetchSemanticsNode().let { node -> val r = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(r); r.single() }
        val shown = layoutBullet.layoutInput.text.text
        fun x(word: String) = layoutBullet.getHorizontalPosition(shown.indexOf(word), true)
        org.junit.Assert.assertEquals(x("Aufbauen"), x("Kuchen"), 2f)
    }
}
