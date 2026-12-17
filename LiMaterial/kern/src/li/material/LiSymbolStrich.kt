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
 * Wie dick die Linien eigener Symbole sind – gestaffelt wie SF Symbols in iOS 27, gemeinsam für alle Li-Apps (LiMail
 * e0005801, Olaf 24./25.10.: „die icons sind noch zu dick umrandet … eher feiner“).
 *
 * Gemessen von Michelle am iPhone SE 2 (iOS 27.0.1, Mail): Listensymbol 19×21 pt mit 1,1–1,4 pt Strich, Verfassen 18,5 pt
 * mit 1,6 pt; fetter nur Schließen-× (2,1 pt bei 17 pt) und das + in der An-Zeile. Bezogen auf die Zeichenfläche eines
 * Symbols (die sichtbare Form füllt rund vier Fünftel davon) ergibt das die Anteile unten.
 */
object LiSymbolStrich {
    /** Anteil der Strichstärke an der Kantenlänge der Zeichenfläche. */
    enum class Gewicht(val anteil: Float) {
        DUENN(0.040f),
        REGULAR(0.048f),    // Listen, Leisten – 1,25 dp bei 26 dp
        MEDIUM(0.064f),     // Verfassen, Hauptaktionen – 1,55 dp bei 24 dp
        SEMIBOLD(0.082f),   // Zurück-‹, Chevron, Lupengriff
        FETT(0.115f),       // Schließen-×, + (Apple zeichnet diese kräftiger)
    }

    /** Darunter wird ein Strich auf Handy-Bildschirmen grau statt fein – kleine Symbole bleiben mindestens so dick. */
    const val MIN_DP = 1.0f

    /** Strichstärke in dp für ein Symbol mit [flaecheDp] Kantenlänge. */
    fun dp(flaecheDp: Float, gewicht: Gewicht = Gewicht.REGULAR): Float = maxOf(MIN_DP, flaecheDp * gewicht.anteil)
}
