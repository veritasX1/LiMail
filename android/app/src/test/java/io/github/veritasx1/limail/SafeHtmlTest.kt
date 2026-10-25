package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.SafeHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cards 3360de7f and fcca25da: nothing runs, nothing phones home – with an invented newsletter. */
class SafeHtmlTest {
    private val newsletter = """
        <html><head><script>alert(1)</script><link rel="stylesheet" href="https://shop.beispiel.test/a.css">
        <style>@import url(https://shop.beispiel.test/b.css); .kopf { background: url('https://shop.beispiel.test/kopf.png') }</style></head>
        <body onload="steal()">
          <h1>Herbstangebote</h1>
          <img src="https://shop.beispiel.test/tulpen.jpg" alt="Tulpen" srcset="https://shop.beispiel.test/tulpen2x.jpg 2x">
          <img src="https://shop.beispiel.test/o.gif?id=42" width="1" height="1">
          <img src="https://click.list-manage.com/open?u=1">
          <img src="https://shop.beispiel.test/unsichtbar.png" style="display: none">
          <img src="https://shop.beispiel.test/halb.png" style="opacity:0.5">
          <img src="data:image/png;base64,iVBORw0KGgo=" alt="eingebettet">
          <div style="background-image: url(https://shop.beispiel.test/muster.png)">Text</div>
          <a href="https://shop.beispiel.test/tulpen?farbe=rot&amp;utm_source=newsletter&amp;utm_medium=mail&amp;fbclid=abc#preis">Tulpen</a>
          <a href="javascript:steal()">Gewinn</a>
          <a href="mailto:erna@beispiel.test?subject=Hallo">Antwort</a>
          <iframe src="https://boese.beispiel.test"></iframe>
          <form action="https://boese.beispiel.test"><input name="passwort"></form>
        </body></html>
    """.trimIndent()

    @Test
    fun blocksScriptsTrackersAndRemoteContent() {
        val p = SafeHtml.prepare(newsletter, loadRemote = false, dark = false)
        val html = p.html
        for (gone in listOf("<script", "alert(1)", "onload", "steal()", "<iframe", "<form", "<input", "a.css", "b.css", "@import"))
            assertFalse("$gone should be gone", html.contains(gone))
        // Three trackers (1×1, known host, hidden), never to be loaded.
        assertEquals(3, p.trackers)
        assertFalse(html.contains("o.gif") || html.contains("list-manage") || html.contains("unsichtbar"))
        // Remote: two images (tulpen, halb), the div background, the <style> background – held back, not loaded.
        assertEquals(4, p.blocked)
        assertFalse(Regex("\\ssrc=\"https?://").containsMatchIn(html))
        assertFalse(html.contains("muster.png") || html.contains("kopf.png") || html.contains("srcset"))
        assertTrue(html.contains("data:image/png"))  // embedded pictures need no network
        // Links: tracking parameters gone, the rest kept; mailto untouched.
        assertTrue(html.contains("href=\"https://shop.beispiel.test/tulpen?farbe=rot#preis\""))
        assertTrue(html.contains("mailto:erna@beispiel.test?subject=Hallo"))
        assertEquals(1, p.cleanedLinks)
        assertTrue(html.contains("Content-Security-Policy") && html.contains("img-src data: cid:;"))
    }

    @Test
    fun loadRemoteKeepsImagesButNeverTrackers() {
        val p = SafeHtml.prepare(newsletter, loadRemote = true, dark = false)
        assertEquals(0, p.blocked)
        assertEquals(3, p.trackers)
        assertTrue(p.html.contains("src=\"https://shop.beispiel.test/tulpen.jpg\""))
        assertFalse(p.html.contains("o.gif") || p.html.contains("<script"))
    }

    @Test
    fun darkModeLeavesDesignedMailsAlone() {
        val plain = SafeHtml.prepare("<p>Hallo Erna, bis Samstag!</p>", loadRemote = false, dark = true)
        assertFalse(plain.ownColors)
        assertTrue(plain.html.contains("body{color:#fff;background:#000}"))
        val designed = SafeHtml.prepare("<table bgcolor=\"#ffeecc\"><tr><td>Angebot</td></tr></table>", loadRemote = false, dark = true)
        assertTrue(designed.ownColors)
        assertTrue(designed.html.contains("body{background:#fff;color:#000}"))
    }

    @Test
    fun cleanLink() {
        assertEquals("https://beispiel.test/a", SafeHtml.cleanLink("https://beispiel.test/a?utm_source=x&gclid=1"))
        assertEquals("https://beispiel.test/a?seite=2", SafeHtml.cleanLink("https://beispiel.test/a?utm_campaign=h&seite=2"))
        assertEquals("https://beispiel.test/a?seite=2#oben", SafeHtml.cleanLink("https://beispiel.test/a?seite=2&mc_eid=9#oben"))
        assertEquals("tel:+49123", SafeHtml.cleanLink("tel:+49123"))
    }

    /** Olaf 07.10.: after „Laden“, http pictures are asked for over https – never plain text; CSP allows https only. */
    @Test
    fun httpImagesGoOverHttps() {
        val html = "<p>Hallo</p><img src=\"http://bilder.beispiel.test/a.png\" width=\"200\" height=\"100\">" +
            "<table background=\"http://bilder.beispiel.test/hg.png\"><tr><td style=\"background:url('http://bilder.beispiel.test/x.png')\">x</td></tr></table>" +
            "<img src=\"https://sicher.beispiel.test/b.png\" width=\"200\" height=\"100\">"
        val p = SafeHtml.prepare(html, loadRemote = true, dark = false)
        assertTrue(p.html, !p.html.contains("http://"))
        assertEquals(setOf("https://bilder.beispiel.test/a.png", "https://bilder.beispiel.test/hg.png", "https://bilder.beispiel.test/x.png"), p.upgraded)
        assertTrue(p.html.contains("https://sicher.beispiel.test/b.png"))
        assertTrue(Regex("img-src data: cid: https:;").containsMatchIn(p.html))
        // Failed over https: shown again without it – no broken-picture sign, still counted for the note.
        val again = SafeHtml.prepare("<img src=\"http://alt.beispiel.test/a.png\">", loadRemote = true, dark = false,
            failed = setOf("https://alt.beispiel.test/a.png"))
        assertTrue(!again.html.contains("src=\"https://alt.beispiel.test/a.png\""))
        assertEquals(setOf("https://alt.beispiel.test/a.png"), again.upgraded)
        // The style sheet survives „Laden“ – with it the rule that hides a picture without src (it was destroyed).
        assertTrue(again.html.contains("img:not([src]){display:none}"))
        val styled = SafeHtml.prepare("<style>p{background:url(http://x.beispiel.test/b.png)}</style><p>x</p>", loadRemote = true, dark = false)
        assertTrue(styled.html.contains("url(https://x.beispiel.test/b.png)") && styled.html.contains("img:not([src]){display:none}"))
    }
}
