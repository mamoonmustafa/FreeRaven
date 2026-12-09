package app.freeraven.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * FreeRaven palette. Grouped lists: cells sit on the background
 * and separate by tone, not borders. Dark is true black (#000) so unlit pixels stay off on the
 * OnePlus 12's AMOLED panel; light uses a pale grey background with white cells.
 */
@Immutable
data class RavenColors(
    val isLight: Boolean = false,
    val background: Color = Color(0xFF000000),
    /** List cells, cards, bot bubbles. */
    val surface1: Color = Color(0xFF1C1C1E),
    /** Pressed cells, search fields, secondary buttons. */
    val surface2: Color = Color(0xFF2C2C2E),
    /** Switch tracks, chips on cells. */
    val surface3: Color = Color(0xFF3A3A3C),
    /** Hairline dividers. */
    val line: Color = Color(0xFF38383A),
    val text: Color = Color(0xFFFFFFFF),
    /** Secondary text (subtitles, values). */
    val muted: Color = Color(0xFF8E8E93),
    /** Chevrons, placeholders. */
    val faint: Color = Color(0xFF5A5A5F),
    val accent: Color = Color(0xFF3EE0C5),
    val accentDim: Color = Color(0x293EE0C5),
    val onAccent: Color = Color(0xFF00201B),
    val ok: Color = Color(0xFF30D158),
    val warn: Color = Color(0xFFFF9F0A),
    val warnDim: Color = Color(0x2EFF9F0A),
    val danger: Color = Color(0xFFFF453A),
    val dangerDim: Color = Color(0x2EFF453A),
    /** Translucent bars over content (tab bar, chat header, composer). */
    val bar: Color = Color(0xE6161618),
    val meBubble: Color = Color(0xFF3EE0C5),
    val onMeBubble: Color = Color(0xFF00201B),
    /** Floating menus and banners. */
    val menu: Color = Color(0xFF2C2C2E),
)

val DarkRavenColors = RavenColors()

val LightRavenColors = RavenColors(
    isLight = true,
    background = Color(0xFFF2F2F7),
    surface1 = Color(0xFFFFFFFF),
    surface2 = Color(0xFFE9E9EE),
    surface3 = Color(0xFFD1D1D6),
    line = Color(0xFFD1D1D6),
    text = Color(0xFF000000),
    muted = Color(0xFF6C6C70),
    faint = Color(0xFFB0B0B5),
    // Darker teal than in dark mode, so white text on it passes 4.5:1 contrast.
    accent = Color(0xFF08806D),
    accentDim = Color(0x1F08806D),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF248A3D),
    warn = Color(0xFFC93400),
    warnDim = Color(0x1FFF9500),
    danger = Color(0xFFD70015),
    dangerDim = Color(0x1FFF3B30),
    bar = Color(0xEBF9F9FB),
    meBubble = Color(0xFF08806D),
    onMeBubble = Color(0xFFFFFFFF),
    menu = Color(0xFFFFFFFF),
)

/** Icon-tile colours: one per kind of thing, the same in both themes. */
object TileColors {
    val Blue = Color(0xFF0A84FF)
    val Green = Color(0xFF30D158)
    val Orange = Color(0xFFFF9F0A)
    val Red = Color(0xFFFF453A)
    val Purple = Color(0xFFBF5AF2)
    val Pink = Color(0xFFFF375F)
    val Indigo = Color(0xFF5E5CE6)
    val Yellow = Color(0xFFE8B500)
    val Gray = Color(0xFF8E8E93)
    val Dark = Color(0xFF48484A)
    val Brand = Color(0xFF16A58F)
}

val LocalRavenColors = staticCompositionLocalOf { DarkRavenColors }

object Raven {
    val colors: RavenColors
        @Composable get() = LocalRavenColors.current
}

private val RavenTypography = Typography(
    // Large titles on tab roots.
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontSize = 27.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold),
    // Navigation-bar titles.
    titleLarge = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

private val RavenShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
)

/** [appearance]: "system", "light" or "dark" (Settings → Appearance). */
@Composable
fun FreeRavenTheme(appearance: String = "system", content: @Composable () -> Unit) {
    val dark = when (appearance) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val c = if (dark) DarkRavenColors else LightRavenColors
    val scheme = if (dark) darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentDim, onPrimaryContainer = c.accent,
        secondary = c.warn, onSecondary = c.background, background = c.background, onBackground = c.text,
        surface = c.background, onSurface = c.text, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.surface1, surfaceContainer = c.surface1,
        surfaceContainerHigh = c.surface2, surfaceContainerHighest = c.surface3, outline = c.line, outlineVariant = c.line,
        error = c.danger, onError = Color.White, errorContainer = c.dangerDim, onErrorContainer = c.danger,
    ) else lightColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentDim, onPrimaryContainer = c.accent,
        secondary = c.warn, onSecondary = Color.White, background = c.background, onBackground = c.text,
        surface = c.background, onSurface = c.text, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainerLowest = c.surface1, surfaceContainerLow = c.surface1, surfaceContainer = c.surface1,
        surfaceContainerHigh = c.surface1, surfaceContainerHighest = c.surface2, outline = c.line, outlineVariant = c.line,
        error = c.danger, onError = Color.White, errorContainer = c.dangerDim, onErrorContainer = c.danger,
    )
    CompositionLocalProvider(LocalRavenColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = RavenTypography, shapes = RavenShapes, content = content)
    }
}
