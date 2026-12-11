package com.thrall.band.watchface

import java.util.Locale

internal data class WidgetBinding(
    val containerType: Int? = null,
    val iconCount: Int = 1,
    val iconValue: Int? = null,
    val numberValue: Int? = null,
    val sampleIcon: Int = 0,
    val sampleNumber: String = "",
    val placeholder: Boolean = false,
    val suffix: String? = null,
    val maximumDigits: Int = 0,
    val selectedTextValue: Int? = null,
    val textOptions: List<String> = emptyList(),
    val sampleOptionIndex: Int = 0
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
        WatchFaceMetric.DATE -> WidgetBinding(
            containerType = null,
            iconCount = 0,
            numberValue = 17,
            sampleNumber = "08",
            maximumDigits = 2
        )
        WatchFaceMetric.MONTH -> WidgetBinding(
            containerType = null,
            iconCount = 0,
            selectedTextValue = 51,
            // Reserve index 0 so a 1-based month can address January through December.
            textOptions = listOf("01") + (1..12).map { "%02d".format(Locale.ROOT, it) }
        )
        WatchFaceMetric.WEEKDAY_CN -> WidgetBinding(
            containerType = null,
            iconCount = 0,
            selectedTextValue = 52,
            // Firmware value_type=52 is 1-indexed (1=Monday..7=Sunday) with index 0 as Monday fallback.
            textOptions = listOf("周一", "周一", "周二", "周三", "周四", "周五", "周六", "周日"),
            sampleOptionIndex = 1
        )
        WatchFaceMetric.WEEKDAY_EN -> WidgetBinding(
            containerType = null,
            iconCount = 0,
            selectedTextValue = 52,
            textOptions = listOf("MON", "MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"),
            sampleOptionIndex = 1
        )
    }

data class MagicWfStyledNumberAssets(
    val digits: List<MagicWfBitmap>,
    val placeholder: MagicWfBitmap? = null,
    val minus: MagicWfBitmap? = null
) {
    init { require(digits.size == 10) { "Expected 10 digit bitmaps" } }
}

data class MagicWfWidgetAssets(
    val digits: List<MagicWfBitmap> = emptyList(),
    val icons: Map<WatchFaceMetric, List<MagicWfBitmap>> = emptyMap(),
    val suffixes: Map<WatchFaceMetric, MagicWfBitmap> = emptyMap(),
    val placeholder: MagicWfBitmap? = null,
    val minus: MagicWfBitmap? = null,
    val styledNumbers: Map<WatchFaceMetric, MagicWfStyledNumberAssets> = emptyMap(),
    val textOptions: Map<WatchFaceMetric, List<MagicWfBitmap>> = emptyMap()
)
