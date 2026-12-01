package com.thrall.band.data

import androidx.sqlite.db.SimpleSQLiteQuery
import java.time.LocalDate
import java.time.ZoneId

data class DailyMinuteTotals(
    val dayStart: Long, val total: Long, val mean: Double, val activeHours: Int, val low: Int, val high: Int
)

internal data class DailyMetricQuery(val code: String, val range: IntRange = 0..Int.MAX_VALUE)

private fun dayBounds(from: LocalDate, until: LocalDate, zone: ZoneId): List<Long> {
    val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { it < until }.toList()
    require(dates.isNotEmpty() && dates.size <= 366)
    return dates.flatMap { date ->
        listOf(date.atStartOfDay(zone).toEpochSecond(), date.plusDays(1).atStartOfDay(zone).toEpochSecond())
    }
}

internal fun dailyMetricQuery(from: LocalDate, until: LocalDate, zone: ZoneId, metric: DailyMetricQuery): SimpleSQLiteQuery {
    val bounds = dayBounds(from, until, zone)
    val values = List(bounds.size / 2) { "(?, ?)" }.joinToString(", ")
    val arguments = bounds + listOf(metric.code, metric.range.first, metric.range.last)
    return SimpleSQLiteQuery(
        """
        WITH days(dayStart, dayEnd) AS (VALUES $values)
        SELECT dayStart, SUM(valueInt) AS total, AVG(valueInt) AS mean, MIN(valueInt) AS low, MAX(valueInt) AS high,
            COUNT(DISTINCT CASE WHEN valueInt > 0 THEN (epochMinuteSec - dayStart) / 3600 END) AS activeHours
        FROM days JOIN minute_samples ON epochMinuteSec >= dayStart AND epochMinuteSec < dayEnd
        WHERE metricCode = ? AND valueInt BETWEEN ? AND ?
        GROUP BY dayStart ORDER BY dayStart
        """.trimIndent(), arguments.toTypedArray()
    )
}

internal fun healthDatesQuery(from: LocalDate, until: LocalDate, zone: ZoneId): SimpleSQLiteQuery {
    val bounds = dayBounds(from, until, zone)
    val values = List(bounds.size / 2) { "(?, ?)" }.joinToString(", ")
    return SimpleSQLiteQuery(
        """
        WITH days(dayStart, dayEnd) AS (VALUES $values)
        SELECT dayStart FROM days
        WHERE EXISTS (SELECT 1 FROM daily_summary WHERE dayEpochSec >= dayStart AND dayEpochSec < dayEnd)
           OR EXISTS (SELECT 1 FROM minute_samples WHERE epochMinuteSec >= dayStart AND epochMinuteSec < dayEnd)
           OR EXISTS (SELECT 1 FROM hrv_samples WHERE startEpochSec >= dayStart AND startEpochSec < dayEnd
                      AND sdnn BETWEEN 0.5 AND 500 AND rmssd BETWEEN 0.5 AND 500)
           OR EXISTS (SELECT 1 FROM sleep_sessions
                      WHERE (CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) >= dayStart
                        AND (CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) < dayEnd)
           OR EXISTS (SELECT 1 FROM workout_summaries WHERE startEpochSec < dayEnd
                        AND (startEpochSec >= dayStart OR startEpochSec + durationSec > dayStart))
           OR EXISTS (SELECT 1 FROM intensity_states WHERE startEpochSec < dayEnd AND endEpochSec > dayStart)
        """.trimIndent(), bounds.toTypedArray()
    )
}
