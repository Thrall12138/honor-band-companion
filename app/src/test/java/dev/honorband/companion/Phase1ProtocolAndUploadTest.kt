package dev.honorband.companion

import dev.honorband.companion.ble.BandTransport
import dev.honorband.companion.ble.LinkV2Codec
import dev.honorband.companion.ble.LinkV2StreamAssembler
import dev.honorband.companion.ble.MbbPacket
import dev.honorband.companion.ble.TlvBuilder
import dev.honorband.companion.ble.TlvCodec
import dev.honorband.companion.ble.TlvCursor
import dev.honorband.companion.ble.protocol.BandClockInfo
import dev.honorband.companion.ble.protocol.BgEntry
import dev.honorband.companion.ble.protocol.CommonUploadEngine
import dev.honorband.companion.ble.protocol.DailyToolsProtocol
import dev.honorband.companion.ble.protocol.DeviceSwitchStatusParsed
import dev.honorband.companion.ble.protocol.FirmwareCapabilityGate
import dev.honorband.companion.ble.protocol.HealthProtocol
import dev.honorband.companion.ble.protocol.HrvFrameParsed
import dev.honorband.companion.ble.protocol.HrvSampleParsed
import dev.honorband.companion.ble.protocol.IntensityStateParsed
import dev.honorband.companion.ble.protocol.MagicWfInfoParsed
import dev.honorband.companion.ble.protocol.MusicControlEventParsed
import dev.honorband.companion.ble.protocol.SettingProtocol
import dev.honorband.companion.ble.protocol.UploadProgress
import dev.honorband.companion.ble.protocol.UploadResult
import dev.honorband.companion.ble.protocol.WatchFaceProtocol
import dev.honorband.companion.ble.protocol.WorkoutPaceParsed
import dev.honorband.companion.ble.protocol.WorkoutProtocol
import dev.honorband.companion.ble.protocol.WorkoutSummaryParsed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.TimeZone
import kotlin.time.Duration.Companion.seconds

class Phase1ProtocolAndUploadTest {
    @Test
    fun settingRequestsAndStatusRepliesMatchWireFormat() {
        assertHex("01 04 81 06 02 01 01 03 01 02", SettingProtocol.buildSetTimeDisplayRequest())
        assertHex("01 09 01 01 01", SettingProtocol.buildSetScreenAutoLightRequest(true))
        assertHex("01 09 01 01 00", SettingProtocol.buildSetScreenAutoLightRequest(false))
        assertHex("01 43 01 01 00", SettingProtocol.buildGetScreenAutoLightRequest())
        assertEquals(1 to 0, SettingProtocol.parseScreenAutoLightState(hex("01 01 01 02 01 00")))
        assertHex("01 46 01 01 02", SettingProtocol.buildFindBandRequest(true))
        assertHex("01 46 01 01 00", SettingProtocol.buildFindBandRequest(false))
        assertHex("01 9A 01 01 1F 02 01 1F 03 00", SettingProtocol.buildQueryDeviceSwitchStatusRequest())
        assertEquals(
            DeviceSwitchStatusParsed(0x1F, 0x0F, 0x05),
            SettingProtocol.parseDeviceSwitchStatus(hex("01 01 1F 02 01 0F 03 01 05"))
        )
    }

    @Test
    fun negativeTimeZoneSurvivesEncodingAndClockDecoding() {
        val epochSec = 1_764_160_123L
        val zone = TimeZone.getTimeZone("GMT-05:30")
        val encoded = SettingProtocol.encodeTimezoneBytes(epochSec * 1000L, zone)
        assertEquals(0x85 to 0x9E, encoded)

        val message = SettingProtocol.buildSetTimeClockRequest(epochSec, encoded)
        assertArrayEquals(hex("01 05"), message.copyOfRange(0, 2))
        val decoded = SettingProtocol.parseGetTimeClock(message.copyOfRange(2, message.size))
        assertEquals(BandClockInfo(epochSec, 0x85, 0x9E), decoded)
        assertEquals(-330, requireNotNull(decoded).offsetMinutes)
    }

    @Test
    fun hrvCountAndFrameDecodeMultipleBigEndianFloatSamples() {
        assertHex("23 20 01 04 65 53 F1 00 02 04 65 53 F1 78",
            HealthProtocol.buildHrvCountRequest(1_700_000_000L, 1_700_000_120L))
        assertEquals(2, HealthProtocol.parseHrvCount(hex("03 02 00 02")))
        assertHex("23 21 01 02 00 01", HealthProtocol.buildHrvFrameRequest(1))

        val frame = requireNotNull(HealthProtocol.parseHrvFrame(tlv {
            putU16BE(0x01, 1)
            putContainer(0x82) {
                putContainer(0x83) {
                    putU32BE(0x04, 1_700_000_000L)
                    putU32BE(0x05, 1_700_000_060L)
                    putByte(0x06, 2)
                    putBytes(0x07, hex("41 48 00 00"))
                    putBytes(0x08, hex("40 D0 00 00"))
                }
                putContainer(0x83) {
                    putU32BE(0x04, 1_700_000_060L)
                    putU32BE(0x05, 1_700_000_120L)
                    putByte(0x06, 3)
                    putBytes(0x07, hex("42 88 80 00"))
                    putBytes(0x08, hex("3E 80 00 00"))
                }
            }
        }))
        assertEquals(1, frame.index)
        assertEquals(
            listOf(
                HrvSampleParsed(1_700_000_000L, 1_700_000_060L, 2, 12.5f, 6.5f),
                HrvSampleParsed(1_700_000_060L, 1_700_000_120L, 3, 68.25f, 0.25f)
            ),
            frame.entries
        )
    }

    @Test
    fun hrvFrameSkipsNonFiniteAndMissingMeasurements() {
        fun sample(sdnn: String?, rmssd: String?) = tlv {
            putU32BE(0x04, 1_700_000_000L)
            putU32BE(0x05, 1_700_000_060L)
            putByte(0x06, 2)
            if (sdnn != null) putBytes(0x07, hex(sdnn))
            if (rmssd != null) putBytes(0x08, hex(rmssd))
        }

        fun frame(samples: List<ByteArray>) = tlv {
            putU16BE(0x01, 7)
            putContainer(0x82) {
                for (entry in samples) putBytes(0x83, entry)
            }
        }

        val finiteSdnn = "41 48 00 00"
        val finiteRmssd = "40 D0 00 00"
        val nonFiniteSamples = listOf(
            sample("7F C0 00 00", finiteRmssd),
            sample("7F 80 00 00", finiteRmssd),
            sample(finiteSdnn, "7F C0 00 00"),
            sample(finiteSdnn, "7F 80 00 00")
        )
        val mixedSamples = nonFiniteSamples + listOf(
            sample(null, finiteRmssd),
            sample(finiteSdnn, null),
            sample(finiteSdnn, finiteRmssd)
        )

        val finiteSample = HrvSampleParsed(1_700_000_000L, 1_700_000_060L, 2, 12.5f, 6.5f)
        assertEquals(HrvFrameParsed(7, listOf(finiteSample)), HealthProtocol.parseHrvFrame(frame(mixedSamples)))
        assertEquals(HrvFrameParsed(7, emptyList()), HealthProtocol.parseHrvFrame(frame(nonFiniteSamples)))
    }

    @Test
    fun intensityStateCountAndFrameMatchWireFormat() {
        assertHex("07 1F 02 04 65 53 F1 00 03 04 65 53 F1 78 04 04 00 00 00 01",
            HealthProtocol.buildStateFrameIndexRequest(1_700_000_000L, 1_700_000_120L))
        assertEquals(1, HealthProtocol.parseStateFrameCount(hex("01 02 00 01")))
        assertHex("07 20 01 02 00 00", HealthProtocol.buildStateFrameRequest(0))
        val body = hex("01 02 00 00 82 11 83 0F 04 04 65 53 F1 00 05 04 65 53 F1 78 06 01 03")
        assertEquals(listOf(IntensityStateParsed(1_700_000_000L, 1_700_000_120L, 3)),
            HealthProtocol.parseStateFrame(body))
    }

    @Test
    fun capabilityGateOnlyBlocksKnownCommandsOnMatchingFirmware() {
        for (key in listOf(0x2001, 0x200B, 0x200E, 0x020C, 0x2714)) {
            val service = key shr 8
            val command = key and 0xFF
            assertFalse(FirmwareCapabilityGate.isSupported("Milan-B39C", "20.1.0.48", service, command))
            assertTrue(FirmwareCapabilityGate.isSupported("Milan-B39C", "20.1.0.49", service, command))
            assertTrue(FirmwareCapabilityGate.isSupported("Other model", "20.1.0.48", service, command))
        }
        assertTrue(FirmwareCapabilityGate.isSupported("Milan-B39C", "20.1.0.48", 0x23, 0x20))
    }

    @Test
    fun notificationNestsTextAndTruncatesOnlyAtUtf8Boundaries() {
        val message = DailyToolsProtocol.buildNotificationPush(
            msgId = 0x1234,
            title = "中".repeat(21),
            contact = "联".repeat(41),
            content = "文".repeat(167),
            sourcePackage = "dev.example"
        )
        val root = fields(message, 0x02, 0x01)
        assertEquals(listOf(0x01, 0x02, 0x03, 0x84, 0x11, 0x13), root.map { it.first })
        assertHex("12 34", root[0].second)
        assertHex("7F", root[1].second)
        assertHex("01", root[2].second)
        assertEquals("dev.example", root[4].second.toString(Charsets.UTF_8))
        assertHex("12 34", root[5].second)

        val group = fields(root[3].second).single()
        assertEquals(0x8C, group.first)
        val entries = fields(group.second)
        assertEquals(listOf(0x8D, 0x8D, 0x8D), entries.map { it.first })
        val expected = listOf(3 to "中".repeat(20), 2 to "联".repeat(40), 1 to "文".repeat(166))
        for ((index, entry) in entries.withIndex()) {
            val textFields = fields(entry.second)
            assertEquals(listOf(0x0E, 0x0F, 0x10), textFields.map { it.first })
            assertArrayEquals(byteArrayOf(expected[index].first.toByte()), textFields[0].second)
            assertHex("02", textFields[1].second)
            assertArrayEquals(expected[index].second.toByteArray(Charsets.UTF_8), textFields[2].second)
        }
        assertHex("02 06 01 01 7F 02 02 12 34",
            DailyToolsProtocol.buildDeleteNotification(msgId = 0x1234))
    }

    @Test
    fun weatherEncodesSignedTemperaturesAndMusicCommandsUseCorrectTags() {
        val weather = DailyToolsProtocol.buildTodayWeatherPush(
            phenomenon = 2, dir = 3, level = 4, pm25 = 25, lowC = -12, highC = 4,
            city = "Test City", curC = -3, unit = 0, aqi = 60, publishSec = 1_700_000_000L
        )
        val weatherFields = fields(weather, 0x0F, 0x01).toMap()
        assertHex("02 01 02 03 02 03 04", weatherFields.getValue(0x81))
        assertHex("06 01 F4 07 01 04", weatherFields.getValue(0x85))
        assertHex("FD", weatherFields.getValue(0x09))
        assertHex("65 53 F1 00", weatherFields.getValue(0x0C))

        assertHex("25 02 01 01 41 02 01 42 03 01 01 04 01 0F 05 01 06",
            DailyToolsProtocol.buildMusicPlayInfo("A", "B", 1, 15, 6))
        assertEquals(MusicControlEventParsed(2, 7),
            DailyToolsProtocol.parseMusicControlEvent(hex("01 01 02 02 01 07")))
        assertHex("25 03 7F 04 00 01 86 A0", DailyToolsProtocol.buildMusicControlAck())
    }

    @Test
    fun workoutSummaryUsesWp3FieldAssignments() {
        assertHex("17 08 01 04 02 02 12 34", WorkoutProtocol.buildWorkoutSummaryRequest(0x1234))
        assertHex("17 08 81 04 02 02 12 34", WorkoutProtocol.buildWorkoutSummaryRequest(0x1234, true))
        val body = hex(
            "81 32 02 02 12 34 03 01 02 04 04 65 53 F1 00 05 04 65 53 F1 78 " +
                "06 04 00 00 00 2A 07 04 00 00 04 D2 08 04 00 00 06 40 " +
                "09 04 00 00 00 78 0A 02 01 2C 14 01 0D"
        )
        assertEquals(
            WorkoutSummaryParsed(
                recordId = 0x1234, sportType = 13, startEpochSec = 1_700_000_000L,
                durationSec = 120, distanceMeters = 1234, calories = 42, avgHr = 0,
                status = 2, endEpochSec = 1_700_000_120L, steps = 1600L, speed = 300
            ),
            WorkoutProtocol.parseWorkoutSummary(0, body)
        )
    }

    @Test
    fun workoutPaceDecodesUnsignedPaceAndPointIndex() {
        assertHex("17 0C 81 0B 02 02 12 34 08 02 00 03 0A 01 01",
            WorkoutProtocol.buildWorkoutPaceRequest(0x1234, 3, 1))
        val body = hex("81 13 83 11 04 02 03 E8 05 01 01 06 04 80 00 01 2C 07 02 00 03")
        assertEquals(listOf(WorkoutPaceParsed(0x1234, 1000, 1, 0x8000012CL, 3)),
            WorkoutProtocol.parseWorkoutPace(0x1234, body))
    }

    @Test
    fun workoutDetailDecodesFourteenByteHeaderAndAllTwelveBitmapBits() {
        assertHex("17 0A 81 08 02 02 12 34 03 02 00 07",
            WorkoutProtocol.buildWorkoutDetailRequest(0x1234, 7))
        val samples = hex(
            "61 01 2C A0 00 19 00 7D 00 00 00 0B 00 01 01 F4 " +
                "00 0C 00 0D 00 00 00 0E 00 00 00 0F 03 55 66"
        )
        val frame = requireNotNull(WorkoutProtocol.parseWorkoutDetail(tlv {
            putContainer(0x81) {
                putU16BE(0x02, 0x1234)
                putU16BE(0x03, 7)
                putBytes(0x04, hex("00 02 00 01 65 53 F1 00 05 00 02 1F 0F FF"))
                putBytes(0x05, samples + samples.copyOf().apply { this[0] = 0x62 })
            }
        }))
        assertEquals(0x1234, frame.recordId)
        assertEquals(7, frame.index)
        assertEquals(2, frame.pointNum)
        assertEquals(1, frame.frameType)
        assertEquals(1_700_000_000L, frame.startEpochSec)
        assertEquals(5, frame.intervalSec)
        assertEquals(2, frame.count)
        assertEquals(31, frame.itemLen)
        assertEquals(0x0FFF, frame.sampleBitmap)
        assertEquals(listOf(1_700_000_000L, 1_700_000_005L), frame.points.map { it.epochSec })
        assertEquals(listOf(97, 98), frame.points.map { it.heartRate })
        val point = frame.points.first()
        assertEquals(300, point.speed)
        assertEquals(160, point.stepFreq)
        assertEquals(25, point.calorie)
        assertEquals(125, point.elevation)
        assertEquals(11L, point.trashFreq)
        assertHex("00 01 01 F4", requireNotNull(point.runningPostureRaw))
        assertEquals(12, point.swimEff)
        assertEquals(13, point.jumpSpeed)
        assertEquals(14L, point.fatBurn)
        assertEquals(15L, point.sugarBurn)
        assertHex("03 55 66", requireNotNull(point.runningPostureV2Raw))
    }

    @Test
    fun watchFaceListPreservesStringIdsAndDecodesIndependentFlags() {
        assertHex("27 02 81 00 06 01 01", WatchFaceProtocol.buildWatchFaceListRequest())
        val list = WatchFaceProtocol.parseWatchFaceList(tlv {
            putContainer(0x81) {
                putContainer(0x82) {
                    putUtf8(0x03, "001-A")
                    putUtf8(0x04, "2.4")
                    putByte(0x05, 0x21)
                }
                putContainer(0x82) {
                    putUtf8(0x03, "0007")
                    putUtf8(0x04, "1.0")
                    putByte(0x05, 0x02)
                }
                putContainer(0x82) {
                    putUtf8(0x03, "synthetic-photo")
                    putUtf8(0x04, "1.1")
                    putByte(0x05, 0x20)
                }
            }
        })
        assertEquals(listOf("001-A", "0007", "synthetic-photo"), list.map { it.id })
        assertEquals(listOf("2.4", "1.0", "1.1"), list.map { it.version })
        assertEquals(listOf(0x21, 0x02, 0x20), list.map { it.typeBits })
        assertEquals(listOf(true, false, false), list.map { it.isCurrent })
        assertEquals(listOf(true, false, true), list.map { it.isPhotoHost })
    }

    @Test
    fun watchFaceWritesAndMagicInfoQueryAreFlat() {
        assertHex("27 03 01 03 30 30 37 02 03 32 2E 34 03 01 01 04 00",
            WatchFaceProtocol.buildApplyWatchFaceRequest("007", "2.4"))
        assertHex("27 10 01 01 01", WatchFaceProtocol.buildSetWatchModeRequest(1))
        assertHex("27 12 01 00", WatchFaceProtocol.buildMagicWfInfoRequest())
        assertHex("27 13 01 01 01 83 08 84 06 05 01 02 06 01 41",
            WatchFaceProtocol.buildSetMagicWfInfoRequest(listOf(BgEntry(2, "A"))))
        assertEquals(MagicWfInfoParsed(4, listOf(BgEntry(2, "A"))),
            WatchFaceProtocol.parseMagicWfInfo(hex("01 01 04 82 08 83 06 04 01 02 05 01 41")))
    }

    @Test
    fun attChunksPreserveFrameBoundariesAndReassembleMultipleMessages() {
        val large = ByteArray(142) { it.toByte() }.apply {
            this[0] = 0x27
            this[1] = 0x12
        }
        val small = SettingProtocol.buildGetTimeClockRequest()
        val frames = LinkV2Codec.pack(large, maxFrameSize = 48) + LinkV2Codec.pack(small)
        assertEquals(listOf(48, 48, 48, 26, 12), frames.map { it.size })
        val chunks = LinkV2Codec.splitAttChunks(frames, attLimit = 20)
        assertEquals(listOf(20, 20, 8, 20, 20, 8, 20, 20, 8, 20, 6, 12), chunks.map { it.size })

        val packets = mutableListOf<MbbPacket>()
        val warnings = mutableListOf<String>()
        val assembler = LinkV2StreamAssembler(onPacket = { packets.add(it) }, onProtocolWarning = { warnings.add(it) })
        chunks.forEach(assembler::feed)
        assertTrue(warnings.isEmpty())
        assertEquals(2, packets.size)
        assertEquals(listOf(0x27 to 0x12, 0x01 to 0x06), packets.map { it.serviceId to it.commandId })
        assertArrayEquals(large.copyOfRange(2, large.size), packets[0].body)
        assertArrayEquals(small.copyOfRange(2, small.size), packets[1].body)
    }

    @Test
    fun uploadNegotiatesHashAndBlockSizeThenHonorsLsbFirstBitmap() = runTest(timeout = 10.seconds) {
        val transport = FakeBandTransport()
        val engine = CommonUploadEngine(transport)
        val file = ByteArray(1500) { ((it * 29) xor (it ushr 3)).toByte() }
        val completed = async { engine.progress.first { it is UploadProgress.Completed } }
        val upload = async { engine.uploadFile(FILE_NAME, file, FILE_TYPE) }
        transport.expectFileDeclaration(file.size)

        transport.emit(0x03) {
            putByte(0x01, FILE_ID)
            putByte(0x02, 3)
        }
        val checksum = fields(transport.nextWrite(), 0x28, 0x03)
        assertEquals(listOf(0x01, 0x03), checksum.map { it.first })
        assertHex("0D", checksum[0].second)
        assertEquals(32, checksum[1].second.size)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file), checksum[1].second)

        transport.emit(0x04) {
            putByte(0x01, FILE_ID)
            putU16BE(0x05, 424)
        }
        val ack = transport.nextWrite()
        assertHex("28 04 7F 04 00 01 86 A0 01 01 0D 02 00", ack)
        assertEquals(100000L, TlvCodec.readStatus7F(ack.copyOfRange(2, ack.size)))

        transport.requestWindow(offset = 0, bytes = 848)
        assertChunk(transport.nextWrite(), "28 06 0D 00 00 00 00 00", file, 0, 424)
        assertChunk(transport.nextWrite(), "28 06 0D 01 00 00 01 A8", file, 424, 848)

        // Bit 0 marks the first block of this window as already present on the device.
        transport.requestWindow(offset = 424, bytes = 1076, bitmap = hex("01"))
        assertChunk(transport.nextWrite(), "28 06 0D 01 00 00 03 50", file, 848, 1272)
        assertChunk(transport.nextWrite(), "28 06 0D 02 00 00 04 F8", file, 1272, 1500)
        assertEquals(UploadProgress.Uploading(1500, 1500, 2), engine.progress.value)

        transport.emit(0x07) {
            putByte(0x01, FILE_ID)
            putByte(0x02, 1)
        }
        assertHex("28 07 7F 04 00 01 86 A0 01 01 0D", transport.nextWrite())
        assertEquals(UploadResult(ok = true, fileId = FILE_ID, windows = 2, chunksSent = 4), upload.await())
        assertEquals(UploadProgress.Completed(FILE_ID), completed.await())
        assertFalse(transport.hasPendingWrite())
    }

    @Test
    fun uploadCancelsAndFailsWhenDeviceReportsAnError() = runTest(timeout = 10.seconds) {
        val transport = FakeBandTransport()
        val engine = CommonUploadEngine(transport)
        val upload = async { engine.uploadFile(FILE_NAME, ByteArray(500), FILE_TYPE) }
        transport.expectFileDeclaration(500)
        transport.requestWindow(offset = 0, bytes = 256)
        assertChunk(transport.nextWrite(), "28 06 0D 00 00 00 00 00", ByteArray(500), 0, 256)

        transport.emit(0x08) {
            putByte(0x01, FILE_ID)
            putU32BE(0x7F, 100003L)
        }
        assertCancel(transport.nextWrite())
        val result = upload.await()
        assertEquals(UploadResult(false, FILE_ID, 1, 1, "28 08 status 100003"), result)
        assertEquals(UploadProgress.Failed("28 08 status 100003"), engine.progress.value)
        assertFalse(transport.hasPendingWrite())
    }

    @Test
    fun uploadAttemptsCancellationWhenTransportWriteChannelCloses() = runTest(timeout = 10.seconds) {
        val transport = FakeBandTransport()
        val engine = CommonUploadEngine(transport)
        val upload = async { engine.uploadFile(FILE_NAME, ByteArray(500), FILE_TYPE) }
        transport.expectFileDeclaration(500)

        transport.closeWriteChannel()
        transport.requestWindow(offset = 0, bytes = 256)
        assertEquals(UploadResult(false, FILE_ID, 1, 0, "Upload interrupted"), upload.await())
        assertEquals(2, transport.writeAttempts.size)
        val (chunk, cancel) = transport.writeAttempts
        assertChunk(chunk, "28 06 0D 00 00 00 00 00", ByteArray(500), 0, 256)
        assertCancel(cancel)
        assertEquals(UploadProgress.Failed("Upload interrupted"), engine.progress.value)
        assertFalse(transport.hasPendingWrite())
    }

    private class FakeBandTransport : BandTransport {
        private val incoming = MutableSharedFlow<MbbPacket>()
        override val incomingPackets: SharedFlow<MbbPacket> = incoming
        private val connected = CompletableDeferred<Unit>()
        private val writes = Channel<ByteArray>(Channel.UNLIMITED)
        val writeAttempts = mutableListOf<ByteArray>()

        override suspend fun ensureConnected(): Boolean {
            connected.complete(Unit)
            return true
        }

        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket {
            writes.send(mbbPayload)
            return MbbPacket(0x28, 0x02, hex("04 01 0D 7F 04 00 01 86 A0"), false, 100000L)
        }

        override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
            writeAttempts.add(mbbPayload)
            writes.send(mbbPayload)
            return true
        }

        fun closeWriteChannel() {
            writes.close()
        }

        suspend fun nextWrite(): ByteArray = writes.receive()

        fun hasPendingWrite(): Boolean = writes.tryReceive().isSuccess

        suspend fun expectFileDeclaration(fileSize: Int) {
            connected.await()
            assertFalse(hasPendingWrite())
            emit(0x01) {
                putUtf8(0x01, FILE_NAME)
                putByte(0x02, FILE_TYPE)
            }
            assertDeclaration(nextWrite(), fileSize)
        }

        suspend fun requestWindow(offset: Long, bytes: Long, bitmap: ByteArray? = null) = emit(0x05) {
            putByte(0x01, FILE_ID)
            putU32BE(0x02, offset)
            putU32BE(0x03, bytes)
            if (bitmap != null) putBytes(0x04, bitmap)
        }

        suspend fun emit(command: Int, body: TlvBuilder.() -> Unit) {
            incoming.emit(MbbPacket(0x28, command, tlv(body), false, -1L))
        }
    }

    private companion object {
        const val FILE_ID = 13
        const val FILE_NAME = "synthetic.bin"
        const val FILE_TYPE = CommonUploadEngine.FILE_TYPE_MAGIC_WF

        fun hex(value: String): ByteArray =
            value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

        fun assertHex(expected: String, actual: ByteArray) = assertArrayEquals(hex(expected), actual)

        fun tlv(build: TlvBuilder.() -> Unit): ByteArray = TlvBuilder().apply(build).toByteArray()

        fun fields(message: ByteArray, service: Int, command: Int): List<Pair<Int, ByteArray>> {
            assertArrayEquals(byteArrayOf(service.toByte(), command.toByte()), message.copyOfRange(0, 2))
            return fields(message.copyOfRange(2, message.size))
        }

        fun fields(body: ByteArray): List<Pair<Int, ByteArray>> = buildList {
            val cursor = TlvCursor(body)
            while (cursor.next()) add(cursor.tag to cursor.copyValue())
            assertTrue(cursor.valid)
        }

        fun assertDeclaration(message: ByteArray, fileSize: Int) {
            val fields = fields(message, 0x28, 0x02)
            assertEquals(listOf(0x01, 0x02, 0x03, 0x0A), fields.map { it.first })
            assertEquals(FILE_NAME, fields[0].second.toString(Charsets.UTF_8))
            assertEquals(4, fields[1].second.size)
            assertEquals(fileSize.toLong(), TlvCodec.readUnsignedBE(fields[1].second, 0, 4))
            assertHex("0D", fields[2].second)
            assertEquals(0, fields[3].second.size)
        }

        fun assertChunk(message: ByteArray, header: String, file: ByteArray, start: Int, end: Int) {
            assertArrayEquals(hex(header) + file.copyOfRange(start, end), message)
        }

        fun assertCancel(message: ByteArray) {
            val fields = fields(message, 0x28, 0x09)
            assertEquals(listOf(0x01, 0x02), fields.map { it.first })
            assertHex("0D", fields[0].second)
            assertEquals(FILE_NAME, fields[1].second.toString(Charsets.UTF_8))
        }
    }
}
