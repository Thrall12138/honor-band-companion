package com.thrall.band.data

import androidx.room.withTransaction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal object HealthDataImporter {
    internal const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

    fun parse(contents: String): OfflineHealthBackup {
        val input = contents.removePrefix("\uFEFF").trim()
        return if (input.startsWith('{')) parseJson(input) else parseCsv(input)
    }

    suspend fun restore(db: AppDatabase, backup: OfflineHealthBackup): Int = db.withTransaction {
        val dao = db.bandDao()
        var added = 0
        added += dao.restoreDailySummaries(backup.dailySummaries).count { it != -1L }
        added += dao.restoreSleepSessions(backup.sleepSessions).count { it != -1L }
        added += dao.restoreHrvSamples(backup.hrvSamples).count { it != -1L }
        added += dao.restoreWorkouts(backup.workouts).count { it != -1L }
        added += dao.restoreMinuteSamples(backup.minuteSamples).count { it != -1L }
        added += dao.restoreSleepSegments(backup.sleepSegments).count { it != -1L }
        added += dao.restoreIntensityStates(backup.intensityStates).count { it != -1L }
        added += dao.restoreWorkoutPaces(backup.workoutPaces).count { it != -1L }
        added += dao.restoreWorkoutDetailPoints(backup.workoutDetailPoints).count { it != -1L }
        added += dao.restoreWorkoutRecovery(backup.workoutRecovery).count { it != -1L }
        added
    }

    private fun parseJson(input: String): OfflineHealthBackup {
        val root = Json.parseToJsonElement(input).jsonObject
        val version = if ("version" in root) root.int("version") else 1
        require(version in 1..2) { "不支持的备份版本" }
        fun fields(name: String, optional: Boolean = false): List<JsonObject> {
            if (optional && name !in root) return emptyList()
            return root.required(name).jsonArray.map { it.jsonObject }
        }
        return OfflineHealthBackup(
            exportedAtEpochSec = root.long("exportedAtEpochSec"),
            model = root.string("model"),
            firmwareVersion = root.string("firmwareVersion"),
            dailySummaries = fields("dailySummaries").map { row ->
                DailySummaryEntity(
                    dayEpochSec = row.long("dayEpochSec"),
                    totalSteps = row.int("totalSteps"),
                    totalCalories = row.int("totalCalories"),
                    totalDistanceMeters = row.int("totalDistanceMeters"),
                    activeMinutes = row.int("activeMinutes"),
                    climbHeightMeters = row.int("climbHeightMeters"),
                    restingHr = row.optionalInt("restingHr"),
                    updatedAtEpochSec = row.long("updatedAtEpochSec")
                )
            },
            sleepSessions = fields("sleepSessions").map { row ->
                SleepSessionEntity(
                    sessionDaySec = row.long("sessionDaySec"),
                    sleepStartSec = row.long("sleepStartSec"),
                    sleepEndSec = row.long("sleepEndSec"),
                    sleepScore = row.int("sleepScore"),
                    breathingScore = row.int("breathingScore"),
                    continuityScore = row.int("continuityScore"),
                    deepMinutes = row.int("deepMinutes"),
                    lightMinutes = row.int("lightMinutes"),
                    remMinutes = row.int("remMinutes"),
                    awakeMinutes = row.int("awakeMinutes"),
                    napMinutes = row.int("napMinutes")
                )
            },
            hrvSamples = fields("hrvSamples").mapNotNull { row ->
                val sdnn = row.optionalFloat("sdnn")
                val rmssd = row.optionalFloat("rmssd")
                if (sdnn == null || rmssd == null) return@mapNotNull null
                HrvSampleEntity(
                    startEpochSec = row.long("startEpochSec"),
                    endEpochSec = row.long("endEpochSec"),
                    algVersion = row.int("algVersion"),
                    sdnn = sdnn,
                    rmssd = rmssd,
                    frameIndex = row.int("frameIndex")
                )
            },
            workouts = fields("workouts").map { row ->
                WorkoutSummaryEntity(
                    recordId = row.int("recordId"),
                    sportType = row.int("sportType"),
                    startEpochSec = row.long("startEpochSec"),
                    durationSec = row.int("durationSec"),
                    distanceMeters = row.int("distanceMeters"),
                    calories = row.int("calories"),
                    avgHr = row.int("avgHr"),
                    paceIndex = row.int("paceIndex")
                )
            },
            minuteSamples = fields("minuteSamples", optional = version == 1).map { row ->
                MinuteSampleEntity(
                    epochMinuteSec = row.long("epochMinuteSec"),
                    metricCode = row.string("metricCode"),
                    valueInt = row.int("valueInt"),
                    frameIndex = row.int("frameIndex")
                )
            },
            sleepSegments = fields("sleepSegments", optional = version == 1).map { row ->
                SleepSegmentEntity(
                    sessionDaySec = row.long("sessionDaySec"),
                    startEpochSec = row.long("startEpochSec"),
                    durationSec = row.int("durationSec"),
                    stageCode = row.int("stageCode")
                )
            },
            intensityStates = fields("intensityStates", optional = version == 1).map { row ->
                IntensityStateEntity(
                    startEpochSec = row.long("startEpochSec"),
                    endEpochSec = row.long("endEpochSec"),
                    motionType = row.int("motionType")
                )
            },
            workoutPaces = fields("workoutPaces", optional = version == 1).map { row ->
                WorkoutPaceEntity(
                    recordId = row.int("recordId"),
                    pointIndex = row.int("pointIndex"),
                    distanceMeters = row.int("distanceMeters"),
                    unit = row.int("unit"),
                    paceSeconds = row.int("paceSeconds")
                )
            },
            workoutDetailPoints = fields("workoutDetailPoints", optional = version == 1).map { row ->
                WorkoutDetailPointEntity(
                    recordId = row.int("recordId"),
                    epochSec = row.long("epochSec"),
                    heartRate = row.optionalInt("heartRate"),
                    speed = row.optionalInt("speed"),
                    stepFreq = row.optionalInt("stepFreq"),
                    calorie = row.optionalInt("calorie"),
                    elevation = row.optionalInt("elevation"),
                    strideCm = row.optionalInt("strideCm"),
                    groundContactMs = row.optionalInt("groundContactMs"),
                    verticalOscillationMm = row.optionalInt("verticalOscillationMm"),
                    frameIndex = row.int("frameIndex")
                )
            },
            workoutRecovery = fields("workoutRecovery", optional = true).map { row ->
                WorkoutRecoveryEntity(
                    row.int("recordId"), row.long("startEpochSec"), row.long("endEpochSec"),
                    row.int("oneMinute"), row.int("twoMinutes")
                )
            }
        )
    }

    private fun parseCsv(input: String): OfflineHealthBackup {
        val lines = input.lineSequence().filter { it.isNotBlank() }.iterator()
        require(lines.hasNext() && lines.next() == CSV_HEADER) { "格式无效" }
        val days = buildList {
            while (lines.hasNext()) {
                val values = lines.next().split(',')
                require(values.size == 7) { "每日汇总列数无效" }
                add(DailySummaryEntity(
                    dayEpochSec = values[0].toLong(),
                    totalSteps = values[1].toInt(),
                    totalCalories = values[2].toInt(),
                    totalDistanceMeters = values[3].toInt(),
                    activeMinutes = values[4].toInt(),
                    climbHeightMeters = values[5].toInt(),
                    restingHr = values[6].takeIf { it.isNotEmpty() }?.toInt(),
                    updatedAtEpochSec = 0L
                ))
            }
        }
        return OfflineHealthBackup(0L, "", "", days, emptyList(), emptyList(), emptyList())
    }

    private fun JsonObject.required(name: String) = requireNotNull(get(name)) { "缺少字段 $name" }

    private fun JsonObject.int(name: String): Int = requireNotNull(optionalInt(name)) { "字段 $name 无效" }

    private fun JsonObject.long(name: String): Long =
        requireNotNull(required(name).jsonPrimitive.longOrNull) { "字段 $name 无效" }

    private fun JsonObject.string(name: String): String {
        val value = required(name).jsonPrimitive
        require(value.isString) { "字段 $name 无效" }
        return requireNotNull(value.contentOrNull)
    }

    private fun JsonObject.optionalInt(name: String): Int? {
        val value = required(name)
        if (value == JsonNull) return null
        return requireNotNull(value.jsonPrimitive.intOrNull) { "字段 $name 无效" }
    }

    private fun JsonObject.optionalFloat(name: String): Float? {
        val value = required(name)
        if (value == JsonNull) return null
        return requireNotNull(value.jsonPrimitive.floatOrNull?.takeIf { it.isFinite() }) { "字段 $name 无效" }
    }
}
