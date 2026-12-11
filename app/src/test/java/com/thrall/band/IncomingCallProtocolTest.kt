package com.thrall.band

import com.thrall.band.ble.CallAlertStateMachine
import com.thrall.band.ble.CallPushCommand
import com.thrall.band.ble.PhoneCallPhase
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.ScheduleProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingCallProtocolTest {
    @Test
    fun buildsNotificationConfigAndCallLifecyclePayloads() {
        assertEquals(
            "02048106020101030101",
            DailyToolsProtocol.buildNotificationConfig(notificationEnabled = true, incomingCallEnabled = true).toHex()
        )
        assertEquals(
            "02048106020100030101",
            DailyToolsProtocol.buildNotificationConfig(notificationEnabled = false, incomingCallEnabled = true).toHex()
        )
        assertEquals(
            "02048106020101030100",
            DailyToolsProtocol.buildNotificationConfig(notificationEnabled = true, incomingCallEnabled = false).toHex()
        )

        assertEquals(
            "020102010d030100840a8c088d060e01010f0102",
            DailyToolsProtocol.buildCallAnsweredPush().toHex()
        )
        assertEquals(
            "020102010c030100840a8c088d060e01010f0102",
            DailyToolsProtocol.buildCallHangupPush().toHex()
        )
    }

    @Test
    fun buildsIncomingAndMissedCallWithExactTextTypesAndOptionalTag10() {
        val incoming = DailyToolsProtocol.buildIncomingCallPush(name = "Tester", number = "10000", vibrate = true)
        assertEquals(0x02, incoming[0].toInt() and 0xFF)
        assertEquals(0x01, incoming[1].toInt() and 0xFF)
        val top = parseTlvMap(incoming.copyOfRange(2, incoming.size))
        assertEquals(1, top.getValue(0x02).single().toInt() and 0xFF)
        assertEquals(1, top.getValue(0x03).single().toInt() and 0xFF)
        val items = decodeTextItems(top.getValue(0x84))
        assertEquals(2, items.size)
        assertEquals(0x01 to "Tester", items[0])
        assertEquals(0x07 to "10000", items[1])

        val noName = DailyToolsProtocol.buildIncomingCallPush(name = null, number = "10000", vibrate = true)
        val noNameItems = decodeTextItems(parseTlvMap(noName.copyOfRange(2, noName.size)).getValue(0x84))
        assertEquals(listOf(0x01 to null, 0x07 to "10000"), noNameItems)

        val missed = DailyToolsProtocol.buildMissedCallPush(name = "Tester", number = "10000", vibrate = true)
        val missedTop = parseTlvMap(missed.copyOfRange(2, missed.size))
        assertEquals(0x0E, missedTop.getValue(0x02).single().toInt() and 0xFF)
        assertEquals(listOf(0x03 to "Tester", 0x07 to "10000"), decodeTextItems(missedTop.getValue(0x84)))
    }

    @Test
    fun parsesCallControlOperationsQuickSmsAndUnifiedPermissionQueries() {
        val hangupBody = TlvBuilder().putByte(0x01, DailyToolsProtocol.CALL_OP_HANG_UP).toByteArray()
        val muteBody = TlvBuilder().putByte(0x01, DailyToolsProtocol.CALL_OP_MUTE).toByteArray()
        val invalidBody = TlvBuilder().putByte(0x01, 99).toByteArray()
        assertEquals(DailyToolsProtocol.CALL_OP_HANG_UP, DailyToolsProtocol.parseCallOperationReport(hangupBody))
        assertEquals(DailyToolsProtocol.CALL_OP_MUTE, DailyToolsProtocol.parseCallOperationReport(muteBody))
        assertNull(DailyToolsProtocol.parseCallOperationReport(invalidBody))

        val smsBody = TlvBuilder()
            .putByte(0x01, 1)
            .putUtf8(0x02, "10000")
            .putUtf8(0x03, "In a meeting")
            .putUtf8(0x04, "10001")
            .toByteArray()
        val sms = requireNotNull(DailyToolsProtocol.parseQuickSmsRequest(smsBody))
        assertEquals(1, sms.kind)
        assertEquals("10000", sms.number)
        assertEquals("In a meeting", sms.content)
        assertEquals("10001", sms.outgoingNumber)

        val multiPerm = ScheduleProtocol.buildAppPermissionResponse(
            queriedIds = listOf(ScheduleProtocol.PERMISSION_SEND_SMS, ScheduleProtocol.PERMISSION_CALENDAR),
            grantedIds = listOf(ScheduleProtocol.PERMISSION_SEND_SMS)
        )
        assertEquals(0x01, multiPerm[0].toInt() and 0xFF)
        assertEquals(0x38, multiPerm[1].toInt() and 0xFF)
        val permFields = parseTlvMap(multiPerm.copyOfRange(2, multiPerm.size))
        assertArrayEquals(byteArrayOf(0x00, 0x01, 0x00, 0x08), permFields.getValue(0x01))
        assertArrayEquals(byteArrayOf(0x00, 0x01), permFields.getValue(0x02))

        val emptyGrant = ScheduleProtocol.buildAppPermissionResponse(
            queriedIds = listOf(ScheduleProtocol.PERMISSION_SEND_SMS),
            grantedIds = emptyList()
        )
        assertEquals(0, parseTlvMap(emptyGrant.copyOfRange(2, emptyGrant.size)).getValue(0x02).size)
    }

    @Test
    fun callAlertStateMachineTracksAnsweredMissedAndBandRejectedCalls() {
        val machine = CallAlertStateMachine()
        assertEquals(PhoneCallPhase.IDLE, machine.phase)

        // Answered flow: blank ring -> enriched ring -> answered -> hangup (no missed call).
        assertEquals(listOf(CallPushCommand.Incoming(null, null)), machine.onRinging(null, null))
        assertEquals(
            listOf(CallPushCommand.Incoming("Tester", "10000")),
            machine.onRinging("Tester", "10000")
        )
        assertTrue(machine.onRinging("Tester", "10000").isEmpty())
        assertEquals(listOf(CallPushCommand.Answered), machine.onOffhook())
        assertEquals(listOf(CallPushCommand.Hangup), machine.onIdle())

        // Unanswered flow: ring -> idle -> hangup + missed.
        assertEquals(listOf(CallPushCommand.Incoming("Tester", "10000")), machine.onRinging("Tester", "10000"))
        assertEquals(
            listOf(CallPushCommand.Hangup, CallPushCommand.Missed("Tester", "10000")),
            machine.onIdle()
        )

        // Rejected from band: ring -> markRejectedFromBand -> idle -> hangup only.
        assertEquals(listOf(CallPushCommand.Incoming("Tester", "10000")), machine.onRinging("Tester", "10000"))
        machine.markRejectedFromBand()
        assertEquals(listOf(CallPushCommand.Hangup), machine.onIdle())
        assertEquals(PhoneCallPhase.IDLE, machine.phase)
    }

    private fun parseTlvMap(bytes: ByteArray): Map<Int, ByteArray> {
        val map = mutableMapOf<Int, ByteArray>()
        val cursor = TlvCursor(bytes)
        while (cursor.next()) map[cursor.tag] = cursor.copyValue()
        assertTrue(cursor.valid)
        return map
    }

    private fun decodeTextItems(container84: ByteArray): List<Pair<Int, String?>> {
        val c84 = TlvCursor(container84)
        assertTrue(c84.next())
        assertEquals(0x8C, c84.tag)
        val c8c = c84.children()
        val items = mutableListOf<Pair<Int, String?>>()
        while (c8c.next()) {
            assertEquals(0x8D, c8c.tag)
            val fields = parseTlvMap(c8c.copyValue())
            val type = fields.getValue(0x0E).single().toInt() and 0xFF
            val text = fields[0x10]?.toString(Charsets.UTF_8)
            items += type to text
        }
        assertTrue(c8c.valid)
        return items
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
