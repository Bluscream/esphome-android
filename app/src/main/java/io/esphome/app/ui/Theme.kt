package io.esphome.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** ESPHome brand blue (logo) and the darker blue of esphome.io's headings. */
private val EspBlue = Color(0xFF18BCF2)
private val EspBlueDark = Color(0xFF0B87B4)
private val EspNavy = Color(0xFF1C2333)
private val EspLight = Color(0xFFF2F4F9)

private val Dark = darkColorScheme(
    primary = EspBlue,
    onPrimary = Color(0xFF00151E),
    primaryContainer = Color(0xFF0A4B63),
    onPrimaryContainer = Color(0xFFD6F2FF),
    secondary = Color(0xFF8FD6F2),
    secondaryContainer = Color(0xFF203B48),
    onSecondaryContainer = Color(0xFFD6F2FF),
    background = Color(0xFF10141C),
    surface = Color(0xFF10141C),
    surfaceContainer = EspNavy,
    surfaceContainerHigh = Color(0xFF232B3D),
    surfaceContainerHighest = Color(0xFF2B3447),
)

private val Light = lightColorScheme(
    primary = EspBlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCBEFFD),
    onPrimaryContainer = Color(0xFF00344A),
    secondary = Color(0xFF3C6E85),
    background = EspLight,
    surface = EspLight,
    surfaceContainer = Color.White,
)

@Composable
fun EspHomeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
