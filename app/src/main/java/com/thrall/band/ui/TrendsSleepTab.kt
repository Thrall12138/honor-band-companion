package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSegmentEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import com.thrall.band.ui.theme.HealthTeal
import java.util.Calendar
import java.util.Locale

@Composable
fun TrendsSleepTab(
    minuteSamples: List<MinuteSampleEntity>,
    hrvSamples: List<HrvSampleEntity>,
    latestSleep: SleepSessionEntity?,
    sleepSegments: List<SleepSegmentEntity>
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
    }
}

@Composable
private fun HrvTrendCard(hrvSamples: List<HrvSampleEntity>) {
    val recent = remember(hrvSamples) { hrvSamples.sortedBy { it.startEpochSec }.takeLast(48) }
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
            if (recent.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HrvTrendStats("SDNN", sdnn, Modifier.weight(1f))
                    HrvTrendStats("RMSSD", rmssd, Modifier.weight(1f))
                }
            }
            if (recent.size < 2) {
                Text(
                    "暂无 HRV 样本，请先在今日页执行同步",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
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
