package com.thrall.band.data

internal const val CSV_HEADER = "dayEpochSec,steps,calories,distanceMeters,activeMinutes,climbHeightMeters,restingHr"

data class OfflineHealthBackup(
    val exportedAtEpochSec: Long,
    val model: String,
    val firmwareVersion: String,
    val dailySummaries: List<DailySummaryEntity>,
    val sleepSessions: List<SleepSessionEntity>,
    val hrvSamples: List<HrvSampleEntity>,
    val workouts: List<WorkoutSummaryEntity>,
    val minuteSamples: List<MinuteSampleEntity> = emptyList(),
    val sleepSegments: List<SleepSegmentEntity> = emptyList(),
    val intensityStates: List<IntensityStateEntity> = emptyList(),
    val workoutPaces: List<WorkoutPaceEntity> = emptyList(),
    val workoutDetailPoints: List<WorkoutDetailPointEntity> = emptyList(),
    val workoutRecovery: List<WorkoutRecoveryEntity> = emptyList()
)

object HealthDataExporter {
    fun toJson(backup: OfflineHealthBackup): String = buildString {
        append("{\"version\":2,\"exportedAtEpochSec\":").append(backup.exportedAtEpochSec)
        append(",\"model\":")
        appendJsonString(backup.model)
        append(",\"firmwareVersion\":")
        appendJsonString(backup.firmwareVersion)

        append(",\"dailySummaries\":")
        appendJsonArray(backup.dailySummaries) { summary ->
            appendJsonNumbers(
                "dayEpochSec" to summary.dayEpochSec,
                "totalSteps" to summary.totalSteps,
                "totalCalories" to summary.totalCalories,
                "totalDistanceMeters" to summary.totalDistanceMeters,
                "activeMinutes" to summary.activeMinutes,
                "climbHeightMeters" to summary.climbHeightMeters,
                "restingHr" to summary.restingHr,
                "updatedAtEpochSec" to summary.updatedAtEpochSec
            )
        }
        append(",\"sleepSessions\":")
        appendJsonArray(backup.sleepSessions) { session ->
            appendJsonNumbers(
                "sessionDaySec" to session.sessionDaySec,
                "sleepStartSec" to session.sleepStartSec,
                "sleepEndSec" to session.sleepEndSec,
                "sleepScore" to session.sleepScore,
                "breathingScore" to session.breathingScore,
                "continuityScore" to session.continuityScore,
                "deepMinutes" to session.deepMinutes,
                "lightMinutes" to session.lightMinutes,
                "remMinutes" to session.remMinutes,
                "awakeMinutes" to session.awakeMinutes,
                "napMinutes" to session.napMinutes
            )
        }
        append(",\"hrvSamples\":")
        appendJsonArray(backup.hrvSamples) { sample ->
            appendJsonNumbers(
                "startEpochSec" to sample.startEpochSec,
                "endEpochSec" to sample.endEpochSec,
                "algVersion" to sample.algVersion,
                "sdnn" to sample.sdnn.takeIf { it.isFinite() },
                "rmssd" to sample.rmssd.takeIf { it.isFinite() },
                "frameIndex" to sample.frameIndex
            )
        }
        append(",\"workouts\":")
        appendJsonArray(backup.workouts) { workout ->
            appendJsonNumbers(
                "recordId" to workout.recordId,
                "sportType" to workout.sportType,
                "startEpochSec" to workout.startEpochSec,
                "durationSec" to workout.durationSec,
                "distanceMeters" to workout.distanceMeters,
                "calories" to workout.calories,
                "avgHr" to workout.avgHr,
                "paceIndex" to workout.paceIndex
            )
        }
        append(",\"minuteSamples\":")
        appendJsonArray(backup.minuteSamples) { row ->
            appendJsonFields(
                "epochMinuteSec" to row.epochMinuteSec,
                "metricCode" to row.metricCode,
                "valueInt" to row.valueInt,
                "frameIndex" to row.frameIndex
            )
        }
        append(",\"sleepSegments\":")
        appendJsonArray(backup.sleepSegments) { row ->
            appendJsonFields(
                "sessionDaySec" to row.sessionDaySec,
                "startEpochSec" to row.startEpochSec,
                "durationSec" to row.durationSec,
                "stageCode" to row.stageCode
            )
        }
        append(",\"intensityStates\":")
        appendJsonArray(backup.intensityStates) { row ->
            appendJsonFields(
                "startEpochSec" to row.startEpochSec,
                "endEpochSec" to row.endEpochSec,
                "motionType" to row.motionType
            )
        }
        append(",\"workoutPaces\":")
        appendJsonArray(backup.workoutPaces) { row ->
            appendJsonFields(
                "recordId" to row.recordId,
                "pointIndex" to row.pointIndex,
                "distanceMeters" to row.distanceMeters,
                "unit" to row.unit,
                "paceSeconds" to row.paceSeconds
            )
        }
        append(",\"workoutDetailPoints\":")
        appendJsonArray(backup.workoutDetailPoints) { row ->
            appendJsonFields(
                "recordId" to row.recordId,
                "epochSec" to row.epochSec,
                "heartRate" to row.heartRate,
                "speed" to row.speed,
                "stepFreq" to row.stepFreq,
                "calorie" to row.calorie,
                "elevation" to row.elevation,
                "strideCm" to row.strideCm,
                "groundContactMs" to row.groundContactMs,
                "verticalOscillationMm" to row.verticalOscillationMm,
                "frameIndex" to row.frameIndex
            )
        }
        append(",\"workoutRecovery\":")
        appendJsonArray(backup.workoutRecovery) { row ->
            appendJsonFields(
                "recordId" to row.recordId,
                "startEpochSec" to row.startEpochSec,
                "endEpochSec" to row.endEpochSec,
                "oneMinute" to row.oneMinute,
                "twoMinutes" to row.twoMinutes
            )
        }
        append('}')
    }

    fun dailySummariesToCsv(summaries: List<DailySummaryEntity>): String = buildString {
        appendLine(CSV_HEADER)
        for (summary in summaries.sortedBy { it.dayEpochSec }) {
            append(summary.dayEpochSec).append(',')
            append(summary.totalSteps).append(',')
            append(summary.totalCalories).append(',')
            append(summary.totalDistanceMeters).append(',')
            append(summary.activeMinutes).append(',')
            append(summary.climbHeightMeters).append(',')
            appendLine(summary.restingHr?.toString().orEmpty())
        }
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ' || char.isSurrogate()) {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }

    private inline fun <T> StringBuilder.appendJsonArray(
        items: List<T>,
        appendItem: StringBuilder.(T) -> Unit
    ) {
        append('[')
        items.forEachIndexed { index, item ->
            if (index > 0) append(',')
            appendItem(item)
        }
        append(']')
    }

    private fun StringBuilder.appendJsonNumbers(vararg fields: Pair<String, Number?>) =
        appendJsonFields(*fields)

    private fun StringBuilder.appendJsonFields(vararg fields: Pair<String, Any?>) {
        append('{')
        fields.forEachIndexed { index, (name, value) ->
            if (index > 0) append(',')
            append('"').append(name).append("\":")
            if (value is String) appendJsonString(value) else append(value)
        }
        append('}')
    }
}
