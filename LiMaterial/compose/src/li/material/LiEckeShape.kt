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

import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * Form mit geglätteten Ecken wie Kit 27 ([LiEcke], 5bcd0bf6) für Compose: Beschnitt, Füllung, Kante
 * und Rand von [liMaterial] folgen damit derselben Kurve statt einem Kreisbogen-Rechteck.
 * [radius] `null` ist eine Kapsel (halbe kürzere Seite); dort setzt LiEcke die Glättung selbst auf 0,
 * die Enden bleiben Halbkreise – bei gleich langen Seiten also ein Kreis.
 */
class LiEckeShape(
    private val radius: Dp?,
    private val glaettung: Float = LiEcke.KIT_GLAETTUNG,
) : Shape {

    /** Eckenradius in px für [size] (Kapsel: halbe kürzere Seite) – auch für Kante und Rand des Glases. */
    fun eckePx(size: Size, density: Density): Float {
        val halb = size.minDimension / 2f
        return if (radius == null) halb else with(density) { radius.toPx() }.coerceAtMost(halb)
    }

    /** Fügt [pfad] den Umriss für [flaeche] hinzu, dieselbe Kurve wie [createOutline]. */
    fun umriss(pfad: Path, flaeche: RectF, eckePx: Float) {
        LiEcke.rechteck(pfad, flaeche, eckePx, glaettung)
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val pfad = Path()
        umriss(pfad, RectF(0f, 0f, size.width, size.height), eckePx(size, density))
        return Outline.Generic(pfad.asComposePath())
    }

    override fun equals(other: Any?) = other is LiEckeShape && other.radius == radius && other.glaettung == glaettung

    override fun hashCode() = 31 * radius.hashCode() + glaettung.hashCode()

    override fun toString() = "LiEckeShape(radius=$radius, glaettung=$glaettung)"

    companion object {
        /** Kapsel bzw. Kreis (Glasknöpfe, Suchfeld, Glasgruppen). */
        val Kapsel = LiEckeShape(null)
    }
}
