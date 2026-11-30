package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.SleepTimeline
import com.thrall.band.data.asleepMinutes
import com.thrall.band.data.sleepTimeline
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

internal enum class SleepPeriod(val title: String) {
    DAY("日"), WEEK("周"), MONTH("月"), YEAR("年");

    fun window(date: LocalDate): SleepPeriodWindow = when (this) {
        DAY -> SleepPeriodWindow(date, date.plusDays(1))
        WEEK -> {
            val start = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            SleepPeriodWindow(start, start.plusWeeks(1))
        }
        MONTH -> {
            val start = date.withDayOfMonth(1)
            SleepPeriodWindow(start, start.plusMonths(1))
        }
        YEAR -> {
            val start = date.withDayOfYear(1)
            SleepPeriodWindow(start, start.plusYears(1))
        }
    }
}

internal data class SleepPeriodWindow(val start: LocalDate, val endExclusive: LocalDate)

private enum class SleepStage(val label: String, val color: Color) {
    AWAKE("清醒", HealthSleepAwake),
    REM("快速眼动", HealthSleepRem),
    LIGHT("浅睡", HealthSleepLight),
    DEEP("深睡", HealthSleepDeep)
}

private val sleepClock = DateTimeFormatter.ofPattern("HH:mm")
private val sleepDateTime = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private val sleepShortDate = DateTimeFormatter.ofPattern("M月d日")

@Composable
internal fun SleepPeriodControls(
    period: SleepPeriod,
    date: LocalDate,
    today: LocalDate,
    onPeriodChange: (SleepPeriod) -> Unit,
    onSelectDate: (LocalDate) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (option in SleepPeriod.entries) {
            FilterChip(
                selected = period == option,
                onClick = { onPeriodChange(option) },
                label = { Text(option.title) },
                modifier = Modifier.weight(1f)
            )
        }
    }
    if (period == SleepPeriod.DAY) {
        HealthDayControls(date, today) { onSelectDate(date.plusDays(it)) }
        return
    }
    val window = period.window(date)
    val label = when (period) {
        SleepPeriod.WEEK -> "${window.start.format(sleepShortDate)} – ${window.endExclusive.minusDays(1).format(sleepShortDate)}"
        SleepPeriod.MONTH -> "${date.year}年${date.monthValue}月"
        SleepPeriod.YEAR -> "${date.year}年"
        SleepPeriod.DAY -> formatHealthDate(date)
    }
    HealthDateControls(
        label, window.endExclusive <= today, "上一个周期", "下一个周期",
        onPrevious = { onSelectDate(period.window(window.start.minusDays(1)).start) },
        onNext = { onSelectDate(window.endExclusive) }
    )
}

@Composable
internal fun SleepDayDetails(day: HealthDay, zone: ZoneId) {
    val session = day.sleep
    val timeline = remember(session, day.sleepSegments) { session?.let { sleepTimeline(it, day.sleepSegments) } }
    DetailCard("睡眠分期") {
        if (session == null) {
            Text("当天暂无睡眠记录", style = MaterialTheme.typography.bodyMedium)
        } else if (timeline != null && timeline.segments.isNotEmpty()) {
            SleepStageTimeline(timeline, session.asleepMinutes, zone)
        } else {
            ChartReading("睡眠时长", sleepDuration(session.asleepMinutes), "")
            timeline?.let { SleepEndpoints(it, zone) }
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
private fun SleepStageTimeline(timeline: SleepTimeline, asleepMinutes: Int, zone: ZoneId) {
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

    val colors = MaterialTheme.colorScheme
    val segments = timeline.segments
    val anchors = remember(segments) { segments.map { it.startEpochSec + it.durationSec / 2 } }
    Canvas(Modifier.fillMaxWidth().height(164.dp)
        .timelineSelection("睡眠阶段时间轴", cursor, anchors, timeline.startSec, timeline.endSec, { cursor = it })) {
        val track = size.height / SleepStage.entries.size
        for (stage in SleepStage.entries) {
            val y = (stage.ordinal + 0.5f) * track
            drawLine(colors.outlineVariant, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        for (segment in segments) {
            val stage = SleepStage.entries[segment.stageCode]
            val from = size.width * fractionOfTime(segment.startEpochSec, timeline.startSec, timeline.endSec)
            val to = size.width * fractionOfTime(segment.startEpochSec + segment.durationSec, timeline.startSec, timeline.endSec)
            val color = stage.color.copy(alpha = if (selected == null || selected == segment) 1f else 0.52f)
            drawRoundRect(color, Offset(from, track * (stage.ordinal + 0.16f)),
                Size((to - from).coerceAtLeast(1f), track * 0.68f), CornerRadius(3.dp.toPx()))
        }
        cursor?.let { time ->
            val x = size.width * fractionOfTime(time, timeline.startSec, timeline.endSec)
            drawLine(colors.onSurfaceVariant, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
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

@Composable
internal fun SleepPeriodDetails(
    period: SleepPeriod,
    window: SleepPeriodWindow,
    sessions: Map<LocalDate, SleepSessionEntity>,
    onOpenDay: (LocalDate) -> Unit
) {
    val dates = remember(period, window) {
        generateSequence(window.start) { if (period == SleepPeriod.YEAR) it.plusMonths(1) else it.plusDays(1) }
            .takeWhile { it < window.endExclusive }.toList()
    }
    val durations = remember(dates, period, sessions) {
        if (period == SleepPeriod.YEAR) {
            val byMonth = sessions.entries.groupBy { it.key.month }
            dates.map { date -> byMonth[date.month]?.map { it.value.asleepMinutes }?.average()?.roundToInt() }
        } else dates.map { sessions[it]?.asleepMinutes }
    }
    val mean = remember(sessions) { sessions.values.takeIf { it.isNotEmpty() }?.map { it.asleepMinutes }?.average()?.roundToInt() }
    var selected by rememberSaveable(period.name, window.start.toString()) { mutableStateOf<Int?>(null) }
    val active = selected?.takeIf { it in dates.indices }
    val selectedDate = active?.let { dates[it] }
    val activeMinutes = active?.let { durations[it] }
    DetailCard("睡眠时长") {
        val label = when {
            selectedDate == null -> if (mean == null) "这个周期暂无睡眠记录" else "平均睡眠时长"
            period == SleepPeriod.YEAR -> "${selectedDate.monthValue}月平均睡眠"
            else -> selectedDate.format(sleepShortDate)
        }
        val value = if (active == null) mean else activeMinutes
        ChartReading(label, value?.let(::sleepDuration) ?: if (active == null) null else "暂无记录", "")
        if (mean == null) return@DetailCard
        val primary = MaterialTheme.colorScheme.primary
        val grid = MaterialTheme.colorScheme.outlineVariant
        val upper = maxOf(8 * 60, durations.filterNotNull().maxOrNull() ?: 0)
        val anchors = dates.indices.map(Int::toLong)
        Canvas(Modifier.fillMaxWidth().height(152.dp)
            .timelineSelection("周期睡眠时长", active?.toLong(), anchors,
                0, dates.size.toLong(), { selected = it.toInt() })) {
            val cell = size.width / dates.size
            for (line in 0..4) {
                val y = size.height * line / 4
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            durations.forEachIndexed { index, duration ->
                if (duration == null) return@forEachIndexed
                val height = size.height * duration / upper
                drawRoundRect(primary.copy(alpha = if (active == null || active == index) 1f else 0.35f),
                    Offset(cell * (index + 0.23f), size.height - height), Size(cell * 0.54f, height),
                    CornerRadius(3.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val ticks = if (dates.size > 12) listOf(0, 6, 13, 20, dates.lastIndex) else dates.indices.toList()
            for (index in ticks) {
                val date = dates[index]
                Text(if (period == SleepPeriod.YEAR) "${date.monthValue}月" else date.dayOfMonth.toString(),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
        if (selectedDate != null && period != SleepPeriod.YEAR && activeMinutes != null) {
            TextButton(onClick = { onOpenDay(selectedDate) }) { Text("查看当天睡眠") }
        }
        Text("有记录 ${sessions.size} 天", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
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
