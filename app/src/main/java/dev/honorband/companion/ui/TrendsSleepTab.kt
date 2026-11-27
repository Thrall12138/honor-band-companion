package dev.honorband.companion.ui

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.honorband.companion.data.MinuteSampleEntity
import dev.honorband.companion.data.SleepSegmentEntity
import dev.honorband.companion.data.SleepSessionEntity
import dev.honorband.companion.ui.theme.HealthBlue
import dev.honorband.companion.ui.theme.HealthHeartCoral
import dev.honorband.companion.ui.theme.HealthSleepAwake
import dev.honorband.companion.ui.theme.HealthSleepDeep
import dev.honorband.companion.ui.theme.HealthSleepLight
import dev.honorband.companion.ui.theme.HealthSleepRem
import dev.honorband.companion.ui.theme.HealthTeal
import java.util.Calendar

@Composable
fun TrendsSleepTab(
    minuteSamples: List<MinuteSampleEntity>,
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
