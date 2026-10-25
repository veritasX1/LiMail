package io.github.veritasx1.limail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.veritasx1.limail.ui.LocalPalette
import io.github.veritasx1.limail.ui.Palette
import io.github.veritasx1.limail.ui.QuickLookScreen
import io.github.veritasx1.limail.ui.lookKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Card 48c46926: attachments shown inside LiMail – picture, text, and a file without preview. Own test files only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class QuickLookShotTest {
    @get:Rule val compose = createComposeRule()
    private val out = System.getProperty("limail.shots")
    private fun shot(name: String) { compose.waitForIdle(); if (out != null) captureScreenRoboImage("$out/$name.png") }

    private fun testPicture(dir: File): File {
        val bitmap = Bitmap.createBitmap(800, 500, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(android.graphics.Color.rgb(0, 122, 255))
            drawCircle(400f, 250f, 160f, Paint().apply { color = android.graphics.Color.WHITE })
            drawText("Testbild", 330f, 470f, Paint().apply { color = android.graphics.Color.WHITE; textSize = 48f })
        }
        return File(dir, "Testbild.png").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test
    fun kindsAndPictures() {
        val dir = kotlin.io.path.createTempDirectory("quicklook").toFile()
        val picture = testPicture(dir)
        val text = File(dir, "Einkaufsliste.txt").apply { writeText("Einkaufsliste (erfunden)\n- Brot\n- Äpfel\n- Käse\n") }
        val other = File(dir, "fotos.zip").apply { writeBytes(ByteArray(900)) }
        assertEquals("image", lookKind(picture, "image/png"))
        assertEquals("pdf", lookKind(File(dir, "plan.pdf"), "application/octet-stream"))
        assertEquals("text", lookKind(text, "text/plain"))
        assertEquals("other", lookKind(other, "application/zip"))
        assertEquals("docx", lookKind(File(dir, "Einladung.docx"), "application/octet-stream"))
        var current by androidx.compose.runtime.mutableStateOf(Triple(picture, "image/png", "Testbild.png"))
        var shared = 0
        compose.setContent {
            CompositionLocalProvider(LocalPalette provides Palette(false)) {
                QuickLookScreen(current.first, current.second, current.third, onShare = { shared++ }, onOpenOther = {}, onClose = {})
            }
        }
        compose.onNodeWithText("Testbild.png").assertExists()
        shot("50-vorschau-bild")
        compose.onNodeWithContentDescription("Teilen").performClick()
        compose.onNodeWithText("Teilen …").performClick()
        assertEquals(1, shared)
        current = Triple(text, "text/plain", "Einkaufsliste.txt")
        compose.onNodeWithText("Einkaufsliste (erfunden)", substring = true).assertExists()
        shot("51-vorschau-text")
        current = Triple(other, "application/zip", "fotos.zip")
        compose.onNodeWithText("Mit anderer App öffnen …").assertExists()
        shot("52-vorschau-andere")
        assertTrue(dir.deleteRecursively())
    }
}
