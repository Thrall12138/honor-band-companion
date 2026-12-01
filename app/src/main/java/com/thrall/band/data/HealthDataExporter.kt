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
    internal const val DEFAULT_PAGE_SIZE = 5_000

    fun toJson(backup: OfflineHealthBackup): String = buildString {
        appendJsonHeader(backup.exportedAtEpochSec, backup.model, backup.firmwareVersion)

        append(",\"dailySummaries\":")
        appendJsonArray(backup.dailySummaries) { appendDailySummaryJson(it) }
        append(",\"sleepSessions\":")
        appendJsonArray(backup.sleepSessions) { appendSleepSessionJson(it) }
        append(",\"hrvSamples\":")
        appendJsonArray(backup.hrvSamples) { appendHrvSampleJson(it) }
        append(",\"workouts\":")
        appendJsonArray(backup.workouts) { appendWorkoutJson(it) }
        append(",\"minuteSamples\":")
        appendJsonArray(backup.minuteSamples) { appendMinuteSampleJson(it) }
        append(",\"sleepSegments\":")
        appendJsonArray(backup.sleepSegments) { appendSleepSegmentJson(it) }
        append(",\"intensityStates\":")
        appendJsonArray(backup.intensityStates) { appendIntensityStateJson(it) }
        append(",\"workoutPaces\":")
        appendJsonArray(backup.workoutPaces) { appendWorkoutPaceJson(it) }
        append(",\"workoutDetailPoints\":")
        appendJsonArray(backup.workoutDetailPoints) { appendWorkoutDetailPointJson(it) }
        append(",\"workoutRecovery\":")
        appendJsonArray(backup.workoutRecovery) { appendWorkoutRecoveryJson(it) }
        append('}')
    }

    suspend fun writeJson(
        writer: Appendable,
        exportedAtEpochSec: Long,
        model: String,
        firmwareVersion: String,
        dao: BandDao,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ) {
        require(pageSize > 0) { "pageSize must be positive" }
        writer.appendJsonHeader(exportedAtEpochSec, model, firmwareVersion)

        writer.append(",\"dailySummaries\":")
        writer.appendPagedJsonArray<DailySummaryEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getDailySummariesDescFirstPage(pageSize)
                else dao.getDailySummariesDescBefore(last.dayEpochSec, pageSize)
            }
        ) { appendDailySummaryJson(it) }
        writer.append(",\"sleepSessions\":")
        writer.appendPagedJsonArray<SleepSessionEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getSleepSessionsDescFirstPage(pageSize)
                else dao.getSleepSessionsDescBefore(last.sessionDaySec, pageSize)
            }
        ) { appendSleepSessionJson(it) }
        writer.append(",\"hrvSamples\":")
        writer.appendPagedJsonArray<HrvSampleEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getHrvSamplesDescFirstPage(pageSize)
                else dao.getHrvSamplesDescBefore(last.startEpochSec, pageSize)
            }
        ) { appendHrvSampleJson(it) }
        writer.append(",\"workouts\":")
        writer.appendPagedJsonArray<WorkoutSummaryEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getWorkoutsDescFirstPage(pageSize)
                else dao.getWorkoutsDescBefore(last.startEpochSec, last.recordId, pageSize)
            }
        ) { appendWorkoutJson(it) }
        writer.append(",\"minuteSamples\":")
        writer.appendPagedJsonArray<MinuteSampleEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getMinuteSamplesFirstPage(pageSize)
                else dao.getMinuteSamplesAfter(last.epochMinuteSec, last.metricCode, pageSize)
            }
        ) { appendMinuteSampleJson(it) }
        writer.append(",\"sleepSegments\":")
        writer.appendPagedJsonArray<SleepSegmentEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getSleepSegmentsFirstPage(pageSize)
                else dao.getSleepSegmentsAfter(last.sessionDaySec, last.startEpochSec, pageSize)
            }
        ) { appendSleepSegmentJson(it) }
        writer.append(",\"intensityStates\":")
        writer.appendPagedJsonArray<IntensityStateEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getIntensityStatesFirstPage(pageSize)
                else dao.getIntensityStatesAfter(last.startEpochSec, pageSize)
            }
        ) { appendIntensityStateJson(it) }
        writer.append(",\"workoutPaces\":")
        writer.appendPagedJsonArray<WorkoutPaceEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getWorkoutPacesFirstPage(pageSize)
                else dao.getWorkoutPacesAfter(last.recordId, last.pointIndex, pageSize)
            }
        ) { appendWorkoutPaceJson(it) }
        writer.append(",\"workoutDetailPoints\":")
        writer.appendPagedJsonArray<WorkoutDetailPointEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getWorkoutDetailPointsFirstPage(pageSize)
                else dao.getWorkoutDetailPointsAfter(last.recordId, last.epochSec, pageSize)
            }
        ) { appendWorkoutDetailPointJson(it) }
        writer.append(",\"workoutRecovery\":")
        writer.appendPagedJsonArray<WorkoutRecoveryEntity>(
            pageSize,
            { last ->
                if (last == null) dao.getWorkoutRecoveryFirstPage(pageSize)
                else dao.getWorkoutRecoveryAfter(last.recordId, last.startEpochSec, pageSize)
            }
        ) { appendWorkoutRecoveryJson(it) }
        writer.append('}')
    }

    fun dailySummariesToCsv(summaries: List<DailySummaryEntity>): String = buildString {
        append(CSV_HEADER).append('\n')
        for (summary in summaries.sortedBy { it.dayEpochSec }) {
            appendDailySummaryCsvRow(summary)
        }
    }

    suspend fun writeDailySummariesCsv(
        writer: Appendable,
        dao: BandDao,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ) {
        require(pageSize > 0) { "pageSize must be positive" }
        writer.append(CSV_HEADER).append('\n')
        var last: DailySummaryEntity? = null
        while (true) {
            val page = if (last == null) {
                dao.getDailySummariesAscFirstPage(pageSize)
            } else {
                dao.getDailySummariesAscAfter(last.dayEpochSec, pageSize)
            }
            if (page.isEmpty()) break
            for (summary in page) {
                writer.appendDailySummaryCsvRow(summary)
            }
            last = page.last()
            if (page.size < pageSize) break
        }
    }

    internal suspend inline fun <T> Appendable.appendPagedJsonArray(
        pageSize: Int,
        fetchPage: suspend (T?) -> List<T>,
        appendItem: Appendable.(T) -> Unit
    ) {
        require(pageSize > 0) { "pageSize must be positive" }
        append('[')
        var last: T? = null
        var firstItem = true
        while (true) {
            val page = fetchPage(last)
            if (page.isEmpty()) break
            for (item in page) {
                if (firstItem) firstItem = false else append(',')
                appendItem(item)
            }
            last = page.last()
            if (page.size < pageSize) break
        }
        append(']')
    }

    private fun Appendable.appendJsonHeader(exportedAtEpochSec: Long, model: String, firmwareVersion: String) {
        append("{\"version\":2,\"exportedAtEpochSec\":").append(exportedAtEpochSec.toString())
        append(",\"model\":")
        appendJsonString(model)
        append(",\"firmwareVersion\":")
        appendJsonString(firmwareVersion)
    }

    private fun Appendable.appendDailySummaryJson(summary: DailySummaryEntity) {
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

    private fun Appendable.appendSleepSessionJson(session: SleepSessionEntity) {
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

    private fun Appendable.appendHrvSampleJson(sample: HrvSampleEntity) {
        appendJsonNumbers(
            "startEpochSec" to sample.startEpochSec,
            "endEpochSec" to sample.endEpochSec,
            "algVersion" to sample.algVersion,
            "sdnn" to sample.sdnn.takeIf { it.isFinite() },
            "rmssd" to sample.rmssd.takeIf { it.isFinite() },
            "frameIndex" to sample.frameIndex
        )
    }

    private fun Appendable.appendWorkoutJson(workout: WorkoutSummaryEntity) {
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

    private fun Appendable.appendMinuteSampleJson(row: MinuteSampleEntity) {
        appendJsonFields(
            "epochMinuteSec" to row.epochMinuteSec,
            "metricCode" to row.metricCode,
            "valueInt" to row.valueInt,
            "frameIndex" to row.frameIndex
        )
    }

    private fun Appendable.appendSleepSegmentJson(row: SleepSegmentEntity) {
        appendJsonFields(
            "sessionDaySec" to row.sessionDaySec,
            "startEpochSec" to row.startEpochSec,
            "durationSec" to row.durationSec,
            "stageCode" to row.stageCode
        )
    }

    private fun Appendable.appendIntensityStateJson(row: IntensityStateEntity) {
        appendJsonFields(
            "startEpochSec" to row.startEpochSec,
            "endEpochSec" to row.endEpochSec,
            "motionType" to row.motionType
        )
    }

    private fun Appendable.appendWorkoutPaceJson(row: WorkoutPaceEntity) {
        appendJsonFields(
            "recordId" to row.recordId,
            "pointIndex" to row.pointIndex,
            "distanceMeters" to row.distanceMeters,
            "unit" to row.unit,
            "paceSeconds" to row.paceSeconds
        )
    }

    private fun Appendable.appendWorkoutDetailPointJson(row: WorkoutDetailPointEntity) {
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

    private fun Appendable.appendWorkoutRecoveryJson(row: WorkoutRecoveryEntity) {
        appendJsonFields(
            "recordId" to row.recordId,
            "startEpochSec" to row.startEpochSec,
            "endEpochSec" to row.endEpochSec,
            "oneMinute" to row.oneMinute,
            "twoMinutes" to row.twoMinutes
        )
    }

    private fun Appendable.appendDailySummaryCsvRow(summary: DailySummaryEntity) {
        append(summary.dayEpochSec.toString()).append(',')
        append(summary.totalSteps.toString()).append(',')
        append(summary.totalCalories.toString()).append(',')
        append(summary.totalDistanceMeters.toString()).append(',')
        append(summary.activeMinutes.toString()).append(',')
        append(summary.climbHeightMeters.toString()).append(',')
        append(summary.restingHr?.toString().orEmpty()).append('\n')
    }

    private fun Appendable.appendJsonString(value: String) {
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

    private inline fun <T> Appendable.appendJsonArray(
        items: List<T>,
        appendItem: Appendable.(T) -> Unit
    ) {
        append('[')
        items.forEachIndexed { index, item ->
            if (index > 0) append(',')
            appendItem(item)
        }
        append(']')
    }

    private fun Appendable.appendJsonNumbers(vararg fields: Pair<String, Number?>) =
        appendJsonFields(*fields)

    private fun Appendable.appendJsonFields(vararg fields: Pair<String, Any?>) {
        append('{')
        fields.forEachIndexed { index, (name, value) ->
            if (index > 0) append(',')
            append('"').append(name).append("\":")
            if (value is String) appendJsonString(value) else append(value.toString())
        }
        append('}')
    }
}
