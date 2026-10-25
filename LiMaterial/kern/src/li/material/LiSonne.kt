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

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Sonnenstand offline aus Ort und Zeit (LiLaunch 3db787cd, Olaf 23.10.: „licht folgt der sonne … als ob der glanz
 * von der realen sonne kommt“). Rechenweg der NOAA (Solar Calculator, nach Meeus „Astronomical Algorithms“),
 * genau auf etwa 0,01° zwischen 1800 und 2100 – für Licht auf Glas mehr als genug. Ohne Lichtbrechung der Luft.
 * Eigene Umsetzung der veröffentlichten Formeln, keine Netzverbindung.
 */
object LiSonne {

    /** Azimut (Grad, ab Nord im Uhrzeigersinn) und Höhe über dem Horizont (Grad) am Ort zur Zeit [utcMillis]. */
    @JvmStatic
    fun stand(breiteGrad: Double, laengeGrad: Double, utcMillis: Long): DoubleArray {
        val jd = utcMillis / 86_400_000.0 + 2_440_587.5
        val t = (jd - 2_451_545.0) / 36_525.0
        val l0 = norm360(280.46646 + t * (36_000.76983 + t * 0.0003032))
        val m = 357.52911 + t * (35_999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val mr = rad(m)
        val c = sin(mr) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(2 * mr) * (0.019993 - 0.000101 * t) + sin(3 * mr) * 0.000289
        val omega = rad(125.04 - 1_934.136 * t)
        val lambda = rad(l0 + c - 0.00569 - 0.00478 * sin(omega))
        val eps0 = 23.0 + (26.0 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60.0) / 60.0
        val eps = rad(eps0 + 0.00256 * cos(omega))
        val dekl = asin(sin(eps) * sin(lambda))
        // Zeitgleichung in Minuten
        val y = tan(eps / 2).let { it * it }
        val l0r = rad(l0)
        val zeitgleichung = 4 * grad(
            y * sin(2 * l0r) - 2 * e * sin(mr) + 4 * e * y * sin(mr) * cos(2 * l0r) -
                0.5 * y * y * sin(4 * l0r) - 1.25 * e * e * sin(2 * mr),
        )
        val utcMinuten = ((utcMillis % 86_400_000L + 86_400_000L) % 86_400_000L) / 60_000.0
        val wahreSonnenzeit = norm(utcMinuten + zeitgleichung + 4 * laengeGrad, 1_440.0)
        val stundenwinkel = rad(wahreSonnenzeit / 4 - 180)
        val phi = rad(breiteGrad)
        val cosZenit = (sin(phi) * sin(dekl) + cos(phi) * cos(dekl) * cos(stundenwinkel)).coerceIn(-1.0, 1.0)
        val zenit = acos(cosZenit)
        val azimut = norm360(
            grad(atan2(sin(stundenwinkel), cos(stundenwinkel) * sin(phi) - tan(dekl) * cos(phi))) + 180,
        )
        return doubleArrayOf(azimut, 90 - grad(zenit))
    }

    /**
     * Richtung zur Sonne als Einheitsvektor in Welt-Koordinaten wie SensorManager.getRotationMatrix (x Osten,
     * y Norden, z oben), aus [azimutGrad] (ab geografisch Nord) und [hoeheGrad].
     */
    @JvmStatic
    fun richtung(azimutGrad: Double, hoeheGrad: Double, aus: FloatArray = FloatArray(3)): FloatArray {
        val az = rad(azimutGrad)
        val h = rad(hoeheGrad)
        aus[0] = (cos(h) * sin(az)).toFloat()
        aus[1] = (cos(h) * cos(az)).toFloat()
        aus[2] = sin(h).toFloat()
        return aus
    }

    private fun rad(g: Double) = g * PI / 180
    private fun grad(r: Double) = r * 180 / PI
    private fun norm360(g: Double) = norm(g, 360.0)
    private fun norm(x: Double, m: Double) = ((x % m) + m) % m
}
