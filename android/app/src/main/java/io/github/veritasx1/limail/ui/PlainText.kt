package io.github.veritasx1.limail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp

/** A plain-text mail in blocks: (quote depth, text). „> > x“ is depth 2; the markers go, the bars show it (card 1ac0db38). */
fun quoteBlocks(text: String): List<Pair<Int, String>> {
    val out = mutableListOf<Pair<Int, StringBuilder>>()
    for (line in text.trimEnd().lines()) {
        val marker = Regex("^((?:>\\s?)+)").find(line)?.value.orEmpty()
        val depth = marker.count { it == '>' }
        val rest = line.substring(marker.length)
        if (out.isNotEmpty() && out.last().first == depth) out.last().second.append('\n').append(rest)
        else out += depth to StringBuilder(rest)
    }
    return out.map { (d, b) -> d to b.toString().trim('\n') }.filter { it.second.isNotBlank() || it.first == 0 }
}

private val WEB = Regex("""(?:https?://|www\.|mailto:)[^\s<>"']+[^\s<>"'.,;:!?)\]]""")

/** Addresses and web links tappable, as in Apple Mail's plain text. */
fun linkedText(text: String, link: Color, onLink: (String) -> Unit) = buildAnnotatedString {
    var at = 0
    for (m in WEB.findAll(text)) {
        append(text.substring(at, m.range.first))
        val url = m.value.let { if (it.startsWith("www.")) "https://$it" else it }
        // Through LiMail's own handling (tracking parts removed, asked first) – never straight to the browser.
        withLink(LinkAnnotation.Clickable(url, TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline))) { onLink(url) }) {
            append(m.value)
        }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/**
 * Plain-text mails like Apple Mail (card 1ac0db38): selectable, links tappable, quotes blue with a bar per level – they
 * were one grey block before, not even selectable. Links still go through the app's own handling (asked first).
 */
@Composable
fun PlainText(text: String, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = palette()
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) { QuotedBlocks(text, onLink) }
    }
}

/** The text with quotes blue and a bar per level – in the mail and in the conversation's cards alike (card e12171df:
 *  there they stood as „>“ lines, Michelle 08.10.). */
@Composable
fun QuotedBlocks(text: String, onLink: (String) -> Unit, size: Float = 17f) {
    val colors = palette()
    quoteBlocks(text).forEachIndexed { i, (depth, block) ->
        if (i > 0) Spacer(Modifier.height(8.dp))
        if (depth == 0) BasicText(linkedText(block, colors.blue, onLink), style = style(size, 400, colors.label))
        else Row(Modifier.height(IntrinsicSize.Min)) {
            repeat(depth.coerceAtMost(4)) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(colors.blue))
                Spacer(Modifier.width(10.dp))
            }
            BasicText(linkedText(block, colors.blue, onLink), style = style(size, 400, colors.blue))
        }
    }
}
