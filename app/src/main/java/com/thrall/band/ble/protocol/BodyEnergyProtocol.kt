package com.thrall.band.ble.protocol

import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

internal const val BODY_ENERGY_METRIC = "BODY_ENERGY"

internal object BodyEnergyProtocol {
    data class Reading(val time: Long, val score: Int)

    fun countRequest(window: LongRange) = TlvCodec.buildMessage(7, 0x3A) {
        putU32BE(1, window.first)
        putU32BE(2, window.last)
        putEmpty(3)
    }

    fun frameRequest(index: Int) = TlvCodec.buildMessage(7, 0x3B) { putU16BE(1, index) }

    fun count(body: ByteArray): Int {
        val fields = TlvCursor(body)
        var count = -1
        while (fields.next()) if (fields.tag == 3 && fields.len == 2) count = fields.asInt()
        return if (fields.valid) count else -1
    }

    fun readings(body: ByteArray, index: Int): List<Reading>? {
        val fields = TlvCursor(body)
        val rows = mutableListOf<Reading>()
        var returnedIndex: Int? = null
        var hasData = false
        while (fields.next()) {
            when {
                fields.tag == 1 && fields.len == 2 -> returnedIndex = fields.asInt()
                fields.tag == 0x82 -> {
                    hasData = true
                    val entries = fields.children()
                    while (entries.next()) {
                        if (entries.tag != 0x83) continue
                        val row = entries.children()
                        var time = 0L
                        var score = -1
                        while (row.next()) when {
                            row.tag == 4 && row.len == 4 -> time = row.asUInt()
                            row.tag == 9 && row.len == 1 -> score = row.asInt()
                        }
                        if (!row.valid) return null
                        if (time > 0 && score in 0..100) rows.add(Reading(time, score))
                    }
                    if (!entries.valid) return null
                }
            }
        }
        return rows.takeIf { fields.valid && returnedIndex == index && hasData }
    }
}
