package com.cinematv.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme

object CinemaColors {
    val ObsidianBg = Color(0xFF07080B)
    val DeepSurface = Color(0xFF0D0F17)
    val ElevatedCard = Color(0xFF141824)
    val GlassSurface = Color(0xCC12141E)
    val GlassBorder = Color(0x2EFFFFFF)

    val PrimeBlue = Color(0xFFE50914) // MovieVerse Cinema Red (matches Web & Mobile)
    val ElectricCyan = Color(0xFF38BDF8)
    val GoldAccent = Color(0xFFF59E0B)
    val EmeraldBadge = Color(0xFF10B981)
    val CoralDanger = Color(0xFFEF4444)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val CinemaTvColorScheme = darkColorScheme(
    primary = CinemaColors.PrimeBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3B0A10),
    onPrimaryContainer = CinemaColors.TextPrimary,
    secondary = CinemaColors.GoldAccent,
    onSecondary = Color(0xFF1A1000),
    background = CinemaColors.ObsidianBg,
    onBackground = CinemaColors.TextPrimary,
    surface = CinemaColors.DeepSurface,
    onSurface = CinemaColors.TextPrimary,
    surfaceVariant = CinemaColors.ElevatedCard,
    onSurfaceVariant = CinemaColors.TextSecondary,
    border = CinemaColors.GlassBorder,
    error = CinemaColors.CoralDanger,
)

private val CinemaTvTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 36.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.5).sp,
        color = CinemaColors.TextPrimary
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        color = CinemaColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = CinemaColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        color = CinemaColors.TextPrimary
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = CinemaColors.TextSecondary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        color = CinemaColors.TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        color = CinemaColors.TextPrimary
    ),
)

@Composable
fun CinemaTVTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CinemaTvColorScheme,
        typography = CinemaTvTypography,
        content = content
    )
}
