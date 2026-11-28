package com.thrall.band

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.AlarmProtocol
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceMenuProtocolTest {
    @Test
    fun alarmListRoundTripPreservesOtherEntriesAndHolidayBit() {
        val alarms = listOf(
            BandAlarm(2, 6, 45, true, 0x9F, "起床"),
            BandAlarm(4, 22, 30, false, 0, "")
        )
        val encoded = AlarmProtocol.writeRequest(alarms)
        assertArrayEquals(byteArrayOf(0x08, 0x03, 0x01, 0x00), AlarmProtocol.readRequest())
        assertEquals(alarms, AlarmProtocol.parseList(encoded.copyOfRange(2, encoded.size)))
        assertEquals(emptyList<BandAlarm>(), AlarmProtocol.parseList(byteArrayOf(0x81.toByte(), 2, 0x82.toByte(), 0)))
        assertNull(AlarmProtocol.parseList(encoded.copyOfRange(2, encoded.size - 1)))
        val statusOnly = TlvBuilder().putU32BE(0x7F, 108001).toByteArray()
        assertNull(AlarmProtocol.parseList(statusOnly))
        assertEquals(AlarmListRead.EmptyUnconfirmed, AlarmProtocol.readResult(MbbPacket(8, 3, statusOnly, false, 108001)))
        assertEquals(AlarmListRead.Unavailable, AlarmProtocol.readResult(MbbPacket(8, 3, statusOnly, true, 108001)))
        assertEquals(1, AlarmProtocol.nextId(emptyList()))
        assertEquals(5, AlarmProtocol.nextId(alarms))
    }

    @Test
    fun newOptionsUseTheirOwnWriteCommands() {
        assertArrayEquals(byteArrayOf(0x0B, 0x03, 1, 1, 1), SettingProtocol.buildSetDisconnectReminderRequest(true))
        assertArrayEquals(byteArrayOf(0x20, 0x09, 1, 1, 0), HealthProtocol.buildSetAutoStressRequest(false))
        assertArrayEquals(byteArrayOf(0x07, 0x1D, 1, 1, 1, 2, 1, 100), HealthProtocol.buildHeartRateAlertRequest(true, 100))
        assertArrayEquals(byteArrayOf(0x07, 0x22, 1, 1, 0, 2, 1, 0), HealthProtocol.buildHeartRateAlertRequest(false, 0))
        val status = TlvBuilder().putContainer(0x81) { putByte(2, 1) }.toByteArray()
        assertEquals(true, HealthProtocol.parseStressSwitchStatus(status))
    }
}
