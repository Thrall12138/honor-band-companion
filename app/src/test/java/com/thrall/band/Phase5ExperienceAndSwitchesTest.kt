package com.thrall.band

import com.thrall.band.ble.BandFindPhoneController
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.protocol.ActivityRemindParsed
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.HeartRateSwitchParsed
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.SleepScoreEstimator
import com.thrall.band.ble.protocol.SleepSwitchParsed
import com.thrall.band.ble.protocol.Spo2SwitchParsed
import com.thrall.band.data.DailySummaryEntity
import com.thrall.band.data.HealthDataExporter
import com.thrall.band.data.HealthDataImporter
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.OfflineHealthBackup
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.WorkoutSummaryEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase5ExperienceAndSwitchesTest {
    @Test
    fun activityReminderParsesWrappedAndFlatStatus() {
        val flat = body {
            putByte(0x02, 2)
            putByte(0x03, 60)
            putU16BE(0x04, 0x0830)
            putU16BE(0x05, 0x1735)
            putByte(0x06, 0x55)
        }
        val expected = ActivityRemindParsed(true, 60, 0x0830, 0x1735, 0x55)
        assertEquals(expected, HealthProtocol.parseActivityRemind(flat))
        assertEquals(expected, HealthProtocol.parseActivityRemind(wrap(flat)))
        assertArrayEquals(bytes(0x07, 0x06, 0x01, 0), HealthProtocol.buildGetActivityRemindRequest())

        val differentFlatValues = flat.copyOf().also { it[2] = 0 }
        assertEquals(expected.copy(enabled = false), HealthProtocol.parseActivityRemind(differentFlatValues))
        assertEquals(expected, HealthProtocol.parseActivityRemind(differentFlatValues + wrap(flat)))
    }

    @Test
    fun healthStatusRejectsMalformedMissingAndWrongWidthFields() {
        val sleepStatus = body { putByte(0x02, 1) }
        val truncated = sleepStatus + bytes(0x03, 0x01)
        assertNull(HealthProtocol.parseSleepSwitchStatus(truncated))
        assertNull(HealthProtocol.parseSleepSwitchStatus(wrap(truncated)))
        assertNull(HealthProtocol.parseSleepSwitchStatus(wrap(sleepStatus) + bytes(0x03, 0x01)))
        assertNull(HealthProtocol.parseSleepSwitchStatus(body { putU16BE(0x02, 1) }))
        assertNull(HealthProtocol.parseActivityRemind(sleepStatus))
        assertNull(HealthProtocol.parseHeartRateSwitchStatus(sleepStatus))
        assertNull(HealthProtocol.parseSpo2SwitchStatus(sleepStatus))
        assertNull(HealthProtocol.parseHrvDetectionSwitchStatus(sleepStatus))
    }

    @Test
    fun heartRateStatusAndSetRequestsUseTheirAssignedFields() {
        val flat = body {
            putByte(0x02, 1)
            putByte(0x03, 185)
            putByte(0x04, 0)
            putByte(0x05, 45)
            putByte(0x06, 0)
            putByte(0x07, 3)
        }
        val expected = HeartRateSwitchParsed(true, 185, false, 45, false, true)
        assertEquals(expected, HealthProtocol.parseHeartRateSwitchStatus(flat))
        assertEquals(expected, HealthProtocol.parseHeartRateSwitchStatus(wrap(flat)))
        assertArrayEquals(bytes(0x07, 0x2F, 0x01, 0), HealthProtocol.buildGetHeartRateSwitchStatusRequest())
        assertToggleRequest(0x07, 0x1C, HealthProtocol::buildSetContinuousHeartRateRequest)
        assertToggleRequest(0x07, 0x17, HealthProtocol::buildSetAutoHeartRateRequest)
    }

    @Test
    fun spo2StatusAndSetRequestUseTheirAssignedFields() {
        val flat = body {
            putByte(0x02, 0)
            putByte(0x03, 2)
            putByte(0x04, 91)
        }
        val expected = Spo2SwitchParsed(false, true, 91)
        assertEquals(expected, HealthProtocol.parseSpo2SwitchStatus(flat))
        assertEquals(expected, HealthProtocol.parseSpo2SwitchStatus(wrap(flat)))
        assertArrayEquals(bytes(0x07, 0x30, 0x01, 0), HealthProtocol.buildGetSpo2SwitchStatusRequest())
        assertToggleRequest(0x07, 0x24, HealthProtocol::buildSetContinuousBloodOxygenRequest)
    }

    @Test
    fun sleepStatusAndSetRequestUseTheirAssignedFields() {
        assertEquals(SleepSwitchParsed(true), HealthProtocol.parseSleepSwitchStatus(body { putByte(0x02, 2) }))
        assertEquals(SleepSwitchParsed(false), HealthProtocol.parseSleepSwitchStatus(wrap(body { putByte(0x02, 0) })))
        assertArrayEquals(bytes(0x07, 0x31, 0x01, 0), HealthProtocol.buildGetSleepSwitchStatusRequest())
        assertToggleRequest(0x07, 0x16, HealthProtocol::buildSetSciSleepRequest)
    }

    @Test
    fun hrvDetectionStatusAndSetRequestUseTheirAssignedFields() {
        assertEquals(true, HealthProtocol.parseHrvDetectionSwitchStatus(wrap(body { putByte(0x01, 255) })))
        assertEquals(false, HealthProtocol.parseHrvDetectionSwitchStatus(body { putByte(0x01, 0) }))
        assertArrayEquals(bytes(0x07, 0x3F, 0x01, 0), HealthProtocol.buildQueryHrvDetectionSwitchStatusRequest())
        assertToggleRequest(0x07, 0x40, HealthProtocol::buildSetHrvDetectionSwitchStatusRequest)
    }

    @Test
    fun motionGoalRequestHasNestedStructsAndDefaultTargets() {
        val expected = bytes(
            0x07, 0x01, 0x81, 0x1E, 0x82, 0x1C,
            0x03, 0x01, 0x01,
            0x04, 0x01, 0x01,
            0x05, 0x04, 0x00, 0x00, 0x27, 0x10,
            0x06, 0x04, 0x00, 0x00, 0x01, 0xF4,
            0x07, 0x04, 0x00, 0x00, 0x1B, 0x58,
            0x08, 0x02, 0x00, 0x1E
        )
        assertArrayEquals(expected, HealthProtocol.buildSetMotionGoalRequest(stepGoal = 10_000, calorieGoal = 500))
        expected[expected.lastIndex] = 45
        assertArrayEquals(expected, HealthProtocol.buildSetMotionGoalRequest(stepGoal = 10_000, calorieGoal = 500, activeMinutes = 45))
    }

    @Test
    fun doNotDisturbRequestUsesSettingsService() {
        assertToggleRequest(0x01, 0xA3, SettingProtocol::buildSetDoNotDisturbRequest)
    }

    @Test
    fun findPhoneEventDistinguishesStopFromMalformedAndActionEncodesBothValues() {
        assertEquals(true, SettingProtocol.parseFindPhoneEvent(bytes(0x01, 1, 1)))
        for (value in listOf(0, 2, 255)) {
            assertEquals(false, SettingProtocol.parseFindPhoneEvent(bytes(0x01, 1, value)))
        }
        assertNull(SettingProtocol.parseFindPhoneEvent(bytes(0x02, 1, 1)))
        assertNull(SettingProtocol.parseFindPhoneEvent(bytes(0x01, 2, 0, 1)))
        assertNull(SettingProtocol.parseFindPhoneEvent(bytes(0x01, 1, 1, 0x02)))
        assertArrayEquals(bytes(0x0B, 0x02, 0x01, 1, 2), SettingProtocol.buildFindPhoneActionRequest())
        assertArrayEquals(bytes(0x0B, 0x02, 0x01, 1, 1), SettingProtocol.buildFindPhoneActionRequest(stop = false))
    }

    @Test
    fun findPhoneControllerReceivesRingAndStopAndSendsAckAfterLocalStop() = runTest {
        val transport = FakeBandTransport()
        val states = mutableListOf<Boolean>()
        val logs = mutableListOf<String>()
        val controller = BandFindPhoneController(transport, { states.add(it) }, { logs.add(it) })
        controller.start(backgroundScope)
        controller.start(backgroundScope)

        transport.emitFindPhone(bytes(0x01, 1, 1))
        transport.emitFindPhone(bytes(0x01, 1, 2))
        transport.emitFindPhone(bytes(0x01, 1, 1))
        runCurrent()
        assertEquals(listOf(true, false, true), states)

        transport.onRequest = { assertEquals(false, states.last()) }
        assertTrue(controller.stopPhoneRingAndAck())
        assertEquals(listOf(true, false, true, false), states)
        assertArrayEquals(bytes(0x0B, 0x02, 0x01, 1, 2), transport.requests.single())
        assertEquals(
            listOf(
                "FIND_PHONE_EVENT ring=true",
                "FIND_PHONE_EVENT ring=false",
                "FIND_PHONE_EVENT ring=true",
                "FIND_PHONE_STOP_ACK ok=true"
            ),
            logs
        )
    }

    @Test
    fun findPhoneControllerIgnoresEncryptedUnrelatedAndMalformedEvents() = runTest {
        val transport = FakeBandTransport()
        val states = mutableListOf<Boolean>()
        BandFindPhoneController(transport, { states.add(it) }, {}).start(backgroundScope)
        transport.emitFindPhone(bytes(0x01, 1, 1))
        runCurrent()

        val stop = MbbPacket(0x0B, 0x01, bytes(0x01, 1, 2), false, -1L)
        transport.emit(stop.copy(isEncrypted = true))
        transport.emit(stop.copy(serviceId = 0x01))
        transport.emit(stop.copy(commandId = 0x02))
        transport.emitFindPhone(bytes(0x01, 1))
        runCurrent()

        assertEquals(listOf(true), states)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun findPhoneControllerStopsLocallyWhenDisconnectedAndRejectsFailedAcks() = runTest {
        val transport = FakeBandTransport()
        val states = mutableListOf<Boolean>()
        val controller = BandFindPhoneController(transport, { states.add(it) }, {})
        transport.connected = false
        assertFalse(controller.stopPhoneRingAndAck())
        assertEquals(listOf(false), states)
        assertTrue(transport.requests.isEmpty())

        transport.connected = true
        transport.reply = transport.reply?.copy(errorCode = SettingProtocol.STATUS_UNSUPPORTED)
        assertFalse(controller.stopPhoneRingAndAck())
        assertEquals(listOf(false, false), states)
        assertArrayEquals(bytes(0x0B, 0x02, 0x01, 1, 2), transport.requests.single())
    }

    @Test
    fun sleepScoreUsesPositiveFirmwareScoreAndClampsIt() {
        assertEquals(83 to false, SleepScoreEstimator.resolveDisplayScore(83, 0, 0, 0, 0))
        assertEquals(100 to false, SleepScoreEstimator.resolveDisplayScore(255, 0, 0, 0, 0))
    }

    @Test
    fun sleepScoreRequiresThirtyMinutesAsleep() {
        assertEquals(0 to false, SleepScoreEstimator.resolveDisplayScore(0, -5, 29, 0, 200))
        assertEquals(40 to true, SleepScoreEstimator.resolveDisplayScore(0, 0, 30, 0, 200))
    }

    @Test
    fun sleepScoreEstimatesFullSleepAndCapsTheUpperBound() {
        assertEquals(92 to true, SleepScoreEstimator.resolveDisplayScore(0, 88, 232, 80, 100))
        assertEquals(98 to true, SleepScoreEstimator.resolveDisplayScore(0, 99, 261, 90, -1))
    }

    @Test
    fun jsonBackupSerializesMetadataAndEveryEntityFieldWithEscaping() {
        val modelSuffix = "\u6d4b\u8bd5"
        val backup = OfflineHealthBackup(
            exportedAtEpochSec = 1_700_000_000L,
            model = "Band \"A\"\\Pro\n$modelSuffix",
            firmwareVersion = "1.2.3\r\t\u0000\u001f",
            dailySummaries = listOf(DailySummaryEntity(100L, 1234, 150, 675, 42, 3, null, 101L)),
            sleepSessions = listOf(SleepSessionEntity(100L, 102L, 103L, 92, 89, 84, 88, 232, 80, 100, 10)),
            hrvSamples = listOf(HrvSampleEntity(104L, 105L, 2, 34.5f, 18.25f, 7)),
            workouts = listOf(WorkoutSummaryEntity(3, 4, 106L, 321, 1500, 110, 132, 12))
        )
        val expected = """
            {"exportedAtEpochSec":1700000000,"model":"Band \"A\"\\Pro\n$modelSuffix","firmwareVersion":"1.2.3\r\t\u0000\u001f",
            "dailySummaries":[{"dayEpochSec":100,"totalSteps":1234,"totalCalories":150,"totalDistanceMeters":675,
            "activeMinutes":42,"climbHeightMeters":3,"restingHr":null,"updatedAtEpochSec":101}],
            "sleepSessions":[{"sessionDaySec":100,"sleepStartSec":102,"sleepEndSec":103,"sleepScore":92,
            "breathingScore":89,"continuityScore":84,"deepMinutes":88,"lightMinutes":232,"remMinutes":80,"awakeMinutes":100,"napMinutes":10}],
            "hrvSamples":[{"startEpochSec":104,"endEpochSec":105,"algVersion":2,"sdnn":34.5,"rmssd":18.25,"frameIndex":7}],
            "workouts":[{"recordId":3,"sportType":4,"startEpochSec":106,"durationSec":321,"distanceMeters":1500,
            "calories":110,"avgHr":132,"paceIndex":12}]}
        """.trimIndent().replace("\n", "")
        assertEquals(backup, HealthDataImporter.parse(expected))
        val detailed = backup.copy(
            minuteSamples = listOf(MinuteSampleEntity(61L, "heart_rate", 68, 1)),
            sleepSegments = listOf(SleepSegmentEntity(100L, 102L, 60, 1)),
            intensityStates = listOf(IntensityStateEntity(61L, 120L, 2)),
            workoutPaces = listOf(WorkoutPaceEntity(3, 1, 500, 0, 274)),
            workoutDetailPoints = listOf(WorkoutDetailPointEntity(3, 107L, 132, null, null, 15, -9, null, null, null, 2))
        )
        assertEquals(detailed, HealthDataImporter.parse(HealthDataExporter.toJson(detailed)))
    }

    @Test
    fun jsonBackupWritesEmptyArraysAndValidNumbersAcrossMultipleRows() {
        val backup = OfflineHealthBackup(
            exportedAtEpochSec = 0L,
            model = "",
            firmwareVersion = "",
            dailySummaries = emptyList(),
            sleepSessions = emptyList(),
            hrvSamples = listOf(
                HrvSampleEntity(1L, 2L, 3, Float.NaN, Float.POSITIVE_INFINITY, 4),
                HrvSampleEntity(5L, 6L, 3, 7.5f, 8.25f, 4)
            ),
            workouts = emptyList()
        )
        val expected = """
            {"exportedAtEpochSec":0,"model":"","firmwareVersion":"","dailySummaries":[],"sleepSessions":[],
            "hrvSamples":[{"startEpochSec":1,"endEpochSec":2,"algVersion":3,"sdnn":null,"rmssd":null,"frameIndex":4},
            {"startEpochSec":5,"endEpochSec":6,"algVersion":3,"sdnn":7.5,"rmssd":8.25,"frameIndex":4}],"workouts":[]}
        """.trimIndent().replace("\n", "")
        val validSamples = backup.copy(hrvSamples = backup.hrvSamples.drop(1))
        assertEquals(validSamples, HealthDataImporter.parse(expected))
        assertEquals(validSamples, HealthDataImporter.parse(HealthDataExporter.toJson(backup)))
    }

    @Test
    fun csvBackupSortsByDayAndLeavesMissingRestingHeartRateBlank() {
        val older = DailySummaryEntity(100L, 20, 8, 15, 3, 2, null, 110L)
        val newer = DailySummaryEntity(200L, 30, 9, 24, 4, 3, 58, 210L)
        val header = "dayEpochSec,steps,calories,distanceMeters,activeMinutes,climbHeightMeters,restingHr\n"
        assertEquals(header, HealthDataExporter.dailySummariesToCsv(emptyList()))
        assertEquals(
            header + "100,20,8,15,3,2,\n" + "200,30,9,24,4,3,58\n",
            HealthDataExporter.dailySummariesToCsv(listOf(newer, older))
        )
        val restored = HealthDataImporter.parse("\uFEFF" + header + "100,20,8,15,3,2,\n200,30,9,24,4,3,58")
        assertEquals(listOf(older.copy(updatedAtEpochSec = 0), newer.copy(updatedAtEpochSec = 0)), restored.dailySummaries)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            HealthDataImporter.parse(header + "100,20,8,15,3,2,\n200,bad,9,24,4,3,58")
        }
    }

    private class FakeBandTransport : BandTransport {
        private val incoming = MutableSharedFlow<MbbPacket>()
        override val incomingPackets: SharedFlow<MbbPacket> = incoming
        val requests = mutableListOf<ByteArray>()
        var connected = true
        var reply: MbbPacket? = MbbPacket(0x0B, 0x02, byteArrayOf(), false, SettingProtocol.STATUS_SUCCESS)
        var onRequest: () -> Unit = {}

        override suspend fun ensureConnected(): Boolean = connected

        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
            requests.add(mbbPayload)
            onRequest()
            return reply
        }

        override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean = error("Unexpected no-reply write")

        suspend fun emit(packet: MbbPacket) = incoming.emit(packet)

        suspend fun emitFindPhone(body: ByteArray) = emit(MbbPacket(0x0B, 0x01, body, false, -1L))
    }

    private fun wrap(fields: ByteArray): ByteArray = body { putBytes(0x81, fields) }

    private fun body(build: TlvBuilder.() -> Unit): ByteArray = TlvBuilder().apply(build).toByteArray()

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun assertToggleRequest(service: Int, command: Int, build: (Boolean) -> ByteArray) {
        assertArrayEquals(bytes(service, command, 0x01, 0x01, 1), build(true))
        assertArrayEquals(bytes(service, command, 0x01, 0x01, 0), build(false))
    }
}
