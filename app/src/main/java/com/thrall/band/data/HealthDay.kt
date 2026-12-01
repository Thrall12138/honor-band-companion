package com.thrall.band.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

internal data class HealthDayWindow(val date: LocalDate, val zone: ZoneId = ZoneId.systemDefault()) {
    val startSec: Long = date.atStartOfDay(zone).toEpochSecond()
    val endSec: Long = date.plusDays(1).atStartOfDay(zone).toEpochSecond() - 1
}

internal fun LocalDate.toPickerMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

internal fun pickerDate(utcMillis: Long): LocalDate = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()

internal data class HealthDay(
    val date: LocalDate,
    val summary: DailySummaryEntity? = null,
    val minutes: List<MinuteSampleEntity> = emptyList(),
    val hrv: List<HrvSampleEntity> = emptyList(),
    val intensity: List<IntensityStateEntity> = emptyList(),
    val workouts: List<WorkoutSummaryEntity> = emptyList(),
    val sleep: SleepSessionEntity? = null,
    val sleepSegments: List<SleepSegmentEntity> = emptyList(),
    val sleepHrv: SleepHrvAverage? = null,
    val exerciseWorkouts: List<WorkoutSummaryEntity> = workouts
) {
    val steps: Int?
        get() = summary?.totalSteps ?: minutes.filter { it.metricCode == "STEPS" && it.valueInt >= 0 }
            .takeIf { it.isNotEmpty() }?.sumOf { it.valueInt }
    val calories: Int? get() = summary?.totalCalories
    val activeMinutes: Int? get() = summary?.activeMinutes
    val distanceMeters: Int? get() = summary?.totalDistanceMeters
    fun exerciseSeconds(window: HealthDayWindow): Long = exerciseIntervals(window).sumOf { it.last - it.first + 1 }

    fun exerciseIntervals(window: HealthDayWindow): List<LongRange> =
        exerciseIntervals(intensity, exerciseWorkouts, window.startSec, window.endSec + 1)

    fun hourlySteps(window: HealthDayWindow): List<Int?> {
        val hours = MutableList<Int?>(((window.endSec - window.startSec) / 3600).toInt() + 1) { null }
        for (sample in minutes) {
            if (sample.metricCode != "STEPS" || sample.valueInt < 0 ||
                sample.epochMinuteSec !in window.startSec..window.endSec
            ) continue
            val hour = ((sample.epochMinuteSec - window.startSec) / 3600).toInt()
            hours[hour] = (hours[hour] ?: 0) + sample.valueInt
        }
        return hours
    }
}

internal fun List<Int?>.recordedActivityHours(): Int? =
    count { it != null && it > 0 }.takeIf { any { bucket -> bucket != null } }

internal fun dailyExerciseSeconds(
    intensity: List<IntensityStateEntity>, workouts: List<WorkoutSummaryEntity>,
    start: Long, endExclusive: Long, zone: ZoneId
): Map<LocalDate, Long> {
    fun sumByDay(intervals: List<LongRange>): Map<LocalDate, Long> {
        val totals = mutableMapOf<LocalDate, Long>()
        for (interval in intervals) {
            var from = interval.first
            while (from <= interval.last) {
                val day = Instant.ofEpochSecond(from).atZone(zone).toLocalDate()
                val midnight = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
                val until = minOf(midnight, interval.last + 1)
                totals[day] = totals.getOrDefault(day, 0L) + (until - from)
                from = until
            }
        }
        return totals
    }
    val logged = sumByDay(exerciseIntervals(emptyList(), workouts, start, endExclusive))
    val detected = sumByDay(exerciseIntervals(intensity, emptyList(), start, endExclusive))
    // The daily view prefers detected activity for the entire local day.
    return logged + detected
}

internal fun exerciseIntervals(
    intensity: List<IntensityStateEntity>, workouts: List<WorkoutSummaryEntity>, start: Long, endExclusive: Long
): List<LongRange> {
    fun clip(from: Long, until: Long): LongRange? =
        (maxOf(start, from) until minOf(endExclusive, until)).takeUnless { it.isEmpty() }

    val states = intensity.mapNotNull { state ->
        if (state.motionType in 1..4 || state.motionType == 9) clip(state.startEpochSec, state.endEpochSec) else null
    }
    val intervals = states.ifEmpty {
        workouts.mapNotNull { clip(it.startEpochSec, it.startEpochSec + it.durationSec) }
    }
    val merged = mutableListOf<LongRange>()
    for (interval in intervals.sortedBy { it.first }) {
        val previous = merged.lastOrNull()
        if (previous != null && interval.first <= previous.last + 1) {
            merged[merged.lastIndex] = previous.first..maxOf(previous.last, interval.last)
        } else merged.add(interval)
    }
    return merged
}
