package com.thrall.band.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.thrall.band.data.HealthDayWindow


internal data class TimedReading(val time: Long, val value: Double)
internal data class ChartSeries(val label: String, val color: Color, val values: List<TimedReading>)

@Composable
internal fun DailyReadingChart(
    title: String, window: HealthDayWindow, unit: String, series: List<ChartSeries>,
    gapSec: Long, minimumUpper: Double = 0.0
) {
    DetailCard(title) {
        DailyReadingPlot(title, window, unit, series, gapSec, minimumUpper)
    }
}

@Composable
internal fun DailyReadingPlot(
    title: String, window: HealthDayWindow, unit: String, series: List<ChartSeries>,
    gapSec: Long, minimumUpper: Double = 0.0
) {
    val end = window.endSec + 1
    val visible = remember(series, window) {
        series.map { line -> line.copy(values = line.values.filter { it.time in window.startSec until end }.sortedBy { it.time }) }
    }
    val anchors = remember(visible) { visible.flatMap { it.values.map(TimedReading::time) }.distinct().sorted() }
    var cursor by rememberSaveable(title, window.date.toString(), window.zone.id) { mutableStateOf<Long?>(null) }
    val nearest = cursor?.let { anchors.nearestTimestamp(it, gapSec / 2) }
    val guide = nearest ?: cursor
    val time = if (cursor == null) anchors.lastOrNull() else nearest
    val values = visible.mapNotNull { line ->
        if (time == null) return@mapNotNull null
        val index = line.values.lowerBoundTime(time) { it.time }
        line.values.getOrNull(index)?.takeIf { it.time == time }?.let { reading ->
            val prefix = if (series.size > 1) "${line.label} " else ""
            prefix + formatDecimal(reading.value, 1)
        }
    }
    val label = when {
        guide != null -> window.chartTime(guide)
        time != null -> "最新 · ${window.chartTime(time)}"
        else -> "当天暂无采样"
    }
    ChartReading(label, values.takeIf { it.isNotEmpty() }?.joinToString(" · "), if (time == null && guide == null) "" else unit)
    val ticks = remember(visible, minimumUpper) {
        numericTicks(maxOf(minimumUpper, visible.maxOfOrNull { line -> line.values.maxOfOrNull { it.value } ?: 0.0 } ?: 0.0))
    }
    DayPlot(window, ticks, guide, { cursor = it }, title, anchors) { width, height ->
        fun position(row: TimedReading) = Offset(
            width * fractionOfTime(row.time, window.startSec, end),
            height * (1f - (row.value / ticks.last()).toFloat())
        )
        visible.forEach { line ->
            line.values.forEachIndexed { index, row ->
                val last = line.values.getOrNull(index - 1)
                val next = line.values.getOrNull(index + 1)
                if (last != null && row.time - last.time <= gapSec) {
                    drawLine(line.color, position(last), position(row), 2.dp.toPx(), StrokeCap.Round)
                } else if (next == null || next.time - row.time > gapSec) {
                    drawCircle(line.color, 2.5.dp.toPx(), position(row))
                }
                if (row.time == time && guide != null) drawCircle(line.color, 4.dp.toPx(), position(row))
            }
        }
    }
    if (series.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        series.forEach { Text(it.label, color = it.color, style = MaterialTheme.typography.labelSmall) }
    }
}

internal data class TimedBar(val start: Long, val end: Long, val value: Double?) {
    val midpoint: Long get() = start + (end - start) / 2
}

@Composable
internal fun DailyIntervalChart(
    title: String, window: HealthDayWindow, unit: String, bars: List<TimedBar>, color: Color
) {
    val end = window.endSec + 1
    val ticks = numericTicks(bars.maxOfOrNull { it.value ?: 0.0 } ?: 0.0)
    var cursor by rememberSaveable(title, window.date.toString(), window.zone.id) { mutableStateOf<Long?>(null) }
    val selected = cursor?.let { time -> bars.firstOrNull { time in it.start until it.end } }
    DetailCard(title) {
        if (selected != null) {
            ChartReading("${window.chartTime(selected.start)} – ${window.chartTime(selected.end)}",
                selected.value?.let { formatDecimal(it, 1) }, unit)
        } else Text(if (bars.any { it.value != null }) "点按或拖动图表查看时段" else "当天暂无分时记录",
            style = MaterialTheme.typography.bodyMedium)
        DayPlot(window, ticks, selected?.midpoint, { cursor = it }, title, bars.map { it.midpoint }) { width, height ->
            for (bar in bars) {
                val value = bar.value ?: continue
                val barWidth = width * (bar.end - bar.start) / (end - window.startSec) * 0.65f
                val x = width * fractionOfTime(bar.midpoint, window.startSec, end) - barWidth / 2
                val h = (height * (value / ticks.last())).toFloat().coerceAtLeast(1.dp.toPx())
                drawRoundRect(color.copy(alpha = if (selected == null || selected == bar) 1f else 0.45f),
                    Offset(x, height - h), Size(barWidth, h), CornerRadius(2.dp.toPx()))
            }
        }
    }
}

internal fun HealthDayWindow.bars(intervalSec: Long, value: (Long, Long) -> Double?): List<TimedBar> =
    generateSequence(startSec) { (it + intervalSec).takeIf { next -> next <= endSec } }.map { start ->
        val end = minOf(start + intervalSec, endSec + 1)
        TimedBar(start, end, value(start, end))
    }.toList()
