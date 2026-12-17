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

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Eine Seite, solange sie zu sehen ist. [lage] in Breiten: 0 = an ihrem Platz, 1 = rechts draußen. Die Lage läuft
 * an einer [LiBewegung.FederWert] im eigenen Bildtakt (nicht `animateTo`), damit sie schon in dem Bild in Bewegung
 * ist, das die Seite bringt, und jede neue Eingabe aus Lage und Tempo des Augenblicks weiterläuft.
 */
private class Schicht<K>(val schluessel: String, seite: K, lage: Float, deckkraft: Float, val blenden: Boolean) {
    var seite by mutableStateOf(seite)
    val lage = mutableFloatStateOf(lage)
    /** Breiten je Sekunde. */
    var tempo = 0f
    val deckkraft = Animatable(deckkraft)
    var geht by mutableStateOf(false)
    var laeuft by mutableStateOf(false)
    var fahrt: Job? = null
    val ruht: Boolean get() = !geht && !laeuft && lage.floatValue == 0f && deckkraft.value == 1f && !deckkraft.isRunning
}

/** So nah am Ziel ruht eine Seite (in Breiten, ≈ 0,2 px): kein Sprung am Ende. */
private const val SCHWELLE = 0.0005f
/** Ein Bild bei 60 Hz: so weit ist die Feder im Bild der Änderung schon gelaufen. */
private const val BILD = 1f / 60f

/** Eine Feder im Voraus um [dt] gerechnet: (Lage, Tempo). */
private fun vorab(feder: LiBewegung.Feder, von: Float, ziel: Float, tempo: Float, dt: Float): Pair<Float, Float> {
    val f = LiBewegung.FederWert(feder, von, SCHWELLE).also { it.ziel = ziel; it.tempo = tempo }
    f.schritt(dt)
    return f.wert to f.tempo
}

/** Fährt die Lage an der [feder] zum [ziel], Bild für Bild; das erste Bild rückt um [BILD] vor. */
private fun <K> Schicht<K>.fahre(scope: CoroutineScope, feder: LiBewegung.Feder, ziel: Float, start: Float, danach: () -> Unit = {}) {
    fahrt?.cancel()
    val f = LiBewegung.FederWert(feder, lage.floatValue, SCHWELLE).also { it.ziel = ziel; it.tempo = start }
    laeuft = true
    fahrt = scope.launch {
        var zuletzt = -1L
        while (!f.ruht) {
            withFrameNanos { t ->
                f.schritt(if (zuletzt < 0) BILD else ((t - zuletzt) / 1e9f).coerceIn(0f, LiBewegung.MAX_SCHRITT_SEK))
                zuletzt = t
            }
            lage.floatValue = f.wert
            tempo = f.tempo
        }
        lage.floatValue = ziel
        tempo = 0f
        laeuft = false
        danach()
    }
}

/**
 * Seitenstapel wie iOS 27 (f97a1bd3, gemessen von Michelle, Konzept A.2): Weiter schiebt die neue Seite von rechts
 * herein ([LiBewegung.SEITE_WEITER], startet sofort schnell), die Seite darunter gleitet 30 % mit und wird dunkler;
 * Zurück genau umgekehrt. Zurückwischen (Android-Geste vom linken Rand) folgt dem Finger 1:1, Loslassen übernimmt
 * seine Geschwindigkeit, Abbrechen federt mit [LiBewegung.SEITE_ABGEBROCHEN] zurück. Unterbrechbar: Zurück mitten im
 * Hereinschieben dreht aus der augenblicklichen Lage und Geschwindigkeit um.
 *
 * [seiten] von unten nach oben, [schluessel] je Seite eindeutig und gleich bleibend (Zustand wie Scrolllage bleibt
 * je Schlüssel erhalten, solange die Seite im Stapel ist). [zurueck] kürzt den Stapel um eine Seite; jede andere
 * Änderung von [seiten] (Knopf, Taste, Programm) bewegt sich ebenso. [ueberblenden]: Seiten auf gleicher Ebene
 * (z. B. Suche) blenden nur über. Bei „Animationen entfernen“ blendet alles über. [flaeche] liegt unter jeder Seite.
 */
@Composable
fun <K : Any> LiSeitenstapel(
    seiten: List<K>,
    schluessel: (K) -> String,
    zurueck: () -> Unit,
    modifier: Modifier = Modifier,
    zurueckErlaubt: Boolean = true,
    flaeche: Color = Color.Transparent,
    ueberblenden: (K) -> Boolean = { false },
    inhalt: @Composable (K) -> Unit,
) {
    val reduziert = remember { LiBewegung.reduziert() }
    val scope = rememberCoroutineScope()
    val gespeichert = rememberSaveableStateHolder()
    val schichten = remember { mutableStateListOf(*seiten.map { Schicht(schluessel(it), it, 0f, 1f, ueberblenden(it)) }.toTypedArray()) }
    val breite = remember { floatArrayOf(0f) }
    // Geschwindigkeit des Fingers beim Loslassen (Breiten/s), für die Seite, die gleich geht
    val wischTempo = remember { floatArrayOf(Float.NaN) }
    // Bewegungen starten erst, wenn das Bild mit der Änderung steht
    val starten = remember { mutableListOf<() -> Unit>() }

    fun herein(s: Schicht<K>) {
        if (reduziert || s.blenden) starten += { scope.launch { s.deckkraft.animateTo(1f, tween(LiBewegung.UEBERBLENDEN_MS)) } }
        else starten += { s.fahre(scope, LiBewegung.SEITE_WEITER, 0f, s.tempo) }
    }

    fun hinaus(s: Schicht<K>) {
        s.geht = true
        val wisch = wischTempo[0].also { wischTempo[0] = Float.NaN }
        val fertig = {
            schichten.remove(s)
            if (schichten.none { it.schluessel == s.schluessel }) gespeichert.removeState(s.schluessel)
        }
        if (reduziert || s.blenden) {
            starten += { scope.launch { s.deckkraft.animateTo(0f, tween(LiBewegung.UEBERBLENDEN_MS)); fertig() } }
            return
        }
        val tempo = when {
            !wisch.isNaN() -> wisch
            s.laeuft -> s.tempo
            else -> LiBewegung.SEITE_ZURUECK_START
        }
        s.fahrt?.cancel()
        // schon im Bild der Änderung ein Stück unterwegs
        val (lage, v) = vorab(LiBewegung.SEITE_ZURUECK, s.lage.floatValue, 1f, tempo, BILD)
        s.lage.floatValue = lage
        s.tempo = v
        starten += { s.fahre(scope, LiBewegung.SEITE_ZURUECK, 1f, s.tempo, fertig) }
    }

    // Abgleich gleich in der Komposition: die neue Seite steht schon in diesem Bild (ein LaunchedEffect käme erst im
    // nächsten, die Bewegung erst im übernächsten).
    val neu = seiten.map(schluessel)
    val bekannt = remember { arrayOf(neu) }
    if (bekannt[0] != neu) {
        bekannt[0] = neu
        val bleibend = schichten.filter { !it.geht }
        var p = 0
        while (p < bleibend.size && p < neu.size && bleibend[p].schluessel == neu[p]) p++
        val alt = bleibend.drop(p)
        val dazu = seiten.drop(p)
        if (alt.isNotEmpty() || dazu.isNotEmpty()) {
            // dieselbe Seite darf nicht zweimal im Bild sein (ihr Zustand hängt am Schlüssel)
            schichten.removeAll { s -> s.geht && dazu.any { schluessel(it) == s.schluessel } }
            if (alt.isEmpty() || dazu.size > alt.size) {
                // Weiter: was nicht mehr gilt, geht sofort; nur die oberste neue Seite schiebt sich herein
                alt.forEach { it.fahrt?.cancel(); schichten.remove(it) }
                dazu.forEachIndexed { i, k ->
                    val oben = i == dazu.lastIndex
                    val blenden = ueberblenden(k)
                    val schieben = oben && !reduziert && !blenden
                    val (lage, v) = if (schieben) vorab(LiBewegung.SEITE_WEITER, 1f, 0f, -LiBewegung.SEITE_WEITER_START, BILD) else 0f to 0f
                    val schicht = Schicht(schluessel(k), k, lage, if (oben && !schieben) 0f else 1f, blenden)
                    schicht.tempo = v
                    if (schieben) schicht.laeuft = true
                    schichten.add(schicht)
                    if (oben) herein(schicht)
                }
            } else {
                // Zurück: die neuen Seiten liegen schon ruhend darunter, die oberste alte geht nach rechts hinaus
                val stelle = schichten.indexOf(alt.first())
                dazu.forEachIndexed { i, k -> schichten.add(stelle + i, Schicht(schluessel(k), k, 0f, 1f, ueberblenden(k))) }
                alt.dropLast(1).forEach { it.fahrt?.cancel(); schichten.remove(it) }
                hinaus(alt.last())
            }
        }
    }
    SideEffect {
        val jetzt = starten.toList()
        starten.clear()
        jetzt.forEach { it() }
    }

    PredictiveBackHandler(enabled = zurueckErlaubt && schichten.count { !it.geht } > 1) { fortschritt ->
        val oben = schichten.lastOrNull { !it.geht } ?: return@PredictiveBackHandler
        val wisch = !reduziert && !oben.blenden
        var start = Float.NaN
        val zeiten = ArrayDeque<Pair<Long, Float>>()
        fun tempo(): Float {
            val (t1, a1) = zeiten.lastOrNull() ?: return 0f
            val (t0, a0) = zeiten.firstOrNull { t1 - it.first <= 80_000_000L } ?: return 0f
            return if (t1 > t0) (a1 - a0) / ((t1 - t0) / 1e9f) else 0f
        }
        try {
            fortschritt.collect { e ->
                if (!wisch) return@collect
                if (start.isNaN()) {
                    start = e.touchX
                    oben.fahrt?.cancel()
                    oben.laeuft = true   // die Seite darunter muss mit ins Bild
                }
                // vom linken Rand 1:1 mit dem Finger, vom rechten Rand nach Androids Fortschritt
                val a = if (e.swipeEdge == BackEventCompat.EDGE_LEFT && breite[0] > 0f) ((e.touchX - start) / breite[0]).coerceIn(0f, 1f)
                else e.progress
                oben.lage.floatValue = a
                zeiten.addLast(System.nanoTime() to a)
                while (zeiten.size > 2 && zeiten.last().first - zeiten.first().first > 120_000_000L) zeiten.removeFirst()
            }
            if (zeiten.isNotEmpty()) wischTempo[0] = tempo().coerceAtLeast(0f)
            zurueck()
        } catch (e: CancellationException) {
            if (wisch) oben.fahre(scope, LiBewegung.SEITE_ABGEBROCHEN, 0f, tempo())
            throw e
        }
    }

    // Eine Seite mit gleichem Schlüssel kann neue Daten tragen (z. B. der Suchtext): immer die aktuelle zeigen,
    // nur eine gehende behält ihre letzte.
    val aktuell = seiten.associateBy(schluessel)
    SideEffect { schichten.forEach { s -> if (!s.geht) aktuell[s.schluessel]?.let { if (it !== s.seite) s.seite = it } } }
    // Nur sichtbare Seiten sind komponiert: die oberste ruhende und was über ihr in Bewegung ist.
    val ab by remember { derivedStateOf { (schichten.indexOfLast { it.ruht }).coerceAtLeast(0) } }
    Box(modifier.fillMaxSize().onSizeChanged { breite[0] = it.width.toFloat() }) {
        // LiCut 8004767c (Michelle 0.90.3): die Schleife läuft über ALLE Schichten mit festem Schlüssel; verdeckte lassen
        // nur ihren Inhalt weg. Begann sie bei [ab], rückte die oberste Seite beim Zur-Ruhe-Kommen an eine andere
        // Stelle und wurde einmal ab- und wieder aufgebaut (Editor zweimal aufgebaut).
        for (i in 0..schichten.lastIndex) {
            val s = schichten.getOrNull(i) ?: continue
            val ueber = schichten.getOrNull(i + 1)
            val bedient = s === schichten.lastOrNull { !it.geht }
            key(s) {
                if (i >= ab) Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            // die Seite darüber deckt zu 1 − lage: so weit gleitet diese mit nach links
                            val bedeckt = if (ueber == null || reduziert || ueber.blenden) 0f else 1f - ueber.lage.floatValue
                            translationX = size.width * (s.lage.floatValue - LiBewegung.SEITE_MITGLEITEN * bedeckt)
                            alpha = s.deckkraft.value
                        }
                        .background(flaeche)
                        .drawWithContent {
                            drawContent()
                            val bedeckt = if (ueber == null || reduziert || ueber.blenden) 0f else (1f - ueber.lage.floatValue).coerceIn(0f, 1f)
                            if (bedeckt > 0f) drawRect(Color.Black.copy(alpha = LiBewegung.SEITE_ABDUNKELN * bedeckt))
                        }
                ) {
                    gespeichert.SaveableStateProvider(s.schluessel) { inhalt(if (s.geht) s.seite else aktuell[s.schluessel] ?: s.seite) }
                    // Nur die oberste bleibende Seite nimmt Berührungen an (iOS: was darunter durchscheint, ruht)
                    if (!bedient) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                    })
                }
            }
        }
    }
}
