package io.github.veritasx1.limail.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.veritasx1.limail.R

/** Colors and type like Mail on iOS 18: Apple's system colors and label grays (light and dark), and
 *  Inter (free, close to SF Pro) – the same as LiCal and LiNotes. */
class Palette(val dark: Boolean, val elevated: Boolean = false) {
    val background = if (dark) Color(0xFF000000) else Color(0xFFFFFFFF)
    /** Grouped lists (Mailboxes, settings): gray page, white cells. Sheets in dark mode are "elevated" like on iOS –
     *  a lighter page and lighter cells, so the sheet stands apart from the black screen behind it. */
    val grouped = if (dark) (if (elevated) Color(0xFF1C1C1E) else Color(0xFF000000)) else Color(0xFFF2F2F7)
    val cell = if (dark) (if (elevated) Color(0xFF2C2C2E) else Color(0xFF1C1C1E)) else Color(0xFFFFFFFF)
    val label = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val tertiary = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val separator = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val fill = if (dark) Color(0x3D767680) else Color(0x1F767680)
    /** Tool bars (iOS 18: matt, the same as LiCal's). */
    val bar = if (dark) Color(0xFF121212) else Color(0xFFF9F9F9)
    /** Floating cards over the bar – undo, a minimized mail, menus (iOS 18's matt material, the same as LiCal's menu). */
    val material = if (dark) Color(0xFF252527) else Color(0xFFEDEDF0)
    val blue = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val orange = if (dark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
    val yellow = if (dark) Color(0xFFFFD60A) else Color(0xFFFFCC00)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
    val purple = if (dark) Color(0xFFBF5AF2) else Color(0xFFAF52DE)
    val gray = Color(0xFF8E8E93)
    /** Apple's flag colours in Apple's order (red, orange, yellow, green, blue, purple, grey) – card 97fb02dd. */
    val flags = listOf(red, orange, yellow, if (dark) Color(0xFF30D158) else Color(0xFF34C759), blue,
        if (dark) Color(0xFFBF5AF2) else Color(0xFFAF52DE), gray)
}

val LocalPalette = staticCompositionLocalOf { Palette(false) }

@Composable
fun palette() = LocalPalette.current

/** Content of a sheet: elevated colours (dark mode). */
@Composable
fun Elevated(content: @Composable () -> Unit) {
    val p = palette()
    androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides Palette(p.dark, elevated = true), content = content)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = FontFamily(
    listOf(300, 400, 500, 600, 700, 800).map { weight ->
        Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    }
)

fun style(size: Float, weight: Int = 400, color: Color = Color.Unspecified, tabular: Boolean = false) =
    TextStyle(fontFamily = Inter, fontSize = size.sp, fontWeight = FontWeight(weight), color = color,
        fontFeatureSettings = if (tabular) "tnum" else null, letterSpacing = if (size >= 28) (-0.6).sp else 0.sp)
