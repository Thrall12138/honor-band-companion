package com.thrall.band.data

import android.content.Context
import com.thrall.band.ble.DEFAULT_ALLOWED_PACKAGES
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
    val screenAutoLight: Boolean = true,
    val use24HourFormat: Boolean = true,
    val dateFormatCode: Int = 1,
    val notifForwardEnabled: Boolean = false,
    val notifVibrate: Boolean = true,
    val notifAllowAllApps: Boolean = false,
    val notifOnlyWhenLocked: Boolean = false,
    val notifAllowedPackages: Set<String> = DEFAULT_ALLOWED_PACKAGES,
    val incomingCallEnabled: Boolean = false,
    val musicBridgeEnabled: Boolean = true,
    val weatherCity: String = "北京",
    val weatherPhenomenon: Int = 0,
    val weatherCurC: Int = 22,
    val weatherLowC: Int = 16,
    val weatherHighC: Int = 26,
    val weatherFahrenheit: Boolean = false,
    val weatherAqi: Int = 45,
    val activityRemindEnabled: Boolean = false,
    val continuousHrEnabled: Boolean = true,
    val periodicSpo2Enabled: Boolean = true,
    val sciSleepEnabled: Boolean = true,
    val hrvAutoDetectEnabled: Boolean = true,
    val dndEnabled: Boolean = false,
    val disconnectReminder: Boolean? = null,
    val stressMonitoring: Boolean? = null,
    val smartHeartRate: Boolean? = null,
    val heartHighAlert: Int? = null,
    val heartLowAlert: Int? = null,
    val scheduleEnabled: Boolean? = null,
    val weatherPushEnabled: Boolean = true,
    val weatherUpdatedSec: Long = 0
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
        screenAutoLight = prefs.getBoolean("screen_auto_light", true),
        use24HourFormat = prefs.getBoolean("use_24h", true),
        dateFormatCode = prefs.getInt("date_fmt", 1),
        notifForwardEnabled = prefs.getBoolean("notif_enabled", false),
        notifVibrate = prefs.getBoolean("notif_vibrate", true),
        notifAllowAllApps = prefs.getBoolean("notif_allow_all", false),
        notifOnlyWhenLocked = prefs.getBoolean("notif_only_when_locked", false),
        notifAllowedPackages = (prefs.getStringSet("notif_allowed_pkgs", DEFAULT_ALLOWED_PACKAGES)
            ?: DEFAULT_ALLOWED_PACKAGES).toSet(),
        incomingCallEnabled = prefs.getBoolean("incoming_call_enabled", false),
        musicBridgeEnabled = prefs.getBoolean("music_bridge_enabled", true),
        weatherCity = prefs.getString("weather_city", "北京") ?: "北京",
        weatherPhenomenon = prefs.getInt("weather_phenom", 0),
        weatherCurC = prefs.getInt("weather_cur_c", 22),
        weatherLowC = prefs.getInt("weather_low_c", 16),
        weatherHighC = prefs.getInt("weather_high_c", 26),
        weatherFahrenheit = prefs.getBoolean("weather_f", false),
        weatherAqi = prefs.getInt("weather_aqi", 45),
        activityRemindEnabled = prefs.getBoolean("activity_remind_enabled", false),
        continuousHrEnabled = prefs.getBoolean("continuous_hr_enabled", true),
        periodicSpo2Enabled = prefs.getBoolean("periodic_spo2_enabled", true),
        sciSleepEnabled = prefs.getBoolean("sci_sleep_enabled", true),
        hrvAutoDetectEnabled = prefs.getBoolean("hrv_auto_detect_enabled", true),
        dndEnabled = prefs.getBoolean("dnd_enabled", false),
        disconnectReminder = readOptionalFlag("disconnect_reminder"),
        stressMonitoring = readOptionalFlag("stress_monitoring"),
        smartHeartRate = readOptionalFlag("smart_hr"),
        heartHighAlert = prefs.getInt("heart_high_alert", -1).takeIf { it >= 0 },
        heartLowAlert = prefs.getInt("heart_low_alert", -1).takeIf { it >= 0 },
        scheduleEnabled = readOptionalFlag("schedule_enabled"),
        weatherPushEnabled = prefs.getBoolean("weather_push_enabled", true),
        weatherUpdatedSec = prefs.getLong("weather_updated_sec", 0)
    )

    private fun readOptionalFlag(key: String): Boolean? =
        prefs.getInt(key, -1).takeIf { it >= 0 }?.let { it != 0 }

    @Synchronized
    fun update(transform: (DeviceMetadataUiState) -> DeviceMetadataUiState) {
        val updated = transform(_state.value)
        val next = updated.copy(notifAllowedPackages = updated.notifAllowedPackages.toSet())
        if (next == _state.value) return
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
            putBoolean("screen_auto_light", next.screenAutoLight)
            putBoolean("use_24h", next.use24HourFormat)
            putInt("date_fmt", next.dateFormatCode)
            putBoolean("notif_enabled", next.notifForwardEnabled)
            putBoolean("notif_vibrate", next.notifVibrate)
            putBoolean("notif_allow_all", next.notifAllowAllApps)
            putBoolean("notif_only_when_locked", next.notifOnlyWhenLocked)
            putStringSet("notif_allowed_pkgs", next.notifAllowedPackages.toSet())
            putBoolean("incoming_call_enabled", next.incomingCallEnabled)
            putBoolean("music_bridge_enabled", next.musicBridgeEnabled)
            putString("weather_city", next.weatherCity)
            putInt("weather_phenom", next.weatherPhenomenon)
            putInt("weather_cur_c", next.weatherCurC)
            putInt("weather_low_c", next.weatherLowC)
            putInt("weather_high_c", next.weatherHighC)
            putBoolean("weather_f", next.weatherFahrenheit)
            putInt("weather_aqi", next.weatherAqi)
            putBoolean("activity_remind_enabled", next.activityRemindEnabled)
            putBoolean("continuous_hr_enabled", next.continuousHrEnabled)
            putBoolean("periodic_spo2_enabled", next.periodicSpo2Enabled)
            putBoolean("sci_sleep_enabled", next.sciSleepEnabled)
            putBoolean("hrv_auto_detect_enabled", next.hrvAutoDetectEnabled)
            putBoolean("dnd_enabled", next.dndEnabled)
            putInt("disconnect_reminder", next.disconnectReminder.toStoredFlag())
            putInt("stress_monitoring", next.stressMonitoring.toStoredFlag())
            putInt("smart_hr", next.smartHeartRate.toStoredFlag())
            putInt("heart_high_alert", next.heartHighAlert ?: -1)
            putInt("heart_low_alert", next.heartLowAlert ?: -1)
            putInt("schedule_enabled", next.scheduleEnabled.toStoredFlag())
            putBoolean("weather_push_enabled", next.weatherPushEnabled)
            putLong("weather_updated_sec", next.weatherUpdatedSec)
        }.apply()
        _state.value = next
    }
}

private fun Boolean?.toStoredFlag(): Int = when (this) {
    true -> 1
    false -> 0
    null -> -1
}
