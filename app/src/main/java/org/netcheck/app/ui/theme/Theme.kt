package org.netcheck.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.netcheck.app.core.Theme

/** Colors from docs/mockup. Orange ([high]) is only for risky or blocked items. */
@Immutable
data class Palette(
    val bg: Color, val bar: Color, val card: Color, val line: Color, val text: Color, val mute: Color, val accent: Color, val onAccent: Color,
    val high: Color, val onHigh: Color, val watch: Color, val ok: Color, val tile: Color,
)
private val Dark = Palette(
    Color(0xFF131217), Color(0xFF211B33), Color(0xFF1E1B27), Color(0xFF35313F), Color(0xFFF0EDF5), Color(0xFFB4AEC0), Color(0xFFB79CFF), Color(0xFF1E0F45),
    Color(0xFFFFA06B), Color(0xFF3A1600), Color(0xFFF2D27A), Color(0xFF7FD6A0), Color(0xFF302B3D),
)
private val Light = Palette(
    Color(0xFFF7F6FA), Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0xFFDDD9E6), Color(0xFF1C1826), Color(0xFF5C5669), Color(0xFF4F2FB0), Color(0xFFFFFFFF),
    Color(0xFFA83C00), Color(0xFFFFFFFF), Color(0xFF7A5600), Color(0xFF17693A), Color(0xFFE9E5F2),
)
private val LocalPalette = staticCompositionLocalOf { Dark }

/** Use `Net.c.text` and `Net.title` in every screen. No other colors or text sizes. */
object Net {
    val c: Palette @Composable get() = LocalPalette.current
    val title = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 22.sp)
    val small = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    val label = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val tiny = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
fun NetcheckTheme(theme: Theme, content: @Composable () -> Unit) {
    val dark = when (theme) { Theme.SYSTEM -> isSystemInDarkTheme(); Theme.DARK -> true; Theme.LIGHT -> false }
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.text, surface = p.bg, onSurface = p.text,
        surfaceVariant = p.tile, onSurfaceVariant = p.mute, outline = p.mute, outlineVariant = p.line, error = p.high, onError = p.onHigh,
        surfaceContainer = p.card, surfaceContainerHigh = p.card, surfaceContainerLow = p.bar,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = Typography(bodyLarge = Net.body, bodyMedium = Net.small, labelLarge = Net.label), content = content)
    }
}
