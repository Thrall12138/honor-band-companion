package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.data.DailySummaryEntity
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.HrvSampleEntity
import com.thrall.band.data.MinuteSampleEntity
import com.thrall.band.data.SleepSessionEntity
import com.thrall.band.data.WorkoutSummaryEntity
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthGreen
import com.thrall.band.ui.theme.HealthHeartCoral
import com.thrall.band.ui.theme.HealthOrange
import com.thrall.band.ui.theme.HealthSleepAwake
import com.thrall.band.ui.theme.HealthSleepDeep
import com.thrall.band.ui.theme.HealthSleepLight
import com.thrall.band.ui.theme.HealthSleepRem
import com.thrall.band.ui.theme.HealthTeal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeTab(
    connectionState: ConnectionState,
    metadata: DeviceMetadataUiState,
    dailySummary: DailySummaryEntity?,
    minuteSamples: List<MinuteSampleEntity>,
    hrvSamples: List<HrvSampleEntity>,
    latestSleep: SleepSessionEntity?,
    workouts: List<WorkoutSummaryEntity>,
    isSyncing: Boolean,
    onSyncClick: () -> Unit,
    onOpenWorkout: (Int) -> Unit = {}
) {
    val steps = dailySummary?.totalSteps ?: 0
    val calories = dailySummary?.totalCalories ?: 0
    val activeMin = dailySummary?.activeMinutes ?: 0
    val distanceKm = (dailySummary?.totalDistanceMeters ?: 0) / 1000f

    val hrPoints = minuteSamples
        .filter { it.metricCode == "DYNAMIC_HEART_RATE" && it.valueInt > 0 }
        .takeLast(36)
        .map { it.valueInt }
    val latestHr = hrPoints.lastOrNull() ?: dailySummary?.restingHr
    val spo2Latest = minuteSamples
        .lastOrNull { it.metricCode == "BLOOD_OXYGEN" && it.valueInt > 0 }?.valueInt

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header Status Card (Google Health Style)
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = if (connectionState == ConnectionState.READY) {
                                HealthGreen.copy(alpha = 0.14f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.BluetoothConnected,
                                    contentDescription = null,
                                    tint = if (connectionState == ConnectionState.READY) HealthGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = metadata.model,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = connectionLabel(connectionState) +
                                    (metadata.batteryPercent?.let { " · 电量 $it%" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onSyncClick,
                        enabled = !isSyncing && !metadata.isPaused
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isSyncing) "同步中" else "同步")
                    }
                }
                if (isSyncing) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
                }
            }
        }

        // Concentric Google Fit Rings Card
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                ConcentricActivityRings(
                    stepsProgress = (steps.toFloat() / metadata.stepGoal.coerceAtLeast(1)).coerceIn(0f, 1.2f),
                    caloriesProgress = (calories.toFloat() / metadata.calorieGoal.coerceAtLeast(1)).coerceIn(0f, 1.2f),
                    activeProgress = (activeMin.toFloat() / metadata.activeMinutesGoal.coerceAtLeast(1)).coerceIn(0f, 1.2f),
                    modifier = Modifier.size(136.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RingMetricLegend(
                        dotColor = HealthBlue,
                        label = "步数",
                        value = "$steps / ${metadata.stepGoal}"
                    )
                    RingMetricLegend(
                        dotColor = HealthOrange,
                        label = "活动热量",
                        value = "$calories 千卡"
                    )
                    RingMetricLegend(
                        dotColor = HealthTeal,
                        label = "中高强度",
                        value = "$activeMin 分钟 · ${String.format(Locale.US, "%.2f", distanceKm)} km"
                    )
                }
            }
        }

        // Heart Rate & SpO2 Pair Cards
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = HealthHeartCoral,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("心率", style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = latestHr?.let { "$it bpm" } ?: "-- bpm",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = dailySummary?.restingHr?.let { "静息 $it bpm" } ?: "动态心率曲线",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    MiniSparkline(
                        points = hrPoints,
                        lineColor = HealthHeartCoral,
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    )
                }
            }

            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.BatteryChargingFull,
                            contentDescription = null,
                            tint = HealthBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("血氧与爬升", style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = spo2Latest?.let { "$it%" } ?: "--%",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "累计爬升 ${dailySummary?.climbHeightMeters ?: 0} 米",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "离线本地存储",
                        style = MaterialTheme.typography.labelSmall,
                        color = HealthTeal
                    )
                }
            }
        }

        HrvRecoveryCard(hrvSamples)

        // TruSleep Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Hotel, contentDescription = null, tint = HealthSleepDeep)
                        Spacer(Modifier.width(8.dp))
                        Text("科学睡眠", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = latestSleep?.let { "评分 ${it.sleepScore}" } ?: "暂无记录",
                        style = MaterialTheme.typography.labelLarge,
                        color = HealthSleepDeep,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (latestSleep != null) {
                    val totalMin = latestSleep.deepMinutes + latestSleep.lightMinutes + latestSleep.remMinutes
                    val h = totalMin / 60
                    val m = totalMin % 60
                    Text(
                        text = "夜间睡眠 ${h}小时${m}分",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(10.dp))
                    SleepProportionBar(
                        deep = latestSleep.deepMinutes,
                        light = latestSleep.lightMinutes,
                        rem = latestSleep.remMinutes,
                        awake = latestSleep.awakeMinutes
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "深睡 ${latestSleep.deepMinutes}m · 浅睡 ${latestSleep.lightMinutes}m · REM ${latestSleep.remMinutes}m · 清醒 ${latestSleep.awakeMinutes}m",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "连接手环并点击同步后，将展示昨晚睡眠评分与四阶段结构。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Latest Workout Card
        val latestWorkout = workouts.firstOrNull()
        val workoutClick = if (latestWorkout != null) {
            Modifier.clickable(role = Role.Button) { onOpenWorkout(latestWorkout.recordId) }
        } else {
            Modifier
        }
        Card(
            modifier = workoutClick.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.DirectionsRun, contentDescription = null, tint = HealthOrange)
                    Spacer(Modifier.width(8.dp))
                    Text("最近锻炼", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                if (latestWorkout != null) {
                    val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                    Text(
                        text = "${SportTypeMapper.label(latestWorkout.sportType)} · ${fmt.format(Date(latestWorkout.startEpochSec * 1000L))}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = workoutSummaryMetrics(latestWorkout),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "近 30 天暂无单次锻炼记录，或等待下次同步拉取。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

internal fun workoutSummaryMetrics(workout: WorkoutSummaryEntity): String {
    val hours = workout.durationSec / 3600
    val minutes = workout.durationSec / 60 % 60
    val seconds = workout.durationSec % 60
    val duration = if (hours > 0) "${hours}小时${minutes}分${seconds}秒" else "${minutes}分${seconds}秒"
    val distance = String.format(Locale.US, "%.2f km", workout.distanceMeters / 1000f)
    val avgHr = if (workout.avgHr > 0) " · 平均心率 ${workout.avgHr} bpm" else ""
    return "$duration · $distance · ${workout.calories} 千卡$avgHr"
}

@Composable
private fun HrvRecoveryCard(hrvSamples: List<HrvSampleEntity>) {
    val validSamples = hrvSamples.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f }
    val latest = validSamples.maxByOrNull { it.startEpochSec }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "HRV 恢复与自主神经指数",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (latest == null) {
                Text(
                    "暂无有效 HRV 样本",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HrvReading("SDNN", latest.sdnn, Modifier.weight(1f))
                    HrvReading("RMSSD", latest.rmssd, Modifier.weight(1f))
                }
                val status = when {
                    latest.rmssd >= 45f -> "恢复良好"
                    latest.rmssd >= 25f -> "状态平稳"
                    else -> "注意休息"
                }
                Text(
                    "$status · 已同步 ${validSamples.size} 段",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun HrvReading(label: String, value: Float, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            String.format(Locale.US, "%.1f ms", value),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ConcentricActivityRings(
    stepsProgress: Float,
    caloriesProgress: Float,
    activeProgress: Float,
    modifier: Modifier = Modifier
) {
    val trackAlpha = 0.16f
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.11f
        val gap = strokeWidth * 0.35f

        fun drawRing(inset: Float, progress: Float, color: Color) {
            val topLeft = Offset(inset, inset)
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            drawArc(
                color = color.copy(alpha = trackAlpha),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = (progress * 360f).coerceIn(4f, 360f),
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }

        drawRing(strokeWidth / 2f, stepsProgress, HealthBlue)
        drawRing(strokeWidth / 2f + strokeWidth + gap, caloriesProgress, HealthOrange)
        drawRing(strokeWidth / 2f + (strokeWidth + gap) * 2f, activeProgress, HealthTeal)
    }
}

@Composable
private fun RingMetricLegend(dotColor: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(dotColor))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text = value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun MiniSparkline(points: List<Int>, lineColor: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        if (points.size < 2) return@Canvas
        val min = points.min().toFloat()
        val max = points.max().toFloat()
        val span = (max - min).coerceAtLeast(8f)
        val path = Path()
        points.forEachIndexed { i, v ->
            val x = (i.toFloat() / (points.size - 1)) * size.width
            val y = size.height - ((v - min) / span) * (size.height * 0.8f) - size.height * 0.1f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path = path, color = lineColor, style = Stroke(width = 4f, cap = StrokeCap.Round))
    }
}

@Composable
private fun SleepProportionBar(deep: Int, light: Int, rem: Int, awake: Int) {
    val total = (deep + light + rem + awake).coerceAtLeast(1).toFloat()
    Row(
        modifier = Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (deep > 0) Box(Modifier.weight(deep / total).fillMaxSize().background(HealthSleepDeep))
        if (light > 0) Box(Modifier.weight(light / total).fillMaxSize().background(HealthSleepLight))
        if (rem > 0) Box(Modifier.weight(rem / total).fillMaxSize().background(HealthSleepRem))
        if (awake > 0) Box(Modifier.weight(awake / total).fillMaxSize().background(HealthSleepAwake))
    }
}

fun connectionLabel(state: ConnectionState): String = when (state) {
    ConnectionState.READY -> "手环已连接"
    ConnectionState.CONNECTING -> "正在建立蓝牙连接"
    ConnectionState.NEGOTIATING -> "正在链路协商"
    ConnectionState.PAUSED -> "已暂停接管（礼让原厂 App）"
    ConnectionState.PERMISSION_REQUIRED -> "缺少蓝牙连接权限"
    ConnectionState.BAND_NOT_FOUND -> "未发现已配对的荣耀手环 11 Pro"
    ConnectionState.DISCONNECTED -> "待连接"
}
