package com.darktunnel.hck.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

// Dark palette chosen for a "DarkTunnel"-style app. Exact original colours are unknown.
val Background = Color(0xFF0B1020)
val SurfaceDark = Color(0xFF141B2E)
val SurfaceVariantDark = Color(0xFF1E2740)
val AccentBlue = Color(0xFF4F9DFF)
val AccentGreen = Color(0xFF7BE0AD)
val AccentAmber = Color(0xFFFFC857)
val AccentRed = Color(0xFFFF6B6B)
val TextPrimary = Color(0xFFE8ECF5)
val TextSecondary = Color(0xFF9AA6BF)

private val DarkColors = darkColorScheme(
    primary = AccentBlue,
    onPrimary = Color(0xFF04101F),
    primaryContainer = Color(0xFF1B3A63),
    onPrimaryContainer = TextPrimary,
    secondary = AccentGreen,
    onSecondary = Color(0xFF031A10),
    secondaryContainer = Color(0xFF1B4332),
    onSecondaryContainer = TextPrimary,
    tertiary = AccentAmber,
    onTertiary = Color(0xFF1F1500),
    background = Background,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = TextSecondary,
    error = AccentRed,
    onError = Color(0xFF2A0505),
    outline = Color(0xFF33405C)
)

val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp
)

@Composable
fun TunnelKitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = Typography(),
        content = content
    )
}
