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
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Wie etwas über der Seite erscheint (f97a1bd3, Konzept A.2). */
enum class LiAuftrittArt {
    /** Von unten herein, nach unten hinaus; der Hintergrund dunkelt im selben Takt. */
    BLATT,
    /** iOS 27: keine Größenänderung, blendet an Ort und Stelle ein; der Hintergrund dunkelt vorher und länger. */
    DIALOG,
    /** Wächst aus dem Knopf, der es öffnete, und schrumpft dorthin zurück ([liMenueFlaeche], [LiMenueAmKnopf]). */
    MENUE,
    /** Kachel oder Anhang → Vollansicht: zoomt aus der angetippten Stelle auf und zurück ([liZoomFlaeche], Apple W24). */
    ZOOM,
}

/** Stand eines erscheinenden Elements: [vorn] = Fläche (0 weg, 1 da), [hinten] = Abdunkelung (0 … 1). */
class LiAuftritt internal constructor(val art: LiAuftrittArt, val reduziert: Boolean,
                                      /** Wo der Finger zuletzt aufsetzte, als es erschien (Menü). */ val ursprung: Offset) {
    internal val vorn = Animatable(0f)
    internal val hinten = Animatable(0f)
    /** Weg der Fläche bis unter den Bildschirmrand (px), sobald sie liegt. */
    internal var weg by mutableStateOf(0f)
}

val LocalLiAuftritt = compositionLocalOf<LiAuftritt?> { null }

/**
 * Hält [inhalt] im Bild, solange [wert] nicht null ist, und darüber hinaus, bis er hinaus ist. Darin legen
 * [liAbdunkeln] (der Hintergrund) und [liBlattFlaeche] bzw. [liDialogFlaeche] (die Fläche) die Bewegung an. Während
 * des Hinausgehens nimmt nichts mehr Berührungen an. Bei „Animationen entfernen“ blendet alles nur über.
 */
@Composable
fun <T : Any> LiErscheinen(wert: T?, art: LiAuftrittArt = LiAuftrittArt.BLATT, inhalt: @Composable (T) -> Unit) {
    var zuletzt by remember { mutableStateOf(wert) }
    var auftritt by remember { mutableStateOf<LiAuftritt?>(null) }
    val dichte = LocalDensity.current
    if (wert != null) zuletzt = wert
    val tippStelle = LocalLiTippStelle.current
    if (wert != null && auftritt == null) auftritt = LiAuftritt(art, LiBewegung.reduziert(), tippStelle.stelle)
    val a = auftritt ?: return
    val gezeigt = zuletzt ?: return
    LaunchedEffect(a, wert != null) {
        if (wert != null) herein(a) else {
            hinaus(a, with(dichte) { LiBewegung.BLATT_SCHLIESSEN_START * density })
            auftritt = null
            zuletzt = null
        }
    }
    CompositionLocalProvider(LocalLiAuftritt provides a) {
        Box(Modifier.fillMaxSize()) {
            inhalt(gezeigt)
            if (wert == null) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            })
        }
    }
}

/** Dasselbe für ein Element, das nur an oder aus ist. */
@Composable
fun LiErscheinen(sichtbar: Boolean, art: LiAuftrittArt = LiAuftrittArt.BLATT, inhalt: @Composable () -> Unit) =
    LiErscheinen(if (sichtbar) Unit else null, art) { inhalt() }

/**
 * Eine Feder im eigenen Bildtakt wie im Seitenstapel: rückt je Bild höchstens [LiBewegung.MAX_SCHRITT_SEK] vor, damit ein
 * langes Bild (das Blatt wird gebaut) keine Bewegung verschluckt. Weiter aus Wert und Tempo des Augenblicks.
 */
private suspend fun Animatable<Float, *>.feder(feder: LiBewegung.Feder, ziel: Float, start: Float = velocity) {
    val f = LiBewegung.FederWert(feder, value, 0.001f).also { it.ziel = ziel; it.tempo = start }
    var zuletzt = -1L
    while (!f.ruht) {
        val dt = withFrameNanos { t -> (if (zuletzt < 0) 1f / 60f else ((t - zuletzt) / 1e9f).coerceIn(0f, LiBewegung.MAX_SCHRITT_SEK)).also { zuletzt = t } }
        android.os.Trace.beginSection("Li:feder")
        f.schritt(dt)
        snapTo(f.wert)
        android.os.Trace.endSection()
    }
    snapTo(ziel)
}

/** Abdunkeln hinter dem Dialog: schnell los, langsam aus ([LiBewegung.DIALOG_ABKLINGEN]). */
private val Abklingen = Easing { p ->
    val k = LiBewegung.DIALOG_ABKLINGEN
    (1f - kotlin.math.exp(-k * p)) / (1f - kotlin.math.exp(-k))
}

private suspend fun herein(a: LiAuftritt) = coroutineScope {
    when {
        a.reduziert -> {
            launch { a.hinten.animateTo(1f, tween(LiBewegung.UEBERBLENDEN_MS)) }
            a.vorn.animateTo(1f, tween(LiBewegung.UEBERBLENDEN_MS))
        }
        a.art == LiAuftrittArt.DIALOG -> {
            launch { a.hinten.animateTo(1f, tween(LiBewegung.DIALOG_HINTERGRUND_EIN_MS, easing = Abklingen)) }
            delay(LiBewegung.DIALOG_VORLAUF_MS.toLong())
            a.vorn.animateTo(1f, tween(LiBewegung.DIALOG_EIN_MS, easing = LinearEasing))
        }
        a.art == LiAuftrittArt.MENUE -> a.vorn.feder(LiBewegung.KNAPP, 1f)
        a.art == LiAuftrittArt.ZOOM -> a.vorn.feder(LiBewegung.GLATT, 1f)
        else -> a.vorn.feder(LiBewegung.BLATT_OEFFNEN, 1f)
    }
}

private suspend fun hinaus(a: LiAuftritt, startPx: Float) = coroutineScope {
    when {
        a.reduziert -> {
            launch { a.hinten.animateTo(0f, tween(LiBewegung.UEBERBLENDEN_MS)) }
            a.vorn.animateTo(0f, tween(LiBewegung.UEBERBLENDEN_MS))
        }
        a.art == LiAuftrittArt.DIALOG -> {
            launch { a.hinten.animateTo(0f, tween(LiBewegung.DIALOG_HINTERGRUND_AUS_MS, easing = Abklingen)) }
            a.vorn.animateTo(0f, tween(LiBewegung.DIALOG_AUS_MS, easing = LinearEasing))
        }
        a.art == LiAuftrittArt.MENUE -> a.vorn.feder(LiBewegung.KNAPP, 0f)
        a.art == LiAuftrittArt.ZOOM -> a.vorn.feder(LiBewegung.GLATT, 0f)
        // startet sofort schnell (≈ 4500 pt/s) – in Anteilen des Wegs der Fläche
        else -> a.vorn.feder(LiBewegung.BLATT_SCHLIESSEN, 0f, if (a.weg > 0f) -startPx / a.weg else -8f)
    }
    if (a.hinten.isRunning) a.hinten.animateTo(0f)
}

/** Abdunkelung hinter dem Element, in [farbe] (statt `background`): folgt dem Erscheinen. */
fun Modifier.liAbdunkeln(farbe: Color): Modifier = composedAuftritt { a ->
    drawBehind {
        val anteil = when {
            a == null -> 1f
            a.art != LiAuftrittArt.DIALOG && !a.reduziert -> a.vorn.value.coerceIn(0f, 1f)
            else -> a.hinten.value
        }
        if (anteil > 0f) drawRect(farbe.copy(alpha = farbe.alpha * anteil))
    }
}

/** Die Fläche eines Blatts: gleitet von unten herein und hinaus (bei „Animationen entfernen“: blendet). */
fun Modifier.liBlattFlaeche(): Modifier = composedAuftritt { a ->
    if (a == null) Modifier else Modifier
        .onGloballyPositioned { c -> a.weg = c.findRootCoordinates().size.height - c.boundsInRoot().top }
        .graphicsLayer {
            if (a.reduziert) alpha = a.vorn.value
            else translationY = (1f - a.vorn.value) * (if (a.weg > 0f) a.weg else size.height * 2f)
        }
}

/** Die Fläche eines Dialogs: blendet an Ort und Stelle ein und aus, ohne Größenänderung (iOS 27). */
fun Modifier.liDialogFlaeche(): Modifier = composedAuftritt { a ->
    if (a == null) Modifier else Modifier.graphicsLayer { alpha = a.vorn.value }
}

private fun Modifier.composedAuftritt(teil: (LiAuftritt?) -> Modifier): Modifier =
    composed { teil(LocalLiAuftritt.current) }
