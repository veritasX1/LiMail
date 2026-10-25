package io.github.veritasx1.limail

import androidx.compose.ui.text.TextRange
import com.mohamedrejeb.richeditor.model.RichTextState
import io.github.veritasx1.limail.ui.quoteLevel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card 1ac0db38: Zitatebene up and down on the chosen lines – back to how it was. */
@RunWith(RobolectricTestRunner::class)
class QuoteLevelTest {
    /** The paragraphs as the mail will have them (the editor joins them with a space internally). */
    private fun lines(rich: RichTextState) = rich.annotatedString.paragraphStyles.map { rich.annotatedString.text.substring(it.start, it.end).trimEnd() }

    @Test
    fun upAndDown() {
        val rich = RichTextState().apply { setText("Erste Zeile\nZweite Zeile\nDritte") }
        rich.selection = TextRange(3, 15)   // touches the first two lines
        quoteLevel(rich, 1)
        assertEquals(listOf("> Erste Zeile", "> Zweite Zeile", "Dritte"), lines(rich))
        rich.selection = TextRange(0, 0)
        quoteLevel(rich, 1)
        assertEquals(listOf(">> Erste Zeile", "> Zweite Zeile", "Dritte"), lines(rich))
        quoteLevel(rich, -1); quoteLevel(rich, -1)
        assertEquals(listOf("Erste Zeile", "> Zweite Zeile", "Dritte"), lines(rich))
    }
}
