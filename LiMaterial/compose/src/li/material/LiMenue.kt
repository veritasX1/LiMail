/*
 * Copyright 2026, LiSoftware
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package li.material

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Wo zuletzt ein Finger aufsetzte (in Wurzelkoordinaten): dort wächst ein Menü heraus. */
class LiTippStelle {
    var stelle: Offset = Offset.Unspecified
        internal set
}

val LocalLiTippStelle = staticCompositionLocalOf { LiTippStelle() }

/**
 * An die Wurzel der App: merkt sich jedes Aufsetzen (nur beobachten, verbraucht nichts). So muss kein Knopf sein
 * Menü selbst verorten – ein Menü, das gleich danach aufgeht, kommt aus dem Knopf, den der Finger traf.
 */
fun Modifier.liTippStelle(halter: LiTippStelle): Modifier = pointerInput(halter) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            e.changes.firstOrNull { it.pressed && !it.previousPressed }?.let { halter.stelle = it.position }
        }
    }
}

/**
 * Legt ein Menü an seinen Knopf (iOS 27, Apple W25 „pops open … right where you just tapped“): unter den Knopf, in
 * der unteren Bildhälfte darüber; rechts bündig, wenn der Knopf rechts liegt. Ohne bekannte Stelle mittig unten.
 * [rand] hält Abstand zum Bildrand, [abstand] zum Finger.
 */
@Composable
fun LiMenueAmKnopf(modifier: Modifier = Modifier, inhalt: @Composable () -> Unit) {
    val stelle = LocalLiAuftritt.current?.ursprung ?: LocalLiTippStelle.current.stelle
    val dichte = LocalDensity.current
    val rand = with(dichte) { 8.dp.roundToPx() }
    val abstand = with(dichte) { 22.dp.roundToPx() }
    Layout(inhalt, modifier.fillMaxSize()) { messbar, grenzen ->
        val platz = Constraints(maxWidth = (grenzen.maxWidth - 2 * rand).coerceAtLeast(0), maxHeight = (grenzen.maxHeight - 2 * rand).coerceAtLeast(0))
        val teile = messbar.map { it.measure(platz) }
        layout(grenzen.maxWidth, grenzen.maxHeight) {
            teile.forEach { t ->
                val (x, y) = if (stelle == Offset.Unspecified) {
                    (grenzen.maxWidth - t.width) / 2 to grenzen.maxHeight - t.height - rand * 4
                } else {
                    val x = if (stelle.x > grenzen.maxWidth / 2f) stelle.x.toInt() + abstand - t.width else stelle.x.toInt() - abstand
                    val y = if (stelle.y > grenzen.maxHeight / 2f) stelle.y.toInt() - abstand - t.height else stelle.y.toInt() + abstand
                    x to y
                }
                t.place(x.coerceIn(rand, (grenzen.maxWidth - t.width - rand).coerceAtLeast(rand)),
                    y.coerceIn(rand, (grenzen.maxHeight - t.height - rand).coerceAtLeast(rand)))
            }
        }
    }
}

/**
 * Die Fläche eines Menüs: wächst aus der Tippstelle auf volle Größe und schrumpft dorthin zurück
 * ([LiBewegung.KNAPP]); der Inhalt blendet ab etwa der Hälfte ein (W25). „Animationen entfernen“: nur Überblenden.
 */
fun Modifier.liMenueFlaeche(): Modifier = composed {
    val a = LocalLiAuftritt.current ?: return@composed this
    var oben = Offset.Zero
    var groesse = Offset.Zero
    this
        .onGloballyPositioned { c -> c.boundsInRoot().let { oben = it.topLeft; groesse = Offset(it.width, it.height) } }
        .graphicsLayer {
            val v = a.vorn.value
            if (a.reduziert) {
                alpha = v
                return@graphicsLayer
            }
            val u = a.ursprung
            if (u != Offset.Unspecified && groesse.x > 0f) transformOrigin = TransformOrigin(
                ((u.x - oben.x) / groesse.x).coerceIn(0f, 1f), ((u.y - oben.y) / groesse.y).coerceIn(0f, 1f))
            val s = MENUE_START + (1f - MENUE_START) * v
            scaleX = s
            scaleY = s
            alpha = ((v - 0.25f) / 0.5f).coerceIn(0f, 1f)
        }
}

/**
 * Eine Vollansicht, die aus der angetippten Stelle aufzoomt (Anhang, Bild, Kachel – Apple W24 `.zoom`) und beim
 * Schließen dorthin zurück; deckt nach dem ersten Drittel des Wegs. „Animationen entfernen“: nur Überblenden.
 */
fun Modifier.liZoomFlaeche(): Modifier = composed {
    val a = LocalLiAuftritt.current ?: return@composed this
    var oben = Offset.Zero
    var groesse = Offset.Zero
    this
        .onGloballyPositioned { c -> c.boundsInRoot().let { oben = it.topLeft; groesse = Offset(it.width, it.height) } }
        .graphicsLayer {
            val v = a.vorn.value
            if (a.reduziert) {
                alpha = v
                return@graphicsLayer
            }
            val u = a.ursprung
            if (u != Offset.Unspecified && groesse.x > 0f) transformOrigin = TransformOrigin(
                ((u.x - oben.x) / groesse.x).coerceIn(0f, 1f), ((u.y - oben.y) / groesse.y).coerceIn(0f, 1f))
            val s = ZOOM_START + (1f - ZOOM_START) * v
            scaleX = s
            scaleY = s
            alpha = (v * 3f).coerceIn(0f, 1f)
        }
}

/** So klein steht eine Vollansicht im ersten Bild. */
private const val ZOOM_START = 0.12f

/** So klein steht ein Menü im ersten Bild (Anteil der vollen Größe). */
private const val MENUE_START = 0.15f

/** Fängt Tipps neben dem Menü (es schließt), ohne abzudunkeln – iOS-Menüs dunkeln nicht ab. */
@Composable
fun LiMenueHintergrund(schliessen: () -> Unit, inhalt: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = schliessen)) { inhalt() }
