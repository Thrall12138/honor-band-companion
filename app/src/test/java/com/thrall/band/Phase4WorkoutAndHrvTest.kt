package com.thrall.band

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.HrvFrameParsed
import com.thrall.band.ble.protocol.HrvSampleParsed
import com.thrall.band.ble.protocol.IntensityStateParsed
import com.thrall.band.ble.protocol.RecoveryHeartRateParsed
import com.thrall.band.ble.protocol.RunningPostureParsed
import com.thrall.band.ble.protocol.RunningPostureV2Parsed
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.ble.protocol.WorkoutBloodOxygenPointParsed
import com.thrall.band.ble.protocol.WorkoutListItemParsed
import com.thrall.band.ble.protocol.WorkoutProtocol
import com.thrall.band.ble.protocol.WorkoutSectionDetailParsed
import com.thrall.band.ble.protocol.WorkoutSummaryParsed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4WorkoutAndHrvTest {
    @Test
    fun littleEndianFloatRoundTripPreservesRawBits() {
        val nan = Float.fromBits(0x7FC01234)
        val bytes = tlv {
            putFloatLE(0x07, -12.5f)
            putFloatLE(0x08, nan)
            putFloatLE(0x09, -0.0f)
        }
        assertHex("07 04 00 00 48 C1 08 04 34 12 C0 7F 09 04 00 00 00 80", bytes)
        val cursor = TlvCursor(bytes)
        for (value in listOf(-12.5f, nan, -0.0f)) {
            assertTrue(cursor.next())
            assertEquals(value.toRawBits(), cursor.asFloatLE().toRawBits())
        }
    }

    @Test
    fun littleEndianFloatDecodesMilanCaptureAndRejectsWrongLength() {
        // Milan-B39C, firmware 20.1.0.48.
        val cursor = TlvCursor(hex("07 04 FB 9A 3A 42 08 04 7D 2B 35 42 07 04 77 FA 79 42 08 03 00 00 00"))
        for (expected in listOf(46.6513f, 45.2925f, 62.4946f)) {
            assertTrue(cursor.next())
            assertEquals(expected, cursor.asFloatLE(), 0.0001f)
        }
        assertTrue(cursor.next())
        assertTrue(cursor.asFloatLE().isNaN())
    }

    @Test
    fun hrvFrameSkipsZeroNegativeAndNanInEitherMeasurement() {
        val positive = "FB 9A 3A 42"
        val validRmssd = "7D 2B 35 42"
        val invalid = listOf("00 00 00 00", "00 00 00 80", "00 00 80 BF", "00 00 C0 7F")
        val samples = invalid.flatMap { listOf(it to validRmssd, positive to it) } +
            (positive to validRmssd)
        val body = tlv {
            putU16BE(0x01, 7)
            putContainer(0x82) {
                for ((sdnn, rmssd) in samples) {
                    putContainer(0x83) {
                        putU32BE(0x04, 1_700_000_000L)
                        putU32BE(0x05, 1_700_000_060L)
                        putByte(0x06, 2)
                        putBytes(0x07, hex(sdnn))
                        putBytes(0x08, hex(rmssd))
                    }
                }
            }
        }
        assertEquals(
            HrvFrameParsed(7, listOf(HrvSampleParsed(
                1_700_000_000L, 1_700_000_060L, 2, 46.651348f, 45.29247f
            ))),
            HealthProtocol.parseHrvFrame(body)
        )
    }

    @Test
    fun workoutListDecodesExtendedMasksAndPreservesLegacyIndexes() {
        val body = tlv {
            putContainer(0x81) {
                putU16BE(0x02, 2)
                putBytes(0x85, hex(
                    "06 02 12 34 07 02 00 02 08 02 00 03 09 02 00 04 " +
                        "0C 02 00 05 0E 04 80 00 00 01 0F 01 FE"
                ))
                putBytes(0x85, hex("06 02 12 35 07 02 00 06 0C 01 FF 0E 02 FF FF 0F 02 00 01"))
            }
        }
        assertEquals(
            listOf(
                WorkoutListItemParsed(0x1234, 2, 3, 4, 5, 0x80000001L, 0xFE),
                WorkoutListItemParsed(0x1235, 6, 0, 0)
            ),
            WorkoutProtocol.parseWorkoutList(body)
        )
    }

    @Test
    fun workoutSummaryDecodesExtendedMetricsAtTheirWireWidths() {
        val body = tlv {
            putBytes(0x81, hex(
                "02 02 12 34 04 04 65 53 F1 00 09 04 00 00 00 78 14 01 01 " +
                    "0B 04 00 01 02 03 0D 04 00 00 01 2C 0E 04 00 00 00 23 11 02 01 68 " +
                    "3C 01 63 3D 01 5B 4B 04 00 00 00 B4 4C 04 00 00 00 A0 6A 04 00 00 02 58"
            ))
        }
        assertEquals(
            WorkoutSummaryParsed(
                recordId = 0x1234, sportType = 1, startEpochSec = 1_700_000_000L,
                durationSec = 120, distanceMeters = 0, calories = 0, avgHr = 0,
                totalRiseHeight = 0x010203, sportsLoad = 300, sportsEffect = 35, recoveryTime = 360,
                highestBloodOxygen = 99, lowestBloodOxygen = 91, maxCadence = 180, avgCadence = 160,
                midToHighIntensityTime = 600
            ),
            WorkoutProtocol.parseWorkoutSummary(0, body)
        )
    }

    @Test
    fun workoutDetailExposesBothRunningPostureBlocksForStructuredDecoding() {
        val posture = hex("03 FF 00 82 00 FC 12 01 01 80 32 1E 4C 01 2C 00 AC")
        val postureV2 = hex("0C 01 00 00 00 16 00 60 00 F3 01 F4")
        val frame = requireNotNull(WorkoutProtocol.parseWorkoutDetail(tlv {
            putContainer(0x81) {
                putU16BE(0x02, 0x1234)
                putU16BE(0x03, 7)
                putBytes(0x04, hex("00 01 00 01 65 53 F1 00 05 00 01 1F 08 C0"))
                putBytes(0x05, posture + hex("00 37") + postureV2)
            }
        }))
        val point = frame.points.single()
        assertEquals(
            RunningPostureParsed(
                strideCm = 130, touchGroundTimeMs = 252, swingAngle = 18, landingForce = 257,
                foreFootStep = 128, fullFootStep = 50, backFootStep = 30, flightTime = 76,
                groundFlightPercent = 300, steppingFrequency = 172
            ),
            WorkoutProtocol.parseRunningPosture(requireNotNull(point.runningPostureRaw))
        )
        assertEquals(55, point.swimEff)
        assertEquals(
            RunningPostureV2Parsed(true, verticalOscillationMm = 96, contactTimeMs = 243, contactBalance = 500),
            WorkoutProtocol.parseRunningPostureV2(requireNotNull(point.runningPostureV2Raw))
        )
    }

    @Test
    fun runningPostureHandlesSparseFieldsAndRejectsTruncation() {
        assertEquals(
            RunningPostureParsed(swingAngle = 200, steppingFrequency = 170),
            WorkoutProtocol.parseRunningPosture(hex("82 04 C8 00 AA FF"))
        )
        assertEquals(RunningPostureParsed(), WorkoutProtocol.parseRunningPosture(hex("00 00")))
        assertNull(WorkoutProtocol.parseRunningPosture(hex("02")))
        assertNull(WorkoutProtocol.parseRunningPosture(hex("02 04 C8 00")))
    }

    @Test
    fun runningPostureV2HonorsValidityByteAndDeclaredLength() {
        assertEquals(
            RunningPostureV2Parsed(false, contactBalance = 501),
            WorkoutProtocol.parseRunningPostureV2(hex("08 02 80 00 00 10 01 F5"))
        )
        val longBlock = ByteArray(128).apply { this[0] = 0x80.toByte(); this[1] = 1 }
        assertEquals(RunningPostureV2Parsed(true), WorkoutProtocol.parseRunningPostureV2(longBlock))
        assertNull(WorkoutProtocol.parseRunningPostureV2(hex("05 01 00 00 00")))
        assertNull(WorkoutProtocol.parseRunningPostureV2(hex("08 01 00 00 00 02 00")))
        assertNull(WorkoutProtocol.parseRunningPostureV2(hex("06 01 00 00 00 02 00 42")))
    }

    @Test
    fun workoutSectionDetailDecodesRepeatedRowsAndOptionalSwimFields() {
        assertHex("17 0E 81 08 02 02 12 34 08 02 00 03",
            WorkoutProtocol.buildWorkoutSectionDetailRequest(0x1234, 3))
        val body = tlv {
            putContainer(0x81) {
                putU16BE(0x08, 3)
                putBytes(0x83, hex(
                    "04 02 00 32 05 01 01 06 04 80 00 00 01 07 02 00 14 08 02 00 03 09 02 00 01 " +
                        "0A 01 02 0B 02 01 02 0C 02 00 2D 0D 04 FF FF FF FE"
                ))
                putBytes(0x83, hex("04 02 03 E8 05 01 00 06 04 00 00 01 2C 07 02 00 28 08 02 00 03 09 02 00 02"))
            }
        }
        assertEquals(
            listOf(
                WorkoutSectionDetailParsed(0x1234, 50, 1, 0x80000001L, 20, 3, 1, 2, 258, 45, 0xFFFFFFFEL),
                WorkoutSectionDetailParsed(0x1234, 1000, 0, 300L, 40, 3, 2)
            ),
            WorkoutProtocol.parseWorkoutSectionDetail(0x1234, body)
        )
    }

    @Test
    fun workoutBloodOxygenDecodesDirectEntriesWithEitherTag() {
        assertHex("17 14 01 02 12 34 02 02 00 07",
            WorkoutProtocol.buildWorkoutBloodOxygenRequest(0x1234, 7))
        val body = hex("83 09 05 04 00 00 00 00 06 01 63 84 09 05 04 80 00 00 05 06 01 5E")
        assertEquals(
            listOf(WorkoutBloodOxygenPointParsed(0, 99), WorkoutBloodOxygenPointParsed(0x80000005L, 94)),
            WorkoutProtocol.parseWorkoutBloodOxygen(body)
        )
    }

    @Test
    fun workoutBloodOxygenDecodesNestedEntriesAndRejectsMalformedTlv() {
        val body = hex(
            "83 16 84 09 05 04 00 00 00 05 06 01 62 84 09 05 04 00 00 00 0A 06 01 61"
        )
        assertEquals(
            listOf(WorkoutBloodOxygenPointParsed(5, 98), WorkoutBloodOxygenPointParsed(10, 97)),
            WorkoutProtocol.parseWorkoutBloodOxygen(body)
        )
        assertTrue(WorkoutProtocol.parseWorkoutBloodOxygen(body + hex("83 03 84 02 05")).isEmpty())
    }

    @Test
    fun recoveryHeartRateDecodesSignedRatesAndUnsignedTimestamps() {
        assertHex("17 18 81 0C 02 04 65 53 F1 00 03 04 65 53 F1 78",
            WorkoutProtocol.buildRecoveryHeartRateRequest(1_700_000_000L, 1_700_000_120L))
        val body = tlv {
            putContainer(0x81) {
                putBytes(0x84, hex("05 02 12 34 06 04 80 00 00 00 07 04 80 00 00 78 08 02 FF FF 09 02 00 1A"))
                putBytes(0x84, hex("05 02 12 35 06 04 80 00 00 80 07 04 80 00 00 F8 08 02 00 14 09 02 80 00"))
            }
        }
        assertEquals(
            listOf(
                RecoveryHeartRateParsed(0x1234, 0x80000000L, 0x80000078L, -1, 26),
                RecoveryHeartRateParsed(0x1235, 0x80000080L, 0x800000F8L, 20, -32768)
            ),
            WorkoutProtocol.parseRecoveryHeartRate(body)
        )
    }

    @Test
    fun sportTypeLabelsCoverWorkoutTypesAndUnknownValues() {
        assertEquals("户外跑步", SportTypeMapper.label(1))
        assertEquals("室内步行", SportTypeMapper.label(13))
        assertEquals("跳绳", SportTypeMapper.label(21))
        assertEquals("力量训练", SportTypeMapper.label(140))
        assertEquals("自由训练", SportTypeMapper.label(255))
        assertEquals("运动 #42", SportTypeMapper.label(42))
    }

    @Test
    fun intensityStateRequestsAndRepeatedEntriesMatchWireFormat() {
        assertHex("07 1F 02 04 65 53 F1 00 03 04 65 53 F1 78 04 04 00 00 00 02",
            HealthProtocol.buildStateFrameIndexRequest(1_700_000_000L, 1_700_000_120L, frameType = 2))
        assertEquals(2, HealthProtocol.parseStateFrameCount(hex("01 02 00 02")))
        assertHex("07 20 01 02 01 02", HealthProtocol.buildStateFrameRequest(0x0102))
        val body = hex(
            "01 02 01 02 82 22 83 0F 04 04 65 53 F1 00 05 04 65 53 F1 3C 06 01 02 " +
                "83 0F 04 04 65 53 F1 3C 05 04 65 53 F1 78 06 01 03"
        )
        assertEquals(
            listOf(
                IntensityStateParsed(1_700_000_000L, 1_700_000_060L, 2),
                IntensityStateParsed(1_700_000_060L, 1_700_000_120L, 3)
            ),
            HealthProtocol.parseStateFrame(body)
        )
    }

    private fun hex(value: String): ByteArray =
        value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    private fun assertHex(expected: String, actual: ByteArray) = assertArrayEquals(hex(expected), actual)

    private fun tlv(build: TlvBuilder.() -> Unit): ByteArray = TlvBuilder().apply(build).toByteArray()
}
