package com.magnostico.radarrio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object RadarColors {
    val Bg = Color(0xFF070B14)
    val Panel = Color(0xFF10182B)
    val Card = Color(0xFF17223B)
    val CardAlertBus = Color(0xFF2E1220)
    val CardAlertPlane = Color(0xFF291138)
    val Border = Color(0xFF263656)
    val Text = Color(0xFFF1F5F9)
    val Muted = Color(0xFF94A3B8)
    val Cyan = Color(0xFF38BDF8)
    val Amber = Color(0xFFF59E0B)
    val AmberSoft = Color(0xFFFBBF24)
    val Green = Color(0xFF22C55E)
    val Red = Color(0xFFEF4444)
    val Purple = Color(0xFFC084FC)
    val Magenta = Color(0xFFE879F9)
    val OledBg = Color(0xFF03060B)
    val OledYellow = Color(0xFFFDE047)
    val OledBlue = Color(0xFF38BDF8)
}

private val RadarDarkColorScheme = darkColorScheme(
    primary = RadarColors.Cyan,
    onPrimary = Color(0xFF051320),
    secondary = RadarColors.Amber,
    onSecondary = Color(0xFF1E1300),
    tertiary = RadarColors.Purple,
    onTertiary = Color(0xFF1F082E),
    background = RadarColors.Bg,
    onBackground = RadarColors.Text,
    surface = RadarColors.Panel,
    onSurface = RadarColors.Text,
    surfaceVariant = RadarColors.Card,
    onSurfaceVariant = RadarColors.Muted,
    outline = RadarColors.Border,
    error = RadarColors.Red,
    onError = Color.White,
)

@Composable
fun RadarRioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RadarDarkColorScheme,
        content = content,
    )
}
