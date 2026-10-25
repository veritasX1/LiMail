package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import io.github.veritasx1.limail.ui.ListRow
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.Section
import io.github.veritasx1.limail.ui.SwitchRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Einheitlichkeit wie Apple (LI-GESTALTUNG.md): section headings like the iOS settings (card 730101d2) and the switch's
 *  green in dark mode (card d00c3df2). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h400dp-mdpi")
class UniformLookTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun sectionHeadingSmallInCapitals() {
        compose.setContent {
            CompositionLocalProvider(LocalPalette provides Palette(false)) { Section("Erste Schritte") { ListRow("Account hinzufügen") } }
        }
        compose.onNodeWithText("ERSTE SCHRITTE").assertExists()                    // Michelle 08.10.: was big and bold
        compose.onNodeWithContentDescription("Erste Schritte").assertExists()      // TalkBack reads the word, not letters
    }

    @Test
    fun switchGreenInDarkMode() {
        compose.setContent {
            CompositionLocalProvider(LocalPalette provides Palette(true)) { SwitchRow("Push", on = true) {} }
        }
        compose.waitForIdle()
        val view = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(image))
        // The track: Apple's dark green #30D158, not the light #34C759.
        val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
        assertEquals(0, pixels.count { it == Color(0xFF34C759).toArgb() })
        org.junit.Assert.assertTrue(pixels.count { it == Color(0xFF30D158).toArgb() } > 100)
    }
}
