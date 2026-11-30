package com.thrall.band.data

import androidx.sqlite.db.SimpleSQLiteQuery
import java.time.LocalDate
import java.time.ZoneId

data class DailyMinuteTotals(val dayStart: Long, val total: Long, val mean: Double, val activeHours: Int)

internal data class DailyMetricQuery(val code: String, val range: IntRange = 0..Int.MAX_VALUE)

internal fun dailyMetricQuery(from: LocalDate, until: LocalDate, zone: ZoneId, metric: DailyMetricQuery): SimpleSQLiteQuery {
    val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { it < until }.toList()
    require(dates.isNotEmpty() && dates.size <= 366)
    val values = dates.joinToString(", ") { "(?, ?)" }
    val arguments = dates.flatMap { date ->
        listOf(date.atStartOfDay(zone).toEpochSecond(), date.plusDays(1).atStartOfDay(zone).toEpochSecond())
    } + listOf(metric.code, metric.range.first, metric.range.last)
    return SimpleSQLiteQuery(
        """
        WITH days(dayStart, dayEnd) AS (VALUES $values)
        SELECT dayStart, SUM(valueInt) AS total, AVG(valueInt) AS mean,
            COUNT(DISTINCT CASE WHEN valueInt > 0 THEN (epochMinuteSec - dayStart) / 3600 END) AS activeHours
        FROM days JOIN minute_samples ON epochMinuteSec >= dayStart AND epochMinuteSec < dayEnd
        WHERE metricCode = ? AND valueInt BETWEEN ? AND ?
        GROUP BY dayStart ORDER BY dayStart
        """.trimIndent(), arguments.toTypedArray()
    )
}
