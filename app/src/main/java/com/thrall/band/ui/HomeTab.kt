package com.thrall.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.STRESS_METRIC_CODE
import com.thrall.band.ble.protocol.BODY_ENERGY_METRIC
import com.thrall.band.ble.protocol.SleepScoreEstimator
import com.thrall.band.ble.protocol.SportTypeMapper
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.HealthDay
import com.thrall.band.data.HealthDayWindow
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
import java.util.Locale
import java.time.ZoneId

internal enum class HealthMetric(val title: String) {
    ACTIVITY("活动"), // Retained for saved navigation state from older installations.
    HEART_RATE("心率"),
    BLOOD_OXYGEN("血氧"),
    HRV("HRV"),
    SLEEP("睡眠"),
    BODY_ENERGY("身体能量"),
    CALORIES("卡路里"),
    STEPS("步数"),
    WORKOUT_DURATION("锻炼时长"),
    ACTIVE_HOURS("活动小时数"),
    STRESS("压力"),
    WORKOUT("锻炼记录")
}

private data class HealthTile(
    val metric: HealthMetric,
    val value: String?,
    val subtitle: String?,
    val icon: ImageVector,
    val color: Color,
    val samples: List<Int>? = null
)

private val homeHorizontalPadding = 16.dp
private val cardPadding = 16.dp
private val cardSpacing = 8.dp
private val tileSpacing = 12.dp
private val tileIconSize = 18.dp
private val tileTitleSpacing = 6.dp
private val sparklineHeight = 32.dp
private val emptyTileSubtitleHeight = 16.dp

@Composable
internal fun HomeTab(
    day: HealthDay,
    metadata: DeviceMetadataUiState,
    zone: ZoneId,
    scrollState: LazyListState,
    onOpenDetail: (HealthMetric) -> Unit
) {
    val heart = remember(day.minutes) { day.recentReadings("DYNAMIC_HEART_RATE", 30..220) }
    val oxygen = remember(day.minutes) { day.recentReadings("BLOOD_OXYGEN", 70..100) }
    val stress = remember(day.minutes) {
        day.minutes.lastOrNull { it.metricCode == STRESS_METRIC_CODE && it.valueInt in 1..100 }?.valueInt
    }
    val energy = remember(day.minutes) {
        day.minutes.lastOrNull { it.metricCode == BODY_ENERGY_METRIC && it.valueInt in 0..100 }?.valueInt
    }
    val window = remember(day.date, zone) { HealthDayWindow(day.date, zone) }
    val exercise = remember(day, window) { day.exerciseSeconds(window) }
    val resting = day.summary?.restingHr?.takeIf { it in 30..220 }
        ?: day.minutes.lastOrNull {
            (it.metricCode == "RESTING_HEART_RATE" || it.metricCode == "RESTING_HEART_RATE_V2") && it.valueInt in 30..220
        }?.valueInt
    val activeHours = remember(window, day.minutes) {
        day.hourlySteps(window).recordedActivityHours()
    }
    val workout = day.workouts.firstOrNull()
    val vitals = listOf(
        HealthTile(HealthMetric.HEART_RATE, (heart.lastOrNull() ?: resting)?.let { "$it bpm" },
            resting?.let { "静息 $it bpm" }, Icons.Rounded.Favorite, HealthHeartCoral, heart),
        HealthTile(HealthMetric.BLOOD_OXYGEN, oxygen.lastOrNull()?.let { "$it%" },
            oxygen.lastOrNull()?.let { "最近一次" }, Icons.Rounded.WaterDrop, HealthBlue, oxygen)
    )
    val metrics = listOf(
        HealthTile(HealthMetric.CALORIES, day.calories?.let { "$it 千卡" },
            day.calories?.let { "目标 ${metadata.calorieGoal} 千卡" }, Icons.Rounded.LocalFireDepartment, HealthOrange),
        HealthTile(HealthMetric.STEPS, day.steps?.let { "$it 步" },
            day.steps?.let { "目标 ${metadata.stepGoal} 步" }, Icons.AutoMirrored.Rounded.DirectionsWalk, HealthBlue),
        HealthTile(HealthMetric.WORKOUT_DURATION, "${exercise / 60} 分钟",
            "目标 ${metadata.activeMinutesGoal} 分钟", Icons.Rounded.Timer, HealthOrange),
        HealthTile(HealthMetric.ACTIVE_HOURS, activeHours?.let { "$it 小时" },
            activeHours?.let { "按分钟步数估算" }, Icons.Rounded.Schedule, HealthTeal),
        HealthTile(HealthMetric.STRESS, stress?.let { "$it 分" },
            stress?.let { "最近一次" }, Icons.Rounded.SelfImprovement, HealthTeal),
        HealthTile(HealthMetric.BODY_ENERGY, energy?.let { "$it 分" },
            null, Icons.Rounded.Bolt, HealthTeal),
        HealthTile(HealthMetric.WORKOUT, workout?.let { SportTypeMapper.label(it.sportType) },
            workout?.let { "当天 ${day.workouts.size} 条" }, Icons.AutoMirrored.Rounded.DirectionsRun, HealthOrange)
    )
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (fontScale > 1.4f || maxWidth < 330.dp) 1 else 2
        val ringSize = if (columns == 1) 98.dp else 134.dp

        val vitalRows = rememberTileRows(vitals, columns, maxWidth)
        val metricRows = rememberTileRows(metrics, columns, maxWidth)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = scrollState,
            contentPadding = PaddingValues(horizontal = homeHorizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "activity") {
                HomeCard {
                    Text("活动", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    ActivityRingsSummary(day, metadata, exercise, ringSize)
                }
            }
            tileRows(vitalRows, onOpenDetail)
            item(key = "hrv") { HrvHomeCard(day) { onOpenDetail(HealthMetric.HRV) } }
            item(key = "sleep") { SleepHomeCard(day) { onOpenDetail(HealthMetric.SLEEP) } }
            tileRows(metricRows, onOpenDetail)
        }
    }
}

private fun HealthDay.recentReadings(metric: String, validRange: IntRange): List<Int> =
    minutes.asReversed().asSequence()
        .filter { it.metricCode == metric && it.valueInt in validRange }
        .take(36)
        .map { it.valueInt }
        .toList()
        .asReversed()

@Composable
private fun ActivityRingsSummary(day: HealthDay, metadata: DeviceMetadataUiState, duration: Long, ringSize: Dp) {
    val steps = day.steps
    val calories = day.calories
    val scores = listOf(
        (steps ?: 0).toFloat() / metadata.stepGoal.coerceAtLeast(1) to HealthBlue,
        (calories ?: 0).toFloat() / metadata.calorieGoal.coerceAtLeast(1) to HealthOrange,
        duration / (metadata.activeMinutesGoal.coerceAtLeast(1) * 60f) to HealthTeal
    )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(ringSize)) {
            val strokeWidth = size.minDimension * 0.11f
            val stroke = Stroke(strokeWidth, cap = StrokeCap.Round)
            scores.forEachIndexed { index, (progress, color) ->
                val inset = strokeWidth * (0.5f + 1.35f * index)
                val topLeft = Offset(inset, inset)
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                drawArc(color.copy(alpha = 0.16f), 0f, 360f, false, topLeft, arcSize, style = stroke)
                if (progress > 0) drawArc(color, -90f, progress.coerceAtMost(1f) * 360f, false, topLeft, arcSize, style = stroke)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            RingLegend("步数", steps?.let { "$it / ${metadata.stepGoal} 步" }, HealthBlue)
            RingLegend("活动热量", "${calories ?: "—"} / ${metadata.calorieGoal} 千卡", HealthOrange)
            RingLegend("锻炼时长", "${duration / 60} / ${metadata.activeMinutesGoal} 分钟", HealthTeal)
        }
    }
}

@Composable
private fun RingLegend(label: String, value: String?, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value ?: "—", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun HomeCard(
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val cardModifier = modifier.fillMaxWidth()
    val shape = RoundedCornerShape(24.dp)
    val colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface
    )
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(cardPadding), verticalArrangement = Arrangement.spacedBy(cardSpacing), content = content)
    }
    if (onClick == null) Card(modifier = cardModifier, shape = shape, colors = colors, content = body)
    else Card(onClick, cardModifier, shape = shape, colors = colors, content = body)
}

private data class HealthTileRow(val tiles: List<HealthTile>, val height: Dp)

private val HealthTile.subtitleText: String?
    get() = subtitle ?: "暂无记录".takeIf { value == null }

@Composable
private fun rememberTileRows(tiles: List<HealthTile>, columns: Int, width: Dp): List<HealthTileRow> {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 40)
    val titleStyle = MaterialTheme.typography.labelLarge
    val valueStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
    val subtitleStyle = MaterialTheme.typography.bodySmall
    return remember(tiles, columns, width, density, measurer, titleStyle, valueStyle, subtitleStyle) {
        with(density) {
            val listWidth = width.roundToPx() - 2 * homeHorizontalPadding.roundToPx()
            tiles.chunked(columns).map { row ->
                val tileWidth = (listWidth - tileSpacing.roundToPx() * (row.size - 1)) / row.size
                val contentWidth = (tileWidth - 2 * cardPadding.roundToPx()).coerceAtLeast(1)
                val height = row.maxOf { tile ->
                    tileContentHeight(tile, contentWidth, measurer, titleStyle, valueStyle, subtitleStyle)
                }
                HealthTileRow(row, height.toDp())
            }
        }
    }
}

// Match the widths, typography and spacing used by the card.
private fun Density.tileContentHeight(
    tile: HealthTile, width: Int, measurer: TextMeasurer,
    titleStyle: TextStyle, valueStyle: TextStyle, subtitleStyle: TextStyle
): Int {
    fun textHeight(text: String, style: TextStyle, maxWidth: Int) =
        measurer.measure(text, style, constraints = Constraints(maxWidth = maxWidth.coerceAtLeast(1))).size.height

    val icon = tileIconSize.roundToPx()
    val spacing = cardSpacing.roundToPx()
    val title = textHeight(tile.metric.title, titleStyle, width - icon - tileTitleSpacing.roundToPx())
    val value = textHeight(tile.value ?: "—", valueStyle, width)
    val subtitle = tile.subtitleText
    val subtitleAndGap = when {
        subtitle != null -> textHeight(subtitle, subtitleStyle, width) + spacing
        tile.samples != null -> emptyTileSubtitleHeight.roundToPx() + spacing
        else -> 0
    }
    val chartAndGap = if (tile.samples == null) 0 else sparklineHeight.roundToPx() + spacing
    val minHeight = if (tile.samples == null) 112.dp else 152.dp
    return maxOf(minHeight.roundToPx(),
        2 * cardPadding.roundToPx() + maxOf(icon, title) + spacing + value + subtitleAndGap + chartAndGap)
}

private fun LazyListScope.tileRows(rows: List<HealthTileRow>, onOpen: (HealthMetric) -> Unit) {
    items(rows, key = { it.tiles.first().metric.name + "-row" }, contentType = { "tiles" }) { row ->
        Row(
            Modifier.fillMaxWidth().height(row.height),
            horizontalArrangement = Arrangement.spacedBy(tileSpacing)
        ) {
            for (tile in row.tiles) {
                HomeCard(
                    onClick = { onOpen(tile.metric) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(tileTitleSpacing), verticalAlignment = Alignment.CenterVertically) {
                        Icon(tile.icon, contentDescription = null, tint = tile.color, modifier = Modifier.size(tileIconSize))
                        Text(tile.metric.title, style = MaterialTheme.typography.labelLarge)
                    }
                    Text(tile.value ?: "—", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    val subtitle = tile.subtitleText
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (tile.samples != null) {
                        Spacer(Modifier.height(emptyTileSubtitleHeight))
                    }
                    tile.samples?.let { MiniSparkline(it, tile.color) }
                }
            }
        }
    }
}

@Composable
private fun MiniSparkline(samples: List<Int>, color: Color) {
    Spacer(Modifier.fillMaxWidth().height(sparklineHeight).drawWithCache {
        if (samples.isEmpty()) return@drawWithCache onDrawBehind { }
        val inset = 3.dp.toPx()
        val width = (size.width - inset * 2).coerceAtLeast(0f)
        val height = (size.height - inset * 2).coerceAtLeast(0f)
        val low = samples.min()
        val span = samples.max() - low
        if (samples.size == 1) {
            return@drawWithCache onDrawBehind { drawCircle(color, inset, center) }
        }
        val curve = Path()
        for ((i, value) in samples.withIndex()) {
            val x = inset + width * i / (samples.size - 1)
            val y = inset + if (span == 0) height / 2 else height * (1f - (value - low).toFloat() / span)
            if (i == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
        }
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
        onDrawBehind { drawPath(curve, color, style = stroke) }
    })
}

@Composable
private fun HrvHomeCard(day: HealthDay, onClick: () -> Unit) {
    val readings = remember(day.hrv) { day.hrv.filter { it.sdnn in 0.5f..500f && it.rmssd in 0.5f..500f } }
    val latest = readings.lastOrNull()
    HomeCard(onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.MonitorHeart, contentDescription = null, tint = HealthTeal)
            Text("HRV 恢复与自主神经指数", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        if (latest == null) {
            Text("暂无 HRV 记录", style = MaterialTheme.typography.bodySmall)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((name, value) in listOf("SDNN" to latest.sdnn, "RMSSD" to latest.rmssd)) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.labelLarge)
                        Text(String.format(Locale.US, "%.1f ms", value), style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Text("当天 ${readings.size} 条读数", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SleepHomeCard(day: HealthDay, onClick: () -> Unit) {
    val sleep = day.sleep
    HomeCard(onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Hotel, contentDescription = null, tint = HealthSleepDeep)
            Text("科学睡眠", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (sleep != null) {
                val (score, estimated) = SleepScoreEstimator.resolveDisplayScore(
                    sleep.sleepScore, sleep.deepMinutes, sleep.lightMinutes, sleep.remMinutes, sleep.awakeMinutes
                )
                if (score > 0) Text("${if (estimated) "评估分" else "睡眠评分"} $score", color = HealthSleepDeep,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        if (sleep == null) {
            Text("暂无睡眠记录", style = MaterialTheme.typography.bodySmall)
        } else {
            val total = sleep.deepMinutes + sleep.lightMinutes + sleep.remMinutes
            Text("${total / 60} 小时 ${total % 60} 分", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold)
            val stages = listOf(sleep.deepMinutes to HealthSleepDeep, sleep.lightMinutes to HealthSleepLight,
                sleep.remMinutes to HealthSleepRem, sleep.awakeMinutes to HealthSleepAwake)
            if (stages.any { it.first > 0 }) {
                Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for ((minutes, color) in stages) {
                        if (minutes > 0) Box(Modifier.weight(minutes.toFloat()).fillMaxSize().background(color))
                    }
                }
            }
            Text("深睡 ${sleep.deepMinutes} 分 · 浅睡 ${sleep.lightMinutes} 分 · REM ${sleep.remMinutes} 分 · 清醒 ${sleep.awakeMinutes} 分",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
