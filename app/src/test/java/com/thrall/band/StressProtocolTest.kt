package com.thrall.band

import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.protocol.StressFileDownloader
import com.thrall.band.ble.protocol.StressFileProtocol
import com.thrall.band.ble.protocol.StressProtocol
import com.thrall.band.ble.protocol.StressReading
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer

class StressProtocolTest {
    @Test
    fun stressHistoryRequestsAndExplicitIndicesMatchTheArchiveFormat() {
        assertArrayEquals(
            byteArrayOf(0x20, 0x01, 0x81.toByte(), 12, 3, 4, 1, 2, 3, 4, 4, 4, 1, 2, 3, 5),
            StressProtocol.buildIndexRequest(0x01020304, 0x01020305)
        )
        assertArrayEquals(
            byteArrayOf(0x20, 0x02, 0x81.toByte(), 4, 2, 2, 0x01, 0x02),
            StressProtocol.buildFrameRequest(0x0102)
        )
        val body = TlvBuilder().putU16BE(0x02, 2).putU16BE(0x05, 3).putU16BE(0x05, 8).toByteArray()
        assertEquals(listOf(3, 8), StressProtocol.parseIndices(body))
        assertEquals(emptyList<Int>(), StressProtocol.parseIndices(TlvBuilder().putU16BE(0x02, 0).toByteArray()))
        val countOnly = TlvBuilder().putContainer(0x81) { putU16BE(0x02, 2) }.toByteArray()
        assertEquals(listOf(0, 1), StressProtocol.parseIndices(countOnly))
        assertNull(StressProtocol.parseIndices(TlvBuilder().putU16BE(0x05, 3).toByteArray()))
    }

    @Test
    fun stressFrameAcceptsActualScoresAndDropsPlaceholderValues() {
        val epoch = 1_790_000_043L
        val body = TlvBuilder().putU16BE(0x02, 9)
            .putContainer(0x83) { putU16BE(0x04, 42); putU32BE(0x05, epoch); putU16BE(0x06, 2) }
            .putContainer(0x83) { putU16BE(0x04, 0); putU32BE(0x05, epoch + 60) }
            .putContainer(0x83) { putU16BE(0x04, 101); putU32BE(0x05, epoch + 120) }
            .toByteArray()
        val frame = requireNotNull(StressProtocol.parseFrame(body))
        assertEquals(9, frame.index)
        assertEquals(listOf(StressReading(epoch, 42)), frame.readings)
        assertEquals(frame, StressProtocol.parseFrame(TlvBuilder().putBytes(0x81, body).toByteArray()))
        assertNull(StressProtocol.parseFrame(body.copyOf(body.size - 1)))
    }

    @Test
    fun stressFileFallbackReassemblesMultipleWindowsAndReadsTheRecordedScore() = runBlocking {
        assertArrayEquals(
            byteArrayOf(0x2C, 4, 1, 1, 7, 2, 4, 0, 0, 6, 0x90.toByte(), 3, 4, 0, 0, 1, 0xD2.toByte()),
            StressFileProtocol.readRange(7, offset = 1680, size = 466)
        )
        val epoch = 1_790_000_043L
        val file = ByteBuffer.allocate(48 + 66)
            .putLong(0, 66)
            .putShort(10, 3)
            .putInt(48, (epoch - 60).toInt())
            .putInt(52, epoch.toInt())
            .put(60, 42)
            .array()
        val transport = StressDownloadTransport(file)
        assertEquals(listOf(StressReading(epoch, 42)), StressFileDownloader(transport).read(epoch - 100, epoch))
        assertEquals(listOf(0, 64), transport.offsets)
        assertArrayEquals(StressFileProtocol.close(7, true), transport.finished)
        assertNull(StressFileProtocol.parseScores(file.copyOf(file.size - 1)))
    }

    private class StressDownloadTransport(private val file: ByteArray) : BandTransport {
        override val incomingPackets = MutableSharedFlow<MbbPacket>(extraBufferCapacity = 8)
        val offsets = mutableListOf<Int>()
        var finished: ByteArray? = null

        override suspend fun ensureConnected() = true

        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket {
            val command = mbbPayload[1].toInt()
            val fields = TlvBuilder()
            when (command) {
                1 -> fields.putByte(3, 7).putU32BE(4, file.size.toLong())
                3 -> fields.putByte(1, 7).putU16BE(3, 32).putU32BE(4, 64)
                else -> error("Unexpected request $command")
            }
            return MbbPacket(0x2C, command, fields.toByteArray(), false, -1)
        }

        override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
            when (mbbPayload[1].toInt()) {
                4 -> {
                    val start = ByteBuffer.wrap(mbbPayload, 7, 4).int
                    val size = ByteBuffer.wrap(mbbPayload, 13, 4).int
                    offsets += start
                    for (relative in (0 until size step 32).reversed()) {
                        val offset = start + relative
                        val length = minOf(32, size - relative)
                        val chunk = ByteBuffer.allocate(6 + length)
                            .put(7).putInt(offset).put((relative / 32).toByte()).put(file, offset, length).array()
                        incomingPackets.emit(MbbPacket(0x2C, 5, chunk, false, -1))
                    }
                }
                6 -> finished = mbbPayload
                else -> error("Unexpected send")
            }
            return true
        }
    }
}
