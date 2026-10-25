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

import li.material.LiBewegung.Feder
import li.material.LiBewegung.FederWert
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * Glaslinse über einer Auswahlleiste (Tableiste, LiCam-Moduskapsel, Segmente), wie UIKit sie in iOS 26.5 bewegt
 * (LiLaunch 64408216, Olaf 23.10.). Werte und Formeln aus der Messung von Liquidum (© 2026 Mohammed AL-Samarraie,
 * MIT, github.com/mohamedalsamrai/liquidum, `physics.dart`); eigene Umsetzung, kein übernommener Code.
 *
 * Ablauf: Finger runter → die Fläche schwillt sofort an, ~15 ms später hebt sich die Linse, wird klar und wächst
 * 8 dp je Seite; das Licht leuchtet unter dem Finger. Ziehen → die Linse liegt unter dem Finger, die Fläche dehnt
 * sich flächentreu zum Finger, die Linse biegt sich (Gel-Flex). Loslassen → die Linse federt mit Schwung auf das
 * nächste Feld, bleibt nach kurzem Tipp 0,22 s gehoben, das Licht verklingt wachsend.
 *
 * Alle Längen in dp, Zeiten in Sekunden (eine Uhr für Ereignisse und [schritt]). Ohne Framework: Views rufen
 * [schritt] je Bild (Choreographer), Compose in `withFrameNanos`.
 */
class LiLinse(anzahl: Int, gewaehlt: Int = 0) {

    var anzahl = anzahl
        private set
    /** Feld, auf dem die Linse beim Loslassen liegt. */
    var gewaehlt = gewaehlt
        private set
    var breite = 0f
        private set
    var hoehe = 0f
        private set
    /** Abstand der Ruhepille zum Rand der Fläche (UIKit 4 pt). */
    var rand = RAND
        private set

    /** Bewegung reduzieren: die Pille gleitet nur, nichts hebt, schwillt, dehnt oder biegt sich. */
    var reduziert = false

    // Fläche
    private val skala = FederWert(LiBewegung.ANSCHWELLEN, 1f, 1e-5f)
    private val dehnX = FederWert(LiBewegung.DEHNEN, 0f, 1e-6f)
    private val dehnY = FederWert(LiBewegung.DEHNEN, 0f, 1e-6f)
    // Linse: Abstand zum Anker, federt auf 0; „Schatten“ = wo UIKits nachlaufende Linse wäre (für Flex und Licht)
    private val versatz = FederWert(LiBewegung.LINSE_EINRASTEN, 0f, 0.02f)
    private val schatten = FederWert(LiBewegung.LINSE_EINRASTEN, 0f, 0.02f)
    private val heben = FederWert(LiBewegung.LINSE_HEBEN, 0f, 1e-4f)
    private val wachsen = FederWert(LiBewegung.LINSE_HEBEN, 0f, 1e-4f)
    private val druck = FederWert(LiBewegung.LICHT_AN, 0f, 1e-3f)
    private val ausbreiten = FederWert(LiBewegung.LICHT_AUSBREITEN, 0f, 1e-3f)
    private val flex = LiBewegung.GelFlex()
    private val federn get() = listOf(skala, dehnX, dehnY, versatz, schatten, heben, wachsen, druck, ausbreiten)

    private var anker = 0f
    private var ankerTempo = 0f
    private var finger: FloatArray? = null
    private val fingerStart = FloatArray(2)
    private var druckZeit = Double.NaN
    private var haltenBis = Double.NEGATIVE_INFINITY
    private var startFeld = 0
    private var startFeldVerlassen = false
    private var jetzt = Double.NaN
    private val verlauf = ArrayDeque<Pair<Double, Float>>()
    /** Lichtmitte in Leistenkoordinaten (null vor der ersten Berührung). */
    var lichtMitte: FloatArray? = null
        private set

    // ------------------------------------------------------------------ Aufbau

    fun aufbauen(breite: Float, hoehe: Float, anzahl: Int = this.anzahl, rand: Float = RAND) {
        val erst = this.breite == 0f
        this.breite = breite
        this.hoehe = hoehe
        this.anzahl = anzahl
        this.rand = rand
        gewaehlt = gewaehlt.coerceIn(0, anzahl - 1)
        if (erst || !aktiv) {
            anker = amRand(mitte(gewaehlt))
            versatz.setze(0f)
            schatten.setze(anker)
            verlauf.clear()
        } else if (finger == null) {
            anker = mitte(gewaehlt)
        }
    }

    /**
     * Breite der Ruhepille wie UIKit: breiter als der Abstand der Felder, Nachbarn überlappen (bis drei Felder
     * je 8 dp, vier zusammen 40 dp, ab fünf 33 dp).
     */
    val pillenBreite: Float
        get() = ((breite - 2 * rand + ueberlappung(anzahl)) / anzahl).coerceIn(0f, breite)
    val pillenHoehe: Float get() = max(hoehe - 2 * rand, 0f)

    fun mitte(feld: Int): Float {
        val erstes = rand + pillenBreite / 2
        val letztes = breite - rand - pillenBreite / 2
        return if (anzahl == 1) (erstes + letztes) / 2 else erstes + feld * (letztes - erstes) / (anzahl - 1)
    }

    fun naechstes(x: Float): Int = (0 until anzahl).minByOrNull { abs(mitte(it) - x) } ?: 0

    private fun amRand(x: Float): Float {
        val h = pillenBreite / 2
        return if (breite <= 2 * h) breite / 2 else x.coerceIn(h, breite - h)
    }

    // ------------------------------------------------------------------ Finger

    fun runter(x: Float, y: Float, zeit: Double) {
        weiterBis(zeit)
        val lx = linseX
        val v = linsenTempo
        finger = floatArrayOf(x, y)
        fingerStart[0] = x; fingerStart[1] = y
        druckZeit = zeit
        lichtMitte = floatArrayOf(x, y)
        startFeld = naechstes(amRand(x))
        startFeldVerlassen = false
        ausbreiten.setze(0f)
        haltenBis = Double.NEGATIVE_INFINITY
        anker = amRand(x)
        ankerTempo = 0f
        verlauf.clear()
        versatz.feder = LiBewegung.LINSE_EINRASTEN
        versatz.versetze(lx - linsenAnker); versatz.tempo = v; versatz.ziel = 0f
        schatten.feder = LiBewegung.LINSE_EINRASTEN
    }

    fun bewege(x: Float, y: Float, zeit: Double) {
        val f = finger ?: return
        weiterBis(zeit)
        f[0] = x; f[1] = y
        lichtMitte = floatArrayOf(x, y)
        val a = amRand(x)
        if (a != anker) schatten.feder = LiBewegung.LINSE_NACHLAUF
        anker = a
    }

    /** Finger hoch: gibt das gewählte Feld zurück (das unter der Linse). */
    fun hoch(zeit: Double): Int {
        val f = finger ?: return gewaehlt
        weiterBis(zeit)
        gewaehlt = naechstes(amRand(vonLeisteX(f[0])))
        val gehalten = if (druckZeit.isNaN()) 1.0 else zeit - druckZeit
        haltenBis = if (gehalten < HALTEN) zeit + HALTEN else zeit
        loslassen()
        return gewaehlt
    }

    fun abbrechen(zeit: Double) {
        if (finger == null) return
        weiterBis(zeit)
        haltenBis = zeit
        loslassen()
    }

    /** Auswahl von außen (z. B. Wischen über den Sucher). */
    fun waehle(feld: Int) {
        val f = feld.coerceIn(0, anzahl - 1)
        if (f == gewaehlt) return
        gewaehlt = f
        if (finger == null) {
            val lx = linseX
            val v = linsenTempo
            anker = mitte(gewaehlt)
            versatz.feder = LiBewegung.LINSE_EINRASTEN
            versatz.versetze(lx - anker); versatz.tempo = v; versatz.ziel = 0f
            schatten.feder = LiBewegung.LINSE_EINRASTEN
        }
    }

    private fun loslassen() {
        val lx = linseX
        val v = linsenTempo
        finger = null
        anker = mitte(gewaehlt)
        ankerTempo = 0f
        verlauf.clear()
        versatz.feder = LiBewegung.LINSE_EINRASTEN
        versatz.versetze(lx - anker); versatz.tempo = v; versatz.ziel = 0f
        schatten.feder = LiBewegung.LINSE_EINRASTEN
    }

    // ------------------------------------------------------------------ Bild

    val gedrueckt: Boolean get() = finger != null

    /** Bewegt sich noch etwas (oder liegt ein Finger auf)? Dann je Bild [schritt] rufen. */
    val aktiv: Boolean
        get() = finger != null || (!jetzt.isNaN() && jetzt < haltenBis) || federn.any { !it.ruht } || !flex.ruht

    /** Rückt alles auf [zeit] vor; gibt [aktiv] zurück. */
    fun schritt(zeit: Double): Boolean {
        weiterBis(zeit)
        val f = finger
        if (f != null) {
            verlauf.addLast(zeit to linsenAnker)
            while (verlauf.size > 2 && zeit - verlauf.first().first > 0.05) verlauf.removeFirst()
            ankerTempo = steigung(verlauf)
        }
        return aktiv
    }

    private fun weiterBis(zeit: Double) {
        if (jetzt.isNaN()) {
            jetzt = zeit
            return
        }
        var t = jetzt
        val ende = zeit.coerceAtMost(jetzt + 0.1).coerceAtLeast(jetzt)
        // an Heben (15 ms) und Einholen (24 ms) nach dem Druck teilen
        val teile = buildList {
            if (finger != null && !druckZeit.isNaN()) {
                add(druckZeit + HUB_VERZUG); add(druckZeit + EINHOL_VERZUG)
            }
        }.filter { it > t && it < ende }.sorted() + ende
        for (b in teile) {
            schrittIntern(t, (b - t).toFloat())
            t = b
        }
        jetzt = zeit
    }

    private fun schrittIntern(t: Double, dt: Float) {
        if (dt <= 0f) return
        val f = finger
        val unten = f != null
        val seit = if (druckZeit.isNaN()) Double.POSITIVE_INFINITY else t - druckZeit

        // Fläche: schwillt an, dehnt sich zum Finger
        skala.feder = if (unten) LiBewegung.ANSCHWELLEN else LiBewegung.ABSCHWELLEN
        skala.ziel = if (unten && !reduziert) LiBewegung.SCHWELLEN_FAKTOR else 1f
        var kx = 0f
        var ky = 0f
        if (f != null && !reduziert) {
            val dx = f[0] - fingerStart[0]
            val dy = f[1] - fingerStart[1]
            val aussenX = max(max(-f[0], f[0] - breite), 0f)
            val aussenY = max(max(-f[1], f[1] - hoehe), 0f)
            val seiteX = if (dx != 0f) sign(dx) else if (f[0] < breite / 2) -1f else 1f
            val seiteY = if (dy != 0f) sign(dy) else if (f[1] < hoehe / 2) -1f else 1f
            kx = seiteX * (LiBewegung.DEHNEN_JE_DP * abs(dx) + LiBewegung.DEHNEN_AUSSEN_JE_DP * aussenX)
            ky = seiteY * (LiBewegung.DEHNEN_JE_DP * abs(dy) + LiBewegung.DEHNEN_AUSSEN_JE_DP * aussenY)
        }
        val dehnFeder: Feder = if (unten) LiBewegung.DEHNEN else LiBewegung.ABSCHWELLEN
        dehnX.feder = dehnFeder; dehnX.ziel = kx
        dehnY.feder = dehnFeder; dehnY.ziel = ky

        // Heben und Wachsen: einen Augenblick nach dem Druck, solange gehalten oder nach kurzem Tipp
        val haengt = !unten && t < haltenBis
        val gehoben = !reduziert && ((unten && seit >= HUB_VERZUG) || haengt)
        heben.ziel = if (gehoben) 1f else if (unten) heben.ziel else 0f
        wachsen.feder = if (haengt) LiBewegung.LINSE_HALTEN else LiBewegung.LINSE_HEBEN
        wachsen.ziel = heben.ziel
        druck.feder = if (unten) LiBewegung.LICHT_AN else LiBewegung.LICHT_AUS
        druck.ziel = if (unten && !reduziert) 1f else 0f
        // das Licht breitet sich aus, sobald die (nachlaufende) Linse das Startfeld verlässt; beim Verklingen auf 4×
        startFeldVerlassen = startFeldVerlassen || (unten && naechstes(schatten.wert) != startFeld)
        ausbreiten.ziel = if (unten) (if (startFeldVerlassen) 1f else 0f) else LiBewegung.LICHT_AUS_WACHSTUM - 1f
        schatten.ziel = linsenAnker

        val wartet = unten && seit < EINHOL_VERZUG
        val scheiben = max(1, kotlin.math.ceil(dt / 0.004f).toInt())
        val h = dt / scheiben
        repeat(scheiben) {
            for (s in federn) {
                if (wartet && (s === versatz || s === schatten)) continue
                s.schritt(h)
            }
            flex.schritt(h, schatten.tempo * skalaX, reduziert)
        }
    }

    private fun steigung(proben: Collection<Pair<Double, Float>>): Float {
        if (proben.size < 2) return 0f
        val mt = proben.sumOf { it.first } / proben.size
        val mx = proben.sumOf { it.second.toDouble() } / proben.size
        var z = 0.0
        var n = 0.0
        for ((t, x) in proben) {
            z += (t - mt) * (x - mx)
            n += (t - mt) * (t - mt)
        }
        return if (n == 0.0) 0f else (z / n).toFloat()
    }

    // ------------------------------------------------------------------ Ausgabe

    // Wo die Linse hingehört: unter dem Finger (in Flächenkoordinaten), sonst auf dem gewählten Feld
    private val linsenAnker: Float
        get() = finger?.let { amRand(vonLeisteX(it[0])) } ?: anker

    private fun vonLeisteX(x: Float): Float = breite / 2 + (x - breite / 2 - driftX) / skalaX

    /** Mitte der Linse entlang der Leiste, in Flächenkoordinaten (ohne Flex-Versatz). */
    val linseX: Float get() = linsenAnker + versatz.wert
    private val linsenTempo: Float get() = ankerTempo + versatz.tempo

    /** Schwellen der Fläche allein (1 in Ruhe). */
    val schwellen: Float get() = skala.wert
    /** Skalierung der Fläche mit Dehnung zum Finger (flächentreu). */
    val skalaX: Float get() = skala.wert * (1 + abs(dehnX.wert)) / (1 + abs(dehnY.wert))
    val skalaY: Float get() = skala.wert * (1 + abs(dehnY.wert)) / (1 + abs(dehnX.wert))
    /** Versatz der Fläche zum Finger. */
    val driftX: Float get() = LiBewegung.DEHNEN_DRIFT * dehnX.wert * breite
    val driftY: Float get() = LiBewegung.DEHNEN_DRIFT * dehnY.wert * hoehe

    /** 0 = milchige Ruhepille, 1 = klares Glas. */
    val klar: Float get() = heben.wert.coerceIn(0f, 1f)
    /** Deckkraft des Linsenmaterials (blendet mit 4-facher Geschwindigkeit ein). */
    val material: Float get() = (klar * LiBewegung.LINSE_MATERIAL_TEMPO).coerceIn(0f, 1f)
    /** Vergrößerung des Inhalts unter der Linse (1 … 1,16). */
    val inhaltSkala: Float get() = 1f + (LiBewegung.LINSE_VERGROESSERUNG - 1f) * klar

    /** Gel-Flex der Linse: Breite, Höhe, Versatz (dp). */
    val flexBreite: Float get() = flex.breite
    val flexHoehe: Float get() = flex.hoehe
    val flexDrift: Float get() = flex.drift

    /**
     * Linse in Flächenkoordinaten (links, oben, rechts, unten): Pille, beim Heben 8 dp je Seite größer (nach oben
     * und unten um so viel mehr, wie der Rand über 4 dp liegt), mit Flex skaliert und versetzt.
     */
    fun linse(aus: FloatArray = FloatArray(4)): FloatArray {
        val g = max(wachsen.wert, -0.25f)
        val seite = LiBewegung.LINSE_WACHSTUM_DP * g
        val hoch = (LiBewegung.LINSE_WACHSTUM_DP - RAND + rand) * g
        val w = (pillenBreite + 2 * seite) * flex.breite
        val hh = (pillenHoehe + 2 * hoch) * flex.hoehe
        val cx = linseX + flex.drift
        val cy = rand + pillenHoehe / 2
        aus[0] = cx - w / 2; aus[1] = cy - hh / 2; aus[2] = cx + w / 2; aus[3] = cy + hh / 2
        return aus
    }

    /** Wie stark gedrückt (0 … 1): Licht unter dem Finger. */
    val gedruecktAnteil: Float get() = druck.wert.coerceIn(0f, 1f)
    /** Lichtscheibe: Durchmesser, Unschärfe (Gauß-σ) und Deckkraft, in Leistenkoordinaten. */
    val lichtDurchmesser: Float get() = LiBewegung.LICHT_SCHEIBE_DP * (1 + ausbreiten.wert) * skalaX
    val lichtSigma: Float get() = LiBewegung.LICHT_UNSCHAERFE_DP * skalaX
    val lichtAlpha: Float
        get() = LiBewegung.LICHT_ALPHA * gedruecktAnteil * (1 - ausbreiten.wert.coerceIn(0f, 1f) / 2)

    companion object {
        const val RAND = 4f
        private const val HALTEN = LiBewegung.LINSE_HALTEN_MS / 1000.0
        private const val HUB_VERZUG = LiBewegung.LINSE_HUB_VERZUG_MS / 1000.0
        private const val EINHOL_VERZUG = LiBewegung.LINSE_EINRASTEN_VERZUG_MS / 1000.0

        private fun ueberlappung(anzahl: Int): Float = when {
            anzahl <= 3 -> 8f * (anzahl - 1)
            anzahl == 4 -> 40f
            else -> 33f
        }
    }
}
