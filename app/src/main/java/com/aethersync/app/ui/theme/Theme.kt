package com.aethersync.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ------------------------------------------------------------------ palette

val DarkBg = Color(0xFF08080C)
val SurfaceGlass = Color(0xFF12121A)
val AccentPurple = Color(0xFF8B5CF6)
val AccentCyan = Color(0xFF22D3EE)
val AccentPink = Color(0xFFEC4899)
val GlassWhite = Color(0x1AFFFFFF)
val TextPrimary = Color(0xFFF4F4F8)
val TextSecondary = Color(0xFF9A9AA8)
val DangerRed = Color(0xFFF87171)
val SuccessGreen = Color(0xFF34D399)

private val SwipeDropColorScheme = darkColorScheme(
    primary = AccentPurple,
    onPrimary = Color.White,
    secondary = AccentCyan,
    onSecondary = Color.Black,
    tertiary = AccentPink,
    background = DarkBg,
    onBackground = TextPrimary,
    surface = SurfaceGlass,
    onSurface = TextPrimary,
    surfaceVariant = GlassWhite,
    onSurfaceVariant = TextSecondary,
    error = DangerRed,
    onError = Color.White,
    outline = Color(0x33FFFFFF)
)

private val SwipeDropTypography = Typography(
    headlineLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 44.sp, lineHeight = 46.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Black, fontSize = 32.sp, lineHeight = 36.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 1.sp),
    labelSmall = TextStyle(fontSize = 12.sp, letterSpacing = 0.5.sp)
)

/**
 * SwipeDrop dark-first theme. The app is intentionally always dark — the
 * futuristic identity depends on it — but [isSystemInDarkTheme] is still
 * honoured for any light system setting by keeping the dark scheme.
 */
@Composable
fun SwipeDropTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SwipeDropColorScheme,
        typography = SwipeDropTypography,
        content = content
    )
}
