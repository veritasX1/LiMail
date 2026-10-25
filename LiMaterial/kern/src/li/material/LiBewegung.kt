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

import android.animation.ValueAnimator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Bewegungen von Liquid Glass, gemeinsam für alle Li-Apps (LiLaunch 64408216, Olaf 23.10.: „die animationen ziehen
 * sich durch das ganze system“). Wie bei [LiMaterial] nennt ein Element nur, was es tut (z. B. [ANSCHWELLEN]); die
 * Werte stehen hier, an einer Stelle. Quelle: Michelles Bericht `~/Team/Michelle/licam-animationen.md` –
 * SwiftUI-Federvorgaben aus Apples Doku und die Liquidum-Messung der UIKit-Tableistenlinse iOS 26.5 (MIT). Längen in
 * pt = dp. Ohne Compose, damit auch View-Apps (LiLaunch, LiBoard) die Werte und [FederWert]/[GelFlex] nutzen.
 */
object LiBewegung {

    /**
     * Feder wie Apple: [antwort] in Sekunden (SwiftUI response/duration), [daempfung] = dampingRatio (1 − bounce).
     * Masse 1: Steifigkeit (2π/antwort)², wie Compose `spring(dampingRatio, stiffness)` sie erwartet.
     */
    data class Feder(val antwort: Float, val daempfung: Float) {
        val steifigkeit: Float get() = (2.0 * PI / antwort).let { (it * it).toFloat() }
        /** Dämpfungskonstante c = 2ζ√k (für eigene Rechnung). */
        val reibung: Float get() = (2.0 * daempfung * sqrt(steifigkeit.toDouble())).toFloat()
    }

    // SwiftUI-Vorgaben (Apple-Doku)
    /** `.smooth` / `Spring()`: Rahmen, Breiten, Seitenverhältnis. */
    val GLATT = Feder(0.5f, 1f)
    /** `.snappy`: knappe Morphs, Menü auf/zu. */
    val KNAPP = Feder(0.5f, 0.85f)
    /** `.bouncy`: spielerisch, Kachel → Regler. Über ≈ 0,4 bounce wirkt es laut Apple übertrieben. */
    val FEDERND = Feder(0.5f, 0.7f)
    /** `Animation.default` seit iOS 17 (`withAnimation {}`). */
    val STANDARD = Feder(0.55f, 1f)
    /** `.interactiveSpring()`: dem Finger folgen, wenn nicht 1:1. */
    val INTERAKTIV = Feder(0.15f, 0.86f)

    // Linse (Liquidum, UIKit-Tableiste iOS 26.5)
    /** Linse hebt sich: wird klar und [LINSE_WACHSTUM_DP] größer. */
    val LINSE_HEBEN = Feder(0.25f, 1f)
    /** Gehoben halten nach kurzem Tipp ([LINSE_HALTEN_MS]). */
    val LINSE_HALTEN = Feder(0.5f, 1f)
    /** Linse läuft dem ziehenden Finger nach ([LINSE_NACHLAUF_MS]). */
    val LINSE_NACHLAUF = Feder(0.2618f, 0.75f)
    /** Linse rastet ein (Tipp, Loslassen, Wurf – mit Wurfgeschwindigkeit starten). */
    val LINSE_EINRASTEN = Feder(0.405f, 0.85f)
    /** Fläche schwillt beim Drücken auf [SCHWELLEN_FAKTOR] an (≈ 8 % Überschwingen). */
    val ANSCHWELLEN = Feder(0.27f, 0.625f)
    /** … und beim Loslassen zurück (≈ 9 % Unterschwingen). */
    val ABSCHWELLEN = Feder(0.36f, 0.6f)
    /** Fläche dehnt sich flächentreu zum Finger. */
    val DEHNEN = Feder(0.314f, 1f)
    /** Gel-Flex federt zurück; [FLEX_GLAETTUNG] glättet die Ausgabe. */
    val FLEX = Feder(0.5f, 1f)
    val FLEX_GLAETTUNG = Feder(0.314f, 1.15f)
    /** Licht unter dem Finger: an (oben nach ≤ 0,18 s), aus, Ausbreitung auf Nachbarn. */
    val LICHT_AN = Feder(0.181f, 0.865f)
    val LICHT_AUS = Feder(0.499f, 1f)
    val LICHT_AUSBREITEN = Feder(0.53f, 0.96f)
    /** Glas hell ↔ dunkel je nach Untergrund; Ruhepille. */
    val HELL_DUNKEL = Feder(0.5f, 1f)
    val RUHEPILLE = Feder(0.24f, 1f)
    /** Schatten und Versatz. */
    val SCHATTEN = Feder(0.5f, 0.75f)

    // Seiten, Blätter, Dialoge (f97a1bd3): Michelles iPhone-Messung iOS 27.0.1, 24.10. (Konzept Bewegung und Warten A.2)
    /** Weiter: neue Seite von rechts, startet mit [SEITE_WEITER_START] Breiten/s, ohne Nachfedern. */
    val SEITE_WEITER = Feder(0.30f, 1f)
    const val SEITE_WEITER_START = 8.8f
    /** Zurück per Knopf oder Taste. */
    val SEITE_ZURUECK = Feder(0.28f, 1f)
    const val SEITE_ZURUECK_START = 8f
    /** Zurückwischen abgebrochen: federt mit der Restgeschwindigkeit des Fingers in die Ausgangslage. */
    val SEITE_ABGEBROCHEN = Feder(0.30f, 0.85f)
    /** Die Seite darunter gleitet 30 % des Wegs mit und wird bis 13 % dunkler. */
    const val SEITE_MITGLEITEN = 0.30f
    const val SEITE_ABDUNKELN = 0.13f
    /** Blatt schließen: startet sofort mit ≈ [BLATT_SCHLIESSEN_START] dp/s. */
    val BLATT_SCHLIESSEN = Feder(0.39f, 0.94f)
    const val BLATT_SCHLIESSEN_START = 4500f
    /** Blatt öffnen: nicht gemessen (die Aufnahme ließ Bilder aus), „Neue E-Mail“ ruht nach ≈ 0,3 s. */
    val BLATT_OEFFNEN = Feder(0.32f, 1f)
    /** Abdunkeln hinter einem Blatt. */
    const val BLATT_ABDUNKELN = 0.3f
    /** Dialog: keine Größenänderung; Hintergrund auf 46 % Schwarz, beginnt 0,14 s vor dem Einblenden. */
    const val DIALOG_EIN_MS = 170
    const val DIALOG_AUS_MS = 220
    const val DIALOG_HINTERGRUND_EIN_MS = 500
    const val DIALOG_HINTERGRUND_AUS_MS = 400
    const val DIALOG_VORLAUF_MS = 140
    const val DIALOG_ABDUNKELN = 0.46f
    /**
     * Der Hintergrund dunkelt abklingend, nicht linear: halb nach ≈ 0,2 von 0,55 s (Michelle 24.10., Film iOS 27).
     * Verlauf (1 − e^(−k·p)) / (1 − e^(−k)) über den Anteil p der Dauer.
     */
    const val DIALOG_ABKLINGEN = 1.149f
    /**
     * Drücken ohne Glas (LiDruckAnzeige): sofort auf [DRUCK_DIMMEN] Deckkraft bzw. hinterlegt, beim Loslassen in
     * [DRUCK_AUS_MS] zurück; ab [DRUCK_ZEILE_AB_DP] Breite gilt eine Fläche als Zeile. Einschätzung nach iOS
     * (UIButton hervorgehoben ≈ 0,2–0,35, Zeilen systemGray4) – Michelle misst nach (Konzept A.3 Punkt 6).
     */
    const val DRUCK_DIMMEN = 0.35f
    const val DRUCK_AUS_MS = 200
    const val DRUCK_ZEILE_AB_DP = 120f
    /**
     * Höchstens so weit (Sekunden) rückt eine Bewegung je Bild vor. Braucht ein Bild länger (die neue Seite wird gebaut,
     * Bilder werden hochgeladen), läuft die Bewegung kurz langsamer, statt Bilder zu überspringen – sonst stünde die Seite
     * im ersten sichtbaren Bild fast am Ziel (Michelle 24.10., LiBoard 0.1.11 / LiChat 1.0.2: 99 % = 200–350 ms).
     */
    const val MAX_SCHRITT_SEK = 1f / 30f
    /** „Animationen entfernen“: alles blendet nur über. */
    const val UEBERBLENDEN_MS = 150

    const val SCHWELLEN_FAKTOR = 1.0355f
    const val LINSE_WACHSTUM_DP = 8f
    const val LINSE_VERGROESSERUNG = 1.16f
    const val LINSE_HUB_VERZUG_MS = 15L
    const val LINSE_HALTEN_MS = 220L
    const val LINSE_NACHLAUF_MS = 8L
    const val LINSE_EINRASTEN_VERZUG_MS = 24L
    /** Material blendet beim Heben mit 4-facher Geschwindigkeit ein. */
    const val LINSE_MATERIAL_TEMPO = 4f
    /** Dehnung zum Finger je dp Fingerweg, je dp außerhalb der Fläche; Drift = 1,075 · k · Länge. */
    const val DEHNEN_JE_DP = 2.77e-5f
    const val DEHNEN_AUSSEN_JE_DP = 8.2e-5f
    const val DEHNEN_DRIFT = 1.075f

    /** Licht unter dem Finger: weiße Scheibe, weichgezeichnet. */
    const val LICHT_SCHEIBE_DP = 93f
    const val LICHT_UNSCHAERFE_DP = 46.5f
    const val LICHT_ALPHA = 0.2845f
    /** Beim Ausblenden wächst das Licht auf das Vierfache. */
    const val LICHT_AUS_WACHSTUM = 4f

    /** Gel-Flex: Zustand m begrenzt, Breite × (1 + 0,6 m), Höhe höchstens 40 % flacher / 28 % bauchiger. */
    const val FLEX_GRENZE = 0.46f
    const val FLEX_BREITE = 0.6f
    const val FLEX_FLACHER = 0.40f
    const val FLEX_BAUCHIGER = 0.28f
    const val FLEX_DRIFT_DP = -14.8f
    const val FLEX_MITTELUNG_MS = 20f
    /** Stoß auf m je dp/s Geschwindigkeitsänderung (Liquidum, an UIKit über neun Gesten geeicht). */
    const val FLEX_STOSS = 0.0173f
    /** Bis hier flacht die Linse linear ab, darüber weich bis [FLEX_FLACHER]. */
    const val FLEX_KNIE = 0.3f

    /**
     * Bewegung reduzieren: Android kennt nur „Animationen entfernen“ (Animator-Dauer 0). Dann kein Heben, Anschwellen,
     * Dehnen, Flex und Licht – Flächen gleiten nur, Morphs werden zu Überblendungen.
     */
    fun reduziert(): Boolean = android.os.Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()   // vor Android 8 unbekannt: Bewegung an

    /**
     * Ein Wert an einer Feder, ohne Framework: [schritt] je Bild (für View-Apps; Compose nimmt `spring()`).
     * Rechnet die geschlossene Lösung der gedämpften Schwingung, daher bildratenunabhängig und stabil (wie
     * Liquidum `GlassSpring`, Kreisfrequenz 2π/Antwort). [toleranz] in Einheiten des Werts: so nah am Ziel ruht er.
     */
    class FederWert(var feder: Feder, start: Float = 0f, private val toleranz: Float = 1e-3f) {
        var wert = start
            private set
        /** Einheiten je Sekunde. */
        var tempo = 0f
        var ziel = start

        fun setze(w: Float) {
            wert = w
            ziel = w
            tempo = 0f
        }

        /** Stoß: übernimmt z. B. die Fingergeschwindigkeit (Apple: „picks up right where the gesture ends“). */
        fun stoss(geschwindigkeit: Float) {
            tempo += geschwindigkeit
        }

        /** Springt ohne Halt weiter: Wert und Tempo bleiben, das Ziel wechselt (Feder umkonfigurieren mit [feder]). */
        fun versetze(w: Float) {
            wert = w
        }

        val ruht: Boolean get() = abs(wert - ziel) <= toleranz && abs(tempo) <= toleranz * 10f

        fun schritt(dtSek: Float): Float {
            if (dtSek <= 0f) return wert
            if (ruht) {
                setze(ziel)
                return wert
            }
            val w0 = 2.0 * PI / feder.antwort
            val z = feder.daempfung.toDouble()
            val x0 = (wert - ziel).toDouble()
            val v0 = tempo.toDouble()
            val t = dtSek.toDouble()
            val x: Double
            val v: Double
            if (abs(z - 1.0) < 1e-4) {
                // kritisch gedämpft (UIKit-Werte liegen auf Rundungsweite bei 1)
                val b = v0 + w0 * x0
                val e = exp(-w0 * t)
                x = e * (x0 + b * t)
                v = e * (b - w0 * (x0 + b * t))
            } else if (z < 1.0) {
                val wd = w0 * sqrt(1 - z * z)
                val b = (v0 + z * w0 * x0) / wd
                val e = exp(-z * w0 * t)
                val c = cos(wd * t)
                val sn = sin(wd * t)
                x = e * (x0 * c + b * sn)
                v = e * (-z * w0 * (x0 * c + b * sn) + wd * (b * c - x0 * sn))
            } else {
                val r = w0 * sqrt(z * z - 1)
                val r1 = -z * w0 + r
                val r2 = -z * w0 - r
                val c2 = (v0 - r1 * x0) / (r2 - r1)
                val c1 = x0 - c2
                val e1 = exp(r1 * t)
                val e2 = exp(r2 * t)
                x = c1 * e1 + c2 * e2
                v = c1 * r1 * e1 + c2 * r2 * e2
            }
            wert = (ziel + x).toFloat()
            tempo = v.toFloat()
            return wert
        }
    }

    /**
     * Gel-Flex (Apple: „gel-like flexibility … as it moves in tandem with your interaction“), Modell nach Liquidum:
     * Jede Änderung der Geschwindigkeit auf dem Bildschirm, über 20 ms geglättet, stößt den Zustand m an, der auf
     * [FLEX] zurückfedert. m (±[FLEX_GRENZE]) setzt Breite × (1 + 0,6 m), Höhe 1 − m (ab 0,3 weich bis höchstens
     * 40 % flacher) bzw. bis 28 % bauchiger, Versatz −14,8 m dp; die Ausgabe folgt auf [FLEX_GLAETTUNG].
     * Die Fläche dehnt sich in Bewegungsrichtung und wird flacher, beim Bremsen staucht und wölbt sie sich.
     */
    class GelFlex {
        private val m = FederWert(FLEX, 0f, 1e-5f)
        private val x = FederWert(FLEX_GLAETTUNG, 1f, 1e-5f)
        private val y = FederWert(FLEX_GLAETTUNG, 1f, 1e-5f)
        private val versatz = FederWert(FLEX_GLAETTUNG, 0f, 1e-3f)
        private var geglaettet = 0f
        private var letzterStoss = 0f

        /** Zustand m. */
        val wert: Float get() = m.wert
        /** Breitenfaktor in Bewegungsrichtung. */
        val breite: Float get() = x.wert
        /** Höhenfaktor quer dazu. */
        val hoehe: Float get() = y.wert
        /** Versatz in Bewegungsrichtung (dp). */
        val drift: Float get() = versatz.wert
        val ruht: Boolean get() = m.ruht && x.ruht && y.ruht && versatz.ruht

        /**
         * Rückt um [dtSek] weiter; [geschwindigkeitDp] = Tempo der Fläche auf dem Bildschirm (dp/s). Bei
         * [reduziert] kein Stoß (Bewegung reduzieren).
         */
        fun schritt(dtSek: Float, geschwindigkeitDp: Float, reduziert: Boolean = false) {
            if (dtSek <= 0f) return
            // in Scheiben von höchstens 4 ms, damit der Flex der Beschleunigung eng folgt
            val scheiben = maxOf(1, kotlin.math.ceil(dtSek / 0.004f).toInt())
            val h = dtSek / scheiben
            repeat(scheiben) {
                val mm = m.wert.coerceIn(-FLEX_GRENZE, FLEX_GRENZE)
                m.ziel = 0f
                x.ziel = 1f + FLEX_BREITE * mm
                y.ziel = if (mm >= 0f) 1f - abflachen(mm) else 1f + FLEX_BAUCHIGER * tanh(-mm / FLEX_BAUCHIGER)
                versatz.ziel = FLEX_DRIFT_DP * mm
                m.schritt(h); x.schritt(h); y.schritt(h); versatz.schritt(h)
                geglaettet += (geschwindigkeitDp - geglaettet) * (1f - exp(-h / (FLEX_MITTELUNG_MS / 1000f)))
                if (!reduziert) m.tempo += FLEX_STOSS * (geglaettet - letzterStoss)
                letzterStoss = geglaettet
            }
        }

        fun ruhe() {
            m.setze(0f); x.setze(1f); y.setze(1f); versatz.setze(0f)
            geglaettet = 0f
            letzterStoss = 0f
        }

        private fun abflachen(mm: Float): Float {
            if (mm <= FLEX_KNIE) return mm
            val raum = FLEX_FLACHER - FLEX_KNIE
            return FLEX_KNIE + raum * tanh((mm - FLEX_KNIE) / raum)
        }
    }
}
