package com.thrall.band

import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.DailyScheduleSummary
import com.thrall.band.ble.protocol.ScheduleProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.calendar.CalendarScheduleBuilder
import com.thrall.band.calendar.CalendarScheduleEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ScheduleSyncProtocolTest {
    @Test
    fun buildsExactVCalendarAndComputesDeterministicSha256() {
        val emptySummary = CalendarScheduleBuilder.buildDailyScheduleSummary(LocalDate.of(2026, 12, 8), emptyList())
        assertEquals("20261208", emptySummary.date)
        assertEquals(0, emptySummary.eventCount)
        assertEquals(0, emptySummary.icsBytes.size)
        assertEquals(0, emptySummary.sha256.size)

        val event = CalendarScheduleEvent(
            eventId = 42L,
            title = "Team Sync\nRoom A",
            location = "Building 1",
            dtStartMillis = Instant.parse("2026-12-08T02:00:00Z").toEpochMilli(),
            dtEndMillis = Instant.parse("2026-12-08T03:00:00Z").toEpochMilli(),
            allDay = false,
            conflictTag = 1,
            reminderMinutes = listOf(15, 0, -5)
        )
        val summary = CalendarScheduleBuilder.buildDailyScheduleSummary(LocalDate.of(2026, 12, 8), listOf(event))
        val text = summary.icsBytes.decodeToString()
        val expected = listOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "BEGIN:VEVENT",
            "SUMMARY:Team Sync\r\n Room A",
            "EVENTID:42",
            "DTSTART:20261208T020000Z",
            "DTEND:20261208T030000Z",
            "LOCATION:Building 1",
            "PRIORITY:1",
            "BEGIN:VALARM",
            "ACTION:AUDIO",
            "TRIGGER:-15M",
            "TRIGGER:P",
            "TRIGGER:+5M",
            "END:VALARM",
            "END:VEVENT",
            "END:VCALENDAR"
        ).joinToString("\n")
        assertEquals(expected, text)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(summary.icsBytes), summary.sha256)
    }

    @Test
    fun allDayEventsMatchUtcDateOnlyInNonUtcTimezones() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val begin = Instant.parse("2026-12-08T00:00:00Z").toEpochMilli()
        val end = Instant.parse("2026-12-09T00:00:00Z").toEpochMilli()

        assertFalse(CalendarScheduleBuilder.eventMatchesDate(begin, end, allDay = true, LocalDate.of(2026, 12, 7), shanghai))
        assertTrue(CalendarScheduleBuilder.eventMatchesDate(begin, end, allDay = true, LocalDate.of(2026, 12, 8), shanghai))
        assertFalse(CalendarScheduleBuilder.eventMatchesDate(begin, end, allDay = true, LocalDate.of(2026, 12, 9), shanghai))

        val allDayEvent = CalendarScheduleEvent(7L, "Holiday", null, begin, end, allDay = true)
        val ics = CalendarScheduleBuilder.buildIcsBytes(listOf(allDayEvent)).decodeToString()
        assertTrue(ics.contains("DTSTART;VALUE=DATE:20261208\n"))
        assertTrue(ics.contains("DTEND;VALUE=DATE:20261209\n"))
    }

    @Test
    fun resolvesSevenDayIndicesAndSchedulePackets() {
        val today = LocalDate.of(2026, 12, 8)
        assertEquals(0 to today, CalendarScheduleBuilder.resolveScheduleDayIndex("20261208.ics", today))
        assertEquals(6 to today.plusDays(6), CalendarScheduleBuilder.resolveScheduleDayIndex("20261214.ics", today))
        assertEquals(3 to today.plusDays(3), CalendarScheduleBuilder.resolveScheduleDayIndex("HonorCalendarSchedule3.ics", today))
        assertNull(CalendarScheduleBuilder.resolveScheduleDayIndex("20261207.ics", today))
        assertNull(CalendarScheduleBuilder.resolveScheduleDayIndex("20261215.ics", today))

        val day0 = CalendarScheduleBuilder.buildDailyScheduleSummary(
            today,
            listOf(CalendarScheduleEvent(1L, "Event", null, 1_796_700_000_000L, 1_796_703_600_000L, false))
        )
        val day1 = DailyScheduleSummary("20261209", 0)
        val indexPacket = ScheduleProtocol.buildScheduleIndexUpdate(listOf(day0, day1))
        assertEquals(0x01, indexPacket[0].toInt() and 0xFF)
        assertEquals(0xA7.toByte(), indexPacket[1])

        val cursor = TlvCursor(indexPacket.copyOfRange(2, indexPacket.size))
        assertTrue(cursor.next())
        assertEquals(0x81, cursor.tag)
        val inner = cursor.children()
        val entries = mutableListOf<Map<Int, ByteArray>>()
        while (inner.next()) {
            assertEquals(0x82, inner.tag)
            val fields = mutableMapOf<Int, ByteArray>()
            val fieldCursor = inner.children()
            while (fieldCursor.next()) fields[fieldCursor.tag] = fieldCursor.copyValue()
            assertTrue(fieldCursor.valid)
            entries += fields
        }
        assertEquals(2, entries.size)
        assertEquals("20261208", entries[0].getValue(3).decodeToString())
        assertEquals(32, entries[0].getValue(5).size)
        assertEquals("20261209", entries[1].getValue(3).decodeToString())
        assertEquals(0, entries[1].getValue(5).size)

        val permQuery = MbbPacket(1, 0x38, TlvBuilder().putU16BE(1, ScheduleProtocol.PERMISSION_CALENDAR).toByteArray(), false, -1)
        assertEquals(listOf(8), ScheduleProtocol.parseAppPermissionQuery(permQuery))
        val grantedReply = ScheduleProtocol.buildSchedulePermissionResponse(true)
        assertEquals(listOf<Byte>(1, 2, 0, 8, 2, 2, 0, 8), grantedReply.drop(2))
        val deniedReply = ScheduleProtocol.buildSchedulePermissionResponse(false)
        assertEquals(listOf<Byte>(1, 2, 0, 8, 2, 0), deniedReply.drop(2))

        val dayQuery = MbbPacket(1, 0xA6, TlvBuilder().putUtf8(1, "20261208").toByteArray(), false, -1)
        assertEquals("20261208", ScheduleProtocol.parseScheduleQuery(dayQuery))

        val fileReq = MbbPacket(
            0x28, 0x01,
            TlvBuilder().putUtf8(1, "20261208.ics").putByte(2, CommonUploadEngine.FILE_TYPE_SCHEDULE).toByteArray(),
            false, -1
        )
        assertEquals("20261208.ics", ScheduleProtocol.parseScheduleFileRequest(fileReq))
        val wrongTypeReq = MbbPacket(
            0x28, 0x01,
            TlvBuilder().putUtf8(1, "face.bin").putByte(2, CommonUploadEngine.FILE_TYPE_MAGIC_WF).toByteArray(),
            false, -1
        )
        assertNull(ScheduleProtocol.parseScheduleFileRequest(wrongTypeReq))
    }

    @Test
    fun zeroTimeoutScheduleUploadStartsDirectlyWith2802AndCompletes() = runTest {
        val sent = mutableListOf<ByteArray>()
        val incoming = MutableSharedFlow<MbbPacket>(extraBufferCapacity = 16)
        val transport = object : BandTransport {
            override val incomingPackets = incoming
            override suspend fun ensureConnected() = true
            override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
                sent += mbbPayload
                return true
            }
            override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
                sent += mbbPayload
                if (mbbPayload[0].toInt() == 0x28 && mbbPayload[1].toInt() == 0x02) {
                    incoming.tryEmit(
                        MbbPacket(
                            0x28, 0x07,
                            TlvBuilder().putByte(1, 5).putByte(2, 1).toByteArray(),
                            false, -1
                        )
                    )
                    return MbbPacket(
                        0x28, 0x02,
                        TlvBuilder().putByte(4, 5).putU32BE(0x7F, SettingProtocol.STATUS_SUCCESS).toByteArray(),
                        false, SettingProtocol.STATUS_SUCCESS
                    )
                }
                return null
            }
        }
        val engine = CommonUploadEngine(transport)
        val bytes = CalendarScheduleBuilder.buildEmptyVCalendarBytes()
        val result = engine.uploadFile(
            fileName = "HonorCalendarSchedule0.ics",
            fileBytes = bytes,
            fileType = CommonUploadEngine.FILE_TYPE_SCHEDULE,
            waitFor2801TimeoutMs = 0L
        )
        assertTrue(result.ok)
        assertEquals(5, result.fileId)
        val declare = sent.first { it[0].toInt() == 0x28 && it[1].toInt() == 0x02 }
        val fields = mutableMapOf<Int, ByteArray>()
        val c = TlvCursor(declare.copyOfRange(2, declare.size))
        while (c.next()) fields[c.tag] = c.copyValue()
        assertEquals("HonorCalendarSchedule0.ics", fields.getValue(1).decodeToString())
        assertEquals(CommonUploadEngine.FILE_TYPE_SCHEDULE, fields.getValue(3).single().toInt() and 0xFF)
    }
}
