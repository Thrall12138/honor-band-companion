package com.thrall.band.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.STRESS_METRIC_CODE
import com.thrall.band.ble.protocol.BODY_ENERGY_METRIC
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.HealthDay
import com.thrall.band.data.HealthDayWindow
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutRecoveryEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.data.recordedActivityHours
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthOrange
import com.thrall.band.ui.theme.HealthTeal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun HealthDetailScreen(
    metric: HealthMetric,
    day: HealthDay,
    metadata: DeviceMetadataUiState,
    selectedWorkoutId: Int?,
    workoutPoints: List<WorkoutDetailPointEntity>,
    workoutPaces: List<WorkoutPaceEntity>,
    workoutRecovery: WorkoutRecoveryEntity?,
    zone: ZoneId,
    period: HealthPeriod,
    periodValues: PeriodValues,
    onOpenDay: (LocalDate) -> Unit,
    onSelectWorkout: (Int) -> Unit,
    onRefreshWorkout: (Int) -> Unit
) {
    val window = remember(day.date, zone) { HealthDayWindow(day.date, zone) }
    val scrollState = rememberScrollState()
    LaunchedEffect(day.date, period) { scrollState.scrollTo(0) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (period != HealthPeriod.DAY) {
            HealthPeriodChart(metric, period, period.window(day.date), periodValues, onOpenDay)
            return@Column
        }
        when (metric) {
            HealthMetric.ACTIVITY -> Unit
            HealthMetric.HEART_RATE -> HeartRateTimeline(day.minutes, window, HealthHeartCoral)
            HealthMetric.BLOOD_OXYGEN -> MinuteReadings(day, window, "BLOOD_OXYGEN", 70..100,
                "血氧曲线", "%", HealthBlue, 100.0)
            HealthMetric.CALORIES -> {
                ActivityTimeline(day.minutes, window, isCalories = true, color = HealthOrange)
                GoalSummaryCard("活动消耗", day.calories, metadata.calorieGoal, "千卡")
            }
            HealthMetric.STEPS -> {
                ActivityTimeline(day.minutes, window, isCalories = false, color = HealthBlue)
                GoalSummaryCard("当日步数", day.steps, metadata.stepGoal, "步")
            }
            HealthMetric.WORKOUT_DURATION -> {
                val exercise = remember(day, window) { day.exerciseIntervals(window) }
                val bars = remember(exercise, window) {
                    window.bars(1800) { start, end ->
                        exercise.sumOf { (minOf(end, it.last + 1) - maxOf(start, it.first)).coerceAtLeast(0) } / 60.0
                    }
                }
                DailyIntervalChart("分时锻炼", window, "分钟", bars, HealthOrange)
                GoalSummaryCard("锻炼时长", (day.exerciseSeconds(window) / 60).toInt(), metadata.activeMinutesGoal, "分钟")
            }
            HealthMetric.ACTIVE_HOURS -> {
                val count = remember(day.minutes, window) { day.hourlySteps(window).recordedActivityHours() }
                DetailCard("活动小时数") {
                    Text(count?.let { "$it 小时" } ?: "当天暂无步数采样", style = MaterialTheme.typography.titleLarge)
                    Text("每个步数大于零的小时计一次，按本地分钟步数估算。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val hourly = remember(day.minutes, window) {
                    val steps = activityTimeBuckets(day.minutes, window, "STEPS")
                    window.bars(3600) { start, end ->
                        val recorded = steps.filter { it.startSec in start until end }.mapNotNull { it.total }
                        if (recorded.isEmpty()) null else if (recorded.any { it > 0 }) 1.0 else 0.0
                    }
                }
                DailyIntervalChart("分时活动", window, "小时", hourly, HealthTeal)
            }
            HealthMetric.STRESS -> MinuteReadings(day, window, STRESS_METRIC_CODE, 1..100,
                "压力曲线", "分", HealthTeal, 100.0)
            HealthMetric.BODY_ENERGY -> MinuteReadings(day, window, BODY_ENERGY_METRIC, 0..100,
                "身体能量曲线", "分", HealthTeal, 100.0)
            HealthMetric.HRV -> HrvDetails(day.hrv, window)
            HealthMetric.SLEEP -> SleepDayDetails(day, zone)
            HealthMetric.WORKOUT -> {
                val bars = remember(day.workouts, window) {
                    window.bars(1800) { start, end -> day.workouts.count { it.startEpochSec in start until end }.toDouble() }
                }
                DailyIntervalChart("分时锻炼次数", window, "次", bars, HealthOrange)
                WorkoutHistorySection(day.workouts, selectedWorkoutId, workoutPoints, workoutPaces, workoutRecovery,
                    window, onSelectWorkout, onRefreshWorkout)
            }
        }
    }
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
internal fun DetailCard(title: String, content: @Composable ColumnScope.() -> Unit) {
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
private fun MinuteReadings(
    day: HealthDay, window: HealthDayWindow, metric: String, range: IntRange,
    title: String, unit: String, color: Color, upper: Double
) {
    val samples = remember(day.minutes, metric, range) {
        day.minutes.filter { it.metricCode == metric && it.valueInt in range }
            .map { TimedReading(it.epochMinuteSec, it.valueInt.toDouble()) }
    }
    DailyReadingChart(title, window, unit, listOf(ChartSeries(title, color, samples)), 60 * 60L, upper)
}

@Composable
private fun HrvDetails(samples: List<HrvSampleEntity>, window: HealthDayWindow) {
    val series = remember(samples) {
        val valid = samples.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f }
        listOf(
            ChartSeries("SDNN", HealthTeal, valid.map { TimedReading(it.startEpochSec, it.sdnn.toDouble()) }),
            ChartSeries("RMSSD", HealthBlue, valid.map { TimedReading(it.startEpochSec, it.rmssd.toDouble()) })
        )
    }
    DailyReadingChart("HRV 曲线", window, "ms", series, 60 * 60L)
    if (series.first().values.isNotEmpty()) DetailCard("当日 HRV") {
        for (line in series) {
            val readings = line.values.map { it.value }
            Text("${line.label}  平均 ${formatDecimal(readings.average(), 1)} ms",
                color = line.color, style = MaterialTheme.typography.titleSmall)
            Text("最低 ${formatDecimal(readings.min(), 1)} · 最高 ${formatDecimal(readings.max(), 1)} ms",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val workoutDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)

internal fun formatWorkoutStart(epochSec: Long, zone: ZoneId): String =
    Instant.ofEpochSecond(epochSec).atZone(zone).format(workoutDateFormatter)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkoutHistorySection(
    workouts: List<WorkoutSummaryEntity>,
    selectedWorkoutId: Int?,
    detailPoints: List<WorkoutDetailPointEntity>,
    paces: List<WorkoutPaceEntity>,
    recovery: WorkoutRecoveryEntity?,
    window: HealthDayWindow,
    onSelectWorkout: (Int) -> Unit,
    onRefreshWorkoutDetail: (Int) -> Unit
) {
    val activeId = selectedWorkoutId ?: workouts.firstOrNull()?.recordId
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
                    val date = formatWorkoutStart(workout.startEpochSec, window.zone)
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
                            window,
                            onRefresh = { onRefreshWorkoutDetail(workout.recordId) },
                            modifier = Modifier.bringIntoViewRequester(requester)
                                .onGloballyPositioned { detailPlaced = true }
                        )
                        if (recovery?.recordId == workout.recordId &&
                            recovery.startEpochSec in workout.startEpochSec..(workout.startEpochSec + workout.durationSec + 600)) {
                            DetailCard("恢复心率") {
                                Text("1 分钟 ${recovery.oneMinute} 次/分")
                                Text("2 分钟 ${recovery.twoMinutes} 次/分")
                            }
                        }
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
    window: HealthDayWindow,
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
            WorkoutCurves(detailPoints, window)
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
private fun WorkoutCurves(points: List<WorkoutDetailPointEntity>, window: HealthDayWindow) {
    val series = remember(points) {
        val heart = points.mapNotNull { point ->
            point.heartRate?.takeIf { it in 30..240 }?.let { TimedReading(point.epochSec, it.toDouble()) }
        }
        val cadence = points.mapNotNull { point ->
            point.stepFreq?.takeIf { it in 1..254 }?.let { TimedReading(point.epochSec, it.toDouble()) }
        }
        listOf(ChartSeries("心率", HealthHeartCoral, heart), ChartSeries("步频", HealthBlue, cadence))
    }
    DailyReadingPlot("锻炼心率与步频", window, "/分", series, 20 * 60L)
}
