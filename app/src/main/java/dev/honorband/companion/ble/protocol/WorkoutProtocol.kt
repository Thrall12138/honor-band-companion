package dev.honorband.companion.ble.protocol

import dev.honorband.companion.ble.TlvCodec
import dev.honorband.companion.ble.TlvCursor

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
    val avgHr: Int,
    val status: Int = 0,
    val endEpochSec: Long = 0L,
    val steps: Long = 0L,
    val speed: Int = 0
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
    private val sampleWidths = intArrayOf(1, 2, 1, 2, 2, 4, 0, 2, 2, 4, 4)
    private val postureWidths = intArrayOf(2, 2, 1, 2, 1, 1, 1, 1, 2, 2)

    fun buildWorkoutListRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(SVC_WORKOUT, CMD_WORKOUT_LIST) {
            putContainer(0x81) {
                putU32BE(0x03, startSec)
                putU32BE(0x04, endSec)
            }
        }

    fun parseWorkoutList(body: ByteArray): List<WorkoutListItemParsed> {
        val items = ArrayList<WorkoutListItemParsed>()
        var reportedCount = -1
        val valid = readRecordFields(body) { field ->
            if (field.tag == 0x02 && field.len in 1..2) reportedCount = field.asInt()
            if (field.tag != 0x85) return@readRecordFields
            var id = -1
            var idx = 0
            var paceIdx = 0
            var secIdx = 0
            val item = field.children()
            while (item.next()) {
                if (item.len != 2) continue
                when (item.tag) {
                    0x06 -> id = item.asInt()
                    0x07 -> idx = item.asInt()
                    0x08 -> paceIdx = item.asInt()
                    0x09 -> secIdx = item.asInt()
                }
            }
            if (!item.valid) return emptyList()
            if (id >= 0) items.add(WorkoutListItemParsed(id, idx, paceIdx, secIdx))
        }
        return if (valid && reportedCount != 0) items else emptyList()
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
        var found = false
        while (root.next()) {
            if (root.tag != 0x81) continue
            val inner = root.children()
            while (inner.next()) {
                when (inner.len) {
                    1 -> when (inner.tag) {
                        0x03 -> status = inner.asInt()
                        0x14 -> sportType = inner.asInt()
                        else -> continue
                    }
                    2 -> when (inner.tag) {
                        0x02 -> id = inner.asInt()
                        0x0A -> speed = inner.asInt()
                        else -> continue
                    }
                    4 -> when (inner.tag) {
                        0x04 -> startSec = inner.asUInt()
                        0x05 -> endSec = inner.asUInt()
                        0x06 -> calories = inner.asInt()
                        0x07 -> distanceMeters = inner.asInt()
                        0x08 -> steps = inner.asUInt()
                        0x09 -> durationSec = inner.asInt()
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
                speed = speed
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

    fun parseWorkoutPace(recordId: Int, body: ByteArray): List<WorkoutPaceParsed> {
        val entries = mutableListOf<WorkoutPaceParsed>()
        val valid = readRecordFields(body) { field ->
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
            if (!item.valid) return emptyList()
            if (distance >= 0 && unit >= 0 && pace >= 0 && pointIndex >= 0) {
                entries.add(WorkoutPaceParsed(recordId, distance, unit, pace, pointIndex))
            }
        }
        return if (valid) entries else emptyList()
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
