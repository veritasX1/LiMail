package io.github.veritasx1.limail.ui

import li.material.spec
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr

/** The big title at the top of a list (iOS "large title"), 34 pt bold. */
@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier) {
    BasicText(text, style = style(34f, 700, palette().label), maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).semantics { heading() })
}

/** The navigation bar of a pushed screen: back with the previous title, optional trailing text button. [title]: a long
 *  title small in the bar, like iOS 27 does instead of a large one (Michelle 25.10.) – two lines rather than cut off. */
@Composable
fun NavBar(back: String?, onBack: () -> Unit, trailing: String? = null, onMore: (() -> Unit)? = null, title: String? = null,
           onTrailing: () -> Unit = {}) = Box(contentAlignment = Alignment.Center) {
    val colors = palette()
    if (title != null) BasicText(title, style = style(17f, 600, colors.label).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
        maxLines = 2, modifier = Modifier.fillMaxWidth().padding(horizontal = 112.dp).semantics { heading() })
    // At least 44 dp, taller with large system text (card 410e7759) – nothing gets cut off.
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // iOS 27 with a title in the bar (Michelle 25.10.): a round ‹ without text – the title never runs into it.
        if (back != null && title != null) Box(Modifier.size(44.dp).clip(CircleShape).background(colors.fill)
            .clickable(role = Role.Button, onClickLabel = tr("Zurück"), onClick = onBack).semantics { contentDescription = back },
            contentAlignment = Alignment.Center) { GlyphIcon(Glyph.Back, colors.label, 22.dp) }
        else if (back != null) Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = tr("Zurück"), onClick = onBack)
            .padding(end = 8.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.Back, colors.blue, 24.dp)
            BasicText(back, style = style(17f, 400, colors.blue), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.weight(1f))
        // "Mehr" ⋯ (card 961b209e): the list's view options.
        if (onMore != null) Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = tr("Mehr"), onClick = onMore)
            .semantics { contentDescription = tr("Mehr") }, contentAlignment = Alignment.Center) { GlyphIcon(Glyph.More, colors.blue, 24.dp) }
        if (trailing != null) BasicText(trailing, style = style(17f, 600, colors.blue),
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onTrailing).padding(horizontal = 8.dp, vertical = 10.dp))
    }
}

/** A section of a grouped list (iOS inset grouped): caption above, rounded white block. */
@Composable
fun Section(caption: String?, modifier: Modifier = Modifier, footer: String? = null, large: Boolean = false,
            content: @Composable ColumnScope.() -> Unit) {
    val colors = palette()
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        // Like the iOS settings (LI-GESTALTUNG „Abschnittsüberschrift“, card 730101d2): small, grey, in capitals, 32 dp in.
        // [large]: the bold account headings of the mailbox list, as in Mail on the iPhone. TalkBack hears the word as written.
        if (caption != null && large) BasicText(caption, style = style(20f, 700, colors.label),
            modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp).semantics { heading() })
        else if (caption != null) BasicText(caption.uppercase(java.util.Locale.getDefault()), style = style(13f, 400, colors.secondary),
            modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 7.dp).semantics { heading(); contentDescription = caption })
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.cell), content = content)
        if (footer != null) BasicText(footer, style = style(13f, 400, colors.secondary), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
    }
}

/** A row in a grouped list: symbol, title, count, chevron – like a mailbox on the iPhone. */
@Composable
fun ListRow(title: String, glyph: Glyph? = null, glyphColor: Color? = null, value: String? = null, chevron: Boolean = true,
            divider: Boolean = true, checked: Boolean = false, dimmed: Boolean = false, onClick: (() -> Unit)? = null) {
    val colors = palette()
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (glyph != null) {
            GlyphIcon(glyph, glyphColor ?: colors.blue, 26.dp)
            Spacer(Modifier.width(14.dp))
        }
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(title, style = style(17f, 400, if (dimmed) colors.tertiary else colors.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (value != null) BasicText(value, style = style(17f, 400, colors.secondary, tabular = true), modifier = Modifier.padding(start = 8.dp))
                if (checked) GlyphIcon(Glyph.Check, colors.blue, 18.dp, Modifier.padding(start = 6.dp))
                if (chevron) GlyphIcon(Glyph.Chevron, colors.tertiary, 16.dp, Modifier.padding(start = 6.dp))
            }
            if (divider) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(colors.separator))
        }
    }
}

/** The tool bar at the bottom (iOS 18 Mail, Liquid Glass taken back 09.10.): the whole width on matt [Palette.bar], a hairline
 *  on top, its own room over the gesture bar. Left a button, in the middle [status] (or text buttons), right a button. */
@Composable
fun Toolbar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = palette()
    Column(modifier.fillMaxWidth().background(colors.bar).windowInsetsPadding(WindowInsets.navigationBars)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
        Row(Modifier.fillMaxWidth().height(TOOLBAR_HEIGHT).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween, content = content)
    }
}

/** Height of [Toolbar] without the gesture bar. */
val TOOLBAR_HEIGHT = 46.dp

/** A symbol in the tool bar (iOS 18): blue, no circle, 44 dp to tap. [on]: the filter in use – its filled symbol in the
 *  same size, no field behind it (Michelle 7adabbc0, like SF line.3.horizontal.decrease.circle.fill). */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun ToolbarButton(glyph: Glyph, label: String, onClick: () -> Unit, on: Boolean = false,
                  /** Held down, like the iPhone's „Neue E-Mail“ (the drafts, card 4d25a26e); TalkBack offers it by [longLabel]. */
                  onLongClick: (() -> Unit)? = null, longLabel: String? = null) {
    val colors = palette()
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
        .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = longLabel)
        .semantics { contentDescription = label; role = Role.Button },
        contentAlignment = Alignment.Center) {
        GlyphIcon(if (on && glyph == Glyph.Filter) Glyph.FilterOn else glyph, colors.blue, 24.dp)
    }
}

/** A word in the tool bar (the selection bar: Markieren · Bewegen · Papierkorb): blue text, no capsule. */
@Composable
fun ToolbarTextButton(label: String, enabled: Boolean = true, tint: Color? = null, onClick: () -> Unit) {
    val colors = palette()
    BasicText(label, style = style(17f, 400, if (enabled) tint ?: colors.blue else colors.tertiary), maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp))
}

/** The search field under the large title (iOS 18 Mail); a tap starts the search. */
@Composable
fun SearchField(onClick: () -> Unit) {
    val colors = palette()
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().height(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.fill)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(Glyph.Search, colors.secondary, 17.dp)
        Spacer(Modifier.width(6.dp))
        BasicText(tr("Suchen"), style = style(17f, 400, colors.secondary))
    }
}

/** A filled button (Apple's prominent style) – e.g. "Anmelden" in the setup sheet. */
@Composable
fun FilledButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = palette()
    Box(modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(14.dp)).background(if (enabled) colors.blue else colors.fill)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        BasicText(text, style = style(17f, 600, if (enabled) Color.White else colors.tertiary))
    }
}

/** Leisten (LI-GESTALTUNG.md, card 5015c530): like the scroll edge of iOS 18, the status bar never shows the page's content
 *  under it – its zone is filled with the page's colour, then the colour fades out over [STATUS_EDGE_FADE]. Drawn after the
 *  page, so whatever scrolls up disappears beneath it; it takes no taps. Every full-screen page's outer box uses it. */
@Composable
fun Modifier.statusBarEdge(color: Color,
                           top: androidx.compose.ui.unit.Dp = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()): Modifier =
    drawWithContent {
        drawContent()
        val solid = top.toPx()
        val fade = STATUS_EDGE_FADE.toPx()
        drawRect(color, size = androidx.compose.ui.geometry.Size(size.width, solid))
        drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), startY = solid, endY = solid + fade),
            topLeft = androidx.compose.ui.geometry.Offset(0f, solid), size = androidx.compose.ui.geometry.Size(size.width, fade))
    }

val STATUS_EDGE_FADE = 10.dp

/** The status bar's clock and symbols follow the page colour: dark on light pages, light on dark ones (Michelle 08.10.,
 *  card 5015c530). enableEdgeToEdge() decides this once at the start, but LiMail is not restarted when the appearance
 *  changes (uiMode in configChanges) – so it is set again with every change of [dark]. */
fun systemBarIcons(window: android.view.Window, dark: Boolean) {
    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
        isAppearanceLightStatusBars = !dark
        isAppearanceLightNavigationBars = !dark
    }
}

/**
 * A row of a list that changes (card f97a1bd3): when mails come or go, the other rows close up softly and a new one
 * fades in – the list never jumps. Springs from LiMaterial ([li.material.LiBewegung.GLATT]).
 */
@Composable
fun androidx.compose.foundation.lazy.LazyItemScope.MovingRow(content: @Composable () -> Unit) =
    Box(Modifier.animateItem(
        fadeInSpec = li.material.LiBewegung.GLATT.spec(),
        placementSpec = li.material.LiBewegung.GLATT.spec(androidx.compose.ui.unit.IntOffset(1, 1)),
        fadeOutSpec = li.material.LiBewegung.GLATT.spec(),
    )) { content() }
