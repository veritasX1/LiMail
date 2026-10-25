package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.veritasx1.limail.ui.LicensesScreen
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 91b79ccc: Einstellungen › Lizenzen – the list, and SQLCipher's licence text in full (as its licence asks). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class LicensesShotTest {
    @get:Rule val compose = createComposeRule()
    private fun shot(name: String) { compose.waitForIdle(); System.getProperty("limail.shots")?.let { captureScreenRoboImage("$it/$name.png") } }

    @Test
    fun licenses() {
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LicensesScreen {} } }
        compose.onNodeWithText("LiMail – GPL-3.0").assertExists()
        shot("70-lizenzen")
        compose.onNodeWithText("SQLCipher for Android").performScrollTo().performClick()
        compose.onNodeWithText("ZETETIC LLC", substring = true).assertExists()
        shot("71-lizenz-sqlcipher")
    }
}
