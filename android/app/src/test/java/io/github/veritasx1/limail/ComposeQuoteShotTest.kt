package io.github.veritasx1.limail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.veritasx1.limail.mail.Body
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
import org.robolectric.annotation.GraphicsMode

/** Card 1ac0db38: a reply's quote in the compose sheet like the reading view – bars, blue, no „>“; sent with „> “. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ComposeQuoteShotTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun replyQuote() {
        val helper = ScreensShotTest()
        val store = helper.demoStore()
        val model = AppModel(store, helper.fake(), background = { it() }, main = { it() })
        val mail = store.list(store.accounts().flatMap { a -> store.mailboxes(a.id).map { a.id to it.name } }, limit = 1000).first()
        model.reply(mail, Body("Wer bringt was mit?\n\n> Ich mache Salat.\n\nBernd", null, emptyList()))
        val draft = model.draft.value!!
        compose.setContent { CompositionLocalProvider(LocalPalette provides Palette(false)) { ComposeSheet(model, draft) } }
        compose.waitForIdle()
        System.getProperty("limail.shots")?.let { captureScreenRoboImage("$it/61-verfassen-zitat.png") }
        assertTrue(model.draft.value!!.text, model.draft.value!!.text.contains("> Wer bringt was mit?"))
        // Michelle 07.10.: the mail went out as ONE line – every line break of the quote must survive.
        val lines = model.draft.value!!.text.lines()
        assertTrue(model.draft.value!!.text, "> Wer bringt was mit?" in lines && "> > Ich mache Salat." in lines)
    }

    /** Card 10679108: a formatted reply's HTML part carries the quote as <blockquote type="cite">, not as „&gt;“ text. */
    @Test
    fun formattedReplyQuoteIsBlockquote() {
        val rich = com.mohamedrejeb.richeditor.model.RichTextState()
        rich.setText("Samstag passt!\n> Hallo Erika,\n> > Wann passt es dir?\n> Gruß")
        val html = io.github.veritasx1.limail.ui.quotesToBlockquotes(rich.toHtml())
        assertTrue(html, "&gt;" !in html && Regex("<p[^>]*>\\s*>").find(html) == null)
        assertTrue(html, Regex("<blockquote type=\"cite\">").findAll(html).count() == 2)
        val inner = html.indexOf("<blockquote", html.indexOf("<blockquote") + 1)
        assertTrue(html, html.indexOf("Hallo Erika,") in 0 until inner && html.indexOf("Wann passt es dir?") > inner)
        assertTrue(html, html.indexOf("Samstag passt!") < html.indexOf("<blockquote"))
    }

    /** Card d5312637: the editor's quote look (hidden 1 px spans, fixed blue, indent) stays out of the sent HTML. */
    @Test
    fun formattedReplyQuoteHasNoEditorLook() {
        val rich = com.mohamedrejeb.richeditor.model.RichTextState()
        rich.setText("Samstag passt!\n> Hallo Erika,\n> > Wann passt es dir?")
        val text = rich.annotatedString.text
        val paragraphs = rich.annotatedString.paragraphStyles.map { it.start to it.end }
        io.github.veritasx1.limail.ui.styleQuotes(rich, text, paragraphs, androidx.compose.ui.graphics.Color(0xFF0A84FF),
            androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp))
        rich.toggleSpanStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
        val html = io.github.veritasx1.limail.ui.quotesToBlockquotes(rich.toHtml())
        assertTrue(html, Regex("<blockquote type=\"cite\">").findAll(html).count() == 2)
        assertTrue(html, "1.0px" !in html && "rgba(0,0,0,0.0)" !in html && "text-indent" !in html && "10,132,255" !in html)
        assertTrue(html, "Hallo Erika," in html && "Wann passt es dir?" in html)
    }

    /** Card c422ee85: commas and full stops stay plain characters, no HTML5 entities („&comma;“, „&period;“). */
    @Test
    fun formattedMailHasNoExtendedEntities() {
        val rich = com.mohamedrejeb.richeditor.model.RichTextState()
        rich.setText("Hallo Bernd, das ist fett und normal.")
        rich.toggleSpanStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
        val html = io.github.veritasx1.limail.ui.quotesToBlockquotes(rich.toHtml())
        assertTrue(html, "&comma;" !in html && "&period;" !in html && "Hallo Bernd, das ist fett und normal." in html)
    }
}
