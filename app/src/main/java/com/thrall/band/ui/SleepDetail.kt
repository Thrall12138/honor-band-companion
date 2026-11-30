package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.SleepScoreEstimator
import com.thrall.band.data.HealthDay
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.SleepTimeline
import com.thrall.band.data.asleepMinutes
import com.thrall.band.data.sleepTimeline
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private enum class SleepStage(val label: String, val color: Color) {
    AWAKE("清醒", HealthSleepAwake),
    REM("快速眼动", HealthSleepRem),
    LIGHT("浅睡", HealthSleepLight),
    DEEP("深睡", HealthSleepDeep)
}

private val sleepClock = DateTimeFormatter.ofPattern("HH:mm")
private val sleepDateTime = DateTimeFormatter.ofPattern("M月d日 HH:mm")

@Composable
internal fun SleepDayDetails(day: HealthDay, window: HealthDayWindow) {
    val session = day.sleep
    val timeline = remember(session, day.sleepSegments) { session?.let { sleepTimeline(it, day.sleepSegments) } }
    DetailCard("睡眠分期") {
        if (session == null) {
            Text("当天暂无睡眠记录", style = MaterialTheme.typography.bodyMedium)
        } else if (timeline != null && timeline.segments.isNotEmpty()) {
            SleepStageTimeline(timeline, session.asleepMinutes, window)
        } else {
            ChartReading("睡眠时长", sleepDuration(session.asleepMinutes), "")
            timeline?.let { SleepEndpoints(it, window.zone) }
            Text("暂无睡眠阶段采样", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (session != null) {
        SleepOverview(session)
    }
    DetailCard("睡眠平均 HRV") {
        val average = day.sleepHrv
        if (average == null) {
            Text("本次睡眠暂无有效 HRV 样本", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("RMSSD", style = MaterialTheme.typography.labelLarge)
                    Text(String.format(Locale.getDefault(), "%.1f ms", average.rmssd),
                        style = MaterialTheme.typography.headlineSmall)
                }
                Column(Modifier.weight(1f)) {
                    Text("SDNN", style = MaterialTheme.typography.labelLarge)
                    Text(String.format(Locale.getDefault(), "%.1f ms", average.sdnn),
                        style = MaterialTheme.typography.headlineSmall)
                }
            }
            Text(if (average.usesStages) "按深睡、浅睡和快速眼动阶段内的有效样本计算" else "按入睡至醒来期间的有效样本计算",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SleepStageTimeline(timeline: SleepTimeline, asleepMinutes: Int, window: HealthDayWindow) {
    val zone = window.zone
    val dayLength = window.endSec + 1 - window.startSec
    val crossesMidnight = timeline.startSec < window.startSec
    val start = if (crossesMidnight) {
        minOf(window.date.minusDays(1).atTime(18, 0).atZone(zone).toEpochSecond(), timeline.startSec)
    } else window.startSec
    val end = maxOf(start + dayLength, timeline.endSec)
    var cursor by rememberSaveable(timeline.startSec, timeline.endSec, zone.id) { mutableStateOf<Long?>(null) }
    val selected = cursor?.let { time ->
        timeline.segments.firstOrNull { time in it.startEpochSec until (it.startEpochSec + it.durationSec) }
    }
    if (selected != null) {
        val interval = sleepTimeRange(selected.startEpochSec, selected.startEpochSec + selected.durationSec, zone)
        ChartReading("${SleepStage.entries[selected.stageCode].label} · $interval",
            if (selected.durationSec >= 60) sleepDuration(selected.durationSec / 60) else "${selected.durationSec} 秒", "")
    } else {
        ChartReading(
            if (cursor == null) "睡眠时长" else "此时段暂无阶段记录",
            if (cursor == null) sleepDuration(asleepMinutes) else "—", ""
        )
    }

    val segments = timeline.segments
    val anchors = remember(segments) { segments.map { it.startEpochSec + it.durationSec / 2 } }
    val ticks = numericTicks(segments.maxOf { it.durationSec } / 60.0)
    Text("各阶段时长（分钟）", style = MaterialTheme.typography.bodySmall)
    val drawStages: androidx.compose.ui.graphics.drawscope.DrawScope.(Float, Float) -> Unit = { width, height ->
        for (segment in segments) {
            val stage = SleepStage.entries[segment.stageCode]
            val x = width * fractionOfTime(segment.startEpochSec, start, end)
            val barWidth = width * segment.durationSec / (end - start)
            val h = (height * segment.durationSec / 60.0 / ticks.last()).toFloat()
            val tint = stage.color.copy(alpha = if (selected == null || selected == segment) 1f else 0.56f)
            drawRoundRect(tint, Offset(x, height - h), Size(barWidth.coerceAtLeast(1f), h.coerceAtLeast(1f)),
                CornerRadius(1.dp.toPx()))
        }
    }
    if (!crossesMidnight && end == window.endSec + 1) {
        DayPlot(window, ticks, cursor, { cursor = it }, "睡眠阶段时间轴", anchors, drawStages)
    } else {
        val labels = (0..4).map { part ->
            val second = start + (end - start) * part / 4
            second to Instant.ofEpochSecond(second).atZone(zone).format(sleepClock)
        }
        TimePlot(start, end, labels, ticks, cursor, { cursor = it }, "跨午夜睡眠时间轴", anchors, drawStages)
    }
    SleepEndpoints(timeline, zone)
}

@Composable
private fun SleepEndpoints(timeline: SleepTimeline, zone: ZoneId) {
    val start = Instant.ofEpochSecond(timeline.startSec).atZone(zone).format(sleepDateTime)
    val end = Instant.ofEpochSecond(timeline.endSec).atZone(zone).format(sleepDateTime)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("入睡\n$start", style = MaterialTheme.typography.labelSmall)
        Text("醒来\n$end", style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
    }
}

@Composable
private fun SleepOverview(session: SleepSessionEntity) {
    DetailCard("睡眠概览") {
        val (score, estimated) = SleepScoreEstimator.resolveDisplayScore(
            session.sleepScore, session.deepMinutes, session.lightMinutes, session.remMinutes, session.awakeMinutes
        )
        if (score > 0) {
            val label = if (estimated) "睡眠评估分" else "睡眠评分"
            Text("$label $score", style = MaterialTheme.typography.headlineSmall)
        }
        val minutes = listOf(session.awakeMinutes, session.remMinutes, session.lightMinutes, session.deepMinutes)
        val full = minutes.sum()
        for (stage in listOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM, SleepStage.AWAKE)) {
            val value = minutes[stage.ordinal]
            val percent = if (full > 0) (value * 100.0 / full).roundToInt() else 0
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Canvas(Modifier.size(8.dp)) { drawCircle(stage.color) }
                Text(stage.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text("${sleepDuration(value)} · $percent%", style = MaterialTheme.typography.bodyMedium)
            }
        }
        val additional = listOfNotNull(
            session.breathingScore.takeIf { it > 0 }?.let { "呼吸质量 $it" },
            session.continuityScore.takeIf { it > 0 }?.let { "连续性 $it" },
            session.napMinutes.takeIf { it > 0 }?.let { "零星小睡 ${sleepDuration(it)}" }
        )
        if (additional.isNotEmpty()) Text(additional.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
}

private fun sleepTimeRange(start: Long, end: Long, zone: ZoneId): String {
    val from = Instant.ofEpochSecond(start).atZone(zone)
    val to = Instant.ofEpochSecond(end).atZone(zone)
    val formatter = if (from.toLocalDate() == to.toLocalDate()) sleepClock else sleepDateTime
    return "${from.format(formatter)} – ${to.format(formatter)}"
}

private fun sleepDuration(minutes: Int): String =
    if (minutes < 60) "$minutes 分钟" else "${minutes / 60} 小时 ${minutes % 60} 分钟"
