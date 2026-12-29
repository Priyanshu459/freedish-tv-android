package com.freedishtv.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class FreeDishTokens(
    val bgCanvas: Color = BgCanvas,
    val bgSurface: Color = BgSurface,
    val bgSurfaceElevated: Color = BgSurfaceElevated,
    val bgSurfaceHover: Color = BgSurfaceHover,
    val bgSurfaceInset: Color = BgSurfaceInset,
    val bgOverlay: Color = BgOverlay,
    val borderHairline: Color = BorderHairline,
    val borderSubtle: Color = BorderSubtle,
    val borderControl: Color = BorderControl,
    val borderStrong: Color = BorderStrong,
    val textPrimary: Color = TextPrimary,
    val textSecondary: Color = TextSecondary,
    val textMuted: Color = TextMuted,
    val accentPrimary: Color = AccentPrimary,
    val accentPrimaryInk: Color = AccentPrimaryInk,
    val accentLive: Color = AccentLive,
    val accentLiveSoft: Color = AccentLiveSoft,
    val accentLiveBorder: Color = AccentLiveBorder,
    val accentFreeDish: Color = AccentFreeDish,
    val accentFreeDishSoft: Color = AccentFreeDishSoft,
    val logoMatteTile: Color = LogoMatteTile,
    val searchHighlightBg: Color = SearchHighlightBg,
    val monogramTones: List<Color> = MonogramTones,
    val monoStyle: TextStyle = FreeDishTabularMonoStyle,
    val radiusXs: Dp = 4.dp,
    val radiusSm: Dp = 6.dp,
    val radiusMd: Dp = 10.dp,
    val radiusLg: Dp = 14.dp,
)

val LocalFreeDishTokens = staticCompositionLocalOf { FreeDishTokens() }

private val FreeDishDarkColorScheme = darkColorScheme(
    primary = AccentPrimary,
    onPrimary = AccentPrimaryInk,
    primaryContainer = BgSurfaceElevated,
    onPrimaryContainer = TextPrimary,
    secondary = AccentFreeDish,
    onSecondary = AccentPrimaryInk,
    secondaryContainer = BgSurfaceElevated,
    onSecondaryContainer = TextPrimary,
    tertiary = AccentLive,
    onTertiary = TextPrimary,
    background = BgCanvas,
    onBackground = TextPrimary,
    surface = BgSurface,
    onSurface = TextPrimary,
    surfaceVariant = BgSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = BgCanvas,
    surfaceContainerLow = BgSurfaceInset,
    surfaceContainer = BgSurface,
    surfaceContainerHigh = BgSurfaceElevated,
    surfaceContainerHighest = BgSurfaceHover,
    outline = BorderControl,
    outlineVariant = BorderHairline,
    error = AccentLive,
    onError = TextPrimary,
    errorContainer = AccentLiveSoft,
    onErrorContainer = TextPrimary,
)

@Composable
fun FreeDishTheme(
    tokens: FreeDishTokens = FreeDishTokens(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalFreeDishTokens provides tokens) {
        MaterialTheme(
            colorScheme = FreeDishDarkColorScheme,
            typography = FreeDishTypography,
            content = content,
        )
    }
}

object FreeDishThemeDefaults {
    val tokens: FreeDishTokens
        @Composable
        get() = LocalFreeDishTokens.current
}
