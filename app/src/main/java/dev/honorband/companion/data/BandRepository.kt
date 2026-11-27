package dev.honorband.companion.data

import android.util.Log
import dev.honorband.companion.ble.BandConnectionManager
import dev.honorband.companion.ble.BandProtocol
import dev.honorband.companion.ble.ConnectionState
import dev.honorband.companion.ble.SciSleepFrameParsed
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar

data class SyncReport(
    val ok: Boolean,
    val summaryMarker: String
)

class BandRepository(
    private val dao: BandDao,
    private val connectionManager: BandConnectionManager,
    val preferences: DevicePreferencesStore
) {
    companion object {
        private const val TAG = "BandCompanion"
    }

    val connectionState: StateFlow<ConnectionState> = connectionManager.connectionState
    val metadataState: StateFlow<DeviceMetadataUiState> = preferences.state

    fun observeLatestDailySummary(): Flow<DailySummaryEntity?> = dao.observeLatestDailySummary()
    fun observeLatestSleepSession(): Flow<SleepSessionEntity?> = dao.observeLatestSleepSession()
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
        val pkt = connectionManager.request(BandProtocol.buildFindBandRequest(ring)) ?: return false
        val ok = pkt.errorCode < 0 || pkt.errorCode == BandProtocol.STATUS_SUCCESS
        Log.i(TAG, "FIND_BAND ok=$ok status=${pkt.errorCode}")
        return ok
    }

    suspend fun syncTimeNow(): Boolean {
        val nowSec = System.currentTimeMillis() / 1000L
        val getClockPkt = connectionManager.request(BandProtocol.buildGetTimeClockRequest())
        val parsedClock = getClockPkt?.let { BandProtocol.parseGetTimeClock(it.body) }
        val tzPair = if (parsedClock != null) {
            parsedClock.tzByte0 to parsedClock.tzByte1
        } else {
            BandProtocol.encodeTimezoneBytes(nowSec * 1000L)
        }
        val setPkt = connectionManager.request(BandProtocol.buildSetTimeClockRequest(nowSec, tzPair))
        val ok = setPkt != null && (setPkt.errorCode == BandProtocol.STATUS_SUCCESS || setPkt.errorCode < 0)
        Log.i(TAG, "TIME_SYNC_OK ok=$ok status=${setPkt?.errorCode ?: -1}")
        return ok
    }

    suspend fun syncAll(): SyncReport {
        if (!connectionManager.ensureConnected()) {
            return SyncReport(false, "BLE_NOT_READY")
        }

        // 1. Battery (01 08)
        connectionManager.request(BandProtocol.buildBatteryRequest())?.let { pkt ->
            val battery = BandProtocol.parseBatteryReply(pkt.body)
            if (battery != null) {
                preferences.update {
                    it.copy(batteryPercent = battery.percent, chargeState = battery.chargeState)
                }
                Log.i(TAG, "BATTERY_READ_OK")
            }
        }

        // 2. Safe device info (01 07)
        connectionManager.request(BandProtocol.buildSafeDeviceInfoRequest())?.let { pkt ->
            val info = BandProtocol.parseSafeDeviceInfo(pkt.body)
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
        connectionManager.request(BandProtocol.buildWatchFaceParamsRequest())?.let { pkt ->
            val wfParams = BandProtocol.parseWatchFaceParams(pkt.body)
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
        connectionManager.request(BandProtocol.buildWatchFaceListRequest())?.let { pkt ->
            val list = BandProtocol.parseWatchFaceList(pkt.body)
            preferences.update { it.copy(installedWatchFaceCount = list.size) }
            Log.i(TAG, "WATCHFACE_LIST_OK count=${list.size}")
        }

        // 5. Daily motion summary (07 03)
        var restingHr: Int? = null
        var cachedDaily: dev.honorband.companion.ble.DailyMotionParsed? = null
        val (windowStart, windowEnd) = todayAndYesterdayWindowSec()
        val todayStartSec = startOfTodayEpochSec()

        connectionManager.request(BandProtocol.buildDailySummaryRequest())?.let { pkt ->
            if (!pkt.isEncrypted) {
                val daily = BandProtocol.parseDailySummary(pkt.body)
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
        connectionManager.request(BandProtocol.buildMotionCountRequest(windowStart, windowEnd))?.let { countPkt ->
            val totalFrames = BandProtocol.parseMotionCount(countPkt.body)
            if (totalFrames >= 0) {
                val batch = ArrayList<MinuteSampleEntity>()
                for (idx in 0 until totalFrames) {
                    val framePkt = connectionManager.request(BandProtocol.buildMotionFrameRequest(idx)) ?: break
                    val parsed = BandProtocol.parseMotionFrame(framePkt.body) ?: continue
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
        connectionManager.request(BandProtocol.buildSciSleepCountRequest(windowStart, windowEnd))?.let { countPkt ->
            val totalSci = BandProtocol.parseSciSleepCount(countPkt.body)
            if (totalSci >= 0) {
                for (idx in 0 until totalSci) {
                    val framePkt = connectionManager.request(BandProtocol.buildSciSleepFrameRequest(idx)) ?: break
                    val parsed = BandProtocol.parseSciSleepFrame(framePkt.body) ?: continue
                    sleepFramesFetched++
                    persistSciSleepFrame(parsed)
                }
                Log.i(TAG, "SLEEP_SYNC_OK frames=$sleepFramesFetched/$totalSci")
            }
        }

        // 8. Recent 30d workout list (17 07 / 17 08)
        val thirtyDaysStart = (System.currentTimeMillis() / 1000L) - 30L * 86400L
        val nowSec = System.currentTimeMillis() / 1000L
        connectionManager.request(BandProtocol.buildWorkoutListRequest(thirtyDaysStart, nowSec))?.let { listPkt ->
            val list = BandProtocol.parseWorkoutList(listPkt.body)
            val workouts = ArrayList<WorkoutSummaryEntity>()
            for (item in list.takeLast(5)) {
                var summaryPkt = connectionManager.request(BandProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = false))
                if (summaryPkt != null && summaryPkt.errorCode == 123001L) {
                    summaryPkt = connectionManager.request(BandProtocol.buildWorkoutSummaryRequest(item.recordId, useContainer81 = true))
                }
                val parsed = summaryPkt?.let { BandProtocol.parseWorkoutSummary(item.recordId, it.body) }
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
