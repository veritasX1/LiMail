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

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import android.os.Build
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext

/**
 * Fläche aus [stufe]: [hintergrund] zeichnet den unscharfen Ausschnitt (App-eigen, z. B. LiLaunchs
 * vorab unscharfes Bild), darüber die Schichten des Rezepts. Ohne Unschärfe oder ohne [hintergrund] nur die
 * Ersatzfläche. Folgt dem Systemschalter für Unschärfe, ohne dass der Aufrufer etwas tun muss.
 * Macht das System selbst unscharf (Fensterunschärfe), ist [hintergrund] leer (`{}`); die Helligkeit
 * des Rezepts wird dann als schwarze Schicht nachgebildet. [dunkel] für Apps mit eigenem Schalter.
 * Mit [shape] = [LiEckeShape] haben Beschnitt, Kante und Randlinie die geglätteten Ecken des Kits 27.
 * Mit [glas] liegen Innenglanz, Lichtkante und Randlinie von Liquid Glass über dem Inhalt (ab
 * Android 13, nur auf Hardware-Leinwand); die Füllung bleibt das Rezept, denn über einer
 * Fensterunschärfe träfen die Mischmodi des Glases nur auf ein leeres Fenster.
 */
@Composable
fun Modifier.liMaterial(
    stufe: LiMaterial,
    shape: Shape = RectangleShape,
    hintergrund: (DrawScope.() -> Unit)? = null,
    dunkel: Boolean = isSystemInDarkTheme(),
    glas: LiGlas? = null,
): Modifier {
    val context = LocalContext.current
    var moeglich by remember { mutableStateOf(LiMaterialRegel.unschaerfeMoeglich(context)) }
    DisposableEffect(context) {
        val abmelden = LiMaterialRegel.beobachten(context) { moeglich = it }
        onDispose { abmelden() }
    }
    val aussehen = remember(stufe, dunkel, moeglich) { stufe.aufloesen(context, dunkel) }
    val mitHintergrund = aussehen.unschaerfe && hintergrund != null
    val ersatz = Color(aussehen.ersatz)
    val abdunkeln = Color.Black.copy(alpha = 1f - aussehen.rezept.helligkeit)
    val schichten = remember(aussehen) {
        aussehen.rezept.schichten.map { Color(it.farbe) to it.mischung.compose() }
    }
    // Typ Any, weil LiGlas.Pinsel erst ab Android 13 geladen werden darf
    val pinsel: Any? = remember(glas) {
        if (glas != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LiGlas.Pinsel(glas) else null
    }
    val rect = remember { android.graphics.RectF() }
    val path = remember { android.graphics.Path() }
    return clip(shape).drawWithContent {
        if (mitHintergrund) {
            hintergrund?.invoke(this)
            if (abdunkeln.alpha > 0f) drawRect(abdunkeln)
            schichten.forEach { (farbe, modus) -> drawRect(farbe, blendMode = modus) }
        } else {
            drawRect(ersatz)
        }
        drawContent()
        if (pinsel != null && LiGlas.moeglich() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rect.set(0f, 0f, size.width, size.height)
            path.reset()
            val ecke: Float
            if (shape is LiEckeShape) {
                // 5bcd0bf6: Kante und Rand auf derselben geglätteten Kurve wie der Beschnitt
                ecke = shape.eckePx(size, this)
                shape.umriss(path, rect, ecke)
            } else {
                val outline = shape.createOutline(size, layoutDirection, this)
                ecke = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
                path.addRoundRect(rect, ecke, ecke, android.graphics.Path.Direction.CW)
            }
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                // RuntimeShader nur auf Hardware-Leinwand (LiLaunch 0.2.128: Absturz in Software)
                if (native.isHardwareAccelerated) {
                    val p = pinsel as LiGlas.Pinsel
                    native.drawPath(path, p.kante(context, rect, ecke, 1f, dunkel))
                    // Kit Clear/Small Active: abdunkelndes Band oben (nur Stufen mit burnHell/burnDunkel)
                    p.burn(context, rect, ecke, 1f, dunkel)?.let { native.drawPath(path, it) }
                    native.drawPath(path, p.rand(context, 1f, dunkel))
                }
            }
        }
    }
}

private fun LiMaterial.Mischung.compose(): BlendMode = when (this) {
    LiMaterial.Mischung.NORMAL -> BlendMode.SrcOver
    LiMaterial.Mischung.PLUS -> BlendMode.Plus
    LiMaterial.Mischung.AUFHELLEN -> BlendMode.Lighten
    LiMaterial.Mischung.ABDUNKELN -> BlendMode.Darken
    LiMaterial.Mischung.LUMINANZ -> BlendMode.Luminosity
}
