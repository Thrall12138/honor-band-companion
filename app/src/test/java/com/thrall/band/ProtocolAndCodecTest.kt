package com.thrall.band

import com.thrall.band.ble.BandClockInfo
import com.thrall.band.ble.BandProtocol
import com.thrall.band.ble.LinkV2Codec
import com.thrall.band.ble.LinkV2StreamAssembler
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.MotionMetric
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.data.ColorStandard
import com.thrall.band.data.ColorStyle
import com.thrall.band.ui.theme.monetScheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ProtocolAndCodecTest {

    @Test
    fun linkV2SingleFrameRoundTrip() {
        val payload = BandProtocol.buildDailySummaryRequest()
        val frames = LinkV2Codec.pack(payload, 495)
        assertEquals(1, frames.size)

        val packets = mutableListOf<MbbPacket>()
        val assembler = LinkV2StreamAssembler(onPacket = { packets.add(it) })
        // Split across 2 ATT chunks
        val frame = frames[0]
        assembler.feed(frame.copyOfRange(0, 4))
        assembler.feed(frame.copyOfRange(4, frame.size))

        assertEquals(1, packets.size)
        assertEquals(0x07, packets[0].serviceId)
        assertEquals(0x03, packets[0].commandId)
        assertArrayEquals(byteArrayOf(0x01, 0x00), packets[0].body)
    }

    @Test
    fun linkV2MultiSliceReassembly() {
        val largeBody = ByteArray(140) { (it and 0xFF).toByte() }
        val payload = ByteArray(2 + largeBody.size)
        payload[0] = 0x27
        payload[1] = 0x01
        System.arraycopy(largeBody, 0, payload, 2, largeBody.size)

        val slices = LinkV2Codec.pack(payload, maxFrameSize = 48)
        assertTrue(slices.size >= 3)

        val packets = mutableListOf<MbbPacket>()
        val assembler = LinkV2StreamAssembler(onPacket = { packets.add(it) })
        slices.forEach { assembler.feed(it) }

        assertEquals(1, packets.size)
        assertEquals(0x27, packets[0].serviceId)
        assertEquals(0x01, packets[0].commandId)
        assertArrayEquals(largeBody, packets[0].body)
    }

    @Test
    fun findPhoneFirmwareFramesWithZeroChecksumReachTheEventParser() {
        val start = byteArrayOf(0x5a, 0x00, 0x06, 0x00, 0x0b, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00)
        val stop = start.copyOf().also { it[8] = 0x02 }
        val packets = mutableListOf<MbbPacket>()
        val warnings = mutableListOf<String>()
        val assembler = LinkV2StreamAssembler({ packets.add(it) }, { warnings.add(it) })
        assembler.feed(start.copyOfRange(0, 6))
        assembler.feed(start.copyOfRange(6, start.size) + stop)
        assertTrue(warnings.isEmpty())
        assertEquals(listOf(true, false), packets.map {
            assertEquals(0x0b, it.serviceId)
            assertEquals(0x01, it.commandId)
            SettingProtocol.parseFindPhoneEvent(it.body)
        })

        packets.clear()
        val corruptedFrames = listOf(
            start.copyOf().also { it[3] = 0x01 },
            start.copyOf().also { it[4] = 0x07 },
            start.copyOf().also { it[5] = 0x02 },
            start.copyOf().also { it[7] = 0x02 },
            start.copyOf().also { it[8] = 0x03 },
            start.copyOf().also { it[10] = 0x01 }
        )
        corruptedFrames.forEach { assembler.feed(it) }
        assertTrue(packets.isEmpty())
        assertEquals(List(corruptedFrames.size) { "CRC_MISMATCH" }, warnings)
        assembler.feed(LinkV2Codec.packSingleFrame(byteArrayOf(0x0b, 0x01, 0x01, 0x01, 0x01)))
        assertEquals(true, SettingProtocol.parseFindPhoneEvent(packets.single().body))
    }

    @Test
    fun homeCardSurfaceStandsApartFromTheBackgroundAcrossThemeOptions() {
        for (style in ColorStyle.entries) {
            for (standard in ColorStandard.entries) {
                for (dark in listOf(false, true)) {
                    val scheme = monetScheme(0xff3568c0.toInt(), style, standard, dark)
                    assertTrue(scheme.surfaceContainerHigh != scheme.background)
                }
            }
        }
    }

    @Test
    fun multiByteVarintTlvRoundTrip() {
        val largeBytes = ByteArray(200) { 0x2A }
        val msg = TlvCodec.buildMessage(0x07, 0x0B) {
            putContainer(0x81) {
                putBytes(0x06, largeBytes)
            }
        }
        val body = msg.copyOfRange(2, msg.size)
        // Outer 0x81 length > 127 => 2-byte varint
        val cursor = com.thrall.band.ble.TlvCursor(body)
        assertTrue(cursor.next())
        assertEquals(0x81, cursor.tag)
        val inner = cursor.children()
        assertTrue(inner.next())
        assertEquals(0x06, inner.tag)
        assertEquals(200, inner.len)
    }

    @Test
    fun batterySafeDeviceInfoAndTimezoneEncoding() {
        val battBody = TlvBuilder().apply {
            putByte(0x01, 87)
            putByte(0x03, 0)
        }.toByteArray()
        val batt = BandProtocol.parseBatteryReply(battBody)
        assertNotNull(batt)
        assertEquals(87, batt!!.percent)
        assertEquals(0, batt.chargeState)

        val utcPlus8 = BandProtocol.encodeTimezoneBytes(1_764_160_000_000L, TimeZone.getTimeZone("GMT+08:00"))
        assertEquals(0x08 to 0x00, utcPlus8)

        val utcMinus530 = BandProtocol.encodeTimezoneBytes(1_764_160_000_000L, TimeZone.getTimeZone("GMT-05:30"))
        assertEquals(0x85 to (0x80 or 30), utcMinus530)
        assertEquals(-330, BandClockInfo(1_764_160_123L, 0x85, 0x9E).offsetMinutes)

        val timeClockBody = TlvBuilder().apply {
            putU32BE(0x01, 1_764_160_123L)
            putBytes(0x02, byteArrayOf(0x08, 0x00))
        }.toByteArray()
        val clock = BandProtocol.parseGetTimeClock(timeClockBody)
        assertNotNull(clock)
        assertEquals(480, clock!!.offsetMinutes)
    }

    @Test
    fun motion11MetricBitmapWithNegativeAltitude() {
        // Extended flags: byte0 = 0x42 | 0x80 = 0xC2 (STEPS 0x0002 + DYN_HR 0x0040 + ext bit 0x80)
        // byte1 = 0x11 (BLOOD_OXYGEN 0x0100 + ALTITUDE 0x1000)
        // Payload: steps=320(0x0140), hr=92(0x5C), spo2=98(0x62), altitude=-125(0xFF83)
        val sampleBlob = byteArrayOf(
            0xC2.toByte(), 0x11,
            0x01, 0x40,
            0x5C,
            0x62,
            0xFF.toByte(), 0x83.toByte()
        )
        val body = TlvBuilder().apply {
            putContainer(0x81) {
                putU16BE(0x02, 5)
                putU32BE(0x03, 1_764_100_000L)
                putContainer(0x84) {
                    putByte(0x05, 12)
                    putBytes(0x06, sampleBlob)
                }
            }
        }.toByteArray()

        val frame = BandProtocol.parseMotionFrame(body)
        assertNotNull(frame)
        assertEquals(5, frame!!.index)
        val byMetric = frame.samples.associateBy { it.metricCode }
        assertEquals(320, byMetric[MotionMetric.STEPS.name]?.value)
        assertEquals(92, byMetric[MotionMetric.DYNAMIC_HEART_RATE.name]?.value)
        assertEquals(98, byMetric[MotionMetric.BLOOD_OXYGEN.name]?.value)
        assertEquals(-125, byMetric[MotionMetric.ALTITUDE.name]?.value)
        assertEquals(1_764_100_720L, byMetric[MotionMetric.STEPS.name]?.epochMinuteSec)
    }

    @Test
    fun sciSleepAndWatchFaceParamsParsing() {
        val sleepBody = TlvBuilder().apply {
            putU16BE(0x01, 0)
            putU32BE(0x02, 1_764_086_400L)
            putByte(0x03, 88)
            putByte(0x04, 84)
            putByte(0x05, 91)
            putU32BE(0x06, 1_764_090_000L)
            putU32BE(0x07, 1_764_115_200L)
            putContainer(0x88) {
                putContainer(0x89) {
                    putU16BE(0x0A, 1800)
                    putByte(0x0B, 3)
                }
                putContainer(0x89) {
                    putU16BE(0x0A, 900)
                    putByte(0x0B, 1)
                }
            }
        }.toByteArray()

        val sleep = BandProtocol.parseSciSleepFrame(sleepBody)
        assertNotNull(sleep)
        assertEquals(84, sleep!!.sleepScore)
        assertEquals(2, sleep.segments.size)
        assertEquals(3, sleep.segments[0].stageCode)
        assertEquals(1_764_091_800L, sleep.segments[1].startEpochSec)

        val devBody = TlvBuilder().apply {
            putBytes(0x01, byteArrayOf(0x02, 0x04))
            putByte(0x02, 74)
            putBytes(0x07, "20.1.0.48".toByteArray())
            putBytes(0x0A, "Milan-B39C".toByteArray())
        }.toByteArray()
        val dev = BandProtocol.parseSafeDeviceInfo(devBody)
        assertNotNull(dev)
        assertEquals("2.4", dev!!.protocolVersion)
        assertEquals("20.1.0.48", dev.systemVersion)
        assertEquals("Milan-B39C", dev.model)

        val wfBody = TlvBuilder().apply {
            putBytes(0x01, "2.4".toByteArray())
            putU16BE(0x02, 286)
            putU16BE(0x03, 482)
            putByte(0x04, 1)
            putByte(0x05, 1)
            putByte(0x12, 2)
            putBytes(0x14, byteArrayOf(0, 0, 1, 0, 0))
        }.toByteArray()
        val wf = BandProtocol.parseWatchFaceParams(wfBody)
        assertNotNull(wf)
        assertEquals(286, wf!!.widthPx)
        assertEquals(482, wf.heightPx)
        assertEquals(1, wf.albumSlots)
    }
}
