package com.thrall.band.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.MagicWfInfoParsed
import com.thrall.band.ble.protocol.UploadProgress
import com.thrall.band.ble.protocol.WatchFaceItemParsed
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.WatchFaceProjectEntity
import com.thrall.band.watchface.MagicWfProjectSpec
import com.thrall.band.watchface.RectSpec
import com.thrall.band.watchface.WatchFaceClockRenderer
import com.thrall.band.watchface.WatchFaceFontStyle
import com.thrall.band.watchface.WatchFaceMetric
import com.thrall.band.watchface.WatchFaceWidgetRenderer
import com.thrall.band.watchface.widgetSizePercentRange
import com.thrall.band.watchface.clockWeightRange
import com.thrall.band.watchface.WatchFaceProjectConfigCodec
import com.thrall.band.watchface.clampControlOrigin
import com.thrall.band.watchface.defaultWatchFaceGradient
import com.thrall.band.watchface.parseWatchFaceColor
import com.thrall.band.watchface.watchFaceColorHex
import java.io.File
import java.util.UUID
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
    return copy(
        widthPx = width,
        heightPx = height,
        timeRect = rect.fitInside(width, height),
        widgets = widgets.mapValues { (_, widget) -> widget.copy(rect = widget.rect.fitInside(width, height)) }
    )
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
    onImportFont: (String, Uri, (String?) -> Unit) -> Unit,
    onImportWidgetFont: (String, WatchFaceMetric, Uri, (String?) -> Unit) -> Unit = { _, _, _, complete -> complete(null) }
) {
    val hwWidth = metadata.studioWidth
    val hwHeight = metadata.studioHeight
    val spec = state.spec
    val canEditAssets = !state.isImporting && !isDeployingWatchFace
    var selectedMetric by rememberSaveable(spec.projectId) { mutableStateOf<WatchFaceMetric?>(null) }
    val refresh by rememberUpdatedState(onRefreshWatchFaces)
    LaunchedEffect(Unit) { refresh() }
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
    var pendingWidgetFontMetric by remember { mutableStateOf<WatchFaceMetric?>(null) }
    val widgetFontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetMetric = pendingWidgetFontMetric
        pendingWidgetFontMetric = null
        if (uri != null && targetMetric != null) state.importAsset(
            start = { complete -> onImportWidgetFont(state.spec.projectId, targetMetric, uri, complete) },
            update = { withWidget(targetMetric, widget(targetMetric).copy(customFontPath = it)) }
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val previewHeight = minOf(maxHeight * 0.46f, 262.dp)
        val previewWidth = minOf(previewHeight * (spec.widthPx.toFloat() / spec.heightPx), maxWidth - 32.dp)
            .coerceAtLeast(1.dp)
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WatchPreview(
                    spec, state.assetRevision, selectedMetric, Modifier.width(previewWidth),
                    onSelect = { selectedMetric = it }
                ) { metric, rect ->
                    val current = state.spec
                    state.spec = if (metric == null) current.copy(timeRect = rect)
                    else current.withWidget(metric, current.widget(metric).copy(rect = rect))
                }
                Text(
                    "点选或拖动预览中的组件",
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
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
                    WidgetControls(spec, selectedMetric, onSelect = { selectedMetric = it }) { metric, enabled ->
                        val current = state.spec
                        state.spec = current.withWidget(metric, current.widget(metric).copy(enabled = enabled))
                        if (enabled || selectedMetric == metric) selectedMetric = if (enabled) metric else null
                    }
                    WidgetStyleControls(
                        spec = spec,
                        assetRevision = state.assetRevision,
                        selectedMetric = selectedMetric,
                        canEditAssets = canEditAssets,
                        onSelectMetric = { selectedMetric = it },
                        onPickWidgetFont = { metric ->
                            pendingWidgetFontMetric = metric
                            widgetFontPicker.launch(arrayOf("*/*"))
                        },
                        onChange = { state.spec = it }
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
                WatchFaceManagementCard(
                    installedWatchFaces, magicWfSlots, !isDeployingWatchFace, onRefreshWatchFaces,
                    onApplyWatchFace, onDeleteWatchFace, onDeleteMagicWfSlot
                )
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
private fun WatchFaceManagementCard(
    faces: List<WatchFaceItemParsed>,
    slots: MagicWfInfoParsed?,
    enabled: Boolean,
    onRefresh: () -> Unit,
    onApply: (String, String) -> Unit,
    onDeleteFace: (String, String) -> Unit,
    onDeleteSlot: (String) -> Unit
) {
    StudioCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已装表盘", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onRefresh, enabled = enabled) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新表盘")
            }
        }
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
private fun WidgetControls(
    spec: MagicWfProjectSpec,
    selectedMetric: WatchFaceMetric?,
    onSelect: (WatchFaceMetric?) -> Unit,
    onToggle: (WatchFaceMetric, Boolean) -> Unit
) {
    Text("数据组件", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selectedMetric == null, onClick = { onSelect(null) }, label = { Text("时间") })
        for (metric in WatchFaceMetric.entries) {
            val enabled = spec.widget(metric).enabled
            FilterChip(
                selected = enabled,
                onClick = { onToggle(metric, !enabled) },
                label = { Text(metric.label) },
                modifier = Modifier.semantics {
                    if (enabled) customActions = listOf(CustomAccessibilityAction("定位${metric.label}") {
                        onSelect(metric)
                        true
                    })
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetStyleControls(
    spec: MagicWfProjectSpec,
    assetRevision: Int,
    selectedMetric: WatchFaceMetric?,
    canEditAssets: Boolean,
    onSelectMetric: (WatchFaceMetric) -> Unit,
    onPickWidgetFont: (WatchFaceMetric) -> Unit,
    onChange: (MagicWfProjectSpec) -> Unit
) {
    val enabledMetrics = WatchFaceMetric.entries.filter { spec.widget(it).enabled }
    if (enabledMetrics.isEmpty()) return
    val activeMetric = selectedMetric?.takeIf { spec.widget(it).enabled } ?: enabledMetrics.first()
    val activeWidget = spec.widget(activeMetric)
    val assets = LocalContext.current.assets
    val widgetRenderer = remember(
        assets, spec.widthPx, spec.heightPx, spec.widgets, spec.fontColorArgb, spec.showShadow, assetRevision
    ) {
        WatchFaceWidgetRenderer(spec, assets)
    }
    val boundedRect = widgetRenderer.componentBounds(activeMetric, activeWidget.rect)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("组件样式", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        if (enabledMetrics.size > 1) {
            TextButton(onClick = {
                var updated = spec
                for (metric in enabledMetrics) {
                    updated = updated.withWidget(
                        metric,
                        updated.widget(metric).copy(
                            fontStyle = activeWidget.fontStyle,
                            customFontPath = activeWidget.customFontPath,
                            colorArgb = activeWidget.colorArgb
                        )
                    )
                }
                onChange(updated)
            }) { Text("同步字体和颜色") }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (metric in enabledMetrics) {
            FilterChip(
                selected = metric == activeMetric,
                onClick = { onSelectMetric(metric) },
                label = { Text(metric.label) }
            )
        }
    }
    CoordinateInputs(
        title = "${activeMetric.label}位置坐标 (px)",
        targetKey = "${spec.projectId}:${activeMetric.name}",
        rect = boundedRect,
        canvasWidth = spec.widthPx,
        canvasHeight = spec.heightPx
    ) { nx, ny ->
        onChange(spec.withWidget(activeMetric, activeWidget.copy(rect = boundedRect.copy(x = nx, y = ny))))
    }
    StudioSlider(
        "${activeMetric.label}大小  ${activeWidget.sizePercent}%",
        activeWidget.sizePercent.toFloat(),
        widgetSizePercentRange.first.toFloat()..widgetSizePercentRange.last.toFloat()
    ) { size ->
        val percent = size.roundToInt()
        if (percent != activeWidget.sizePercent) {
            onChange(spec.withWidget(activeMetric, activeWidget.copy(sizePercent = percent)))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${activeMetric.label}字体", style = MaterialTheme.typography.labelLarge)
        if (activeWidget.customFontPath != null) StudioBadge("自定义 TTF", emphasized = true)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WatchFaceFontStyle.entries.forEach { style ->
            FilterChip(
                selected = activeWidget.customFontPath == null && activeWidget.fontStyle == style,
                onClick = {
                    onChange(spec.withWidget(activeMetric, activeWidget.copy(fontStyle = style, customFontPath = null)))
                },
                label = { Text(style.label) }
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onPickWidgetFont(activeMetric) }, enabled = canEditAssets) {
            Text("导入组件字体（TTF）")
        }
        if (activeWidget.customFontPath != null) {
            FilterChip(
                selected = false,
                enabled = canEditAssets,
                onClick = {
                    onChange(spec.withWidget(activeMetric, activeWidget.copy(customFontPath = null)))
                },
                label = { Text("清除组件自定义字体") }
            )
        }
    }
    WidgetColorControls(
        projectId = spec.projectId,
        metric = activeMetric,
        clockColorArgb = spec.fontColorArgb,
        widgetColorArgb = activeWidget.colorArgb,
        onColorChange = { nextColor ->
            onChange(spec.withWidget(activeMetric, activeWidget.copy(colorArgb = nextColor)))
        }
    )
}

@Composable
private fun CoordinateInputs(
    title: String,
    targetKey: String,
    rect: RectSpec,
    canvasWidth: Int,
    canvasHeight: Int,
    onMove: (Int, Int) -> Unit
) {
    val maxX = (canvasWidth - rect.width).coerceAtLeast(0)
    val maxY = (canvasHeight - rect.height).coerceAtLeast(0)
    val clampedX = rect.x.coerceIn(0, maxX)
    val clampedY = rect.y.coerceIn(0, maxY)
    var xText by rememberSaveable(targetKey) { mutableStateOf(clampedX.toString()) }
    var yText by rememberSaveable(targetKey) { mutableStateOf(clampedY.toString()) }
    LaunchedEffect(targetKey, clampedX, maxX) {
        if (xText.toIntOrNull()?.coerceIn(0, maxX) != clampedX) {
            xText = clampedX.toString()
        }
    }
    LaunchedEffect(targetKey, clampedY, maxY) {
        if (yText.toIntOrNull()?.coerceIn(0, maxY) != clampedY) {
            yText = clampedY.toString()
        }
    }
    Text(title, style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = xText,
            onValueChange = { raw ->
                val filtered = raw.filter(Char::isDigit).take(4)
                xText = filtered
                filtered.toIntOrNull()?.let { parsedX ->
                    val (nx, ny) = clampControlOrigin(
                        x = parsedX,
                        y = clampedY,
                        controlWidth = rect.width,
                        controlHeight = rect.height,
                        canvasWidth = canvasWidth,
                        canvasHeight = canvasHeight
                    )
                    onMove(nx, ny)
                }
            },
            modifier = Modifier.weight(1f),
            label = { Text("X (0..$maxX)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        OutlinedTextField(
            value = yText,
            onValueChange = { raw ->
                val filtered = raw.filter(Char::isDigit).take(4)
                yText = filtered
                filtered.toIntOrNull()?.let { parsedY ->
                    val (nx, ny) = clampControlOrigin(
                        x = clampedX,
                        y = parsedY,
                        controlWidth = rect.width,
                        controlHeight = rect.height,
                        canvasWidth = canvasWidth,
                        canvasHeight = canvasHeight
                    )
                    onMove(nx, ny)
                }
            },
            modifier = Modifier.weight(1f),
            label = { Text("Y (0..$maxY)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetColorControls(
    projectId: String,
    metric: WatchFaceMetric,
    clockColorArgb: Int,
    widgetColorArgb: Int?,
    onColorChange: (Int?) -> Unit
) {
    val effectiveColor = widgetColorArgb ?: clockColorArgb
    val currentHex = watchFaceColorHex(effectiveColor)
    var input by rememberSaveable(projectId, metric, currentHex, widgetColorArgb) {
        mutableStateOf(if (widgetColorArgb == null || widgetColorArgb in fontColors) "" else currentHex)
    }
    var invalid by rememberSaveable(projectId, metric, currentHex, widgetColorArgb) { mutableStateOf(false) }
    Text("${metric.label}颜色", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = widgetColorArgb == null,
            onClick = {
                input = ""
                invalid = false
                onColorChange(null)
            },
            label = { Text("与时钟相同") }
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (color in fontColors) {
            val selected = widgetColorArgb == color
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape)
                    .selectable(selected, role = Role.RadioButton, onClick = {
                        input = ""
                        invalid = false
                        onColorChange(color)
                    })
                    .semantics { contentDescription = watchFaceColorHex(color) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(34.dp)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape
                        )
                        .padding(4.dp)
                        .background(Color(color), CircleShape)
                )
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it.take(16); invalid = false },
            modifier = Modifier.weight(1f),
            label = { Text("组件自定义 HEX") },
            placeholder = { Text("#RRGGBB") },
            singleLine = true,
            isError = invalid
        )
        OutlinedButton(
            onClick = {
                val color = parseWatchFaceColor(input)
                invalid = color == null
                if (color != null) {
                    input = watchFaceColorHex(color)
                    onColorChange(color)
                }
            },
            enabled = input.isNotBlank()
        ) { Text("应用") }
    }
    if (invalid) Text("请输入六位十六进制颜色，例如 #65E0C0", color = MaterialTheme.colorScheme.error)
}

private data class PreviewTarget(val metric: WatchFaceMetric?, val rect: RectSpec, val visible: RectSpec = rect)

@Composable
private fun WatchPreview(
    spec: MagicWfProjectSpec,
    assetRevision: Int,
    selected: WatchFaceMetric?,
    modifier: Modifier,
    onSelect: (WatchFaceMetric?) -> Unit,
    onMove: (WatchFaceMetric?, RectSpec) -> Unit
) {
    val background = remember(spec.bgImagePath, assetRevision) { readBitmap(spec.bgImagePath) }
    val foreground = remember(spec.foregroundImagePath, assetRevision) { readBitmap(spec.foregroundImagePath) }
    val assets = LocalContext.current.assets
    val clock = remember(
        assets, spec.customFontPath, spec.fontStyle, spec.timeRect.height, spec.fontScaleSp,
        spec.fontColorArgb, spec.showShadow, spec.fontWeightOffset, assetRevision
    ) {
        WatchFaceClockRenderer(spec, assets)
    }
    val enabledMetrics = spec.widgets.filterValues { it.enabled }.keys
    val widgets = remember(
        assets, spec.widthPx, spec.heightPx, spec.widgets, spec.fontColorArgb, spec.showShadow, assetRevision
    ) {
        WatchFaceWidgetRenderer(spec, assets)
    }
    val targets = buildList {
        add(PreviewTarget(null, spec.timeRect))
        for (metric in WatchFaceMetric.entries) {
            if (metric in enabledMetrics) {
                val rect = widgets.componentBounds(metric, spec.widget(metric).rect)
                add(PreviewTarget(metric, rect, widgets.previewBounds(metric, rect)))
            }
        }
    }
    val selectedRect = targets.firstOrNull { it.metric == selected }?.visible ?: spec.timeRect
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .semantics { contentDescription = "表盘预览" }
            .aspectRatio(spec.widthPx.toFloat() / spec.heightPx)
            .clip(shape)
            .background(Color.Black)
            .border(2.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .dragPreviewRect(spec, targets, onSelect, onMove)
    ) {
        PreviewBackground(spec, background)
        if (!spec.depthEnabled) PreviewForeground(foreground)
        Canvas(Modifier.matchParentSize()) {
            scale(size.width / spec.widthPx, size.height / spec.heightPx, pivot = Offset.Zero) {
                drawIntoCanvas { canvas ->
                    clock.drawPreview(canvas.nativeCanvas, spec)
                    widgets.drawPreview(canvas.nativeCanvas, spec)
                }
            }
        }
        if (spec.depthEnabled) PreviewForeground(foreground)
        Canvas(Modifier.matchParentSize()) {
            val scaleX = size.width / spec.widthPx
            val scaleY = size.height / spec.heightPx
            val topLeft = Offset(selectedRect.x * scaleX, selectedRect.y * scaleY)
            val rectSize = Size(selectedRect.width * scaleX, selectedRect.height * scaleY)
            drawRect(Color.Black.copy(alpha = 0.35f), topLeft, rectSize, style = Stroke(2.dp.toPx()))
            drawRect(Color.White.copy(alpha = 0.65f), topLeft, rectSize, style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
private fun Modifier.dragPreviewRect(
    spec: MagicWfProjectSpec,
    targets: List<PreviewTarget>,
    onSelect: (WatchFaceMetric?) -> Unit,
    onMove: (WatchFaceMetric?, RectSpec) -> Unit
): Modifier {
    val currentTargets by rememberUpdatedState(targets)
    val select by rememberUpdatedState(onSelect)
    val moveRect by rememberUpdatedState(onMove)
    val width = spec.widthPx
    val height = spec.heightPx
    return pointerInput(spec.projectId, width, height) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val scaleX = width.toFloat() / size.width.coerceAtLeast(1)
            val scaleY = height.toFloat() / size.height.coerceAtLeast(1)
            val touchX = down.position.x * scaleX
            val touchY = down.position.y * scaleY
            val target = currentTargets.lastOrNull { target ->
                val rect = target.visible
                touchX >= rect.x && touchX < rect.x + rect.width &&
                    touchY >= rect.y && touchY < rect.y + rect.height
            } ?: return@awaitEachGesture
            val start = target.rect
            select(target.metric)

            var x = start.x.toFloat()
            var y = start.y.toFloat()
            fun move(delta: Offset) {
                x = (x + delta.x * scaleX).coerceIn(0f, (width - start.width).toFloat())
                y = (y + delta.y * scaleY).coerceIn(0f, (height - start.height).toFloat())
                moveRect(target.metric, start.copy(x = x.roundToInt(), y = y.roundToInt()))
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
            val (top, bottom) = defaultWatchFaceGradient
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
private fun BoxScope.PreviewForeground(foreground: ImageBitmap?) {
    if (foreground != null) {
        Image(foreground, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

private fun readBitmap(path: String?, sampleSize: Int = 1): ImageBitmap? = runCatching {
    val file = path?.let(::File)?.takeIf { it.isFile } ?: return@runCatching null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}.getOrNull()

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
        OutlinedButton(onClick = onPickFont, enabled = enabled) { Text("导入时间字体（TTF）") }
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

private val fontColors = listOf(
    0xFFFFFFFF.toInt(),
    0xFF71CAFF.toInt(),
    0xFFFF9163.toInt(),
    0xFF65E0C0.toInt(),
    0xFFFFD166.toInt()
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
        Text("时间字体", style = MaterialTheme.typography.labelLarge)
        if (spec.customFontPath != null) StudioBadge("自定义 TTF", emphasized = true)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WatchFaceFontStyle.entries.forEach { style ->
            FilterChip(
                selected = spec.customFontPath == null && spec.fontStyle == style,
                onClick = { onChange(spec.copy(fontStyle = style, customFontPath = null)) },
                label = { Text(style.label) }
            )
        }
    }
    val weightLabel = when {
        spec.fontWeightOffset < 0 -> "细 ${-spec.fontWeightOffset}"
        spec.fontWeightOffset > 0 -> "粗 ${spec.fontWeightOffset}"
        else -> "默认"
    }
    StudioSlider(
        "时间字体粗细  $weightLabel",
        spec.fontWeightOffset.toFloat(),
        clockWeightRange.first.toFloat()..clockWeightRange.last.toFloat(),
        steps = 5
    ) { onChange(spec.copy(fontWeightOffset = it.roundToInt())) }
    ThemeColors(spec) { onChange(spec.copy(fontColorArgb = it)) }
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
    StudioSlider("时间字号  ${spec.fontScaleSp.roundToInt()} sp", spec.fontScaleSp, 28f..64f) {
        onChange(spec.copy(fontScaleSp = it))
    }
    CoordinateInputs(
        title = "时间位置坐标 (px)",
        targetKey = "${spec.projectId}:time",
        rect = spec.timeRect,
        canvasWidth = spec.widthPx,
        canvasHeight = spec.heightPx
    ) { nx, ny ->
        onChange(spec.copy(timeRect = spec.timeRect.copy(x = nx, y = ny)))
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
        if (spec.foregroundImagePath != null) {
            FilterChip(
                selected = spec.depthEnabled,
                onClick = { onChange(spec.copy(depthEnabled = !spec.depthEnabled)) },
                label = { Text("前景景深遮挡") }
            )
        }
        FilterChip(
            selected = spec.showShadow,
            onClick = { onChange(spec.copy(showShadow = !spec.showShadow)) },
            label = { Text("文字投影") }
        )
    }
}

@Composable
private fun ThemeColors(spec: MagicWfProjectSpec, onColorChange: (Int) -> Unit) {
    val currentHex = watchFaceColorHex(spec.fontColorArgb)
    var input by rememberSaveable(spec.projectId, currentHex) {
        mutableStateOf(if (spec.fontColorArgb in fontColors) "" else currentHex)
    }
    var invalid by rememberSaveable(spec.projectId, currentHex) { mutableStateOf(false) }
    Text("主题颜色", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (color in fontColors) {
            val selected = spec.fontColorArgb == color
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape)
                    .selectable(selected, role = Role.RadioButton, onClick = {
                        input = ""
                        invalid = false
                        onColorChange(color)
                    })
                    .semantics { contentDescription = watchFaceColorHex(color) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(34.dp)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape
                        )
                        .padding(4.dp)
                        .background(Color(color), CircleShape)
                )
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it.take(16); invalid = false },
            modifier = Modifier.weight(1f),
            label = { Text("自定义 HEX") },
            placeholder = { Text("#RRGGBB") },
            singleLine = true,
            isError = invalid
        )
        OutlinedButton(
            onClick = {
                val color = parseWatchFaceColor(input)
                invalid = color == null
                if (color != null) {
                    input = watchFaceColorHex(color)
                    onColorChange(color)
                }
            },
            enabled = input.isNotBlank()
        ) { Text("应用") }
    }
    if (invalid) Text("请输入六位十六进制颜色，例如 #65E0C0", color = MaterialTheme.colorScheme.error)
}

@Composable
private fun StudioSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onChange: (Float) -> Unit
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        if (range.start < range.endInclusive) {
            Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, steps = steps)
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
