package com.thrall.band

import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.averageHrv
import com.thrall.band.data.mainSleepsByWakeDay
import com.thrall.band.data.sleepTimeline
import com.thrall.band.ui.HealthPeriod
import com.thrall.band.ui.activityTimeBuckets
import com.thrall.band.ui.chartTime
import com.thrall.band.ui.formatActivityCalories
import com.thrall.band.ui.formatWorkoutStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId

class HealthDetailTimelineTest {
    @Test
    fun halfHourBucketsPreserveMissingValuesAndRespectBoundaries() {
        val window = HealthDayWindow(LocalDate.of(2026, 11, 30), ZoneId.of("Asia/Shanghai"))
        val noon = window.startSec + 12 * 3600
        fun row(time: Long, value: Int, metric: String = "CALORIES") = MinuteSampleEntity(time, metric, value, 0)
        val rows = listOf(
            row(noon, 1000), row(noon + 29 * 60, 1900),
            row(noon + 30 * 60, 0), row(noon + 30 * 60, 250, "STEPS"),
            row(window.endSec + 1, 9000), row(window.startSec - 60, 8000)
        )
        val buckets = activityTimeBuckets(rows, window, "CALORIES")
        assertEquals(48, buckets.size)
        assertEquals(noon, buckets[24].startSec)
        assertEquals(2900L, buckets[24].total)
        assertEquals(0L, buckets[25].total)
        assertNull(buckets[23].total)
        assertNull(buckets.last().total)
        assertEquals("24:00", window.chartTime(buckets.last().endSec))
        val kcal = NumberFormat.getNumberInstance().parse(formatActivityCalories(2900))!!
        assertEquals(2.9, kcal.toDouble(), 0.0)
        assertEquals(250L, activityTimeBuckets(rows, window, "STEPS")[25].total)
        val dst = HealthDayWindow(LocalDate.of(2026, 3, 8), ZoneId.of("America/New_York"))
        assertEquals(46, activityTimeBuckets(emptyList(), dst, "STEPS").size)
    }

    @Test
    fun averagesOnlySamplesDuringSleepAcrossMidnight() {
        val zone = ZoneId.of("Asia/Shanghai")
        val wakeDate = LocalDate.of(2026, 11, 30)
        val midnight = wakeDate.atStartOfDay(zone).toEpochSecond()
        val session = SleepSessionEntity(midnight, midnight - 1800, midnight + 1800, 0, 0, 0, 10, 30, 10, 10, 25)
        fun segment(start: Long, seconds: Int, stage: Int) = SleepSegmentEntity(midnight, start, seconds, stage)
        val timeline = requireNotNull(sleepTimeline(session, listOf(
            segment(midnight - 1900, 700, 2), segment(midnight - 1200, 1800, 3),
            segment(midnight + 600, 600, 0), segment(midnight + 1200, 600, 1),
            segment(midnight + 3600, 1500, 4)
        )))
        assertEquals(midnight - 1800, timeline.segments.first().startEpochSec)
        assertEquals(4, timeline.segments.size)
        fun hrv(time: Long, rmssd: Float, sdnn: Float) = HrvSampleEntity(time, time + 60, 0, sdnn, rmssd, 0)
        val overnight = requireNotNull(timeline.averageHrv(listOf(
            hrv(midnight - 1500, 30f, 50f), hrv(midnight + 300, 50f, 70f),
            hrv(midnight + 900, 120f, 120f), hrv(midnight + 1500, Float.NaN, 100f),
            hrv(midnight + 3900, 120f, 120f)
        )))
        assertEquals(40.0, overnight.rmssd, 0.0)
        assertEquals(60.0, overnight.sdnn, 0.0)
        assertTrue(overnight.usesStages)
        assertNull(timeline.averageHrv(listOf(hrv(midnight + 900, 30f, 30f))))
        val shorter = session.copy(sessionDaySec = midnight + 3600, sleepEndSec = midnight + 3600, lightMinutes = 10)
        assertEquals(session, listOf(shorter, session).mainSleepsByWakeDay(zone)[wakeDate])
        assertEquals(wakeDate, HealthPeriod.WEEK.window(wakeDate.plusDays(4)).start)
    }

    @Test
    fun workoutStartFormatsAccordingToSuppliedZoneId() {
        val epochSec = java.time.Instant.parse("2026-11-30T18:15:00Z").epochSecond
        assertEquals("12-01 02:15", formatWorkoutStart(epochSec, ZoneId.of("Asia/Shanghai")))
        assertEquals("11-30 13:15", formatWorkoutStart(epochSec, ZoneId.of("America/New_York")))
    }
}
