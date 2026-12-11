package com.thrall.band.data

import android.os.SystemClock
import android.util.Log
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.BandDailyToolsBridge
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.MbbPacket
import androidx.room.withTransaction
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.AlarmProtocol
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.ble.protocol.BODY_ENERGY_METRIC
import com.thrall.band.ble.protocol.BodyEnergyProtocol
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlin.math.roundToInt

internal data class AlarmEditResult(val read: AlarmListRead, val message: String, val saved: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
class BandRepository internal constructor(
    private val profiles: HealthProfileDatabases,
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
    private val switchReports = mutableMapOf<BandSwitchGroup, Long>()
    private val sleepFrameWrites = Mutex()
    private val watchFaceProjectWrites = Mutex()
    private val workoutDetailSync = Mutex()
    private val alarmWrites = Mutex()
    private val findBandCommands = Mutex()
    private val clockWrites = Mutex()
    private val batteryRefresh = Mutex()
    @Volatile
    private var lastBatterySessionGeneration = -1L
    @Volatile
    private var lastBatteryRefreshElapsedMs = 0L
    internal suspend fun currentHealthDatabase(): AppDatabase = profiles.database()

    private fun <T> observeHealth(read: (BandDao) -> Flow<T>): Flow<T> =
        flow { emit(profiles.database().bandDao()) }.flatMapLatest(read)

    fun observeWatchFaceProjects(): Flow<List<WatchFaceProjectEntity>> = watchFaceDao.observeAllProjects()
    fun observeWorkoutDetailPoints(recordId: Int): Flow<List<WorkoutDetailPointEntity>> =
        observeHealth { it.observeWorkoutDetailPoints(recordId) }
    fun observeWorkoutPaces(recordId: Int): Flow<List<WorkoutPaceEntity>> =
        observeHealth { it.observeWorkoutPaces(recordId) }
    fun observeWorkoutRecovery(workout: WorkoutSummaryEntity): Flow<WorkoutRecoveryEntity?> = observeHealth { dao ->
        dao.observeWorkoutRecovery(
            workout.recordId, workout.startEpochSec, workout.startEpochSec + workout.durationSec + 600
        )
    }

    internal fun observeHealthDay(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Flow<HealthDay> = observeHealth { dao ->
        val window = HealthDayWindow(date, zone)
        val start = window.startSec
        val end = window.endSec
        val measurements = combine(
            dao.observeDailySummary(start, end),
            dao.observeMinuteSamples(start, end),
            dao.observeHrvSamplesInWindow(start, end),
            dao.observeIntensityStates(start, end),
            dao.observeWorkoutsOverlapping(start, end)
        ) { summary, minutes, hrv, intensity, workouts ->
            HealthDay(
                date, summary, minutes, hrv,
                intensity.map { it.copy(startEpochSec = maxOf(start, it.startEpochSec), endEpochSec = minOf(end + 1, it.endEpochSec)) },
                workouts.filter { it.startEpochSec in start..end }, exerciseWorkouts = workouts
            )
        }
        val sleep = dao.observeSleepSessionInRange(start, end).distinctUntilChanged().flatMapLatest { session ->
            if (session == null) flowOf(HealthDay(date))
            else dao.observeSleepSegments(session.sessionDaySec).distinctUntilChanged().flatMapLatest { segments ->
                val detail = HealthDay(date, sleep = session, sleepSegments = segments)
                val timeline = sleepTimeline(session, segments)
                if (timeline == null) flowOf(detail)
                else dao.observeHrvSamplesOverlapping(timeline.startSec, timeline.endSec)
                    .map { detail.copy(sleepHrv = timeline.averageHrv(it)) }
                    .onStart { emit(detail) }
            }
        }
        combine(measurements, sleep) { day, detail ->
            day.copy(sleep = detail.sleep, sleepSegments = detail.sleepSegments, sleepHrv = detail.sleepHrv)
        }.onStart { emit(HealthDay(date)) }
    }.flowOn(Dispatchers.Default)

    internal fun observeSleepPeriod(start: LocalDate, endExclusive: LocalDate, zone: ZoneId) = observeHealth { dao ->
        dao.observeSleepSessionsInRange(start.atStartOfDay(zone).toEpochSecond(),
            endExclusive.atStartOfDay(zone).toEpochSecond() - 1)
            .map { it.mainSleepsByWakeDay(zone) }
    }

    internal fun observeMinutePeriod(start: LocalDate, end: LocalDate, zone: ZoneId, metric: DailyMetricQuery) =
        observeHealth { it.observeDailyMinuteTotals(dailyMetricQuery(start, end, zone, metric)) }

    internal fun observeHealthDates(start: LocalDate, end: LocalDate, zone: ZoneId): Flow<Set<LocalDate>> =
        observeHealth { it.observeRecordedDayStarts(healthDatesQuery(start, end, zone)) }
            .map { starts -> starts.map { Instant.ofEpochSecond(it).atZone(zone).toLocalDate() }.toSet() }

    internal fun observeEarliestHealthDate(zone: ZoneId): Flow<LocalDate?> =
        observeHealth { it.observeEarliestRecordedEpochSec() }
            .map { sec -> sec?.takeIf { it > 0L }?.let { Instant.ofEpochSecond(it).atZone(zone).toLocalDate() } }
            .distinctUntilChanged()

    internal fun observeSummaryPeriod(start: Long, end: Long) = observeHealth { it.observeSummaries(start, end) }

    internal fun observeHrvPeriod(start: Long, end: Long) = observeHealth { it.observeHrvSamplesInWindow(start, end) }

    internal fun observeWorkoutPeriod(start: Long, end: Long) = observeHealth { it.observeWorkouts(start, end) }

    internal fun observeExercisePeriod(start: Long, end: Long) = observeHealth { dao ->
        combine(dao.observeIntensityStates(start, end), dao.observeWorkoutsOverlapping(start, end)) { intensity, workouts ->
            intensity to workouts
        }
    }

    suspend fun syncGoalsToBand(stepGoal: Int, calorieGoal: Int, activeMinutesGoal: Int): Boolean {
        val steps = stepGoal.coerceIn(1000, 30000)
        val calories = calorieGoal.coerceIn(100, 2000)
        val minutes = activeMinutesGoal.coerceIn(10, 180)
        return writeHardwareSwitch(HealthProtocol.buildSetMotionGoalRequest(steps, calories, activeMinutes = minutes), "MOTION_GOAL") {
            it.copy(stepGoal = steps, calorieGoal = calories, activeMinutesGoal = minutes)
        }
    }

    suspend fun writeOfflineBackupJson(writer: Appendable) {
        val database = currentHealthDatabase()
        val dao = database.bandDao()
        val metadata = metadataState.value
        database.withTransaction {
            HealthDataExporter.writeJson(
                writer = writer,
                exportedAtEpochSec = System.currentTimeMillis() / 1_000L,
                model = metadata.model,
                firmwareVersion = metadata.firmwareVersion,
                dao = dao
            )
        }
    }

    suspend fun writeDailySummaryCsv(writer: Appendable) {
        val database = currentHealthDatabase()
        val dao = database.bandDao()
        database.withTransaction {
            HealthDataExporter.writeDailySummariesCsv(writer, dao)
        }
    }

    suspend fun buildOfflineBackupJson(): String = buildString { writeOfflineBackupJson(this) }

    suspend fun buildDailySummaryCsv(): String = buildString { writeDailySummaryCsv(this) }

    suspend fun stopFindPhoneRing(): Boolean = dailyToolsBridge.stopFindPhoneRinging()

    suspend fun findBand(ring: Boolean): Boolean = findBandCommands.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        if (ring) {
            val state = connectionManager.request(SettingProtocol.buildGetFindWearStateRequest(), timeoutMs = 3_000L)
            Log.i(TAG, "FIND_BAND_STATE status=${state?.errorCode} state=${state?.let { SettingProtocol.parseFindWearState(it.body) }}")
        }
        writeSetting(SettingProtocol.buildFindBandRequest(ring), "FIND_BAND")
    }

    internal suspend fun syncTime(session: BandSession, use24Hour: () -> Boolean): Boolean = clockWrites.withLock {
        val transport = connectionManager.transportFor(session)
        val now = System.currentTimeMillis()
        val zone = TimeZone.getDefault()
        val clock = transport.request(SettingProtocol.buildSetTimeClockRequest(
            now / 1000L, SettingProtocol.encodeTimezoneBytes(now, zone)
        ), timeoutMs = 4_000L)
        val timeFormat = if (use24Hour()) 2 else 1
        val format = writeTimeDisplay(transport, metadataState.value.dateFormatCode, timeFormat)
        val ok = clock?.isReadableReply() == true && format
        Log.i(TAG, "TIME_SYNC_OK ok=$ok status=${clock?.errorCode ?: -1} display=$format timeFormat=$timeFormat")
        ok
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
        val session = connectionManager.session.value ?: return@withLock false
        val transport = connectionManager.transportFor(session)
        if (!writeSetting(SettingProtocol.buildSetScreenAutoLightRequest(enabled), "SCREEN_AUTO_LIGHT", transport)) return@withLock false
        val actual = transport.request(SettingProtocol.buildGetScreenAutoLightRequest())
            ?.takeIf { it.isReadableReply() }
            ?.let { SettingProtocol.parseScreenAutoLightState(it.body) }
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
        val session = connectionManager.session.value ?: return@withLock false
        val group = switchGroupForWrite(request)
        val revision = synchronized(switchReports) { group?.let(switchReports::get) }
        val reply = connectionManager.transportFor(session).request(request)
        val ok = reply != null && !reply.isEncrypted && reply.errorCode == SettingProtocol.STATUS_SUCCESS
        Log.i(TAG, "$marker ok=$ok status=${reply?.errorCode ?: -1}")
        if (ok) synchronized(switchReports) {
            if (connectionManager.session.value == session && group?.let(switchReports::get) == revision) preferences.update(update)
        }
        ok
    }

    suspend fun setTimeDisplayFormat(dateFormat: Int, use24Hour: () -> Boolean): Boolean {
        if (!connectionManager.ensureConnected()) return false
        val session = connectionManager.session.value ?: return false
        return clockWrites.withLock {
            writeTimeDisplay(connectionManager.transportFor(session), dateFormat, if (use24Hour()) 2 else 1)
        }
    }

    private suspend fun writeTimeDisplay(transport: BandTransport, dateFormat: Int, timeFormat: Int): Boolean {
        val reply = transport.request(SettingProtocol.buildSetTimeDisplayRequest(dateFormat, timeFormat), timeoutMs = 4_000L)
        val ok = reply?.isReadableReply() == true
        if (ok) preferences.update { it.copy(dateFormatCode = dateFormat, use24HourFormat = (timeFormat == 2)) }
        return ok
    }

    internal fun acceptSwitchReport(session: BandSession, packet: MbbPacket, isReply: Boolean) {
        val report = decodeBandSwitchReport(packet) ?: return
        synchronized(switchReports) {
            if (connectionManager.session.value != session) return
            switchReports[report.group] = (switchReports[report.group] ?: 0) + 1
            preferences.update(report.apply)
        }
        Log.i(TAG, "BAND_SWITCH_STATUS group=${report.group} replied=$isReply")
    }

    suspend fun refreshHardwareSwitches(): Boolean = hardwareSwitches.withLock {
        if (!connectionManager.ensureConnected()) return@withLock false
        val session = connectionManager.session.value ?: return@withLock false
        val transport = connectionManager.transportFor(session)
        val requests = listOf(
            SettingProtocol.buildGetScreenAutoLightRequest(), SettingProtocol.buildQueryDeviceSwitchStatusRequest(),
            HealthProtocol.buildGetActivityRemindRequest(), HealthProtocol.buildGetHeartRateSwitchStatusRequest(),
            HealthProtocol.buildGetSpo2SwitchStatusRequest(), HealthProtocol.buildGetSleepSwitchStatusRequest(),
            HealthProtocol.buildQueryHrvDetectionSwitchStatusRequest(), HealthProtocol.buildGetStressSwitchStatusRequest()
        )
        var received = 0
        // Each reply is applied on arrival by acceptSwitchReport alongside unsolicited status reports.
        for (request in requests) {
            val reply = transport.request(request, timeoutMs = 2500)
            if (reply?.let(::decodeBandSwitchReport) != null) received++
        }
        Log.i(TAG, "HEALTH_SWITCHES_OK received=$received")
        received > 0
    }

    /**
     * Refreshes the connected band battery level and charge state on demand,
     * applying a short passive throttle so rapid UI re-entries do not spam BLE.
     */
    internal suspend fun refreshBattery(session: BandSession, force: Boolean = false): Boolean {
        val nowMs = SystemClock.elapsedRealtime()
        if (!force && session.generation == lastBatterySessionGeneration &&
            nowMs - lastBatteryRefreshElapsedMs in 0 until 20_000L
        ) {
            return true
        }
        return batteryRefresh.withLock {
            if (connectionManager.session.value != session) return@withLock false
            val lockedNowMs = SystemClock.elapsedRealtime()
            if (!force && session.generation == lastBatterySessionGeneration &&
                lockedNowMs - lastBatteryRefreshElapsedMs in 0 until 20_000L
            ) {
                return@withLock true
            }
            val reply = connectionManager.transportFor(session)
                .request(SettingProtocol.buildBatteryRequest(), timeoutMs = 3_000L)
                ?.takeIf { it.isReadableReply() } ?: return@withLock false
            val battery = SettingProtocol.parseBatteryReply(reply.body) ?: return@withLock false
            preferences.update { it.copy(batteryPercent = battery.percent, chargeState = battery.chargeState) }
            lastBatterySessionGeneration = session.generation
            lastBatteryRefreshElapsedMs = SystemClock.elapsedRealtime()
            true
        }
    }

    /** Refreshes the active session's battery state if a band is currently connected. */
    suspend fun refreshBattery(force: Boolean = false): Boolean {
        val session = connectionManager.session.value ?: return false
        return refreshBattery(session, force)
    }

    private suspend fun writeSetting(request: ByteArray, marker: String, transport: BandTransport = connectionManager): Boolean {
        val pkt = transport.request(request)
        val ok = pkt != null && !pkt.isEncrypted && pkt.errorCode == SettingProtocol.STATUS_SUCCESS
        Log.i(TAG, "$marker ok=$ok status=${pkt?.errorCode ?: -1}")
        return ok
    }

    private fun MbbPacket.isReadableReply(): Boolean =
        !isEncrypted && (errorCode < 0 || errorCode == SettingProtocol.STATUS_SUCCESS)

    internal suspend fun prepareSync(session: BandSession) {
        val transport = connectionManager.transportFor(session)
        val threshold = transport.request(HealthProtocol.buildDataReportThresholdRequest(), timeoutMs = 4_000L)
        Log.i(TAG, "SYNC_REPORT_THRESHOLD status=${threshold?.errorCode}")
        refreshBattery(session, force = true)
        transport.request(SettingProtocol.buildSafeDeviceInfoRequest())?.takeIf { it.isReadableReply() }
            ?.let { SettingProtocol.parseSafeDeviceInfo(it.body) }?.let { info ->
                preferences.update {
                    it.copy(
                        model = info.model.ifEmpty { info.btModel.ifEmpty { it.model } },
                        firmwareVersion = info.systemVersion.ifEmpty { info.firmwareVersion.ifEmpty { it.firmwareVersion } },
                        protocolVersion = info.protocolVersion.ifEmpty { it.protocolVersion }
                    )
                }
            }
    }

    internal suspend fun checkForegroundSteps(session: BandSession): ForegroundStepPull {
        val dao = profiles.database().bandDao()
        val now = Instant.now()
        val confirmed = dao.syncCursor(session.deviceKey, SyncDataset.MOTION.name)
        if (foregroundStepPull(confirmed, now.epochSecond, null, null) == ForegroundStepPull.RECENT) {
            return ForegroundStepPull.RECENT
        }
        val zone = ZoneId.systemDefault()
        val start = now.atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()
        val stored = dao.knownDaySteps(start, now.epochSecond)
        val live = if (stored != null) {
            val watchSteps = connectionManager.transportFor(session).request(HealthProtocol.buildDailySummaryRequest(), timeoutMs = 4_000L)
                ?.takeIf { it.isReadableReply() }
                ?.let { HealthProtocol.parseDailySummary(it.body) }?.steps?.toLong()
            if (watchSteps != null) {
                watchSteps + profiles.otherDevicesStepsForDay(start, session.deviceKey, dao.getDailySummary(start))
            } else null
        } else null
        return foregroundStepPull(confirmed, now.epochSecond, stored, live)
    }

    internal suspend fun syncDatasets(session: BandSession, datasets: Set<SyncDataset>): SyncReport {
        val database = profiles.database()
        val slot = profiles.slotFor(session.deviceKey)
        val transport = connectionManager.transportFor(session)
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val today = now.atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()
        val results = mutableMapOf<SyncDataset, SyncOutcome>()
        for (dataset in SyncDataset.entries.filter { it in datasets }) {
            if (!transport.ensureConnected()) return SyncReport(false, results)
            val outcome = try {
                if (dataset == SyncDataset.DAILY) syncDaily(database, session.deviceKey, transport, today, now.epochSecond)
                else syncIncremental(database, session, slot, transport, dataset, now.epochSecond, zone)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "SYNC_DATASET_ERROR dataset=$dataset", failure)
                SyncOutcome.FAILED
            }
            results[dataset] = outcome
            Log.i(TAG, "SYNC_DATASET dataset=$dataset outcome=$outcome")
        }
        if (transport.ensureConnected()) {
            refreshBattery(session, force = true)
        }
        val connected = transport.ensureConnected()
        val health = results.filterKeys { it in healthDatasets }.values
        if (connected && health.any { it == SyncOutcome.READ || it == SyncOutcome.EMPTY } &&
            SyncOutcome.FAILED !in health) {
            preferences.update { it.copy(lastSyncEpochSec = System.currentTimeMillis() / 1000L) }
        }
        return SyncReport(connected, results)
    }

    private suspend fun syncIncremental(
        database: AppDatabase, session: BandSession, slot: Int, transport: BandTransport, dataset: SyncDataset, now: Long, zone: ZoneId
    ): SyncOutcome {
        val dao = database.bandDao()
        var cursor = dao.syncCursor(session.deviceKey, dataset.name)?.takeIf { it <= now }
        var anyRecords = false
        var incomplete = false
        for (window in incrementalWindows(dataset, cursor, now, zone)) {
            val result = when (dataset) {
                SyncDataset.MOTION -> syncMotion(database, transport, window, zone)
                SyncDataset.INTENSITY -> syncIntensity(dao, transport, window)
                SyncDataset.SLEEP -> syncSleep(database, transport, window)
                SyncDataset.HRV -> syncHrv(dao, transport, window)
                SyncDataset.STRESS -> syncStressHistory(dao, transport, window)
                SyncDataset.BODY_ENERGY -> syncBodyEnergy(dao, transport, window)
                SyncDataset.WORKOUT -> syncWorkouts(dao, slot, transport, window)
                SyncDataset.RECOVERY -> syncRecovery(dao, slot, transport, window)
                SyncDataset.DAILY -> error("Daily totals have no history cursor")
            }
            if (result == SyncOutcome.UNSUPPORTED) return result
            if (!transport.ensureConnected()) return SyncOutcome.FAILED
            if (result == SyncOutcome.FAILED) {
                if (dataset != SyncDataset.STRESS) return result
                // Older pressure files can be unavailable. Still read newer windows and retain the gap.
                incomplete = true
                continue
            }
            // Rows are written before the cursor. Retrying a window after interruption is idempotent.
            if (!incomplete && (cursor == null || window.last > cursor)) {
                dao.putSyncCursor(BandSyncCursorEntity(session.deviceKey, dataset.name, window.last))
                cursor = window.last
            }
            anyRecords = anyRecords || result == SyncOutcome.READ
        }
        return when {
            incomplete -> SyncOutcome.FAILED
            anyRecords -> SyncOutcome.READ
            else -> SyncOutcome.EMPTY
        }
    }

    private suspend fun syncDaily(
        database: AppDatabase, deviceKey: String, transport: BandTransport, day: Long, now: Long
    ): SyncOutcome {
        val dao = database.bandDao()
        val reply = transport.request(HealthProtocol.buildDailySummaryRequest())
        if (reply.isUnsupported()) return SyncOutcome.UNSUPPORTED
        val row = reply?.takeIf { it.isReadableReply() }?.let { HealthProtocol.parseDailySummary(it.body) }
            ?: return SyncOutcome.FAILED
        val incoming = DeviceDailyTotals(row.steps, row.totalCalories, row.distanceMeters, row.activeMinutes, row.climbMeters)
        return database.withTransaction {
            val previous = dao.getDailySummary(day)
            val updated = profiles.recordDailySummary(day, deviceKey, previous, incoming, now)
            if (previous?.copy(updatedAtEpochSec = now) == updated) SyncOutcome.EMPTY
            else {
                dao.upsertDailySummary(updated)
                SyncOutcome.READ
            }
        }
    }

    private suspend fun syncMotion(database: AppDatabase, transport: BandTransport, window: LongRange, zone: ZoneId): SyncOutcome =
        syncIndexed(
            transport, HealthProtocol.buildMotionCountRequest(window.first, window.last),
            HealthProtocol::parseMotionCount, HealthProtocol::buildMotionFrameRequest
        ) { index, packet ->
            val frame = HealthProtocol.parseMotionFrame(packet.body)?.takeIf { it.index == index }
                ?: return@syncIndexed null
            val samples = frame.samples.filter { it.epochMinuteSec in window }
            val dao = database.bandDao()
            database.withTransaction {
                dao.upsertMinuteSamples(samples.map {
                    MinuteSampleEntity(it.epochMinuteSec, it.metricCode, it.value, it.frameIndex)
                })
                val resting = samples.filter {
                    it.metricCode == "RESTING_HEART_RATE" || it.metricCode == "RESTING_HEART_RATE_V2"
                }.groupBy { Instant.ofEpochSecond(it.epochMinuteSec).atZone(zone).toLocalDate() }
                resting.forEach { (date, points) ->
                    val point = points.maxBy { it.epochMinuteSec }
                    dao.setDailyRestingHr(date.atStartOfDay(zone).toEpochSecond(), point.value)
                }
            }
            samples.size
        }

    private suspend fun syncIntensity(dao: BandDao, transport: BandTransport, window: LongRange): SyncOutcome =
        syncIndexed(
            transport, HealthProtocol.buildStateFrameIndexRequest(window.first, window.last),
            HealthProtocol::parseStateFrameCount, HealthProtocol::buildStateFrameRequest
        ) { index, packet ->
            val states = HealthProtocol.parseStateFrameResult(packet.body, index) ?: return@syncIndexed null
            val matching = states.filter { it.endEpochSec >= window.first && it.startEpochSec <= window.last }
            dao.upsertIntensityStates(matching.map {
                IntensityStateEntity(it.startEpochSec, it.endEpochSec, it.motionType)
            })
            matching.size
        }

    private suspend fun syncBodyEnergy(dao: BandDao, transport: BandTransport, window: LongRange): SyncOutcome =
        syncIndexed(transport, BodyEnergyProtocol.countRequest(window), BodyEnergyProtocol::count,
            BodyEnergyProtocol::frameRequest, retryPageTimeout = true) { index, packet ->
            val readings = BodyEnergyProtocol.readings(packet.body, index) ?: return@syncIndexed null
            val rows = readings.filter { it.time in window }.map {
                MinuteSampleEntity(it.time, BODY_ENERGY_METRIC, it.score, index)
            }
            dao.upsertMinuteSamples(rows)
            Log.i(TAG, "BODY_ENERGY_PAGE index=$index samples=${rows.size}")
            rows.size
        }

    private suspend fun syncSleep(database: AppDatabase, transport: BandTransport, window: LongRange): SyncOutcome =
        syncIndexed(
            transport, HealthProtocol.buildSciSleepCountRequest(window.first, window.last),
            HealthProtocol::parseSciSleepCount, HealthProtocol::buildSciSleepFrameRequest
        ) { index, packet ->
            val frame = HealthProtocol.parseSciSleepFrame(packet.body)?.takeIf { it.index == index }
                ?: return@syncIndexed null
            if (frame.endTimeSec >= window.first && frame.startTimeSec <= window.last) {
                persistSciSleepFrame(database, frame)
                1
            } else 0
        }

    private suspend fun syncHrv(dao: BandDao, transport: BandTransport, window: LongRange): SyncOutcome =
        syncIndexed(
            transport, HealthProtocol.buildHrvCountRequest(window.first, window.last),
            HealthProtocol::parseHrvCount, HealthProtocol::buildHrvFrameRequest
        ) { index, packet ->
            val frame = HealthProtocol.parseHrvFrame(packet.body)?.takeIf { it.index == index }
                ?: return@syncIndexed null
            val rows = frame.entries.filter {
                it.endEpochSec in window && it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f
            }.map {
                HrvSampleEntity(it.startEpochSec, it.endEpochSec, it.algVersion, it.sdnn, it.rmssd, frame.index)
            }
            dao.upsertHrvSamples(rows)
            rows.size
        }

    private suspend fun syncIndexed(
        transport: BandTransport,
        countRequest: ByteArray,
        parseCount: (ByteArray) -> Int,
        pageRequest: (Int) -> ByteArray,
        retryPageTimeout: Boolean = false,
        persistPage: suspend (Int, MbbPacket) -> Int?
    ): SyncOutcome {
        val reply = transport.request(countRequest)
        if (reply.isUnsupported()) return SyncOutcome.UNSUPPORTED
        val count = reply?.takeIf { it.isReadableReply() }?.let { parseCount(it.body) }
            ?.takeIf { it in 0..0xffff } ?: return SyncOutcome.FAILED
        var records = 0
        for (index in 0 until count) {
            val payload = pageRequest(index)
            var response = transport.request(payload)
            if (response == null && retryPageTimeout && transport.ensureConnected()) response = transport.request(payload)
            val page = response?.takeIf { it.isReadableReply() } ?: return SyncOutcome.FAILED
            records += persistPage(index, page) ?: return SyncOutcome.FAILED
        }
        return if (records > 0) SyncOutcome.READ else SyncOutcome.EMPTY
    }

    private suspend fun syncStressHistory(dao: BandDao, transport: BandTransport, window: LongRange): SyncOutcome {
        suspend fun persist(readings: List<StressReading>, index: Int): Int {
            val rows = readings.filter { it.epochSec in window }
                .groupBy { it.epochSec / 60 * 60 }.map { (minute, values) ->
                    MinuteSampleEntity(minute, STRESS_METRIC_CODE, values.maxBy { it.epochSec }.score, index)
                }
            dao.upsertMinuteSamples(rows)
            return rows.size
        }
        val reply = transport.request(StressProtocol.buildIndexRequest(window.first, window.last))
        val indices = reply?.takeIf { it.isReadableReply() }?.let { StressProtocol.parseIndices(it.body) }
        var count = 0
        if (indices != null) {
            for (index in indices) {
                val packet = transport.request(StressProtocol.buildFrameRequest(index))
                val frame = packet?.takeIf { it.isReadableReply() }
                    ?.let { StressProtocol.parseFrame(it.body) }?.takeIf { it.index == index }
                    ?: return SyncOutcome.FAILED
                count += persist(frame.readings, index)
            }
            if (count > 0) return SyncOutcome.READ
        }
        val fallback = StressFileDownloader(transport) { Log.i(TAG, it) }.read(window.first, window.last)
        Log.i(TAG, "STRESS_HISTORY_FILE fallbackStatus=${reply?.errorCode} records=${fallback?.size}")
        return when {
            fallback != null -> if (persist(fallback, 0) > 0) SyncOutcome.READ else SyncOutcome.EMPTY
            indices?.isEmpty() == true -> SyncOutcome.EMPTY
            else -> SyncOutcome.FAILED
        }
    }

    private suspend fun syncWorkouts(dao: BandDao, slot: Int, transport: BandTransport, window: LongRange): SyncOutcome {
        val list = transport.request(WorkoutProtocol.buildWorkoutListRequest(window.first, window.last))
        if (list.isUnsupported()) return SyncOutcome.UNSUPPORTED
        val entries = list?.takeIf { it.isReadableReply() }
            ?.let { WorkoutProtocol.parseWorkoutListResult(it.body) }
        if (entries == null) {
            Log.w(TAG, "WORKOUT_LIST_UNREADABLE status=${list?.errorCode} bytes=${list?.body?.size}")
            return SyncOutcome.FAILED
        }
        var complete = true
        for (item in entries) {
            var reply = transport.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId))
            if (reply?.errorCode == 123001L) {
                reply = transport.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = true))
            }
            val summary = reply?.takeIf { it.isReadableReply() }
                ?.let { WorkoutProtocol.parseWorkoutSummary(item.recordId, it.body) }
                ?.takeIf { it.recordId == item.recordId && it.status != 2 }
            if (summary == null) {
                Log.w(TAG, "WORKOUT_SUMMARY_UNREADABLE status=${reply?.errorCode}")
                complete = false
                continue
            }
            val storedRecordId = namespacedWorkoutId(slot, summary.recordId)
            val details = fetchAndPersistWorkoutDetails(dao, transport, summary.recordId, storedRecordId, item.index, item.paceIndex)
            complete = complete && details.complete
            dao.upsertWorkouts(listOf(WorkoutSummaryEntity(
                storedRecordId, summary.sportType, summary.startEpochSec, summary.durationSec,
                summary.distanceMeters, summary.calories, summary.avgHr.takeIf { it > 0 } ?: details.averageHr ?: 0,
                item.paceIndex
            )))
        }
        if (!complete) return SyncOutcome.FAILED
        return if (entries.isEmpty()) SyncOutcome.EMPTY else SyncOutcome.READ
    }

    private suspend fun syncRecovery(dao: BandDao, slot: Int, transport: BandTransport, window: LongRange): SyncOutcome {
        val reply = transport.request(WorkoutProtocol.buildRecoveryHeartRateRequest(window.first, window.last))
        if (reply.isUnsupported()) return SyncOutcome.UNSUPPORTED
        val entries = reply?.takeIf { it.isReadableReply() }
            ?.let { WorkoutProtocol.parseRecoveryHeartRateResult(it.body) } ?: return SyncOutcome.FAILED
        val rows = entries.map {
            WorkoutRecoveryEntity(namespacedWorkoutId(slot, it.id), it.startEpochSec, it.endEpochSec, it.oneMinRate, it.twoMinRate)
        }
        dao.upsertWorkoutRecovery(rows)
        return if (rows.isEmpty()) SyncOutcome.EMPTY else SyncOutcome.READ
    }

    private fun MbbPacket?.isUnsupported(): Boolean =
        this != null && !isEncrypted && errorCode == SettingProtocol.STATUS_UNSUPPORTED

    suspend fun syncWorkoutDetail(recordId: Int, detailFrames: Int = 8, paceFrames: Int = 4): Boolean {
        if (recordId < 0 || !connectionManager.ensureConnected()) return false
        val session = connectionManager.session.value ?: return false
        val database = profiles.database()
        val slot = profiles.slotFor(session.deviceKey)
        if (workoutSlot(recordId) != slot) return false
        return fetchAndPersistWorkoutDetails(
            database.bandDao(),
            connectionManager.transportFor(session), wireWorkoutId(recordId), recordId, detailFrames, paceFrames, exact = false
        ).complete
    }

    private data class WorkoutDetailResult(val complete: Boolean, val averageHr: Int?)

    private suspend fun fetchAndPersistWorkoutDetails(
        dao: BandDao,
        transport: BandTransport,
        wireRecordId: Int,
        storedRecordId: Int,
        detailFrames: Int,
        paceFrames: Int,
        exact: Boolean = true
    ): WorkoutDetailResult = workoutDetailSync.withLock {
        var pointCount = 0
        var heartRateSum = 0L
        var heartRateCount = 0
        var complete = true
        for (idx in 0 until detailFrames) {
            val pkt = transport.request(WorkoutProtocol.buildWorkoutDetailRequest(wireRecordId, idx))
            val frame = pkt?.takeIf { it.isReadableReply() }?.let { WorkoutProtocol.parseWorkoutDetail(it.body) }
                ?.takeIf { it.recordId == wireRecordId && it.index == idx }
            if (frame == null) {
                complete = !exact && pointCount > 0 && pkt != null
                if (!complete) Log.w(TAG, "WORKOUT_DETAIL_PAGE_UNREADABLE index=$idx status=${pkt?.errorCode}")
                break
            }
            if (!exact && frame.points.isEmpty()) break

            val pointEntities = frame.points.map { point ->
                val posture = point.runningPostureRaw?.let(WorkoutProtocol::parseRunningPosture)
                val postureV2 = point.runningPostureV2Raw?.let(WorkoutProtocol::parseRunningPostureV2)
                    ?.takeIf { it.valid }
                WorkoutDetailPointEntity(
                    recordId = storedRecordId,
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
            pointCount += pointEntities.size
            for (point in pointEntities) {
                val hr = point.heartRate ?: continue
                if (hr in 30..240) {
                    heartRateSum += hr
                    heartRateCount++
                }
            }
        }

        var paceCount = 0
        for (idx in 0 until paceFrames) {
            val pkt = transport.request(WorkoutProtocol.buildWorkoutPaceRequest(wireRecordId, idx))
            val pace = pkt?.takeIf { it.isReadableReply() }
                ?.let { WorkoutProtocol.parseWorkoutPaceResult(wireRecordId, it.body, idx) }
            if (pace == null) {
                if (exact || pkt == null) {
                    complete = false
                    Log.w(TAG, "WORKOUT_PACE_PAGE_UNREADABLE index=$idx status=${pkt?.errorCode}")
                }
                break
            }
            if (!exact && pace.isEmpty()) break
            val paceEntities = pace.map { entry ->
                WorkoutPaceEntity(
                    storedRecordId, entry.pointIndex, entry.distance, entry.unit,
                    entry.pace.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                )
            }
            if (paceEntities.isNotEmpty()) dao.upsertWorkoutPaces(paceEntities)
            paceCount += paceEntities.size
        }

        if (pointCount > 0 || paceCount > 0) {
            Log.i(TAG, "WORKOUT_DETAIL_OK recordId=$storedRecordId points=$pointCount paces=$paceCount")
        }
        val averageHr = if (heartRateCount > 0) (heartRateSum.toDouble() / heartRateCount).roundToInt() else null
        WorkoutDetailResult(complete && transport.ensureConnected(), averageHr)
    }

    private suspend fun persistSciSleepFrame(database: AppDatabase, frame: SciSleepFrameParsed) = sleepFrameWrites.withLock {
        database.withTransaction { upsertSciSleepFrame(database.bandDao(), frame) }
    }

    private suspend fun upsertSciSleepFrame(dao: BandDao, frame: SciSleepFrameParsed) {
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

}
