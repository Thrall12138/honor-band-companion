package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.IntensityStateEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import com.thrall.band.ui.theme.HealthTeal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun TrendsSleepTab(
    minuteSamples: List<MinuteSampleEntity>,
    hrvSamples: List<HrvSampleEntity>,
    latestSleep: SleepSessionEntity?,
    sleepSegments: List<SleepSegmentEntity>,
    intensityStates: List<IntensityStateEntity>,
    workouts: List<WorkoutSummaryEntity>,
    selectedWorkoutId: Int?,
    selectedWorkoutPoints: List<WorkoutDetailPointEntity>,
    selectedWorkoutPaces: List<WorkoutPaceEntity>,
    onSelectWorkout: (Int?) -> Unit,
    onRefreshWorkoutDetail: (Int) -> Unit
) {
    val hourlySteps = IntArray(24)
    val cal = Calendar.getInstance()
    minuteSamples.filter { it.metricCode == "STEPS" && it.valueInt > 0 }.forEach { sample ->
        cal.timeInMillis = sample.epochMinuteSec * 1000L
        val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        hourlySteps[hour] += sample.valueInt
    }
    val hrSamples = minuteSamples
        .filter { it.metricCode == "DYNAMIC_HEART_RATE" && it.valueInt in 30..220 }
        .takeLast(120)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 24h Hourly Steps Bar Chart
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("24 小时步数分布", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "按分钟桶 `07 0B` 采样聚合 (${minuteSamples.count { it.metricCode == "STEPS" }} 条步数采样)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                Canvas(modifier = Modifier.fillMaxWidth().height(130.dp)) {
                    val maxStep = (hourlySteps.maxOrNull() ?: 1).coerceAtLeast(100).toFloat()
                    val barSpace = size.width / 24f
                    val barW = barSpace * 0.62f
                    hourlySteps.forEachIndexed { h, value ->
                        val ratio = (value / maxStep).coerceIn(0.03f, 1f)
                        val barH = size.height * ratio
                        drawRoundRect(
                            color = if (value > 0) HealthBlue else HealthBlue.copy(alpha = 0.16f),
                            topLeft = Offset(h * barSpace + (barSpace - barW) / 2f, size.height - barH),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(6f, 6f)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("00:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("08:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("16:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("23:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Heart Rate Curve Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("连续心率走势", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                val minHr = hrSamples.minOfOrNull { it.valueInt } ?: 0
                val maxHr = hrSamples.maxOfOrNull { it.valueInt } ?: 0
                val avgHr = if (hrSamples.isEmpty()) 0 else hrSamples.sumOf { it.valueInt } / hrSamples.size
                Text(
                    text = if (hrSamples.isEmpty()) "暂无分钟心率数据" else "最低 $minHr · 平均 $avgHr · 最高 $maxHr bpm",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                    if (hrSamples.size >= 2) {
                        val low = minHr.toFloat().coerceAtMost(50f)
                        val high = maxHr.toFloat().coerceAtLeast(110f)
                        val span = (high - low).coerceAtLeast(20f)
                        val path = Path()
                        hrSamples.forEachIndexed { idx, s ->
                            val x = (idx.toFloat() / (hrSamples.size - 1)) * size.width
                            val y = size.height - ((s.valueInt - low) / span) * (size.height * 0.85f) - size.height * 0.08f
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path = path, color = HealthHeartCoral, style = Stroke(width = 5f, cap = StrokeCap.Round))
                    }
                }
            }
        }

        HrvTrendCard(hrvSamples)
        BloodOxygenSummary(minuteSamples)
        IntensityStateCard(intensityStates)

        // TruSleep Hypnogram & 3-Score Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("科学睡眠分期图谱 (`07 2C`)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                if (latestSleep != null) {
                    Text(
                        text = "综合分 ${latestSleep.sleepScore} · 呼吸质量 ${latestSleep.breathingScore} · 连续性 ${latestSleep.continuityScore}",
                        style = MaterialTheme.typography.bodySmall,
                        color = HealthTeal
                    )
                    Spacer(Modifier.height(14.dp))
                    Canvas(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                        val totalDur = sleepSegments.sumOf { it.durationSec }.coerceAtLeast(1).toFloat()
                        var xCursor = 0f
                        sleepSegments.forEach { seg ->
                            val w = (seg.durationSec / totalDur) * size.width
                            val (topFraction, color) = when (seg.stageCode) {
                                0 -> 0.05f to HealthSleepAwake
                                1 -> 0.28f to HealthSleepRem
                                2 -> 0.50f to HealthSleepLight
                                3 -> 0.72f to HealthSleepDeep
                                else -> 0.35f to HealthTeal
                            }
                            val h = size.height * (1f - topFraction)
                            drawRect(
                                color = color,
                                topLeft = Offset(xCursor, size.height * topFraction),
                                size = Size(w.coerceAtLeast(2f), h)
                            )
                            xCursor += w
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "共 ${sleepSegments.size} 段微睡眠状态 · 清醒(橙) / REM(紫) / 浅睡(蓝) / 深睡(靛)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "等待科学睡眠帧同步完成后绘制分期图谱。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        WorkoutHistorySection(
            workouts = workouts,
            selectedWorkoutId = selectedWorkoutId,
            detailPoints = selectedWorkoutPoints,
            paces = selectedWorkoutPaces,
            onSelectWorkout = onSelectWorkout,
            onRefreshWorkoutDetail = onRefreshWorkoutDetail
        )
    }
}

@Composable
private fun HrvTrendCard(hrvSamples: List<HrvSampleEntity>) {
    val recent = remember(hrvSamples) {
        hrvSamples.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f }
            .sortedBy { it.startEpochSec }
            .takeLast(48)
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
            Text("HRV 趋势图（23 21）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (recent.size < 2) {
                Text(
                    "暂无有效 HRV 趋势样本，请先同步",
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
                    for (line in 0..2) {
                        val y = inset + plotHeight * line / 2f
                        drawLine(gridColor, Offset(inset, y), Offset(inset + plotWidth, y), 1.dp.toPx())
                    }

                    val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    fun curve(values: List<Float>): Path {
                        val step = plotWidth / (values.size - 1)
                        fun yFor(value: Float) = size.height / 2f - (value - center) / span * plotHeight

                        return Path().apply {
                            moveTo(inset, yFor(values.first()))
                            for (index in 1 until values.size) {
                                val x = inset + step * index
                                val middleX = x - step / 2f
                                val y = yFor(values[index])
                                cubicTo(middleX, yFor(values[index - 1]), middleX, y, x, y)
                            }
                        }
                    }
                    drawPath(curve(sdnn), HealthTeal, style = stroke)
                    drawPath(curve(rmssd), HealthBlue, style = stroke)
                }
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
            Text("活动状态分布（07 1F/20）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (intensityStates.isEmpty()) {
                Text(
                    "暂无活动状态帧，点击同步拉取",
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
    onSelectWorkout: (Int?) -> Unit,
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
            Text("锻炼记录与详情（0x17）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (workouts.isEmpty()) {
                Text(
                    "暂无运动记录。在手环上完成一次 >1 分钟的户外步行或跑步后点击同步，即可查看 17 0A 打点曲线与 17 0C 分段配速",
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
                Text("17 0A 心率与步频", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                FilledTonalButton(onClick = onRefresh) {
                    Text("刷新详情")
                }
            }
            WorkoutCurves(detailPoints)
            if (postureStats.isNotEmpty()) {
                Text(postureStats.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            Text("17 0C 分段配速", style = MaterialTheme.typography.titleSmall)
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

@Composable
private fun BloodOxygenSummary(minuteSamples: List<MinuteSampleEntity>) {
    val readings = remember(minuteSamples) {
        minuteSamples.filter { it.metricCode == "BLOOD_OXYGEN" && it.valueInt in 70..100 }
    }
    val latest = readings.maxByOrNull { it.epochMinuteSec }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("血氧趋势摘要（SpO₂）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (latest == null) "暂无血氧数据" else "最低 ${readings.minOf { it.valueInt }}% · 最高 ${readings.maxOf { it.valueInt }}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (latest != null) {
                Text("最新 ${latest.valueInt}%", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
