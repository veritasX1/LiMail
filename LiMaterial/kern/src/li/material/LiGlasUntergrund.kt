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

import android.graphics.RectF
import li.material.LiBewegung.FederWert

/**
 * Glas passt sich dem Untergrund an wie UIKit in iOS 26.5 (LiLaunch 64408216, Olaf 23.10.): Es liest die mittlere
 * Helligkeit (Rec. 709) des Untergrunds, schaltet mit Hysterese zwischen hellem und dunklem Erscheinungsbild, und
 * seine Farbwerte folgen der Helligkeit auf einer kritisch gedämpften 0,5-s-Feder (Ruhepille 0,24 s), Symbole
 * sofort. Werte und Formeln aus der Messung von Liquidum (© 2026 Mohammed AL-Samarraie, MIT,
 * github.com/mohamedalsamrai/liquidum, `appearance.dart`); eigene Umsetzung. Die Brechung selbst bleibt LiGlas
 * mit unserer Eichung nach Olafs Sehtest – hier nur Farbe und Hell/Dunkel.
 *
 * Gebrauch: [messen] mit der Helligkeit aus [messflaeche] (etwa alle 50 ms), [schritt] je Bild, dann [dunkel],
 * [flaeche], [schatten], [flaechenRand], [linsenRand], [pille], [symbol] lesen.
 */
class LiGlasUntergrund(systemDunkel: Boolean = false) {

    var systemDunkel = systemDunkel
        set(wert) {
            if (wert == field) return
            field = wert
            if (!gemessen) { dunkel = wert; einrasten() } else { entscheiden(); zielen() }
        }

    /** Folgt das Erscheinungsbild dem Untergrund? Sonst nur die Farbe, hell/dunkel vom System. */
    var anpassend = true
        set(wert) {
            if (wert == field) return
            field = wert
            if (!gemessen) { dunkel = systemDunkel; einrasten() } else { entscheiden(); zielen() }
        }

    /** Erhöhter Kontrast: helles Glas zu 80 % weiß gefüllt, Schattenfüllung 0,12, Farbanteil 0,8/1,1. */
    var kontrast = false
        set(wert) { if (wert != field) { field = wert; einrasten() } }

    /** Transparenz reduzieren: dazu jede Helligkeit auf 0,9, Farbanteil 0,9/1,1, keine Brechung. */
    var transparenzReduziert = false
        set(wert) { if (wert != field) { field = wert; einrasten() } }

    /** Dunkles Erscheinungsbild? */
    var dunkel = systemDunkel
        private set
    /** Zuletzt gemessene Helligkeit des Untergrunds (0 … 1). */
    var helligkeit = if (systemDunkel) 0f else 1f
        private set
    private var gemessen = false
    private val wartend = ArrayList<Pair<Double, Float>>()
    private var zielenUm = Double.NaN
    private var jetzt = Double.NaN

    // schwarz, weiß, Füllung α, Füllung grau, Schatten, Flächenrand ×3, Linsenrand ×3
    private val glas = List(11) { FederWert(LiBewegung.HELL_DUNKEL, 0f, 1e-4f) }
    private val pillenWerte = List(3) { FederWert(LiBewegung.RUHEPILLE, 0f, 1e-4f) }

    init {
        einrasten()
    }

    /** Neue Messung der Untergrund-Helligkeit. Die erste gilt sofort, spätere nach 50 ms und animiert. */
    fun messen(luma: Float) {
        if (!gemessen) {
            gemessen = true
            helligkeit = luma
            entscheiden()
            einrasten()
            return
        }
        wartend += Double.NaN to luma
    }

    /** Rückt die Federn auf [zeit] (Sekunden) vor; true, solange sich etwas bewegt. */
    fun schritt(zeit: Double): Boolean {
        val dt = if (jetzt.isNaN()) 0f else (zeit - jetzt).toFloat().coerceIn(0f, 0.1f)
        jetzt = zeit
        for (i in wartend.indices) if (wartend[i].first.isNaN()) wartend[i] = (zeit + VERZUG) to wartend[i].second
        while (wartend.isNotEmpty() && wartend.first().first <= zeit) {
            helligkeit = wartend.removeAt(0).second
            entscheiden()
            // die Symbole schalten sofort, das Glas ein Bild später
            zielenUm = zeit + GLAS_VERZUG
        }
        if (!zielenUm.isNaN() && zeit >= zielenUm) {
            zielenUm = Double.NaN
            zielen()
        }
        var bewegt = wartend.isNotEmpty() || !zielenUm.isNaN()
        for (f in glas + pillenWerte) {
            f.schritt(dt)
            bewegt = bewegt || !f.ruht
        }
        return bewegt
    }

    private fun entscheiden() {
        if (!anpassend) {
            dunkel = systemDunkel
            return
        }
        val zuDunkel = if (systemDunkel) ZU_DUNKEL_IM_DUNKELMODUS else ZU_DUNKEL
        val zuHell = if (systemDunkel) ZU_HELL_IM_DUNKELMODUS else ZU_HELL
        if (dunkel && helligkeit > zuHell) dunkel = false
        else if (!dunkel && helligkeit < zuDunkel) dunkel = true
    }

    // Die Glaswerte folgen der Helligkeit in 1/32-Stufen (UIKit rundet)
    private val gestuft: Float get() = Math.round(helligkeit * 32f) / 32f
    private val gefuellt: Boolean get() = (kontrast || transparenzReduziert) && !dunkel

    private fun ziele(): FloatArray {
        val l = gestuft
        val tr = transparenzReduziert && !dunkel
        return floatArrayOf(
            if (tr) 0.9f else schwarz(l),
            if (tr) 0.9f else weiss(l, dunkel),
            if (gefuellt) 1f - 0.2f * (1f - fuellAlpha(l, dunkel)) else fuellAlpha(l, dunkel),
            if (dunkel) 0f else 1f,
            if (gefuellt) 0.46875f * (0.093f + 0.966f * 0.12f) else schattenStaerke(l, dunkel),
            *(if (dunkel) FLAECHENRAND_DUNKEL else FLAECHENRAND_HELL),
            *(if (dunkel) LINSENRAND_DUNKEL else LINSENRAND_HELL),
        )
    }

    private fun zielen() {
        ziele().forEachIndexed { i, w -> glas[i].ziel = w }
        (if (dunkel) PILLE_DUNKEL else PILLE_HELL).forEachIndexed { i, w -> pillenWerte[i].ziel = w }
    }

    private fun einrasten() {
        ziele().forEachIndexed { i, w -> glas[i].setze(w) }
        (if (dunkel) PILLE_DUNKEL else PILLE_HELL).forEachIndexed { i, w -> pillenWerte[i].setze(w) }
    }

    /** Farbanteil der Fläche: 1, weniger bei Kontrast oder reduzierter Transparenz. */
    val farbanteil: Float get() = if (transparenzReduziert) 0.9f / 1.1f else if (kontrast) 0.8f / 1.1f else 1f
    /** Brechungsstärke: keine bei reduzierter Transparenz. */
    val brechung: Float get() = if (transparenzReduziert) 0f else 1f

    /**
     * Farbmatrix der Fläche: Helligkeit von [schwarz, weiß] gestreckt, Farbe behalten, dann Füllung (α, grau 0/1)
     * darüber, alles unter dem SDR-Halteton 0,97.
     */
    val flaeche: FloatArray get() = floatArrayOf(glas[0].wert, glas[1].wert, glas[2].wert, glas[3].wert)
    /** Schattenstärke der Fläche (außen: Untergrund × 1 − Stärke · Gaußkante). */
    val schatten: Float get() = glas[4].wert
    /** Farbmatrix des Rands (Farbverstärkung, Helligkeitsgewicht, Anhebung): unten → v (c − L) + w L + a. */
    val flaechenRand: FloatArray get() = floatArrayOf(glas[5].wert, glas[6].wert, glas[7].wert)
    val linsenRand: FloatArray get() = floatArrayOf(glas[8].wert, glas[9].wert, glas[10].wert)
    /** Farbmatrix der Ruhepille, ebenso. */
    val pille: FloatArray get() = floatArrayOf(pillenWerte[0].wert, pillenWerte[1].wert, pillenWerte[2].wert)
    /** Normale Symbole und Beschriftungen: Helligkeitsgewicht und Anhebung über dem Glas. */
    val symbol: FloatArray get() = if (dunkel) SYMBOL_DUNKEL else SYMBOL_HELL

    companion object {
        // Schwellen der Helligkeit: helles System dunkel unter 0,210, hell über 0,492; dunkles 0,584 / 0,867
        const val ZU_DUNKEL = 0.210f
        const val ZU_HELL = 0.492f
        const val ZU_DUNKEL_IM_DUNKELMODUS = 0.584f
        const val ZU_HELL_IM_DUNKELMODUS = 0.867f
        /** UIKit reagiert 50–90 ms nach einer Änderung dahinter. */
        private const val VERZUG = 0.05
        private const val GLAS_VERZUG = 1.0 / 60

        fun schwarz(l: Float): Float = (1.032f * l - 0.15f).coerceIn(0.1f, 0.85f)
        fun weiss(l: Float, dunkel: Boolean): Float = (1.032f * l - 0.15f + 0.6f).coerceIn(0f, if (dunkel) 0.9f else 1.03f)
        fun fuellAlpha(l: Float, dunkel: Boolean): Float =
            if (dunkel) (0.25f + 0.367f * l).coerceIn(0.25f, 0.5f) else (0.75f - 0.517f * l).coerceIn(0.25f, 0.6f)

        /** Schatten: Deckkraft · (0,093 + 0,966 Füllung); hell 0,46875 mit schwarzer Füllung 0,3, über Hellem weniger. */
        fun schattenStaerke(l: Float, dunkel: Boolean): Float {
            if (dunkel) return 0.38125f * 0.093f
            val fuellung = if (l > 0.935f) 0.05f else 0.3f - 0.224f * (l - 0.385f).coerceIn(0f, 1f)
            return 0.46875f * (0.093f + 0.966f * fuellung)
        }

        private val FLAECHENRAND_HELL = floatArrayOf(1.5f, 0.1f, 0.9f)
        private val FLAECHENRAND_DUNKEL = floatArrayOf(3.0f, 1.35f, 0.15f)
        private val LINSENRAND_HELL = floatArrayOf(1.5f, 0.4374f, 1.125f)
        private val LINSENRAND_DUNKEL = floatArrayOf(1.5f, 0.5f, 0.75f)
        private val PILLE_HELL = floatArrayOf(1.2f, 1.1294f, -0.2f)
        private val PILLE_DUNKEL = floatArrayOf(1.116f, 0.958f, 0.135f)
        private val SYMBOL_HELL = floatArrayOf(0.1f, 0f)
        private val SYMBOL_DUNKEL = floatArrayOf(0.05f, 0.95f)

        /**
         * Wo UIKit den Untergrund liest: um die Leiste, 21 dp zu den Seiten und nach unten, 12,4 dp nach oben (bei
         * einer Leiste 21 dp vom Bildschirmrand).
         */
        fun messflaeche(leiste: RectF, aus: RectF = RectF()): RectF {
            aus.set(leiste.left - 21f, leiste.top - 12.4f, leiste.right + 21f, leiste.bottom + 21f)
            return aus
        }

        /** Rec.-709-Helligkeit eines sRGB-Farbwerts (0 … 1 je Kanal). */
        fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}
