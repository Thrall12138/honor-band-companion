package com.thrall.band.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ColorStyle(val label: String) {
    TONAL_SPOT("柔和色调 · Tonal Spot"),
    VIBRANT("鲜艳 · Vibrant"),
    EXPRESSIVE("表现力 · Expressive"),
    NEUTRAL("中性 · Neutral")
}

enum class ColorStandard(val label: String) {
    SPEC_2021("Spec 2021"),
    SPEC_2025("Spec 2025")
}

data class AppAppearance(
    val seed: Int? = null,
    val style: ColorStyle = ColorStyle.TONAL_SPOT,
    val standard: ColorStandard = ColorStandard.SPEC_2025,
    val predictiveBack: Boolean = true
)

class AppearanceStore(context: Context) {
    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val defaults = AppAppearance()
    private val _state = MutableStateFlow(AppAppearance(
        seed = prefs.getInt("seed", 0).takeIf { prefs.contains("seed") },
        style = ColorStyle.entries.firstOrNull { it.name == prefs.getString("style", null) } ?: defaults.style,
        standard = ColorStandard.entries.firstOrNull { it.name == prefs.getString("standard", null) } ?: defaults.standard,
        predictiveBack = prefs.getBoolean("predictive_back", defaults.predictiveBack)
    ))
    val state = _state.asStateFlow()

    fun update(transform: (AppAppearance) -> AppAppearance) {
        val next = transform(_state.value)
        prefs.edit().apply {
            next.seed?.let { putInt("seed", it) } ?: remove("seed")
            putString("style", next.style.name)
            putString("standard", next.standard.name)
            putBoolean("predictive_back", next.predictiveBack)
        }.apply()
        _state.value = next
    }
}
