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

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi

/** Zeichenwege, die keine App-Teile brauchen. Das vorab unscharfe Bild bleibt in der App (LiLaunch). */
object LiMaterialEffekt {

    /**
     * Echte Unschärfe für eine View, hinter der sich etwas bewegt (offener Ordner über Symbolen):
     * Unschärfe, dann Sättigung. Die Schichten zeichnet die Fläche selbst ([LiMaterial.Rezept.zeichnen]).
     * Null, wenn keine Unschärfe möglich ist – dann [LiMaterial.Aussehen.ersatz] zeichnen.
     */
    @JvmStatic
    fun renderEffect(aussehen: LiMaterial.Aussehen): RenderEffect? {
        if (!aussehen.unschaerfe || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return renderEffect31(aussehen.radiusPx, aussehen.saettigung)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun renderEffect31(radiusPx: Float, saettigung: Float): RenderEffect {
        val blur = RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
        if (saettigung == 1f) return blur
        val matrix = ColorMatrix().apply { setSaturation(saettigung) }
        return RenderEffect.createChainEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix)), blur)
    }

    /**
     * Fensterunschärfe (Tastatur, Dialoge): Das System macht alles hinter dem Fenster unscharf.
     * Das Fenster muss durchscheinend und nur so groß wie die Fläche sein (LiBoard bea5d6cf),
     * sonst verschwimmt der ganze Bildschirm. Gibt zurück, ob Unschärfe aktiv ist; sonst soll die
     * Fläche [LiMaterial.Aussehen.ersatz] zeichnen.
     */
    @JvmStatic
    fun fensterUnschaerfe(window: Window, aussehen: LiMaterial.Aussehen): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        // Fensterunschärfe braucht SurfaceFlinger – das In-App-Glas allein reicht nicht (Erikas g84, 11.11.2026).
        val radius = if (aussehen.unschaerfe && LiMaterialRegel.fensterUnschaerfeMoeglich(window.context)) aussehen.radiusPx.toInt() else 0
        window.setBackgroundBlurRadius(radius)
        return radius > 0
    }

    /** Unschärfe hinter einem Dialogfenster (Ordner, Menü als eigenes Fenster). */
    @JvmStatic
    fun hinterFensterUnschaerfe(window: Window, radiusPx: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (radiusPx > 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = radiusPx }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }
}
