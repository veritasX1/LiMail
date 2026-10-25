package io.github.veritasx1.limail

import org.junit.Assert.assertEquals
import org.junit.Test

/** Card 4d70046d: lines typed in the editor arrive as lines (Apple's <div>s), not as paragraphs with a gap each. */
class HtmlLinesTest {
    @Test
    fun paragraphsBecomeLines() {
        assertEquals("<div>Hallo Erika,</div><div><br></div><div><b>bis</b> morgen</div><ul><li>Milch</li></ul>",
            lines("<p>Hallo Erika,</p><p></p><p><b>bis</b> morgen</p><ul><li>Milch</li></ul>"))
        assertEquals("<div style=\"text-align: center\">Mitte</div><div><br></div>", lines("<p style=\"text-align: center\">Mitte</p><p><br></p>"))
    }
}
