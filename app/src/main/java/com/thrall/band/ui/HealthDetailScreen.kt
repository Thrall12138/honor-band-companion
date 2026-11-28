package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.STRESS_METRIC_CODE
import com.thrall.band.ble.protocol.SleepScoreEstimator
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.HealthDay
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.data.recordedActivityHours
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthOrange
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import com.thrall.band.ui.theme.HealthTeal
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@Composable
internal fun HealthDetailScreen(
    metric: HealthMetric,
    day: HealthDay,
    metadata: DeviceMetadataUiState,
    selectedWorkoutId: Int?,
    workoutPoints: List<WorkoutDetailPointEntity>,
    workoutPaces: List<WorkoutPaceEntity>,
    onSelectWorkout: (Int) -> Unit,
    onRefreshWorkout: (Int) -> Unit
) {
    val window = remember(day.date) { HealthDayWindow(day.date) }
    val scrollState = rememberScrollState()
    LaunchedEffect(day.date) { scrollState.scrollTo(0) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (metric) {
            HealthMetric.ACTIVITY -> {
                ActivityOverviewCard(day, metadata)
                HourlyStepsCard(day, window)
                IntensityStateCard(day.intensity)
            }
            HealthMetric.HEART_RATE -> MinuteLineCard(day, window, "DYNAMIC_HEART_RATE", 30..220,
                "心率曲线", " bpm", HealthHeartCoral)
            HealthMetric.BLOOD_OXYGEN -> MinuteLineCard(day, window, "BLOOD_OXYGEN", 70..100,
                "血氧曲线", "%", HealthBlue)
            HealthMetric.CALORIES -> GoalSummaryCard("活动消耗", day.calories, metadata.calorieGoal, "千卡")
            HealthMetric.STEPS -> {
                GoalSummaryCard("当日步数", day.steps, metadata.stepGoal, "步")
                HourlyStepsCard(day, window)
            }
            HealthMetric.WORKOUT_DURATION -> WorkoutDurationCard(day, window)
            HealthMetric.ACTIVE_HOURS -> {
                val count = remember(day.minutes, window) { day.hourlySteps(window).recordedActivityHours() }
                DetailCard("活动小时数") {
                    Text(count?.let { "$it 小时" } ?: "当天暂无步数采样", style = MaterialTheme.typography.titleLarge)
                    Text("每个步数大于零的小时计一次，按本地分钟步数估算。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HourlyStepsCard(day, window)
            }
            HealthMetric.STRESS -> MinuteLineCard(day, window, STRESS_METRIC_CODE, 1..100,
                "压力曲线", " 分", HealthTeal)
            HealthMetric.HRV -> HrvTrendCard(day.hrv, window)
            HealthMetric.SLEEP -> SleepDetails(day)
            HealthMetric.WORKOUT -> WorkoutHistorySection(
                day.workouts, selectedWorkoutId, workoutPoints, workoutPaces, onSelectWorkout, onRefreshWorkout
            )
        }
    }
}


@Composable
private fun ActivityOverviewCard(day: HealthDay, metadata: DeviceMetadataUiState) {
    if (day.steps == null && day.calories == null && day.activeMinutes == null) return
    DetailCard("活动概览") { ActivityRingsSummary(day, metadata, 92.dp) }
}

@Composable
private fun GoalSummaryCard(title: String, value: Int?, goal: Int, unit: String) {
    DetailCard(title) {
        if (value == null) {
            Text("当天暂无记录", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("$value $unit", style = MaterialTheme.typography.headlineMedium)
            LinearProgressIndicator(
                progress = { (value.toFloat() / goal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Text("目标 $goal $unit", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WorkoutDurationCard(day: HealthDay, window: HealthDayWindow) {
    DetailCard("锻炼时长合计") {
        val total = day.workoutDurationSec
        if (total == null) {
            Text("当天暂无已记录的锻炼时长", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(formatWorkoutDuration(total), style = MaterialTheme.typography.headlineMedium)
            val longest = day.workouts.maxOf { it.durationSec }.coerceAtLeast(1)
            for (workout in day.workouts.filter { it.durationSec > 0 }) {
                val start = Instant.ofEpochSecond(workout.startEpochSec).atZone(window.zone).format(timeOfDayFormat)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("$start · ${SportTypeMapper.label(workout.sportType)}", style = MaterialTheme.typography.bodyMedium)
                    Text(formatWorkoutDuration(workout.durationSec.toLong()), style = MaterialTheme.typography.bodySmall)
                }
                LinearProgressIndicator(
                    progress = { workout.durationSec.toFloat() / longest },
                    modifier = Modifier.fillMaxWidth(),
                    color = HealthOrange
                )
            }
        }
    }
}

@Composable
private fun DetailCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun HourlyStepsCard(day: HealthDay, window: HealthDayWindow) {
    val hourly = remember(day.minutes, window) { day.hourlySteps(window) }
    DetailCard("每小时步数") {
        if (hourly.all { it == null }) {
            Text("当天暂无采样", style = MaterialTheme.typography.bodyMedium)
        } else {
            Canvas(Modifier.fillMaxWidth().height(144.dp)) {
                val max = (hourly.filterNotNull().maxOrNull() ?: 0).coerceAtLeast(1)
                val cell = size.width / hourly.size
                val barWidth = cell * 0.64f
                hourly.forEachIndexed { hour, recorded ->
                    val value = recorded ?: 0
                    val height = (value.toFloat() / max * size.height).coerceAtLeast(2.dp.toPx())
                    drawRoundRect(
                        if (value > 0) HealthBlue else HealthBlue.copy(alpha = 0.16f),
                        topLeft = Offset(hour * cell + (cell - barWidth) / 2f, size.height - height),
                        size = Size(barWidth, height),
                        cornerRadius = CornerRadius(3.dp.toPx())
                    )
                }
            }
            ChartTimes(listOf("00:00", "06:00", "12:00", "18:00", "24:00"))
        }
    }
}

@Composable
private fun MinuteLineCard(
    day: HealthDay,
    window: HealthDayWindow,
    metricCode: String,
    validRange: IntRange,
    title: String,
    unit: String,
    color: Color
) {
    val readings = remember(day.minutes, metricCode) {
        day.minutes.filter { it.metricCode == metricCode && it.valueInt in validRange }
    }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    DetailCard(title) {
        if (readings.isEmpty()) {
            Text("当天暂无采样", style = MaterialTheme.typography.bodyMedium)
        } else {
            val min = readings.minOf { it.valueInt }
            val max = readings.maxOf { it.valueInt }
            val lower = min - 2
            val span = (max + 2 - lower).toFloat()
            val length = window.endSec + 1 - window.startSec
            Text("最低 $min$unit · 最高 $max$unit", style = MaterialTheme.typography.bodyMedium)
            Canvas(Modifier.fillMaxWidth().height(180.dp)) {
                val inset = 4.dp.toPx()
                val width = size.width - 2 * inset
                val height = size.height - 2 * inset
                for (line in 0..3) {
                    val y = inset + height * line / 3
                    drawLine(gridColor, Offset(inset, y), Offset(inset + width, y), 1.dp.toPx())
                }
                val path = Path()
                readings.forEachIndexed { i, sample ->
                    val x = inset + width * (sample.epochMinuteSec - window.startSec).toFloat() / length
                    val y = inset + height * (1f - (sample.valueInt - lower) / span)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    if (readings.size == 1) drawCircle(color, 3.dp.toPx(), Offset(x, y))
                }
                drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            }
            ChartTimes(dayTimeTicks(window))
        }
    }
}

private val timeOfDayFormat = DateTimeFormatter.ofPattern("HH:mm")

private fun dayTimeTicks(window: HealthDayWindow): List<String> {
    val length = window.endSec + 1 - window.startSec
    return (0..3).map { part ->
        Instant.ofEpochSecond(window.startSec + length * part / 4).atZone(window.zone).format(timeOfDayFormat)
    } + "24:00"
}

@Composable
private fun ChartTimes(labels: List<String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (label in labels) Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun SleepDetails(day: HealthDay) {
    DetailCard("睡眠分期") {
        val sleep = day.sleep
        if (sleep == null) {
            Text("当天暂无睡眠记录", style = MaterialTheme.typography.bodyMedium)
        } else {
            val (score, estimated) = SleepScoreEstimator.resolveDisplayScore(
                sleep.sleepScore, sleep.deepMinutes, sleep.lightMinutes, sleep.remMinutes, sleep.awakeMinutes
            )
            val scores = listOfNotNull(
                if (score > 0) "${if (estimated) "评估分" else "睡眠评分"} $score" else null,
                sleep.breathingScore.takeIf { it > 0 }?.let { "呼吸质量 $it" },
                sleep.continuityScore.takeIf { it > 0 }?.let { "连续性 $it" }
            )
            if (scores.isNotEmpty()) Text(scores.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            Text(
                "深睡 ${sleep.deepMinutes} 分 · 浅睡 ${sleep.lightMinutes} 分 · REM ${sleep.remMinutes} 分 · 清醒 ${sleep.awakeMinutes} 分",
                style = MaterialTheme.typography.bodyMedium
            )
            val segments = day.sleepSegments
            if (segments.isNotEmpty()) {
                val start = segments.first().startEpochSec
                val end = segments.maxOf { it.startEpochSec + it.durationSec }
                val duration = (end - start).coerceAtLeast(1)
                Canvas(Modifier.fillMaxWidth().height(132.dp)) {
                    for (segment in segments) {
                        val (topFraction, color) = when (segment.stageCode) {
                            0 -> 0.05f to HealthSleepAwake
                            1 -> 0.28f to HealthSleepRem
                            2 -> 0.50f to HealthSleepLight
                            3 -> 0.72f to HealthSleepDeep
                            else -> 0.35f to HealthTeal
                        }
                        val x = size.width * (segment.startEpochSec - start) / duration
                        val width = size.width * segment.durationSec / duration
                        drawRect(color, Offset(x, size.height * topFraction), Size(width.coerceAtLeast(1f), size.height * (1f - topFraction)))
                    }
                }
            }
        }
    }
}

@Composable
private fun HrvTrendCard(hrvSamples: List<HrvSampleEntity>, window: HealthDayWindow) {
    val recent = remember(hrvSamples) {
        hrvSamples.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f }
            .sortedBy { it.startEpochSec }
    }
    val sdnn = remember(recent) { recent.map { it.sdnn } }
    val rmssd = remember(recent) { recent.map { it.rmssd } }
    val gridColor = MaterialTheme.colorScheme.surfaceVariant

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("HRV 曲线", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (recent.isEmpty()) {
                Text(
                    "当天暂无 HRV 采样",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HrvTrendStats("SDNN", sdnn, Modifier.weight(1f))
                    HrvTrendStats("RMSSD", rmssd, Modifier.weight(1f))
                }
                Canvas(modifier = Modifier.fillMaxWidth().height(128.dp)) {
                    val min = minOf(sdnn.min(), rmssd.min())
                    val max = maxOf(sdnn.max(), rmssd.max())
                    val span = (max - min).coerceAtLeast(1f)
                    val center = min + (max - min) / 2f
                    val inset = 3.dp.toPx()
                    val plotWidth = (size.width - 2 * inset).coerceAtLeast(0f)
                    val plotHeight = size.height - 2 * inset
                    val length = window.endSec + 1 - window.startSec
                    fun xFor(index: Int) = inset + plotWidth *
                        (recent[index].startEpochSec - window.startSec).toFloat() / length
                    fun yFor(value: Float) = size.height / 2f - (value - center) / span * plotHeight
                    for (line in 0..2) {
                        val y = inset + plotHeight * line / 2f
                        drawLine(gridColor, Offset(inset, y), Offset(inset + plotWidth, y), 1.dp.toPx())
                    }

                    val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    fun series(values: List<Float>, color: Color) {
                        if (values.size == 1) {
                            drawCircle(color, 3.dp.toPx(), Offset(xFor(0), yFor(values.first())))
                        } else {
                            val curve = Path().apply {
                                moveTo(xFor(0), yFor(values.first()))
                                for (index in 1 until values.size) lineTo(xFor(index), yFor(values[index]))
                            }
                            drawPath(curve, color, style = stroke)
                        }
                    }
                    series(sdnn, HealthTeal)
                    series(rmssd, HealthBlue)
                }
                ChartTimes(dayTimeTicks(window))
                Text(
                    "SDNN (青) · RMSSD (蓝)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun HrvTrendStats(label: String, values: List<Float>, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            String.format(Locale.US, "最新 %.1f ms", values.last()),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            String.format(Locale.US, "平均 %.1f ms\n最低 %.1f ms\n最高 %.1f ms", values.average(), values.min(), values.max()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun IntensityStateCard(intensityStates: List<IntensityStateEntity>) {
    val byMotionType = remember(intensityStates) { intensityStates.groupBy { it.motionType }.toSortedMap() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("活动状态分布", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (intensityStates.isEmpty()) {
                Text(
                    "当天暂无活动状态记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val activeSeconds = intensityStates.sumOf { (it.endEpochSec - it.startEpochSec).coerceAtLeast(0L) }
                Text(
                    String.format(Locale.US, "已同步 %d 段 · 活动总计 %.1f 分钟", intensityStates.size, activeSeconds / 60.0),
                    style = MaterialTheme.typography.bodyMedium
                )
                for ((motionType, intervals) in byMotionType) {
                    val seconds = intervals.sumOf { (it.endEpochSec - it.startEpochSec).coerceAtLeast(0L) }
                    Text(
                        String.format(Locale.US, "活动类型 %d · %d 段 · %.1f 分钟", motionType, intervals.size, seconds / 60.0),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkoutHistorySection(
    workouts: List<WorkoutSummaryEntity>,
    selectedWorkoutId: Int?,
    detailPoints: List<WorkoutDetailPointEntity>,
    paces: List<WorkoutPaceEntity>,
    onSelectWorkout: (Int) -> Unit,
    onRefreshWorkoutDetail: (Int) -> Unit
) {
    val activeId = selectedWorkoutId ?: workouts.firstOrNull()?.recordId
    val dateFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("当日锻炼", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (workouts.isEmpty()) {
                Text(
                    "当天暂无锻炼记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            for (workout in workouts) {
                key(workout.recordId) {
                    val selected = workout.recordId == activeId
                    val date = dateFormat.format(Date(workout.startEpochSec * 1000L))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .selectable(selected = selected, onClick = { onSelectWorkout(workout.recordId) })
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "${SportTypeMapper.label(workout.sportType)} · $date",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(workoutSummaryMetrics(workout), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (selected) {
                        val requester = remember { BringIntoViewRequester() }
                        var detailPlaced by remember { mutableStateOf(false) }
                        val workoutPoints = remember(detailPoints, workout.recordId) {
                            detailPoints.filter { it.recordId == workout.recordId }
                        }
                        val workoutPaces = remember(paces, workout.recordId) {
                            paces.filter { it.recordId == workout.recordId }
                        }
                        WorkoutDetailCard(
                            workoutPoints,
                            workoutPaces,
                            onRefresh = { onRefreshWorkoutDetail(workout.recordId) },
                            modifier = Modifier.bringIntoViewRequester(requester)
                                .onGloballyPositioned { detailPlaced = true }
                        )
                        LaunchedEffect(selectedWorkoutId, detailPlaced) {
                            if (selectedWorkoutId != null && detailPlaced) requester.bringIntoView()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutDetailCard(
    detailPoints: List<WorkoutDetailPointEntity>,
    paces: List<WorkoutPaceEntity>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val postureStats = remember(detailPoints) {
        buildList {
            val strides = detailPoints.mapNotNull { it.strideCm }
            val contacts = detailPoints.mapNotNull { it.groundContactMs }
            val oscillations = detailPoints.mapNotNull { it.verticalOscillationMm }
            if (strides.isNotEmpty()) add(String.format(Locale.US, "平均步幅 %.1f cm", strides.average()))
            if (contacts.isNotEmpty()) add(String.format(Locale.US, "平均触地时间 %.1f ms", contacts.average()))
            if (oscillations.isNotEmpty()) add(String.format(Locale.US, "平均垂直振幅 %.1f mm", oscillations.average()))
        }
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("心率与步频", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                FilledTonalButton(onClick = onRefresh) {
                    Text("刷新详情")
                }
            }
            WorkoutCurves(detailPoints)
            if (postureStats.isNotEmpty()) {
                Text(postureStats.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            Text("分段配速", style = MaterialTheme.typography.titleSmall)
            if (paces.isEmpty()) {
                Text("暂无分段配速", style = MaterialTheme.typography.bodySmall)
            } else {
                paces.forEachIndexed { index, pace ->
                    val paceTime = String.format(Locale.US, "%d:%02d", pace.paceSeconds / 60, pace.paceSeconds % 60)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("第 ${index + 1} 段 · ${pace.distanceMeters} m", style = MaterialTheme.typography.bodySmall)
                        Text(paceTime, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutCurves(detailPoints: List<WorkoutDetailPointEntity>) {
    val heartRates = remember(detailPoints) {
        detailPoints.mapNotNull { point ->
            point.heartRate?.takeIf { it in 30..240 }?.let { point.epochSec to it }
        }
    }
    val cadences = remember(detailPoints) {
        detailPoints.mapNotNull { point ->
            point.stepFreq?.takeIf { it in 1..254 }?.let { point.epochSec to it }
        }
    }
    if (heartRates.isEmpty() && cadences.isEmpty()) {
        Text("暂无有效心率或步频打点", style = MaterialTheme.typography.bodySmall)
        return
    }

    val startSec = detailPoints.first().epochSec
    val duration = (detailPoints.last().epochSec - startSec).coerceAtLeast(1L)
    val low = minOf(heartRates.minOfOrNull { it.second } ?: 255, cadences.minOfOrNull { it.second } ?: 255)
    val high = maxOf(heartRates.maxOfOrNull { it.second } ?: 0, cadences.maxOfOrNull { it.second } ?: 0)
    val center = (low + high) / 2f
    val span = (high - low).coerceAtLeast(20)
    Canvas(Modifier.fillMaxWidth().height(110.dp)) {
        val inset = 4.dp.toPx()
        val plotWidth = (size.width - 2 * inset).coerceAtLeast(0f)
        val plotHeight = (size.height - 2 * inset).coerceAtLeast(0f)

        fun drawSeries(samples: List<Pair<Long, Int>>, color: Color) {
            if (samples.isEmpty()) return
            fun position(time: Long, value: Int): Offset = Offset(
                x = inset + (time - startSec).toFloat() / duration * plotWidth,
                y = size.height / 2f - (value - center) / span * plotHeight
            )
            val first = position(samples.first().first, samples.first().second)
            if (samples.size == 1) {
                drawCircle(color, radius = 3.dp.toPx(), center = first)
                return
            }
            val path = Path().apply {
                moveTo(first.x, first.y)
                for (index in 1 until samples.size) {
                    val (time, value) = samples[index]
                    val point = position(time, value)
                    lineTo(point.x, point.y)
                }
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }

        drawSeries(heartRates, HealthHeartCoral)
        drawSeries(cadences, HealthBlue)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (heartRates.isNotEmpty()) Text("心率 (bpm)", color = HealthHeartCoral, style = MaterialTheme.typography.labelSmall)
        if (cadences.isNotEmpty()) Text("步频 (步/分)", color = HealthBlue, style = MaterialTheme.typography.labelSmall)
    }
}
