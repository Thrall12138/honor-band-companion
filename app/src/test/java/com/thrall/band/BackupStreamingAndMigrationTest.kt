package com.thrall.band

import androidx.sqlite.db.SupportSQLiteDatabase
import com.thrall.band.data.AppDatabase
import com.thrall.band.data.BackupBatch
import com.thrall.band.data.BandDao
import com.thrall.band.data.BoundedInputStream
import com.thrall.band.data.DailySummaryEntity
import com.thrall.band.data.HealthDataExporter
import com.thrall.band.data.HealthDataImporter
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.OfflineHealthBackup
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutRecoveryEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.weather.OnceGuard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.lang.reflect.Proxy

class BackupStreamingAndMigrationTest {
    @Test
    fun migration3To4UsesIfNotExists() {
        val executed = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    executed.add(args[0] as String)
                    Unit
                }
                else -> error("Unexpected call: ${method.name}")
            }
        } as SupportSQLiteDatabase

        AppDatabase.MIGRATION_3_4.migrate(db)

        assertEquals(2, executed.size)
        assertTrue(executed[0].contains("CREATE TABLE IF NOT EXISTS band_sync_cursors"))
        assertTrue(executed[1].contains("CREATE TABLE IF NOT EXISTS workout_recovery_hr"))
    }

    @Test
    fun onceGuardAllowsOnlyInitialAcquire() {
        val guard = OnceGuard()
        assertTrue(guard.tryAcquire())
        assertFalse(guard.tryAcquire())
        assertFalse(guard.tryAcquire())
    }

    @Test
    fun appendPagedJsonArrayHandlesEmptyExactMultipleAndRemainder() = runTest {
        suspend fun encode(items: List<Int>): String {
            val sb = StringBuilder()
            with(HealthDataExporter) {
                sb.appendPagedJsonArray<Int>(
                    pageSize = 2,
                    fetchPage = { last ->
                        val start = if (last == null) 0 else items.indexOf(last) + 1
                        if (start >= items.size) emptyList()
                        else items.subList(start, minOf(start + 2, items.size))
                    }
                ) { append(it.toString()) }
            }
            return sb.toString()
        }

        assertEquals("[]", encode(emptyList()))
        assertEquals("[1,2,3,4]", encode(listOf(1, 2, 3, 4)))
        assertEquals("[1,2,3,4,5]", encode(listOf(1, 2, 3, 4, 5)))
    }

    @Test
    fun streamingJsonAndCsvExportsMatchInMemorySerializersAcrossMultiplePages() = runTest {
        val backup = sampleBackup()
        val dao = fakePagedBandDao(backup)

        val streamedJson = StringBuilder()
        HealthDataExporter.writeJson(
            writer = streamedJson,
            exportedAtEpochSec = backup.exportedAtEpochSec,
            model = backup.model,
            firmwareVersion = backup.firmwareVersion,
            dao = dao,
            pageSize = 2
        )
        assertEquals(HealthDataExporter.toJson(backup), streamedJson.toString())

        val streamedCsv = StringBuilder()
        HealthDataExporter.writeDailySummariesCsv(streamedCsv, dao, pageSize = 2)
        assertEquals(HealthDataExporter.dailySummariesToCsv(backup.dailySummaries), streamedCsv.toString())
    }

    @Test
    fun parseStreamEmitsChunkedBatchesAndSupportsReorderedKeysAndCsv() {
        val backup = sampleBackup()
        val jsonBatches = mutableListOf<BackupBatch>()
        lateinit var meta: Triple<Long, String, String>
        HealthDataImporter.parseStream(
            reader = StringReader(HealthDataExporter.toJson(backup)),
            batchSize = 2,
            onMetadata = { exported, model, fw -> meta = Triple(exported, model, fw) }
        ) { jsonBatches.add(it) }

        assertEquals(Triple(1_700_000_500L, "Honor Band 11 Pro", "20.1.0.48"), meta)
        assertEquals(listOf(2, 1), jsonBatches.filterIsInstance<BackupBatch.DailySummaries>().map { it.rows.size })
        assertEquals(listOf(2, 2, 1), jsonBatches.filterIsInstance<BackupBatch.MinuteSamples>().map { it.rows.size })

        // Reordered keys: unknown extra block + version at the end of root object.
        val reordered = """
            {
              "extraMeta": {"note": "ignored", "tags": [1, 2, true]},
              "dailySummaries": [{"dayEpochSec":100,"totalSteps":10,"totalCalories":20,"totalDistanceMeters":30,"activeMinutes":4,"climbHeightMeters":1,"restingHr":null,"updatedAtEpochSec":101}],
              "sleepSessions": [],
              "hrvSamples": [],
              "workouts": [],
              "minuteSamples": [],
              "sleepSegments": [],
              "intensityStates": [],
              "workoutPaces": [],
              "workoutDetailPoints": [],
              "model": "M",
              "firmwareVersion": "1.0",
              "exportedAtEpochSec": 99,
              "version": 2
            }
        """.trimIndent()
        val parsedReordered = HealthDataImporter.parse(reordered)
        assertEquals(99L, parsedReordered.exportedAtEpochSec)
        assertEquals(1, parsedReordered.dailySummaries.size)

        val csv = "\uFEFF" + HealthDataExporter.dailySummariesToCsv(backup.dailySummaries)
        val csvBatches = mutableListOf<BackupBatch.DailySummaries>()
        HealthDataImporter.parseStream(StringReader(csv), batchSize = 2) { batch ->
            csvBatches.add(batch as BackupBatch.DailySummaries)
        }
        assertEquals(listOf(2, 1), csvBatches.map { it.rows.size })
        assertEquals(3, csvBatches.sumOf { it.rows.size })
    }

    @Test
    fun parseStreamAndBoundedInputRejectMalformedOrOversizedPayloads() {
        val validPrefix = """{"version":2,"exportedAtEpochSec":1,"model":"M","firmwareVersion":"F","dailySummaries":[],"sleepSessions":[],"hrvSamples":[],"workouts":[],"minuteSamples":[],"sleepSegments":[],"intensityStates":[],"workoutPaces":[],"workoutDetailPoints":[]}"""
        assertThrows(IllegalArgumentException::class.java) {
            HealthDataImporter.parse("$validPrefix trailing")
        }
        assertThrows(IllegalArgumentException::class.java) {
            HealthDataImporter.parse(validPrefix.dropLast(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            HealthDataImporter.parse("""{"version":3,"exportedAtEpochSec":1,"model":"M","firmwareVersion":"F","dailySummaries":[],"sleepSessions":[],"hrvSamples":[],"workouts":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            // Version 2 requires minuteSamples.
            HealthDataImporter.parse("""{"version":2,"exportedAtEpochSec":1,"model":"M","firmwareVersion":"F","dailySummaries":[],"sleepSessions":[],"hrvSamples":[],"workouts":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            HealthDataImporter.parse("""{"version":2,"version":2,"exportedAtEpochSec":1,"model":"M","firmwareVersion":"F","dailySummaries":[],"sleepSessions":[],"hrvSamples":[],"workouts":[],"minuteSamples":[],"sleepSegments":[],"intensityStates":[],"workoutPaces":[],"workoutDetailPoints":[]}""")
        }

        val okStream = BoundedInputStream(ByteArrayInputStream(ByteArray(10)), maxBytes = 10)
        assertEquals(10, okStream.readBytes().size)

        val oversized = BoundedInputStream(ByteArrayInputStream(ByteArray(25)), maxBytes = 10)
        assertThrows(IllegalArgumentException::class.java) {
            oversized.read(ByteArray(16))
        }
    }

    private fun sampleBackup(): OfflineHealthBackup = OfflineHealthBackup(
        exportedAtEpochSec = 1_700_000_500L,
        model = "Honor Band 11 Pro",
        firmwareVersion = "20.1.0.48",
        dailySummaries = listOf(
            DailySummaryEntity(300L, 3000, 120, 2100, 25, 10, 56, 310L),
            DailySummaryEntity(200L, 2000, 90, 1400, 18, 5, null, 210L),
            DailySummaryEntity(100L, 1000, 45, 700, 10, 0, 58, 110L)
        ),
        sleepSessions = listOf(
            SleepSessionEntity(300L, 250L, 290L, 88, 90, 85, 80, 200, 70, 10, 0),
            SleepSessionEntity(200L, 150L, 190L, 84, 88, 82, 70, 190, 60, 15, 20),
            SleepSessionEntity(100L, 50L, 90L, 80, 85, 79, 65, 180, 55, 20, 0)
        ),
        hrvSamples = listOf(
            HrvSampleEntity(300L, 360L, 2, 42.5f, 29.5f, 2),
            HrvSampleEntity(200L, 260L, 2, 38.5f, 24.5f, 1),
            HrvSampleEntity(100L, 160L, 2, 35.0f, 21.0f, 0)
        ),
        workouts = listOf(
            WorkoutSummaryEntity(9, 1, 500L, 600, 1200, 95, 142, 3),
            WorkoutSummaryEntity(5, 1, 500L, 500, 1000, 80, 138, 2),
            WorkoutSummaryEntity(2, 2, 400L, 300, 500, 45, 125, 1)
        ),
        minuteSamples = listOf(
            MinuteSampleEntity(60L, "CALORIES", 12, 0),
            MinuteSampleEntity(60L, "STEPS", 40, 0),
            MinuteSampleEntity(120L, "BLOOD_OXYGEN", 98, 1),
            MinuteSampleEntity(120L, "STEPS", 55, 1),
            MinuteSampleEntity(180L, "BODY_ENERGY", 76, 2)
        ),
        sleepSegments = listOf(
            SleepSegmentEntity(100L, 50L, 600, 2),
            SleepSegmentEntity(100L, 650L, 600, 3),
            SleepSegmentEntity(200L, 150L, 900, 1)
        ),
        intensityStates = listOf(
            IntensityStateEntity(60L, 120L, 2),
            IntensityStateEntity(120L, 180L, 3),
            IntensityStateEntity(240L, 300L, 1)
        ),
        workoutPaces = listOf(
            WorkoutPaceEntity(2, 0, 500, 0, 290),
            WorkoutPaceEntity(2, 1, 1000, 0, 285),
            WorkoutPaceEntity(5, 0, 500, 0, 270)
        ),
        workoutDetailPoints = listOf(
            WorkoutDetailPointEntity(2, 405L, 124, 300, 155, 10, 5, 82, 240, 85, 0),
            WorkoutDetailPointEntity(2, 410L, 128, 310, 160, 18, 6, 84, 235, 82, 0),
            WorkoutDetailPointEntity(5, 505L, 140, 350, 170, 22, 8, 90, 220, 78, 1)
        ),
        workoutRecovery = listOf(
            WorkoutRecoveryEntity(2, 700L, 820L, 118, 98),
            WorkoutRecoveryEntity(5, 1000L, 1120L, 130, 106),
            WorkoutRecoveryEntity(9, 1100L, 1220L, 134, 110)
        )
    )

    private fun fakePagedBandDao(backup: OfflineHealthBackup): BandDao =
        Proxy.newProxyInstance(BandDao::class.java.classLoader, arrayOf(BandDao::class.java)) { _, method, args ->
            fun <T> pageFrom(items: List<T>, limit: Int, startIndex: Int = 0): List<T> =
                if (startIndex >= items.size) emptyList()
                else items.subList(startIndex, minOf(startIndex + limit, items.size))

            when (method.name) {
                "getDailySummariesDescFirstPage" -> {
                    val sorted = backup.dailySummaries.sortedByDescending { it.dayEpochSec }
                    pageFrom(sorted, args[0] as Int)
                }
                "getDailySummariesDescBefore" -> {
                    val before = args[0] as Long
                    val sorted = backup.dailySummaries.sortedByDescending { it.dayEpochSec }.filter { it.dayEpochSec < before }
                    pageFrom(sorted, args[1] as Int)
                }
                "getDailySummariesAscFirstPage" -> {
                    val sorted = backup.dailySummaries.sortedBy { it.dayEpochSec }
                    pageFrom(sorted, args[0] as Int)
                }
                "getDailySummariesAscAfter" -> {
                    val after = args[0] as Long
                    val sorted = backup.dailySummaries.sortedBy { it.dayEpochSec }.filter { it.dayEpochSec > after }
                    pageFrom(sorted, args[1] as Int)
                }
                "getSleepSessionsDescFirstPage" -> {
                    val sorted = backup.sleepSessions.sortedByDescending { it.sessionDaySec }
                    pageFrom(sorted, args[0] as Int)
                }
                "getSleepSessionsDescBefore" -> {
                    val before = args[0] as Long
                    val sorted = backup.sleepSessions.sortedByDescending { it.sessionDaySec }.filter { it.sessionDaySec < before }
                    pageFrom(sorted, args[1] as Int)
                }
                "getHrvSamplesDescFirstPage" -> {
                    val sorted = backup.hrvSamples.sortedByDescending { it.startEpochSec }
                    pageFrom(sorted, args[0] as Int)
                }
                "getHrvSamplesDescBefore" -> {
                    val before = args[0] as Long
                    val sorted = backup.hrvSamples.sortedByDescending { it.startEpochSec }.filter { it.startEpochSec < before }
                    pageFrom(sorted, args[1] as Int)
                }
                "getWorkoutsDescFirstPage" -> {
                    val sorted = backup.workouts.sortedWith(compareByDescending<WorkoutSummaryEntity> { it.startEpochSec }.thenByDescending { it.recordId })
                    pageFrom(sorted, args[0] as Int)
                }
                "getWorkoutsDescBefore" -> {
                    val beforeStart = args[0] as Long
                    val beforeId = args[1] as Int
                    val sorted = backup.workouts.sortedWith(compareByDescending<WorkoutSummaryEntity> { it.startEpochSec }.thenByDescending { it.recordId })
                        .filter { it.startEpochSec < beforeStart || (it.startEpochSec == beforeStart && it.recordId < beforeId) }
                    pageFrom(sorted, args[2] as Int)
                }
                "getMinuteSamplesFirstPage" -> {
                    val sorted = backup.minuteSamples.sortedWith(compareBy<MinuteSampleEntity> { it.epochMinuteSec }.thenBy { it.metricCode })
                    pageFrom(sorted, args[0] as Int)
                }
                "getMinuteSamplesAfter" -> {
                    val afterSec = args[0] as Long
                    val afterMetric = args[1] as String
                    val sorted = backup.minuteSamples.sortedWith(compareBy<MinuteSampleEntity> { it.epochMinuteSec }.thenBy { it.metricCode })
                        .filter { it.epochMinuteSec > afterSec || (it.epochMinuteSec == afterSec && it.metricCode > afterMetric) }
                    pageFrom(sorted, args[2] as Int)
                }
                "getSleepSegmentsFirstPage" -> {
                    val sorted = backup.sleepSegments.sortedWith(compareBy<SleepSegmentEntity> { it.sessionDaySec }.thenBy { it.startEpochSec })
                    pageFrom(sorted, args[0] as Int)
                }
                "getSleepSegmentsAfter" -> {
                    val afterDay = args[0] as Long
                    val afterStart = args[1] as Long
                    val sorted = backup.sleepSegments.sortedWith(compareBy<SleepSegmentEntity> { it.sessionDaySec }.thenBy { it.startEpochSec })
                        .filter { it.sessionDaySec > afterDay || (it.sessionDaySec == afterDay && it.startEpochSec > afterStart) }
                    pageFrom(sorted, args[2] as Int)
                }
                "getIntensityStatesFirstPage" -> {
                    val sorted = backup.intensityStates.sortedBy { it.startEpochSec }
                    pageFrom(sorted, args[0] as Int)
                }
                "getIntensityStatesAfter" -> {
                    val after = args[0] as Long
                    val sorted = backup.intensityStates.sortedBy { it.startEpochSec }.filter { it.startEpochSec > after }
                    pageFrom(sorted, args[1] as Int)
                }
                "getWorkoutPacesFirstPage" -> {
                    val sorted = backup.workoutPaces.sortedWith(compareBy<WorkoutPaceEntity> { it.recordId }.thenBy { it.pointIndex })
                    pageFrom(sorted, args[0] as Int)
                }
                "getWorkoutPacesAfter" -> {
                    val afterId = args[0] as Int
                    val afterIdx = args[1] as Int
                    val sorted = backup.workoutPaces.sortedWith(compareBy<WorkoutPaceEntity> { it.recordId }.thenBy { it.pointIndex })
                        .filter { it.recordId > afterId || (it.recordId == afterId && it.pointIndex > afterIdx) }
                    pageFrom(sorted, args[2] as Int)
                }
                "getWorkoutDetailPointsFirstPage" -> {
                    val sorted = backup.workoutDetailPoints.sortedWith(compareBy<WorkoutDetailPointEntity> { it.recordId }.thenBy { it.epochSec })
                    pageFrom(sorted, args[0] as Int)
                }
                "getWorkoutDetailPointsAfter" -> {
                    val afterId = args[0] as Int
                    val afterSec = args[1] as Long
                    val sorted = backup.workoutDetailPoints.sortedWith(compareBy<WorkoutDetailPointEntity> { it.recordId }.thenBy { it.epochSec })
                        .filter { it.recordId > afterId || (it.recordId == afterId && it.epochSec > afterSec) }
                    pageFrom(sorted, args[2] as Int)
                }
                "getWorkoutRecoveryFirstPage" -> {
                    val sorted = backup.workoutRecovery.sortedWith(compareBy<WorkoutRecoveryEntity> { it.recordId }.thenBy { it.startEpochSec })
                    pageFrom(sorted, args[0] as Int)
                }
                "getWorkoutRecoveryAfter" -> {
                    val afterId = args[0] as Int
                    val afterSec = args[1] as Long
                    val sorted = backup.workoutRecovery.sortedWith(compareBy<WorkoutRecoveryEntity> { it.recordId }.thenBy { it.startEpochSec })
                        .filter { it.recordId > afterId || (it.recordId == afterId && it.startEpochSec > afterSec) }
                    pageFrom(sorted, args[2] as Int)
                }
                else -> error("Unexpected BandDao call: ${method.name}")
            }
        } as BandDao
}
