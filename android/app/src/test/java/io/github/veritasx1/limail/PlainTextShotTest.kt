package io.github.veritasx1.limail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.PlainText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 1ac0db38: how a plain-text reply with quotes looks (picture with -Pshots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class PlainTextShotTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun quotes() {
        val text = "Ja, ich komme gern!\n\nAm 05.10.2026 um 17:40 schrieb Bernd Beispiel <bernd@limail.test>:\n" +
            "> Wer bringt was mit? Die Liste steht unter www.beispiel.de\n> > Ich mache Salat.\n> > Erna\n> Bis Samstag,\n> Bernd\n\nAnna"
        compose.setContent {
            CompositionLocalProvider(LocalPalette provides Palette(false)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White)) { PlainText(text, onLink = {}) }
            }
        }
        compose.waitForIdle()
        System.getProperty("limail.shots")?.let { captureScreenRoboImage("$it/60-klartext-zitate.png") }
    }
}
