package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = SolarAmber,
    onPrimary = OnSolarAmber,
    primaryContainer = SolarAmberContainer,
    onPrimaryContainer = SolarAmber,
    secondary = ElectricCyan,
    onSecondary = OnElectricCyan,
    secondaryContainer = ElectricCyanContainer,
    onSecondaryContainer = ElectricCyan,
    tertiary = SignalEmerald,
    onTertiary = OnSignalEmerald,
    tertiaryContainer = SignalEmeraldContainer,
    onTertiaryContainer = SignalEmerald,
    error = CoralError,
    onError = OnCoralError,
    errorContainer = CoralErrorContainer,
    onErrorContainer = CoralError,
    background = ObsidianCanvas,
    onBackground = InkLight,
    surface = ObsidianSurface,
    onSurface = InkLight,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = InkMuted,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineSubtle
)

private val LightColorScheme = lightColorScheme(
    primary = SolarAmberDeep,
    onPrimary = AlabasterSurface,
    primaryContainer = AmberLightContainer,
    onPrimaryContainer = OnSolarAmber,
    secondary = CyanLightPrimary,
    onSecondary = AlabasterSurface,
    secondaryContainer = CyanLightContainer,
    onSecondaryContainer = OnElectricCyan,
    tertiary = EmeraldLightPrimary,
    onTertiary = AlabasterSurface,
    tertiaryContainer = EmeraldLightContainer,
    onTertiaryContainer = OnSignalEmerald,
    error = ErrorLightPrimary,
    onError = AlabasterSurface,
    errorContainer = ErrorLightContainer,
    onErrorContainer = OnCoralError,
    background = AlabasterCanvas,
    onBackground = InkDark,
    surface = AlabasterSurface,
    onSurface = InkDark,
    surfaceVariant = AlabasterSurfaceHigh,
    onSurfaceVariant = InkDarkMuted,
    outline = AlabasterOutline,
    outlineVariant = AlabasterSurfaceHigh
)

val Hf4AllShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun Hf4AllTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = Hf4AllShapes,
        content = content
    )
}
