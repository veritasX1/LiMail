package io.github.veritasx1.limail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.ui.statusBarEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Card 5015c530 (Michelle 08.10.): the settings scrolled through the status bar. Content under the bar is covered by the
 *  page's colour; below the bar it fades back in (like iOS 18). Here a 24 dp „status bar“ over red content. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w200dp-h200dp-mdpi")
class StatusBarEdgeTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun contentDisappearsUnderTheStatusBar() {
        val page = Color(0xFFF2F2F7)
        compose.setContent {
            Box(Modifier.size(200.dp).background(page).statusBarEdge(page, top = 24.dp)) {
                Box(Modifier.fillMaxSize().background(Color.Red))   // content scrolled all the way up
            }
        }
        compose.waitForIdle()
        // Drawn straight into a bitmap (captureToImage waits for window focus, which Robolectric never gives).
        val view = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(image))
        assertEquals(page.toArgb(), image.getPixel(100, 5))     // in the status bar: the page, not the content
        assertEquals(page.toArgb(), image.getPixel(100, 23))
        assertNotEquals(page.toArgb(), image.getPixel(100, 30)) // the edge: half way back to the content
        assertNotEquals(Color.Red.toArgb(), image.getPixel(100, 30))
        assertEquals(Color.Red.toArgb(), image.getPixel(100, 60))  // below the edge: the content as it is
    }

    /** Michelle 08.10.: in dark mode clock and symbols were black on the black edge – they follow the page colour. */
    @Test
    fun symbolsFollowThePageColour() {
        val window = compose.activity.window
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        io.github.veritasx1.limail.ui.systemBarIcons(window, dark = true)
        org.junit.Assert.assertFalse(controller.isAppearanceLightStatusBars)   // light symbols on a dark page
        io.github.veritasx1.limail.ui.systemBarIcons(window, dark = false)
        org.junit.Assert.assertTrue(controller.isAppearanceLightStatusBars)    // dark symbols on a light page
        io.github.veritasx1.limail.ui.systemBarIcons(window, dark = true)      // and back, without a restart
        org.junit.Assert.assertFalse(controller.isAppearanceLightStatusBars)
    }

    /** The edge in dark mode: black page, the status bar zone black too (the symbols above it are light, see above). */
    @Test
    fun darkEdge() {
        val page = Color.Black
        compose.setContent {
            Box(Modifier.size(200.dp).background(page).statusBarEdge(page, top = 24.dp)) {
                Box(Modifier.fillMaxSize().background(Color.White))
            }
        }
        compose.waitForIdle()
        val view = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(image))
        assertEquals(page.toArgb(), image.getPixel(100, 5))
        assertEquals(Color.White.toArgb(), image.getPixel(100, 60))
    }
}
