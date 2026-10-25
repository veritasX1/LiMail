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

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Ecken mit Glättung wie Figmas „Corner smoothing“ (Kit 27: Glasflächen 60 %, 5bcd0bf6). Rechenweg
 * aus Figmas Beitrag „Desperately seeking squircles“ (2018): Die Rundung beginnt schon bei
 * p = (1 + s)·r vor dem Eckpunkt; eine kubische Kurve führt in einen Kreisbogen von 90°·(1 − s)
 * und eine zweite wieder hinaus. Reicht die halbe Kante nicht (Kapsel), sinkt die Glättung wie in
 * Figma, bis p genau die halbe Kante ist.
 */
object LiEcke {
    /** Kit 27: Glättung der Glasflächen. */
    const val KIT_GLAETTUNG = 0.6f

    private fun rad(grad: Float) = Math.toRadians(grad.toDouble()).toFloat()

    /** Fügt [pfad] das Rechteck [f] mit Eckenradius [radius] und Glättung [glaettung] (0–1) hinzu, im Uhrzeigersinn. */
    @JvmStatic
    @JvmOverloads
    fun rechteck(pfad: Path, f: RectF, radius: Float, glaettung: Float = KIT_GLAETTUNG) {
        val budget = min(f.width(), f.height()) / 2f
        val r = min(radius, budget)
        if (r <= 0f) {
            pfad.addRect(f, Path.Direction.CW)
            return
        }
        val s = min(glaettung, (budget / r - 1f).coerceAtLeast(0f))
        val p = min((1 + s) * r, budget)
        val bogen = 90f * (1 - s)
        val sehne = sin(rad(bogen / 2)) * r * sqrt(2f)
        val alpha = (90f - bogen) / 2
        val p3p4 = r * tan(rad(alpha / 2))
        val beta = 45f * s
        val c = p3p4 * cos(rad(beta))
        val d = c * tan(rad(beta))
        val b = (p - sehne - c - d) / 3
        val a = 2 * b
        val l = f.left
        val t = f.top
        val rr = f.right
        val bo = f.bottom
        pfad.moveTo(l + p, t)
        // Ecken im Uhrzeigersinn: Richtung der kommenden Kante (dx, dy), der folgenden (nx, ny), Winkel der kommenden
        ecke(pfad, rr, t, 1f, 0f, 0f, 1f, 0f, p, a, b, c, d, sehne, r, bogen)
        ecke(pfad, rr, bo, 0f, 1f, -1f, 0f, 90f, p, a, b, c, d, sehne, r, bogen)
        ecke(pfad, l, bo, -1f, 0f, 0f, -1f, 180f, p, a, b, c, d, sehne, r, bogen)
        ecke(pfad, l, t, 0f, -1f, 1f, 0f, 270f, p, a, b, c, d, sehne, r, bogen)
        pfad.close()
    }

    /**
     * Rechteck mit Superellipsen-Ecken |u/r|^n + |v/r|^n = 1 (stetige Krümmung, Michelle/Olaf 23.10.: am
     * Übergang Gerade–Kreisbogen knickt der Glanz), [untenGerade] = unten ohne Rundung (Blätter). Gleiche
     * Form wie FORM_AGSL bei eckform = [n], damit Umriss, Brechung und Glanz zusammenpassen.
     */
    @JvmStatic
    @JvmOverloads
    fun superellipse(pfad: Path, f: RectF, radius: Float, n: Float, untenGerade: Boolean = false) {
        val r = min(radius, min(f.width(), f.height()) / 2f)
        if (r <= 0f) {
            pfad.addRect(f, Path.Direction.CW)
            return
        }
        // Ecken im Uhrzeigersinn ab oben rechts; Mittelpunkt (cx, cy), Richtung (sx, sy) nach außen
        val ecken = arrayOf(
            floatArrayOf(f.right - r, f.top + r, 1f, -1f, -90f),
            floatArrayOf(f.right - r, f.bottom - r, 1f, 1f, 0f),
            floatArrayOf(f.left + r, f.bottom - r, -1f, 1f, 90f),
            floatArrayOf(f.left + r, f.top + r, -1f, -1f, 180f),
        )
        pfad.moveTo(f.left + r, f.top)
        for ((i, e) in ecken.withIndex()) {
            val unten = i == 1 || i == 2
            if (untenGerade && unten) {
                pfad.lineTo(if (i == 1) f.right else f.left, f.bottom)
                continue
            }
            for (k in 0..SCHRITTE) {
                val t = rad(e[4] + 90f * k / SCHRITTE)
                val c = cos(t)
                val sn = sin(t)
                val x = Math.signum(c) * Math.pow(kotlin.math.abs(c).toDouble(), 2.0 / n).toFloat()
                val y = Math.signum(sn) * Math.pow(kotlin.math.abs(sn).toDouble(), 2.0 / n).toFloat()
                pfad.lineTo(e[0] + r * x, e[1] + r * y)
            }
        }
        pfad.close()
    }

    // Stützpunkte je Superellipsen-Ecke
    private const val SCHRITTE = 24

    private val oval = RectF()

    /**
     * Kante bis zur Ecke ([ex], [ey]) und die Ecke wie figma-squircle (draw.ts): Kurve (a, a+b,
     * a+b+c | 0, 0, d), Bogen mit Sehne [sehne] je Achse, Kurve (d, d, d | c, b+c, a+b+c). u läuft
     * entlang der kommenden Kante, v entlang der folgenden; Ecke im Ursprung.
     */
    private fun ecke(
        pfad: Path, ex: Float, ey: Float, dx: Float, dy: Float, nx: Float, ny: Float, winkel: Float,
        p: Float, a: Float, b: Float, c: Float, d: Float, sehne: Float, r: Float, bogen: Float,
    ) {
        fun x(u: Float, v: Float) = ex + u * dx + v * nx
        fun y(u: Float, v: Float) = ey + u * dy + v * ny
        pfad.lineTo(x(-p, 0f), y(-p, 0f))
        if (r <= 0f) {
            pfad.lineTo(ex, ey)
            return
        }
        pfad.cubicTo(x(-p + a, 0f), y(-p + a, 0f), x(-p + a + b, 0f), y(-p + a + b, 0f), x(-p + a + b + c, d), y(-p + a + b + c, d))
        // Bogen um den Eckmittelpunkt (u = −r, v = r), symmetrisch zur Diagonalen der Ecke
        val mx = x(-r, r)
        val my = y(-r, r)
        oval.set(mx - r, my - r, mx + r, my + r)
        pfad.arcTo(oval, winkel - 90f + (90f - bogen) / 2f, bogen, false)
        val u0 = -p + a + b + c + sehne
        val v0 = d + sehne
        pfad.cubicTo(x(u0 + d, v0 + c), y(u0 + d, v0 + c), x(u0 + d, v0 + b + c), y(u0 + d, v0 + b + c), x(0f, p), y(0f, p))
    }
}
