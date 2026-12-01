package com.thrall.band.watchface

internal data class WidgetBinding(
    val containerType: Int,
    val iconCount: Int = 1,
    val iconValue: Int? = null,
    val numberValue: Int? = null,
    val sampleIcon: Int = 0,
    val sampleNumber: String = "",
    val placeholder: Boolean = false,
    val suffix: String? = null,
    val maximumDigits: Int = 0
)

// The photo-face editor uses different IDs for the container, state icon and numeric value.
internal val WatchFaceMetric.binding: WidgetBinding
    get() = when (this) {
        WatchFaceMetric.STEPS -> WidgetBinding(10, numberValue = 0, sampleNumber = "8520", maximumDigits = 6)
        WatchFaceMetric.BATTERY -> WidgetBinding(17, 22, 243, 9, 8, "80", true, "%", maximumDigits = 3)
        WatchFaceMetric.HEART_RATE -> WidgetBinding(11, numberValue = 0, sampleNumber = "72", placeholder = true, maximumDigits = 3)
        // The weather icon and signed current temperature use separate firmware values.
        WatchFaceMetric.WEATHER -> WidgetBinding(21, 28, 248, 4, 1, "-9", true, "°", maximumDigits = 3)
        WatchFaceMetric.CALORIES -> WidgetBinding(12, numberValue = 1, sampleNumber = "360", maximumDigits = 5)
        WatchFaceMetric.MOON_PHASE -> WidgetBinding(21, 8, 116, sampleIcon = 2)
    }

data class MagicWfWidgetAssets(
    val digits: List<MagicWfBitmap>,
    val icons: Map<WatchFaceMetric, List<MagicWfBitmap>>,
    val suffixes: Map<WatchFaceMetric, MagicWfBitmap>,
    val placeholder: MagicWfBitmap?,
    val minus: MagicWfBitmap?
)
