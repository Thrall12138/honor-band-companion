package com.thrall.band.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.BODY_ENERGY_METRIC
import com.thrall.band.ble.protocol.STRESS_METRIC_CODE
import com.thrall.band.data.BandRepository
import com.thrall.band.data.DailyMetricQuery
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.exerciseIntervals
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthOrange
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import com.thrall.band.ui.theme.HealthTeal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal typealias PeriodValues = Map<LocalDate, List<Double>>

internal fun BandRepository.observePeriodValues(
    metric: HealthMetric, interval: HealthPeriodWindow, zone: ZoneId
): Flow<PeriodValues> {
    val start = interval.start.atStartOfDay(zone).toEpochSecond()
    val end = interval.endExclusive.atStartOfDay(zone).toEpochSecond() - 1
    fun date(sec: Long) = Instant.ofEpochSecond(sec).atZone(zone).toLocalDate()
    val minute = when (metric) {
        HealthMetric.HEART_RATE -> DailyMetricQuery("DYNAMIC_HEART_RATE", 30..220)
        HealthMetric.BLOOD_OXYGEN -> DailyMetricQuery("BLOOD_OXYGEN", 70..100)
        HealthMetric.STRESS -> DailyMetricQuery(STRESS_METRIC_CODE, 1..100)
        HealthMetric.BODY_ENERGY -> DailyMetricQuery(BODY_ENERGY_METRIC, 0..100)
        HealthMetric.STEPS, HealthMetric.ACTIVE_HOURS -> DailyMetricQuery("STEPS")
        HealthMetric.CALORIES -> DailyMetricQuery("CALORIES")
        else -> null
    }
    if (minute != null) {
        val stats = observeMinutePeriod(interval.start, interval.endExclusive, zone, minute)
        return when (metric) {
            HealthMetric.STEPS, HealthMetric.CALORIES -> combine(stats, observeSummaryPeriod(start, end)) { detail, totals ->
                val calories = metric == HealthMetric.CALORIES
                val fallback = detail.associate { date(it.dayStart) to listOf(if (calories) it.total / 1000.0 else it.total.toDouble()) }
                fallback + totals.sortedBy { it.dayEpochSec }.associate {
                    date(it.dayEpochSec) to listOf((if (calories) it.totalCalories else it.totalSteps).toDouble())
                }
            }
            HealthMetric.ACTIVE_HOURS -> stats.map { rows -> rows.associate { date(it.dayStart) to listOf(it.activeHours.toDouble()) } }
            HealthMetric.HEART_RATE, HealthMetric.BLOOD_OXYGEN -> stats.map { rows ->
                rows.associate { date(it.dayStart) to listOf(it.low.toDouble(), it.high.toDouble()) }
            }
            else -> stats.map { rows -> rows.associate { date(it.dayStart) to listOf(it.mean) } }
        }
    }
    return when (metric) {
        HealthMetric.SLEEP -> observeSleepPeriod(interval.start, interval.endExclusive, zone).map { records ->
            records.mapValues { (_, sleep) -> listOf(
                sleep.deepMinutes.toDouble(), sleep.lightMinutes.toDouble(),
                sleep.remMinutes.toDouble(), sleep.awakeMinutes.toDouble()
            ) }
        }
        HealthMetric.HRV -> observeHrvPeriod(start, end).map { records ->
            records.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f }
                .groupBy { date(it.startEpochSec) }.mapValues { (_, rows) ->
                    listOf(rows.map { it.sdnn }.average(), rows.map { it.rmssd }.average())
                }
        }
        HealthMetric.WORKOUT_DURATION -> observeExercisePeriod(start, end).map { (states, workouts) ->
            generateSequence(interval.start) { it.plusDays(1) }.takeWhile { it < interval.endExclusive }.mapNotNull { day ->
                val window = HealthDayWindow(day, zone)
                val ranges = exerciseIntervals(states, workouts, window.startSec, window.endSec + 1)
                if (ranges.isEmpty()) null else day to listOf(ranges.sumOf { it.last - it.first + 1 } / 60.0)
            }.toMap()
        }
        HealthMetric.WORKOUT -> observeWorkoutPeriod(start, end).map { records ->
            records.groupingBy { date(it.startEpochSec) }.eachCount().mapValues { (_, total) -> listOf(total.toDouble()) }
        }
        else -> flowOf(emptyMap())
    }
}

private data class PeriodStyle(
    val unit: String, val lines: List<Pair<String, Color>>, val sum: Boolean = false, val range: Boolean = false
)

private fun HealthMetric.periodStyle(): PeriodStyle {
    fun single(unit: String, color: Color, sum: Boolean = false) = PeriodStyle(unit, listOf(title to color), sum)
    return when (this) {
        HealthMetric.HEART_RATE -> PeriodStyle("次/分钟", listOf(title to HealthHeartCoral), range = true)
        HealthMetric.BLOOD_OXYGEN -> PeriodStyle("%", listOf(title to HealthBlue), range = true)
        HealthMetric.STRESS, HealthMetric.BODY_ENERGY -> single("分", HealthTeal)
        HealthMetric.STEPS -> single("步", HealthBlue, true)
        HealthMetric.CALORIES -> single("千卡", HealthOrange, true)
        HealthMetric.WORKOUT_DURATION -> single("分钟", HealthOrange, true)
        HealthMetric.ACTIVE_HOURS -> single("小时", HealthTeal, true)
        HealthMetric.WORKOUT -> single("次", HealthOrange, true)
        HealthMetric.HRV -> PeriodStyle("ms", listOf("SDNN" to HealthTeal, "RMSSD" to HealthBlue))
        HealthMetric.SLEEP -> PeriodStyle("分钟", listOf(
            "深睡" to HealthSleepDeep, "浅睡" to HealthSleepLight, "快速眼动" to HealthSleepRem, "清醒" to HealthSleepAwake
        ))
        HealthMetric.ACTIVITY -> single("", HealthTeal)
    }
}

private val periodDateLabel = DateTimeFormatter.ofPattern("M月d日")
private val weekDayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

@Composable
internal fun HealthPeriodChart(
    metric: HealthMetric, period: HealthPeriod, window: HealthPeriodWindow, points: PeriodValues,
    onOpenDay: (LocalDate) -> Unit
) {
    val style = metric.periodStyle()
    val stack = metric == HealthMetric.SLEEP
    val year = period == HealthPeriod.YEAR
    val dates = remember(year, window) {
        generateSequence(window.start) { if (year) it.plusMonths(1) else it.plusDays(1) }
            .takeWhile { it < window.endExclusive }.toList()
    }
    val values = remember(dates, year, points, metric) {
        if (!year) dates.map { points[it] }
        else {
            val grouped = points.entries.groupBy({ it.key.monthValue }, { it.value })
            dates.map { date -> grouped[date.monthValue]?.let { rows ->
                if (style.range) listOf(rows.minOf { it[0] }, rows.maxOf { it[1] })
                else style.lines.indices.map { index ->
                    if (style.sum) rows.sumOf { it[index] } else rows.map { it[index] }.average()
                }
            } }
        }
    }
    var selected by rememberSaveable(metric.name, period.name, window.start.toString()) { mutableStateOf<Int?>(null) }
    val index = selected?.takeIf { it in dates.indices }
        ?: if (style.range) values.indexOfLast { it != null }.takeIf { it >= 0 } else null
    val date = index?.let { dates[it] }
    val chosen = if (index != null) values[index] else points.values.takeIf { it.isNotEmpty() }?.let { rows ->
        style.lines.indices.map { index ->
            if (style.sum) rows.sumOf { it[index] } else rows.map { it[index] }.average()
        }
    }
    val xTicks = remember(dates, period, style.range) {
        val indices = when {
            dates.size <= 7 -> dates.indices.toList()
            else -> (0..4).map { it * dates.lastIndex / 4 }
        }
        indices.map { index ->
            val day = dates[index]
            (index * 2L + 1) to when {
                year -> "${day.monthValue}月"
                period == HealthPeriod.WEEK && style.range -> weekDayLabels[day.dayOfWeek.ordinal]
                else -> "${day.dayOfMonth}日"
            }
        }
    }
    val upper = values.maxOfOrNull { row ->
        if (stack) row?.sum() ?: 0.0 else row?.maxOrNull() ?: 0.0
    } ?: 0.0
    val ticks = when (metric) {
        HealthMetric.BLOOD_OXYGEN -> (70..100 step 5).map(Int::toDouble)
        HealthMetric.HEART_RATE -> numericTicks(upper.coerceAtLeast(200.0))
        else -> numericTicks(upper)
    }

    DetailCard(if (stack) "各睡眠阶段时长" else metric.title) {
        val label = when {
            date != null && year -> "${date.monthValue}月${when {
                style.range -> "范围"
                style.sum -> "合计"
                else -> "日均"
            }}"
            date != null -> date.format(periodDateLabel)
            chosen == null -> "这个周期暂无记录"
            style.sum -> "周期合计"
            else -> "周期日均"
        }
        if (style.range) {
            val value = chosen?.let { "${it[0].toInt()}–${it[1].toInt()}" }
            ChartReading(label, value, if (date == null) "" else style.unit)
        } else if (style.lines.size == 1) {
            val value = chosen?.single()?.let { formatDecimal(it, 1) }
                ?: "0".takeIf { metric == HealthMetric.WORKOUT_DURATION }
            ChartReading(label, value, if (date != null || value != null) style.unit else "")
        } else {
            Text(label, style = MaterialTheme.typography.labelLarge)
            style.lines.forEachIndexed { index, (name, color) ->
                val amount = chosen?.get(index)?.let { formatDecimal(it, 1) } ?: "—"
                Text("$name $amount ${style.unit}", color = color, style = MaterialTheme.typography.bodyMedium)
            }
        }
        TimePlot(0, dates.size * 2L, xTicks, ticks, index?.let { it * 2L + 1 },
            { selected = (it / 2).toInt() }, metric.title, dates.indices.map { it * 2L + 1 }) { width, height ->
            val cell = width / dates.size
            values.forEachIndexed { bar, data ->
                if (data == null) return@forEachIndexed
                val alpha = if (index == null || index == bar) 1f else 0.55f
                if (style.range) {
                    val stroke = minOf(cell * 0.48f, 11.dp.toPx(), height)
                    val axisRange = ticks.last() - ticks.first()
                    fun y(value: Double) = (height * (ticks.last() - value) / axisRange).toFloat()
                        .coerceIn(stroke / 2, height - stroke / 2)
                    val x = cell * (bar + 0.5f)
                    val color = style.lines.first().second.copy(alpha = alpha)
                    val high = y(data[1])
                    val low = y(data[0])
                    if (high == low) drawCircle(color, stroke / 2, Offset(x, high))
                    else drawLine(color, Offset(x, high), Offset(x, low), stroke, StrokeCap.Round)
                    return@forEachIndexed
                }
                val space = cell * 0.66f
                val barWidth = if (stack) space else space / data.size
                var bottom = height
                for ((line, amount) in data.withIndex()) {
                    val h = (height * amount / ticks.last()).toFloat()
                    val x = cell * bar + (cell - space) / 2 + if (stack) 0f else line * barWidth
                    val tint = style.lines[line].second.copy(alpha = alpha)
                    if (h > 0) drawRoundRect(tint, Offset(x, bottom - h), Size(barWidth, h), CornerRadius(1.dp.toPx()))
                    if (stack) bottom -= h
                }
            }
        }
        if (date != null && !year && chosen != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { onOpenDay(date) }) { Text("查看当天详情") }
            }
        }
    }
}
