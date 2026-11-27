package dev.honorband.companion.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DeviceMetadataUiState(
    val batteryPercent: Int? = null,
    val chargeState: Int = 0,
    val model: String = "Honor Band 11 Pro",
    val firmwareVersion: String = "--",
    val protocolVersion: String = "--",
    val watchFaceWidth: Int = 0,
    val watchFaceHeight: Int = 0,
    val watchFaceShape: Int = 0,
    val watchFaceAlbumSlots: Int = 0,
    val installedWatchFaceCount: Int = 0,
    val lastSyncEpochSec: Long = 0L,
    val stepGoal: Int = 10_000,
    val calorieGoal: Int = 450,
    val activeMinutesGoal: Int = 30,
    val isPaused: Boolean = false
)

class DevicePreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("band_companion_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<DeviceMetadataUiState> = _state.asStateFlow()

    private fun load(): DeviceMetadataUiState = DeviceMetadataUiState(
        batteryPercent = prefs.getInt("battery_pct", -1).takeIf { it >= 0 },
        chargeState = prefs.getInt("charge_state", 0),
        model = prefs.getString("model", "Honor Band 11 Pro") ?: "Honor Band 11 Pro",
        firmwareVersion = prefs.getString("fw_ver", "--") ?: "--",
        protocolVersion = prefs.getString("proto_ver", "--") ?: "--",
        watchFaceWidth = prefs.getInt("wf_width", 0),
        watchFaceHeight = prefs.getInt("wf_height", 0),
        watchFaceShape = prefs.getInt("wf_shape", 0),
        watchFaceAlbumSlots = prefs.getInt("wf_album_slots", 0),
        installedWatchFaceCount = prefs.getInt("wf_count", 0),
        lastSyncEpochSec = prefs.getLong("last_sync_sec", 0L),
        stepGoal = prefs.getInt("step_goal", 10_000),
        calorieGoal = prefs.getInt("cal_goal", 450),
        activeMinutesGoal = prefs.getInt("active_goal", 30),
        isPaused = prefs.getBoolean("ble_paused", false)
    )

    fun update(transform: (DeviceMetadataUiState) -> DeviceMetadataUiState) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit().apply {
            putInt("battery_pct", next.batteryPercent ?: -1)
            putInt("charge_state", next.chargeState)
            putString("model", next.model)
            putString("fw_ver", next.firmwareVersion)
            putString("proto_ver", next.protocolVersion)
            putInt("wf_width", next.watchFaceWidth)
            putInt("wf_height", next.watchFaceHeight)
            putInt("wf_shape", next.watchFaceShape)
            putInt("wf_album_slots", next.watchFaceAlbumSlots)
            putInt("wf_count", next.installedWatchFaceCount)
            putLong("last_sync_sec", next.lastSyncEpochSec)
            putInt("step_goal", next.stepGoal)
            putInt("cal_goal", next.calorieGoal)
            putInt("active_goal", next.activeMinutesGoal)
            putBoolean("ble_paused", next.isPaused)
        }.apply()
    }
}
