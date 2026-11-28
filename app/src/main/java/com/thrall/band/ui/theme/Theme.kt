package com.thrall.band.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.thrall.band.data.AppAppearance
import com.thrall.band.data.ColorStandard
import com.thrall.band.data.ColorStyle
import dynamiccolor.ColorSpec.SpecVersion
import dynamiccolor.DynamicScheme
import hct.Hct
import scheme.SchemeExpressive
import scheme.SchemeNeutral
import scheme.SchemeTonalSpot
import scheme.SchemeVibrant

internal fun wallpaperThemeSeed(context: Context): Int = context.getColor(android.R.color.system_accent1_500)

@Composable
fun HonorBandTheme(
    appearance: AppAppearance,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val wallpaperSeed = remember(context, configuration) { wallpaperThemeSeed(context) }
    val seed = appearance.seed ?: wallpaperSeed
    val colors = remember(seed, appearance.style, appearance.standard, darkTheme) {
        val scheme = monetScheme(seed, appearance.style, appearance.standard, darkTheme)
        (if (darkTheme) darkColorScheme() else lightColorScheme()).copy(
            primary = Color(scheme.primary),
            onPrimary = Color(scheme.onPrimary),
            primaryContainer = Color(scheme.primaryContainer),
            onPrimaryContainer = Color(scheme.onPrimaryContainer),
            inversePrimary = Color(scheme.inversePrimary),
            secondary = Color(scheme.secondary),
            onSecondary = Color(scheme.onSecondary),
            secondaryContainer = Color(scheme.secondaryContainer),
            onSecondaryContainer = Color(scheme.onSecondaryContainer),
            tertiary = Color(scheme.tertiary),
            onTertiary = Color(scheme.onTertiary),
            tertiaryContainer = Color(scheme.tertiaryContainer),
            onTertiaryContainer = Color(scheme.onTertiaryContainer),
            error = Color(scheme.error),
            onError = Color(scheme.onError),
            errorContainer = Color(scheme.errorContainer),
            onErrorContainer = Color(scheme.onErrorContainer),
            background = Color(scheme.background),
            onBackground = Color(scheme.onBackground),
            surface = Color(scheme.surface),
            onSurface = Color(scheme.onSurface),
            surfaceVariant = Color(scheme.surfaceVariant),
            onSurfaceVariant = Color(scheme.onSurfaceVariant),
            surfaceTint = Color(scheme.surfaceTint),
            surfaceBright = Color(scheme.surfaceBright),
            surfaceDim = Color(scheme.surfaceDim),
            surfaceContainer = Color(scheme.surfaceContainer),
            surfaceContainerHigh = Color(scheme.surfaceContainerHigh),
            surfaceContainerHighest = Color(scheme.surfaceContainerHighest),
            surfaceContainerLow = Color(scheme.surfaceContainerLow),
            surfaceContainerLowest = Color(scheme.surfaceContainerLowest),
            inverseSurface = Color(scheme.inverseSurface),
            inverseOnSurface = Color(scheme.inverseOnSurface),
            outline = Color(scheme.outline),
            outlineVariant = Color(scheme.outlineVariant),
            scrim = Color(scheme.scrim)
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

internal fun monetScheme(seed: Int, style: ColorStyle, standard: ColorStandard, dark: Boolean): DynamicScheme {
    val hct = Hct.fromInt(seed)
    val spec = when (standard) {
        ColorStandard.SPEC_2021 -> SpecVersion.SPEC_2021
        ColorStandard.SPEC_2025 -> SpecVersion.SPEC_2025
    }
    val platform = DynamicScheme.Platform.PHONE
    return when (style) {
        ColorStyle.TONAL_SPOT -> SchemeTonalSpot(hct, dark, 0.0, spec, platform)
        ColorStyle.VIBRANT -> SchemeVibrant(hct, dark, 0.0, spec, platform)
        ColorStyle.EXPRESSIVE -> SchemeExpressive(hct, dark, 0.0, spec, platform)
        ColorStyle.NEUTRAL -> SchemeNeutral(hct, dark, 0.0, spec, platform)
    }
}
