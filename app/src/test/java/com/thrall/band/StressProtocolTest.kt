package com.thrall.band

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.protocol.StressProtocol
import com.thrall.band.ble.protocol.StressReading
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
