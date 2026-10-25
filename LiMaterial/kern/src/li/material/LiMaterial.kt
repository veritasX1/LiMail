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
import android.content.res.Configuration
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.util.TypedValue
import kotlin.math.roundToInt

/**
 * Dunkle Stufen drücken helle Hintergründe herunter: iOS-Materialien haben dafür eine
 * Helligkeitskurve, die Sketch nicht abbildet. Erstwert aus der Lesbarkeit: Weiß ≥ 4,5:1 auch auf
 * weißem Bild (255 · 0,59 · f + 64 · 0,41 ≤ 118). Michelle 0.2.98, kein iOS-Beleg. Auf Dateiebene,
 * weil die Enum-Einträge den Companion noch nicht lesen dürfen.
 */
private const val DUNKEL_HELLIGKEIT = 0.6f

/**
 * Materialstufen wie iOS 18 (ultraThin … chrome). Ein Element nennt nur seine Stufe, alle Werte
 * stehen hier (Karte 54abdfce). Wie gezeichnet wird, entscheidet die App: vorab unscharfes Bild
 * (LiLaunch), [LiMaterialEffekt.renderEffect] oder [LiMaterialEffekt.fensterUnschaerfe] (LiBoard).
 *
 * Werte aus Apples Vorlage „iOS 18 – Design Templates“ (Sketch, gemeinsame Stile „Vibrant
 * Backgrounds“), ausgelesen von Richard, geprüft von Michelle (20.10.2026, ios18-materialien.md).
 * Hell liegen zwei Schichten über dem Hintergrund, die untere im Mischmodus „Plus Lighter“, dazu
 * mehr Sättigung. Dunkel ist es eine Schicht #404040. Nicht in der Vorlage belegt sind [ORDNER]
 * und die Ersatzflächen, dort gelten die LiLaunch-Werte.
 */
enum class LiMaterial(
    /** Unschärferadius in dp (Vorlage: Radius in pt; ob das dem Sigma entspricht, ist nicht belegt). */
    val radiusDp: Float,
    val hell: Rezept,
    val dunkel: Rezept,
    /** Deckende Fläche, wenn keine Unschärfe möglich ist („Transparenz reduzieren“), hell / dunkel. */
    val ersatzHell: Int,
    val ersatzDunkel: Int,
) {
    /** Seitenpunkte mit Platte. Vorlage hell Radius 30, hier wie alle 50 (eine Fassung). */
    ULTRA_THIN(
        50f,
        Rezept(1f, Schicht(0x12FFFFFF, plus = true), Schicht(0x08FFFFFF)),
        Rezept(1f, Schicht(0x33404040), helligkeit = DUNKEL_HELLIGKEIT),
        0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt(),
    ),

    /** Suchfeld, Mitteilungen, „Heute“-Kacheln. */
    THIN(
        50f,
        Rezept(1.455f, Schicht(0x0DFFFFFF, plus = true), Schicht(0x66FFFFFF)),
        Rezept(1f, Schicht(0x42404040), helligkeit = DUNKEL_HELLIGKEIT),
        0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt(),
    ),

    /** Kontextmenüs, Aktionsblatt, Alert (hell). */
    REGULAR(
        50f,
        Rezept(1.208f, Schicht(0x40FFFFFF, plus = true), Schicht(0x99FFFFFF.toInt())),
        Rezept(1f, Schicht(0x69404040), helligkeit = DUNKEL_HELLIGKEIT),
        0xFFF0F0F0.toInt(), 0xFF2C2C2E.toInt(),
    ),

    /** Blätter (Anpassen, Widget-Galerie), Alert (dunkel). */
    THICK(
        50f,
        Rezept(1.001f, Schicht(0x57FFFFFF, plus = true), Schicht(0xD6FFFFFF.toInt())),
        Rezept(1f, Schicht(0x99404040.toInt()), helligkeit = DUNKEL_HELLIGKEIT),
        0xFFF2F2F7.toInt(), 0xFF1C1C1E.toInt(),
    ),

    /** Navigationsleiste in Vollbildseiten. Eigener Radius 17, nicht über die vorab unscharfe Fassung. */
    CHROME(
        17f,
        Rezept(1.099f, Schicht(0xBFFFFFFF.toInt())),
        Rezept(1f, Schicht(0x80000000.toInt())),
        0xFFF9F9F9.toInt(), 0xFF121212.toInt(),
    ),

    /** Dock iPhone: in der Vorlage ultraThin genannt, aber mit eigenen Werten. */
    DOCK(
        50f,
        Rezept(1f, Schicht(0x1CFFFFFF, plus = true), Schicht(0x1AFFFFFF)),
        Rezept(1f, Schicht(0x26FFFFFF, plus = true), Schicht(0x8C000000.toInt())),
        0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt(),
    ),

    /** Geschlossene Ordnerplatte: nicht in der Vorlage, LiLaunch-Werte (Michelle 0.2.69/0.2.92). */
    ORDNER(
        50f,
        Rezept(1f, Schicht(0x4DFFFFFF)),
        Rezept(1f, Schicht(0x59000000)),
        0xFFEDEDF0.toInt(), 0xFF3C3C3E.toInt(),
    );

    companion object {
        fun istDunkel(context: Context): Boolean =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES

        internal fun dp(context: Context, value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)
    }

    /** Eine Farbschicht über dem unscharfen Hintergrund; [plus] = Mischmodus „Plus Lighter“. */
    class Schicht(val farbe: Int, val plus: Boolean = false, val mischung: Mischung = if (plus) Mischung.PLUS else Mischung.NORMAL)

    /**
     * Mischmodi der Vorlagen (Sketch/Figma) mit Android-Entsprechung ab Android 10. LINEAR_DODGE =
     * [PLUS]; LINEAR_BURN hat Android nicht ([ABDUNKELN] kommt ihm bei hellen Farben am nächsten).
     */
    enum class Mischung { NORMAL, PLUS, AUFHELLEN, ABDUNKELN, LUMINANZ }

    /**
     * Werte eines Erscheinungsbilds: Sättigung des Hintergrunds, Schichten von unten nach oben,
     * [helligkeit] = Faktor auf den unscharfen Hintergrund vor den Schichten (1 = unverändert).
     */
    class Rezept(val saettigung: Float, vararg schichten: Schicht, val helligkeit: Float = 1f) {
        val schichten: List<Schicht> = schichten.toList()

        /** Faktor auf die Deckkraft aller Schichten (Glas-Füllung, LiGlas.FUELLUNG_FAKTOR). */
        @JvmField
        @Volatile
        var alphaFaktor = 1f

        /**
         * Zeichnet die Schichten in [path] über den schon gezeichneten Hintergrund, mit der
         * Deckkraft [alpha] (0–1). [paint] wird dafür verändert, ohne Zuteilung (für onDraw).
         */
        fun zeichnen(canvas: Canvas, path: Path, paint: Paint, alpha: Float = 1f) {
            for (schicht in schichten) {
                paint.color = schicht.farbe
                paint.alpha = (((schicht.farbe ushr 24) * alpha * alphaFaktor).roundToInt()).coerceIn(0, 255)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    paint.blendMode = when (schicht.mischung) {
                        Mischung.NORMAL -> null
                        Mischung.PLUS -> BlendMode.PLUS
                        Mischung.AUFHELLEN -> BlendMode.LIGHTEN
                        Mischung.ABDUNKELN -> BlendMode.DARKEN
                        Mischung.LUMINANZ -> BlendMode.LUMINOSITY
                    }
                }
                canvas.drawPath(path, paint)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) paint.blendMode = null
        }
    }

    /** Rezept für das aktuelle Erscheinungsbild, ohne Zuteilung (zum Zeichnen in onDraw). */
    fun rezept(context: Context): Rezept = if (istDunkel(context)) dunkel else hell

    /** Ersatzfläche für das aktuelle Erscheinungsbild, ohne Zuteilung. */
    fun ersatz(context: Context): Int = if (istDunkel(context)) ersatzDunkel else ersatzHell

    /** Werte für das aktuelle Erscheinungsbild und den Zustand der Systemunschärfe. */
    fun aufloesen(context: Context, dunkel: Boolean = istDunkel(context)): Aussehen {
        val unschaerfe = LiMaterialRegel.unschaerfeMoeglich(context)
        val rezept = if (dunkel) this.dunkel else hell
        return Aussehen(
            stufe = this,
            unschaerfe = unschaerfe,
            radiusPx = dp(context, radiusDp),
            saettigung = rezept.saettigung,
            rezept = rezept,
            ersatz = if (dunkel) ersatzDunkel else ersatzHell,
        )
    }

    /**
     * Ergebnis von [aufloesen]. Mit [unschaerfe] zeichnet die Fläche den unscharfen Hintergrund
     * (mit [saettigung]) plus die Schichten aus [rezept], sonst nur [ersatz].
     */
    data class Aussehen(
        val stufe: LiMaterial,
        val unschaerfe: Boolean,
        val radiusPx: Float,
        val saettigung: Float,
        val rezept: Rezept,
        val ersatz: Int,
    )

    /**
     * Unschärfe des ganzen Bildschirms hinter offenem Ordner, Menü, Seitenübersicht – bei iOS kein
     * Material, sondern Unschärfe plus Abdunkeln. Ohne Unschärfe stärker abgedunkelt (Michelle 0.2.45).
     */
    object Hintergrund {
        const val RADIUS_DP = 18f
        const val ABDUNKELN_HELL = 0.25f
        const val ABDUNKELN_DUNKEL = 0.4f
        const val ERSATZ_ABDUNKELN_HELL = 0.45f
        const val ERSATZ_ABDUNKELN_DUNKEL = 0.6f

        /**
         * Hinter den Schnellaktionen am Home-Bildschirm (Kontextmenü am Symbol), Vorlage „Home
         * Screen Quick Actions / Overlay“: Unschärfe 15 plus zwei Schichten statt Abdunkeln.
         */
        const val SCHNELLAKTIONEN_RADIUS_DP = 15f

        @JvmField
        val SCHNELLAKTIONEN_HELL = Rezept(1f, Schicht(0x0DFFFFFF), Schicht(0x12000000))

        @JvmField
        val SCHNELLAKTIONEN_DUNKEL = Rezept(1f, Schicht(0x0DFFFFFF), Schicht(0x33000000))

        @JvmStatic
        fun schnellaktionen(context: Context): Rezept =
            if (istDunkel(context)) SCHNELLAKTIONEN_DUNKEL else SCHNELLAKTIONEN_HELL

        /**
         * Vorschau-Menüs in Apps (Vorlage „Contextual Menus / Screen Overlay“): nur Schwarz, ohne
         * Unschärfe. Das Bearbeiten-Menü im Wackelmodus lässt den Hintergrund ganz unverändert.
         */
        const val MENUE_ABDUNKELN_HELL = 0.4f
        const val MENUE_ABDUNKELN_DUNKEL = 0.6f

        /** Deckkraft (0–1) der schwarzen Abdunklung. */
        fun abdunkeln(context: Context, dunkel: Boolean = istDunkel(context)): Float =
            if (LiMaterialRegel.unschaerfeMoeglich(context)) {
                if (dunkel) ABDUNKELN_DUNKEL else ABDUNKELN_HELL
            } else {
                if (dunkel) ERSATZ_ABDUNKELN_DUNKEL else ERSATZ_ABDUNKELN_HELL
            }
    }

}
