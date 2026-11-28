package com.thrall.band.ble.protocol

import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

internal const val STRESS_METRIC_CODE = "STRESS"

internal data class StressReading(val epochSec: Long, val score: Int)
internal data class StressFrame(val index: Int, val readings: List<StressReading>)

internal object StressProtocol {
    fun buildIndexRequest(startSec: Long, endSec: Long): ByteArray =
        TlvCodec.buildMessage(0x20, 0x01) {
            putContainer(0x81) {
                putU32BE(0x03, startSec)
                putU32BE(0x04, endSec)
            }
        }

    fun buildFrameRequest(index: Int): ByteArray = TlvCodec.buildMessage(0x20, 0x02) {
        putContainer(0x81) { putU16BE(0x02, index) }
    }

    fun parseIndices(body: ByteArray): List<Int>? {
        val root = payload(body) ?: return null
        var count: Int? = null
        val indices = linkedSetOf<Int>()
        while (root.next()) {
            when (root.tag) {
                0x02 -> if (root.len in 1..2) count = root.asInt()
                0x05 -> if (root.len in 1..2) indices.add(root.asInt())
            }
        }
        if (!root.valid) return null
        val reported = count ?: return null
        // Firmware can return only a count. The vendor reader also supports sequential indices.
        return if (reported == indices.size) indices.toList() else (0 until reported).toList()
    }

    fun parseFrame(body: ByteArray): StressFrame? {
        val root = payload(body) ?: return null
        var index: Int? = null
        val readings = mutableListOf<StressReading>()
        while (root.next()) {
            when (root.tag) {
                0x02 -> if (root.len in 1..2) index = root.asInt()
                0x83 -> {
                    val entry = root.children()
                    var score: Int? = null
                    var timestamp: Long? = null
                    while (entry.next()) {
                        when (entry.tag) {
                            0x04 -> if (entry.len == 2) score = entry.asInt()
                            0x05 -> if (entry.len == 4) timestamp = entry.asUInt()
                        }
                    }
                    if (!entry.valid) return null
                    if (timestamp != null && timestamp > 0 && score != null && score in 1..100) {
                        readings.add(StressReading(timestamp, score))
                    }
                }
            }
        }
        return index?.takeIf { root.valid }?.let { StressFrame(it, readings) }
    }

    private fun payload(body: ByteArray): TlvCursor? {
        val root = TlvCursor(body)
        var wrapped: TlvCursor? = null
        while (root.next()) {
            if (root.tag == 0x81) wrapped = root.children()
        }
        return if (root.valid) wrapped ?: TlvCursor(body) else null
    }
}
