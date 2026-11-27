package dev.honorband.companion.ble

import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs

data class LinkNegotiationResult(
    val protocolVersion: Int,
    val maxFrameSize: Int,
    val mtuSize: Int,
    val authVersion: Int
)

data class BatteryInfo(
    val percent: Int,
    val chargeState: Int
)

data class SafeDeviceInfo(
    val protocolVersion: String,
    val deviceType: Int,
    val firmwareVersion: String,
    val systemVersion: String,
    val model: String,
    val btModel: String
)

data class BandClockInfo(
    val epochSec: Long,
    val tzByte0: Int,
    val tzByte1: Int
) {
    val offsetMinutes: Int
        get() {
            val negative = (tzByte0 and 0x80) != 0
            val total = (tzByte0 and 0x7F) * 60 + tzByte1
            return if (negative) -total else total
        }
}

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

data class WorkoutListItemParsed(
    val recordId: Int,
    val index: Int,
    val paceIndex: Int,
    val sectionIndex: Int
)

data class WorkoutSummaryParsed(
    val recordId: Int,
    val sportType: Int,
    val startEpochSec: Long,
    val durationSec: Int,
    val distanceMeters: Int,
    val calories: Int,
    val avgHr: Int
)

data class WatchFaceItemParsed(
    val id: Int,
    val version: String,
    val type: Int
)

data class WatchFaceHardwareParams(
    val maxVersion: String,
    val widthPx: Int,
    val heightPx: Int,
    val supportFileType: Int,
    val isSupportSort: Int,
    val productShape: Int,
    val albumSlots: Int,
    val featureByteCount: Int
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

object BandProtocol {
    val VENDOR_SERVICE_UUID: UUID = UUID.fromString("c5f0ad48-cc27-48fd-9f67-8dc8e8f4a9cb")
    val VENDOR_RX_UUID: UUID = UUID.fromString("a563d757-b216-48bc-8a0f-e8dde1f916aa")
    val VENDOR_TX_UUID: UUID = UUID.fromString("2a5fc8bd-3de4-43cb-9449-354bcdeccc70")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val STATUS_SUCCESS = 100000L
    const val STATUS_INVALID_FORMAT_BASE = 100001L
    const val STATUS_UNSUPPORTED = 100003L

    const val SVC_SETTING = 0x01
    const val SVC_FITNESS = 0x07
    const val SVC_WORKOUT = 0x17
    const val SVC_WATCHFACE = 0x27

    const val CMD_LINK_NEGOTIATE = 0x01
    const val CMD_SET_TIME = 0x05
    const val CMD_GET_TIME = 0x06
    const val CMD_DEVICE_INFO = 0x07
    const val CMD_BATTERY_INFO = 0x08
    const val CMD_SCREEN_AUTO_LIGHT_GET = 0x43
    const val CMD_FIND_BAND = 0x46

    const val CMD_DAILY_SUMMARY = 0x03
    const val CMD_MOTION_COUNT = 0x0A
    const val CMD_MOTION_FRAME = 0x0B
    const val CMD_SCI_SLEEP_COUNT = 0x2B
    const val CMD_SCI_SLEEP_FRAME = 0x2C

    const val CMD_WORKOUT_LIST = 0x07
    const val CMD_WORKOUT_SUMMARY = 0x08

    const val CMD_WATCHFACE_PARAMS = 0x01
    const val CMD_WATCHFACE_LIST = 0x02

    fun buildLinkNegotiate(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_LINK_NEGOTIATE) {
        putEmpty(0x01)
        putEmpty(0x02)
        putEmpty(0x03)
        putEmpty(0x04)
        putBytes(0x7B, byteArrayOf(0x01, 0x00))
    }

    fun parseLinkNegotiate(body: ByteArray): LinkNegotiationResult? {
        val c = TlvCursor(body)
        var proto = 2
        var maxFrame = 495
        var mtu = 495
        var authVer = -1
        while (c.next()) {
            when (c.tag) {
                0x01 -> proto = c.asInt()
                0x02 -> maxFrame = c.asInt().coerceIn(64, 2048)
                0x03 -> mtu = c.asInt().coerceIn(23, 2048)
                0x05 -> if (c.len >= 1) authVer = c.copyValue()[0].toInt() and 0xFF
            }
        }
        return if (c.valid) LinkNegotiationResult(proto, maxFrame, mtu, authVer) else null
    }

    fun buildBatteryRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_BATTERY_INFO) {
        putEmpty(0x01)
        putEmpty(0x03)
    }

    fun parseBatteryReply(body: ByteArray): BatteryInfo? {
        val c = TlvCursor(body)
        var percent = -1
        var chargeState = 0
        while (c.next()) {
            when (c.tag) {
                0x01 -> if (c.len in 1..2) percent = c.asInt().coerceIn(0, 100)
                0x03 -> if (c.len >= 1) chargeState = c.asInt()
                0x83 -> {
                    val inner = c.children()
                    while (inner.next()) {
                        if (inner.tag == 0x03 || inner.tag == 0x04) {
                            chargeState = inner.asInt()
                        }
                    }
                }
            }
        }
        return if (c.valid && percent >= 0) BatteryInfo(percent, chargeState) else null
    }

    /**
     * Queries ONLY safe metadata (model, firmware/protocol versions). Never queries MAC/IMEI/SN/UDID.
     */
    fun buildSafeDeviceInfoRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_DEVICE_INFO) {
        putEmpty(0x01)
        putEmpty(0x02)
        putEmpty(0x03)
        putEmpty(0x07)
        putEmpty(0x0A)
        putEmpty(0x16)
    }

    fun parseSafeDeviceInfo(body: ByteArray): SafeDeviceInfo? {
        val c = TlvCursor(body)
        var proto = ""
        var devType = 0
        var fw = ""
        var sysVer = ""
        var model = ""
        var btModel = ""
        while (c.next()) {
            when (c.tag) {
                0x01 -> {
                    val raw = c.copyValue()
                    proto = if (raw.size == 2 && ((raw[0].toInt() and 0xF0) == 0 && (raw[1].toInt() and 0xF0) == 0)) {
                        "${raw[0].toInt() and 0xFF}.${raw[1].toInt() and 0xFF}"
                    } else {
                        c.asUtf8().trim()
                    }
                }
                0x02 -> if (c.len in 1..4) devType = c.asInt()
                0x03 -> fw = c.asUtf8().trim()
                0x07 -> sysVer = c.asUtf8().trim()
                0x0A -> model = c.asUtf8().trim()
                0x16 -> btModel = c.asUtf8().trim()
            }
        }
        return if (c.valid && (sysVer.isNotEmpty() || fw.isNotEmpty() || model.isNotEmpty())) {
            SafeDeviceInfo(proto, devType, fw, sysVer, model, btModel)
        } else null
    }

    fun buildGetTimeClockRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_GET_TIME) {
        putEmpty(0x01)
        putEmpty(0x02)
    }

    fun parseGetTimeClock(body: ByteArray): BandClockInfo? {
        val c = TlvCursor(body)
        var epoch = -1L
        var tz0 = 0x08
        var tz1 = 0x00
        while (c.next()) {
            when (c.tag) {
                0x01 -> if (c.len in 1..4) epoch = c.asUInt()
                0x02 -> if (c.len >= 2) {
                    val v = c.copyValue()
                    tz0 = v[0].toInt() and 0xFF
                    tz1 = v[1].toInt() and 0xFF
                }
            }
        }
        return if (c.valid && epoch >= 0L) BandClockInfo(epoch, tz0, tz1) else null
    }

    fun encodeTimezoneBytes(epochMillis: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): Pair<Int, Int> {
        val offsetMinutes = tz.getOffset(epochMillis) / 60_000
        val signBit = if (offsetMinutes < 0) 0x80 else 0x00
        val absMinutes = abs(offsetMinutes)
        val hours = (absMinutes / 60) and 0x7F
        val mins = absMinutes % 60
        return (signBit or hours) to mins
    }

    fun buildSetTimeClockRequest(
        epochSec: Long = System.currentTimeMillis() / 1000L,
        tzBytes: Pair<Int, Int> = encodeTimezoneBytes()
    ): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_SET_TIME) {
        putU32BE(0x01, epochSec)
        putBytes(0x02, byteArrayOf((tzBytes.first and 0xFF).toByte(), (tzBytes.second and 0xFF).toByte()))
    }

    fun buildGetScreenAutoLightRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_SCREEN_AUTO_LIGHT_GET) {
        putByte(0x01, 0x00)
    }

    fun buildFindBandRequest(ring: Boolean): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_FIND_BAND) {
        putByte(0x01, if (ring) 0x01 else 0x00)
    }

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

    fun buildWorkoutListRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_LIST) {
            putContainer(0x81) {
                putU32BE(0x03, startSec)
                putU32BE(0x04, endSec)
            }
        }

    fun parseWorkoutList(body: ByteArray): List<WorkoutListItemParsed> {
        val root = TlvCursor(body)
        val items = ArrayList<WorkoutListItemParsed>()
        while (root.next()) {
            if (root.tag != 0x81) continue
            val inner = root.children()
            while (inner.next()) {
                if (inner.tag != 0x85) continue
                var id = -1
                var idx = 0
                var paceIdx = 0
                var secIdx = 0
                val item = inner.children()
                while (item.next()) {
                    when (item.tag) {
                        0x06 -> id = item.asInt()
                        0x07 -> idx = item.asInt()
                        0x08 -> paceIdx = item.asInt()
                        0x09 -> secIdx = item.asInt()
                    }
                }
                if (id >= 0) items.add(WorkoutListItemParsed(id, idx, paceIdx, secIdx))
            }
        }
        return items
    }

    fun buildWorkoutSummaryRequest(recordId: Int, useContainer81: Boolean = false): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_SUMMARY) {
            putContainer(if (useContainer81) 0x81 else 0x01) {
                putU16BE(0x02, recordId)
            }
        }

    fun parseWorkoutSummary(recordId: Int, body: ByteArray): WorkoutSummaryParsed? {
        val root = TlvCursor(body)
        var sportType = 0
        var startSec = 0L
        var durationSec = 0
        var distanceMeters = 0
        var calories = 0
        var avgHr = 0
        var found = false
        while (root.next()) {
            if (root.tag != 0x81) continue
            found = true
            val inner = root.children()
            while (inner.next()) {
                when (inner.tag) {
                    0x03 -> startSec = inner.asUInt()
                    0x05 -> durationSec = inner.asInt()
                    0x06 -> sportType = inner.asInt()
                    0x07 -> distanceMeters = inner.asInt()
                    0x08 -> calories = inner.asInt()
                    0x0B -> avgHr = inner.asInt()
                }
            }
        }
        return if (root.valid && found) {
            WorkoutSummaryParsed(recordId, sportType, startSec, durationSec, distanceMeters, calories, avgHr)
        } else null
    }

    fun buildWatchFaceParamsRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, CMD_WATCHFACE_PARAMS) {
            putEmpty(0x01)
            putEmpty(0x02)
            putEmpty(0x03)
            putEmpty(0x04)
            putEmpty(0x05)
            putEmpty(0x12)
            putEmpty(0x13)
            putEmpty(0x14)
            putEmpty(0x95)
            putEmpty(0x96)
        }

    fun parseWatchFaceParams(body: ByteArray): WatchFaceHardwareParams? {
        val root = TlvCursor(body)
        var maxVer = ""
        var width = 0
        var height = 0
        var supportType = 0
        var supportSort = 0
        var shape = 0
        var albumSlots = 0
        var featureBytesLen = 0
        while (root.next()) {
            when (root.tag) {
                0x01 -> maxVer = root.asUtf8()
                0x02 -> width = root.asInt()
                0x03 -> height = root.asInt()
                0x04 -> supportType = root.asInt()
                0x05 -> supportSort = root.asInt()
                0x12 -> shape = root.asInt()
                0x13 -> featureBytesLen = root.len
                0x14 -> albumSlots = root.copyValue().sumOf { it.toInt() and 0xFF }
            }
        }
        return if (root.valid && (width > 0 || height > 0)) {
            WatchFaceHardwareParams(maxVer, width, height, supportType, supportSort, shape, albumSlots, featureBytesLen)
        } else null
    }

    fun buildWatchFaceListRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, CMD_WATCHFACE_LIST) {
            putEmpty(0x81)
            putByte(0x06, 0x01)
        }

    fun parseWatchFaceList(body: ByteArray): List<WatchFaceItemParsed> {
        val root = TlvCursor(body)
        val out = ArrayList<WatchFaceItemParsed>()
        while (root.next()) {
            if (root.tag != 0x81) continue
            val list = root.children()
            while (list.next()) {
                if (list.tag != 0x82) continue
                var id = -1
                var version = ""
                var type = 0
                val item = list.children()
                while (item.next()) {
                    when (item.tag) {
                        0x03 -> id = item.asInt()
                        0x04 -> version = item.asUtf8()
                        0x05 -> type = item.asInt()
                    }
                }
                if (id >= 0) out.add(WatchFaceItemParsed(id, version, type))
            }
        }
        return out
    }
}
