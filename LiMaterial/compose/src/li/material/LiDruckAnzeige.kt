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
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Rückmeldung beim Drücken wie iOS (f97a1bd3, Konzept A.1/2 „sofort antworten“): kleine Knöpfe ohne Glas (Text,
 * Symbol) werden beim Aufsetzen sofort gedimmt, Zeilen und breite Flächen grau hinterlegt – über [hinterlegen] als
 * Multiplizieren (hell) bzw. Aufhellen (dunkel), damit die Schrift nicht verblasst. Beim Loslassen klingt es in
 * [LiBewegung.DRUCK_AUS_MS] ab, statt hart zu verschwinden. Für `LocalIndication` der ganzen App.
 */
class LiDruckAnzeige(private val hinterlegen: Color, private val dunkel: Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Knoten(interactionSource, hinterlegen, dunkel)
    override fun equals(other: Any?) = other is LiDruckAnzeige && other.hinterlegen == hinterlegen && other.dunkel == dunkel
    override fun hashCode() = hinterlegen.hashCode() * 31 + dunkel.hashCode()

    private class Knoten(val quelle: InteractionSource, val hinterlegen: Color, val dunkel: Boolean) : Modifier.Node(), DrawModifierNode {
        private val druck = Animatable(0f)
        private val farbe = Paint()

        override fun onAttach() {
            coroutineScope.launch {
                var gedrueckt = 0
                quelle.interactions.collect { i ->
                    when (i) {
                        is PressInteraction.Press -> {
                            gedrueckt++
                            launch { druck.snapTo(1f); invalidateDraw() }
                        }
                        is PressInteraction.Release, is PressInteraction.Cancel -> {
                            gedrueckt = (gedrueckt - 1).coerceAtLeast(0)
                            if (gedrueckt == 0) launch {
                                druck.animateTo(0f, tween(LiBewegung.DRUCK_AUS_MS)) { invalidateDraw() }
                            }
                        }
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            val a = druck.value
            if (a <= 0f) {
                drawContent()
                return
            }
            if (size.width > LiBewegung.DRUCK_ZEILE_AB_DP.dp.toPx()) {
                drawContent()
                drawRect(hinterlegen, alpha = a, blendMode = if (dunkel) BlendMode.Screen else BlendMode.Multiply)
            } else {
                farbe.alpha = 1f - (1f - LiBewegung.DRUCK_DIMMEN) * a
                drawContext.canvas.saveLayer(size.toRect(), farbe)
                drawContent()
                drawContext.canvas.restore()
            }
        }
    }
}
