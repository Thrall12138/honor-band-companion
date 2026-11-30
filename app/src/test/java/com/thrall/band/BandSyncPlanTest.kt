package com.thrall.band

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.WorkoutProtocol
import com.thrall.band.data.SyncDataset
import com.thrall.band.data.BandSyncCoordinator
import com.thrall.band.data.ForegroundStepPull
import com.thrall.band.data.SyncOutcome
import com.thrall.band.data.SyncReport
import com.thrall.band.data.datasetsForReport
import com.thrall.band.data.foregroundStepPull
import com.thrall.band.data.hasOffsetChangeBeforeMidnight
import com.thrall.band.data.incrementalWindows
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class BandSyncPlanTest {
    @Test
    fun foregroundRequiresTimeAndComparableStepDeltaOrUsesElapsedFallback() {
        val now = 10_000L
        assertEquals(ForegroundStepPull.RECENT, foregroundStepPull(null, now, null, null))
        assertEquals(ForegroundStepPull.RECENT, foregroundStepPull(now - 5399, now, 100, 500))
        assertEquals(ForegroundStepPull.BELOW_STEP_THRESHOLD, foregroundStepPull(now - 5400, now, 100, 199))
        assertEquals(ForegroundStepPull.STEP_DELTA_MET, foregroundStepPull(now - 5400, now, 100, 200))
        assertEquals(ForegroundStepPull.ELAPSED_ONLY, foregroundStepPull(now - 5400, now, 100, 99))
        assertEquals(ForegroundStepPull.ELAPSED_ONLY, foregroundStepPull(now - 5400, now, null, null))
    }

    @Test
    fun foregroundAndManualJoinActiveReadWhileReportsQueueOneFollowUp() = runBlocking {
        val motion = setOf(SyncDataset.MOTION)
        val work = BandSyncCoordinator.SessionWork(BandSession(1, "band"))
        work.enqueue(motion)
        assertEquals(motion, work.take())
        assertFalse(work.beginForegroundCheck())
        work.enqueueForegroundMotion()

        val refresh = CompletableDeferred<SyncReport>()
        work.enqueue(motion + SyncDataset.SLEEP, refresh)
        work.enqueue(motion)
        work.enqueue(motion)
        val motionRead = SyncDataset.MOTION to SyncOutcome.READ
        work.finish(SyncReport(true, mapOf(motionRead)))
        assertFalse(refresh.isCompleted)
        assertEquals(motion + SyncDataset.SLEEP, work.take())
        val sleepRead = SyncDataset.SLEEP to SyncOutcome.EMPTY
        work.finish(SyncReport(true, mapOf(motionRead, sleepRead)))
        assertEquals(SyncReport(true, mapOf(motionRead, sleepRead)), refresh.await())
        assertTrue(work.take().isEmpty())

        val interrupted = CompletableDeferred<SyncReport>()
        work.enqueue(motion, interrupted)
        work.close()
        assertEquals(SyncReport(false), interrupted.await())
    }

    @Test
    fun reportsRouteEverySetBitAndDoNotMistakeOrdinarySleepForScientificSleep() {
        val body = TlvBuilder().putU32BE(1, 0x1002e).toByteArray()
        val bits = requireNotNull(HealthProtocol.parseDataAvailability(body))
        assertEquals(setOf(
            SyncDataset.DAILY, SyncDataset.MOTION, SyncDataset.INTENSITY, SyncDataset.HRV,
            SyncDataset.STRESS, SyncDataset.SLEEP, SyncDataset.WORKOUT, SyncDataset.RECOVERY
        ), datasetsForReport(bits))
        assertFalse(SyncDataset.SLEEP in datasetsForReport(0x03))
        assertEquals(setOf(SyncDataset.WORKOUT, SyncDataset.RECOVERY), datasetsForReport(0x28))
        assertEquals(setOf(SyncDataset.BODY_ENERGY), datasetsForReport(0x0200))
        assertNull(HealthProtocol.parseDataAvailability(byteArrayOf(1, 2, 0)))
        assertArrayEquals(
            byteArrayOf(7, 0x0e, 0x81.toByte(), 14, 2, 5, 1, 3, 0, 0x64, 4, 2, 5, 4, 3, 0x0e, 0x10, 4),
            HealthProtocol.buildDataReportThresholdRequest()
        )
    }

    @Test
    fun historyWindowsOnlyAdvanceThroughCompletedRangesAndOverlapLateSamples() {
        val zone = ZoneId.of("Asia/Hong_Kong")
        val now = Instant.parse("2026-11-28T05:00:00Z").epochSecond
        val firstAttempt = incrementalWindows(SyncDataset.MOTION, null, now, zone).toList()
        assertTrue(firstAttempt.size > 1)
        assertEquals(now, firstAttempt.last().last)
        firstAttempt.zipWithNext().forEach { (current, next) -> assertEquals(current.last + 1, next.first) }
        val confirmed = firstAttempt.first().last
        val retry = incrementalWindows(SyncDataset.MOTION, confirmed, now, zone).toList()
        assertEquals(confirmed - 3_600, retry.first().first)
        assertTrue(retry.any { firstAttempt[1].first in it })
        assertEquals(now, retry.last().last)
        assertEquals(firstAttempt, incrementalWindows(SyncDataset.MOTION, now + 7200, now, zone).toList())
        assertEquals(
            LocalDate.of(2026, 11, 27).atStartOfDay(zone).toEpochSecond(),
            incrementalWindows(SyncDataset.STRESS, null, now, zone).first().first
        )
    }

    @Test
    fun clockFollowsLocalHalfHourOffsetAndWatchesOnlyTheUpcomingDstTransition() {
        val now = Instant.parse("2024-03-10T06:00:00Z")
        val newYork = ZoneId.of("America/New_York")
        assertTrue(hasOffsetChangeBeforeMidnight(now, newYork))
        assertFalse(hasOffsetChangeBeforeMidnight(now.plusSeconds(7_200), newYork))
        assertFalse(hasOffsetChangeBeforeMidnight(now, ZoneId.of("Asia/Hong_Kong")))
        assertEquals(0x80 to 0x1e, SettingProtocol.encodeTimezoneBytes(
            now.toEpochMilli(), TimeZone.getTimeZone("GMT-00:30")
        ))
        assertArrayEquals(
            byteArrayOf(1, 4, 0x81.toByte(), 6, 2, 1, 1, 3, 1, 1),
            SettingProtocol.buildSetTimeDisplayRequest(dateFormat = 1, timeFormat = 1)
        )
    }

    @Test
    fun incompleteResponsesDoNotAdvanceHistoryAsEmpty() {
        assertEquals(-1, HealthProtocol.parseHrvCount(byteArrayOf(3, 2, 0)))
        assertNull(WorkoutProtocol.parseWorkoutListResult(byteArrayOf(2, 1, 1)))
        assertEquals(emptyList<Any>(), WorkoutProtocol.parseWorkoutListResult(byteArrayOf(2, 1, 0)))
        val emptyWorkoutList = TlvBuilder().putU16BE(2, 0).putContainer(0x85) { putU16BE(6, 0) }.toByteArray()
        assertEquals(emptyList<Any>(), WorkoutProtocol.parseWorkoutListResult(emptyWorkoutList))
        assertNull(WorkoutProtocol.parseRecoveryHeartRateResult(byteArrayOf(0x84.toByte(), 2, 5, 0)))
        val emptyPacePage = TlvBuilder().putContainer(0x81) { putU16BE(2, 3); putU16BE(8, 0) }.toByteArray()
        assertEquals(emptyList<Any>(), WorkoutProtocol.parseWorkoutPaceResult(3, emptyPacePage, 0))
        assertNull(WorkoutProtocol.parseWorkoutPaceResult(3, emptyPacePage, 1))
    }
}
