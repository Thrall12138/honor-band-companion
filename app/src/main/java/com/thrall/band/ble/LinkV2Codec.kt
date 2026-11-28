package com.thrall.band.ble

import java.io.ByteArrayOutputStream

data class MbbPacket(
    val serviceId: Int,
    val commandId: Int,
    val body: ByteArray,
    val isEncrypted: Boolean,
    val errorCode: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MbbPacket) return false
        return serviceId == other.serviceId &&
            commandId == other.commandId &&
            body.contentEquals(other.body) &&
            isEncrypted == other.isEncrypted &&
            errorCode == other.errorCode
    }

    override fun hashCode(): Int {
        var result = serviceId
        result = 31 * result + commandId
        result = 31 * result + body.contentHashCode()
        result = 31 * result + isEncrypted.hashCode()
        result = 31 * result + errorCode.hashCode()
        return result
    }
}

/**
 * Honor Band Link V2 transport codec + CRC-16/XMODEM + stream/slice reassembler.
 */
object LinkV2Codec {
    private const val SOF: Byte = 0x5A
    private const val CTRL_SINGLE = 0x00
    private const val CTRL_FIRST = 0x01
    private const val CTRL_MID = 0x02
    private const val CTRL_LAST = 0x03

    fun crc16Xmodem(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0x0000
        for (i in offset until (offset + length)) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc
    }

    fun pack(mbbMessage: ByteArray, maxFrameSize: Int = 495): List<ByteArray> {
        val safeMaxFrame = maxFrameSize.coerceAtLeast(32)
        if (mbbMessage.size + 6 <= safeMaxFrame) {
            return listOf(packSingleFrame(mbbMessage))
        }
        return packWithSlicing(mbbMessage, safeMaxFrame)
    }

    fun packSingleFrame(mbbMessage: ByteArray): ByteArray {
        val fieldLen = mbbMessage.size + 1
        val out = ByteArray(mbbMessage.size + 6)
        out[0] = SOF
        out[1] = ((fieldLen ushr 8) and 0xFF).toByte()
        out[2] = (fieldLen and 0xFF).toByte()
        out[3] = CTRL_SINGLE.toByte()
        System.arraycopy(mbbMessage, 0, out, 4, mbbMessage.size)
        val crc = crc16Xmodem(out, 0, out.size - 2)
        out[out.size - 2] = ((crc ushr 8) and 0xFF).toByte()
        out[out.size - 1] = (crc and 0xFF).toByte()
        return out
    }

    fun splitAttChunks(frames: List<ByteArray>, attLimit: Int): List<ByteArray> {
        val limit = attLimit.coerceAtLeast(20)
        return buildList {
            for (frame in frames) {
                var offset = 0
                while (offset < frame.size) {
                    val end = offset + minOf(limit, frame.size - offset)
                    add(if (end == frame.size && offset == 0) frame else frame.copyOfRange(offset, end))
                    offset = end
                }
            }
        }
    }

    fun packWithSlicing(mbbMessage: ByteArray, maxFrameSize: Int): List<ByteArray> {
        val maxSlice = (maxFrameSize - 7).coerceAtLeast(16)
        val frames = ArrayList<ByteArray>()
        var pos = 0
        var fsn = 0
        while (pos < mbbMessage.size) {
            val end = (pos + maxSlice).coerceAtMost(mbbMessage.size)
            val sliceLen = end - pos
            val ctrl = when {
                pos == 0 -> CTRL_FIRST
                end >= mbbMessage.size -> CTRL_LAST
                else -> CTRL_MID
            }
            val fieldLen = sliceLen + 2
            val frame = ByteArray(sliceLen + 7)
            frame[0] = SOF
            frame[1] = ((fieldLen ushr 8) and 0xFF).toByte()
            frame[2] = (fieldLen and 0xFF).toByte()
            frame[3] = ctrl.toByte()
            frame[4] = (fsn and 0xFF).toByte()
            System.arraycopy(mbbMessage, pos, frame, 5, sliceLen)
            val crc = crc16Xmodem(frame, 0, frame.size - 2)
            frame[frame.size - 2] = ((crc ushr 8) and 0xFF).toByte()
            frame[frame.size - 1] = (crc and 0xFF).toByte()
            frames.add(frame)
            pos = end
            fsn = (fsn + 1) and 0xFF
        }
        return frames
    }
}

class LinkV2StreamAssembler(
    private val onPacket: (MbbPacket) -> Unit,
    private val onProtocolWarning: (String) -> Unit = {}
) {
    private val rxBuffer = ByteArrayOutputStream()
    private val sliceBuffer = ByteArrayOutputStream()
    private var sliceActive = false
    private var expectedFsn = 0

    fun reset() {
        rxBuffer.reset()
        resetSlices()
    }

    private fun resetSlices() {
        sliceBuffer.reset()
        sliceActive = false
        expectedFsn = 0
    }

    fun feed(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        rxBuffer.write(chunk, 0, chunk.size)
        var bytes = rxBuffer.toByteArray()
        var offset = 0
        while (bytes.size - offset >= 6) {
            if (bytes[offset] != 0x5A.toByte()) {
                offset++
                continue
            }
            val lenField = ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                (bytes[offset + 2].toInt() and 0xFF)
            val totalFrameLen = 3 + lenField + 2
            if (lenField < 2 || totalFrameLen > 4096) {
                offset++
                continue
            }
            if (bytes.size - offset < totalFrameLen) {
                break
            }
            val expectedCrc = ((bytes[offset + totalFrameLen - 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + totalFrameLen - 1].toInt() and 0xFF)
            val actualCrc = LinkV2Codec.crc16Xmodem(bytes, offset, totalFrameLen - 2)
            val ctrl = bytes[offset + 3].toInt() and 0xFF
            if (expectedCrc != actualCrc &&
                !(expectedCrc == 0 && ctrl == 0 && lenField == 6 && isFindPhoneEvent(bytes, offset + 4))
            ) {
                onProtocolWarning("CRC_MISMATCH")
                offset++
                continue
            }
            handleFrame(ctrl, bytes, offset + 4, lenField - 1)
            offset += totalFrameLen
        }
        rxBuffer.reset()
        if (offset < bytes.size) {
            rxBuffer.write(bytes, offset, bytes.size - offset)
        }
    }

    // Band 11 Pro firmware 20.1.0.48 emits the two fixed Find Phone events with a zero CRC field.
    private fun isFindPhoneEvent(bytes: ByteArray, offset: Int): Boolean =
        bytes[offset] == 0x0B.toByte() &&
            bytes[offset + 1] == 0x01.toByte() &&
            bytes[offset + 2] == 0x01.toByte() &&
            bytes[offset + 3] == 0x01.toByte() &&
            (bytes[offset + 4] == 0x01.toByte() || bytes[offset + 4] == 0x02.toByte())

    private fun handleFrame(ctrl: Int, buf: ByteArray, bodyOffset: Int, bodyLen: Int) {
        when (ctrl) {
            0x00 -> {
                if (sliceActive) resetSlices()
                if (bodyLen > 0) {
                    dispatchMessage(buf.copyOfRange(bodyOffset, bodyOffset + bodyLen))
                }
            }
            0x01 -> {
                resetSlices()
                if (bodyLen < 2) {
                    onProtocolWarning("SLICE_SHORT")
                    return
                }
                val fsn = buf[bodyOffset].toInt() and 0xFF
                sliceActive = true
                expectedFsn = (fsn + 1) and 0xFF
                sliceBuffer.write(buf, bodyOffset + 1, bodyLen - 1)
            }
            0x02, 0x03 -> {
                if (!sliceActive || bodyLen < 1) {
                    resetSlices()
                    onProtocolWarning("SLICE_ORPHAN")
                    return
                }
                val fsn = buf[bodyOffset].toInt() and 0xFF
                if (fsn != expectedFsn) {
                    resetSlices()
                    onProtocolWarning("SLICE_FSN_ERR")
                    return
                }
                expectedFsn = (fsn + 1) and 0xFF
                sliceBuffer.write(buf, bodyOffset + 1, bodyLen - 1)
                if (ctrl == 0x03) {
                    val full = sliceBuffer.toByteArray()
                    resetSlices()
                    dispatchMessage(full)
                }
            }
            else -> onProtocolWarning("UNKNOWN_CTRL")
        }
    }

    private fun dispatchMessage(mbb: ByteArray) {
        if (mbb.size < 2) return
        val svc = mbb[0].toInt() and 0xFF
        val cmd = mbb[1].toInt() and 0xFF
        val body = mbb.copyOfRange(2, mbb.size)
        val encrypted = body.size >= 3 &&
            body[0] == 0x7C.toByte() &&
            body[1] == 0x01.toByte() &&
            body[2] == 0x01.toByte()
        val errorCode = if (!encrypted) TlvCodec.readStatus7F(body) else -1L
        onPacket(MbbPacket(svc, cmd, body, encrypted, errorCode))
    }
}
