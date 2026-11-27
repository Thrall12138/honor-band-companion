package dev.honorband.companion.data

import android.util.Log
import dev.honorband.companion.ble.BandConnectionManager
import dev.honorband.companion.ble.ConnectionState
import dev.honorband.companion.ble.MbbPacket
import dev.honorband.companion.ble.protocol.CommonUploadEngine
import dev.honorband.companion.ble.protocol.DailyMotionParsed
import dev.honorband.companion.ble.protocol.DeviceSwitchStatusParsed
import dev.honorband.companion.ble.protocol.HealthProtocol
import dev.honorband.companion.ble.protocol.MagicDeployResult
import dev.honorband.companion.ble.protocol.MagicWatchFaceDeployer
import dev.honorband.companion.ble.protocol.MagicWfInfoParsed
import dev.honorband.companion.ble.protocol.SciSleepFrameParsed
import dev.honorband.companion.ble.protocol.SettingProtocol
import dev.honorband.companion.ble.protocol.UploadProgress
import dev.honorband.companion.ble.protocol.WatchFaceItemParsed
import dev.honorband.companion.ble.protocol.WatchFaceProtocol
import dev.honorband.companion.ble.protocol.WorkoutProtocol
import dev.honorband.companion.watchface.MagicWfProjectSpec
import dev.honorband.companion.watchface.WatchFaceProjectConfigCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar

data class SyncReport(
    val ok: Boolean,
    val summaryMarker: String
)

class BandRepository(
    private val dao: BandDao,
    private val watchFaceDao: WatchFaceDao,
    private val connectionManager: BandConnectionManager,
    private val uploadEngine: CommonUploadEngine,
    private val watchFaceDeployer: MagicWatchFaceDeployer,
    val preferences: DevicePreferencesStore
) {
    companion object {
        private const val TAG = "BandCompanion"
    }

    val connectionState: StateFlow<ConnectionState> = connectionManager.connectionState
    val metadataState: StateFlow<DeviceMetadataUiState> = preferences.state
    val uploadProgress: StateFlow<UploadProgress> = uploadEngine.progress

    private val watchFaceProjectWrites = Mutex()

    fun observeLatestDailySummary(): Flow<DailySummaryEntity?> = dao.observeLatestDailySummary()
    fun observeLatestSleepSession(): Flow<SleepSessionEntity?> = dao.observeLatestSleepSession()
    fun observeRecentHrvSamples(): Flow<List<HrvSampleEntity>> = dao.observeRecentHrvSamples()
    fun observeWatchFaceProjects(): Flow<List<WatchFaceProjectEntity>> = watchFaceDao.observeAllProjects()
    fun observeWorkouts(): Flow<List<WorkoutSummaryEntity>> = dao.observeWorkouts()
    fun observeSleepSegments(daySec: Long): Flow<List<SleepSegmentEntity>> = dao.observeSleepSegments(daySec)

    fun observeTodayMinuteSamples(): Flow<List<MinuteSampleEntity>> {
        val (startSec, endSec) = todayAndYesterdayWindowSec()
        return dao.observeMinuteSamples(startSec, endSec)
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

    suspend fun findBand(ring: Boolean): Boolean {
        val pkt = connectionManager.request(SettingProtocol.buildFindBandRequest(ring)) ?: return false
        val ok = pkt.errorCode < 0 || pkt.errorCode == SettingProtocol.STATUS_SUCCESS
        Log.i(TAG, "FIND_BAND ok=$ok status=${pkt.errorCode}")
        return ok
    }

    suspend fun syncTimeNow(): Boolean {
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

    suspend fun listInstalledWatchFaces(): List<WatchFaceItemParsed> {
        val pkt = connectionManager.request(WatchFaceProtocol.buildWatchFaceListRequest())
            ?.takeIf { it.isReadableReply() } ?: return emptyList()
        val list = WatchFaceProtocol.parseWatchFaceList(pkt.body)
        preferences.update { it.copy(installedWatchFaceCount = list.size) }
        Log.i(TAG, "WATCHFACE_LIST_OK count=${list.size}")
        return list
    }

    suspend fun applyWatchFace(id: String, version: String): Boolean =
        writeSetting(WatchFaceProtocol.buildApplyWatchFaceRequest(id, version, 1), "WATCHFACE_APPLY")

    suspend fun deleteWatchFace(id: String, version: String): Boolean =
        writeSetting(WatchFaceProtocol.buildApplyWatchFaceRequest(id, version, operate = 2), "WATCHFACE_DELETE")

    suspend fun queryMagicWfSlots(): MagicWfInfoParsed? = watchFaceDeployer.querySlots()?.also {
        Log.i(TAG, "MAGIC_WF_SLOTS_OK count=${it.entries.size} maxBg=${it.maxBg}")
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

    suspend fun setScreenAutoLight(enabled: Boolean): Boolean =
        writeSetting(SettingProtocol.buildSetScreenAutoLightRequest(enabled), "SCREEN_AUTO_LIGHT")

    suspend fun setTimeDisplayFormat(dateFormat: Int = 1, timeFormat: Int = 2): Boolean =
        writeSetting(SettingProtocol.buildSetTimeDisplayRequest(dateFormat, timeFormat), "TIME_DISPLAY_FORMAT")

    suspend fun queryDeviceSwitchStatus(): DeviceSwitchStatusParsed? {
        val pkt = connectionManager.request(SettingProtocol.buildQueryDeviceSwitchStatusRequest())
            ?.takeIf { it.isReadableReply() } ?: return null
        return SettingProtocol.parseDeviceSwitchStatus(pkt.body)
    }

    private suspend fun writeSetting(request: ByteArray, marker: String): Boolean {
        val pkt = connectionManager.request(request)
        val ok = pkt != null && !pkt.isEncrypted && pkt.errorCode == SettingProtocol.STATUS_SUCCESS
        Log.i(TAG, "$marker ok=$ok status=${pkt?.errorCode ?: -1}")
        return ok
    }

    private fun MbbPacket.isReadableReply(): Boolean =
        !isEncrypted && (errorCode < 0 || errorCode == SettingProtocol.STATUS_SUCCESS)

    suspend fun syncAll(): SyncReport {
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
        connectionManager.request(WatchFaceProtocol.buildWatchFaceParamsRequest())?.let { pkt ->
            val wfParams = WatchFaceProtocol.parseWatchFaceParams(pkt.body)
            if (wfParams != null) {
                preferences.update {
                    it.copy(
                        watchFaceWidth = wfParams.widthPx,
                        watchFaceHeight = wfParams.heightPx,
                        watchFaceShape = wfParams.productShape,
                        watchFaceAlbumSlots = wfParams.albumSlots
                    )
                }
                Log.i(
                    TAG,
                    "WATCHFACE_PARAMS_OK dims=${wfParams.widthPx}x${wfParams.heightPx} shape=${wfParams.productShape}"
                )
            }
        }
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
                        if (!sample.sdnn.isFinite() || !sample.rmssd.isFinite()) continue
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

        // 9. Recent 30d workout list (17 07 / 17 08)
        val thirtyDaysStart = (System.currentTimeMillis() / 1000L) - 30L * 86400L
        val nowSec = System.currentTimeMillis() / 1000L
        connectionManager.request(WorkoutProtocol.buildWorkoutListRequest(thirtyDaysStart, nowSec))?.let { listPkt ->
            val list = WorkoutProtocol.parseWorkoutList(listPkt.body)
            val workouts = ArrayList<WorkoutSummaryEntity>()
            for (item in list.takeLast(5)) {
                var summaryPkt = connectionManager.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = false))
                if (summaryPkt != null && summaryPkt.errorCode == 123001L) {
                    summaryPkt = connectionManager.request(WorkoutProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = true))
                }
                val parsed = summaryPkt?.let { WorkoutProtocol.parseWorkoutSummary(item.recordId, it.body) }
                if (parsed != null) {
                    workouts.add(
                        WorkoutSummaryEntity(
                            recordId = parsed.recordId,
                            sportType = parsed.sportType,
                            startEpochSec = parsed.startEpochSec,
                            durationSec = parsed.durationSec,
                            distanceMeters = parsed.distanceMeters,
                            calories = parsed.calories,
                            avgHr = parsed.avgHr,
                            paceIndex = item.paceIndex
                        )
                    )
                }
            }
            if (workouts.isNotEmpty()) {
                dao.upsertWorkouts(workouts)
            }
            Log.i(TAG, "WORKOUT_LIST_OK items=${list.size} summaries=${workouts.size}")
        }

        preferences.update { it.copy(lastSyncEpochSec = System.currentTimeMillis() / 1000L) }
        Log.i(TAG, "ROOM_PERSIST_OK")
        Log.i(TAG, "SYNC_COMPLETE")
        return SyncReport(true, "SYNC_COMPLETE")
    }

    private suspend fun persistSciSleepFrame(frame: SciSleepFrameParsed) {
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
        dao.upsertSleepSession(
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
                napMinutes = napSec / 60
            )
        )
        if (segEntities.isNotEmpty()) {
            dao.upsertSleepSegments(segEntities)
        }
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
        val end = cal.timeInMillis / 1000L
        cal.add(Calendar.DATE, -1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis / 1000L
        return start to end
    }
}
