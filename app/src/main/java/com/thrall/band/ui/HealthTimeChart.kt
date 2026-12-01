package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.MotionMetric
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.MinuteSampleEntity
import java.text.NumberFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal inline fun <T> List<T>.lowerBoundTime(time: Long, timestamp: (T) -> Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = low + (high - low) / 2
        if (timestamp(this[mid]) < time) low = mid + 1 else high = mid
    }
    return low
}

internal fun List<Long>.nearestTimestamp(time: Long, tolerance: Long): Long? {
    val index = lowerBoundTime(time) { it }
    val before = getOrNull(index - 1)
    val after = getOrNull(index)
    val closest = when {
        before == null -> after
        after == null || time - before <= after - time -> before
        else -> after
    }
    return closest?.takeIf { abs(it - time) <= tolerance }
}

private const val HALF_HOUR_SEC = 1800L
private const val HEART_RATE_GAP_SEC = 20 * 60L
// Minute frame values use calories, while the daily summary already uses kilocalories.
private const val CALORIES_PER_KCAL = 1000.0
private val chartClock = DateTimeFormatter.ofPattern("HH:mm")

internal data class ActivityTimeBucket(val startSec: Long, val endSec: Long, val total: Long?) {
    val midpointSec: Long get() = startSec + (endSec - startSec) / 2
}

internal fun activityTimeBuckets(
    samples: List<MinuteSampleEntity>,
    window: HealthDayWindow,
    metricCode: String
): List<ActivityTimeBucket> {
    val end = window.endSec + 1
    val totals = arrayOfNulls<Long>(ceil((end - window.startSec).toDouble() / HALF_HOUR_SEC).toInt())
    for (sample in samples) {
        if (sample.metricCode != metricCode || sample.valueInt < 0 || sample.epochMinuteSec !in window.startSec until end) continue
        val index = ((sample.epochMinuteSec - window.startSec) / HALF_HOUR_SEC).toInt()
        totals[index] = (totals[index] ?: 0) + sample.valueInt
    }
    return totals.mapIndexed { index, total ->
        val start = window.startSec + index * HALF_HOUR_SEC
        ActivityTimeBucket(start, minOf(start + HALF_HOUR_SEC, end), total)
    }
}

internal fun formatActivityCalories(rawCalories: Long): String =
    formatDecimal(rawCalories / CALORIES_PER_KCAL, if (rawCalories in 1..99) 3 else 1)

internal fun formatDecimal(value: Double, decimals: Int): String =
    NumberFormat.getNumberInstance().apply { maximumFractionDigits = decimals }.format(value)

internal fun HealthDayWindow.chartTime(time: Long): String =
    if (time == endSec + 1) "24:00" else Instant.ofEpochSecond(time).atZone(zone).format(chartClock)

@Composable
internal fun HeartRateTimeline(samples: List<MinuteSampleEntity>, window: HealthDayWindow, color: Color) {
    val readings = remember(samples) {
        samples.filter { it.metricCode == MotionMetric.DYNAMIC_HEART_RATE.name && it.valueInt in 30..220 }
            .sortedBy { it.epochMinuteSec }
    }
    val chartEnd = window.endSec + 1
    var cursor by rememberSaveable(window.date.toString(), window.zone.id) { mutableStateOf<Long?>(null) }
    val anchors = remember(readings) { readings.map { it.epochMinuteSec } }
    val selected = cursor?.let { anchors.nearestTimestamp(it, HEART_RATE_GAP_SEC / 2) }
        ?.let { time -> readings[readings.lowerBoundTime(time) { it.epochMinuteSec }] }
    val low = remember(readings) { readings.minOfOrNull { it.valueInt } }
    val high = remember(readings) { readings.maxOfOrNull { it.valueInt } }
    val guide = selected?.epochMinuteSec ?: cursor
    DetailCard("心率曲线") {
        if (cursor == null) {
            val latest = readings.lastOrNull()
            ChartReading(
                if (latest == null) "当天暂无采样" else "最新 · ${window.chartTime(latest.epochMinuteSec)}",
                latest?.valueInt?.toString(),
                if (latest == null) "" else "次/分钟"
            )
        } else {
            ChartReading(window.chartTime(requireNotNull(guide)), selected?.valueInt?.toString(), "次/分钟")
        }
        val upper = if ((high ?: 0) > 200) 240 else 200
        val step = 40
        DayPlot(window, (0..upper step step).map(Int::toDouble), guide, { cursor = it },
            accessibilityLabel = "心率曲线", anchors = anchors) { width, height ->
            val strokeWidth = 2.dp.toPx()
            fun pos(row: MinuteSampleEntity) = Offset(
                fractionOfTime(row.epochMinuteSec, window.startSec, chartEnd) * width,
                height * (1f - row.valueInt.toFloat() / upper)
            )
            for ((index, sample) in readings.withIndex()) {
                val last = readings.getOrNull(index - 1)
                val next = readings.getOrNull(index + 1)
                if (last != null && sample.epochMinuteSec - last.epochMinuteSec <= HEART_RATE_GAP_SEC) {
                    drawLine(color, pos(last), pos(sample), strokeWidth, StrokeCap.Round)
                }
                else if (next == null || next.epochMinuteSec - sample.epochMinuteSec > HEART_RATE_GAP_SEC) {
                    drawCircle(color, 2.5.dp.toPx(), pos(sample))
                }
            }
            selected?.let { drawCircle(color, 4.dp.toPx(), pos(it)) }
        }
        if (readings.isNotEmpty()) {
            Text("最低 $low · 最高 $high 次/分钟",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ActivityTimeline(
    samples: List<MinuteSampleEntity>,
    window: HealthDayWindow,
    isCalories: Boolean,
    color: Color
) {
    val code = if (isCalories) MotionMetric.CALORIES.name else MotionMetric.STEPS.name
    val unit = if (isCalories) "千卡" else "步"
    val title = if (isCalories) "分时活动消耗" else "分时步数"
    val buckets = remember(samples, window, code) { activityTimeBuckets(samples, window, code) }
    var cursor by rememberSaveable(window.date.toString(), window.zone.id, code) { mutableStateOf<Long?>(null) }
    val selected = cursor?.let { buckets[((it - window.startSec) / HALF_HOUR_SEC).toInt().coerceIn(buckets.indices)] }
        ?: buckets.lastOrNull { it.total != null }
    val chartEnd = window.endSec + 1
    val divisor = if (isCalories) CALORIES_PER_KCAL else 1.0
    val maximum = (buckets.maxOfOrNull { it.total ?: 0 } ?: 0) / divisor
    val interval = tickInterval(maxOf(maximum, if (isCalories) 10.0 else 100.0))
    val upper = interval * 5

    DetailCard(title) {
        if (selected == null) {
            Text("当天暂无分时采样",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val value = selected.total?.let { if (isCalories) formatActivityCalories(it) else formatDecimal(it.toDouble(), 0) }
            ChartReading("${window.chartTime(selected.startSec)} – ${window.chartTime(selected.endSec)}", value, unit)
        }
        DayPlot(window, (0..5).map { interval * it }, selected?.midpointSec, { cursor = it },
            accessibilityLabel = title, anchors = buckets.map { it.midpointSec }) { width, height ->
            for (bucket in buckets) {
                val value = bucket.total ?: continue
                val x = fractionOfTime(bucket.midpointSec, window.startSec, chartEnd) * width
                val cell = width * (bucket.endSec - bucket.startSec) / (chartEnd - window.startSec)
                val barWidth = cell * 0.68f
                val barHeight = (height * value / (divisor * upper)).toFloat().coerceAtLeast(1.dp.toPx())
                drawRoundRect(
                    color.copy(alpha = if (selected == null || bucket == selected) 1f else 0.48f),
                    Offset(x - barWidth / 2, height - barHeight), Size(barWidth, barHeight),
                    CornerRadius(2.dp.toPx())
                )
            }
        }
    }
}

@Composable
internal fun ChartReading(label: String, value: String?, unit: String) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (value != null) {
        Text("$value $unit".trim(), style = MaterialTheme.typography.headlineSmall)
    } else if (unit.isNotEmpty()) {
        Text("— $unit", style = MaterialTheme.typography.headlineSmall)
    }
}

private fun tickInterval(ceiling: Double): Double {
    val scaled = ceiling / 5
    val magnitude = 10.0.pow(floor(log10(scaled)))
    return listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it >= scaled / magnitude } * magnitude
}

internal fun numericTicks(maximum: Double): List<Double> {
    val step = tickInterval(maximum.coerceAtLeast(5.0))
    return (0..5).map { it * step }
}

internal fun fractionOfTime(time: Long, start: Long, end: Long): Float =
    ((time - start).toDouble() / (end - start).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)

@Composable
internal fun DayPlot(
    window: HealthDayWindow,
    ticks: List<Double>,
    guide: Long?,
    onSelect: (Long) -> Unit,
    accessibilityLabel: String,
    anchors: List<Long>,
    drawSeries: DrawScope.(Float, Float) -> Unit
) {
    val end = window.endSec + 1
    val xLabels = remember(window) {
        ((0..3).map { window.date.atTime(it * 6, 0).atZone(window.zone).toEpochSecond() } + end)
            .map { it to window.chartTime(it) }
    }
    TimePlot(window.startSec, end, xLabels, ticks, guide, onSelect, accessibilityLabel, anchors, drawSeries)
}

@Composable
internal fun TimePlot(
    start: Long, end: Long, xTicks: List<Pair<Long, String>>, ticks: List<Double>, guide: Long?,
    onSelect: (Long) -> Unit, accessibilityLabel: String, anchors: List<Long>,
    drawSeries: DrawScope.(Float, Float) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val labels = remember(ticks, measurer, textStyle) { ticks.map { measurer.measure(formatDecimal(it, 1), textStyle) } }
    val gutter = (labels.maxOfOrNull { it.size.width } ?: 0).toFloat()
    val xLabels = remember(xTicks, measurer, textStyle) { xTicks.map { measurer.measure(it.second, textStyle) } }
    val plotRight: (Float, Float) -> Float = { width, gap -> (width - gutter - gap).coerceAtLeast(1f) }
    val axisGap = 8.dp
    Canvas(
        Modifier.fillMaxWidth().height(198.dp)
            .timelineSelection(accessibilityLabel, guide, anchors, start, end, onSelect) { width ->
                plotRight(width, axisGap.toPx())
            }
    ) {
        val width = plotRight(size.width, axisGap.toPx())
        val top = labels.maxOf { it.size.height } / 2f
        val height = (size.height - top - xLabels.maxOf { it.size.height } - 9.dp.toPx()).coerceAtLeast(1f)
        val stroke = 1.dp.toPx()
        drawContext.canvas.save()
        drawContext.canvas.translate(0f, top)
        ticks.indices.forEach { index ->
            val y = height * (1f - index.toFloat() / (ticks.size - 1))
            drawLine(colors.outlineVariant, Offset(0f, y), Offset(width, y), stroke)
            val label = labels[index]
            drawText(label, topLeft = Offset(width + axisGap.toPx(), y - label.size.height / 2f))
        }
        val dashed = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
        xTicks.forEachIndexed { index, (time, _) ->
            val x = width * fractionOfTime(time, start, end)
            drawLine(colors.outlineVariant, Offset(x, 0f), Offset(x, height), stroke, pathEffect = dashed)
            val label = xLabels[index]
            val labelX = (x - label.size.width / 2f).coerceIn(0f, (width - label.size.width).coerceAtLeast(0f))
            drawText(label, topLeft = Offset(labelX, height + 7.dp.toPx()))
        }
        drawSeries(width, height)
        guide?.let {
            val x = width * fractionOfTime(it, start, end)
            drawLine(colors.onSurfaceVariant.copy(alpha = 0.75f), Offset(x, 0f), Offset(x, height), stroke)
        }
        drawContext.canvas.restore()
    }
}

@Composable
internal fun Modifier.timelineSelection(
    label: String,
    selected: Long?,
    anchors: List<Long>,
    start: Long,
    end: Long,
    onSelect: (Long) -> Unit,
    plotWidth: Density.(Float) -> Float = { it }
): Modifier {
    val currentSelection by rememberUpdatedState(onSelect)
    val currentWidth by rememberUpdatedState(plotWidth)
    fun position(x: Float, width: Float): Long =
        (start + ((x / width.coerceAtLeast(1f)).coerceIn(0f, 1f) * (end - start)).toLong())
            .coerceIn(start, end - 1)
    return semantics {
        contentDescription = label
        fun move(forward: Boolean): Boolean {
            val target = if (selected == null) anchors.firstOrNull()
            else if (forward) anchors.firstOrNull { it > selected } else anchors.lastOrNull { it < selected }
            if (target == null) return false
            currentSelection(target)
            return true
        }
        if (anchors.isNotEmpty()) customActions = listOf(
            CustomAccessibilityAction("查看上一时段") { move(false) },
            CustomAccessibilityAction("查看下一时段") { move(true) }
        )
    }.pointerInput(start, end) {
        detectTapGestures { currentSelection(position(it.x, currentWidth(size.width.toFloat()))) }
    }.pointerInput(start, end) {
        detectHorizontalDragGestures(
            onDragStart = { currentSelection(position(it.x, currentWidth(size.width.toFloat()))) }
        ) { change, _ ->
            currentSelection(position(change.position.x, currentWidth(size.width.toFloat())))
        }
    }
}
