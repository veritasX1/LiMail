package io.github.veritasx1.limail.ui

import li.material.liAbdunkeln
import li.material.liBlattFlaeche
import li.material.liDialogFlaeche
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle

/**
 * „Eigene Zeit …“ for Erinnern and Später senden, like iOS (card 9d60c389): one sheet with the month as a calendar and
 * the time as two wheels, set to the next full hour – instead of Android's date dialog followed by its clock dialog.
 */
@Composable
fun DateTimeSheet(title: String, onPick: (Long) -> Unit, onClose: () -> Unit) = Elevated {
    val colors = palette()
    val zone = ZoneId.systemDefault()
    val start = remember { LocalDateTime.now(zone).plusHours(1).withMinute(0).withSecond(0).withNano(0) }
    var day by remember { mutableStateOf(start.toLocalDate()) }
    var month by remember { mutableStateOf(YearMonth.from(start)) }
    var hour by remember { mutableStateOf(start.hour) }
    var minute by remember { mutableStateOf(0) }
    val chosen = day.atTime(hour, minute)
    val inFuture = chosen.isAfter(LocalDateTime.now(zone))
    Box(Modifier.fillMaxSize().liAbdunkeln(Color(0x66000000)).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.liBlattFlaeche().windowInsetsPadding(WindowInsets.navigationBars).padding(10.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(colors.cell).clickable(enabled = false) {}) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(tr("Abbrechen"), style = style(17f, 400, colors.blue), modifier = Modifier.clickable(role = Role.Button, onClick = onClose).padding(8.dp))
                BasicText(title, style = style(17f, 600, colors.label).copy(textAlign = TextAlign.Center), modifier = Modifier.weight(1f))
                BasicText(tr("Fertig"), style = style(17f, 600, if (inFuture) colors.blue else colors.tertiary),
                    modifier = Modifier.clickable(enabled = inFuture, role = Role.Button) {
                        onClose(); onPick(chosen.atZone(zone).toInstant().toEpochMilli())
                    }.padding(8.dp))
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
            MonthGrid(month, day, onMonth = { month = it }, onDay = { day = it })
            Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(colors.separator))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(tr("Uhrzeit"), style = style(17f, 400, colors.label), modifier = Modifier.weight(1f))
                Wheel((0..23).map { "%02d".format(it) }, hour, tr("Stunde")) { hour = it }
                BasicText(":", style = style(20f, 600, colors.label), modifier = Modifier.padding(horizontal = 4.dp))
                Wheel((0..55 step 5).map { "%02d".format(it) }, minute / 5, tr("Minute")) { minute = it * 5 }
            }
            if (!inFuture) BasicText(tr("Bitte eine Zeit in der Zukunft wählen."), style = style(13f, 400, colors.red),
                modifier = Modifier.padding(start = 16.dp, bottom = 10.dp))
        }
    }
}

/** Apple's compact calendar: month and arrows, Monday first, today in blue, the chosen day on a blue circle; past days grey. */
@Composable
private fun MonthGrid(month: YearMonth, chosen: LocalDate, onMonth: (YearMonth) -> Unit, onDay: (LocalDate) -> Unit) {
    val colors = palette()
    val today = LocalDate.now()
    val locale = Dates.locale()
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.uppercase() } + " " + month.year,
                style = style(17f, 600, colors.label), modifier = Modifier.weight(1f).padding(start = 4.dp))
            val canBack = month.isAfter(YearMonth.from(today))
            Box(Modifier.size(44.dp).clickable(enabled = canBack, role = Role.Button) { onMonth(month.minusMonths(1)) }
                .semantics { contentDescription = tr("Vorheriger Monat") }, contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.Back, if (canBack) colors.blue else colors.tertiary, 18.dp)
            }
            Box(Modifier.size(44.dp).clickable(role = Role.Button) { onMonth(month.plusMonths(1)) }
                .semantics { contentDescription = tr("Nächster Monat") }, contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.Chevron, colors.blue, 18.dp)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Dates.weekdayShort().forEach { d ->
                BasicText(d.uppercase(), style = style(12f, 600, colors.tertiary).copy(textAlign = TextAlign.Center),
                    modifier = Modifier.weight(1f))
            }
        }
        val first = month.atDay(1)
        val lead = first.dayOfWeek.value - 1
        val cells = lead + month.lengthOfMonth()
        for (row in 0 until (cells + 6) / 7) {
            Row(Modifier.fillMaxWidth()) {
                for (col in 0..6) {
                    val n = row * 7 + col - lead + 1
                    Box(Modifier.weight(1f).aspectRatio(1.15f), contentAlignment = Alignment.Center) {
                        if (n in 1..month.lengthOfMonth()) {
                            val date = month.atDay(n)
                            val past = date.isBefore(today)
                            val isChosen = date == chosen
                            Box(Modifier.size(38.dp).clip(CircleShape).background(if (isChosen) colors.blue else Color.Transparent)
                                .clickable(enabled = !past) { onDay(date) }
                                .semantics { selected = isChosen; contentDescription = Dates.dayName(date) },
                                contentAlignment = Alignment.Center) {
                                BasicText(n.toString(), style = style(19f, if (isChosen || date == today) 600 else 400,
                                    when { isChosen -> Color.White; past -> colors.tertiary; date == today -> colors.blue; else -> colors.label }))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** An iOS picker wheel: scroll or fling, it settles on a value; the middle row is the chosen one. TalkBack: up/down actions. */
@Composable
private fun Wheel(values: List<String>, selected: Int, label: String, onSelected: (Int) -> Unit) {
    val colors = palette()
    val rowH = 34.dp
    val state = rememberLazyListState(initialFirstVisibleItemIndex = selected)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val scope = rememberCoroutineScope()
    val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { rowH.toPx() }
    LaunchedEffect(state) {
        snapshotFlow { state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > rowPx / 2) 1 else 0 }
            .distinctUntilChanged().collect { onSelected(it.coerceIn(0, values.lastIndex)) }
    }
    Box(Modifier.width(64.dp).height(rowH * 3).semantics {
        role = Role.Button
        contentDescription = label
        stateDescription = values[selected]
        customActions = listOf(
            CustomAccessibilityAction(tr("Höher")) { scope.launch { state.animateScrollToItem((selected + 1).coerceAtMost(values.lastIndex)) }; true },
            CustomAccessibilityAction(tr("Niedriger")) { scope.launch { state.animateScrollToItem((selected - 1).coerceAtLeast(0)) }; true },
        )
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(rowH).clip(RoundedCornerShape(8.dp)).background(colors.fill))   // the selection band
        LazyColumn(state = state, flingBehavior = fling, contentPadding = PaddingValues(vertical = rowH),
            verticalArrangement = Arrangement.Top, modifier = Modifier.fillMaxSize()) {
            items(values.size) { i ->
                Box(Modifier.fillMaxWidth().height(rowH), contentAlignment = Alignment.Center) {
                    BasicText(values[i], style = style(20f, if (i == selected) 600 else 400, if (i == selected) colors.label else colors.tertiary))
                }
            }
        }
    }
    Spacer(Modifier.width(0.dp))
}
