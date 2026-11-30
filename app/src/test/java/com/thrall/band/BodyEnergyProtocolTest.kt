package com.thrall.band

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.protocol.BodyEnergyProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BodyEnergyProtocolTest {
    @Test
    fun bodyEnergyKeepsZeroScoresAndReadsOnlyRealTimestampedValues() {
        val count = TlvBuilder().putU16BE(3, 2).toByteArray()
        assertEquals(2, BodyEnergyProtocol.count(count))
        assertArrayEquals(byteArrayOf(7, 0x3B, 1, 2, 0, 1), BodyEnergyProtocol.frameRequest(1))
        val data = TlvBuilder().putU16BE(1, 1).putContainer(0x82) {
            putContainer(0x83) { putU32BE(4, 1000); putByte(9, 73) }
            putContainer(0x83) { putU32BE(4, 2000); putByte(9, 0) }
            putContainer(0x83) { putU32BE(4, 3000); putByte(9, 255) }
        }.toByteArray()
        assertEquals(listOf(BodyEnergyProtocol.Reading(1000, 73), BodyEnergyProtocol.Reading(2000, 0)),
            BodyEnergyProtocol.readings(data, 1))
        assertNull(BodyEnergyProtocol.readings(data, 0))
        assertNull(BodyEnergyProtocol.readings(data.copyOf(data.size - 1), 1))
    }
}
