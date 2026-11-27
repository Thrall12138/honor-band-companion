package dev.honorband.companion.ble.protocol

import dev.honorband.companion.ble.TlvCodec
import dev.honorband.companion.ble.TlvCursor

data class DailyMotionParsed(
    val totalCalories: Int,
    val steps: Int,
    val distanceMeters: Int,
    val activeMinutes: Int,
    val climbMeters: Int,
    val fieldCount: Int
)

data class MotionSamplePoint(
    val epochMinuteSec: Long,
    val metricCode: String,
    val value: Int,
    val frameIndex: Int
)

data class MotionFrameParsed(
    val index: Int,
    val startTimeSec: Long,
    val itemCount: Int,
    val samples: List<MotionSamplePoint>
)

data class SciSleepSegmentParsed(
    val startEpochSec: Long,
    val durationSec: Int,
    val stageCode: Int
)

data class SciSleepFrameParsed(
    val index: Int,
    val dayTimeSec: Long,
    val breathingScore: Int,
    val sleepScore: Int,
    val continuityScore: Int,
    val startTimeSec: Long,
    val endTimeSec: Long,
    val segments: List<SciSleepSegmentParsed>
)

enum class MotionMetric(val mask: Int, val width: Int) {
    STEPS(0x0002, 2),
    CALORIES(0x0004, 2),
    DISTANCE(0x0008, 2),
    ELEVATION_GAIN(0x0010, 2),
    RESTING_HEART_RATE(0x0020, 1),
    DYNAMIC_HEART_RATE(0x0040, 1),
    BLOOD_OXYGEN(0x0100, 1),
    RESTING_HEART_RATE_V2(0x0200, 1),
    MAX_HEART_RATE(0x0400, 1),
    MIN_HEART_RATE(0x0800, 1),
    ALTITUDE(0x1000, 2)
}

data class HrvSampleParsed(
    val startEpochSec: Long,
    val endEpochSec: Long,
    val algVersion: Int,
    val sdnn: Float,
    val rmssd: Float
)

data class HrvFrameParsed(val index: Int, val entries: List<HrvSampleParsed>)

data class IntensityStateParsed(val startEpochSec: Long, val endEpochSec: Long, val motionType: Int)

object FirmwareCapabilityGate {
    // These command keys returned status 100003 on Milan-B39C 20.1.0.48.
    val unsupportedCommandKeys: Set<Int> = setOf(0x2001, 0x200B, 0x200E, 0x020C, 0x2714)

    fun isSupported(model: String, firmwareVersion: String, serviceId: Int, commandId: Int): Boolean =
        model != "Milan-B39C" || firmwareVersion != "20.1.0.48" ||
            ((serviceId shl 8) or commandId) !in unsupportedCommandKeys
}

object HealthProtocol {
    const val SVC_FITNESS = 0x07
    private const val SVC_RRI = 0x23

    const val CMD_DAILY_SUMMARY = 0x03
    const val CMD_MOTION_COUNT = 0x0A
    const val CMD_MOTION_FRAME = 0x0B
    const val CMD_SCI_SLEEP_COUNT = 0x2B
    const val CMD_SCI_SLEEP_FRAME = 0x2C

    fun buildDailySummaryRequest(): ByteArray = TlvCodec.buildMessage(SVC_FITNESS, CMD_DAILY_SUMMARY) {
        putEmpty(0x01)
    }

    fun parseDailySummary(body: ByteArray): DailyMotionParsed? {
        val root = TlvCursor(body)
        var totalCal = 0
        var chosenSteps = 0
        var chosenDist = 0
        var chosenActive = 0
        var chosenClimb = 0
        var fallbackSteps = 0
        var fallbackDist = 0
        var fallbackActive = 0
        var fallbackClimb = 0
        var foundPrimaryType0 = false
        var fieldsCount = 0

        while (root.next()) {
            if (root.tag != 0x81) continue
            val inner = root.children()
            while (inner.next()) {
                fieldsCount++
                when (inner.tag) {
                    0x02 -> totalCal = inner.asInt()
                    0x83 -> {
                        val rec = inner.children()
                        var recType = -1
                        var steps = 0
                        var cal = 0
                        var dist = 0
                        var active = 0
                        var climb = 0
                        while (rec.next()) {
                            fieldsCount++
                            when (rec.tag) {
                                0x04 -> recType = rec.asInt()
                                0x05 -> steps = rec.asInt()
                                0x06 -> cal = rec.asInt()
                                0x07 -> dist = rec.asInt()
                                0x08 -> active = rec.asInt()
                                0x0A -> climb = rec.asInt()
                            }
                        }
                        if (!rec.valid) return null
                        if (recType == 0 || recType == 1) {
                            if (!foundPrimaryType0 || steps > chosenSteps) {
                                chosenSteps = steps
                                chosenDist = dist
                                chosenActive = active
                                chosenClimb = climb
                                if (totalCal == 0 && cal > 0) totalCal = cal
                                if (recType == 0) foundPrimaryType0 = true
                            }
                        }
                        if (steps > fallbackSteps) fallbackSteps = steps
                        if (dist > fallbackDist) fallbackDist = dist
                        if (active > fallbackActive) fallbackActive = active
                        if (climb > fallbackClimb) fallbackClimb = climb
                    }
                }
            }
            if (!inner.valid) return null
        }
        if (!root.valid || fieldsCount == 0) return null
        return DailyMotionParsed(
            totalCalories = totalCal,
            steps = if (chosenSteps > 0) chosenSteps else fallbackSteps,
            distanceMeters = if (chosenDist > 0) chosenDist else fallbackDist,
            activeMinutes = if (chosenActive > 0) chosenActive else fallbackActive,
            climbMeters = if (chosenClimb > 0) chosenClimb else fallbackClimb,
            fieldCount = fieldsCount
        )
    }

    fun buildMotionCountRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, CMD_MOTION_COUNT) {
            putEmpty(0x01)
            putU32BE(0x03, startSec)
            putU32BE(0x04, endSec)
        }

    fun buildMotionFrameRequest(index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, CMD_MOTION_FRAME) {
            putContainer(0x81) {
                putU16BE(0x02, index)
            }
        }

    fun parseMotionCount(body: ByteArray): Int {
        val root = TlvCursor(body)
        var count = -1
        while (root.next()) {
            if (root.tag == 0x81) {
                val inner = root.children()
                while (inner.next()) {
                    if (inner.tag == 0x02 && inner.len in 1..4) {
                        count = inner.asInt()
                    }
                }
                if (!inner.valid) return -1
            }
        }
        return if (root.valid) count else -1
    }

    fun parseMotionFrame(body: ByteArray): MotionFrameParsed? {
        val root = TlvCursor(body)
        var frameIndex = -1
        var startTimeSec = -1L
        val samples = ArrayList<MotionSamplePoint>()
        var itemCount = 0
        var sawContainer = false

        while (root.next()) {
            if (root.tag != 0x81) continue
            sawContainer = true
            val inner = root.children()
            while (inner.next()) {
                when (inner.tag) {
                    0x02 -> if (inner.len in 1..2) frameIndex = inner.asInt()
                    0x03 -> if (inner.len == 4) startTimeSec = inner.asUInt()
                    0x84 -> {
                        itemCount++
                        var offsetMin = -1
                        var rawSample: ByteArray? = null
                        val itemCursor = inner.children()
                        while (itemCursor.next()) {
                            when (itemCursor.tag) {
                                0x05 -> if (itemCursor.len == 1) offsetMin = itemCursor.asInt()
                                0x06 -> rawSample = itemCursor.copyValue()
                            }
                        }
                        if (!itemCursor.valid) return null
                        if (rawSample != null && startTimeSec >= 0L && offsetMin >= 0) {
                            decodeBitmapSample(
                                sampleBytes = rawSample,
                                epochMinuteSec = startTimeSec + offsetMin * 60L,
                                frameIndex = frameIndex,
                                out = samples
                            )
                        }
                    }
                }
            }
            if (!inner.valid) return null
        }
        if (!root.valid || !sawContainer || frameIndex < 0) return null
        return MotionFrameParsed(frameIndex, startTimeSec, itemCount, samples)
    }

    private fun decodeBitmapSample(
        sampleBytes: ByteArray,
        epochMinuteSec: Long,
        frameIndex: Int,
        out: MutableList<MotionSamplePoint>
    ): Boolean {
        if (sampleBytes.isEmpty()) return false
        var pos = 0
        var flags = sampleBytes[pos++].toInt() and 0xFF
        if ((flags and 0x80) != 0) {
            if (pos >= sampleBytes.size) return false
            flags = flags or ((sampleBytes[pos++].toInt() and 0xFF) shl 8)
        }
        for (metric in MotionMetric.entries) {
            if ((flags and metric.mask) == 0) continue
            if (pos + metric.width > sampleBytes.size) return false
            var value = TlvCodec.readUnsignedBE(sampleBytes, pos, metric.width).toInt()
            if (metric == MotionMetric.ALTITUDE) {
                value = value.toShort().toInt()
            }
            out.add(MotionSamplePoint(epochMinuteSec, metric.name, value, frameIndex))
            pos += metric.width
        }
        return true
    }

    fun buildSciSleepCountRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, CMD_SCI_SLEEP_COUNT) {
            putU32BE(0x02, startSec)
            putU32BE(0x03, endSec)
        }

    fun buildSciSleepFrameRequest(index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, CMD_SCI_SLEEP_FRAME) {
            putU16BE(0x01, index)
        }

    fun parseSciSleepCount(body: ByteArray): Int {
        val root = TlvCursor(body)
        var count = -1
        while (root.next()) {
            if (root.tag == 0x01 && root.len in 1..4) count = root.asInt()
        }
        return if (root.valid) count else -1
    }

    fun parseSciSleepFrame(body: ByteArray): SciSleepFrameParsed? {
        val root = TlvCursor(body)
        var index = -1
        var dayTimeSec = 0L
        var breathScore = 0
        var sleepScore = 0
        var contScore = 0
        var startSec = 0L
        var endSec = 0L
        val rawSegs = ArrayList<Pair<Int, Int>>()

        while (root.next()) {
            when (root.tag) {
                0x01 -> index = root.asInt()
                0x02 -> dayTimeSec = root.asUInt()
                0x03 -> breathScore = root.asInt()
                0x04 -> sleepScore = root.asInt()
                0x05 -> contScore = root.asInt()
                0x06 -> startSec = root.asUInt()
                0x07 -> endSec = root.asUInt()
                0x88 -> {
                    val listCursor = root.children()
                    while (listCursor.next()) {
                        if (listCursor.tag != 0x89) continue
                        val segCursor = listCursor.children()
                        var dur: Int? = null
                        var stage: Int? = null
                        while (segCursor.next()) {
                            when (segCursor.tag) {
                                0x0A -> dur = segCursor.asInt()
                                0x0B -> stage = segCursor.asInt()
                            }
                        }
                        if (!segCursor.valid || dur == null || stage == null) return null
                        rawSegs.add(dur to stage)
                    }
                    if (!listCursor.valid) return null
                }
            }
        }
        if (!root.valid || index < 0) return null
        var cursorSec = startSec
        val segments = rawSegs.map { (dur, stage) ->
            val seg = SciSleepSegmentParsed(cursorSec, dur, stage)
            cursorSec += dur
            seg
        }
        return SciSleepFrameParsed(
            index = index,
            dayTimeSec = dayTimeSec,
            breathingScore = breathScore,
            sleepScore = sleepScore,
            continuityScore = contScore,
            startTimeSec = startSec,
            endTimeSec = endSec,
            segments = segments
        )
    }

    fun buildHrvCountRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_RRI, 0x20) {
            putU32BE(0x01, startSec)
            putU32BE(0x02, endSec)
        }

    fun parseHrvCount(body: ByteArray): Int = readCount(body, 0x03).coerceAtLeast(0)

    fun buildHrvFrameRequest(index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_RRI, 0x21) { putU16BE(0x01, index) }

    fun parseHrvFrame(body: ByteArray): HrvFrameParsed? {
        val root = TlvCursor(body)
        var index = -1
        val entries = mutableListOf<HrvSampleParsed>()
        while (root.next()) {
            when (root.tag) {
                0x01 -> if (root.len in 1..2) index = root.asInt()
                0x82 -> if (!readHrvEntries(root.children(), entries)) return null
            }
        }
        return if (root.valid && index >= 0) HrvFrameParsed(index, entries) else null
    }

    private fun readHrvEntries(cursor: TlvCursor, entries: MutableList<HrvSampleParsed>): Boolean {
        while (cursor.next()) {
            if (cursor.tag != 0x83) continue
            val sample = cursor.children()
            var start = -1L
            var end = -1L
            var algVersion = -1
            var sdnn: Float? = null
            var rmssd: Float? = null
            while (sample.next()) {
                when (sample.tag) {
                    0x04 -> if (sample.len == 4) start = sample.asUInt()
                    0x05 -> if (sample.len == 4) end = sample.asUInt()
                    0x06 -> if (sample.len == 1) algVersion = sample.asInt()
                    0x07 -> if (sample.len == 4) sdnn = sample.asFloatBE()
                    0x08 -> if (sample.len == 4) rmssd = sample.asFloatBE()
                }
            }
            if (!sample.valid) return false
            if (sdnn == null || rmssd == null || !sdnn.isFinite() || !rmssd.isFinite()) continue
            if (start < 0 || end < 0 || algVersion < 0) return false
            entries.add(HrvSampleParsed(start, end, algVersion, sdnn, rmssd))
        }
        return cursor.valid
    }

    fun buildStateFrameIndexRequest(startSec: Long, endSec: Long, frameType: Int = 1): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, 0x1F) {
            putU32BE(0x02, startSec)
            putU32BE(0x03, endSec)
            putU32BE(0x04, frameType.toLong())
        }

    fun parseStateFrameCount(body: ByteArray): Int = readCount(body, 0x01)

    fun buildStateFrameRequest(index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, 0x20) { putU16BE(0x01, index) }

    fun parseStateFrame(body: ByteArray): List<IntensityStateParsed> {
        val root = TlvCursor(body)
        val entries = mutableListOf<IntensityStateParsed>()
        while (root.next()) {
            if (root.tag == 0x82 && !readStateEntries(root.children(), entries, ::parseIntensityState)) {
                return emptyList()
            }
        }
        return if (root.valid) entries else emptyList()
    }

    private fun parseIntensityState(sample: TlvCursor): IntensityStateParsed? {
        var start = -1L
        var end = -1L
        var motionType = -1
        while (sample.next()) {
            when (sample.tag) {
                0x04 -> if (sample.len == 4) start = sample.asUInt()
                0x05 -> if (sample.len == 4) end = sample.asUInt()
                0x06 -> if (sample.len == 1) motionType = sample.asInt()
            }
        }
        return if (sample.valid && start >= 0 && end >= 0 && motionType >= 0) {
            IntensityStateParsed(start, end, motionType)
        } else null
    }

    private fun <T> readStateEntries(
        cursor: TlvCursor,
        entries: MutableList<T>,
        parseEntry: (TlvCursor) -> T?
    ): Boolean {
        while (cursor.next()) {
            if (cursor.tag == 0x83) entries.add(parseEntry(cursor.children()) ?: return false)
        }
        return cursor.valid
    }

    private fun readCount(body: ByteArray, tag: Int): Int {
        val cursor = TlvCursor(body)
        var count = -1
        while (cursor.next()) {
            if (cursor.tag == tag && cursor.len in 1..4) {
                count = cursor.asUInt().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return if (cursor.valid) count else -1
    }

    fun buildEmptyQuery(svc: Int, cmd: Int): ByteArray =
        TlvCodec.buildMessage(svc, cmd) { putEmpty(0x01) }

    fun buildGetActivityRemindRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x06)

    fun buildSetActivityRemindRequest(
        enabled: Boolean,
        intervalMinutes: Int = 60,
        startTime: Int = 0x0800,
        endTime: Int = 0x1500,
        weekdayMask: Int = 0x7F
    ): ByteArray = TlvCodec.buildMessage(SVC_FITNESS, 0x07) {
        putContainer(0x81) {
            putByte(0x02, if (enabled) 1 else 0)
            putByte(0x03, intervalMinutes)
            putU16BE(0x04, startTime)
            putU16BE(0x05, endTime)
            putByte(0x06, weekdayMask)
        }
    }

    fun buildGetHeartRateSwitchStatusRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x2F)

    fun buildGetSpo2SwitchStatusRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x30)

    fun buildGetSleepSwitchStatusRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x31)

    fun buildGetStressSwitchStatusRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x32)

    fun buildSleepModeDataSyncRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x35)

    fun buildGetHolidayDataRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x38)

    fun buildQueryHrvDetectionSwitchStatusRequest(): ByteArray = buildEmptyQuery(SVC_FITNESS, 0x3F)

    fun buildSetHrvDetectionSwitchStatusRequest(enabled: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_FITNESS, 0x40) { putByte(0x01, if (enabled) 1 else 0) }

    fun buildGetHeartStudyInfoRequest(): ByteArray = buildEmptyQuery(SVC_RRI, 0x13)
}
