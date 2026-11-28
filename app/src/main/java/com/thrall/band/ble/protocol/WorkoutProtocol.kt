package com.thrall.band.ble.protocol

import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

data class WorkoutListItemParsed(
    val recordId: Int,
    val index: Int,
    val paceIndex: Int,
    val sectionIndex: Int,
    val bloodOxygenIndex: Int = 0,
    val dataSyncMask: Long = 0L,
    val extraDataMask: Int = 0
)

data class WorkoutSummaryParsed(
    val recordId: Int,
    val sportType: Int,
    val startEpochSec: Long,
    val durationSec: Int,
    val distanceMeters: Int,
    val calories: Int,
    val avgHr: Int,
    val status: Int = 0,
    val endEpochSec: Long = 0L,
    val steps: Long = 0L,
    val speed: Int = 0,
    val totalRiseHeight: Int = 0,
    val sportsLoad: Int = 0,
    val sportsEffect: Int = 0,
    val recoveryTime: Int = 0,
    val highestBloodOxygen: Int = 0,
    val lowestBloodOxygen: Int = 0,
    val maxCadence: Int = 0,
    val avgCadence: Int = 0,
    val midToHighIntensityTime: Int = 0
) {
    // The legacy Int properties retain the original 32-bit wire values.
    val durationSecUnsigned: Long get() = Integer.toUnsignedLong(durationSec)
    val distanceMetersUnsigned: Long get() = Integer.toUnsignedLong(distanceMeters)
    val caloriesUnsigned: Long get() = Integer.toUnsignedLong(calories)
}

data class WorkoutPaceParsed(
    val recordId: Int,
    val distance: Int,
    val unit: Int,
    val pace: Long,
    val pointIndex: Int
)

data class WorkoutSectionDetailParsed(
    val recordId: Int,
    val distance: Int,
    val unit: Int,
    val pace: Long,
    val pointIndex: Int,
    val sectionIndex: Int,
    val sectionNum: Int,
    val swimType: Int = 0,
    val pullTimes: Int = 0,
    val avgSwolf: Int = 0,
    val swimTime: Long = 0L
)

data class WorkoutBloodOxygenPointParsed(val intervalSec: Long, val spo2: Int)

data class RecoveryHeartRateParsed(
    val id: Int,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val oneMinRate: Int,
    val twoMinRate: Int
)

data class RunningPostureParsed(
    val strideCm: Int? = null,
    val touchGroundTimeMs: Int? = null,
    val swingAngle: Int? = null,
    val landingForce: Int? = null,
    val foreFootStep: Int? = null,
    val fullFootStep: Int? = null,
    val backFootStep: Int? = null,
    val flightTime: Int? = null,
    val groundFlightPercent: Int? = null,
    val steppingFrequency: Int? = null
)

data class RunningPostureV2Parsed(
    val valid: Boolean,
    val verticalOscillationMm: Int? = null,
    val contactTimeMs: Int? = null,
    val contactBalance: Int? = null
)

data class WorkoutPointParsed(
    val epochSec: Long,
    val heartRate: Int?,
    val speed: Int?,
    val stepFreq: Int?,
    val calorie: Int?,
    val elevation: Int?,
    val trashFreq: Long?,
    val runningPostureRaw: ByteArray?,
    val swimEff: Int?,
    val jumpSpeed: Int?,
    val fatBurn: Long?,
    val sugarBurn: Long?,
    val runningPostureV2Raw: ByteArray?
)

data class WorkoutDetailFrameParsed(
    val recordId: Int,
    val index: Int,
    val pointNum: Int,
    val frameType: Int,
    val startEpochSec: Long,
    val intervalSec: Int,
    val count: Int,
    val itemLen: Int,
    val sampleBitmap: Int,
    val points: List<WorkoutPointParsed>
)

object WorkoutProtocol {
    const val SVC_WORKOUT = 0x17

    const val CMD_WORKOUT_LIST = 0x07
    const val CMD_WORKOUT_SUMMARY = 0x08
    private const val CMD_WORKOUT_DETAIL = 0x0A
    private const val CMD_WORKOUT_PACE = 0x0C
    private const val CMD_WORKOUT_SECTION_DETAIL = 0x0E
    private const val CMD_WORKOUT_BLOOD_OXYGEN = 0x14
    private const val CMD_RECOVERY_HEART_RATE = 0x18
    private val sampleWidths = intArrayOf(1, 2, 1, 2, 2, 4, 0, 2, 2, 4, 4)
    private val postureWidths = intArrayOf(2, 2, 1, 2, 1, 1, 1, 1, 2, 2)

    fun buildWorkoutListRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_LIST) {
            putContainer(0x81) {
                putU32BE(0x03, startSec)
                putU32BE(0x04, endSec)
            }
        }

    fun parseWorkoutList(body: ByteArray): List<WorkoutListItemParsed> = parseWorkoutListResult(body).orEmpty()

    internal fun parseWorkoutListResult(body: ByteArray): List<WorkoutListItemParsed>? {
        val items = ArrayList<WorkoutListItemParsed>()
        var reportedCount = -1
        val valid = readRecordFields(body) { field ->
            if (field.tag == 0x02 && field.len in 1..2) reportedCount = field.asInt()
            if (field.tag != 0x85) return@readRecordFields
            var id = -1
            var idx = 0
            var paceIdx = 0
            var secIdx = 0
            var bloodOxygenIndex = 0
            var dataSyncMask = 0L
            var extraDataMask = 0
            val item = field.children()
            while (item.next()) {
                when (item.len) {
                    1 -> if (item.tag == 0x0F) extraDataMask = item.asInt()
                    2 -> when (item.tag) {
                        0x06 -> id = item.asInt()
                        0x07 -> idx = item.asInt()
                        0x08 -> paceIdx = item.asInt()
                        0x09 -> secIdx = item.asInt()
                        0x0C -> bloodOxygenIndex = item.asInt()
                    }
                    4 -> if (item.tag == 0x0E) dataSyncMask = item.asUInt()
                }
            }
            if (!item.valid) return null
            if (id >= 0) {
                items.add(WorkoutListItemParsed(
                    id, idx, paceIdx, secIdx, bloodOxygenIndex, dataSyncMask, extraDataMask
                ))
            }
        }
        if (!valid) return null
        // Empty lists on this firmware may carry one placeholder item.
        if (reportedCount == 0) return emptyList()
        if (reportedCount >= 0) return items.takeIf { it.size == reportedCount }
        return items.takeIf { it.isNotEmpty() || TlvCodec.readStatus7F(body) == SettingProtocol.STATUS_SUCCESS }
    }

    fun buildWorkoutSummaryRequest(recordId: Int, useContainer81: Boolean = false): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_SUMMARY) {
            putContainer(if (useContainer81) 0x81 else 0x01) {
                putU16BE(0x02, recordId)
            }
        }

    fun parseWorkoutSummary(recordId: Int, body: ByteArray): WorkoutSummaryParsed? {
        val root = TlvCursor(body)
        var id = recordId
        var status = 0
        var sportType = 0
        var startSec = 0L
        var endSec = 0L
        var durationSec = 0
        var distanceMeters = 0
        var calories = 0
        var steps = 0L
        var speed = 0
        var totalRiseHeight = 0
        var sportsLoad = 0
        var sportsEffect = 0
        var recoveryTime = 0
        var highestBloodOxygen = 0
        var lowestBloodOxygen = 0
        var maxCadence = 0
        var avgCadence = 0
        var midToHighIntensityTime = 0
        var found = false
        while (root.next()) {
            if (root.tag != 0x81) continue
            val inner = root.children()
            while (inner.next()) {
                when (inner.len) {
                    1 -> when (inner.tag) {
                        0x03 -> status = inner.asInt()
                        0x14 -> sportType = inner.asInt()
                        0x3C -> highestBloodOxygen = inner.asInt()
                        0x3D -> lowestBloodOxygen = inner.asInt()
                        else -> continue
                    }
                    2 -> when (inner.tag) {
                        0x02 -> id = inner.asInt()
                        0x0A -> speed = inner.asInt()
                        0x11 -> recoveryTime = inner.asInt()
                        else -> continue
                    }
                    4 -> when (inner.tag) {
                        0x04 -> startSec = inner.asUInt()
                        0x05 -> endSec = inner.asUInt()
                        0x06 -> calories = inner.asInt()
                        0x07 -> distanceMeters = inner.asInt()
                        0x08 -> steps = inner.asUInt()
                        0x09 -> durationSec = inner.asInt()
                        0x0B -> totalRiseHeight = inner.asInt()
                        0x0D -> sportsLoad = inner.asInt()
                        0x0E -> sportsEffect = inner.asInt()
                        0x4B -> maxCadence = inner.asInt()
                        0x4C -> avgCadence = inner.asInt()
                        0x6A -> midToHighIntensityTime = inner.asInt()
                        else -> continue
                    }
                    else -> continue
                }
                found = true
            }
            if (!inner.valid) return null
        }
        return if (root.valid && found) {
            WorkoutSummaryParsed(
                recordId = id,
                sportType = sportType,
                startEpochSec = startSec,
                durationSec = durationSec,
                distanceMeters = distanceMeters,
                calories = calories,
                avgHr = 0,
                status = status,
                endEpochSec = endSec,
                steps = steps,
                speed = speed,
                totalRiseHeight = totalRiseHeight,
                sportsLoad = sportsLoad,
                sportsEffect = sportsEffect,
                recoveryTime = recoveryTime,
                highestBloodOxygen = highestBloodOxygen,
                lowestBloodOxygen = lowestBloodOxygen,
                maxCadence = maxCadence,
                avgCadence = avgCadence,
                midToHighIntensityTime = midToHighIntensityTime
            )
        } else null
    }

    fun buildWorkoutPaceRequest(recordId: Int, paceIndex: Int, paceType: Int = 0): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_PACE) {
            putContainer(0x81) {
                putU16BE(0x02, recordId)
                putU16BE(0x08, paceIndex)
                putByte(0x0A, paceType)
            }
        }

    fun parseWorkoutPace(recordId: Int, body: ByteArray): List<WorkoutPaceParsed> =
        parseWorkoutPaceResult(recordId, body).orEmpty()

    internal fun parseWorkoutPaceResult(
        recordId: Int, body: ByteArray, expectedIndex: Int? = null
    ): List<WorkoutPaceParsed>? {
        val entries = mutableListOf<WorkoutPaceParsed>()
        var receivedId: Int? = null
        var receivedIndex: Int? = null
        val valid = readRecordFields(body) { field ->
            if (field.tag == 0x02 && field.len == 2) receivedId = field.asInt()
            if (field.tag == 0x08 && field.len == 2) receivedIndex = field.asInt()
            if (field.tag != 0x83) return@readRecordFields
            val item = field.children()
            var distance = -1
            var unit = -1
            var pace = -1L
            var pointIndex = -1
            while (item.next()) {
                when (item.tag) {
                    0x04 -> if (item.len == 2) distance = item.asInt()
                    0x05 -> if (item.len == 1) unit = item.asInt()
                    0x06 -> if (item.len == 4) pace = item.asUInt()
                    0x07 -> if (item.len == 2) pointIndex = item.asInt()
                }
            }
            if (!item.valid) return null
            if (distance >= 0 && unit >= 0 && pace >= 0 && pointIndex >= 0) {
                entries.add(WorkoutPaceParsed(recordId, distance, unit, pace, pointIndex))
            }
        }
        if (!valid || (receivedId != null && receivedId != recordId) ||
            (expectedIndex != null && receivedIndex != null && receivedIndex != expectedIndex)) return null
        // A short exercise can have a pace page with only the echoed record and page number.
        val emptyPage = receivedId == recordId && receivedIndex != null
        return entries.takeIf { it.isNotEmpty() || emptyPage || TlvCodec.readStatus7F(body) == SettingProtocol.STATUS_SUCCESS }
    }

    fun buildWorkoutSectionDetailRequest(recordId: Int, sectionIndex: Int): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_SECTION_DETAIL) {
            putContainer(0x81) {
                putU16BE(0x02, recordId)
                putU16BE(0x08, sectionIndex)
            }
        }

    fun parseWorkoutSectionDetail(recordId: Int, body: ByteArray): List<WorkoutSectionDetailParsed> {
        val entries = mutableListOf<WorkoutSectionDetailParsed>()
        val valid = readRecordFields(body) { field ->
            if (field.tag != 0x83) return@readRecordFields
            var distance = -1
            var unit = -1
            var pace = -1L
            var pointIndex = -1
            var sectionIndex = -1
            var sectionNum = -1
            var swimType = 0
            var pullTimes = 0
            var avgSwolf = 0
            var swimTime = 0L
            val item = field.children()
            while (item.next()) {
                when (item.len) {
                    1 -> when (item.tag) {
                        0x05 -> unit = item.asInt()
                        0x0A -> swimType = item.asInt()
                    }
                    2 -> when (item.tag) {
                        0x04 -> distance = item.asInt()
                        0x07 -> pointIndex = item.asInt()
                        0x08 -> sectionIndex = item.asInt()
                        0x09 -> sectionNum = item.asInt()
                        0x0B -> pullTimes = item.asInt()
                        0x0C -> avgSwolf = item.asInt()
                    }
                    4 -> when (item.tag) {
                        0x06 -> pace = item.asUInt()
                        0x0D -> swimTime = item.asUInt()
                    }
                }
            }
            if (!item.valid) return emptyList()
            if (distance >= 0 && unit >= 0 && pace >= 0 && pointIndex >= 0 &&
                sectionIndex >= 0 && sectionNum >= 0
            ) {
                entries.add(WorkoutSectionDetailParsed(
                    recordId, distance, unit, pace, pointIndex, sectionIndex, sectionNum,
                    swimType, pullTimes, avgSwolf, swimTime
                ))
            }
        }
        return if (valid) entries else emptyList()
    }

    fun buildWorkoutBloodOxygenRequest(recordId: Int, index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_BLOOD_OXYGEN) {
            putU16BE(0x01, recordId)
            putU16BE(0x02, index)
        }

    fun parseWorkoutBloodOxygen(body: ByteArray): List<WorkoutBloodOxygenPointParsed> {
        val points = mutableListOf<WorkoutBloodOxygenPointParsed>()
        val valid = readRecordFields(body) { field ->
            if (field.tag in 0x83..0x84 && !readBloodOxygenEntry(field, points)) return emptyList()
        }
        return if (valid) points else emptyList()
    }

    private fun readBloodOxygenEntry(
        entry: TlvCursor,
        points: MutableList<WorkoutBloodOxygenPointParsed>
    ): Boolean {
        var intervalSec = -1L
        var spo2 = -1
        val fields = entry.children()
        while (fields.next()) {
            when (fields.tag) {
                0x05 -> if (fields.len == 4) intervalSec = fields.asUInt()
                0x06 -> if (fields.len == 1) spo2 = fields.asInt()
                0x84 -> if (entry.tag == 0x83 && !readBloodOxygenEntry(fields, points)) return false
            }
        }
        if (!fields.valid) return false
        if (intervalSec >= 0 && spo2 >= 0) points.add(WorkoutBloodOxygenPointParsed(intervalSec, spo2))
        return true
    }

    fun buildRecoveryHeartRateRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_RECOVERY_HEART_RATE) {
            putContainer(0x81) {
                putU32BE(0x02, startSec)
                putU32BE(0x03, endSec)
            }
        }

    fun parseRecoveryHeartRate(body: ByteArray): List<RecoveryHeartRateParsed> =
        parseRecoveryHeartRateResult(body).orEmpty()

    internal fun parseRecoveryHeartRateResult(body: ByteArray): List<RecoveryHeartRateParsed>? {
        val entries = mutableListOf<RecoveryHeartRateParsed>()
        var empty = false
        val valid = readRecordFields(body) { field ->
            if (field.tag == 0x01 && field.len in 1..2 && field.asInt() == 0) empty = true
            if (field.tag != 0x84) return@readRecordFields
            var id = -1
            var startSec = -1L
            var endSec = -1L
            var oneMinRate: Int? = null
            var twoMinRate: Int? = null
            val item = field.children()
            while (item.next()) {
                when (item.tag) {
                    0x05 -> if (item.len == 2) id = item.asInt()
                    0x06 -> if (item.len == 4) startSec = item.asUInt()
                    0x07 -> if (item.len == 4) endSec = item.asUInt()
                    0x08 -> if (item.len == 2) oneMinRate = item.asInt().toShort().toInt()
                    0x09 -> if (item.len == 2) twoMinRate = item.asInt().toShort().toInt()
                }
            }
            if (!item.valid) return null
            if (id >= 0 && startSec >= 0 && endSec >= startSec && oneMinRate != null && twoMinRate != null) {
                entries.add(RecoveryHeartRateParsed(id, startSec, endSec, oneMinRate, twoMinRate))
            } else return null
        }
        return entries.takeIf { valid && (it.isNotEmpty() || empty || TlvCodec.readStatus7F(body) == SettingProtocol.STATUS_SUCCESS) }
    }

    fun buildWorkoutDetailRequest(recordId: Int, index: Int): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_DETAIL) {
            putContainer(0x81) {
                putU16BE(0x02, recordId)
                putU16BE(0x03, index)
            }
        }

    fun parseWorkoutDetail(body: ByteArray): WorkoutDetailFrameParsed? {
        var id = -1
        var index = -1
        var header: ByteArray? = null
        var data: ByteArray? = null
        val valid = readRecordFields(body) { field ->
            when (field.tag) {
                0x02 -> if (field.len == 2) id = field.asInt()
                0x03 -> if (field.len == 2) index = field.asInt()
                0x04 -> if (field.len == 14) header = field.copyValue()
                0x05 -> data = field.copyValue()
            }
        }
        if (!valid || id < 0 || index < 0) return null
        val bytes = header ?: return null
        val pointNum = TlvCodec.readUnsignedBE(bytes, 0, 2).toInt()
        val frameType = TlvCodec.readUnsignedBE(bytes, 2, 2).toInt()
        val startSec = TlvCodec.readUnsignedBE(bytes, 4, 4)
        val intervalSec = bytes[8].toInt() and 0xFF
        val count = TlvCodec.readUnsignedBE(bytes, 9, 2).toInt()
        val itemLen = bytes[11].toInt() and 0xFF
        val bitmap = TlvCodec.readUnsignedBE(bytes, 12, 2).toInt()
        val samples = data ?: if (count == 0) byteArrayOf() else return null
        if ((count > 0 && itemLen == 0) || samples.size != count * itemLen) return null
        val points = List(count) { sampleIndex ->
            val offset = sampleIndex * itemLen
            val epochSec = startSec + sampleIndex * intervalSec.toLong()
            parseWorkoutPoint(samples, offset, offset + itemLen, bitmap, epochSec) ?: return null
        }
        return WorkoutDetailFrameParsed(id, index, pointNum, frameType, startSec, intervalSec,
            count, itemLen, bitmap, points)
    }

    fun parseRunningPosture(raw: ByteArray): RunningPostureParsed? {
        if (raw.size < 2) return null
        val subMask = TlvCodec.readUnsignedBE(raw, 0, 2).toInt()
        val values = arrayOfNulls<Int>(postureWidths.size)
        var offset = 2
        for ((bit, width) in postureWidths.withIndex()) {
            if ((subMask and (1 shl bit)) == 0) continue
            if (width > raw.size - offset) return null
            values[bit] = TlvCodec.readUnsignedBE(raw, offset, width).toInt()
            offset += width
        }
        return RunningPostureParsed(
            strideCm = values[0],
            touchGroundTimeMs = values[1],
            swingAngle = values[2],
            landingForce = values[3],
            foreFootStep = values[4],
            fullFootStep = values[5],
            backFootStep = values[6],
            flightTime = values[7],
            groundFlightPercent = values[8],
            steppingFrequency = values[9]
        )
    }

    fun parseRunningPostureV2(raw: ByteArray): RunningPostureV2Parsed? {
        if (raw.isEmpty()) return null
        val length = raw[0].toInt() and 0xFF
        if (length !in 6..raw.size) return null
        val subMask = TlvCodec.readUnsignedBE(raw, 2, 4).toInt()
        if (length < 6 + Integer.bitCount(subMask and 0x16) * 2) return null

        var offset = 6
        fun readMetric(mask: Int): Int? {
            if ((subMask and mask) == 0) return null
            val value = TlvCodec.readUnsignedBE(raw, offset, 2).toInt()
            offset += 2
            return value
        }
        return RunningPostureV2Parsed(
            valid = raw[1] == 1.toByte(),
            verticalOscillationMm = readMetric(0x02),
            contactTimeMs = readMetric(0x04),
            contactBalance = readMetric(0x10)
        )
    }

    private fun parseWorkoutPoint(
        data: ByteArray,
        start: Int,
        end: Int,
        bitmap: Int,
        epochSec: Long
    ): WorkoutPointParsed? {
        var offset = start
        val values = LongArray(sampleWidths.size) { -1 }
        var posture: ByteArray? = null
        var postureV2: ByteArray? = null
        for ((bit, width) in sampleWidths.withIndex()) {
            if ((bitmap and (1 shl bit)) == 0) continue
            if (bit == 6) {
                val length = postureLength(data, offset, end, bitmap) ?: return null
                posture = data.copyOfRange(offset, offset + length)
                offset += length
            } else {
                if (width > end - offset) return null
                values[bit] = TlvCodec.readUnsignedBE(data, offset, width)
                offset += width
            }
        }
        if ((bitmap and 0x800) != 0) {
            if (offset >= end) return null
            val length = data[offset].toInt() and 0xFF
            if (length !in 1..(end - offset)) return null
            postureV2 = data.copyOfRange(offset, offset + length)
        }
        fun intValue(bit: Int): Int? = values[bit].takeIf { it >= 0 }?.toInt()
        fun longValue(bit: Int): Long? = values[bit].takeIf { it >= 0 }
        return WorkoutPointParsed(
            epochSec, intValue(0), intValue(1), intValue(2), intValue(3), intValue(4),
            longValue(5), posture, intValue(7), intValue(8), longValue(9), longValue(10), postureV2
        )
    }

    private fun postureLength(data: ByteArray, offset: Int, end: Int, bitmap: Int): Int? {
        if (end - offset < 2) return null
        val subMask = TlvCodec.readUnsignedBE(data, offset, 2).toInt()
        var knownLength = 2
        for ((bit, width) in postureWidths.withIndex()) {
            if ((subMask and (1 shl bit)) != 0) knownLength += width
        }
        var suffixLength = 0
        for (bit in 7 until sampleWidths.size) {
            if ((bitmap and (1 shl bit)) != 0) suffixLength += sampleWidths[bit]
        }
        val available = end - offset - suffixLength
        val hasV2 = (bitmap and 0x800) != 0
        val hasUnknownFields = (subMask ushr postureWidths.size) != 0
        // An unknown posture field can be retained when all following fields have fixed widths.
        val length = if (hasUnknownFields && !hasV2) available else knownLength
        if (hasUnknownFields && hasV2) return null
        return length.takeIf { it in knownLength..available }
    }

    private inline fun readRecordFields(body: ByteArray, read: (TlvCursor) -> Unit): Boolean {
        val root = TlvCursor(body)
        while (root.next()) {
            if (root.tag == 0x81) {
                val fields = root.children()
                while (fields.next()) read(fields)
                if (!fields.valid) return false
            } else {
                read(root)
            }
        }
        return root.valid
    }
}

object SportTypeMapper {
    fun label(sportType: Int): String = when (sportType) {
        1 -> "户外跑步"
        2 -> "户外步行"
        3 -> "户外骑行"
        4 -> "登山"
        5 -> "室内跑步"
        6 -> "泳池游泳"
        7 -> "室内单车"
        8 -> "开放水域游泳"
        9 -> "燃脂跑"
        10 -> "耐力跑"
        11 -> "越野跑"
        12 -> "铁人三项"
        13 -> "室内步行"
        14 -> "徒步"
        15 -> "滑雪"
        21 -> "跳绳"
        134 -> "椭圆机"
        135 -> "划船机"
        137 -> "瑜伽"
        140 -> "力量训练"
        255 -> "自由训练"
        else -> "运动 #$sportType"
    }
}
