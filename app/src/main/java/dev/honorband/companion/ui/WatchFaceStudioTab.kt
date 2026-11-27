package dev.honorband.companion.ui

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.honorband.companion.ble.protocol.MagicWfInfoParsed
import dev.honorband.companion.ble.protocol.UploadProgress
import dev.honorband.companion.ble.protocol.WatchFaceItemParsed
import dev.honorband.companion.data.DeviceMetadataUiState
import dev.honorband.companion.data.WatchFaceProjectEntity
import dev.honorband.companion.watchface.BackdropPreset
import dev.honorband.companion.watchface.MagicWfProjectSpec
import dev.honorband.companion.watchface.RectSpec
import dev.honorband.companion.watchface.WatchFaceFontStyle
import dev.honorband.companion.watchface.WatchFaceProjectConfigCodec
import dev.honorband.companion.watchface.gradientColors
import dev.honorband.companion.watchface.previewClockX
import dev.honorband.companion.watchface.previewClockY
import java.io.File
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val projectSpecSaver = Saver<MagicWfProjectSpec, String>(
    save = { WatchFaceProjectConfigCodec.encode(it) },
    restore = WatchFaceProjectConfigCodec::decode
)

private val DeviceMetadataUiState.studioWidth: Int get() = watchFaceWidth.takeIf { it > 0 } ?: 286
private val DeviceMetadataUiState.studioHeight: Int get() = watchFaceHeight.takeIf { it > 0 } ?: 482

@Composable
internal fun rememberWatchFaceStudioState(metadata: DeviceMetadataUiState): WatchFaceStudioState {
    val draft = rememberSaveable(stateSaver = projectSpecSaver) {
        mutableStateOf(newProject(metadata.studioWidth, metadata.studioHeight))
    }
    val state = remember(draft) { WatchFaceStudioState(draft) }
    LaunchedEffect(state, metadata.studioWidth, metadata.studioHeight) {
        state.spec = state.spec.fitTo(metadata.studioWidth, metadata.studioHeight)
    }
    return state
}

internal class WatchFaceStudioState(draft: MutableState<MagicWfProjectSpec>) {
    var spec by draft
    var assetRevision by mutableIntStateOf(0)
        private set
    var isImporting by mutableStateOf(false)
        private set
    var importError by mutableStateOf(false)
        private set
    private var lastSlotMillis = 0L

    fun openProject(project: MagicWfProjectSpec) {
        spec = project
        importError = false
    }

    fun prepareUpload(project: MagicWfProjectSpec): MagicWfProjectSpec {
        var time = maxOf(System.currentTimeMillis(), lastSlotMillis + 1)
        var slot = WatchFaceProjectConfigCodec.generateSlotName(time)
        if (slot == project.slotName) {
            time += 1
            slot = WatchFaceProjectConfigCodec.generateSlotName(time)
        }
        lastSlotMillis = time
        return project.copy(slotName = slot)
    }

    fun importAsset(
        start: ((String?) -> Unit) -> Unit,
        update: MagicWfProjectSpec.(String) -> MagicWfProjectSpec
    ) {
        if (isImporting) return
        val projectId = spec.projectId
        isImporting = true
        importError = false
        start { path ->
            isImporting = false
            if (spec.projectId == projectId) {
                if (path == null) {
                    importError = true
                } else {
                    spec = spec.update(path)
                    // Replacing an imported file can keep the same path.
                    assetRevision++
                }
            }
        }
    }
}

private fun newProject(width: Int, height: Int): MagicWfProjectSpec =
    MagicWfProjectSpec(
        projectId = UUID.randomUUID().toString(),
        title = "自定义表盘",
        slotName = WatchFaceProjectConfigCodec.generateSlotName(System.currentTimeMillis()),
        widthPx = width,
        heightPx = height,
        timeRect = RectSpec(0, 54, width, 70).fitInside(width, height)
    )

private fun RectSpec.fitInside(canvasWidth: Int, canvasHeight: Int): RectSpec {
    val fittedWidth = width.coerceIn(1, canvasWidth)
    val fittedHeight = height.coerceIn(1, canvasHeight)
    return RectSpec(
        x.coerceIn(0, canvasWidth - fittedWidth),
        y.coerceIn(0, canvasHeight - fittedHeight),
        fittedWidth,
        fittedHeight
    )
}

private fun MagicWfProjectSpec.fitTo(width: Int, height: Int): MagicWfProjectSpec {
    val rect = if (timeRect.width == widthPx) timeRect.copy(width = width) else timeRect
    return copy(widthPx = width, heightPx = height, timeRect = rect.fitInside(width, height))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WatchFaceStudioTab(
    metadata: DeviceMetadataUiState,
    state: WatchFaceStudioState,
    installedWatchFaces: List<WatchFaceItemParsed>,
    magicWfSlots: MagicWfInfoParsed?,
    watchFaceProjects: List<WatchFaceProjectEntity>,
    uploadProgress: UploadProgress,
    isDeployingWatchFace: Boolean,
    onRefreshWatchFaces: () -> Unit,
    onApplyWatchFace: (String, String) -> Unit,
    onDeleteWatchFace: (String, String) -> Unit,
    onDeleteMagicWfSlot: (String) -> Unit,
    onSaveWatchFaceProject: (MagicWfProjectSpec) -> Unit,
    onDeleteWatchFaceProject: (String) -> Unit,
    onDeployWatchFaceProject: (MagicWfProjectSpec) -> Unit,
    onImportBackground: (String, Uri, Int, Int, (String?) -> Unit) -> Unit,
    onImportForeground: (String, Uri, Int, Int, (String?) -> Unit) -> Unit,
    onImportFont: (String, Uri, (String?) -> Unit) -> Unit
) {
    val hwWidth = metadata.studioWidth
    val hwHeight = metadata.studioHeight
    val spec = state.spec
    val canEditAssets = !state.isImporting && !isDeployingWatchFace
    val editorRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.importAsset(
            start = { complete -> onImportBackground(state.spec.projectId, uri, hwWidth, hwHeight, complete) },
            update = { copy(bgImagePath = it) }
        )
    }
    val foregroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.importAsset(
            start = { complete -> onImportForeground(state.spec.projectId, uri, hwWidth, hwHeight, complete) },
            update = { copy(foregroundImagePath = it, depthEnabled = true, useSyntheticDepthMask = false) }
        )
    }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.importAsset(
            start = { complete -> onImportFont(state.spec.projectId, uri, complete) },
            update = { copy(customFontPath = it) }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        WatchFaceHardwareCard(metadata, installedWatchFaces, magicWfSlots, !isDeployingWatchFace, onRefreshWatchFaces)
        WatchFaceManagementCard(
            installedWatchFaces, magicWfSlots, !isDeployingWatchFace,
            onApplyWatchFace, onDeleteWatchFace, onDeleteMagicWfSlot
        )
        StudioCard {
            Row(
                modifier = Modifier.bringIntoViewRequester(editorRequester),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("表盘编辑", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(
                    onClick = { state.openProject(newProject(hwWidth, hwHeight)) },
                    enabled = !state.isImporting
                ) { Text("新建") }
            }
            LayoutPresets(spec) { state.spec = it }
            WatchPreview(spec, state.assetRevision) { rect -> state.spec = state.spec.copy(timeRect = rect) }
            val rect = spec.timeRect
            Text(
                "时间矩形: (${rect.x}, ${rect.y}, ${rect.width}, ${rect.height}) px",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.labelMedium
            )
            Text(
                "拖动时间框调整位置",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AssetControls(
                spec = spec,
                enabled = canEditAssets,
                onPickBackground = { backgroundPicker.launch(arrayOf("image/*")) },
                onPickForeground = { foregroundPicker.launch(arrayOf("image/png", "image/*")) },
                onPickFont = { fontPicker.launch(arrayOf("*/*")) },
                onChange = { state.spec = it }
            )
            if (state.isImporting) StudioHint("正在导入素材")
            if (state.importError) Text("素材导入失败，请检查文件格式", color = MaterialTheme.colorScheme.error)
            StyleControls(spec) { state.spec = it }
            UploadStatus(uploadProgress, isDeployingWatchFace)
            DeployActions(
                canSave = !state.isImporting,
                canDeploy = canEditAssets,
                onSave = { onSaveWatchFaceProject(state.spec) },
                onDeploy = {
                    val updatedSpec = state.prepareUpload(state.spec)
                    state.spec = updatedSpec
                    onDeployWatchFaceProject(updatedSpec)
                }
            )
        }
        ProjectLibrary(
            projects = watchFaceProjects,
            canLoad = !state.isImporting,
            canDeploy = canEditAssets,
            onLoad = { project ->
                state.openProject(project.fitTo(hwWidth, hwHeight))
                scope.launch { editorRequester.bringIntoView() }
            },
            onDeploy = { project ->
                val updatedSpec = state.prepareUpload(project)
                if (state.spec == project) state.spec = updatedSpec
                onDeployWatchFaceProject(updatedSpec)
            },
            onDelete = { projectId ->
                if (state.spec.projectId == projectId) state.openProject(newProject(hwWidth, hwHeight))
                onDeleteWatchFaceProject(projectId)
            }
        )
    }
}

@Composable
private fun StudioCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchFaceHardwareCard(
    metadata: DeviceMetadataUiState,
    faces: List<WatchFaceItemParsed>,
    slots: MagicWfInfoParsed?,
    enabled: Boolean,
    onRefresh: () -> Unit
) {
    StudioCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Watch, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("表盘硬件参数", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            FilledTonalButton(onClick = onRefresh, enabled = enabled) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("刷新表盘", Modifier.padding(start = 4.dp))
            }
        }
        Text(
            "${metadata.studioWidth} × ${metadata.studioHeight} px",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        val installedCount = if (faces.isEmpty()) metadata.installedWatchFaceCount else faces.size
        val slotCount = slots?.let { "${it.entries.size} / ${it.maxBg}" } ?: "待刷新"
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StudioBadge("形状码 ${metadata.watchFaceShape}")
            StudioBadge("相册槽位 ${metadata.watchFaceAlbumSlots}")
            StudioBadge("已安装 $installedCount")
            StudioBadge("MagicWF $slotCount")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchFaceManagementCard(
    faces: List<WatchFaceItemParsed>,
    slots: MagicWfInfoParsed?,
    enabled: Boolean,
    onApply: (String, String) -> Unit,
    onDeleteFace: (String, String) -> Unit,
    onDeleteSlot: (String) -> Unit
) {
    StudioCard {
        Text("已装表盘", style = MaterialTheme.typography.titleMedium)
        if (faces.isEmpty()) StudioHint("暂无列表，刷新后查看")
        faces.forEachIndexed { index, face ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("#${index + 1} · v${face.version}", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (face.isCurrent) StudioBadge("当前", emphasized = true)
                            if (face.isPhotoHost) StudioBadge("相册宿主")
                            if (face.isPreset) StudioBadge("预装")
                        }
                    }
                    if (!face.isCurrent) {
                        TextButton(onClick = { onApply(face.id, face.version) }, enabled = enabled) { Text("切换") }
                        if (face.isDeletable) {
                            TextButton(onClick = { onDeleteFace(face.id, face.version) }, enabled = enabled) { Text("删除") }
                        }
                    }
                }
            }
        }
        Text("MagicWF 槽位", style = MaterialTheme.typography.titleMedium)
        val entries = slots?.entries.orEmpty()
        if (entries.isEmpty()) StudioHint(if (slots == null) "刷新后查看槽位" else "暂无 MagicWF 槽位")
        entries.forEach { entry ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StudioBadge("#${entry.index}")
                val summary = if (entry.name.isBlank()) "槽位 ${entry.index}" else {
                    "槽位 ${entry.index}（…${entry.name.takeLast(6)}）"
                }
                Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                IconButton(
                    onClick = { onDeleteSlot(entry.name) },
                    enabled = enabled && entries.size > 1 && entry.name.isNotBlank()
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除槽位 ${entry.index}")
                }
            }
        }
    }
}

@Composable
private fun StudioBadge(label: String, emphasized: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (emphasized) colors.primaryContainer else colors.secondaryContainer,
        contentColor = if (emphasized) colors.onPrimaryContainer else colors.onSecondaryContainer
    ) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun StudioHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayoutPresets(spec: MagicWfProjectSpec, onChange: (MagicWfProjectSpec) -> Unit) {
    val (hwWidth, hwHeight) = spec.widthPx to spec.heightPx
    val classic = RectSpec(0, 54, hwWidth, 70).fitInside(hwWidth, hwHeight)
    val free = RectSpec(16, 92, (hwWidth - 32).coerceAtLeast(160), 70).fitInside(hwWidth, hwHeight)
    val depth = RectSpec(0, 358, hwWidth, 70).fitInside(hwWidth, hwHeight)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = spec.timeRect == classic && !spec.depthEnabled && !spec.useSyntheticDepthMask,
            onClick = { onChange(spec.copy(timeRect = classic, depthEnabled = false, useSyntheticDepthMask = false)) },
            label = { Text("经典顶部") }
        )
        FilterChip(
            selected = spec.timeRect == free && !spec.depthEnabled,
            onClick = { onChange(spec.copy(timeRect = free, depthEnabled = false)) },
            label = { Text("自由坐标(D2)") }
        )
        FilterChip(
            selected = spec.timeRect == depth && spec.depthEnabled && spec.useSyntheticDepthMask && spec.showShadow,
            onClick = {
                onChange(spec.copy(timeRect = depth, depthEnabled = true, useSyntheticDepthMask = true, showShadow = true))
            },
            label = { Text("景深实测(D4)") }
        )
    }
}

@Composable
private fun ColumnScope.WatchPreview(
    spec: MagicWfProjectSpec,
    assetRevision: Int,
    onMove: (RectSpec) -> Unit
) {
    val background = remember(spec.bgImagePath, assetRevision) { readBitmap(spec.bgImagePath) }
    val foreground = remember(spec.foregroundImagePath, assetRevision) { readBitmap(spec.foregroundImagePath) }
    val typeface = remember(spec.customFontPath, spec.fontStyle, assetRevision) { previewTypeface(spec) }
    val rect = spec.timeRect
    val clock = remember(typeface, rect.height, spec.fontScaleSp, spec.fontColorArgb, spec.showShadow) {
        PreviewClock(spec, typeface)
    }
    val clockX = previewClockX(spec, clock.digitWidth * 4 + clock.colonWidth).roundToInt().toFloat()
    val clockY = previewClockY(spec, clock.height).roundToInt().toFloat()
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .widthIn(max = 216.dp)
            .fillMaxWidth()
            .aspectRatio(spec.widthPx.toFloat() / spec.heightPx)
            .clip(shape)
            .background(Color.Black)
            .border(2.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .dragTimeRect(spec, onMove)
    ) {
        PreviewBackground(spec, background)
        val archCenter = clockX + clock.digitWidth * 2.5f + clock.colonWidth
        val archCrest = clockY + clock.height * 0.64f
        if (!spec.depthEnabled) PreviewForeground(spec, foreground, archCenter, archCrest)
        Canvas(Modifier.matchParentSize()) {
            scale(size.width / spec.widthPx, size.height / spec.heightPx, pivot = Offset.Zero) {
                drawIntoCanvas { canvas ->
                    var x = clockX
                    for (char in "10:08") {
                        val glyphWidth = if (char == ':') clock.colonWidth else clock.digitWidth
                        val text = char.toString()
                        val left = x + (glyphWidth - clock.paint.measureText(text)) / 2f
                        canvas.nativeCanvas.drawText(text, left, clockY + clock.baseline, clock.paint)
                        x += glyphWidth
                    }
                }
            }
        }
        if (spec.depthEnabled) PreviewForeground(spec, foreground, archCenter, archCrest)
        Canvas(Modifier.matchParentSize()) {
            val scaleX = size.width / spec.widthPx
            val scaleY = size.height / spec.heightPx
            val topLeft = Offset(rect.x * scaleX, rect.y * scaleY)
            val rectSize = Size(rect.width * scaleX, rect.height * scaleY)
            drawRect(Color.Black.copy(alpha = 0.35f), topLeft, rectSize, style = Stroke(2.dp.toPx()))
            drawRect(Color.White.copy(alpha = 0.65f), topLeft, rectSize, style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
private fun Modifier.dragTimeRect(spec: MagicWfProjectSpec, onMove: (RectSpec) -> Unit): Modifier {
    val rect by rememberUpdatedState(spec.timeRect)
    val moveRect by rememberUpdatedState(onMove)
    val width = spec.widthPx
    val height = spec.heightPx
    return pointerInput(spec.projectId, width, height, spec.timeRect.width, spec.timeRect.height) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val scaleX = width.toFloat() / size.width.coerceAtLeast(1)
            val scaleY = height.toFloat() / size.height.coerceAtLeast(1)
            val start = rect
            val touchX = down.position.x * scaleX
            val touchY = down.position.y * scaleY
            if (touchX < start.x || touchX > start.x + start.width ||
                touchY < start.y || touchY > start.y + start.height
            ) return@awaitEachGesture

            var x = start.x.toFloat()
            var y = start.y.toFloat()
            fun move(delta: Offset) {
                x = (x + delta.x * scaleX).coerceIn(0f, (width - start.width).toFloat())
                y = (y + delta.y * scaleY).coerceIn(0f, (height - start.height).toFloat())
                moveRect(start.copy(x = x.roundToInt(), y = y.roundToInt()))
            }
            val dragStart = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                change.consume()
                move(overSlop)
            } ?: return@awaitEachGesture
            drag(dragStart.id) { change ->
                move(change.positionChange())
                change.consume()
            }
        }
    }
}

@Composable
private fun BoxScope.PreviewBackground(spec: MagicWfProjectSpec, bitmap: ImageBitmap?) {
    Box(
        Modifier.matchParentSize().graphicsLayer {
            val radius = spec.blurRadius.coerceIn(0, 18) * size.width / spec.widthPx
            renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Clamp) else null
        }
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else {
            val (top, bottom) = spec.backdropPreset.gradientColors()
            Canvas(Modifier.matchParentSize()) {
                drawRect(
                    Brush.linearGradient(
                        listOf(Color(top), Color(bottom)),
                        end = Offset(size.width * 0.64f, size.height)
                    )
                )
                for (ring in 1..4) {
                    drawCircle(
                        Color(0x22FFFFFF),
                        radius = size.width * (0.2f + ring * 0.15f),
                        center = Offset(size.width * 0.82f, size.height * 0.64f),
                        style = Stroke(size.width / spec.widthPx)
                    )
                }
            }
        }
    }
}

@Composable
private fun BoxScope.PreviewForeground(
    spec: MagicWfProjectSpec,
    foreground: ImageBitmap?,
    centerPx: Float,
    crestPx: Float
) {
    if (foreground != null) {
        Image(foreground, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    } else if (spec.useSyntheticDepthMask || spec.depthEnabled) {
        Canvas(Modifier.matchParentSize()) {
            val center = centerPx.coerceIn(0f, (spec.widthPx - 1).toFloat()) * size.width / spec.widthPx
            val crest = crestPx.coerceIn(0f, (spec.heightPx - 1).toFloat()) * size.height / spec.heightPx
            val halfWidth = (spec.widthPx * 0.42f).coerceAtLeast(1f) * size.width / spec.widthPx
            val edge = Path().apply {
                moveTo(center - halfWidth, size.height)
                quadraticTo(center - halfWidth * 0.45f, crest, center, crest)
                quadraticTo(center + halfWidth * 0.45f, crest, center + halfWidth, size.height)
            }
            drawPath(
                Path().apply {
                    addPath(edge)
                    close()
                },
                Brush.verticalGradient(listOf(Color(0xEB1E776E), Color(0xF0182634)), crest, size.height)
            )
            drawPath(edge, Color(0xF583E6C6), style = Stroke(2f * size.width / spec.widthPx))
        }
    }
}

private fun readBitmap(path: String?, sampleSize: Int = 1): ImageBitmap? = runCatching {
    val file = path?.let(::File)?.takeIf { it.isFile } ?: return@runCatching null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}.getOrNull()

private fun previewTypeface(spec: MagicWfProjectSpec): Typeface {
    val custom = runCatching {
        spec.customFontPath?.let(::File)?.takeIf { it.isFile }?.let { Typeface.createFromFile(it) }
    }.getOrNull()
    return custom ?: when (spec.fontStyle) {
        WatchFaceFontStyle.ROUND_SANS -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        WatchFaceFontStyle.SERIF_EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        WatchFaceFontStyle.MONO_TECH -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        WatchFaceFontStyle.CONDENSED_BOLD -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
}

private class PreviewClock(spec: MagicWfProjectSpec, font: Typeface) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = font
        textSize = spec.fontScaleSp.coerceIn(22f, (spec.timeRect.height * 0.92f).coerceAtLeast(28f))
        color = spec.fontColorArgb
        if (spec.showShadow) setShadowLayer(3f, 0f, 2f, 0xB3000000.toInt())
    }
    val digitWidth: Int
    val colonWidth: Int
    val height: Int
    val baseline: Float

    init {
        val padding = if (spec.showShadow) 6 else 1
        val bounds = Rect()
        var top = 0
        var bottom = 0
        var widestDigit = 0f
        var colon = 0f
        for (char in "0123456789:") {
            val text = char.toString()
            val advance = paint.measureText(text)
            paint.getTextBounds(text, 0, 1, bounds)
            val width = maxOf(advance, advance - bounds.left * 2f, bounds.right * 2f - advance)
            if (char == ':') colon = width else widestDigit = maxOf(widestDigit, width)
            top = minOf(top, bounds.top)
            bottom = maxOf(bottom, bounds.bottom)
        }
        digitWidth = ceil(widestDigit).toInt() + padding * 2
        colonWidth = ceil(colon).toInt() + padding * 2
        height = (bottom - top).coerceAtLeast(1) + padding * 2
        baseline = (padding - top).toFloat()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssetControls(
    spec: MagicWfProjectSpec,
    enabled: Boolean,
    onPickBackground: () -> Unit,
    onPickForeground: () -> Unit,
    onPickFont: () -> Unit,
    onChange: (MagicWfProjectSpec) -> Unit
) {
    Text("素材导入", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickBackground, enabled = enabled) {
            Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("导入背景图", Modifier.padding(start = 6.dp))
        }
        OutlinedButton(onClick = onPickForeground, enabled = enabled) { Text("导入前景镂空 PNG") }
        OutlinedButton(onClick = onPickFont, enabled = enabled) { Text("导入 TTF 字体") }
    }
    if (spec.bgImagePath != null || spec.foregroundImagePath != null || spec.customFontPath != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (spec.bgImagePath != null) {
                FilterChip(
                    selected = false, enabled = enabled,
                    onClick = { onChange(spec.copy(bgImagePath = null)) },
                    label = { Text("清除背景图") }
                )
            }
            if (spec.foregroundImagePath != null) {
                FilterChip(
                    selected = false, enabled = enabled,
                    onClick = { onChange(spec.copy(foregroundImagePath = null)) },
                    label = { Text("清除前景图") }
                )
            }
            if (spec.customFontPath != null) {
                FilterChip(
                    selected = false, enabled = enabled,
                    onClick = { onChange(spec.copy(customFontPath = null)) },
                    label = { Text("清除自定义字体") }
                )
            }
        }
    }
}

private val fontStyles = listOf(
    WatchFaceFontStyle.ROUND_SANS to "圆体",
    WatchFaceFontStyle.SERIF_EDITORIAL to "衬线",
    WatchFaceFontStyle.MONO_TECH to "等宽",
    WatchFaceFontStyle.CONDENSED_BOLD to "紧凑"
)

private val backdrops = listOf(
    BackdropPreset.OCEAN_NIGHT to "深海夜色",
    BackdropPreset.SUNSET_GLOW to "落日流光",
    BackdropPreset.FOREST_MIST to "森野薄雾",
    BackdropPreset.CARBON_MINIMAL to "极简碳黑"
)

private val fontColors = listOf(
    0xFFFFFFFF.toInt() to "纯白",
    0xFF71CAFF.toInt() to "晴空蓝",
    0xFFFF9163.toInt() to "活力橙",
    0xFF65E0C0.toInt() to "松石绿",
    0xFFFFD166.toInt() to "琥珀金"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleControls(spec: MagicWfProjectSpec, onChange: (MagicWfProjectSpec) -> Unit) {
    Text("排版与样式", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = spec.title,
        onValueChange = { onChange(spec.copy(title = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("表盘名称") },
        singleLine = true
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("字体", style = MaterialTheme.typography.labelLarge)
        if (spec.customFontPath != null) StudioBadge("自定义 TTF", emphasized = true)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        fontStyles.forEach { (style, label) ->
            FilterChip(
                selected = spec.customFontPath == null && spec.fontStyle == style,
                onClick = { onChange(spec.copy(fontStyle = style, customFontPath = null)) },
                label = { Text(label) }
            )
        }
    }
    Text("背景主题", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        backdrops.forEach { (preset, label) ->
            val (top, bottom) = preset.gradientColors()
            FilterChip(
                selected = spec.bgImagePath == null && spec.backdropPreset == preset,
                onClick = { onChange(spec.copy(backdropPreset = preset, bgImagePath = null)) },
                label = { Text(label) },
                leadingIcon = { Swatch(Brush.linearGradient(listOf(Color(top), Color(bottom)))) }
            )
        }
    }
    Text("字体颜色", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        fontColors.forEach { (color, label) ->
            FilterChip(
                selected = spec.fontColorArgb == color,
                onClick = { onChange(spec.copy(fontColorArgb = color)) },
                label = { Text(label) },
                leadingIcon = { Swatch(SolidColor(Color(color))) }
            )
        }
    }
    Text("时间对齐", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("居左", "居中", "居右").forEachIndexed { align, label ->
            FilterChip(
                selected = spec.timeAlign == align,
                onClick = { onChange(spec.copy(timeAlign = align)) },
                label = { Text(label) }
            )
        }
    }
    StudioSlider("字体大小  ${spec.fontScaleSp.roundToInt()} sp", spec.fontScaleSp, 28f..64f) {
        onChange(spec.copy(fontScaleSp = it))
    }
    val widthRange = minOf(140, spec.widthPx).toFloat()..spec.widthPx.toFloat()
    StudioSlider("时间框宽度  ${spec.timeRect.width} px", spec.timeRect.width.toFloat(), widthRange) {
        val rect = spec.timeRect.copy(width = it.roundToInt()).fitInside(spec.widthPx, spec.heightPx)
        onChange(spec.copy(timeRect = rect))
    }
    StudioSlider("背景模糊  ${spec.blurRadius}", spec.blurRadius.toFloat(), 0f..18f) {
        onChange(spec.copy(blurRadius = it.roundToInt()))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = spec.depthEnabled,
            onClick = { onChange(spec.copy(depthEnabled = !spec.depthEnabled)) },
            label = { Text("前景景深遮挡") }
        )
        FilterChip(
            selected = spec.useSyntheticDepthMask,
            onClick = { onChange(spec.copy(useSyntheticDepthMask = !spec.useSyntheticDepthMask)) },
            label = { Text("内置几何景深测试图") }
        )
        FilterChip(
            selected = spec.showShadow,
            onClick = { onChange(spec.copy(showShadow = !spec.showShadow)) },
            label = { Text("文字投影") }
        )
    }
}

@Composable
private fun Swatch(brush: Brush) {
    Box(
        Modifier.size(16.dp)
            .background(brush, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
    )
}

@Composable
private fun StudioSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        if (range.start < range.endInclusive) {
            Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
        }
    }
}

@Composable
private fun UploadStatus(progress: UploadProgress, deploying: Boolean) {
    val preparing = deploying && (
        progress is UploadProgress.Idle || progress is UploadProgress.Completed || progress is UploadProgress.Failed
    )
    val label = if (preparing) "正在编译或确认推送" else when (progress) {
        UploadProgress.Idle -> "等待推送"
        UploadProgress.WaitingRequest -> "等待手环请求"
        UploadProgress.Declaring -> "正在声明上传文件"
        is UploadProgress.Uploading -> "上传中  ${progress.sentBytes} / ${progress.totalBytes} 字节 · ${progress.windowCount} 个窗口"
        is UploadProgress.Completed -> "上传完成"
        is UploadProgress.Failed -> "上传失败，请检查手环连接"
    }
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (!preparing && progress is UploadProgress.Failed) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant
    )
    val bar = Modifier.fillMaxWidth()
    when {
        preparing || progress is UploadProgress.WaitingRequest || progress is UploadProgress.Declaring ->
            LinearProgressIndicator(modifier = bar)
        progress is UploadProgress.Uploading -> {
            val fraction = (progress.sentBytes.toDouble() / progress.totalBytes.coerceAtLeast(1))
                .coerceIn(0.0, 1.0).toFloat()
            LinearProgressIndicator(progress = { fraction }, modifier = bar)
        }
        progress is UploadProgress.Completed -> LinearProgressIndicator(progress = { 1f }, modifier = bar)
        else -> LinearProgressIndicator(progress = { 0f }, modifier = bar)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeployActions(
    canSave: Boolean,
    canDeploy: Boolean,
    onSave: () -> Unit,
    onDeploy: () -> Unit
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onSave, enabled = canSave) { Text("保存方案") }
        Button(onClick = onDeploy, enabled = canDeploy) { Text("编译并推送到手环") }
    }
}

@Composable
private fun ProjectLibrary(
    projects: List<WatchFaceProjectEntity>,
    canLoad: Boolean,
    canDeploy: Boolean,
    onLoad: (MagicWfProjectSpec) -> Unit,
    onDeploy: (MagicWfProjectSpec) -> Unit,
    onDelete: (String) -> Unit
) {
    StudioCard {
        Text("本地方案库", style = MaterialTheme.typography.titleMedium)
        if (projects.isEmpty()) StudioHint("保存后可在这里载入或推送方案")
        projects.forEach { project ->
            key(project.projectId) {
                ProjectRow(project, canLoad, canDeploy, onLoad, onDeploy, onDelete)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectRow(
    project: WatchFaceProjectEntity,
    canLoad: Boolean,
    canDeploy: Boolean,
    onLoad: (MagicWfProjectSpec) -> Unit,
    onDeploy: (MagicWfProjectSpec) -> Unit,
    onDelete: (String) -> Unit
) {
    val savedSpec = remember(project.configJson, project.projectId) {
        WatchFaceProjectConfigCodec.decode(project.configJson)?.takeIf {
            it.projectId == project.projectId && it.widthPx > 0 && it.heightPx > 0
        }
    }
    val thumbnail = remember(project) { readBitmap(project.previewPath, sampleSize = 2) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val shape = RoundedCornerShape(10.dp)
                Box(
                    modifier = Modifier.size(46.dp, 74.dp).clip(shape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbnail != null) {
                        Image(thumbnail, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else {
                        Icon(Icons.Rounded.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        project.title.ifBlank { "未命名表盘" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    StudioHint("${project.widthPx} × ${project.heightPx} px")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (project.depthEnabled) StudioBadge("景深")
                        if (project.lastUploadedAtEpochSec != null) StudioBadge("已推送", emphasized = true)
                        if (savedSpec == null) StudioBadge("配置无法读取")
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { savedSpec?.let(onLoad) }, enabled = canLoad && savedSpec != null) { Text("载入") }
                TextButton(onClick = { savedSpec?.let(onDeploy) }, enabled = canDeploy && savedSpec != null) { Text("推送") }
                TextButton(onClick = { onDelete(project.projectId) }, enabled = canDeploy) { Text("删除") }
            }
        }
    }
}
