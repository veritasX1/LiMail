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

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Lebender Hintergrund für Liquid Glass in Compose (LiLaunch 64408216): Die Quelle ([liGlasQuelle], z. B. der
 * Kamerasucher, eine Liste, ein Bild) zeichnet ihren Inhalt in eine Ebene (RenderNode, keine Pixelkopie); jede
 * Glasfläche ([liGlasFlaeche]) zeichnet ihren Ausschnitt dieser Ebene in eine eigene kleine Ebene und bricht nur
 * diese mit der LiGlas-Linse (RenderEffect). Die Rechenlast hängt so an der Glasfläche, nicht am ganzen Bild, und
 * die Linse ist dieselbe wie in LiLaunch (Eichung nach Olafs Sehtest). Bauweise nach Kyants „backdrop“
 * (github.com/Kyant0/AndroidLiquidGlass, Apache 2.0) – eigene Umsetzung, kein übernommener Code.
 */
class LiGlasQuelle internal constructor(internal val ebene: GraphicsLayer) {
    internal var lage = Offset.Zero
    internal var groesse = IntSize.Zero
    /** Zählt jede neue Aufnahme der Quelle; Glasflächen lesen ihn und zeichnen mit. */
    internal var takt by mutableIntStateOf(0)

    /** Wie oft die Quelle neu aufgenommen wurde – ändert sich nur, wenn sich hinter dem Glas etwas ändert (zum Drosseln von Messungen). */
    val aufnahmen: Int get() = takt
    /** Lage der Quelle im Fenster (px). */
    val lageImFenster: Offset get() = lage

    /** Das zuletzt aufgenommene Bild hinter dem Glas – für Messungen wie die Helligkeit unter einer Leiste (LiDio e10b7a49:
     *  Schrift auf dem Glas soll über jedem Grund 4,5:1 behalten). Nicht je Bild aufrufen: liest die Ebene von der GPU zurück. */
    suspend fun bild(): androidx.compose.ui.graphics.ImageBitmap = ebene.toImageBitmap()
}

@Composable
fun rememberLiGlasQuelle(): LiGlasQuelle {
    val ebene = rememberGraphicsLayer()
    return remember(ebene) { LiGlasQuelle(ebene) }
}

/**
 * Zeichnet den Inhalt über die Ebene von [quelle]; Glasflächen darüber brechen ihn. Eigene Ebene (graphicsLayer),
 * damit die Quelle nicht jedes Mal neu aufgenommen wird, wenn sich darüber etwas bewegt – sonst zählt [takt] je Bild
 * hoch und jede Glasfläche zeichnet mit (Michelle 23.10., Vergleichs-App 0.1.1: „alle“ 28/36 ms beim Linsenzug).
 */
fun Modifier.liGlasQuelle(quelle: LiGlasQuelle): Modifier = this
    .onGloballyPositioned { quelle.lage = it.positionInWindow() }
    .graphicsLayer()
    .drawWithContent {
        quelle.groesse = IntSize(size.width.toInt(), size.height.toInt())
        quelle.ebene.record(quelle.groesse) { this@drawWithContent.drawContent() }
        drawLayer(quelle.ebene)
        // Michelle 12.11. (LiDio „Modern“: ~120 Bilder/s in völliger Ruhe): „takt++“ las den Zähler im Zeichnen und schrieb ihn
        // gleich wieder – Compose machte damit genau dieses Zeichnen ungültig, Bild für Bild ohne Ende. Gelesen wird jetzt ohne
        // Beobachtung; die Glasflächen, die ihn lesen, zeichnen weiter mit, die Quelle selbst nur, wenn sich ihr Inhalt ändert.
        Snapshot.withoutReadObservation { quelle.takt = quelle.takt + 1 }
    }

/**
 * Glasfläche über [quelle]: Ausschnitt gebrochen mit der LiGlas-Linse ([art]), darüber Tönung [toenung] (ARGB),
 * Lichtkante und Rand – diese drei in einer eigenen, zwischengespeicherten Ebene, damit sie nicht mit jedem Bild
 * der Quelle neu gerechnet werden. [brechen] = false für Glas auf deckendem Grund (nur Tönung, Kante, Rand).
 * Unter Android 13, ohne Unschärfe ([LiMaterialRegel]) oder mit [LiGlas.moeglich] = false: nur die Tönung.
 * [frost] (dp, 0 = ohne): leichte Unschärfe in der Linse (Ring aus 8 Abtastungen), damit sich das Glas über unruhigem Grund (Karte, Text)
 * abhebt – LiMap c40e0725, Olaf 26.10.: „ganz leichten frost … damit sie sich vom hintergrund abheben“.
 */
fun Modifier.liGlasFlaeche(
    quelle: LiGlasQuelle?,
    form: Shape,
    art: LiGlas = LiGlas.KLEIN,
    toenung: Int = 0x38000000,
    dunkel: Boolean = true,
    brechen: Boolean = true,
    frost: Dp = 0.dp,
): Modifier = composed {
    val context = LocalContext.current
    val glas = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && LiGlas.moeglich() &&
        LiMaterialRegel.unschaerfeMoeglich(context)
    val grafik = LocalGraphicsContext.current
    val ausschnitt = remember { grafik.createGraphicsLayer() }
    val deko = remember { grafik.createGraphicsLayer() }
    DisposableEffect(Unit) {
        onDispose {
            grafik.releaseGraphicsLayer(ausschnitt)
            grafik.releaseGraphicsLayer(deko)
        }
    }
    val stand = remember { floatArrayOf(0f, 0f) }
    val pinsel = remember(art) { LiGlas.Pinsel(art) }
    val zustand = remember { GlasZustand() }
    val frostPx = with(LocalDensity.current) { frost.toPx() }
    this
        .onGloballyPositioned { val p = it.positionInWindow(); stand[0] = p.x; stand[1] = p.y }
        .clip(form)
        .drawWithContent {
            val w = size.width.toInt()
            val h = size.height.toInt()
            if (w <= 0 || h <= 0) return@drawWithContent drawContent()
            val outline = form.createOutline(size, layoutDirection, this)
            val ecke = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: (size.minDimension / 2)
            if (glas && brechen && quelle != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                quelle.takt // mit jeder neuen Aufnahme der Quelle neu zeichnen
                val dx = stand[0] - quelle.lage.x
                val dy = stand[1] - quelle.lage.y
                ausschnitt.record(IntSize(w, h)) {
                    translate(-dx, -dy) { drawLayer(quelle.ebene) }
                }
                val sat = LiGlas.debugSaettigung
                if (zustand.effektFuer(w, h, ecke, sat, frostPx)) {
                    ausschnitt.renderEffect = linsenEffekt(pinsel, context, w, h, ecke, sat, frostPx).asComposeRenderEffect()
                }
                drawLayer(ausschnitt)
            }
            if (zustand.dekoFuer(w, h, ecke, toenung)) {
                deko.compositingStrategy = CompositingStrategy.Offscreen
                deko.record(IntSize(w, h)) {
                    drawIntoCanvas { canvas ->
                        val n = canvas.nativeCanvas
                        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
                        val pfad = Path().apply { addRoundRect(rect, ecke, ecke, Path.Direction.CW) }
                        n.drawPath(pfad, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = toenung })
                        if (glas && n.isHardwareAccelerated) {
                            n.drawPath(pfad, pinsel.kante(context, rect, ecke, 1f, dunkel))
                            n.drawPath(pfad, pinsel.rand(context, 1f, dunkel))
                        }
                    }
                }
            }
            drawLayer(deko)
            drawContent()
        }
}

private class GlasZustand {
    private var effekt = floatArrayOf(-1f, -1f, -1f, -2f, -1f)
    private var deko = floatArrayOf(-1f, -1f, -1f, -1f)

    fun effektFuer(w: Int, h: Int, ecke: Float, sat: Float, frost: Float = 0f): Boolean {
        if (effekt[0] == w.toFloat() && effekt[1] == h.toFloat() && effekt[2] == ecke && effekt[3] == sat &&
            effekt[4] == frost) return false
        effekt = floatArrayOf(w.toFloat(), h.toFloat(), ecke, sat, frost)
        return true
    }

    fun dekoFuer(w: Int, h: Int, ecke: Float, toenung: Int): Boolean {
        if (deko[0] == w.toFloat() && deko[1] == h.toFloat() && deko[2] == ecke && deko[3] == toenung.toFloat()) return false
        deko = floatArrayOf(w.toFloat(), h.toFloat(), ecke, toenung.toFloat())
        return true
    }
}

// Platzhalter für den Eingang „inhalt“ – den setzt der RenderEffect mit dem Inhalt der Ebene
private val leer: Shader by lazy {
    BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.DECAL, Shader.TileMode.DECAL)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun linsenEffekt(pinsel: LiGlas.Pinsel, context: android.content.Context, w: Int, h: Int, ecke: Float, sat: Float, frostPx: Float = 0f): RenderEffect {
    // die LiGlas-Linse wie in LiLaunch, ohne Rand-Frost und Farbsaum (bewegtes Bild, eine Abtastung je Punkt)
    // Frost in der Linse selbst (ein Durchgang); als eigene Unschärfe-Ebene davor zu teuer (LiMap 0.1.6)
    val shader = pinsel.linse(context, leer, RectF(0f, 0f, w.toFloat(), h.toFloat()), ecke, einfach = true, grundFrostPx = frostPx)
    val linse = RenderEffect.createRuntimeShaderEffect(shader as android.graphics.RuntimeShader, "inhalt")
    // Messschalter LiGlas.debugSaettigung (wie --ef glassat in LiLaunch), Kandidat Kyant ×1,5 [LiGlas.SAETTIGUNG_KYANT];
    // < 0 = ohne. Je Bildpunkt, daher gleich, ob vor oder nach der Linse.
    if (sat < 0f || sat == 1f) return linse
    return RenderEffect.createColorFilterEffect(
        android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(sat) }), linse,
    )
}

/**
 * Glasfläche über [quelle] mit Kyants Optik ([LiGlasKyant], Olaf 23.10.: Kyant „näher am original“): Schatten,
 * Ausschnitt mit Sättigung, Unschärfe und Brechung, darüber [toenung] (ARGB), der Inhalt und zuletzt der Glanz.
 * Aufbau wie Kyants drawBackdrop: Fläche in einer Ebene mit Umriss-Clip (kein clipPath auf dem Canvas), Schatten
 * und Glanz je in einer eigenen Ebene, nur bei geänderter Größe oder geänderten Werten neu aufgenommen
 * (Michelle 23.10., 0.1.2: GPU 13–14 ms gegen Kyants 7 ms).
 * Unter Android 13 oder ohne Unschärfe ([LiMaterialRegel]): nur die Tönung.
 */
fun Modifier.liGlasKyant(
    quelle: LiGlasQuelle?,
    form: Shape,
    werte: LiGlasKyant.Werte = LiGlasKyant.KLEIN,
    toenung: Int = 0,
): Modifier = composed {
    val context = LocalContext.current
    val glas = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && LiMaterialRegel.unschaerfeMoeglich(context)
    val grafik = LocalGraphicsContext.current
    val ausschnitt = remember { grafik.createGraphicsLayer() }
    val schatten = remember { grafik.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen } }
    val glanz = remember { grafik.createGraphicsLayer() }
    DisposableEffect(Unit) {
        onDispose {
            grafik.releaseGraphicsLayer(ausschnitt)
            grafik.releaseGraphicsLayer(schatten)
            grafik.releaseGraphicsLayer(glanz)
        }
    }
    val stand = remember { floatArrayOf(0f, 0f) }
    val kyant = remember { LiGlasKyant(context.resources.displayMetrics.density) }
    // zuletzt aufgenommen für: Effekt, Schatten, Glanz (Größe, Ecke, Werte)
    val zustand = remember { arrayOfNulls<Any>(3) }
    val umriss = remember { Path() }
    val toenPinsel = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    fun ecke(d: androidx.compose.ui.graphics.drawscope.DrawScope): Float {
        val outline = form.createOutline(d.size, d.layoutDirection, d)
        return (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: (d.size.minDimension / 2)
    }
    fun umrissFuer(w: Float, h: Float, ecke: Float): Path {
        umriss.rewind()
        umriss.addRoundRect(RectF(0f, 0f, w, h), ecke, ecke, Path.Direction.CW)
        return umriss
    }
    this
        // Schatten außen, hinter allem (Kyant ShadowElement)
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (glas && w > 0f && h > 0f && werte.schattenDp > 0f && werte.schattenAlpha > 0f) {
                val e = ecke(this)
                val r = werte.schattenDp * density
                val schluessel = listOf(w, h, e, werte.schattenDp, werte.schattenAlpha)
                if (zustand[1] != schluessel) {
                    zustand[1] = schluessel
                    schatten.record(IntSize((w + r * 4f).toInt() + 1, (h + r * 4f + r / 6f).toInt() + 1)) {
                        translate(r * 2f, r * 2f) {
                            drawIntoCanvas { kyant.schattenZeichnen(it.nativeCanvas, umrissFuer(w, h, e), w, h, werte, eigeneEbene = false) }
                        }
                    }
                    schatten.topLeft = androidx.compose.ui.unit.IntOffset((-r * 2f).toInt(), (-r * 2f).toInt())
                }
                drawLayer(schatten)
            }
            drawContent()
        }
        // Glanz über allem (Kyant HighlightElement)
        .drawWithContent {
            drawContent()
            val w = size.width
            val h = size.height
            if (glas && w > 0f && h > 0f && werte.glanzDp > 0f && werte.glanzAlpha > 0f) {
                val e = ecke(this)
                val schluessel = listOf(w, h, e, werte.glanzDp, werte.glanzStaerke, werte.glanzWinkel, werte.glanzAbfall)
                if (zustand[2] != schluessel) {
                    zustand[2] = schluessel
                    glanz.record(IntSize(w.toInt() + 2, h.toInt() + 2)) {
                        translate(1f, 1f) {
                            drawIntoCanvas { kyant.glanzLinieZeichnen(it.nativeCanvas, umrissFuer(w, h, e), w, h, e, werte) }
                        }
                    }
                    glanz.topLeft = androidx.compose.ui.unit.IntOffset(-1, -1)
                    glanz.blendMode = androidx.compose.ui.graphics.BlendMode.Plus
                }
                glanz.alpha = werte.glanzAlpha
                drawLayer(glanz)
            }
        }
        // Fläche in eigener Ebene, an der Form beschnitten (Kyant: placeWithLayer clip + Offscreen)
        .graphicsLayer {
            clip = true
            shape = form
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
        }
        .onGloballyPositioned { val p = it.positionInWindow(); stand[0] = p.x; stand[1] = p.y }
        .drawWithContent {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@drawWithContent drawContent()
            if (glas && quelle != null) {
                quelle.takt // mit jeder neuen Aufnahme der Quelle neu zeichnen
                val e = ecke(this)
                val p = kyant.polsterPx(werte).toInt()
                val dx = stand[0] - quelle.lage.x
                val dy = stand[1] - quelle.lage.y
                ausschnitt.record(IntSize(w.toInt() + p * 2, h.toInt() + p * 2)) {
                    translate(p - dx, p - dy) { drawLayer(quelle.ebene) }
                }
                ausschnitt.topLeft = androidx.compose.ui.unit.IntOffset(-p, -p)
                val schluessel = listOf(w, h, e, werte)
                if (zustand[0] != schluessel) {
                    zustand[0] = schluessel
                    ausschnitt.renderEffect = kyant.effekt(w, h, e, werte)?.asComposeRenderEffect()
                }
                drawLayer(ausschnitt)
            }
            if (toenung ushr 24 != 0) {
                toenPinsel.color = toenung
                drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, w, h, toenPinsel) }
            }
            drawContent()
        }
}
