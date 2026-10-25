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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Compose-Feder aus einer [LiBewegung.Feder] (Masse 1, Steifigkeit (2π/Antwort)²). */
fun <T> LiBewegung.Feder.spec(schwelle: T? = null): SpringSpec<T> = spring(daempfung, steifigkeit, schwelle)

/**
 * Glas reagiert auf Berührung wie `.interactive()` bei Apple („scaling, bouncing, and shimmering“): Die Fläche
 * schwillt auf [LiBewegung.SCHWELLEN_FAKTOR] an und federt beim Loslassen mit leichtem Unterschwingen zurück; unter
 * dem Finger leuchtet ein weiches Licht auf, das beim Loslassen wachsend verklingt. Beobachtet nur (Initial-Pass,
 * verbraucht nichts), Tippen und Ziehen des Inhalts bleiben unberührt. Bei „Animationen entfernen“ nichts.
 * Mit [form] bleibt das Licht in der Fläche; der Modifier gehört vor das Glas (er skaliert es mit).
 */
fun Modifier.liDruecken(form: Shape? = null, licht: Boolean = true): Modifier = composed {
    if (LiBewegung.reduziert()) return@composed this
    val dichte = LocalDensity.current
    val skala = remember { Animatable(1f) }
    val leuchten = remember { Animatable(0f) }
    val weite = remember { Animatable(0f) }
    val stelle = remember { floatArrayOf(0f, 0f) }
    val scheibe = with(dichte) { LiBewegung.LICHT_SCHEIBE_DP.dp.toPx() }
    val unschaerfe = with(dichte) { LiBewegung.LICHT_UNSCHAERFE_DP.dp.toPx() }
    this
        .pointerInput(Unit) {
            coroutineScope {
                awaitPointerEventScope {
                    while (true) {
                        val runter = awaitPointerEvent(PointerEventPass.Initial)
                        val finger = runter.changes.firstOrNull { it.pressed && !it.previousPressed } ?: continue
                        stelle[0] = finger.position.x
                        stelle[1] = finger.position.y
                        launch { skala.animateTo(LiBewegung.SCHWELLEN_FAKTOR, LiBewegung.ANSCHWELLEN.spec()) }
                        if (licht) launch {
                            weite.snapTo(0f)
                            leuchten.animateTo(1f, LiBewegung.LICHT_AN.spec())
                        }
                        // bis alle Finger oben sind; das Licht folgt dem Finger
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            e.changes.firstOrNull { it.id == finger.id }?.let { stelle[0] = it.position.x; stelle[1] = it.position.y }
                            if (e.changes.none { it.pressed }) break
                        }
                        launch { skala.animateTo(1f, LiBewegung.ABSCHWELLEN.spec()) }
                        if (licht) {
                            launch { leuchten.animateTo(0f, LiBewegung.LICHT_AUS.spec()) }
                            launch { weite.animateTo(LiBewegung.LICHT_AUS_WACHSTUM - 1f, LiBewegung.LICHT_AUSBREITEN.spec()) }
                        }
                    }
                }
            }
        }
        .graphicsLayer {
            scaleX = skala.value
            scaleY = skala.value
        }
        .drawWithContent {
            drawContent()
            val a = leuchten.value
            if (a > 0.001f) {
                // weiße Scheibe 93 dp mit 46,5 dp Unschärfe ≈ radialer Verlauf. Beim Verklingen breitet sie sich auf das
                // Vierfache aus, bei halber Deckkraft (Liquidum: Größe 93 (1 + a), α 0,2845 · Druck · (1 − min(a, 1)/2))
                val w = weite.value
                val r = scheibe * (1f + w) / 2f + unschaerfe
                val alpha = LiBewegung.LICHT_ALPHA * a * (1f - w.coerceIn(0f, 1f) / 2f)
                val umriss = form?.let { Path().apply { addOutline(it.createOutline(size, layoutDirection, this@drawWithContent)) } }
                if (umriss != null) clipPath(umriss) { licht(stelle, r, alpha) } else licht(stelle, r, alpha)
            }
        }
}

private fun DrawScope.licht(stelle: FloatArray, r: Float, alpha: Float) {
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = alpha),
            0.35f to Color.White.copy(alpha = alpha * 0.8f),
            1f to Color.Transparent,
            center = Offset(stelle[0], stelle[1]),
            radius = r,
        ),
        radius = r,
        center = Offset(stelle[0], stelle[1]),
    )
}
