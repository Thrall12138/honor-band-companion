package dev.honorband.companion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.honorband.companion.data.DailySummaryEntity
import dev.honorband.companion.data.DeviceMetadataUiState
import dev.honorband.companion.ui.theme.HealthBlue
import dev.honorband.companion.ui.theme.HealthOrange
import dev.honorband.companion.ui.theme.HealthTeal
import kotlin.math.roundToInt

/**
 * Interactive high-freedom custom photo watchface designer backed by live `27 01` hardware dimensions.
 */
@Composable
fun WatchFaceStudioTab(
    metadata: DeviceMetadataUiState,
    dailySummary: DailySummaryEntity?
) {
    val hwWidth = if (metadata.watchFaceWidth > 0) metadata.watchFaceWidth else 286
    val hwHeight = if (metadata.watchFaceHeight > 0) metadata.watchFaceHeight else 482
    val aspectRatio = (hwWidth.toFloat() / hwHeight.coerceAtLeast(1)).coerceIn(0.45f, 1.2f)

    var clockNormX by remember { mutableFloatStateOf(0.50f) }
    var clockNormY by remember { mutableFloatStateOf(0.32f) }
    var fontScale by remember { mutableFloatStateOf(46f) }
    var backdropIdx by remember { mutableIntStateOf(0) }
    var accentIdx by remember { mutableIntStateOf(0) }
    var depthCutoutEnabled by remember { mutableStateOf(true) }
    var showDateAndSteps by remember { mutableStateOf(true) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    val backdrops = listOf(
        listOf(Color(0xFF0F2027), Color(0xFF203A43), Color(0xFF2C5364)),
        listOf(Color(0xFF3A1C71), Color(0xFFD76D77), Color(0xFFFFAF7B)),
        listOf(Color(0xFF134E5E), Color(0xFF71B280), Color(0xFF1F4037))
    )
    val accents = listOf(Color.White, HealthBlue, HealthOrange, HealthTeal)
    val selectedAccent = accents[accentIdx]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hardware Params Card from 27 01 / 27 02
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Watch, contentDescription = null, tint = HealthBlue)
                    Spacer(Modifier.width(8.dp))
                    Text("表盘硬件参数 (`27 01` / `27 02`)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                val dimsText = if (metadata.watchFaceWidth > 0) {
                    "${metadata.watchFaceWidth} × ${metadata.watchFaceHeight} px"
                } else {
                    "待连接读取（默认预览 $hwWidth × $hwHeight）"
                }
                Text(
                    text = "屏幕分辨率：$dimsText · 形状代码：${metadata.watchFaceShape} · 相册槽位：${metadata.watchFaceAlbumSlots} · 已安装：${metadata.installedWatchFaceCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Interactive Free-Drag Custom Photo Watchface Canvas
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "高自由度相册表盘画布（拖动时间组件自由定位）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .width(190.dp)
                        .aspectRatio(aspectRatio)
                        .clip(RoundedCornerShape(40.dp))
                        .background(Brush.verticalGradient(backdrops[backdropIdx]))
                        .border(4.dp, Color(0xFF2B2F36), RoundedCornerShape(40.dp))
                        .onSizeChanged { boxSize = it }
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val w = boxSize.width.coerceAtLeast(1).toFloat()
                                val h = boxSize.height.coerceAtLeast(1).toFloat()
                                clockNormX = (clockNormX + dragAmount.x / w).coerceIn(0.18f, 0.82f)
                                clockNormY = (clockNormY + dragAmount.y / h).coerceIn(0.14f, 0.84f)
                            }
                        }
                ) {
                    // Simulated depth subject silhouette
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.14f),
                            radius = size.minDimension * 0.42f,
                            center = Offset(size.width * 0.5f, size.height * 0.72f)
                        )
                    }

                    val targetPxX = (clockNormX * hwWidth).roundToInt()
                    val targetPxY = (clockNormY * hwHeight).roundToInt()

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.offset {
                            val pxX = (clockNormX * boxSize.width - 75f).roundToInt()
                            val pxY = (clockNormY * boxSize.height - 55f).roundToInt()
                            IntOffset(pxX, pxY)
                        }
                    ) {
                        Text(
                            text = "10:08",
                            style = TextStyle(
                                color = selectedAccent,
                                fontSize = fontScale.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.SansSerif,
                                shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 3f), 8f)
                            )
                        )
                        if (showDateAndSteps) {
                            Text(
                                text = "周四 · ${dailySummary?.totalSteps ?: 0} 步",
                                color = selectedAccent.copy(alpha = 0.9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Foreground Depth Overlay Simulation
                    if (depthCutoutEnabled) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(
                                color = Color(0xFF102028).copy(alpha = 0.42f),
                                radius = size.minDimension * 0.28f,
                                center = Offset(size.width * 0.5f, size.height * 0.79f)
                            )
                        }
                    }

                    Text(
                        text = "($targetPxX, $targetPxY) px",
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text("字体大小：${fontScale.roundToInt()} sp", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = fontScale,
                    onValueChange = { fontScale = it },
                    valueRange = 28f..64f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = depthCutoutEnabled,
                        onClick = { depthCutoutEnabled = !depthCutoutEnabled },
                        label = { Text("前景景深遮挡") }
                    )
                    FilterChip(
                        selected = showDateAndSteps,
                        onClick = { showDateAndSteps = !showDateAndSteps },
                        label = { Text("日期步数挂件") }
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("壁纸主题：", style = MaterialTheme.typography.labelMedium)
                    backdrops.indices.forEach { idx ->
                        FilterChip(
                            selected = backdropIdx == idx,
                            onClick = { backdropIdx = idx },
                            label = { Text("#${idx + 1}") }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    accents.forEachIndexed { idx, color ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(color)
                                .border(
                                    width = if (accentIdx == idx) 2.5.dp else 1.dp,
                                    color = if (accentIdx == idx) HealthBlue else Color.Gray,
                                    shape = CircleShape
                                )
                                .clickable { accentIdx = idx }
                        )
                    }
                }
            }
        }
    }
}
