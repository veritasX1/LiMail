package io.github.veritasx1.limail.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.veritasx1.limail.i18n.tr

/** After moving, archiving or deleting: what happened, with „Widerrufen“ – the same capsule as "Senden widerrufen"
 *  (card 2b1e434b). It goes after [UNDO_MILLIS] (AppModel) or when another screen opens; tapping „Widerrufen“ brings the
 *  mails back, on the server too. */
@Composable
fun UndoMoveBar(model: AppModel, modifier: Modifier = Modifier) {
    val here = model.screen
    if (here != model.undoScreen) {   // another screen opened: the chance has passed, like a toast that was not used
        LaunchedEffect(here) { model.dismissUndo() }
        return
    }
    // The last words stay while the capsule glides away (card f97a1bd3) – it does not vanish in one frame.
    val problemNow = model.undoProblem.value
    val titleNow = problemNow ?: model.undoTitle()
    var last by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(titleNow to problemNow) }
    if (titleNow != null && last != titleNow to problemNow) last = titleNow to problemNow
    val (title, problem) = last
    if (title == null) return
    val colors = palette()
    Box(modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 56.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(13.dp)).background(colors.material).clickable { if (problem != null) model.dismissUndo() else model.undoMove() }
            .semantics(mergeDescendants = true) {}.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, style = style(15f, 400, colors.secondary), modifier = Modifier.weight(1f, fill = false))
            if (problem == null) {
                Spacer(Modifier.width(12.dp))
                BasicText(tr("Widerrufen"), style = style(15f, 600, colors.blue))
            }
        }
    }
}

/** How long „Widerrufen“ stays – Apple: about 10 s (Michelle 08.10.), like the toast on Ubuntu. */
const val UNDO_MILLIS = 10_000L

/** A capsule stands over the bottom bar: the status line under the list makes room (Michelle 08.10.). */
fun capsuleShown(model: AppModel) = model.pendingSend.value != null || model.undoMoves.value.isNotEmpty() || model.undoProblem.value != null
