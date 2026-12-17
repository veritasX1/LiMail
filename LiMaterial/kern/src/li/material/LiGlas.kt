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

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Größte Breite der Randfase für alle Stufen: 16 dp (58b4ac27, Olaf 22.10.; 0.2.212 mit 28 dp war „klobig“,
 * davor 14 dp nach Apples gemessenem Profil). STAERKE_DP gilt nur noch, wenn eine
 * feste Stärke verlangt ist; sonst Verschiebung = STAERKE_ZU_FASE × Fase. Auf Dateiebene, weil Enum-Einträge
 * den Companion noch nicht nutzen dürfen.
 */
private const val LINSE_DP = 16f
private const val STAERKE_DP = 8f

// Farbsaum aller Stufen: auf dem Messraster war 0,2 als Regenbogen an der Dock-Unterkante zu deutlich,
// 0,12 wirkt wie am iPhone (Michelle 22.10., 0.2.193)
private const val FARBSAUM = 0.12f

/**
 * Liquid Glass wie iOS 27 (Karte 5bcd0bf6, LI-GESTALTUNG „Grundsatz“ 21.10.2026): Am Rand einer
 * abgerundeten Fläche bricht das Glas den Hintergrund wie eine Linse, mit leichtem Farbsaum, und
 * eine schmale Lichtkante liegt obenauf. Die Unschärfe bleibt Sache der Fläche (vorab unscharfe
 * Fassung in LiLaunch); dieses Glas verschiebt nur, wo sie abgetastet wird – ein Zeichenschritt,
 * keine zusätzliche Unschärfe. Rechenweg wie Kyant „Backdrop“ und Launcher OS (am 21.10. ausgewertet),
 * Code eigen.
 *
 * Randlinie und Innenglanz aus Apples UI-Kit iOS 27 (Figma, Seite „Materials“, Michelle 21.10.,
 * ~/Team/Referenz/ios27-macos27-masse.md §A.3). Die Parameter des Figma-Effekts „Glass“ selbst gibt
 * das Kit nicht aus: Linse, Farbsaum und Lichtkante sind Erstvorschläge zum Abgleich am iPhone (iOS 26.5).
 */
enum class LiGlas(
    /**
     * Breite des brechenden Rands in dp: LINSE_DP bei allen Varianten (geeicht 22.10.; Kit-„Tiefe“ 30
     * wirkte am iPhone-Vergleich zu breit); begrenzt durch die halbe kürzere Seite.
     */
    val linseDp: Float,
    /** Größte Verschiebung am äußersten Rand in dp. */
    val staerkeDp: Float,
    /** Farbsaum: Rot und Blau weichen um diesen Anteil der Randverschiebung ab (nur im Linsenband). */
    val farbsaum: Float,
    /** Breite der Lichtkante in dp. */
    val kanteDp: Float,
    /** Deckkraft der Lichtkante hell / dunkel. */
    val kanteHell: Float,
    val kanteDunkel: Float,
    /** Randlinie (Kit: Schatten mit Spread 0,5, LINEAR_BURN) hell / dunkel. */
    val randHell: Int,
    val randDunkel: Int,
    /** Innenglanz (Kit: 2× Inner Shadow y ±40, Radius 10, Spread −40, LINEAR_DODGE), Helligkeit hell / dunkel. */
    val glanzHell: Float,
    val glanzDunkel: Float,
    /** Eigene Füllung des Glases hell / dunkel (0 = keine, dann tönt das LiMaterial-Rezept). */
    val fuellungHell: Int = 0,
    val fuellungDunkel: Int = 0,
    /** Mehrschichtige Füllung hell / dunkel statt [fuellungHell]/[fuellungDunkel] (großes Glas). */
    private val schichtenHell: LiMaterial.Rezept? = null,
    private val schichtenDunkel: LiMaterial.Rezept? = null,
    /** Seitliche Randkanten (Kit: Drop Shadow x ±1,25, Spread −0,75, LINEAR_BURN) hell / dunkel, 0 = keine. */
    val seiteHell: Int = 0,
    val seiteDunkel: Int = 0,
    /** Schatten (Kit: Drop Shadow y 8, Radius [schattenRadiusDp], Schwarz) Deckkraft hell / dunkel, 0 = keiner. */
    val schattenHell: Float = 0f,
    val schattenDunkel: Float = 0f,
    val schattenRadiusDp: Float = 0f,
    /** Feiner Innenglanz (Kit-Dock: 2× Inner Shadow y ±1,25, Radius 0,25, #282828 LINEAR_DODGE), 0 = keiner. */
    val glanzFein: Float = 0f,
    /**
     * Frost des Figma-Effekts GLASS (Kit C.1): Dock 3, Small/Clear 6, Medium/Large 16. Der Aufrufer
     * wählt danach die Fassung (σ = Frost / 2); muss einer von LiWallpaper.GLASS_FROSTS sein.
     */
    val frostDp: Float = 16f,
    /**
     * Abdunkelndes Band an der Oberkante (Kit Clear und Small Active=True: Inner Shadow y +40, Radius 30,
     * Spread −40, LINEAR_BURN) hell / dunkel, 0 = keins. Gezeichnet mit [Pinsel.burn] als eigener
     * MULTIPLY-Durchgang, getrennt vom aufhellenden Glanz (PLUS).
     */
    val burnHell: Int = 0,
    val burnDunkel: Int = 0,
) {
    /**
     * Standard (Dock, Leisten, Menüs). Kit „Liquid Glass – Regular“: Rand und Innenglanz. Als Füllung
     * die schwache des kleinen Glases (#747480 @8 % / #767680 @12 %): Die Füllung der großen Variante
     * (#FFFFFF @70 % LIGHTEN) deckt fast und passt nicht zum durchsichtigen Dock am iPhone (Michelle 0.2.122).
     */
    REGULAR(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.2f, 0.35f, 0.25f, 0xFFDBDBDB.toInt(), 0xFFA6A6A6.toInt(), 0x28 / 255f, 0x1A / 255f,
        0x14747480, 0x1F767680,
        seiteHell = 0xFFDBDBDB.toInt(), seiteDunkel = 0xFFA6A6A6.toInt(),
        schattenHell = 0.25f, schattenDunkel = 0.45f, schattenRadiusDp = 48f,
    ),

    /**
     * Nur über Fotos und Videos: schwächere Brechung, Fläche ohne Unschärfe (Abdunklung zeichnet der
     * Aufrufer). Kit „Liquid Glass – Clear“: Rand #CCCCCC, Innenglanz 2× y ±40 r 10, BURN-Band y +40
     * r 30 #E6E6E6 (Richard 21.10. 12:45; dunkel nicht eigens belegt – Annahme gleiche Farbe).
     */
    CLEAR(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.0f, 0.4f, 0.3f, 0xFFCCCCCC.toInt(), 0xFFCCCCCC.toInt(), 0x28 / 255f, 0x1A / 255f,
        seiteHell = 0xFFD0D0D0.toInt(), seiteDunkel = 0xFFD0D0D0.toInt(),
        schattenHell = 0.02f, schattenDunkel = 0.02f, schattenRadiusDp = 15f,
        frostDp = 6f,
        burnHell = 0xFFE6E6E6.toInt(), burnDunkel = 0xFFE6E6E6.toInt(),
    ),

    /**
     * Kleine Bedienelemente (Kapseln, Ordnerplatte), Kit „Liquid Glass – Regular – Small“, nicht aktiv:
     * Füllung #747480 @8 % / #767680 @12 %, Rand #EBEBEB / #E6E6E6, kein Innenglanz. Schmalere Linse,
     * weil die Flächen nur 30–60 dp groß sind.
     */
    KLEIN(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.0f, 0.3f, 0.2f, 0xFFEBEBEB.toInt(), 0xFFE6E6E6.toInt(), 0f, 0f,
        0x14747480, 0x1F767680,
        frostDp = 6f,
    ),

    /**
     * Geschlossener Ordner auf dem Home-Bildschirm (ad026645, Michelle: „flach“). Ordner gibt es im
     * Kit nicht – **Annahme**: wie [KLEIN], dazu Innenglanz und Rand von „Regular – Small, Active=True“
     * (2× Inner Shadow y ±40 r 10 #282828 / #1A1A1A LINEAR_DODGE; Rand Spread 0,5 #E8E8E8 / #A6A6A6).
     * Füllung bleibt die durchscheinende von KLEIN: Die Active=True-Füllung ist ein fast deckendes
     * Knopf-Grau, ein iOS-Ordner zeigt das Hintergrundbild. Dazu das BURN-Band von Small Active=True
     * (#E6E6E6, y +40 r 30; dunkel Annahme gleiche Farbe). Ohne Seitenkanten und Schatten, bis der
     * Vergleich mit dem iPhone zeigt, dass Tiefe fehlt (ordner-glas-notiz.md).
     */
    ORDNER(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.0f, 0.3f, 0.2f, 0xFFE8E8E8.toInt(), 0xFFA6A6A6.toInt(), 0x28 / 255f, 0x1A / 255f,
        0x14747480, 0x1F767680,
        frostDp = 6f,
    ),

    /**
     * Getönter Knopf (Kit „Regular – Small, Prominent=True“, z. B. „Fertig“ im Wackelmodus): `White
     * Backing` #FFFFFF @94 %, darüber der Akzent LINEAR_BURN (hier [LiMaterial.Mischung.ABDUNKELN]:
     * über fast weißem Grund gleich), Akzent fest systemBlue hell #0088FF / dunkel #0091FF. Schatten wie
     * Active (y 8, r 15, 2 % / 4 %), seitlich ±1,25 #E6E6E6, **ohne** Spread-0,5-Rand (Richard 21.10.
     * 12:45). Innenglanz nennt das Kit für Prominent nicht – keiner. Schrift weiß; Kontrast Weiß auf
     * #0088FF nur 3,5 : 1 (dunkel #0091FF 3,2 : 1), unter WCAG AA 4,5 wie bei Apple; bei „Kontrast
     * erhöhen“ (keine Unschärfe) nimmt der Aufrufer die deckende Ersatzfarbe #0040DD (7,6 : 1).
     */
    GETOENT(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.0f, 0.3f, 0.2f, 0, 0, 0f, 0f,
        // Olaf 23.10. (e2145c70): „eher eingefärbtes glas … die selben effekte haben wie alle anderen buttons aber mit seiner
        // blauen farbe“ – Systemblau 65 % über dem Glas statt Weiß 94 % + volles Blau (Kit „Prominent“, deckend flach)
        schichtenHell = LiMaterial.Rezept(
            1f,
            LiMaterial.Schicht(0xA60088FF.toInt()),
        ),
        schichtenDunkel = LiMaterial.Rezept(
            1f,
            LiMaterial.Schicht(0xA60091FF.toInt()),
        ),
        seiteHell = 0xFFE6E6E6.toInt(), seiteDunkel = 0xFFE6E6E6.toInt(),
        schattenHell = 0.02f, schattenDunkel = 0.04f, schattenRadiusDp = 15f,
        frostDp = 6f,
    ),

    /**
     * Dock, Kit 27 „Dock-Material“ [10486:20667]/[10486:20742]: Füllung #999999 / #333333 @33 %
     * LUMINOSITY (Farben des Hintergrunds bleiben), Schatten (0, 8) r 15 Schwarz 2 %, Rand Spread 0,5
     * #CCCCCC, seitlich ±1,25 Spread −0,75 #D0D0D0, Innenglanz 2× y ±40 r 10 und fein 2× y ±1,25
     * r 0,25, je #282828 (Michelle 0.2.151, Rand/Mischung berichtigt Richard 21.10. 12:44).
     */
    DOCK(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.2f, 0.35f, 0.25f, 0xFFCCCCCC.toInt(), 0xFFCCCCCC.toInt(), 0x28 / 255f, 0x28 / 255f,
        schichtenHell = LiMaterial.Rezept(1f, LiMaterial.Schicht(0x54999999, mischung = LiMaterial.Mischung.LUMINANZ)),
        schichtenDunkel = LiMaterial.Rezept(1f, LiMaterial.Schicht(0x54333333, mischung = LiMaterial.Mischung.LUMINANZ)),
        seiteHell = 0xFFD0D0D0.toInt(), seiteDunkel = 0xFFD0D0D0.toInt(),
        schattenHell = 0.02f, schattenDunkel = 0.02f, schattenRadiusDp = 15f,
        glanzFein = 0x28 / 255f,
        frostDp = 3f,
    ),

    /**
     * Große Flächen mit Text (Kontextmenü, Blätter, Hinweisfenster), Kit „Liquid Glass – Regular –
     * Large/Medium“ mit dessen Füllung: hell #FFFFFF @70 % LIGHTEN + #BFBFBF @10 % DARKEN, dunkel
     * #1A1A1A @70 % und @90 % LUMINOSITY + #1A1A1A LIGHTEN – fast deckend, damit Text lesbar bleibt
     * (HIG: regular für Menüs, Alerts, Seitenleisten). Rand, Innenglanz wie [REGULAR].
     */
    GROSS(
        LINSE_DP, STAERKE_DP, FARBSAUM, 1.2f, 0.35f, 0.25f, 0xFFDBDBDB.toInt(), 0xFFA6A6A6.toInt(), 0x28 / 255f, 0x1A / 255f,
        schichtenHell = LiMaterial.Rezept(
            1f,
            LiMaterial.Schicht(0xB3FFFFFF.toInt(), mischung = LiMaterial.Mischung.AUFHELLEN),
            LiMaterial.Schicht(0x1ABFBFBF, mischung = LiMaterial.Mischung.ABDUNKELN),
        ),
        schichtenDunkel = LiMaterial.Rezept(
            1f,
            LiMaterial.Schicht(0xB31A1A1A.toInt(), mischung = LiMaterial.Mischung.LUMINANZ),
            LiMaterial.Schicht(0xE61A1A1A.toInt(), mischung = LiMaterial.Mischung.LUMINANZ),
            LiMaterial.Schicht(0xFF1A1A1A.toInt(), mischung = LiMaterial.Mischung.AUFHELLEN),
        ),
        seiteHell = 0xFFDBDBDB.toInt(), seiteDunkel = 0xFFA6A6A6.toInt(),
        schattenHell = 0.25f, schattenDunkel = 0.45f, schattenRadiusDp = 48f,
    );

    /** Eigene Füllung für das Erscheinungsbild, 0 = keine. */
    fun fuellung(dunkel: Boolean): Int = if (dunkel) fuellungDunkel else fuellungHell

    /** Füllung als Schichten (großes Glas mit Mischmodi, sonst die einfache [fuellung]); null = keine. */
    fun schichten(dunkel: Boolean): LiMaterial.Rezept? {
        // Klare Füllung nur für Glas ohne Schrift (Dock, Ordner, Widget-Platte); Blätter, Menüs und Knöpfe mit
        // Schrift brauchen ihre Füllung für die Lesbarkeit (6d191e64: „Bearbeiten“ schwarz auf dunklem Bild)
        val faktor = (if (this != DOCK && this != ORDNER && this != CLEAR) 1f
        else if (debugFuellung >= 0f) debugFuellung else FUELLUNG_FAKTOR) *
            // Glas-Regler „Klar … Getönt“ (9a3df121) mit Kyants Glas
            (if (kyant) LiGlasKyant.toenungFaktor() else 1f)
        (if (dunkel) schichtenDunkel else schichtenHell)?.let { it.alphaFaktor = faktor; return it }
        val farbe = fuellung(dunkel)
        val rezept = if (farbe == 0) null else if (dunkel) einfachDunkel else einfachHell
        rezept?.alphaFaktor = faktor
        return rezept
    }

    private val einfachHell by lazy { LiMaterial.Rezept(1f, LiMaterial.Schicht(fuellungHell)) }
    private val einfachDunkel by lazy { LiMaterial.Rezept(1f, LiMaterial.Schicht(fuellungDunkel)) }

    /**
     * Kyants Werte für diese Stufe, Unschärfe nach iOS 27 (Michelle 23.10.): Knöpfe und klares Glas σ 1,25 pt mit
     * Kyants Knopf-Linse; das Dock σ 1,25 pt mit der Linse großer Flächen; Ordner, Menüs, Widgets σ 2 pt.
     * [dunkel] bleibt für spätere Messungen; iOS 27 zeigte hell und dunkel gleich weich.
     */
    @Suppress("UNUSED_PARAMETER")
    fun kyantWerte(dunkel: Boolean): LiGlasKyant.Werte = LiGlasKyant.nachRegler(
        when (this) {
            KLEIN, CLEAR -> LiGlasKyant.IOS27_KLEIN
            DOCK -> LiGlasKyant.IOS27_GROSS.copy(unschaerfeDp = LiGlasKyant.IOS27_KLEIN.unschaerfeDp)
            else -> LiGlasKyant.IOS27_GROSS
        },
    )

    companion object {
        /** Nur zum Messen (DEBUG_FOLDER --ef linse/--ef staerke): Linsenbreite/-stärke in dp für alle Stufen, 0 = Stufe. */
        @JvmStatic
        @Volatile
        var debugLinseDp = 0f

        @JvmStatic
        @Volatile
        var debugStaerkeDp = 0f

        /**
         * Nur zum Vergleichen (DEBUG_FOLDER --ez innen true): Linse tastet wie bis LiMaterial 60c75c8 nach
         * innen ab (Lupe) statt nach außen (iPhone, e5f3627c).
         */
        @JvmStatic
        @Volatile
        var debugInnen = false

        /**
         * Wölbung der Fläche (e5f3627c, Michelle 22.10. am iPhone: Apple wirkt wie eine konvexe Linse –
         * Streifengrenzen bauchen zur Mitte, die Stauchung sitzt nur im schmalen Rand). Anteil, um den
         * der Hintergrund am Rand der Fläche zur Mitte hin herangeholt wird (0 = flach wie bis d19cf15),
         * bei Dock-Größe; siehe [WOELBUNG_BEZUG_DP].
         */
        const val WOELBUNG = 0.16f

        /**
         * Bezugsgröße der Wölbung: halbe kürzere Seite des Docks (103 dp hoch), an dem sie geeicht wurde.
         * Kleinere Flächen wölben stärker, größere ruhiger (mit der Wurzel), wie am iPhone: runde
         * Sperrcode-Tasten stark, große Panels sanft (Michelle 22.10.).
         */
        private const val WOELBUNG_BEZUG_DP = 51.5f

        /**
         * Breite des Randbands als Anteil der halben kürzeren Seite (e5f3627c, Michelle 22.10. am
         * iPhone-Sperrcode: Verschiebung nur in den äußersten 15–18 % des Radius, Mitte klar), höchstens
         * LINSE_DP. Vorher fest 14 dp – am Dock etwa 27 %, doppelt so breit wie bei Apple.
         */
        const val LINSE_ANTEIL = 0.13f

        /**
         * Lebendiges, aber dünnes Glas (58b4ac27, Olaf 22.10.): 0.2.211 „schwache Nachahmung“, 0.2.212 mit
         * Fase 32 %/28 dp und 1,2 × Fase „klobig, dickes Glas“; iPhone-Ordner über dem Gitter: helle Randkante
         * nur 8–12 % der Kachel, Brechung subtil (Michelle). Jetzt Fase 13 % (höchstens 16 dp), Verschiebung
         * 0,8 × Fase, Lupe 4 %, Funkeln 0,4; Wölbung 0,16 (Linien krümmen sich zu Bögen) – Ausgangswerte zum Eichen: --ef linseanteil, --ef staerkezufase,
         * --ef lupe, --ef funkeln.
         */
        const val STAERKE_ZU_FASE = 0.8f
        const val LUPE = 0.04f
        const val FUNKELN = 0.4f

        /**
         * Glanzlicht aus der Farbe dahinter (Michelle 23.10., Vorlage liquid-glass-studio, MIT © Charles Yin):
         * an zwei gegenüberliegenden Ecken längs der Achse −45° (oben links, Gegenseite 80 %), Farbe des
         * gebrochenen Grunds in LCH aufgehellt (+150) und gesättigt (+30) statt weiß – wie die kleinen
         * Glanzbögen am iPhone-Kontrollzentrum. [GLANZLICHT_BUENDEL] bündelt zur Ecke hin. Geeicht über dem
         * Raster (Michelle 23.10., 0.2.220): Bündel 1, Stärke 1 kommt dem Kontrollzentrum am nächsten, die
         * Bögen vom Gras grün-gelb gefärbt; Bündel 3 / 0,6 war nur 1–2 px dünn, Bündel 0,5 ein Ring um die
         * ganze Kante. Messschalter --ef glanzlicht / --ef glanzbuendel; Band [GLANZLICHT_BAND_DP] wie die
         * Vorlage (glareRange 30, Hardness 20).
         */
        const val GLANZLICHT = 1f
        const val GLANZLICHT_BUENDEL = 1f
        private const val GLANZLICHT_BAND_DP = 6.5f

        @JvmStatic
        @Volatile
        var debugGlanzlicht = -1f

        @JvmStatic
        @Volatile
        var debugGlanzBuendel = -1f

        /**
         * Randprofil nach Snellius statt Kreis (Michelle 23.10., Vorlage liquid-glass-studio): Einfall
         * θi = asin(x²), Brechung sin θt = sin θi / n, Versatz tan(θi − θt), auf den Wert am Rand normiert –
         * die Stärke behält ihre Bedeutung, der Versatz sammelt sich dichter am Rand. Brechzahl n (Vorlage
         * 1,4); ≤ 1 = Kreisprofil. Ab Werk aus, bis gegen das iPhone geeicht. Messschalter --ef snellius.
         */
        const val SNELLIUS = 0f

        @JvmStatic
        @Volatile
        var debugSnellius = -1f

        /**
         * Nur zum Eichen (DEBUG_FOLDER --ef randexpo): Randprofil (1 − t)^expo mit t = Tiefe / Band
         * (an der Kante 1), geht vor Snellius und Kreis; < 0 = aus. Michelle/Olaf 23.10.: am iPhone wird
         * Inhalt von 50 bis über 100 pt außen in ein weiches Band ≈ 25 pt gestaucht (Sehtest 20 Varianten).
         * Band = --ef linse (dp), Versatz an der Kante = --ef staerke (dp).
         */
        @JvmStatic
        @Volatile
        var debugRandExpo = -1f

        /**
         * Brechungskurve aus Olafs Blender-Sehtest (23.10., Runde 8 Tafel 5, „5 ist es“; Michelle,
         * ~/Team/Michelle/blender/SOLLWERTE.md): Cycles-Render einer Glasplatte 60 pt, Superellipse n 5,
         * Kantenrundung 11,6 pt, Brechzahl 1,65. Abgetastet wird **nach innen** entlang der Innennormale,
         * Versatz in pt bei Tiefe 0, 1, … 11 und 11,6 pt von der Kante (bei 0 auf 60 pt begrenzt, dort
         * Totalreflexion). Die Mitte bleibt 1:1 (keine Wölbung, keine Lupe), Farbsaum 0,02 nur im Band,
         * kein Flächenglanz. Ab Werk an; Messschalter --ef linsenkurve 0/1, --ef bandpt (Band in pt,
         * die Kurve skaliert mit).
         */
        const val LINSENKURVE = true
        const val LINSENKURVE_BAND_PT = 11.6f
        const val LINSENKURVE_FARBSAUM = 0.02f
        private val LINSENKURVE_PT = floatArrayOf(
            60f, 44.7f, 30.2f, 23.5f, 18.9f, 16.4f, 13.3f, 10.6f, 8.1f, 5.8f, 3.5f, 1.5f, 0f,
        )

        @JvmStatic
        @Volatile
        var debugLinsenkurve = -1f

        @JvmStatic
        @Volatile
        var debugBandPt = -1f

        /** --ef bandanteil (0–1, < 0 = 1): Band höchstens dieser Anteil der halben kürzeren Seite. Bei 1 deckt es auf der
         *  30 dp hohen Suchkapsel 77 % der Fläche – sie wirkte unschärfer als das Dock (Michelle 23.10., 8c40a302). */
        @JvmStatic
        @Volatile
        var debugBandAnteil = -1f

        /**
         * Gegen Rand-Artefakte der Linsenkurve (Michelle 0.2.227: im äußersten Band, t < 2 pt bei
         * Versatz 30–60 pt, haarfeine Linien mit orange/blauen Säumen – die steile Kurve tastet die
         * σ-1-Fassung zu grob ab). Ab Werk nach Olafs Wahl (23.10., Tafel 1: von innen, fast klar, mit
         * Rand-Unschärfe) Frost 0,15, flach unter 1,5 pt, Saum aus bis 3 pt; 0 schaltet je eins ab:
         * [debugBandFrost] (--ef bandfrost): zusätzliche Unschärfe im Band = Faktor × Versatz
         * (Vorschlag 0,1 → σ ≈ 1 + 0,1·Versatz), Ring aus 8 Abtastungen um den Punkt;
         * [debugBandFlach] (--ef bandflach, pt): Kurve unterhalb dieser Tiefe flach (Versatz wie bei ihr);
         * [debugSaumAus] (--ef saumaus, pt): Farbsaum zur Kante hin bis zu dieser Tiefe ausblenden.
         */
        const val BAND_FROST = 0.15f
        const val BAND_FLACH_PT = 1.5f
        const val SAUM_AUS_PT = 3f

        @JvmStatic
        @Volatile
        var debugBandFrost = -1f

        @JvmStatic
        @Volatile
        var debugBandFlach = -1f

        @JvmStatic
        @Volatile
        var debugSaumAus = -1f

        @JvmStatic
        fun linsenkurve(): Boolean = if (debugLinsenkurve >= 0f) debugLinsenkurve > 0f else LINSENKURVE

        /**
         * Nur zum Prüfen (DEBUG_FOLDER --ef fingerstaerke 0–1, --ef fingerx / --ef fingery als Anteil der
         * Fläche 0–1): fester Lichtfleck der Berührung auf jeder Glasfläche, < 0 = aus (Michelle 23.10.:
         * ein kurzer Druck lässt sich per adb nicht fotografieren).
         */
        @JvmStatic
        @Volatile
        var debugFingerStaerke = -1f

        /**
         * Nur zum Eichen (DEBUG_FOLDER --ef eckform): Ecken als Superellipse mit Exponent n (> 2) statt
         * Kreisbogen – stetige Krümmung, kein Knick im Glanz (Michelle/Olaf 23.10., Sehtest n = 4/5/8);
         * ≤ 2 = Kreis wie bisher. Gilt für Umriss (LiEcke.superellipse), Linse, Glanz, Schatten und Burn
         * gleich; Kapseln bleiben rund.
         */
        @JvmStatic
        @Volatile
        var debugEckform = -1f

        /** Eckform für eine Fläche mit Ecke [ecke] und halber kürzerer Seite [halb]: 0 = Kreis. */
        @JvmStatic
        fun eckform(ecke: Float, halb: Float): Float =
            if (debugEckform > 2f && ecke < halb - 0.5f) debugEckform else 0f

        @JvmStatic
        @Volatile
        var debugFingerX = 0.5f

        @JvmStatic
        @Volatile
        var debugFingerY = 0.5f

        /**
         * Nur zum Eichen (DEBUG_FOLDER --ef glassat): Sättigungsfaktor auf den Ausschnitt unter dem Glas,
         * < 0 = Rezept der Stufe. Michelle 23.10.: Widget über Himmel Chroma 58 statt 97 – die Abdunklung
         * nimmt Farbe mit, am iPhone bleiben die Farben.
         */
        @JvmStatic
        @Volatile
        var debugSaettigung = -1f

        /**
         * Kandidat für [debugSaettigung]: Kyants vibrancy() (backdrop 2.0.1, effects/ColorFilter.kt, Apache 2.0,
         * © Kyant0) hebt die Sättigung unter dem Glas auf ×1,5 (Luma-Gewichte 0,213/0,715/0,072 wie
         * ColorMatrix.setSaturation). Olaf 23.10.: Kyant „wirkte schon ziemlich nah am original“. Michelle
         * prüft am iPhone gegen, gemessene Werte gehen vor.
         */
        const val SAETTIGUNG_KYANT = 1.5f

        /**
         * Nur zum Eichen (DEBUG_FOLDER --ef innenglanz): Faktor auf den Kit-Innenglanz (2× inner shadow
         * y ±40) und den feinen Innenglanz, < 0 = 1. Michelle 23.10.: über Grau 128 zeigt das iPhone-Glas
         * keinen Verlauf, LiLaunch Mitte/Rand 133/146 – der Innenglanz ist einer der Verlaufsterme.
         */
        @JvmStatic
        @Volatile
        var debugInnenglanz = -1f

        @JvmStatic
        @Volatile
        var debugStaerkeZuFase = -1f

        @JvmStatic
        @Volatile
        var debugLupe = -1f

        @JvmStatic
        @Volatile
        var debugFunkeln = -1f

        /** Nur zum Eichen (DEBUG_FOLDER --ef linseanteil): Anteil für alle Stufen, < 0 = [LINSE_ANTEIL]. */
        @JvmStatic
        @Volatile
        var debugLinseAnteil = -1f

        /**
         * Flächen- und Rand-Glanz (e5f3627c, Michelle 22.10. am gezoomten iPhone-Ordner: breiter Schimmer
         * über die Fläche und ein der Rundung folgender Glanz, breiter als die Lichtkante). Auf ruhigem
         * Grau an Ordner und Dock geeicht (Michelle 22.10., 0.2.196); Messschalter --ef flaechenglanz / --ef randglanz.
         */
        const val FLAECHEN_GLANZ = 0.15f
        const val RAND_GLANZ = 0.1f
        private const val RAND_GLANZ_BREITE_DP = 2.5f

        @JvmStatic
        @Volatile
        var debugFlaechenGlanz = -1f

        @JvmStatic
        @Volatile
        var debugRandGlanz = -1f

        /**
         * Deckkraft der Glas-Füllung (be035c82, Olaf 22.10.: Dock „zu milchig“; physisches Glas ist klar,
         * der Charakter kommt aus Brechung und Glanz). Über dem Messgitter auf 0,2 geeicht – Durchsicht
         * ≈ 85 %, glasklar wie die physischen Beispiele (Michelle 22.10.); 1 = Kit. Messschalter --ef fuellung.
         */
        const val FUELLUNG_FAKTOR = 0.2f

        @JvmStatic
        @Volatile
        var debugFuellung = -1f

        /**
         * Radialer Frost (be035c82, Michelle am iPhone-Widget über dem Gitter: Mitte am unschärfsten, Rand
         * am schärfsten): 0 = überall die Fassung der Stufe, 1 = am Rand ganz die schärfste Fassung.
         * Messschalter --ef radial.
         */
        const val RADIAL = 0.6f

        @JvmStatic
        @Volatile
        var debugRadial = -1f

        /**
         * Drehung der Lichtachse in Bogenmaß (9030f59b, Olaf: Glanz soll der Neigung des Geräts dezent
         * folgen). Setzt der Aufrufer aus dem Lagesensor; 0 = feste Lichtachse.
         */
        @JvmStatic
        @Volatile
        var lichtDrehung = 0f

        /**
         * Stärke von Lichtkante und Glanz (1 = Eichung). Setzt „Licht folgt der Sonne“ (LiLaunch 3db787cd) aus dem
         * Sonnenstand; ohne Sonne 1.
         */
        @JvmStatic
        @Volatile
        var lichtStaerke = 1f

        /**
         * Richtung der Lichtachse ohne [lichtDrehung] in Bildschirmkoordinaten (Bogenmaß, y nach unten): Kyants
         * Glanz 45°, sonst die Lichtkante des Kits. Wer das Licht aus einer echten Richtung setzt (Sonne), dreht um
         * die Differenz zu diesem Winkel.
         */
        @JvmStatic
        fun lichtGrundWinkel(): Float =
            if (kyant) (PI / 4).toFloat() else kotlin.math.atan2(LICHT_Y, LICHT_X)

        /**
         * Umrahmung dezent wie iOS (58b4ac27, Olaf 22.10.: „Rand zu betont, iOS nur hauchfeine Lichtkante“):
         * Lichtkante 60 %, abdunkelnde Randlinie und Seitenkanten 50 %. Messschalter --ef kante, --ef randlinie.
         */
        const val KANTE_FAKTOR = 0.6f
        const val RANDLINIE_FAKTOR = 0.5f

        @JvmStatic
        @Volatile
        var debugKante = -1f

        @JvmStatic
        @Volatile
        var debugRandlinie = -1f

        internal fun randlinie() = if (debugRandlinie >= 0f) debugRandlinie else RANDLINIE_FAKTOR

        /** Nur zum Eichen (DEBUG_FOLDER --ef farbsaum): Farbsaum für alle Stufen, < 0 = Stufe. */
        @JvmStatic
        @Volatile
        var debugFarbsaum = -1f

        /** Nur zum Eichen (DEBUG_FOLDER --ef woelbung): Wölbung für alle Stufen, < 0 = [WOELBUNG]. */
        @JvmStatic
        @Volatile
        var debugWoelbung = -1f

        /** Nur zum Messen und Vergleichen: Glas aus, Flächen wie vor 5bcd0bf6. */
        @JvmStatic
        @Volatile
        var aus = false

        /** Liquid Glass braucht RuntimeShader (Android 13). */
        @JvmStatic
        fun moeglich(): Boolean = !aus && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        /**
         * Kyants Optik statt der Kit-Eichung (Olaf 23.10. in der Vergleichs-App: „sieht gleich aus, bringt es nach
         * lilaunch“): Brechung, Glanz und Schatten aus [LiGlasKyant], Unschärfe und Sättigung aus [kyantWerte];
         * Randlinie, Seitenkanten, BURN-Band und Fingerlicht entfallen (Kyant hat sie nicht). Ab Werk AUS, bis Olaf
         * es abnimmt (0.2.247 ✘, Olaf: „der frost is jetzt gerade extrem“ – Kyants Katalog-Unschärfe); Messschalter
         * DEBUG_FOLDER --ez kyant true.
         */
        @JvmStatic
        @Volatile
        var kyant = false

        /** Innenglanz laut Kit, in pt = dp: Versatz 40, Spread −40 (Loch größer), Weichheit 10. */
        private const val GLANZ_VERSATZ_DP = 40f
        private const val GLANZ_WEICH_DP = 10f

        /**
         * Lichtfleck unter dem Finger (Prüfliste 15, Richard d: „Leuchten ab dem Finger“; Apple nennt
         * keine Zahlen – **Annahme**): Radius 36 dp, volle Stärke hell 0,22 / dunkel 0,16 (additiv wie der Glanz).
         */
        private const val FINGER_RADIUS_DP = 36f
        private const val FINGER_HELL = 0.22f
        private const val FINGER_DUNKEL = 0.16f

        /** BURN-Band laut Kit: Versatz 40, Spread −40 (wie der Glanz), Weichheit 30. */
        private const val BURN_VERSATZ_DP = 40f
        private const val BURN_WEICH_DP = 30f

        /** Feiner Innenglanz des Kit-Docks: Versatz 1,25, Weichheit 0,25 (Spread 0). */
        private const val GLANZ_FEIN_VERSATZ_DP = 1.25f
        private const val GLANZ_FEIN_WEICH_DP = 0.25f

        /** Randlinie: Spread 0,5 nach außen, als Strich halb innen, halb außen. */
        private const val RAND_DP = 1f

        /** Seitliche Randkanten laut Kit: x ±1,25, Spread −0,75. */
        private const val SEITE_X_DP = 1.25f
        private const val SEITE_SPREAD_DP = 0.75f

        /** Schatten laut Kit: y 8; Figma-Radius = 2 σ wie CSS. */
        private const val SCHATTEN_Y_DP = 8f

        /** Licht von oben links wie bei iOS (Richtung zur Lichtquelle, Bildschirmkoordinaten). */
        private const val LICHT_X = -0.45f
        private const val LICHT_Y = -0.89f
        private const val LICHT_SEITE_X = -0.97f
        private const val LICHT_SEITE_Y = -0.24f

        /** Achse des Glanzlichts: −45° der Vorlage, oben links (Bildschirmkoordinaten). */
        private const val GLANZ_ACHSE = -0.70710678f
    }

    /**
     * Ein Pinsel je Fläche, ohne Zuteilung beim Zeichnen. [linse] nimmt den Inhalt (z. B. den
     * Ausschnitt der Fassung) und gibt ihn gebrochen zurück; [kante] zeichnet die Lichtkante
     * danach über die Tönungsschichten.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    class Pinsel(private val glas: LiGlas) {
        private val linsenShader = RuntimeShader(LINSE_AGSL)
        private val kantenShader = RuntimeShader(KANTE_AGSL)

        // Kit: Innenglanz LINEAR_DODGE = additiv (Jean-Marie B7; vorher SRC_OVER, auf Hell schwächer)
        @JvmField
        val kantenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = kantenShader
            blendMode = BlendMode.PLUS
        }

        // LINEAR_BURN gibt es auf Android nicht; MULTIPLY dunkelt bei hellen Randfarben fast gleich ab
        private val randPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            blendMode = BlendMode.MULTIPLY
        }
        private val seitenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            blendMode = BlendMode.MULTIPLY
        }
        // LINEAR_BURN gibt es auf Android nicht; MULTIPLY mit #E6E6E6 dunkelt auf hellem Grund gleich ab
        // (−10 %), auf dunklem schwächer – wie beim Rand
        private val burnShader = RuntimeShader(BURN_AGSL)
        private val burnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = burnShader
            blendMode = BlendMode.MULTIPLY
        }
        private val seitenPfad = Path()
        private val seitenMatrix = Matrix()
        private val schattenShader = RuntimeShader(SCHATTEN_AGSL)
        private val schattenPaint = Paint().apply { shader = schattenShader }
        private val schattenFlaeche = RectF()

        /**
         * Setzt [inhalt] als Eingabe der Linse für die Fläche [flaeche] mit Eckenradius [eckePx]
         * (Leinwandkoordinaten) und gibt den Shader für den Pinsel der Fläche zurück.
         */
        /** Breite der brechenden Randfase in px für eine Fläche mit halber kürzerer Seite [halb]. */
        private fun fase(context: Context, halb: Float): Float {
            if (debugLinseDp > 0f) return min(LiMaterial.dp(context, debugLinseDp), halb).coerceAtLeast(1f)
            val anteil = if (debugLinseAnteil >= 0f) debugLinseAnteil else LINSE_ANTEIL
            return min(LiMaterial.dp(context, glas.linseDp), halb * anteil).coerceIn(1f, halb.coerceAtLeast(1f))
        }

        /** [scharf]: schärfere Fassung für den Rand (radialer Frost), null = überall [inhalt]. */
        /** [einfach]: in Bewegung ohne Farbsaum und Rand-Frost (eine Abtastung je Pixel statt bis zu 27), siehe BackdropPainter. */
        @JvmOverloads
        fun linse(
            context: Context,
            inhalt: Shader,
            flaeche: RectF,
            eckePx: Float,
            scharf: Shader? = null,
            einfach: Boolean = false,
            grundFrostPx: Float = 0f,
        ): Shader {
            // Kyant: Brechung allein (Sättigung im Farbfilter, Unschärfe in der Fassung); hell/dunkel ändert nur die
            // Unschärfe, nicht die Linse
            if (kyant) return kyant(context).brechungsShader(inhalt, flaeche, eckePx, glas.kyantWerte(true))
            // Jedes Mal: setInputShader übernimmt die native Fassung des Kinds samt lokaler Matrix
            // zum Zeitpunkt des Aufrufs; ein späteres setLocalMatrix erreicht die Linse sonst nicht
            // (Jean-Marie B1, RuntimeShader.java SDK 37) – der Ausschnitt wanderte nicht mit
            linsenShader.setInputShader("inhalt", inhalt)
            linsenShader.setInputShader("scharf", scharf ?: inhalt)
            linsenShader.setFloatUniform("radial", if (scharf == null) 0f else if (debugRadial >= 0f) debugRadial else RADIAL)
            val ecke = min(eckePx, min(flaeche.width(), flaeche.height()) / 2f).coerceAtLeast(0f)
            linsenShader.setFloatUniform("flaeche", flaeche.left, flaeche.top, flaeche.right, flaeche.bottom)
            linsenShader.setFloatUniform("ecke", ecke)
            linsenShader.setFloatUniform("eckform", eckform(ecke, min(flaeche.width(), flaeche.height()) / 2f))
            val linseDp = if (debugLinseDp > 0f) debugLinseDp else glas.linseDp
            val staerkeDp = if (debugStaerkeDp > 0f) debugStaerkeDp else glas.staerkeDp
            // Begrenzt durch die halbe kürzere Seite, nicht durch den Eckenradius: Bis 60c75c8 war das Band
            // auf Ordnersymbol, Widget und Kacheln (kleine Ecke) nur wenige dp breit (Michelle, e5f3627c)
            val halb = min(flaeche.width(), flaeche.height()) / 2f
            val kurve = linsenkurve()
            val kurveBand = min(LiMaterial.dp(context, if (debugBandPt > 0f) debugBandPt else LINSENKURVE_BAND_PT),
                halb * (if (debugBandAnteil in 0f..1f) debugBandAnteil else 1f))
                .coerceAtLeast(1f)
            val band = if (kurve) kurveBand else fase(context, halb)
            linsenShader.setFloatUniform("linse", band)
            linsenShader.setFloatUniform("kurve", if (kurve) 1f else 0f)
            linsenShader.setFloatUniform("kurvePt", LINSENKURVE_PT)
            // pt der Tabelle → px: Band in px je 11,6 pt, damit --ef bandpt die ganze Kurve mitnimmt
            linsenShader.setFloatUniform("kurveSkala", kurveBand / LINSENKURVE_BAND_PT)
            // In Bewegung ohne Rand-Frost: weich() tastet sonst je Pixel im Band 9-mal statt einmal ab – beim
            // Blättern zeichnen alle Ordner und Widgets jedes Bild neu (Zittern, Olaf 23.10.)
            linsenShader.setFloatUniform("bandFrost", if (einfach) 0f else if (debugBandFrost >= 0f) debugBandFrost else BAND_FROST)
            // Leichter Frost auf der ganzen Fläche im selben Durchgang (9 Abtastungen, weich()), statt eigener
            // Unschärfe-Ebene davor: LiMap 0.1.6 mit RenderEffect-Kette 11 % Ruckler auf dem g84 (Michelle 26.10.)
            linsenShader.setFloatUniform("grundFrost", grundFrostPx)
            linsenShader.setFloatUniform("bandFlach", if (debugBandFlach >= 0f) debugBandFlach else BAND_FLACH_PT)
            linsenShader.setFloatUniform("saumAus", if (debugSaumAus >= 0f) debugSaumAus else SAUM_AUS_PT)
            val lupe = if (debugLupe >= 0f) debugLupe else if (kurve) 0f else LUPE
            linsenShader.setFloatUniform("lupe", lupe)
            linsenShader.setFloatUniform("richtung", if (debugInnen) -1f else 1f)
            val woelbung = if (debugWoelbung >= 0f) debugWoelbung else if (kurve) 0f else WOELBUNG
            val groesse = sqrt(LiMaterial.dp(context, WOELBUNG_BEZUG_DP) / halb.coerceAtLeast(1f)).coerceIn(0.4f, 2f)
            linsenShader.setFloatUniform("woelbung", woelbung * groesse)
            // Dickes Glas (58b4ac27): Verschiebung im Verhältnis zur Fase, damit der Rand den Inhalt von außen
            // kräftig staucht wie die physischen Vorlagen; --ef staerke setzt weiter einen festen Wert
            val staerkePx = if (debugStaerkeDp > 0f) LiMaterial.dp(context, staerkeDp)
            else band * (if (debugStaerkeZuFase >= 0f) debugStaerkeZuFase else STAERKE_ZU_FASE)
            linsenShader.setFloatUniform("staerke", staerkePx)
            linsenShader.setFloatUniform(
                "farbsaum",
                if (einfach) 0f else if (debugFarbsaum >= 0f) debugFarbsaum else if (kurve) LINSENKURVE_FARBSAUM else glas.farbsaum,
            )
            // Glanzlicht folgt wie die Lichtkante der Neigung des Geräts (lichtDrehung)
            val c = kotlin.math.cos(lichtDrehung)
            val sn = kotlin.math.sin(lichtDrehung)
            linsenShader.setFloatUniform("glanzAchse", GLANZ_ACHSE * (c - sn), GLANZ_ACHSE * (sn + c))
            linsenShader.setFloatUniform("glanzlicht", if (debugGlanzlicht >= 0f) debugGlanzlicht else GLANZLICHT)
            linsenShader.setFloatUniform("glanzBuendel", if (debugGlanzBuendel >= 0f) debugGlanzBuendel else GLANZLICHT_BUENDEL)
            linsenShader.setFloatUniform("glanzBand", LiMaterial.dp(context, GLANZLICHT_BAND_DP))
            val brechzahl = if (debugSnellius >= 0f) debugSnellius else SNELLIUS
            linsenShader.setFloatUniform("snellius", brechzahl)
            linsenShader.setFloatUniform("randExpo", debugRandExpo)
            // Versatz am Rand (θi = 90°): tan(90° − asin(1/n)) = √(n² − 1)
            linsenShader.setFloatUniform("snelliusRand", if (brechzahl > 1f) sqrt(brechzahl * brechzahl - 1f) else 1f)
            return linsenShader
        }

        /** Randlinie für den Umriss der Fläche; [alpha] wie die Fläche (0–1). */
        fun rand(context: Context, alpha: Float, dunkel: Boolean): Paint {
            val farbe = if (dunkel) glas.randDunkel else glas.randHell
            // Deckkraft wirkt bei MULTIPLY als Mischung zu Weiß: halb ausgeblendet = halb so dunkel
            randPaint.color = farbe
            randPaint.alpha = (alpha * randlinie() * 255).toInt().coerceIn(0, 255)
            randPaint.strokeWidth = LiMaterial.dp(context, RAND_DP)
            return randPaint
        }

        /**
         * Randlinie und seitliche Randkanten des Kits um [pfad] (Umriss von [flaeche]), nur außerhalb
         * der Fläche wie Figmas Drop Shadow. Die Seitenkanten sind die Fläche, um 1,25 dp seitlich
         * verschoben und um 0,75 dp eingezogen: außen bleibt links und rechts eine Sichel von höchstens
         * 0,5 dp, die zu den Ecken hin ausläuft. Geometrisch über den Pfad statt als Abstandsfeld,
         * damit sie auch zu Formen mit Kurvenecken (Dock) passt.
         */
        fun randZeichnen(canvas: Canvas, context: Context, pfad: Path, flaeche: RectF, alpha: Float, dunkel: Boolean) {
            if (flaeche.isEmpty) return
            val seite = if (dunkel) glas.seiteDunkel else glas.seiteHell
            val farbe = if (dunkel) glas.randDunkel else glas.randHell
            aussenPfade(context, pfad, flaeche)
            if (farbe != 0) {
                randFuellung.color = farbe
                randFuellung.alpha = (alpha * randlinie() * 255).toInt().coerceIn(0, 255)
                canvas.drawPath(ringPfad, randFuellung)
            }
            if (seite != 0) {
                seitenPaint.color = seite
                seitenPaint.alpha = (alpha * randlinie() * 255).toInt().coerceIn(0, 255)
                canvas.drawPath(seitenAussen, seitenPaint)
            }
        }

        // Teile von Rand, Seitenkanten und Schatten außerhalb der Form, fertig als Pfade statt mit
        // clipOutPath: Ein weicher Pfad-Clip wurde in jedem Bild als Software-Maske gerechnet und
        // hochgeladen – beim Blättern ein Viertel der RenderThread-Zeit (84c4b547). Neu nur bei neuer Form.
        private val ringPfad = Path()
        private val seitenAussen = Path()
        private val schattenAussen = Path()
        private val hilfsPfad = Path()
        private var formSchluessel: FloatArray? = null
        private val schattenSchluessel = RectF()
        private val randFuellung = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.MULTIPLY }
        private val strich = Paint().apply { style = Paint.Style.STROKE }

        private fun aussenPfade(context: Context, pfad: Path, flaeche: RectF) {
            val schluessel = pfad.approximate(0.5f)
            if (formSchluessel?.contentEquals(schluessel) == true) return
            formSchluessel = schluessel
            schattenSchluessel.setEmpty()
            // Randlinie: Strich der Breite RAND_DP um den Umriss, davon die Hälfte außen
            strich.strokeWidth = LiMaterial.dp(context, RAND_DP)
            strich.getFillPath(pfad, hilfsPfad)
            ringPfad.reset()
            ringPfad.op(hilfsPfad, pfad, Path.Op.DIFFERENCE)
            // Seitenkanten: Fläche 1,25 dp seitlich verschoben, 0,75 dp eingezogen, nur außen
            seitenAussen.reset()
            val x = LiMaterial.dp(context, SEITE_X_DP)
            val ein = LiMaterial.dp(context, SEITE_SPREAD_DP)
            val sx = ((flaeche.width() - 2 * ein) / flaeche.width()).coerceAtLeast(0f)
            val sy = ((flaeche.height() - 2 * ein) / flaeche.height()).coerceAtLeast(0f)
            for (richtung in intArrayOf(-1, 1)) {
                seitenMatrix.setScale(sx, sy, flaeche.centerX(), flaeche.centerY())
                seitenMatrix.postTranslate(richtung * x, 0f)
                pfad.transform(seitenMatrix, seitenPfad)
                hilfsPfad.reset()
                hilfsPfad.op(seitenPfad, pfad, Path.Op.DIFFERENCE)
                seitenAussen.op(hilfsPfad, Path.Op.UNION)
            }
        }

        /**
         * Schatten des Kits unter [pfad] (Umriss von [flaeche] mit Eckenradius [eckePx]), vor der
         * Fläche zeichnen. Nur außerhalb der Fläche wie in Figma (Schatten hinter durchsichtigen
         * Flächen aus), gerechnet als weicher Abstand zur Form statt Weichzeichner – ein Zeichenschritt.
         */
        fun schattenZeichnen(
            canvas: Canvas,
            context: Context,
            pfad: Path,
            flaeche: RectF,
            eckePx: Float,
            alpha: Float,
            dunkel: Boolean,
        ) {
            // Kyant: Schatten 24 dp (σ wie Skia), Versatz radius/6, Schwarz 10 %
            val k = if (kyant) glas.kyantWerte(dunkel) else null
            val deckkraft = (if (k != null) k.schattenAlpha else if (dunkel) glas.schattenDunkel else glas.schattenHell) * alpha
            if (deckkraft <= 0f || flaeche.isEmpty || !canvas.isHardwareAccelerated) return
            val sigma = if (k != null) kyant(context).schattenSigmaPx(k) else LiMaterial.dp(context, glas.schattenRadiusDp) / 2f
            val y = if (k != null) kyant(context).schattenYPx(k) else LiMaterial.dp(context, SCHATTEN_Y_DP)
            val ecke = min(eckePx, min(flaeche.width(), flaeche.height()) / 2f).coerceAtLeast(0f)
            schattenShader.setFloatUniform("flaeche", flaeche.left, flaeche.top + y, flaeche.right, flaeche.bottom + y)
            schattenShader.setFloatUniform("ecke", ecke)
            schattenShader.setFloatUniform("eckform", eckform(ecke, min(flaeche.width(), flaeche.height()) / 2f))
            schattenShader.setFloatUniform("sigma", sigma)
            schattenShader.setFloatUniform("deckkraft", deckkraft)
            schattenFlaeche.set(flaeche)
            schattenFlaeche.offset(0f, y)
            schattenFlaeche.inset(-3 * sigma, -3 * sigma)
            aussenPfade(context, pfad, flaeche)
            if (schattenFlaeche != schattenSchluessel) {
                schattenSchluessel.set(schattenFlaeche)
                hilfsPfad.reset()
                hilfsPfad.addRect(schattenFlaeche, Path.Direction.CW)
                schattenAussen.reset()
                schattenAussen.op(hilfsPfad, pfad, Path.Op.DIFFERENCE)
            }
            canvas.drawPath(schattenAussen, schattenPaint)
        }

        private var kyantPinsel: LiGlasKyant? = null

        private fun kyant(context: Context): LiGlasKyant =
            kyantPinsel ?: LiGlasKyant(context.resources.displayMetrics.density).also { kyantPinsel = it }

        private var fingerX = 0f
        private var fingerY = 0f
        private var fingerStaerke = 0f

        /**
         * Berührung für die nächsten [kante]-Aufrufe: Lage in denselben Leinwandkoordinaten wie die
         * Fläche, [staerke] 0 (aus) bis 1 (gedrückt). Bleibt stehen, bis sie wieder gesetzt wird.
         */
        fun finger(x: Float, y: Float, staerke: Float) {
            fingerX = x
            fingerY = y
            fingerStaerke = staerke.coerceIn(0f, 1f)
        }

        /** Innenglanz und Lichtkante für [flaeche]; [alpha] wie die Fläche (0–1). Pinsel ist [kantenPaint]. */
        /**
         * [seitlich]: Licht von der Seite statt von oben links – Glanz an den senkrechten Kanten wie die
         * Kategorie-Kacheln der App-Mediathek am iPhone (Michelle 22.10.).
         */
        @JvmOverloads
        fun kante(context: Context, flaeche: RectF, eckePx: Float, alpha: Float, dunkel: Boolean, seitlich: Boolean = false): Paint {
            if (kyant) {
                val sichtbar = if (flaeche.isEmpty) 0f else alpha
                return kyant(context).glanzPaint(flaeche, eckePx, glas.kyantWerte(dunkel), sichtbar * lichtStaerke, lichtDrehung)
            }
            val ecke = min(eckePx, min(flaeche.width(), flaeche.height()) / 2f).coerceAtLeast(0f)
            // Leere Fläche (z. B. Suchkapsel bei Fortschritt 0): nichts zeichnen (Jean-Marie B4)
            val sichtbar = if (flaeche.isEmpty) 0f else alpha
            val staerke = (if (dunkel) glas.kanteDunkel else glas.kanteHell) * sichtbar * lichtStaerke *
                (if (debugKante >= 0f) debugKante else KANTE_FAKTOR)
            kantenShader.setFloatUniform("flaeche", flaeche.left, flaeche.top, flaeche.right, flaeche.bottom)
            kantenShader.setFloatUniform("ecke", ecke)
            kantenShader.setFloatUniform("eckform", eckform(ecke, min(flaeche.width(), flaeche.height()) / 2f))
            kantenShader.setFloatUniform("breite", LiMaterial.dp(context, glas.kanteDp))
            // Lichtachse, um [lichtDrehung] gedreht (Neigung des Geräts, 9030f59b)
            val lx = if (seitlich) LICHT_SEITE_X / LICHT_SEITE_LAENGE else LICHT_X / LICHT_LAENGE
            val ly = if (seitlich) LICHT_SEITE_Y / LICHT_SEITE_LAENGE else LICHT_Y / LICHT_LAENGE
            val c = kotlin.math.cos(lichtDrehung)
            val sn = kotlin.math.sin(lichtDrehung)
            kantenShader.setFloatUniform("licht", lx * c - ly * sn, lx * sn + ly * c)
            kantenShader.setFloatUniform("staerke", staerke)
            val innenglanz = if (debugInnenglanz >= 0f) debugInnenglanz else 1f
            kantenShader.setFloatUniform("glanz", (if (dunkel) glas.glanzDunkel else glas.glanzHell) * sichtbar * innenglanz)
            kantenShader.setFloatUniform("glanzVersatz", LiMaterial.dp(context, GLANZ_VERSATZ_DP))
            kantenShader.setFloatUniform("glanzWeich", LiMaterial.dp(context, GLANZ_WEICH_DP))
            kantenShader.setFloatUniform("glanzFein", glas.glanzFein * sichtbar * innenglanz)
            kantenShader.setFloatUniform("feinVersatz", LiMaterial.dp(context, GLANZ_FEIN_VERSATZ_DP))
            kantenShader.setFloatUniform("feinWeich", LiMaterial.dp(context, GLANZ_FEIN_WEICH_DP))
            val fest = debugFingerStaerke >= 0f
            kantenShader.setFloatUniform(
                "finger",
                if (fest) flaeche.left + debugFingerX * flaeche.width() else fingerX,
                if (fest) flaeche.top + debugFingerY * flaeche.height() else fingerY,
            )
            kantenShader.setFloatUniform(
                "fingerStaerke",
                (if (fest) debugFingerStaerke else fingerStaerke) * (if (dunkel) FINGER_DUNKEL else FINGER_HELL) * sichtbar,
            )
            kantenShader.setFloatUniform("fingerRadius", LiMaterial.dp(context, FINGER_RADIUS_DP))
            kantenShader.setFloatUniform(
                "flaechenGlanz",
                (if (debugFlaechenGlanz >= 0f) debugFlaechenGlanz else if (linsenkurve()) 0f else FLAECHEN_GLANZ) * sichtbar,
            )
            kantenShader.setFloatUniform("randGlanz", (if (debugRandGlanz >= 0f) debugRandGlanz else RAND_GLANZ) * sichtbar)
            kantenShader.setFloatUniform("randBreite", LiMaterial.dp(context, RAND_GLANZ_BREITE_DP))
            kantenShader.setFloatUniform("fase", fase(context, min(flaeche.width(), flaeche.height()) / 2f))
            kantenShader.setFloatUniform("funkeln", (if (debugFunkeln >= 0f) debugFunkeln else FUNKELN) * sichtbar)
            return kantenPaint
        }

        /**
         * BURN-Band für [flaeche] ([LiGlas.burnHell]/[LiGlas.burnDunkel]), nach der Füllung und vor oder
         * nach [kante] mit demselben Umriss zeichnen; null, wenn die Stufe keins hat.
         */
        fun burn(context: Context, flaeche: RectF, eckePx: Float, alpha: Float, dunkel: Boolean): Paint? {
            val farbe = if (dunkel) glas.burnDunkel else glas.burnHell
            if (kyant || farbe == 0 || flaeche.isEmpty || alpha <= 0f) return null
            val ecke = min(eckePx, min(flaeche.width(), flaeche.height()) / 2f).coerceAtLeast(0f)
            burnShader.setFloatUniform("flaeche", flaeche.left, flaeche.top, flaeche.right, flaeche.bottom)
            burnShader.setFloatUniform("ecke", ecke)
            burnShader.setFloatUniform("eckform", eckform(ecke, min(flaeche.width(), flaeche.height()) / 2f))
            burnShader.setFloatUniform("burnVersatz", LiMaterial.dp(context, BURN_VERSATZ_DP))
            burnShader.setFloatUniform("burnWeich", LiMaterial.dp(context, BURN_WEICH_DP))
            burnShader.setFloatUniform(
                "farbe",
                android.graphics.Color.red(farbe) / 255f,
                android.graphics.Color.green(farbe) / 255f,
                android.graphics.Color.blue(farbe) / 255f,
            )
            burnShader.setFloatUniform("staerke", alpha * android.graphics.Color.alpha(farbe) / 255f)
            return burnPaint
        }

        private companion object {
            val LICHT_LAENGE = sqrt(LICHT_X * LICHT_X + LICHT_Y * LICHT_Y)
            val LICHT_SEITE_LAENGE = sqrt(LICHT_SEITE_X * LICHT_SEITE_X + LICHT_SEITE_Y * LICHT_SEITE_Y)
        }
    }
}

/** Abstand zum Rand einer abgerundeten Fläche (negativ innen) und Richtung nach außen. */
private const val FORM_AGSL = """
uniform float4 flaeche;
uniform float ecke;
uniform float eckform;

// Ecke als Superellipse |q/r|^n (eckform = n > 2) oder Kreis; Abstand erster Ordnung f / |∇f|, damit
// Tiefe und Normale für Brechung und Glanz aus derselben Form kommen
float abstand(float2 p, float2 h, float r) {
    float2 q = abs(p) - h + r;
    if (eckform > 2.0 && q.x > 0.0 && q.y > 0.0 && r > 0.0) {
        float2 a = q / r;
        float s = pow(pow(a.x, eckform) + pow(a.y, eckform), 1.0 / eckform);
        float2 g = float2(pow(a.x, eckform - 1.0), pow(a.y, eckform - 1.0)) * pow(max(s, 0.0001), 1.0 - eckform);
        return (s - 1.0) * r / max(length(g), 0.0001);
    }
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

// Richtung nach außen; auf der Mittellinie einer Kapsel ist der Gradient null, dann die kürzere Achse
float2 aussen(float2 p, float2 h, float r) {
    float2 q = abs(p) - h + r;
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (eckform > 2.0 && q.x > 0.0 && q.y > 0.0) {
        return s * normalize(float2(pow(q.x, eckform - 1.0), pow(q.y, eckform - 1.0)) + 0.000001);
    }
    if (q.x > 0.0 && q.y > 0.0) return s * normalize(q);
    return q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y);
}

// Innerer Schatten wie Figma: Spread −40 vergrößert das Loch um 40 (Ecke mit), um [dy] verschoben;
// wo es die Fläche nicht deckt, liegt der Schatten – ein weicher Saum oben bzw. unten, stärker an den
// Rundungen. (0.2.123/0.2.124 hatten das Loch eingerückt: senkrechte Bänder an den Enden, Michelle)
float innen(float2 p, float2 h, float dy, float spread, float weich) {
    float d = abstand(p - float2(0.0, dy), h + spread, ecke + spread);
    return smoothstep(-weich, weich, d);
}
"""

private const val LINSE_AGSL = """
uniform shader inhalt;
uniform shader scharf;
uniform float radial;
uniform float linse;
uniform float staerke;
uniform float farbsaum;
uniform float richtung;
uniform float woelbung;
uniform float lupe;
uniform float2 glanzAchse;
uniform float glanzlicht;
uniform float glanzBuendel;
uniform float glanzBand;
uniform float snellius;
uniform float snelliusRand;
uniform float randExpo;
uniform float kurve;
uniform float kurvePt[13];
uniform float kurveSkala;
uniform float bandFrost;
uniform float grundFrost;
uniform float bandFlach;
uniform float saumAus;
$FORM_AGSL
// Versatz der Blender-Kurve in pt bei Tiefe [t] pt: Stützstellen 0, 1, … 11, 11,6, linear dazwischen
float kurveBei(float t) {
    float v = 0.0;
    for (int i = 0; i < 12; i++) {
        float a = float(i);
        float b = i == 11 ? 11.6 : a + 1.0;
        if (t >= a && t < b) v = mix(kurvePt[i], kurvePt[i + 1], (t - a) / (b - a));
    }
    return v;
}
// Fassung an [pos], zum Rand hin die schärfere ([w] = Anteil der Stufe)
half4 abtasten(float2 pos, float w) {
    half4 c = inhalt.eval(pos);
    if (radial > 0.0) c = mix(scharf.eval(pos), c, w);
    return c;
}
// Zusätzlich weich um [s] px: Mitte und Ring aus 8 Abtastungen (Rand-Frost der Linsenkurve)
half4 weich(float2 pos, float w, float s) {
    if (s < 0.5) return abtasten(pos, w);
    half4 c = abtasten(pos, w) * 0.2;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.785398;
        c += abtasten(pos + float2(cos(a), sin(a)) * s * 1.2, w) * 0.1;
    }
    return c;
}
// sRGB ↔ CIE-Lab (D65) für das Glanzlicht, nach liquid-glass-studio lib/color.glsl
float zuLinear(float a) { return a > 0.04045 ? pow((a + 0.055) / 1.055, 2.4) : a / 12.92; }
float zuSrgb(float a) { return a <= 0.0031308 ? 12.92 * a : 1.055 * pow(a, 0.41666666666) - 0.055; }
float labF(float x) { return x > 0.00885645167 ? pow(x, 0.333333333) : 7.78703703704 * x + 0.13793103448; }
float labFi(float x) { return x > 0.206897 ? x * x * x : 0.12841854934 * (x - 0.137931034); }
float3 zuLab(float3 c) {
    float3 l = float3(zuLinear(c.r), zuLinear(c.g), zuLinear(c.b));
    float fx = labF(dot(l, float3(0.4124, 0.3576, 0.1805)) / 0.95045592705);
    float fy = labF(dot(l, float3(0.2126, 0.7152, 0.0722)));
    float fz = labF(dot(l, float3(0.0193, 0.1192, 0.9505)) / 1.08905775076);
    return float3(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz));
}
float3 ausLab(float3 lab) {
    float fy = (lab.x + 16.0) / 116.0;
    float3 x = float3(0.95045592705 * labFi(fy + lab.y / 500.0), labFi(fy), 1.08905775076 * labFi(fy - lab.z / 200.0));
    float3 l = float3(
        dot(x, float3(3.2406255, -1.537208, -0.4986286)),
        dot(x, float3(-0.9689307, 1.8757561, 0.0415175)),
        dot(x, float3(0.0557101, -0.2040211, 1.0569959)));
    return clamp(float3(zuSrgb(l.r), zuSrgb(l.g), zuSrgb(l.b)), 0.0, 1.0);
}
// Glanzlicht an zwei gegenüberliegenden Ecken längs [glanzAchse], Farbe aus dem Grund (LCH +150 / +30)
half4 glanzlichtAuf(half4 o, float2 p, float2 h, float tiefe) {
    if (glanzlicht <= 0.0 || tiefe >= glanzBand || o.a <= 0.0) return o;
    float c = dot(aussen(p, h, ecke), glanzAchse);
    float winkel = clamp(pow(c * c, glanzBuendel) * 1.2 * (c < 0.0 ? 0.8 : 1.0) * glanzlicht, 0.0, 1.0);
    // Vorlage: (1,2 − Tiefe/Band·1,2)^5 – voll bis gut 1 dp, nach 6,5 dp aus
    float geo = clamp(pow(1.2 * (1.0 - max(tiefe, 0.0) / glanzBand), 5.0), 0.0, 1.0);
    float m = winkel * geo;
    if (m <= 0.0) return o;
    float3 farbe = float3(o.rgb) / float(o.a);
    float3 lab = zuLab(farbe);
    float chroma = length(lab.yz);
    // Chroma +30 nur auf Farbe: auf Grau hat der Farbton keine Richtung (Vorlage: dann Rosa, Annahme)
    float zuwachs = 30.0 * m * smoothstep(0.0, 8.0, chroma);
    lab.yz *= chroma > 0.001 ? (chroma + zuwachs) / chroma : 1.0;
    lab.x = min(lab.x + 150.0 * m, 120.0);
    return half4(half3(mix(farbe, ausLab(lab), m) * float(o.a)), o.a);
}
half4 main(float2 xy) {
    float2 h = (flaeche.zw - flaeche.xy) * 0.5;
    float2 p = xy - (flaeche.xy + h);
    // Wölbung wie eine flache konvexe Linse: zur Mitte hin herangeholt, mit dem Abstand von der Mitte
    // quadratisch zunehmend – gerade Linien bauchen zur Mitte (iPhone-Sperrcode über Streifen)
    float2 q = p / max(h, float2(1.0));
    float2 d = -p * woelbung * min(dot(q, q), 1.0);
    // Lupe: gleichmäßig vergrößert wie ein dicker Glasstein (physische Vorlagen)
    d -= p * lupe;
    float tiefe = -abstand(p, h, ecke);
    // Randanteil getrennt: nur er bekommt den Farbsaum (Wölbung und Lupe wirken auf der ganzen Fläche,
    // ein Saum daraus wäre Regenbogen-Rauschen überall; Dispersion nur im Randband wie liquid-glass-studio)
    float2 rand = float2(0.0);
    float saum = farbsaum;
    float frost = grundFrost;
    if (kurve > 0.0 && tiefe < linse) {
        // Blender-Platte: nach innen entlang der Normale; Normale aus einer Form mit Ecke ≥ Band, damit
        // sie im Band stetig bleibt – in den Ecken entstehen so die runden Lippen
        float2 n = aussen(p, h, min(max(ecke, linse), min(h.x, h.y)));
        float t = max(max(tiefe, 0.0) / kurveSkala, bandFlach);
        rand = -n * kurveBei(t) * kurveSkala;
        d += rand;
        if (saumAus > 0.0) saum *= smoothstep(0.0, saumAus, t);
        frost = max(grundFrost, bandFrost * length(rand));
    } else if (tiefe < linse) {
        // Kreisprofil: am Rand am stärksten, zur Mitte hin weich auf null
        float x = clamp(1.0 - max(tiefe, 0.0) / linse, 0.0, 1.0);
        float profil = 1.0 - sqrt(1.0 - x * x);
        // Snellius (Vorlage liquid-glass-studio): Einfall asin(x²), Versatz tan(θi − θt), am Rand 1
        if (snellius > 1.0) {
            float ti = asin(min(x * x, 1.0));
            profil = tan(ti - asin(sin(ti) / snellius)) / snelliusRand;
        }
        // Potenzprofil zum Eichen (Sehtest Olaf/Michelle): an der Kante 1, nach innen (1 − t)^expo
        if (randExpo > 0.0) profil = pow(x, randExpo);
        float v = profil * staerke * richtung;
        // Richtung aus einer runderen Form (Ecke × 1,5) und etwas Anteil zur Mitte, sonst knickt die
        // Verschiebung an den Diagonalen der Ecken sichtbar ab
        float2 n = aussen(p, h, min(ecke * 1.5, min(h.x, h.y)));
        n = normalize(n + 0.3 * p / max(length(p), 1.0));
        // nach außen abtasten wie der Rand eines Tropfens: Was neben der Fläche liegt, erscheint im Rand
        // (iPhone-Dock iOS 26.5: der blaue Streifen über dem Dock als helle Linie in dessen Oberkante)
        rand = n * v;
        d += rand;
    }
    // Radialer Frost: zur Mitte die Fassung der Stufe, zum Rand die schärfere
    float w = 1.0 - radial * min(dot(q, q), 1.0);
    half4 g = weich(xy + d, w, frost);
    if (saum <= 0.0 || (rand.x == 0.0 && rand.y == 0.0)) return glanzlichtAuf(g, p, h, tiefe);
    half4 r = weich(xy + d + rand * saum, w, frost);
    half4 b = weich(xy + d - rand * saum, w, frost);
    return glanzlichtAuf(half4(r.r, g.g, b.b, g.a), p, h, tiefe);
}
"""

// Gaußscher Schatten einer abgerundeten Fläche, genähert über den Abstand: 1 − Φ(d / σ),
// Φ über tanh (Abweichung < 1 %; 0,5 − 0,5·tanh t = 1 / (e^2t + 1)). Für Ecken klein gegen σ etwas zu hell, bei Kit-Maßen nicht sichtbar.
private const val SCHATTEN_AGSL = """
uniform float sigma;
uniform float deckkraft;
$FORM_AGSL
half4 main(float2 xy) {
    float2 h = (flaeche.zw - flaeche.xy) * 0.5;
    float2 p = xy - (flaeche.xy + h);
    float d = abstand(p, h, ecke);
    float x = d / sigma;
    // tanh(t) = 1 − 2 / (e^2t + 1); tanh selbst ist in AGSL nicht sicher vorhanden; t begrenzt gegen Überlauf
    float t = clamp(0.7978845608 * x * (1.0 + 0.044715 * x * x), -10.0, 10.0);
    float a = deckkraft * (1.0 / (exp(2.0 * t) + 1.0));
    return half4(0.0, 0.0, 0.0, a);
}
"""

private const val KANTE_AGSL = """
uniform float breite;
uniform float2 licht;
uniform float staerke;
uniform float glanz;
uniform float glanzVersatz;
uniform float glanzWeich;
uniform float glanzFein;
uniform float feinVersatz;
uniform float feinWeich;
uniform float2 finger;
uniform float fingerStaerke;
uniform float fingerRadius;
uniform float flaechenGlanz;
uniform float randGlanz;
uniform float randBreite;
uniform float fase;
uniform float funkeln;
$FORM_AGSL
half4 main(float2 xy) {
    float2 h = (flaeche.zw - flaeche.xy) * 0.5;
    float2 p = xy - (flaeche.xy + h);
    float tiefe = -abstand(p, h, ecke);
    float band = 1.0 - smoothstep(0.0, breite, tiefe);
    // hell, wo der Rand zum Licht zeigt, schwächer gegenüber (Gegenlicht), dazwischen kaum
    float d = dot(aussen(p, h, ecke), licht);
    float a = band * staerke * (d > 0.0 ? pow(d, 1.5) : 0.45 * pow(-d, 1.5));
    // Flächen-Glanz (e5f3627c, iPhone-Ordner): breiter Schimmer über die gewölbte Fläche, zu den Seiten
    // hin stärker, auf der Lichtseite kräftiger – wie Licht, das über das Glas streift
    float2 q = p / max(h, float2(1.0));
    float r = min(length(q), 1.0);
    float zumLicht = r > 0.0 ? max(dot(q / max(length(q), 0.001), licht), 0.0) : 0.0;
    a += flaechenGlanz * r * r * (0.5 + 0.5 * zumLicht);
    // Rand-Glanz: der Wölbung folgend, deutlich breiter als die Lichtkante, beidseitig mit Lichtseite
    float rand = 1.0 - smoothstep(0.0, randBreite, tiefe);
    a += randGlanz * rand * rand * (0.45 + 0.55 * max(d, 0.0));
    // Funkeln: scharfes Glanzlicht auf der gerundeten Fase, wo ihre Neigung zum Licht steht – kräftig auf
    // der Lichtseite, schwächer gegenüber (yanko_5/8/11)
    if (funkeln > 0.0 && fase > 1.0) {
        float f = (tiefe - 0.3 * fase) / (0.13 * fase);
        float streif = exp(-f * f);
        a += funkeln * streif * (pow(max(d, 0.0), 3.0) + 0.35 * pow(max(-d, 0.0), 3.0));
    }
    // Kit: zwei innere Schatten (y +40 und −40) addieren ihre Helligkeit
    a += glanz * (innen(p, h, glanzVersatz, glanzVersatz, glanzWeich) + innen(p, h, -glanzVersatz, glanzVersatz, glanzWeich));
    // Kit-Dock: feiner Glanz, Spread 0 – ein Saum von 1,25 oben und unten innen
    if (glanzFein > 0.0) {
        a += glanzFein * (innen(p, h, feinVersatz, 0.0, feinWeich) + innen(p, h, -feinVersatz, 0.0, feinWeich));
    }
    // Berührung: weicher runder Lichtfleck um den Finger (Annahme), an der Kante etwas kräftiger,
    // damit das Licht wie bei iOS in den Rand läuft
    if (fingerStaerke > 0.0) {
        float r = length(xy - finger) / fingerRadius;
        float fleck = 1.0 - smoothstep(0.0, 1.0, r);
        a += fingerStaerke * fleck * (1.0 + band);
    }
    a = clamp(a, 0.0, 1.0);
    return half4(a, a, a, a);
}
"""

// BURN-Band (Kit: Inner Shadow y +40, r 30, Spread −40, LINEAR_BURN) für einen MULTIPLY-Pinsel:
// vormultipliziert (Farbe · m, m), damit MULTIPLY außerhalb des Bands (m = 0) nichts ändert und im
// Band Ziel · (1 − m · (1 − Farbe)) ergibt
private const val BURN_AGSL = """
uniform float burnVersatz;
uniform float burnWeich;
uniform float3 farbe;
uniform float staerke;
$FORM_AGSL
half4 main(float2 xy) {
    float2 h = (flaeche.zw - flaeche.xy) * 0.5;
    float2 p = xy - (flaeche.xy + h);
    float m = clamp(staerke * innen(p, h, burnVersatz, burnVersatz, burnWeich), 0.0, 1.0);
    return half4(half3(farbe * m), half(m));
}
"""
