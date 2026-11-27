package dev.honorband.companion.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = HealthBlue,
    onPrimary = LightSurface,
    primaryContainer = HealthBlueContainer,
    onPrimaryContainer = LightOnSurface,
    secondary = HealthTeal,
    tertiary = HealthOrange,
    background = LightBackground,
    surface = LightSurface,
    surfaceVariant = LightSurfaceVariant,
    onBackground = LightOnSurface,
    onSurface = LightOnSurface,
    onSurfaceVariant = LightOnSurfaceMuted
)

private val DarkColors = darkColorScheme(
    primary = HealthBlueContainer,
    onPrimary = DarkBackground,
    primaryContainer = HealthBlue,
    onPrimaryContainer = DarkOnSurface,
    secondary = HealthTeal,
    tertiary = HealthOrange,
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkSurfaceVariant,
    onBackground = DarkOnSurface,
    onSurface = DarkOnSurface,
    onSurfaceVariant = DarkOnSurfaceMuted
)

@Composable
fun HonorBandTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
