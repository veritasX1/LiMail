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

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import java.util.function.Consumer

/**
 * Die eine Stelle, die entscheidet, ob Unschärfe gezeichnet wird (LI-GESTALTUNG: schaltet das
 * System sie ab – Energiesparen, Bedienungshilfe, „Unschärfe auf Fensterebene zulassen“ aus –,
 * dann abgedunkelte, durchscheinende Fläche). `isCrossWindowBlurEnabled` deckt all das ab.
 *
 * „Transparenz reduzieren“ wie iOS (ad026645): Android hat dafür kein eigenes Signal, weder in
 * den Einstellungen noch in AccessibilityManager (geprüft bis API 37.2 und am moto g84). Deshalb
 * gilt erhöhter Kontrast als Wunsch nach deckenden Flächen – auch iOS macht Flächen bei „Kontrast
 * erhöhen“ deckender: Kontraststufe Mittel/Hoch (ab Android 14) oder „Text mit hohem Kontrast“
 * (ab Android 16).
 */
object LiMaterialRegel {

    /** Nur zum Messen: Unschärfe abschalten, als hätte das System sie abgeschaltet. */
    @JvmStatic
    @Volatile
    var erzwingeErsatz = false

    @JvmStatic
    fun unschaerfeMoeglich(context: Context): Boolean {
        if (erzwingeErsatz || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (kontrastErhoeht(context)) return false
        return context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled ?: false
    }

    /** Kontraststufe über Standard oder „Text mit hohem Kontrast“ an (siehe oben). */
    @JvmStatic
    fun kontrastErhoeht(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) > 0f
        ) {
            return true
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            context.getSystemService(AccessibilityManager::class.java)?.isHighContrastTextEnabled == true
    }

    /**
     * Meldet Änderungen (Energiesparen an/aus, Kontrast …) mit dem neuen Wert von
     * [unschaerfeMoeglich]. Rückgabe zum Abmelden; vor Android 12 tut sie nichts, dort gibt es
     * keine Unschärfe.
     */
    @JvmStatic
    fun beobachten(context: Context, aenderung: (Boolean) -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return {}
        val wm = context.getSystemService(WindowManager::class.java) ?: return {}
        val melden = { aenderung(unschaerfeMoeglich(context)) }
        val listener = Consumer<Boolean> { melden() }
        wm.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        val abmelden = mutableListOf({ wm.removeCrossWindowBlurEnabledListener(listener) })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(UiModeManager::class.java)?.let { ui ->
                val kontrast = UiModeManager.ContrastChangeListener { melden() }
                ui.addContrastChangeListener(context.mainExecutor, kontrast)
                abmelden += { ui.removeContrastChangeListener(kontrast) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            context.getSystemService(AccessibilityManager::class.java)?.let { am ->
                val text = AccessibilityManager.HighContrastTextStateChangeListener { melden() }
                am.addHighContrastTextStateChangeListener(context.mainExecutor, text)
                abmelden += { am.removeHighContrastTextStateChangeListener(text) }
            }
        }
        return { abmelden.forEach { it() } }
    }
}
