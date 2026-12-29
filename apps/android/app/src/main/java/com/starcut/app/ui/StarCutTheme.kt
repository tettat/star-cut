package com.starcut.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Restrained darkroom aesthetic tuned for astrophotography:
 * deep obsidian surfaces, starlight ice-blue primary, subtle champagne comet-gold accent.
 */
object StarCutPalette {
    val BgDeep = Color(0xFF0B0D11)
    val BgCanvas = Color(0xFF0E1013)
    val SurfaceLow = Color(0xFF13161B)
    val Surface = Color(0xFF171B21)
    val SurfaceHigh = Color(0xFF1E232B)
    val SurfaceHighest = Color(0xFF262C36)

    val StarBlue = Color(0xFF8CC4F5)
    val StarBlueDark = Color(0xFF0A1926)
    val StarBlueContainer = Color(0xFF1F3144)

    val CometGold = Color(0xFFE8C382)
    val CometGoldContainer = Color(0xFF332919)

    val TextPrimary = Color(0xFFF2F4F7)
    val TextSecondary = Color(0xFF949DA8)
    val TextMuted = Color(0xFF66707D)

    val Border = Color(0xFF272D36)
    val BorderStrong = Color(0xFF3E4754)

    val Danger = Color(0xFFF27C74)
    val DangerContainer = Color(0xFF3A1D1C)
    val Success = Color(0xFF7AD6A2)
    val Warning = Color(0xFFEAB354)
}

internal val StarCutDarkColors = darkColorScheme(
    primary = StarCutPalette.StarBlue,
    onPrimary = StarCutPalette.StarBlueDark,
    primaryContainer = StarCutPalette.StarBlueContainer,
    onPrimaryContainer = Color(0xFFE7F3FD),
    secondary = StarCutPalette.CometGold,
    onSecondary = Color(0xFF211706),
    secondaryContainer = StarCutPalette.CometGoldContainer,
    onSecondaryContainer = Color(0xFFFBE9C8),
    background = StarCutPalette.BgCanvas,
    onBackground = StarCutPalette.TextPrimary,
    surface = StarCutPalette.Surface,
    onSurface = StarCutPalette.TextPrimary,
    surfaceVariant = StarCutPalette.SurfaceHigh,
    onSurfaceVariant = StarCutPalette.TextSecondary,
    outline = StarCutPalette.BorderStrong,
    outlineVariant = StarCutPalette.Border,
    error = StarCutPalette.Danger,
    onError = Color(0xFF2B0D0B),
    errorContainer = StarCutPalette.DangerContainer,
    onErrorContainer = Color(0xFFFFDAD6),
    surfaceDim = StarCutPalette.BgDeep,
    surfaceBright = StarCutPalette.SurfaceHighest,
    surfaceContainerLowest = StarCutPalette.BgDeep,
    surfaceContainerLow = StarCutPalette.SurfaceLow,
    surfaceContainer = StarCutPalette.Surface,
    surfaceContainerHigh = StarCutPalette.SurfaceHigh,
    surfaceContainerHighest = StarCutPalette.SurfaceHighest
)

internal val StarCutShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

internal val StarCutTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun StarCutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StarCutDarkColors,
        shapes = StarCutShapes,
        typography = StarCutTypography,
        content = content
    )
}
