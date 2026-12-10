package com.nanovoice.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object NanoColors {
    val Background = Color(0xFF000000)
    val Card = Color(0xFF141414)
    val CardElevated = Color(0xFF1C1C1C)
    val Border = Color(0xFF262626)
    val Accent = Color(0xFF3DDC97)
    val AccentSoft = Color(0x1F3DDC97)
    val Danger = Color(0xFFFF5C5C)
    val DangerSoft = Color(0x1FFF5C5C)
    val TextPrimary = Color(0xFFF5F5F5)
    val TextSecondary = Color(0xFF9E9E9E)
    val TextMuted = Color(0xFF6B6B6B)
}

private val NanoDarkColorScheme = darkColorScheme(
    primary = NanoColors.Accent,
    onPrimary = Color.Black,
    primaryContainer = NanoColors.AccentSoft,
    onPrimaryContainer = NanoColors.Accent,
    secondary = NanoColors.Accent,
    onSecondary = Color.Black,
    background = NanoColors.Background,
    onBackground = NanoColors.TextPrimary,
    surface = NanoColors.Card,
    onSurface = NanoColors.TextPrimary,
    surfaceVariant = NanoColors.CardElevated,
    onSurfaceVariant = NanoColors.TextSecondary,
    outline = NanoColors.Border,
    error = NanoColors.Danger,
    onError = Color.Black
)

private val NanoTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        letterSpacing = (-0.5).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun NanoVoiceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NanoDarkColorScheme,
        typography = NanoTypography,
        content = content
    )
}
