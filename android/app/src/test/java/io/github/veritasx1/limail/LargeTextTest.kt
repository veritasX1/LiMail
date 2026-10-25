package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.veritasx1.limail.i18n.tr
import io.github.veritasx1.limail.ui.AppModel
import io.github.veritasx1.limail.ui.LiMailUi
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 410e7759: the main screens with the system font at 200 % – nothing may be cut off or overlap. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi", fontScale = 2.0f)
class LargeTextTest {
    @get:Rule val compose = createComposeRule()
    private val out = System.getProperty("limail.shots")
    private fun shot(name: String) { compose.waitForIdle(); if (out != null) compose.onRoot().captureRoboImage("$out/$name.png") }

    @Test
    fun screensAt200Percent() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { LiMailUi(model) } }
        shot("30-gross-postfaecher")
        compose.onNodeWithText(tr("Eingang")).performClick()
        shot("30-gross-eingang")
        compose.onNodeWithText(tr("Grillfest am Samstag")).performClick()
        shot("30-gross-nachricht")
    }
}
