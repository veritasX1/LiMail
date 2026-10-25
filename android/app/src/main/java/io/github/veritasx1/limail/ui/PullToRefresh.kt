package io.github.veritasx1.limail.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import kotlin.math.cos
import kotlin.math.sin

/**
 * Herunterziehen zum Aktualisieren (card e62988bf), like iPhone Mail: pulled down past its top the list follows the finger,
 * the activity indicator fills tick by tick; let go past the mark and it syncs, the indicator turning until done.
 * TalkBack gets the same as the action „Aktualisieren“.
 */
@Composable
fun PullToRefresh(refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = palette()
    val mark = with(LocalDensity.current) { 72.dp.toPx() }
    val rest = with(LocalDensity.current) { 44.dp.toPx() }
    var pull by remember { mutableFloatStateOf(0f) }
    // Only a sync the user pulled for makes room for the indicator. One that began by itself (new mail, IDLE) leaves the
    // list where it is – Apple says „Suche nach E-Mails …“ below then (card 761bc242, Michelle 24.10.).
    var pulled by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(refreshing) { if (!refreshing) pulled = false }
    val refresh by rememberUpdatedState(onRefresh)
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Pulled down, now pushed back up: the pull gives way before the list scrolls.
                if (available.y < 0 && pull > 0) {
                    val used = maxOf(available.y, -pull)
                    pull += used
                    return Offset(0f, used)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0 && source == NestedScrollSource.UserInput) {
                    pull += available.y * 0.5f   // the list resists a little, like iOS
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull >= mark) { pulled = true; refresh() }
                val wasPulled = pull > 0
                pull = 0f
                return if (wasPulled) available else Velocity.Zero
            }
        }
    }
    val offset by animateFloatAsState(if (pull > 0) pull else if (refreshing && pulled) rest else 0f, label = "pull")
    Box(modifier.fillMaxSize().nestedScroll(connection)
        .semantics { customActions = listOf(CustomAccessibilityAction(tr("Aktualisieren")) { refresh(); true }) }) {
        // Moved in the layout, not by a graphics layer: the list below keeps being drawn anew while the indicator turns
        // (Michelle's film 24.10.: no new frame for 3.5 s under the moved layer, the new mail came only after).
        Box(Modifier.fillMaxSize().offset { androidx.compose.ui.unit.IntOffset(0, offset.toInt()) }) { content() }
        if (offset > 1f || (refreshing && pulled)) {
            val filled = if (refreshing) 1f else (pull / mark).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).height(with(LocalDensity.current) { offset.toDp() }),
                contentAlignment = Alignment.Center) {
                ActivityIndicator(filled, spinning = refreshing, color = colors.secondary)
            }
        }
    }
}

/** Apple's activity indicator: eight spokes, the brightest one running round while it turns. */
@Composable
fun ActivityIndicator(filled: Float, spinning: Boolean, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    val turn = if (spinning) {
        rememberInfiniteTransition(label = "spin").animateFloat(0f, 8f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "spoke").value
    } else 0f
    Canvas(modifier.size(22.dp)) {
        val spokes = 8
        val shown = (filled * spokes).toInt().coerceIn(0, spokes)
        val r1 = size.minDimension * 0.24f
        val r2 = size.minDimension * 0.46f
        for (i in 0 until shown) {
            val a = Math.toRadians(i * 360.0 / spokes - 90)
            val age = ((turn.toInt() - i) % spokes + spokes) % spokes
            val alpha = if (spinning) 1f - age * 0.1f else 0.75f
            drawLine(color.copy(alpha = alpha), center + Offset((cos(a) * r1).toFloat(), (sin(a) * r1).toFloat()),
                center + Offset((cos(a) * r2).toFloat(), (sin(a) * r2).toFloat()), strokeWidth = size.minDimension * 0.09f, cap = StrokeCap.Round)
        }
    }
}
