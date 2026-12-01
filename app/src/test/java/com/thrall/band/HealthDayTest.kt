package com.thrall.band

import com.thrall.band.data.HealthDay
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.data.dailyExerciseSeconds
import com.thrall.band.data.pickerDate
import com.thrall.band.data.recordedActivityHours
import com.thrall.band.data.toPickerMillis
import com.thrall.band.ui.nearestTimestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class HealthDayTest {
    @Test
    fun activityHoursCountDistinctLocalHoursWithStepsAndPreserveMissingData() {
        val date = LocalDate.of(2026, 11, 28)
        val window = HealthDayWindow(date, ZoneId.of("Asia/Hong_Kong"))
        fun sample(seconds: Long, steps: Int) = MinuteSampleEntity(window.startSec + seconds, "STEPS", steps, 0)
        val day = HealthDay(date, minutes = listOf(
            sample(-60, 40), sample(61, 20), sample(120, 5),
            sample(3_600, 0), sample(7_200, 4), sample(86_400, 10)
        ))
        val hourly = day.hourlySteps(window)
        assertEquals(listOf(25, 0, 4, null), hourly.take(4))
        assertEquals(2, hourly.recordedActivityHours())
        assertEquals(0, HealthDay(date, minutes = listOf(sample(3_600, 0))).hourlySteps(window).recordedActivityHours())
        assertNull(HealthDay(date).hourlySteps(window).recordedActivityHours())
    }

    @Test
    fun exerciseIncludesDetectedActivityAndClipsOverlapsAndMidnight() {
        val date = LocalDate.of(2026, 11, 28)
        val window = HealthDayWindow(date)
        val start = window.startSec
        val workout = WorkoutSummaryEntity(1, 0, start, 1800, 0, 0, 0, 0)
        val logged = HealthDay(date, workouts = listOf(workout))
        assertEquals(1800L, logged.exerciseSeconds(window))
        val detected = listOf(
            IntensityStateEntity(start - 30, start + 400, 1),
            IntensityStateEntity(start + 390, start + 720, 2),
            IntensityStateEntity(start + 720, start + 900, 6)
        )
        assertEquals(720L, logged.copy(intensity = detected).exerciseSeconds(window))
        assertEquals(0L, HealthDay(date).exerciseSeconds(window))
    }

    @Test
    fun chartSelectionKeepsTiesGapsAndEdges() {
        val times = listOf(10L, 20L, 20L, 40L)
        assertEquals(10L, times.nearestTimestamp(15, 5))
        assertEquals(20L, times.nearestTimestamp(20, 0))
        assertEquals(40L, times.nearestTimestamp(43, 3))
        assertEquals(10L, times.nearestTimestamp(8, 2))
        assertNull(times.nearestTimestamp(30, 9))
        assertNull(emptyList<Long>().nearestTimestamp(10, 5))
    }

    @Test
    fun periodExerciseMatchesEachDayAcrossFallBackAndMidnight() {
        val zone = ZoneId.of("America/New_York")
        val days = (0L..4L).map { HealthDayWindow(LocalDate.of(2026, 10, 31).plusDays(it), zone) }
        val start = days.first().startSec
        val states = listOf(IntensityStateEntity(start - 60, start + 300, 1),
            IntensityStateEntity(start + 250, start + 480, 3),
            IntensityStateEntity(days[1].startSec, days[1].endSec + 200, 9))
        val workouts = listOf(WorkoutSummaryEntity(1, 0, start - 120, 4 * 86400, 0, 0, 0, 0))
        val totals = dailyExerciseSeconds(states, workouts, start, days.last().endSec + 1, zone)
        for (day in days) {
            val expected = HealthDay(day.date, intensity = states, workouts = workouts).exerciseSeconds(day)
            assertEquals(expected.takeIf { it > 0 }, totals[day.date])
        }
    }

    @Test
    fun datePickerUsesUtcWhileDatabaseUsesTheLocalCalendarDay() {
        val date = LocalDate.of(2026, 11, 27)
        val hongKong = HealthDayWindow(date, ZoneId.of("Asia/Hong_Kong"))
        assertEquals(date, pickerDate(date.toPickerMillis()))
        assertEquals(8 * 3_600L, date.toPickerMillis() / 1_000 - hongKong.startSec)
        val winterTimeChange = HealthDayWindow(LocalDate.of(2026, 11, 1), ZoneId.of("America/New_York"))
        assertEquals(25 * 3_600L, winterTimeChange.endSec - winterTimeChange.startSec + 1)
        assertEquals(
            winterTimeChange.endSec + 1,
            HealthDayWindow(winterTimeChange.date.plusDays(1), winterTimeChange.zone).startSec
        )
    }

    @Test
    fun historicalActivityCanUseMinutesAndMissingMetricsStayEmpty() {
        val date = LocalDate.of(2026, 11, 27)
        val epoch = HealthDayWindow(date).startSec
        val day = HealthDay(date, minutes = listOf(
            MinuteSampleEntity(epoch, "STEPS", 100, 0),
            MinuteSampleEntity(epoch + 60, "STEPS", 33, 0),
            MinuteSampleEntity(epoch, "CALORIES", 12, 0)
        ))
        assertEquals(133, day.steps)
        assertNull(day.calories)
        assertNull(day.activeMinutes)
        assertNull(HealthDay(date).steps)
    }
}
