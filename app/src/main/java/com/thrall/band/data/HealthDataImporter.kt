package com.thrall.band.data

import androidx.room.withTransaction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader

internal sealed interface BackupBatch {
    data class DailySummaries(val rows: List<DailySummaryEntity>) : BackupBatch
    data class SleepSessions(val rows: List<SleepSessionEntity>) : BackupBatch
    data class HrvSamples(val rows: List<HrvSampleEntity>) : BackupBatch
    data class Workouts(val rows: List<WorkoutSummaryEntity>) : BackupBatch
    data class MinuteSamples(val rows: List<MinuteSampleEntity>) : BackupBatch
    data class SleepSegments(val rows: List<SleepSegmentEntity>) : BackupBatch
    data class IntensityStates(val rows: List<IntensityStateEntity>) : BackupBatch
    data class WorkoutPaces(val rows: List<WorkoutPaceEntity>) : BackupBatch
    data class WorkoutDetailPoints(val rows: List<WorkoutDetailPointEntity>) : BackupBatch
    data class WorkoutRecovery(val rows: List<WorkoutRecoveryEntity>) : BackupBatch
}

internal class BoundedInputStream(
    private val delegate: InputStream,
    private val maxBytes: Long = HealthDataImporter.MAX_BACKUP_BYTES.toLong()
) : InputStream() {
    private var totalRead = 0L

    override fun read(): Int {
        val value = delegate.read()
        if (value != -1) account(1)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = delegate.read(b, off, len)
        if (count > 0) account(count)
        return count
    }

    override fun close() = delegate.close()

    private fun account(bytes: Int) {
        totalRead += bytes
        require(totalRead <= maxBytes) { "备份文件超出大小限制" }
    }
}

internal object HealthDataImporter {
    internal const val MAX_BACKUP_BYTES = 64 * 1024 * 1024
    internal const val DEFAULT_BATCH_SIZE = 2_000
    internal const val MAX_TOKEN_CHARS = 65_536
    internal const val MAX_SKIP_DEPTH = 64

    fun parse(contents: String): OfflineHealthBackup {
        var exportedAt = 0L
        var model = ""
        var firmware = ""
        val dailySummaries = mutableListOf<DailySummaryEntity>()
        val sleepSessions = mutableListOf<SleepSessionEntity>()
        val hrvSamples = mutableListOf<HrvSampleEntity>()
        val workouts = mutableListOf<WorkoutSummaryEntity>()
        val minuteSamples = mutableListOf<MinuteSampleEntity>()
        val sleepSegments = mutableListOf<SleepSegmentEntity>()
        val intensityStates = mutableListOf<IntensityStateEntity>()
        val workoutPaces = mutableListOf<WorkoutPaceEntity>()
        val workoutDetailPoints = mutableListOf<WorkoutDetailPointEntity>()
        val workoutRecovery = mutableListOf<WorkoutRecoveryEntity>()
        parseStream(
            reader = StringReader(contents),
            batchSize = Int.MAX_VALUE,
            onMetadata = { exported, deviceModel, deviceFirmware ->
                exportedAt = exported
                model = deviceModel
                firmware = deviceFirmware
            }
        ) { batch ->
            when (batch) {
                is BackupBatch.DailySummaries -> dailySummaries.addAll(batch.rows)
                is BackupBatch.SleepSessions -> sleepSessions.addAll(batch.rows)
                is BackupBatch.HrvSamples -> hrvSamples.addAll(batch.rows)
                is BackupBatch.Workouts -> workouts.addAll(batch.rows)
                is BackupBatch.MinuteSamples -> minuteSamples.addAll(batch.rows)
                is BackupBatch.SleepSegments -> sleepSegments.addAll(batch.rows)
                is BackupBatch.IntensityStates -> intensityStates.addAll(batch.rows)
                is BackupBatch.WorkoutPaces -> workoutPaces.addAll(batch.rows)
                is BackupBatch.WorkoutDetailPoints -> workoutDetailPoints.addAll(batch.rows)
                is BackupBatch.WorkoutRecovery -> workoutRecovery.addAll(batch.rows)
            }
        }
        return OfflineHealthBackup(
            exportedAtEpochSec = exportedAt,
            model = model,
            firmwareVersion = firmware,
            dailySummaries = dailySummaries,
            sleepSessions = sleepSessions,
            hrvSamples = hrvSamples,
            workouts = workouts,
            minuteSamples = minuteSamples,
            sleepSegments = sleepSegments,
            intensityStates = intensityStates,
            workoutPaces = workoutPaces,
            workoutDetailPoints = workoutDetailPoints,
            workoutRecovery = workoutRecovery
        )
    }

    internal inline fun parseStream(
        reader: Reader,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        onMetadata: (Long, String, String) -> Unit = { _, _, _ -> },
        onBatch: (BackupBatch) -> Unit
    ) {
        require(batchSize > 0) { "batchSize must be positive" }
        val scanner = CharScanner(if (reader is BufferedReader) reader else BufferedReader(reader, 16 * 1024))
        if (scanner.peek() == '\uFEFF'.code) scanner.read()
        scanner.skipWhitespace()
        val first = scanner.peek()
        require(first != -1) { "格式无效" }
        if (first == '{'.code) parseJsonStream(scanner, batchSize, onMetadata, onBatch)
        else parseCsvStream(scanner, batchSize, onMetadata, onBatch)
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

    suspend fun restore(
        db: AppDatabase,
        input: InputStream,
        batchSize: Int = DEFAULT_BATCH_SIZE
    ): Int = db.withTransaction {
        val dao = db.bandDao()
        var added = 0
        val reader = InputStreamReader(BoundedInputStream(input), Charsets.UTF_8)
        parseStream(reader, batchSize = batchSize) { batch ->
            val inserted = when (batch) {
                is BackupBatch.DailySummaries -> dao.restoreDailySummaries(batch.rows)
                is BackupBatch.SleepSessions -> dao.restoreSleepSessions(batch.rows)
                is BackupBatch.HrvSamples -> dao.restoreHrvSamples(batch.rows)
                is BackupBatch.Workouts -> dao.restoreWorkouts(batch.rows)
                is BackupBatch.MinuteSamples -> dao.restoreMinuteSamples(batch.rows)
                is BackupBatch.SleepSegments -> dao.restoreSleepSegments(batch.rows)
                is BackupBatch.IntensityStates -> dao.restoreIntensityStates(batch.rows)
                is BackupBatch.WorkoutPaces -> dao.restoreWorkoutPaces(batch.rows)
                is BackupBatch.WorkoutDetailPoints -> dao.restoreWorkoutDetailPoints(batch.rows)
                is BackupBatch.WorkoutRecovery -> dao.restoreWorkoutRecovery(batch.rows)
            }
            added += inserted.count { it != -1L }
        }
        added
    }

    internal inline fun parseJsonStream(
        scanner: CharScanner,
        batchSize: Int,
        onMetadata: (Long, String, String) -> Unit,
        onBatch: (BackupBatch) -> Unit
    ) {
        scanner.expect('{')
        var version = 1
        var exportedAtEpochSec: Long? = null
        var model: String? = null
        var firmwareVersion: String? = null
        val seenKeys = mutableSetOf<String>()

        scanner.skipWhitespace()
        if (scanner.peek() == '}'.code) {
            scanner.read()
        } else {
            while (true) {
                scanner.skipWhitespace()
                val key = decodeJsonString(readJsonStringToken(scanner))
                require(seenKeys.add(key)) { "重复字段 $key" }
                scanner.expect(':')
                when (key) {
                    "version" -> {
                        val value = readJsonPrimitive(scanner, key).intOrNull
                            ?: throw IllegalArgumentException("字段 version 无效")
                        require(value in 1..2) { "不支持的备份版本" }
                        version = value
                    }
                    "exportedAtEpochSec" -> {
                        exportedAtEpochSec = readJsonPrimitive(scanner, key).longOrNull
                            ?: throw IllegalArgumentException("字段 exportedAtEpochSec 无效")
                    }
                    "model" -> model = readJsonStringField(scanner, key)
                    "firmwareVersion" -> firmwareVersion = readJsonStringField(scanner, key)
                    "dailySummaries" -> readObjectArray(scanner, batchSize, ::parseDailySummary, BackupBatch::DailySummaries, onBatch)
                    "sleepSessions" -> readObjectArray(scanner, batchSize, ::parseSleepSession, BackupBatch::SleepSessions, onBatch)
                    "hrvSamples" -> readObjectArray(scanner, batchSize, ::parseHrvSample, BackupBatch::HrvSamples, onBatch)
                    "workouts" -> readObjectArray(scanner, batchSize, ::parseWorkoutSummary, BackupBatch::Workouts, onBatch)
                    "minuteSamples" -> readObjectArray(scanner, batchSize, ::parseMinuteSample, BackupBatch::MinuteSamples, onBatch)
                    "sleepSegments" -> readObjectArray(scanner, batchSize, ::parseSleepSegment, BackupBatch::SleepSegments, onBatch)
                    "intensityStates" -> readObjectArray(scanner, batchSize, ::parseIntensityState, BackupBatch::IntensityStates, onBatch)
                    "workoutPaces" -> readObjectArray(scanner, batchSize, ::parseWorkoutPace, BackupBatch::WorkoutPaces, onBatch)
                    "workoutDetailPoints" ->
                        readObjectArray(scanner, batchSize, ::parseWorkoutDetailPoint, BackupBatch::WorkoutDetailPoints, onBatch)
                    "workoutRecovery" ->
                        readObjectArray(scanner, batchSize, ::parseWorkoutRecovery, BackupBatch::WorkoutRecovery, onBatch)
                    else -> skipJsonValue(scanner, MAX_SKIP_DEPTH)
                }
                scanner.skipWhitespace()
                when (scanner.read()) {
                    ','.code -> continue
                    '}'.code -> break
                    else -> throw IllegalArgumentException("格式无效")
                }
            }
        }
        scanner.skipWhitespace()
        require(scanner.peek() == -1) { "格式无效" }

        val exported = exportedAtEpochSec ?: throw IllegalArgumentException("缺少字段 exportedAtEpochSec")
        val deviceModel = model ?: throw IllegalArgumentException("缺少字段 model")
        val firmware = firmwareVersion ?: throw IllegalArgumentException("缺少字段 firmwareVersion")
        val requiredKeys = buildList {
            add("dailySummaries")
            add("sleepSessions")
            add("hrvSamples")
            add("workouts")
            if (version == 2) {
                add("minuteSamples")
                add("sleepSegments")
                add("intensityStates")
                add("workoutPaces")
                add("workoutDetailPoints")
            }
        }
        for (requiredKey in requiredKeys) {
            require(requiredKey in seenKeys) { "缺少字段 $requiredKey" }
        }
        onMetadata(exported, deviceModel, firmware)
    }

    internal inline fun <T> readObjectArray(
        scanner: CharScanner,
        batchSize: Int,
        parseRow: (JsonObject) -> T?,
        wrapBatch: (List<T>) -> BackupBatch,
        onBatch: (BackupBatch) -> Unit
    ) {
        scanner.expect('[')
        scanner.skipWhitespace()
        if (scanner.peek() == ']'.code) {
            scanner.read()
            return
        }
        var batch = ArrayList<T>(minOf(batchSize, 256))
        while (true) {
            val rowText = readJsonObjectToken(scanner)
            val rowObject = runCatching { Json.parseToJsonElement(rowText).jsonObject }
                .getOrElse { throw IllegalArgumentException("格式无效", it) }
            parseRow(rowObject)?.let { parsed ->
                batch.add(parsed)
                if (batch.size >= batchSize) {
                    onBatch(wrapBatch(batch))
                    batch = ArrayList(minOf(batchSize, 256))
                }
            }
            scanner.skipWhitespace()
            when (scanner.read()) {
                ','.code -> continue
                ']'.code -> break
                else -> throw IllegalArgumentException("格式无效")
            }
        }
        if (batch.isNotEmpty()) onBatch(wrapBatch(batch))
    }

    internal fun parseDailySummary(row: JsonObject) = DailySummaryEntity(
        dayEpochSec = row.long("dayEpochSec"),
        totalSteps = row.int("totalSteps"),
        totalCalories = row.int("totalCalories"),
        totalDistanceMeters = row.int("totalDistanceMeters"),
        activeMinutes = row.int("activeMinutes"),
        climbHeightMeters = row.int("climbHeightMeters"),
        restingHr = row.optionalInt("restingHr"),
        updatedAtEpochSec = row.long("updatedAtEpochSec")
    )

    internal fun parseSleepSession(row: JsonObject) = SleepSessionEntity(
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

    internal fun parseHrvSample(row: JsonObject): HrvSampleEntity? {
        val sdnn = row.optionalFloat("sdnn")
        val rmssd = row.optionalFloat("rmssd")
        if (sdnn == null || rmssd == null) return null
        return HrvSampleEntity(
            startEpochSec = row.long("startEpochSec"),
            endEpochSec = row.endEpoch("endEpochSec"),
            algVersion = row.int("algVersion"),
            sdnn = sdnn,
            rmssd = rmssd,
            frameIndex = row.int("frameIndex")
        )
    }

    private fun JsonObject.endEpoch(name: String): Long = long(name)

    internal fun parseWorkoutSummary(row: JsonObject) = WorkoutSummaryEntity(
        recordId = row.int("recordId"),
        sportType = row.int("sportType"),
        startEpochSec = row.long("startEpochSec"),
        durationSec = row.int("durationSec"),
        distanceMeters = row.int("distanceMeters"),
        calories = row.int("calories"),
        avgHr = row.int("avgHr"),
        paceIndex = row.int("paceIndex")
    )

    internal fun parseMinuteSample(row: JsonObject) = MinuteSampleEntity(
        epochMinuteSec = row.long("epochMinuteSec"),
        metricCode = row.string("metricCode"),
        valueInt = row.int("valueInt"),
        frameIndex = row.int("frameIndex")
    )

    internal fun parseSleepSegment(row: JsonObject) = SleepSegmentEntity(
        sessionDaySec = row.long("sessionDaySec"),
        startEpochSec = row.long("startEpochSec"),
        durationSec = row.int("durationSec"),
        stageCode = row.int("stageCode")
    )

    internal fun parseIntensityState(row: JsonObject) = IntensityStateEntity(
        startEpochSec = row.long("startEpochSec"),
        endEpochSec = row.long("endEpochSec"),
        motionType = row.int("motionType")
    )

    internal fun parseWorkoutPace(row: JsonObject) = WorkoutPaceEntity(
        recordId = row.int("recordId"),
        pointIndex = row.int("pointIndex"),
        distanceMeters = row.int("distanceMeters"),
        unit = row.int("unit"),
        paceSeconds = row.int("paceSeconds")
    )

    internal fun parseWorkoutDetailPoint(row: JsonObject) = WorkoutDetailPointEntity(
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

    internal fun parseWorkoutRecovery(row: JsonObject) = WorkoutRecoveryEntity(
        recordId = row.int("recordId"),
        startEpochSec = row.long("startEpochSec"),
        endEpochSec = row.long("endEpochSec"),
        oneMinute = row.int("oneMinute"),
        twoMinutes = row.int("twoMinutes")
    )

    internal inline fun parseCsvStream(
        scanner: CharScanner,
        batchSize: Int,
        onMetadata: (Long, String, String) -> Unit,
        onBatch: (BackupBatch) -> Unit
    ) {
        val header = nextNonBlankLine(scanner) ?: throw IllegalArgumentException("格式无效")
        require(header == CSV_HEADER) { "格式无效" }
        var batch = ArrayList<DailySummaryEntity>(minOf(batchSize, 256))
        while (true) {
            val line = nextNonBlankLine(scanner) ?: break
            val values = line.split(',')
            require(values.size == 7) { "每日汇总列数无效" }
            batch.add(DailySummaryEntity(
                dayEpochSec = values[0].toLong(),
                totalSteps = values[1].toInt(),
                totalCalories = values[2].toInt(),
                totalDistanceMeters = values[3].toInt(),
                activeMinutes = values[4].toInt(),
                climbHeightMeters = values[5].toInt(),
                restingHr = values[6].takeIf { it.isNotEmpty() }?.toInt(),
                updatedAtEpochSec = 0L
            ))
            if (batch.size >= batchSize) {
                onBatch(BackupBatch.DailySummaries(batch))
                batch = ArrayList(minOf(batchSize, 256))
            }
        }
        if (batch.isNotEmpty()) onBatch(BackupBatch.DailySummaries(batch))
        onMetadata(0L, "", "")
    }

    internal fun nextNonBlankLine(scanner: CharScanner): String? {
        while (true) {
            val line = scanner.readLine(MAX_TOKEN_CHARS) ?: return null
            if (line.isNotBlank()) return line
        }
    }

    internal fun decodeJsonString(token: String): String =
        runCatching {
            val value = Json.parseToJsonElement(token).jsonPrimitive
            require(value.isString)
            requireNotNull(value.contentOrNull)
        }.getOrElse { throw IllegalArgumentException("格式无效", it) }

    internal fun readJsonStringField(scanner: CharScanner, fieldName: String): String {
        val value = readJsonPrimitive(scanner, fieldName)
        require(value.isString) { "字段 $fieldName 无效" }
        return requireNotNull(value.contentOrNull)
    }

    internal fun readJsonPrimitive(scanner: CharScanner, fieldName: String): JsonPrimitive {
        scanner.skipWhitespace()
        val token = if (scanner.peek() == '"'.code) readJsonStringToken(scanner) else readBareToken(scanner)
        val parsed = runCatching { Json.parseToJsonElement(token) }
            .getOrElse { throw IllegalArgumentException("字段 $fieldName 无效", it) }
        return parsed as? JsonPrimitive ?: throw IllegalArgumentException("字段 $fieldName 无效")
    }

    internal fun readJsonStringToken(scanner: CharScanner): String {
        scanner.skipWhitespace()
        require(scanner.read() == '"'.code) { "格式无效" }
        val sb = StringBuilder().append('"')
        var escaped = false
        while (true) {
            val ch = scanner.read()
            require(ch != -1 && sb.length < MAX_TOKEN_CHARS) { "格式无效" }
            sb.append(ch.toChar())
            when {
                escaped -> escaped = false
                ch == '\\'.code -> escaped = true
                ch == '"'.code -> return sb.toString()
                ch < 0x20 -> throw IllegalArgumentException("格式无效")
            }
        }
    }

    internal fun readBareToken(scanner: CharScanner): String {
        val sb = StringBuilder()
        while (true) {
            val ch = scanner.peek()
            if (ch == -1 || ch == ' '.code || ch == '\n'.code || ch == '\r'.code || ch == '\t'.code ||
                ch == ','.code || ch == '}'.code || ch == ']'.code || ch == ':'.code
            ) {
                break
            }
            require(sb.length < MAX_TOKEN_CHARS) { "格式无效" }
            sb.append(scanner.read().toChar())
        }
        require(sb.isNotEmpty()) { "格式无效" }
        return sb.toString()
    }

    internal fun readJsonObjectToken(scanner: CharScanner): String {
        scanner.skipWhitespace()
        require(scanner.read() == '{'.code) { "格式无效" }
        val sb = StringBuilder(256).append('{')
        var depth = 1
        var inString = false
        var escaped = false
        while (depth > 0) {
            val ch = scanner.read()
            require(ch != -1 && sb.length < MAX_TOKEN_CHARS) { "格式无效" }
            sb.append(ch.toChar())
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\'.code -> escaped = true
                    ch == '"'.code -> inString = false
                    ch < 0x20 -> throw IllegalArgumentException("格式无效")
                }
            } else {
                when (ch) {
                    '"'.code -> inString = true
                    '{'.code -> depth++
                    '}'.code -> depth--
                }
            }
        }
        return sb.toString()
    }

    internal fun skipJsonValue(scanner: CharScanner, remainingDepth: Int) {
        require(remainingDepth > 0) { "格式无效" }
        scanner.skipWhitespace()
        when (scanner.peek()) {
            '{'.code -> {
                scanner.read()
                scanner.skipWhitespace()
                if (scanner.peek() == '}'.code) {
                    scanner.read()
                    return
                }
                while (true) {
                    decodeJsonString(readJsonStringToken(scanner))
                    scanner.expect(':')
                    skipJsonValue(scanner, remainingDepth - 1)
                    scanner.skipWhitespace()
                    when (scanner.read()) {
                        ','.code -> continue
                        '}'.code -> return
                        else -> throw IllegalArgumentException("格式无效")
                    }
                }
            }
            '['.code -> {
                scanner.read()
                scanner.skipWhitespace()
                if (scanner.peek() == ']'.code) {
                    scanner.read()
                    return
                }
                while (true) {
                    skipJsonValue(scanner, remainingDepth - 1)
                    scanner.skipWhitespace()
                    when (scanner.read()) {
                        ','.code -> continue
                        ']'.code -> return
                        else -> throw IllegalArgumentException("格式无效")
                    }
                }
            }
            '"'.code -> decodeJsonString(readJsonStringToken(scanner))
            else -> {
                val token = readBareToken(scanner)
                val parsed = runCatching { Json.parseToJsonElement(token) }
                    .getOrElse { throw IllegalArgumentException("格式无效", it) }
                require(parsed is JsonPrimitive) { "格式无效" }
            }
        }
    }

    internal class CharScanner(private val reader: BufferedReader) {
        private var nextChar = -2

        fun peek(): Int {
            if (nextChar == -2) nextChar = reader.read()
            return nextChar
        }

        fun read(): Int {
            val current = peek()
            nextChar = -2
            return current
        }

        fun skipWhitespace() {
            while (true) {
                val ch = peek()
                if (ch == ' '.code || ch == '\n'.code || ch == '\r'.code || ch == '\t'.code) read()
                else return
            }
        }

        fun expect(expected: Char) {
            skipWhitespace()
            require(read() == expected.code) { "格式无效" }
        }

        fun readLine(maxChars: Int): String? {
            val first = read()
            if (first == -1) return null
            val sb = StringBuilder()
            var ch = first
            while (ch != -1 && ch != '\n'.code) {
                if (ch == '\r'.code) {
                    if (peek() == '\n'.code) read()
                    break
                }
                require(sb.length < maxChars) { "格式无效" }
                sb.append(ch.toChar())
                ch = read()
            }
            return sb.toString()
        }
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
