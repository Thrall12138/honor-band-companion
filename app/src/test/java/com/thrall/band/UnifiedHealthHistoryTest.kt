package com.thrall.band

import com.thrall.band.data.BandDao
import com.thrall.band.data.BandSyncCursorEntity
import com.thrall.band.data.DailySummaryEntity
import com.thrall.band.data.DeviceDailyTotals
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutRecoveryEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.data.combineDailySummary
import com.thrall.band.data.mergeLegacyBandData
import com.thrall.band.data.namespacedWorkoutId
import com.thrall.band.data.otherDevicesStepsForDay
import com.thrall.band.data.toDeviceTotals
import com.thrall.band.data.wireWorkoutId
import com.thrall.band.data.workoutSlot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class UnifiedHealthHistoryTest {
    private val bandA = "AA:00:00:00:00:01"
    private val bandB = "AA:00:00:00:00:02"

    @Test
    fun workoutIdsNamespacePerSlotWhilePreservingSlotZeroWireIds() {
        val ownerWorkout = namespacedWorkoutId(0, 42)
        assertEquals(42, ownerWorkout)
        assertEquals(0, workoutSlot(ownerWorkout))
        assertEquals(42, wireWorkoutId(ownerWorkout))

        val secondBandWorkout = namespacedWorkoutId(1, 42)
        assertTrue(secondBandWorkout > 65535)
        assertEquals(1, workoutSlot(secondBandWorkout))
        assertEquals(42, wireWorkoutId(secondBandWorkout))

        val maxBandWorkout = namespacedWorkoutId(32767, 65535)
        assertTrue(maxBandWorkout > 0)
        assertEquals(32767, workoutSlot(maxBandWorkout))
        assertEquals(65535, wireWorkoutId(maxBandWorkout))
    }

    @Test
    fun dailySummaryCombinesAcrossBandsWithoutDoubleCountingSameBand() {
        val day = 1_764_950_400L
        val (ledger1, summary1) = combineDailySummary(
            dayEpochSec = day,
            previous = null,
            existingByDevice = emptyMap(),
            seedOwner = bandA,
            deviceKey = bandA,
            incoming = DeviceDailyTotals(1000, 40, 700, 10, 0),
            restingHr = 56,
            updatedAtEpochSec = 100L
        )
        assertEquals(1000, summary1.totalSteps)

        val (ledger2, summary2) = combineDailySummary(
            dayEpochSec = day,
            previous = summary1,
            existingByDevice = ledger1,
            seedOwner = bandA,
            deviceKey = bandA,
            incoming = DeviceDailyTotals(1800, 75, 1300, 18, 5),
            restingHr = null,
            updatedAtEpochSec = 200L
        )
        assertEquals(1800, summary2.totalSteps)
        assertEquals(56, summary2.restingHr)

        val seeded = DailySummaryEntity(day, 3200, 120, 2200, 28, 10, 58, 300L)
        assertEquals(3200L, otherDevicesStepsForDay(emptyMap(), seeded, bandA, bandB))
        assertEquals(0L, otherDevicesStepsForDay(emptyMap(), seeded, bandA, bandA))

        val (ledger3, summary3) = combineDailySummary(
            dayEpochSec = day,
            previous = seeded,
            existingByDevice = emptyMap(),
            seedOwner = bandA,
            deviceKey = bandB,
            incoming = DeviceDailyTotals(200, 12, 150, 3, 0),
            updatedAtEpochSec = 400L
        )
        assertEquals(3400, summary3.totalSteps)
        assertEquals(58, summary3.restingHr)
        assertEquals(3200L, otherDevicesStepsForDay(ledger3, summary3, bandA, bandB))

        val (ledger4, summary4) = combineDailySummary(
            dayEpochSec = day,
            previous = summary3,
            existingByDevice = ledger3,
            seedOwner = bandA,
            deviceKey = bandB,
            incoming = DeviceDailyTotals(750, 35, 520, 8, 2),
            updatedAtEpochSec = 500L
        )
        assertEquals(3950, summary4.totalSteps)

        val (_, summary5) = combineDailySummary(
            dayEpochSec = day,
            previous = summary4,
            existingByDevice = ledger4,
            seedOwner = bandA,
            deviceKey = bandA,
            incoming = DeviceDailyTotals(3500, 135, 2400, 30, 10),
            updatedAtEpochSec = 600L
        )
        assertEquals(4250, summary5.totalSteps)
        assertEquals(170, summary5.totalCalories)
        assertEquals(2920, summary5.totalDistanceMeters)
        assertEquals(38, summary5.activeMinutes)
        assertEquals(12, summary5.climbHeightMeters)
        assertEquals(0L, otherDevicesStepsForDay(ledger2, summary2, bandA, bandA))
    }

    @Test
    fun legacyProfileMergePreservesOldBandDataAndMergesNewBandRecords() = runTest {
        val main = InMemoryHealthStore()
        main.cursors[bandA to "MOTION"] = 1_000L
        main.daily[100L] = DailySummaryEntity(100L, 4000, 150, 2800, 30, 5, 55, 110L)
        main.daily[200L] = DailySummaryEntity(200L, 3200, 120, 2200, 25, 3, 57, 210L)
        main.minutes[60L to "STEPS"] = MinuteSampleEntity(60L, "STEPS", 45, 0)
        main.sleep[200L] = SleepSessionEntity(200L, 120L, 190L, 86, 88, 84, 90, 220, 80, 10, 0)
        main.sleepSegments[200L to 120L] = SleepSegmentEntity(200L, 120L, 600, 3)
        main.hrv[150L] = HrvSampleEntity(150L, 210L, 2, 42.0f, 30.0f, 0)
        main.intensity[60L] = IntensityStateEntity(60L, 120L, 2)
        main.workouts[1] = WorkoutSummaryEntity(1, 1, 100L, 600, 1200, 90, 140, 1)
        main.paces[1 to 0] = WorkoutPaceEntity(1, 0, 1000, 0, 300)
        main.detailPoints[1 to 105L] = WorkoutDetailPointEntity(1, 105L, 138, 300, 160, 12, 5, null, null, null, 0)
        main.recovery[1 to 700L] = WorkoutRecoveryEntity(1, 700L, 820L, 120, 98)

        val legacy = InMemoryHealthStore()
        legacy.cursors[bandB.lowercase() to "MOTION"] = 2_000L
        legacy.cursors[bandA to "MOTION"] = 900L
        legacy.daily[200L] = DailySummaryEntity(200L, 750, 35, 520, 8, 2, null, 250L)
        legacy.daily[300L] = DailySummaryEntity(300L, 1500, 60, 1000, 15, 1, 56, 310L)
        legacy.minutes[60L to "STEPS"] = MinuteSampleEntity(60L, "STEPS", 99, 0)
        legacy.minutes[240L to "STEPS"] = MinuteSampleEntity(240L, "STEPS", 80, 1)
        legacy.sleep[200L] = SleepSessionEntity(200L, 150L, 180L, 70, 75, 70, 20, 40, 10, 5, 25)
        legacy.sleep[300L] = SleepSessionEntity(300L, 250L, 290L, 82, 85, 80, 75, 210, 65, 12, 0)
        legacy.sleepSegments[200L to 120L] = SleepSegmentEntity(200L, 120L, 120, 0)
        legacy.sleepSegments[300L to 250L] = SleepSegmentEntity(300L, 250L, 600, 2)
        legacy.hrv[150L] = HrvSampleEntity(150L, 210L, 2, 10.0f, 10.0f, 0)
        legacy.hrv[300L] = HrvSampleEntity(300L, 360L, 2, 44.0f, 32.0f, 1)
        legacy.intensity[60L] = IntensityStateEntity(60L, 120L, 9)
        legacy.intensity[240L] = IntensityStateEntity(240L, 300L, 3)
        legacy.workouts[1] = WorkoutSummaryEntity(1, 2, 300L, 900, 3000, 110, 132, 1)
        legacy.paces[1 to 0] = WorkoutPaceEntity(1, 0, 1000, 0, 240)
        legacy.detailPoints[1 to 305L] = WorkoutDetailPointEntity(1, 305L, 132, 420, null, 20, 4, null, null, null, 0)
        legacy.recovery[1 to 1200L] = WorkoutRecoveryEntity(1, 1200L, 1320L, 116, 94)

        val mainDao = main.asDao()
        val legacyDao = legacy.asDao()
        val ledger = mutableMapOf<Long, Map<String, DeviceDailyTotals>>()

        mergeLegacyBandData(mainDao, legacyDao, bandB, legacySlot = 1) { row ->
            val previous = mainDao.getDailySummary(row.dayEpochSec)
            val (updatedMap, combined) = combineDailySummary(
                dayEpochSec = row.dayEpochSec,
                previous = previous,
                existingByDevice = ledger[row.dayEpochSec].orEmpty(),
                seedOwner = bandA,
                deviceKey = bandB,
                incoming = row.toDeviceTotals(),
                restingHr = row.restingHr ?: previous?.restingHr,
                updatedAtEpochSec = maxOf(row.updatedAtEpochSec, previous?.updatedAtEpochSec ?: 0L)
            )
            ledger[row.dayEpochSec] = updatedMap
            combined
        }

        // Sync cursors: Band B added, Band A kept higher cursor
        assertEquals(1_000L, main.cursors[bandA to "MOTION"])
        assertEquals(2_000L, main.cursors[bandB to "MOTION"])

        // Daily summaries: day 100 untouched, day 200 combined, day 300 added
        assertEquals(4000, main.daily[100L]?.totalSteps)
        assertEquals(3950, main.daily[200L]?.totalSteps)
        assertEquals(57, main.daily[200L]?.restingHr)
        assertEquals(1500, main.daily[300L]?.totalSteps)

        // Minute, HRV, Intensity: existing kept, new appended
        assertEquals(45, main.minutes[60L to "STEPS"]?.valueInt)
        assertEquals(80, main.minutes[240L to "STEPS"]?.valueInt)
        assertEquals(42.0f, main.hrv[150L]?.sdnn)
        assertEquals(44.0f, main.hrv[300L]?.sdnn)
        assertEquals(2, main.intensity[60L]?.motionType)
        assertEquals(3, main.intensity[240L]?.motionType)

        // Sleep: keeps larger primary sleep on day 200 while taking max napMinutes, inserts day 300
        assertEquals(90, main.sleep[200L]?.deepMinutes)
        assertEquals(25, main.sleep[200L]?.napMinutes)
        assertEquals(75, main.sleep[300L]?.deepMinutes)
        assertEquals(3, main.sleepSegments[200L to 120L]?.stageCode)
        assertEquals(2, main.sleepSegments[300L to 250L]?.stageCode)

        // Workouts: Band A recordId=1 preserved, Band B recordId=1 remapped to slot 1
        val remappedId = namespacedWorkoutId(1, 1)
        assertEquals(1200, main.workouts[1]?.distanceMeters)
        assertEquals(3000, main.workouts[remappedId]?.distanceMeters)
        assertEquals(300, main.paces[1 to 0]?.paceSeconds)
        assertEquals(240, main.paces[remappedId to 0]?.paceSeconds)
        assertEquals(138, main.detailPoints[1 to 105L]?.heartRate)
        assertEquals(132, main.detailPoints[remappedId to 305L]?.heartRate)
        assertEquals(120, main.recovery[1 to 700L]?.oneMinute)
        assertEquals(116, main.recovery[remappedId to 1200L]?.oneMinute)
    }

    private class InMemoryHealthStore {
        val cursors = linkedMapOf<Pair<String, String>, Long>()
        val daily = linkedMapOf<Long, DailySummaryEntity>()
        val minutes = linkedMapOf<Pair<Long, String>, MinuteSampleEntity>()
        val sleep = linkedMapOf<Long, SleepSessionEntity>()
        val sleepSegments = linkedMapOf<Pair<Long, Long>, SleepSegmentEntity>()
        val hrv = linkedMapOf<Long, HrvSampleEntity>()
        val intensity = linkedMapOf<Long, IntensityStateEntity>()
        val workouts = linkedMapOf<Int, WorkoutSummaryEntity>()
        val paces = linkedMapOf<Pair<Int, Int>, WorkoutPaceEntity>()
        val detailPoints = linkedMapOf<Pair<Int, Long>, WorkoutDetailPointEntity>()
        val recovery = linkedMapOf<Pair<Int, Long>, WorkoutRecoveryEntity>()

        fun asDao(): BandDao = Proxy.newProxyInstance(BandDao::class.java.classLoader, arrayOf(BandDao::class.java)) { _, method, args ->
            when (method.name) {
                "syncCursor" -> cursors.entries.firstOrNull {
                    it.key.first.equals(args[0] as String, ignoreCase = true) && it.key.second == args[1]
                }?.value
                "putSyncCursor" -> {
                    val entity = args[0] as BandSyncCursorEntity
                    cursors[entity.deviceKey to entity.dataset] = entity.confirmedThrough
                    Unit
                }
                "getAllSyncCursors" -> cursors.map { BandSyncCursorEntity(it.key.first, it.key.second, it.value) }
                "getDailySummary" -> daily[args[0] as Long]
                "upsertDailySummary" -> {
                    val entity = args[0] as DailySummaryEntity
                    daily[entity.dayEpochSec] = entity
                    Unit
                }
                "getAllDailySummaries" -> daily.values.sortedByDescending { it.dayEpochSec }
                "getMinuteSamplesFirstPage" -> minutes.values.sortedWith(compareBy<MinuteSampleEntity> { it.epochMinuteSec }.thenBy { it.metricCode }).take(args[0] as Int)
                "getMinuteSamplesAfter" -> {
                    val sec = args[0] as Long
                    val metric = args[1] as String
                    minutes.values.sortedWith(compareBy<MinuteSampleEntity> { it.epochMinuteSec }.thenBy { it.metricCode })
                        .filter { it.epochMinuteSec > sec || (it.epochMinuteSec == sec && it.metricCode > metric) }
                        .take(args[2] as Int)
                }
                "restoreMinuteSamples" -> @Suppress("UNCHECKED_CAST") (args[0] as List<MinuteSampleEntity>).map {
                    if ((it.epochMinuteSec to it.metricCode) in minutes) -1L else {
                        minutes[it.epochMinuteSec to it.metricCode] = it
                        1L
                    }
                }
                "getSleepSegmentsFirstPage" -> sleepSegments.values.sortedWith(compareBy<SleepSegmentEntity> { it.sessionDaySec }.thenBy { it.startEpochSec }).take(args[0] as Int)
                "getSleepSegmentsAfter" -> {
                    val day = args[0] as Long
                    val start = args[1] as Long
                    sleepSegments.values.sortedWith(compareBy<SleepSegmentEntity> { it.sessionDaySec }.thenBy { it.startEpochSec })
                        .filter { it.sessionDaySec > day || (it.sessionDaySec == day && it.startEpochSec > start) }
                        .take(args[2] as Int)
                }
                "restoreSleepSegments" -> @Suppress("UNCHECKED_CAST") (args[0] as List<SleepSegmentEntity>).map {
                    if ((it.sessionDaySec to it.startEpochSec) in sleepSegments) -1L else {
                        sleepSegments[it.sessionDaySec to it.startEpochSec] = it
                        1L
                    }
                }
                "getAllSleepSessions" -> sleep.values.sortedByDescending { it.sessionDaySec }
                "getSleepSessionByDay" -> sleep[args[0] as Long]
                "upsertSleepSession" -> {
                    val entity = args[0] as SleepSessionEntity
                    sleep[entity.sessionDaySec] = entity
                    Unit
                }
                "getAllHrvSamples" -> hrv.values.sortedByDescending { it.startEpochSec }
                "restoreHrvSamples" -> @Suppress("UNCHECKED_CAST") (args[0] as List<HrvSampleEntity>).map {
                    if (it.startEpochSec in hrv) -1L else {
                        hrv[it.startEpochSec] = it
                        1L
                    }
                }
                "getIntensityStatesFirstPage" -> intensity.values.sortedBy { it.startEpochSec }.take(args[0] as Int)
                "getIntensityStatesAfter" -> intensity.values.sortedBy { it.startEpochSec }.filter { it.startEpochSec > (args[0] as Long) }.take(args[1] as Int)
                "restoreIntensityStates" -> @Suppress("UNCHECKED_CAST") (args[0] as List<IntensityStateEntity>).map {
                    if (it.startEpochSec in intensity) -1L else {
                        intensity[it.startEpochSec] = it
                        1L
                    }
                }
                "getAllWorkouts" -> workouts.values.sortedByDescending { it.startEpochSec }
                "restoreWorkouts" -> @Suppress("UNCHECKED_CAST") (args[0] as List<WorkoutSummaryEntity>).map {
                    if (it.recordId in workouts) -1L else {
                        workouts[it.recordId] = it
                        1L
                    }
                }
                "getWorkoutPacesFirstPage" -> paces.values.sortedWith(compareBy<WorkoutPaceEntity> { it.recordId }.thenBy { it.pointIndex }).take(args[0] as Int)
                "getWorkoutPacesAfter" -> {
                    val id = args[0] as Int
                    val idx = args[1] as Int
                    paces.values.sortedWith(compareBy<WorkoutPaceEntity> { it.recordId }.thenBy { it.pointIndex })
                        .filter { it.recordId > id || (it.recordId == id && it.pointIndex > idx) }
                        .take(args[2] as Int)
                }
                "restoreWorkoutPaces" -> @Suppress("UNCHECKED_CAST") (args[0] as List<WorkoutPaceEntity>).map {
                    if ((it.recordId to it.pointIndex) in paces) -1L else {
                        paces[it.recordId to it.pointIndex] = it
                        1L
                    }
                }
                "getWorkoutDetailPointsFirstPage" -> detailPoints.values.sortedWith(compareBy<WorkoutDetailPointEntity> { it.recordId }.thenBy { it.epochSec }).take(args[0] as Int)
                "getWorkoutDetailPointsAfter" -> {
                    val id = args[0] as Int
                    val sec = args[1] as Long
                    detailPoints.values.sortedWith(compareBy<WorkoutDetailPointEntity> { it.recordId }.thenBy { it.epochSec })
                        .filter { it.recordId > id || (it.recordId == id && it.epochSec > sec) }
                        .take(args[2] as Int)
                }
                "restoreWorkoutDetailPoints" -> @Suppress("UNCHECKED_CAST") (args[0] as List<WorkoutDetailPointEntity>).map {
                    if ((it.recordId to it.epochSec) in detailPoints) -1L else {
                        detailPoints[it.recordId to it.epochSec] = it
                        1L
                    }
                }
                "getWorkoutRecoveryFirstPage" -> recovery.values.sortedWith(compareBy<WorkoutRecoveryEntity> { it.recordId }.thenBy { it.startEpochSec }).take(args[0] as Int)
                "getWorkoutRecoveryAfter" -> {
                    val id = args[0] as Int
                    val sec = args[1] as Long
                    recovery.values.sortedWith(compareBy<WorkoutRecoveryEntity> { it.recordId }.thenBy { it.startEpochSec })
                        .filter { it.recordId > id || (it.recordId == id && it.startEpochSec > sec) }
                        .take(args[2] as Int)
                }
                "restoreWorkoutRecovery" -> @Suppress("UNCHECKED_CAST") (args[0] as List<WorkoutRecoveryEntity>).map {
                    if ((it.recordId to it.startEpochSec) in recovery) -1L else {
                        recovery[it.recordId to it.startEpochSec] = it
                        1L
                    }
                }
                else -> error("Unexpected BandDao call: ${method.name}")
            }
        } as BandDao
    }
}
