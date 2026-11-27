package com.thrall.band.ble

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Honor MBB TLV reader/writer (big-endian 7-bit continuation varint lengths).
 */
class TlvCursor(
    private val data: ByteArray,
    start: Int = 0,
    private val end: Int = data.size
) {
    private var nextPos: Int = start
    var valid: Boolean = true
        private set
    var tag: Int = 0
        private set
    var len: Int = 0
        private set
    var valuePos: Int = 0
        private set

    fun next(): Boolean {
        if (!valid || nextPos >= end) return false
        tag = data[nextPos++].toInt() and 0xFF
        var parsedLen = 0
        for (i in 0 until 5) {
            if (nextPos >= end) break
            val b = data[nextPos++].toInt() and 0xFF
            if (parsedLen > (Int.MAX_VALUE ushr 7)) break
            parsedLen = (parsedLen shl 7) or (b and 0x7F)
            if ((b and 0x80) != 0) continue
            if (parsedLen > end - nextPos) break
            len = parsedLen
            valuePos = nextPos
            nextPos += parsedLen
            return true
        }
        valid = false
        return false
    }

    fun children(): TlvCursor = TlvCursor(data, valuePos, valuePos + len)

    fun copyValue(): ByteArray = data.copyOfRange(valuePos, valuePos + len)

    fun asUInt(): Long = TlvCodec.readUnsignedBE(data, valuePos, len)

    fun asInt(): Int = TlvCodec.readUnsignedBE(data, valuePos, len).toInt()

    fun asSignedByte(): Int = if (len >= 1) data[valuePos].toInt() else 0

    fun asFloatBE(): Float =
        if (len == 4) java.lang.Float.intBitsToFloat(asInt()) else Float.NaN

    fun asFloatLE(): Float {
        if (len != 4) return Float.NaN
        val bits = (data[valuePos].toInt() and 0xFF) or
            ((data[valuePos + 1].toInt() and 0xFF) shl 8) or
            ((data[valuePos + 2].toInt() and 0xFF) shl 16) or
            ((data[valuePos + 3].toInt() and 0xFF) shl 24)
        return java.lang.Float.intBitsToFloat(bits)
    }

    fun asUtf8(): String = String(data, valuePos, len, StandardCharsets.UTF_8)
}

class TlvBuilder {
    private val out = ByteArrayOutputStream()

    fun putEmpty(tag: Int): TlvBuilder = apply {
        out.write(tag and 0xFF)
        out.write(0)
    }

    fun putByte(tag: Int, value: Int): TlvBuilder = apply {
        out.write(tag and 0xFF)
        out.write(1)
        out.write(value and 0xFF)
    }

    fun putI8(tag: Int, value: Int): TlvBuilder = putByte(tag, value)

    fun putFloatBE(tag: Int, value: Float): TlvBuilder =
        putU32BE(tag, value.toRawBits().toLong())

    fun putFloatLE(tag: Int, value: Float): TlvBuilder = apply {
        val bits = value.toRawBits()
        out.write(tag and 0xFF)
        out.write(4)
        out.write(bits and 0xFF)
        out.write((bits ushr 8) and 0xFF)
        out.write((bits ushr 16) and 0xFF)
        out.write((bits ushr 24) and 0xFF)
    }

    fun putUtf8(tag: Int, value: String): TlvBuilder =
        putBytes(tag, value.toByteArray(StandardCharsets.UTF_8))

    fun putU16BE(tag: Int, value: Int): TlvBuilder = apply {
        out.write(tag and 0xFF)
        out.write(2)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    fun putU32BE(tag: Int, value: Long): TlvBuilder = apply {
        out.write(tag and 0xFF)
        out.write(4)
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    fun putBytes(tag: Int, bytes: ByteArray): TlvBuilder = apply {
        out.write(tag and 0xFF)
        writeVarLen(bytes.size)
        out.write(bytes)
    }

    fun putContainer(tag: Int, block: TlvBuilder.() -> Unit): TlvBuilder = apply {
        val child = TlvBuilder().apply(block).toByteArray()
        putBytes(tag, child)
    }

    private fun writeVarLen(length: Int) {
        if (length < 0x80) {
            out.write(length)
            return
        }
        val stack = IntArray(5)
        var count = 0
        var v = length
        while (v > 0) {
            stack[count++] = v and 0x7F
            v = v ushr 7
        }
        for (i in count - 1 downTo 0) {
            val b = if (i > 0) (stack[i] or 0x80) else stack[i]
            out.write(b)
        }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

object TlvCodec {
    fun buildMessage(serviceId: Int, commandId: Int, block: TlvBuilder.() -> Unit): ByteArray {
        val tlv = TlvBuilder().apply(block).toByteArray()
        val msg = ByteArray(2 + tlv.size)
        msg[0] = (serviceId and 0xFF).toByte()
        msg[1] = (commandId and 0xFF).toByte()
        System.arraycopy(tlv, 0, msg, 2, tlv.size)
        return msg
    }

    fun readUnsignedBE(buf: ByteArray, offset: Int, length: Int): Long {
        if (length <= 0 || length > 8 || offset < 0 || offset + length > buf.size) return -1L
        var result = 0L
        for (i in 0 until length) {
            result = (result shl 8) or (buf[offset + i].toLong() and 0xFFL)
        }
        return result
    }

    fun readStatus7F(body: ByteArray): Long {
        val cursor = TlvCursor(body)
        while (cursor.next()) {
            if (cursor.tag == 0x7F) {
                return cursor.asUInt()
            }
            if (cursor.tag == 0x81) {
                val inner = cursor.children()
                while (inner.next()) {
                    if (inner.tag == 0x7F) return inner.asUInt()
                }
            }
        }
        return -1L
    }
}
