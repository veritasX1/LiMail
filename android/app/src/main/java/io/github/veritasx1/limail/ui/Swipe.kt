package io.github.veritasx1.limail.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Test tag of what lies behind a row while it is moved. */
const val SWIPE_BEHIND = "wischen-hinten"

/** One button behind a row: label, colour, what it does. */
data class SwipeAction(val label: String, val glyph: Glyph, val color: Color, val run: () -> Unit)

/**
 * Apple's swipes on a mail (card a22a0387): pull left → Mehr · Markieren · Papierkorb behind the row, pull all the way
 * → the last one (Papierkorb) at once; pull right → Gelesen/Ungelesen. Only one row is open at a time ([open]).
 * TalkBack gets the same actions as custom actions – nothing is reachable by gesture only.
 */
@Composable
fun SwipeRow(
    key: Any,
    open: Any?,
    onOpen: (Any?) -> Unit,
    leading: SwipeAction,
    trailing: List<SwipeAction>,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val button = with(density) { 74.dp.toPx() }
    val trailingWidth = button * trailing.size
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val width = remember { floatArrayOf(1f) }
    // Another row opened: this one closes.
    LaunchedEffect(open) { if (open != key && offset.value != 0f) offset.animateTo(0f, tween(180)) }

    fun settle(velocity: Float) = scope.launch {
        val x = offset.value
        when {
            // All the way left: the last action (Papierkorb) runs, the row slides out.
            x < -width[0] * 0.6f -> { offset.animateTo(-width[0], tween(160)); trailing.last().run(); offset.snapTo(0f); onOpen(null) }
            x < -trailingWidth / 2 || velocity < -1500f && x < 0 -> { offset.animateTo(-trailingWidth, tween(180)); onOpen(key) }
            // Right past the button: Gelesen/Ungelesen at once, then back.
            x > button -> { leading.run(); offset.animateTo(0f, tween(220)); onOpen(null) }
            else -> { offset.animateTo(0f, tween(180)); if (open == key) onOpen(null) }
        }
    }

    Box(Modifier.fillMaxWidth().onSizeChanged { width[0] = it.width.toFloat() }
        .semantics {
            customActions = (listOf(leading) + trailing).map { a -> CustomAccessibilityAction(a.label) { a.run(); true } }
        }) {
        // Behind the row: the leading action on the left, the trailing ones on the right – built only while the row is
        // moved. At rest nothing of it shows, and building it for every row cost 13 % of the main thread while scrolling
        // (Michelle's simpleperf 08.10., card 45ec0bca).
        if (offset.value != 0f) Row(Modifier.matchParentSize().testTag(SWIPE_BEHIND)) {
            Box(Modifier.fillMaxHeight().width(with(density) { offset.value.coerceAtLeast(0f).toDp() }).background(leading.color).clipToBounds()
                .clickable { leading.run(); scope.launch { offset.animateTo(0f) }; onOpen(null) }, contentAlignment = Alignment.CenterStart) {
                ActionLabel(leading, Modifier.padding(start = 12.dp), (offset.value / button).coerceIn(0f, 1f))
            }
            Box(Modifier.weight(1f))
            val shown = (-offset.value).coerceAtLeast(0f)
            Row(Modifier.fillMaxHeight().width(with(density) { shown.toDp() })) {
                trailing.forEachIndexed { i, action ->
                    // A full pull: the last button grows over the others, like Apple.
                    val w = if (shown > trailingWidth * 1.3f) (if (i == trailing.lastIndex) shown else 0f) else shown / trailing.size
                    // Symbol and word from the first pixel, uncovered as the button grows (card 9d60c389, like Apple).
                    Box(Modifier.fillMaxHeight().width(with(density) { w.toDp() }).background(action.color).clipToBounds()
                        .clickable { action.run(); scope.launch { offset.animateTo(0f) }; onOpen(null) }, contentAlignment = Alignment.Center) {
                        if (w > 0f) ActionLabel(action, fade = (w / button).coerceIn(0f, 1f))
                    }
                }
            }
        }
        Box(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }
            .draggable(rememberDraggableState { delta ->
                scope.launch { offset.snapTo((offset.value + delta).coerceIn(-width[0], button * 1.6f)) }
            }, Orientation.Horizontal, onDragStarted = { if (open != key) onOpen(null) }, onDragStopped = { v -> settle(v) })) {
            content()
        }
    }
}

@Composable
private fun ActionLabel(action: SwipeAction, modifier: Modifier = Modifier, fade: Float = 1f) {
    // The symbol from the start; the word only once its button is wide enough – never cut into pieces next to its neighbour.
    Column(modifier.wrapContentWidth(unbounded = true).graphicsLayer { alpha = 0.35f + 0.65f * fade },
        horizontalAlignment = Alignment.CenterHorizontally) {
        GlyphIcon(action.glyph, Color.White, 22.dp)
        if (fade >= 0.85f) BasicText(action.label, style = style(13f, 500, Color.White), maxLines = 1)
    }
}
