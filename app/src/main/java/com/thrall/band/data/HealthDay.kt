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
    val sleepHrv: SleepHrvAverage? = null
) {
    val steps: Int?
        get() = summary?.totalSteps ?: minutes.filter { it.metricCode == "STEPS" && it.valueInt >= 0 }
            .takeIf { it.isNotEmpty() }?.sumOf { it.valueInt }
    val calories: Int? get() = summary?.totalCalories
    val activeMinutes: Int? get() = summary?.activeMinutes
    val distanceMeters: Int? get() = summary?.totalDistanceMeters
    val workoutDurationSec: Long?
        get() = workouts.sumOf { it.durationSec.coerceAtLeast(0).toLong() }.takeIf { it > 0 }

    fun hourlySteps(window: HealthDayWindow): List<Int?> {
        val hours = MutableList<Int?>(24) { null }
        for (sample in minutes) {
            if (sample.metricCode != "STEPS" || sample.valueInt < 0 ||
                sample.epochMinuteSec !in window.startSec..window.endSec
            ) continue
            val hour = Instant.ofEpochSecond(sample.epochMinuteSec).atZone(window.zone).hour
            hours[hour] = (hours[hour] ?: 0) + sample.valueInt
        }
        return hours
    }
}

internal fun List<Int?>.recordedActivityHours(): Int? =
    count { it != null && it > 0 }.takeIf { any { bucket -> bucket != null } }
