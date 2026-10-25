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

/**
 * Getöntes Glas wie UIKit (iOS 26.5, `UIGlassEffect.tintColor`; LiLaunch 64408216): eine Farbmatrix über dem
 * Glas, die dessen Helligkeit L auf `dunkel + (hell − dunkel) · L` abbildet, mit der Deckkraft der Tönung gemischt.
 * Im hellen Erscheinungsbild ist `hell` die Tönung selbst, `dunkel` eine tiefere, sattere Fassung aus UIKits
 * Messraster ([LiGlasToenungTabelle], Messung Liquidum, MIT), dazwischen tetraedrisch interpoliert. Reine Grautöne
 * behandelt UIKit getrennt: 0,95 des Grau über schwarzem Glas, 0,1 + 0,9 davon über weißem.
 *
 * Die Farbe folgt so dem Inhalt unter dem Glas: über dunklem Grund die tiefe, über hellem die helle Fassung.
 */
class LiGlasToenung private constructor(
    /** Farbe über schwarzem Glas (r, g, b, 0 … 1). */
    val dunkel: FloatArray,
    /** Farbe über weißem Glas. */
    val hell: FloatArray,
    /** Wie stark das getönte Glas über dem einfachen liegt. */
    val alpha: Float,
) {
    /** Farbe der Tönung über Glas der Helligkeit [l] (r, g, b). */
    fun ueber(l: Float, aus: FloatArray = FloatArray(3)): FloatArray {
        for (c in 0..2) aus[c] = dunkel[c] + (hell[c] - dunkel[c]) * l
        return aus
    }

    companion object {
        val KEINE = LiGlasToenung(FloatArray(3), FloatArray(3), 0f)

        /** Tönung aus einer ARGB-Farbe, im hellen oder dunklen Erscheinungsbild. */
        fun aus(argb: Int, dunklesBild: Boolean): LiGlasToenung {
            val a = (argb ushr 24 and 0xFF) / 255f
            if (a == 0f) return KEINE
            val t = floatArrayOf((argb shr 16 and 0xFF) / 255f, (argb shr 8 and 0xFF) / 255f, (argb and 0xFF) / 255f)
            if (t[0] == t[1] && t[1] == t[2]) {
                val v = t[0]
                return LiGlasToenung(floatArrayOf(0.95f * v, 0.95f * v, 0.95f * v), FloatArray(3) { 0.1f + 0.9f * v }, a)
            }
            val tabelle = if (dunklesBild) LiGlasToenungTabelle.DUNKEL else LiGlasToenungTabelle.HELL
            val schritt = if (dunklesBild) 6 else 3
            val v = interpolieren(t, tabelle, schritt)
            return LiGlasToenung(v.copyOfRange(0, 3), if (dunklesBild) v.copyOfRange(3, 6) else t, a)
        }

        /** Farbe unverändert, über schwarzem wie weißem Glas. */
        fun farbe(argb: Int): LiGlasToenung {
            val a = (argb ushr 24 and 0xFF) / 255f
            if (a == 0f) return KEINE
            val t = floatArrayOf((argb shr 16 and 0xFF) / 255f, (argb shr 8 and 0xFF) / 255f, (argb and 0xFF) / 255f)
            return LiGlasToenung(t, t.copyOf(), a)
        }

        private val STUFEN = floatArrayOf(0f, 32 / 255f, 64 / 255f, 96 / 255f, 128 / 255f, 159 / 255f, 191 / 255f, 223 / 255f, 1f)

        // Eintrag (i ≥ j ≥ k) der Tabelle der sortierten Tönungen
        private fun eintrag(i: Int, j: Int, k: Int) = i * (i + 1) * (i + 2) / 6 + j * (j + 1) / 2 + k

        /**
         * Tetraedrische Interpolation über die absteigend sortierten Kanäle: zuerst den Kanal anheben, der am
         * weitesten in seiner Zelle liegt – so ist jede besuchte Ecke selbst sortiert und steht in der Tabelle.
         * Ergebnis in der Kanalfolge der Tönung, je Dreiergruppe.
         */
        private fun interpolieren(t: FloatArray, tabelle: FloatArray, schritt: Int): FloatArray {
            val folge = (0..2).sortedByDescending { t[it] }
            val zelle = IntArray(3)
            val anteil = FloatArray(3)
            for (n in 0..2) {
                val v = t[folge[n]].coerceIn(0f, 1f)
                var i = 0
                while (i < 7 && v > STUFEN[i + 1]) i++
                zelle[n] = i
                anteil[n] = (v - STUFEN[i]) / (STUFEN[i + 1] - STUFEN[i])
            }
            val reihenfolge = (0..2).sortedWith(compareByDescending<Int> { anteil[it] }.thenBy { it })
            val sortiert = FloatArray(schritt)
            fun dazu(ecke: IntArray, gewicht: Float) {
                val bei = eintrag(ecke[0], ecke[1], ecke[2]) * schritt
                for (c in 0 until schritt) sortiert[c] += gewicht * tabelle[bei + c]
            }
            val ecke = zelle.copyOf()
            dazu(ecke, 1 - anteil[reihenfolge[0]])
            for (s in 0..2) {
                ecke[reihenfolge[s]]++
                dazu(ecke, anteil[reihenfolge[s]] - if (s < 2) anteil[reihenfolge[s + 1]] else 0f)
            }
            val aus = FloatArray(schritt)
            for (gruppe in 0 until schritt step 3) for (n in 0..2) aus[gruppe + folge[n]] = sortiert[gruppe + n]
            return aus
        }
    }
}
