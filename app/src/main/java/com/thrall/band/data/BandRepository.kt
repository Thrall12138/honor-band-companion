package com.thrall.band.data

import android.util.Log
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandDailyToolsBridge
import com.thrall.band.ble.BandWeatherPusher
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.MediaPlaybackSnapshot
import com.thrall.band.ble.WeatherDraft
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.AlarmProtocol
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.DailyMotionParsed
import com.thrall.band.ble.protocol.DeviceSwitchStatusParsed
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.MagicDeployResult
import com.thrall.band.ble.protocol.MagicWatchFaceDeployer
import com.thrall.band.ble.protocol.MagicWfInfoParsed
import com.thrall.band.ble.protocol.SciSleepFrameParsed
import com.thrall.band.ble.protocol.STRESS_METRIC_CODE
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.StressFileDownloader
import com.thrall.band.ble.protocol.StressProtocol
import com.thrall.band.ble.protocol.StressReading
import com.thrall.band.ble.protocol.UploadProgress
import com.thrall.band.ble.protocol.WatchFaceItemParsed
import com.thrall.band.ble.protocol.WatchFaceProtocol
import com.thrall.band.ble.protocol.WorkoutProtocol
import com.thrall.band.watchface.MagicWfProjectSpec
import com.thrall.band.watchface.WatchFaceProjectConfigCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.time.LocalDate
import kotlin.math.roundToInt

data class SyncReport(
    val ok: Boolean,
    val summaryMarker: String
)

internal data class AlarmEditResult(val read: AlarmListRead, val message: String, val saved: Boolean = false)

class BandRepository(
    private val dao: BandDao,
    private val watchFaceDao: WatchFaceDao,
    private val connectionManager: BandConnectionManager,
    private val uploadEngine: CommonUploadEngine,
    private val watchFaceDeployer: MagicWatchFaceDeployer,
    private val dailyToolsBridge: BandDailyToolsBridge,
    val preferences: DevicePreferencesStore
) {
    companion object {
        private const val TAG = "BandCompanion"
    }

    val connectionState: StateFlow<ConnectionState> = connectionManager.connectionState
    val metadataState: StateFlow<DeviceMetadataUiState> = preferences.state
    val uploadProgress: StateFlow<UploadProgress> = uploadEngine.progress

    val isFindPhoneRinging: StateFlow<Boolean> = dailyToolsBridge.isFindPhoneRinging

    private val hardwareSwitches = Mutex()
    private val sleepFrameWrites = Mutex()
    private val watchFaceProjectWrites = Mutex()
    private val workoutDetailSync = Mutex()
    private val alarmWrites = Mutex()
    private val findBandCommands = Mutex()
    private val weatherOperations = Mutex()
    private val stressFileDownloader = StressFileDownloader(connectionManager) { Log.i(TAG, it) }

    fun observeWatchFaceProjects(): Flow<List<WatchFaceProjectEntity>> = watchFaceDao.observeAllProjects()
    fun observeWorkoutDetailPoints(recordId: Int): Flow<List<WorkoutDetailPointEntity>> = dao.observeWorkoutDetailPoints(recordId)
    fun observeWorkoutPaces(recordId: Int): Flow<List<WorkoutPaceEntity>> = dao.observeWorkoutPaces(recordId)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun observeHealthDay(date: LocalDate): Flow<HealthDay> {
        val window = HealthDayWindow(date)
        val start = window.startSec
        val end = window.endSec
        val measurements = combine(
            dao.observeDailySummary(start, end),
            dao.observeMinuteSamples(start, end),
            dao.observeHrvSamplesInWindow(start, end),
            dao.observeIntensityStates(start, end),
            dao.observeWorkouts(start, end)
        ) { summary, minutes, hrv, intensity, workouts ->
            HealthDay(
                date, summary, minutes, hrv,
                intensity.map { it.copy(startEpochSec = maxOf(start, it.startEpochSec), endEpochSec = minOf(end + 1, it.endEpochSec)) },
                workouts
            )
        }
        val sleep = dao.observeSleepSessionInRange(start, end).flatMapLatest { session ->
            if (session == null) flowOf(null to emptyList())
            else dao.observeSleepSegments(session.sessionDaySec).map { session to it }
        }
        return combine(measurements, sleep) { day, (session, segments) ->
            day.copy(sleep = session, sleepSegments = segments)
        }
    }

    fun setPaused(paused: Boolean) {
        preferences.update { it.copy(isPaused = paused) }
        connectionManager.setPaused(paused)
    }

    fun updateGoals(stepGoal: Int, calorieGoal: Int, activeMinutesGoal: Int) {
        preferences.update {
            it.copy(
                stepGoal = stepGoal.coerceIn(1000, 30000),
                calorieGoal = calorieGoal.coerceIn(100, 2000),
                activeMinutesGoal = activeMinutesGoal.coerceIn(10, 180)
            )
        }
    }

    suspend fun syncGoalsToBand(stepGoal: Int, calorieGoal: Int, activeMinutesGoal: Int): Boolean {
        updateGoals(stepGoal, calorieGoal, activeMinutesGoal)
        val metadata = metadataState.value
        if (!connectionManager.ensureConnected()) return false
        return writeSetting(
            HealthProtocol.buildSetMotionGoalRequest(
                metadata.stepGoal, metadata.calorieGoal, activeMinutes = metadata.activeMinutesGoal
            ),
            "MOTION_GOAL"
        )
    }

    suspend fun buildOfflineBackupJson(): String {
        val metadata = metadataState.value
        return HealthDataExporter.toJson(
            OfflineHealthBackup(
                exportedAtEpochSec = System.currentTimeMillis() / 1_000L,
                model = metadata.model,
                firmwareVersion = metadata.firmwareVersion,
                dailySummaries = dao.getAllDailySummaries(),
                sleepSessions = dao.getAllSleepSessions(),
                hrvSamples = dao.getAllHrvSamples(),
                workouts = dao.getAllWorkouts()
            )
        )
    }

    suspend fun buildDailySummaryCsv(): String =
        HealthDataExporter.dailySummariesToCsv(dao.getAllDailySummaries())

    suspend fun stopFindPhoneRing(): Boolean = dailyToolsBridge.stopFindPhoneRinging()

    suspend fun findBand(ring: Boolean): Boolean = findBandCommands.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        if (ring) {
            val state = connectionManager.request(SettingProtocol.buildGetFindWearStateRequest(), timeoutMs = 3_000L)
            Log.i(TAG, "FIND_BAND_STATE status=${state?.errorCode} state=${state?.let { SettingProtocol.parseFindWearState(it.body) }}")
        }
        writeSetting(SettingProtocol.buildFindBandRequest(ring), "FIND_BAND")
    }

    suspend fun syncTimeNow(): Boolean {
        if (!connectionManager.ensureConnected()) return false
        val nowSec = System.currentTimeMillis() / 1000L
        val getClockPkt = connectionManager.request(SettingProtocol.buildGetTimeClockRequest())
        val parsedClock = getClockPkt?.let { SettingProtocol.parseGetTimeClock(it.body) }
        val tzPair = if (parsedClock != null) {
            parsedClock.tzByte0 to parsedClock.tzByte1
        } else {
            SettingProtocol.encodeTimezoneBytes(nowSec * 1000L)
        }
        val setPkt = connectionManager.request(SettingProtocol.buildSetTimeClockRequest(nowSec, tzPair))
        val ok = setPkt != null && (setPkt.errorCode == SettingProtocol.STATUS_SUCCESS || setPkt.errorCode < 0)
        Log.i(TAG, "TIME_SYNC_OK ok=$ok status=${setPkt?.errorCode ?: -1}")
        return ok
    }

    suspend fun refreshWatchFaceParams() {
        if (!connectionManager.ensureConnected()) return
        val params = connectionManager.request(WatchFaceProtocol.buildWatchFaceParamsRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { WatchFaceProtocol.parseWatchFaceParams(it.body) } ?: return
        preferences.update {
            it.copy(
                watchFaceWidth = params.widthPx,
                watchFaceHeight = params.heightPx,
                watchFaceShape = params.productShape,
                watchFaceAlbumSlots = params.albumSlots
            )
        }
        Log.i(TAG, "WATCHFACE_PARAMS_OK dims=${params.widthPx}x${params.heightPx} shape=${params.productShape}")
    }

    suspend fun listInstalledWatchFaces(): List<WatchFaceItemParsed> {
        if (!connectionManager.ensureConnected()) return emptyList()
        val pkt = connectionManager.request(WatchFaceProtocol.buildWatchFaceListRequest())
            ?.takeIf { it.isReadableReply() } ?: return emptyList()
        val list = WatchFaceProtocol.parseWatchFaceList(pkt.body)
        preferences.update { it.copy(installedWatchFaceCount = list.size) }
        Log.i(TAG, "WATCHFACE_LIST_OK count=${list.size}")
        return list
    }

    suspend fun applyWatchFace(id: String, version: String): Boolean {
        if (!connectionManager.ensureConnected()) return false
        return writeSetting(WatchFaceProtocol.buildApplyWatchFaceRequest(id, version, 1), "WATCHFACE_APPLY")
    }

    suspend fun deleteWatchFace(id: String, version: String): Boolean {
        if (!connectionManager.ensureConnected()) return false
        return writeSetting(WatchFaceProtocol.buildApplyWatchFaceRequest(id, version, operate = 2), "WATCHFACE_DELETE")
    }

    suspend fun queryMagicWfSlots(): MagicWfInfoParsed? {
        if (!connectionManager.ensureConnected()) return null
        return watchFaceDeployer.querySlots()?.also {
            Log.i(TAG, "MAGIC_WF_SLOTS_OK count=${it.entries.size} maxBg=${it.maxBg}")
        }
    }

    suspend fun deleteMagicWfSlot(slotName: String): Boolean = watchFaceDeployer.deleteSlot(slotName)

    suspend fun saveWatchFaceProject(spec: MagicWfProjectSpec, previewPath: String) {
        watchFaceProjectWrites.withLock {
            val previous = watchFaceDao.getProject(spec.projectId)?.takeIf { it.slotName == spec.slotName }
            watchFaceDao.upsertProject(
                WatchFaceProjectEntity(
                    projectId = spec.projectId,
                    title = spec.title,
                    slotName = spec.slotName,
                    widthPx = spec.widthPx,
                    heightPx = spec.heightPx,
                    configJson = WatchFaceProjectConfigCodec.encode(spec),
                    previewPath = previewPath,
                    bgPath = spec.bgImagePath.orEmpty(),
                    foregroundPath = spec.foregroundImagePath,
                    fontPath = spec.customFontPath,
                    depthEnabled = spec.depthEnabled,
                    updatedAtEpochSec = System.currentTimeMillis() / 1000L,
                    lastUploadedAtEpochSec = previous?.lastUploadedAtEpochSec
                )
            )
        }
    }

    suspend fun deleteWatchFaceProject(projectId: String) = watchFaceProjectWrites.withLock {
        watchFaceDao.deleteProject(projectId)
    }

    @Suppress("UNUSED_PARAMETER") // The spec owns the project ID, including for a first upload.
    suspend fun deployWatchFaceContainer(
        projectId: String?,
        spec: MagicWfProjectSpec,
        previewPath: String,
        containerBytes: ByteArray
    ): MagicDeployResult {
        saveWatchFaceProject(spec, previewPath)
        val result = watchFaceDeployer.deploy(spec.slotName, containerBytes, activatePhotoHost = true)
        if (result.ok) {
            watchFaceProjectWrites.withLock {
                if (watchFaceDao.getProject(spec.projectId)?.slotName == spec.slotName) {
                    watchFaceDao.markUploaded(spec.projectId, spec.slotName, System.currentTimeMillis() / 1000L)
                }
            }
            listInstalledWatchFaces()
        }
        return result
    }

    suspend fun setScreenAutoLight(enabled: Boolean): Boolean = hardwareSwitches.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        if (!writeSetting(SettingProtocol.buildSetScreenAutoLightRequest(enabled), "SCREEN_AUTO_LIGHT")) return@withLock false
        val actual = readScreenAutoLight()
        if (actual != null) preferences.update { it.copy(screenAutoLight = actual) }
        actual == enabled
    }

    suspend fun setActivityRemind(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetActivityRemindRequest(enabled), "ACTIVITY_REMIND") {
            it.copy(activityRemindEnabled = enabled)
        }

    suspend fun setContinuousHeartRate(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetContinuousHeartRateRequest(enabled), "CONTINUOUS_HR") {
            it.copy(continuousHrEnabled = enabled)
        }

    suspend fun setContinuousBloodOxygen(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetContinuousBloodOxygenRequest(enabled), "PERIODIC_SPO2") {
            it.copy(periodicSpo2Enabled = enabled)
        }

    suspend fun setSciSleep(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetSciSleepRequest(enabled), "SCI_SLEEP") {
            it.copy(sciSleepEnabled = enabled)
        }

    suspend fun setHrvAutoDetect(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetHrvDetectionSwitchStatusRequest(enabled), "HRV_DETECT") {
            it.copy(hrvAutoDetectEnabled = enabled)
        }

    suspend fun setDoNotDisturb(enabled: Boolean): Boolean =
        writeHardwareSwitch(SettingProtocol.buildSetDoNotDisturbRequest(enabled), "DND_MODE") {
            it.copy(dndEnabled = enabled)
        }

    suspend fun setDisconnectReminder(enabled: Boolean): Boolean =
        writeHardwareSwitch(SettingProtocol.buildSetDisconnectReminderRequest(enabled), "DISCONNECT_REMINDER") {
            it.copy(disconnectReminder = enabled)
        }

    suspend fun setStressMonitoring(enabled: Boolean): Boolean =
        writeHardwareSwitch(HealthProtocol.buildSetAutoStressRequest(enabled), "AUTO_STRESS") {
            it.copy(stressMonitoring = enabled)
        }

    suspend fun setHeartRateMode(smart: Boolean, enabled: Boolean = true): Boolean =
        writeHardwareSwitch(
            if (smart) HealthProtocol.buildSetAutoHeartRateRequest(enabled)
            else HealthProtocol.buildSetContinuousHeartRateRequest(enabled),
            "HEART_RATE_MODE"
        ) {
            it.copy(smartHeartRate = smart && enabled, continuousHrEnabled = !smart && enabled)
        }

    suspend fun setHeartRateAlert(high: Boolean, limit: Int): Boolean =
        writeHardwareSwitch(HealthProtocol.buildHeartRateAlertRequest(high, limit), "HEART_RATE_ALERT") {
            if (high) it.copy(heartHighAlert = limit) else it.copy(heartLowAlert = limit)
        }

    suspend fun setScheduleEnabled(enabled: Boolean): Boolean =
        writeHardwareSwitch(SettingProtocol.buildSetDeviceSwitchInfoRequest(8, 8, if (enabled) 8 else 0), "SCHEDULE_SWITCH") {
            it.copy(scheduleEnabled = enabled)
        }

    suspend fun setTemperatureUnit(fahrenheit: Boolean): Boolean = weatherOperations.withLock {
        writeHardwareSwitch(DailyToolsProtocol.buildTempUnitSet(fahrenheit), "WEATHER_UNIT") {
            it.copy(weatherFahrenheit = fahrenheit)
        }
    }

    internal suspend fun readAlarms(): AlarmListRead = alarmWrites.withLock {
        if (!connectionManager.ensureConnected()) return@withLock AlarmListRead.Unavailable
        readAlarmsFromBand()
    }

    private suspend fun readAlarmsFromBand(): AlarmListRead {
        val reply = connectionManager.request(AlarmProtocol.readRequest())
        val result = AlarmProtocol.readResult(reply)
        Log.i(TAG, "ALARM_LIST_READ status=${reply?.errorCode} count=${(result as? AlarmListRead.Entries)?.alarms?.size}")
        return result
    }

    internal suspend fun changeAlarm(
        expected: BandAlarm?,
        changed: BandAlarm?,
        confirmedEmpty: Boolean
    ): AlarmEditResult = alarmWrites.withLock {
        if (!connectionManager.ensureConnected()) {
            return@withLock AlarmEditResult(AlarmListRead.Unavailable, "请连接手环后再保存闹钟")
        }
        val before = readAlarmsFromBand()
        val current = when (before) {
            is AlarmListRead.Entries -> before.alarms
            AlarmListRead.EmptyUnconfirmed -> if (confirmedEmpty && expected == null) emptyList()
                else return@withLock AlarmEditResult(before, "请先核对手环上的事务闹钟列表")
            AlarmListRead.Unavailable -> return@withLock AlarmEditResult(before, "无法读取手环闹钟，保存失败")
        }
        val next = if (expected == null) {
            if (changed == null || current.size >= AlarmProtocol.LIMIT) {
                return@withLock AlarmEditResult(before, "手环事务闹钟已达上限")
            }
            current + changed.copy(id = AlarmProtocol.nextId(current))
        } else {
            if (expected !in current) return@withLock AlarmEditResult(before, "手环上的闹钟已变化，请重新打开编辑")
            current.mapNotNull { if (it.id == expected.id) changed?.copy(id = expected.id) else it }
        }
        if (!writeSetting(AlarmProtocol.writeRequest(next), "ALARM_LIST")) {
            return@withLock AlarmEditResult(readAlarmsFromBand(), "手环未确认闹钟变更")
        }
        val after = readAlarmsFromBand()
        if (after is AlarmListRead.Entries && after.alarms.toSet() == next.toSet()) {
            AlarmEditResult(after, if (changed == null) "已删除手环闹钟" else "已保存到手环", saved = true)
        } else {
            AlarmEditResult(after, "手环已接收变更，回读未能确认", saved = true)
        }
    }

    private suspend fun writeHardwareSwitch(
        request: ByteArray,
        marker: String,
        update: (DeviceMetadataUiState) -> DeviceMetadataUiState
    ): Boolean = hardwareSwitches.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        val ok = writeSetting(request, marker)
        if (ok) preferences.update(update)
        ok
    }

    suspend fun setTimeDisplayFormat(dateFormat: Int = 1, timeFormat: Int = 2): Boolean {
        if (!connectionManager.ensureConnected()) return false
        val ok = writeSetting(SettingProtocol.buildSetTimeDisplayRequest(dateFormat, timeFormat), "TIME_DISPLAY_FORMAT")
        if (ok) preferences.update { it.copy(dateFormatCode = dateFormat, use24HourFormat = (timeFormat == 2)) }
        return ok
    }

    suspend fun refreshHardwareSwitches(): Boolean = hardwareSwitches.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        val autoLightState = readScreenAutoLight()
        val switchStatus = queryDeviceSwitchStatus()
        val autoOk = autoLightState != null
        val switchOk = switchStatus != null
        Log.i(TAG, "SWITCH_STATUS_OK autoLight=$autoOk switch9a=$switchOk")

        val activityRemind = connectionManager.request(HealthProtocol.buildGetActivityRemindRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseActivityRemind(it.body) }
        val heartRate = connectionManager.request(HealthProtocol.buildGetHeartRateSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseHeartRateSwitchStatus(it.body) }
        val spo2 = connectionManager.request(HealthProtocol.buildGetSpo2SwitchStatusRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseSpo2SwitchStatus(it.body) }
        val sleep = connectionManager.request(HealthProtocol.buildGetSleepSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseSleepSwitchStatus(it.body) }
        val hrv = connectionManager.request(HealthProtocol.buildQueryHrvDetectionSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseHrvDetectionSwitchStatus(it.body) }
        val stress = connectionManager.request(HealthProtocol.buildGetStressSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { HealthProtocol.parseStressSwitchStatus(it.body) }

        val hrOk = heartRate != null
        val spo2Ok = spo2 != null
        val sleepOk = sleep != null
        val hrvOk = hrv != null
        val remindOk = activityRemind != null
        val anyOk = autoOk || switchOk || hrOk || spo2Ok || sleepOk || hrvOk || remindOk || stress != null
        if (anyOk) {
            preferences.update {
                it.copy(
                    screenAutoLight = autoLightState ?: it.screenAutoLight,
                    dndEnabled = switchStatus?.let { status -> (status.valMask and 0x04) != 0 } ?: it.dndEnabled,
                    activityRemindEnabled = activityRemind?.enabled ?: it.activityRemindEnabled,
                    continuousHrEnabled = heartRate?.continuousMeasure ?: it.continuousHrEnabled,
                    periodicSpo2Enabled = spo2?.periodicSpo2 ?: it.periodicSpo2Enabled,
                    sciSleepEnabled = sleep?.sleepMonitoring ?: it.sciSleepEnabled,
                    hrvAutoDetectEnabled = hrv ?: it.hrvAutoDetectEnabled,
                    disconnectReminder = switchStatus?.takeIf { status -> status.capMask and 1 != 0 }
                        ?.let { status -> status.valMask and 1 != 0 } ?: it.disconnectReminder,
                    scheduleEnabled = switchStatus?.takeIf { status -> status.capMask and 8 != 0 }
                        ?.let { status -> status.valMask and 8 != 0 } ?: it.scheduleEnabled,
                    stressMonitoring = stress ?: it.stressMonitoring,
                    smartHeartRate = heartRate?.autoMeasure ?: it.smartHeartRate,
                    heartHighAlert = heartRate?.let { reading -> if (reading.raiseRemind) reading.raiseValue else 0 }
                        ?: it.heartHighAlert,
                    heartLowAlert = heartRate?.let { reading -> if (reading.downRemind) reading.downValue else 0 }
                        ?: it.heartLowAlert
                )
            }
        }
        Log.i(TAG, "HEALTH_SWITCHES_OK hr=$hrOk spo2=$spo2Ok sleep=$sleepOk hrv=$hrvOk remind=$remindOk")
        anyOk
    }

    private suspend fun readScreenAutoLight(): Boolean? =
        connectionManager.request(SettingProtocol.buildGetScreenAutoLightRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { SettingProtocol.parseScreenAutoLightState(it.body) }

    suspend fun queryDeviceSwitchStatus(): DeviceSwitchStatusParsed? {
        val pkt = connectionManager.request(SettingProtocol.buildQueryDeviceSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() } ?: return null
        return SettingProtocol.parseDeviceSwitchStatus(pkt.body)
    }

    suspend fun pushWeather(draft: WeatherDraft): Boolean = weatherOperations.withLock {
        if (!metadataState.value.weatherPushEnabled) return@withLock false
        val ok = BandWeatherPusher.pushWeather(connectionManager, draft)
        if (ok) {
            preferences.update {
                it.copy(
                    weatherCity = draft.city,
                    weatherPhenomenon = draft.phenomenon,
                    weatherCurC = draft.currentC,
                    weatherLowC = draft.lowC,
                    weatherHighC = draft.highC,
                    weatherFahrenheit = draft.fahrenheit,
                    weatherAqi = draft.aqi,
                    weatherUpdatedSec = System.currentTimeMillis() / 1000L
                )
            }
        }
        Log.i(TAG, "WEATHER_PUSH_OK ok=$ok")
        ok
    }

    internal suspend fun respondToWeatherRequest() = weatherOperations.withLock {
        val state = metadataState.value
        val age = System.currentTimeMillis() / 1000L - state.weatherUpdatedSec
        if (!state.weatherPushEnabled || state.isPaused || state.weatherUpdatedSec == 0L || age !in 0..21_600L) return@withLock
        BandWeatherPusher.pushWeather(
            connectionManager,
            WeatherDraft(
                city = state.weatherCity, phenomenon = state.weatherPhenomenon, currentC = state.weatherCurC,
                lowC = state.weatherLowC, highC = state.weatherHighC, fahrenheit = state.weatherFahrenheit,
                aqi = state.weatherAqi
            ),
            nowSec = state.weatherUpdatedSec
        )
        Unit
    }

    suspend fun sendTestNotification(vibrate: Boolean): Int? =
        dailyToolsBridge.notificationForwarder.sendTestNotification(vibrate)

    suspend fun recallTestNotification(msgId: Int): Boolean =
        dailyToolsBridge.notificationForwarder.recallTestNotification(msgId)

    suspend fun pushMusicSnapshot(snapshot: MediaPlaybackSnapshot): Boolean =
        dailyToolsBridge.musicController.pushPlaybackInfo(snapshot)

    private suspend fun writeSetting(request: ByteArray, marker: String): Boolean {
        val pkt = connectionManager.request(request)
        val ok = pkt != null && !pkt.isEncrypted && pkt.errorCode == SettingProtocol.STATUS_SUCCESS
        Log.i(TAG, "$marker ok=$ok status=${pkt?.errorCode ?: -1}")
        return ok
    }

    private fun MbbPacket.isReadableReply(): Boolean =
        !isEncrypted && (errorCode < 0 || errorCode == SettingProtocol.STATUS_SUCCESS)

    suspend fun syncAll(): SyncReport {
        dao.deleteInvalidHrvSamples()
        if (!connectionManager.ensureConnected()) {
            return SyncReport(false, "BLE_NOT_READY")
        }

        // 1. Battery (01 08)
        connectionManager.request(SettingProtocol.buildBatteryRequest())?.let { pkt ->
            val battery = SettingProtocol.parseBatteryReply(pkt.body)
            if (battery != null) {
                preferences.update {
                    it.copy(batteryPercent = battery.percent, chargeState = battery.chargeState)
                }
                Log.i(TAG, "BATTERY_READ_OK")
            }
        }

        // 2. Safe device info (01 07)
        connectionManager.request(SettingProtocol.buildSafeDeviceInfoRequest())?.let { pkt ->
            val info = SettingProtocol.parseSafeDeviceInfo(pkt.body)
            if (info != null) {
                preferences.update {
                    it.copy(
                        model = info.model.ifEmpty { info.btModel.ifEmpty { it.model } },
                        firmwareVersion = info.systemVersion.ifEmpty { info.firmwareVersion.ifEmpty { it.firmwareVersion } },
                        protocolVersion = info.protocolVersion.ifEmpty { it.protocolVersion }
                    )
                }
                Log.i(TAG, "DEVICE_INFO_OK")
            }
        }

        // 3. Time sync check & write (01 06 -> 01 05)
        syncTimeNow()

        // 4. WatchFace params & installed list (27 01 / 27 02)
        refreshWatchFaceParams()
        listInstalledWatchFaces()

        // 5. Daily motion summary (07 03)
        var restingHr: Int? = null
        var cachedDaily: DailyMotionParsed? = null
        val (windowStart, windowEnd) = todayAndYesterdayWindowSec()
        val todayStartSec = startOfTodayEpochSec()

        connectionManager.request(HealthProtocol.buildDailySummaryRequest())?.let { pkt ->
            if (!pkt.isEncrypted) {
                val daily = HealthProtocol.parseDailySummary(pkt.body)
                if (daily != null) {
                    cachedDaily = daily
                    dao.upsertDailySummary(
                        DailySummaryEntity(
                            dayEpochSec = todayStartSec,
                            totalSteps = daily.steps,
                            totalCalories = daily.totalCalories,
                            totalDistanceMeters = daily.distanceMeters,
                            activeMinutes = daily.activeMinutes,
                            climbHeightMeters = daily.climbMeters,
                            restingHr = restingHr,
                            updatedAtEpochSec = System.currentTimeMillis() / 1000L
                        )
                    )
                    Log.i(TAG, "DAILY_SUMMARY_OK fields=${daily.fieldCount}")
                }
            }
        }

        // 6. Motion minute history (07 0A / 07 0B)
        var motionFramesFetched = 0
        connectionManager.request(HealthProtocol.buildMotionCountRequest(windowStart, windowEnd))?.let { countPkt ->
            val totalFrames = HealthProtocol.parseMotionCount(countPkt.body)
            if (totalFrames >= 0) {
                val batch = ArrayList<MinuteSampleEntity>()
                for (idx in 0 until totalFrames) {
                    val framePkt = connectionManager.request(HealthProtocol.buildMotionFrameRequest(idx)) ?: break
                    val parsed = HealthProtocol.parseMotionFrame(framePkt.body) ?: continue
                    motionFramesFetched++
                    for (s in parsed.samples) {
                        if (s.metricCode == "RESTING_HEART_RATE_V2" || s.metricCode == "RESTING_HEART_RATE") {
                            restingHr = s.value
                        }
                        batch.add(
                            MinuteSampleEntity(
                                epochMinuteSec = s.epochMinuteSec,
                                metricCode = s.metricCode,
                                valueInt = s.value,
                                frameIndex = s.frameIndex
                            )
                        )
                    }
                }
                if (batch.isNotEmpty()) {
                    dao.upsertMinuteSamples(batch)
                }
                Log.i(TAG, "MOTION_SYNC_OK frames=$motionFramesFetched/$totalFrames samples=${batch.size}")
            }
        }

        // Update daily summary resting HR if discovered in minute samples
        val dailyForHr = cachedDaily
        if (restingHr != null && dailyForHr != null) {
            dao.upsertDailySummary(
                DailySummaryEntity(
                    dayEpochSec = todayStartSec,
                    totalSteps = dailyForHr.steps,
                    totalCalories = dailyForHr.totalCalories,
                    totalDistanceMeters = dailyForHr.distanceMeters,
                    activeMinutes = dailyForHr.activeMinutes,
                    climbHeightMeters = dailyForHr.climbMeters,
                    restingHr = restingHr,
                    updatedAtEpochSec = System.currentTimeMillis() / 1000L
                )
            )
        }

        // 7. TruSleep scientific sleep (07 2B / 07 2C)
        var sleepFramesFetched = 0
        connectionManager.request(HealthProtocol.buildSciSleepCountRequest(windowStart, windowEnd))?.let { countPkt ->
            val totalSci = HealthProtocol.parseSciSleepCount(countPkt.body)
            if (totalSci >= 0) {
                for (idx in 0 until totalSci) {
                    val framePkt = connectionManager.request(HealthProtocol.buildSciSleepFrameRequest(idx)) ?: break
                    val parsed = HealthProtocol.parseSciSleepFrame(framePkt.body) ?: continue
                    sleepFramesFetched++
                    persistSciSleepFrame(parsed)
                }
                Log.i(TAG, "SLEEP_SYNC_OK frames=$sleepFramesFetched/$totalSci")
            }
        }

        // 8. HRV history (23 20 / 23 21)
        connectionManager.request(HealthProtocol.buildHrvCountRequest(windowStart, windowEnd))
            ?.takeIf { it.isReadableReply() }?.let { countPkt ->
                val hrvCount = HealthProtocol.parseHrvCount(countPkt.body)
                var hrvFramesFetched = 0
                val hrvBatch = ArrayList<HrvSampleEntity>()
                for (idx in 0 until hrvCount) {
                    val pkt = connectionManager.request(HealthProtocol.buildHrvFrameRequest(idx)) ?: break
                    if (!pkt.isReadableReply()) continue
                    val frame = HealthProtocol.parseHrvFrame(pkt.body) ?: continue
                    hrvFramesFetched++
                    for (sample in frame.entries) {
                        if (!(sample.sdnn in 0.5f..500f && sample.rmssd in 0.5f..500f)) continue
                        hrvBatch.add(
                            HrvSampleEntity(
                                startEpochSec = sample.startEpochSec,
                                endEpochSec = sample.endEpochSec,
                                algVersion = sample.algVersion,
                                sdnn = sample.sdnn,
                                rmssd = sample.rmssd,
                                frameIndex = frame.index
                            )
                        )
                    }
                }
                if (hrvBatch.isNotEmpty()) dao.upsertHrvSamples(hrvBatch)
                Log.i(TAG, "HRV_SYNC_OK frames=$hrvFramesFetched/$hrvCount samples=${hrvBatch.size}")
            }

        // 8b. Intensity state history (07 1F / 07 20)
        connectionManager.request(HealthProtocol.buildStateFrameIndexRequest(windowStart, windowEnd))
            ?.takeIf { it.isReadableReply() }?.let { countPkt ->
                val count = HealthProtocol.parseStateFrameCount(countPkt.body)
                if (count >= 0) {
                    var fetched = 0
                    val batch = ArrayList<IntensityStateEntity>()
                    for (idx in 0 until count.coerceAtMost(32)) {
                        val pkt = connectionManager.request(HealthProtocol.buildStateFrameRequest(idx)) ?: break
                        val readablePkt = pkt.takeIf { it.isReadableReply() } ?: continue
                        fetched++
                        batch += HealthProtocol.parseStateFrame(readablePkt.body).map { state ->
                            IntensityStateEntity(state.startEpochSec, state.endEpochSec, state.motionType)
                        }
                    }
                    if (batch.isNotEmpty()) dao.upsertIntensityStates(batch)
                    Log.i(TAG, "INTENSITY_SYNC_OK frames=$fetched/$count states=${batch.size}")
                }
            }

        // 9. Recent 30d workouts and recovery heart rate (17 07 / 08 / 0A / 0C / 18)
        val nowSec = System.currentTimeMillis() / 1000L
        val thirtyDaysStart = nowSec - 30L * 86400L
        connectionManager.request(WorkoutProtocol.buildWorkoutListRequest(thirtyDaysStart, nowSec))?.let { listPkt ->
            val list = WorkoutProtocol.parseWorkoutList(listPkt.body)
            val workouts = ArrayList<WorkoutSummaryEntity>()
            for (item in list.takeLast(5)) {
                var summaryPkt = connectionManager.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = false))
                if (summaryPkt != null && summaryPkt.errorCode == 123001L) {
                    summaryPkt = connectionManager.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = true))
                }
                val parsed = summaryPkt?.let { WorkoutProtocol.parseWorkoutSummary(item.recordId, it.body) }
                    ?: continue
                val computedAvgHr = if (item.index > 0 || item.paceIndex > 0) {
                    fetchAndPersistWorkoutDetails(parsed.recordId, item.index, item.paceIndex)
                } else {
                    null
                }
                workouts.add(
                    WorkoutSummaryEntity(
                        recordId = parsed.recordId,
                        sportType = parsed.sportType,
                        startEpochSec = parsed.startEpochSec,
                        durationSec = parsed.durationSec,
                        distanceMeters = parsed.distanceMeters,
                        calories = parsed.calories,
                        avgHr = parsed.avgHr.takeIf { it > 0 } ?: computedAvgHr ?: 0,
                        paceIndex = item.paceIndex
                    )
                )
            }
            if (workouts.isNotEmpty()) {
                dao.upsertWorkouts(workouts)
            }
            Log.i(TAG, "WORKOUT_LIST_OK items=${list.size} summaries=${workouts.size}")
        }
        connectionManager.request(WorkoutProtocol.buildRecoveryHeartRateRequest(thirtyDaysStart, nowSec))
            ?.takeIf { it.isReadableReply() }?.let { pkt ->
                val list = WorkoutProtocol.parseRecoveryHeartRate(pkt.body)
                Log.i(TAG, "RECOVERY_HR_OK count=${list.size}")
            }

        syncStressHistory(windowStart, windowEnd)
        preferences.update { it.copy(lastSyncEpochSec = System.currentTimeMillis() / 1000L) }
        Log.i(TAG, "ROOM_PERSIST_OK")
        Log.i(TAG, "SYNC_COMPLETE")
        return SyncReport(true, "SYNC_COMPLETE")
    }

    private suspend fun syncStressHistory(startSec: Long, endSec: Long) {
        val readings = mutableMapOf<Long, Pair<StressReading, Int>>()
        fun collect(reading: StressReading, index: Int) {
            if (reading.epochSec !in startSec..endSec) return
            val minute = reading.epochSec / 60 * 60
            val previous = readings[minute]?.first
            if (previous == null || reading.epochSec >= previous.epochSec) readings[minute] = reading to index
        }
        val reply = connectionManager.request(StressProtocol.buildIndexRequest(startSec, endSec))
        val indices = reply?.takeIf { it.isReadableReply() }?.let { StressProtocol.parseIndices(it.body) }.orEmpty()
        for (index in indices.take(128)) {
            val packet = connectionManager.request(StressProtocol.buildFrameRequest(index)) ?: break
            if (!packet.isReadableReply()) continue
            val frame = StressProtocol.parseFrame(packet.body)?.takeIf { it.index == index } ?: continue
            frame.readings.forEach { collect(it, index) }
        }
        if (readings.isEmpty()) {
            val fileReadings = stressFileDownloader.read(startSec, endSec)
            fileReadings?.forEach { collect(it, 0) }
            Log.i(TAG, "STRESS_HISTORY_FILE fallbackStatus=${reply?.errorCode} records=${fileReadings?.size}")
        }
        if (readings.isNotEmpty()) {
            dao.upsertMinuteSamples(readings.map { (minute, reading) ->
                MinuteSampleEntity(minute, STRESS_METRIC_CODE, reading.first.score, reading.second)
            })
        }
        Log.i(TAG, "STRESS_SYNC_OK samples=${readings.size}")
    }

    suspend fun syncWorkoutDetail(recordId: Int, detailFrames: Int = 8, paceFrames: Int = 4): Boolean {
        if (!connectionManager.ensureConnected()) return false
        fetchAndPersistWorkoutDetails(recordId, detailFrames, paceFrames)
        return true
    }

    private suspend fun fetchAndPersistWorkoutDetails(
        recordId: Int,
        maxDetailFrames: Int,
        maxPaceFrames: Int
    ): Int? = workoutDetailSync.withLock {
        val allPoints = ArrayList<WorkoutDetailPointEntity>()
        for (idx in 0 until maxDetailFrames.coerceIn(0, 64)) {
            val pkt = connectionManager.request(WorkoutProtocol.buildWorkoutDetailRequest(recordId, idx))
                ?.takeIf { it.isReadableReply() } ?: break
            val frame = WorkoutProtocol.parseWorkoutDetail(pkt.body) ?: break
            if (frame.points.isEmpty()) break

            val pointEntities = frame.points.map { point ->
                val posture = point.runningPostureRaw?.let(WorkoutProtocol::parseRunningPosture)
                val postureV2 = point.runningPostureV2Raw?.let(WorkoutProtocol::parseRunningPostureV2)
                    ?.takeIf { it.valid }
                WorkoutDetailPointEntity(
                    recordId = recordId,
                    epochSec = point.epochSec,
                    heartRate = point.heartRate,
                    speed = point.speed,
                    stepFreq = point.stepFreq,
                    calorie = point.calorie,
                    elevation = point.elevation,
                    strideCm = posture?.strideCm,
                    groundContactMs = posture?.touchGroundTimeMs ?: postureV2?.contactTimeMs,
                    verticalOscillationMm = postureV2?.verticalOscillationMm,
                    frameIndex = frame.index
                )
            }
            dao.upsertWorkoutDetailPoints(pointEntities)
            allPoints += pointEntities
        }

        val allPaces = ArrayList<WorkoutPaceEntity>()
        for (idx in 0 until maxPaceFrames.coerceIn(0, 32)) {
            val pkt = connectionManager.request(WorkoutProtocol.buildWorkoutPaceRequest(recordId, idx))
                ?.takeIf { it.isReadableReply() } ?: break
            val paceEntities = WorkoutProtocol.parseWorkoutPace(recordId, pkt.body).map { entry ->
                WorkoutPaceEntity(
                    recordId, entry.pointIndex, entry.distance, entry.unit,
                    entry.pace.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                )
            }
            if (paceEntities.isNotEmpty()) dao.upsertWorkoutPaces(paceEntities)
            allPaces += paceEntities
        }

        if (allPoints.isNotEmpty() || allPaces.isNotEmpty()) {
            Log.i(TAG, "WORKOUT_DETAIL_OK recordId=$recordId points=${allPoints.size} paces=${allPaces.size}")
        }
        val heartRates = allPoints.mapNotNull { point -> point.heartRate?.takeIf { it in 30..240 } }
        heartRates.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    }

    private suspend fun persistSciSleepFrame(frame: SciSleepFrameParsed) = sleepFrameWrites.withLock {
        val existing = dao.getSleepSessionByDay(frame.dayTimeSec)
        var deepSec = 0
        var lightSec = 0
        var remSec = 0
        var awakeSec = 0
        var napSec = 0
        val segEntities = frame.segments.map { seg ->
            when (seg.stageCode) {
                0 -> awakeSec += seg.durationSec
                1 -> remSec += seg.durationSec
                2 -> lightSec += seg.durationSec
                3 -> deepSec += seg.durationSec
                4 -> napSec += seg.durationSec
            }
            SleepSegmentEntity(
                sessionDaySec = frame.dayTimeSec,
                startEpochSec = seg.startEpochSec,
                durationSec = seg.durationSec,
                stageCode = seg.stageCode
            )
        }
        val newPrimary = (deepSec + lightSec + remSec) / 60
        val newNap = napSec / 60
        val existingPrimary = existing?.let { it.deepMinutes + it.lightMinutes + it.remMinutes } ?: 0
        val session = if (existing != null && existingPrimary > newPrimary && newNap > 0) {
            existing.copy(napMinutes = maxOf(existing.napMinutes, newNap))
        } else {
            SleepSessionEntity(
                sessionDaySec = frame.dayTimeSec,
                sleepStartSec = frame.startTimeSec,
                sleepEndSec = frame.endTimeSec,
                sleepScore = frame.sleepScore,
                breathingScore = frame.breathingScore,
                continuityScore = frame.continuityScore,
                deepMinutes = deepSec / 60,
                lightMinutes = lightSec / 60,
                remMinutes = remSec / 60,
                awakeMinutes = awakeSec / 60,
                napMinutes = newNap
            )
        }
        dao.upsertSleepSession(session)
        dao.upsertSleepSegments(segEntities)
    }

    private fun startOfTodayEpochSec(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000L
    }

    private fun todayAndYesterdayWindowSec(): Pair<Long, Long> {
        val cal = Calendar.getInstance()
        val now = cal.timeInMillis / 1000L
        cal.add(Calendar.DATE, -1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000L to now
    }
}
