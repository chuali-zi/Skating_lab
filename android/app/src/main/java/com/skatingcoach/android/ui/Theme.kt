package com.skatingcoach.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape

@Immutable
data class SkatingExtendedColors(
    val iceAccent: Color,
    val iceAccentSoft: Color,
    val iceDivider: Color,
    val validGreen: Color,
    val validGreenSoft: Color,
    val amber: Color,
    val amberSoft: Color,
    val rose: Color,
    val roseSoft: Color,
    val frozenBg: Color,
    val frozenBorder: Color,
    val cardBorder: Color,
    val navBarBg: Color,
    val rev4: Color,
    val rev3: Color,
    val rev2: Color,
    val rev1: Color,
)

internal val LightExtendedColors = SkatingExtendedColors(
    iceAccent = Color(0xFF006389),
    iceAccentSoft = Color(0xFFDCF3FF),
    iceDivider = Color(0xFF0076A5),
    validGreen = Color(0xFF006047),
    validGreenSoft = Color(0xFFD7F6EB),
    amber = Color(0xFF884704),
    amberSoft = Color(0xFFFFF0D8),
    rose = Color(0xFFAB2845),
    roseSoft = Color(0xFFFFE8EB),
    frozenBg = Color(0xFFEAF1F6),
    frozenBorder = Color(0xFFC5D4E0),
    cardBorder = Color(0xFFD7E4EE),
    navBarBg = Color(0xFFFFFFFF),
    rev4 = Color(0xFF6443A3),
    rev3 = Color(0xFF00638A),
    rev2 = Color(0xFF00675A),
    rev1 = Color(0xFF455D73),
)

internal val DarkExtendedColors = SkatingExtendedColors(
    iceAccent = Color(0xFF78DCFF),
    iceAccentSoft = Color(0xFF123A52),
    iceDivider = Color(0xFF6CD6FF),
    validGreen = Color(0xFF6FE5C3),
    validGreenSoft = Color(0xFF103D37),
    amber = Color(0xFFFFCD86),
    amberSoft = Color(0xFF482D14),
    rose = Color(0xFFFFA0B1),
    roseSoft = Color(0xFF501E2E),
    frozenBg = Color(0xFF152A3A),
    frozenBorder = Color(0xFF405D71),
    cardBorder = Color(0xFF274156),
    navBarBg = Color(0xFF0F2031),
    rev4 = Color(0xFFCEBBFF),
    rev3 = Color(0xFF83D6FF),
    rev2 = Color(0xFF7EE7D5),
    rev1 = Color(0xFFB0C8DB),
)

val LocalSkatingColors = staticCompositionLocalOf { LightExtendedColors }

/**
 * Full Material 3 color schemes explicitly overriding EVERY surfaceContainer role
 * so NavigationBar, ModalBottomSheet, and Dialogs never fall back to M3 default lavender.
 */
internal val LightColors = lightColorScheme(
    primary = Color(0xFF0E3558),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCF3FF),
    onPrimaryContainer = Color(0xFF084665),
    secondary = Color(0xFF325572),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3EDF6),
    onSecondaryContainer = Color(0xFF173650),
    tertiary = Color(0xFF006389),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCF3FF),
    onTertiaryContainer = Color(0xFF07435F),
    background = Color(0xFFF1F6FB),
    onBackground = Color(0xFF102B44),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF102B44),
    surfaceVariant = Color(0xFFE7EFF6),
    onSurfaceVariant = Color(0xFF485F73),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7FAFD),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEAF1F7),
    surfaceContainerHighest = Color(0xFFD7E4EE),
    outline = Color(0xFF61798D),
    outlineVariant = Color(0xFFD7E4EE),
    error = Color(0xFFAB2845),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE8EB),
    onErrorContainer = Color(0xFF8B1531),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF80DDFF),
    onPrimary = Color(0xFF05344E),
    primaryContainer = Color(0xFF133E59),
    onPrimaryContainer = Color(0xFFC6EDFF),
    secondary = Color(0xFFB3C7DD),
    onSecondary = Color(0xFF102537),
    secondaryContainer = Color(0xFF203D52),
    onSecondaryContainer = Color(0xFFE6F1FD),
    tertiary = Color(0xFF78DCFF),
    onTertiary = Color(0xFF05344E),
    tertiaryContainer = Color(0xFF123A52),
    onTertiaryContainer = Color(0xFFC6EDFF),
    background = Color(0xFF091622),
    onBackground = Color(0xFFE8F4FF),
    surface = Color(0xFF102335),
    onSurface = Color(0xFFE8F4FF),
    surfaceVariant = Color(0xFF1A3348),
    onSurfaceVariant = Color(0xFFB0C6DA),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color(0xFF0B1B2C),
    surfaceContainerLow = Color(0xFF102335),
    surfaceContainer = Color(0xFF102335),
    surfaceContainerHigh = Color(0xFF193248),
    surfaceContainerHighest = Color(0xFF29445D),
    outline = Color(0xFF90ACC4),
    outlineVariant = Color(0xFF2A465D),
    error = Color(0xFFFFA0B1),
    onError = Color(0xFF4E1826),
    errorContainer = Color(0xFF501E2E),
    onErrorContainer = Color(0xFFFFD1DA),
)

private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

val TabularNumStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontFeatureSettings = "tnum",
)

object SkatingThemeTokens {
    val colors: SkatingExtendedColors
        @Composable get() = LocalSkatingColors.current
}

@Composable
fun SkatingTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors
    val extended = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(LocalSkatingColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
