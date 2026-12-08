package com.thrall.band.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.PairedBand
import com.thrall.band.ble.normalizeBandAddress
import com.thrall.band.ble.normalizeBandAddressOrNull
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.ui.theme.HealthGreen
import com.thrall.band.ui.theme.HealthTeal
import kotlin.math.roundToInt

@Composable
internal fun DeviceSettingsTab(
    page: DevicePage?,
    onNavigate: (DevicePage) -> Unit,
    connectionState: ConnectionState,
    metadata: DeviceMetadataUiState,
    isSyncing: Boolean,
    viewModel: MainViewModel,
    active: Boolean,
    onOpenPermissionGuide: () -> Unit = {}
) {
    key(page) {
        LaunchedEffect(active) {
            if (active && (page == null || page == DevicePage.MORE)) viewModel.refreshPairedBands()
        }
        LaunchedEffect(active, connectionState) {
            if (active && connectionState == ConnectionState.READY) {
                when (page) {
                    null, DevicePage.MORE -> viewModel.refreshBattery(force = false)
                    DevicePage.HEALTH, DevicePage.OXYGEN, DevicePage.HEART, DevicePage.SETTINGS, DevicePage.APPS ->
                        viewModel.refreshHardwareSwitches()
                    else -> Unit
                }
            }
        }
        val scrollState = rememberScrollState()
        val scrolling = if (page == DevicePage.NOTIFICATIONS) Modifier else Modifier.verticalScroll(scrollState)
        Column(
            modifier = Modifier.fillMaxSize().then(scrolling)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (page) {
                null, DevicePage.MORE -> {
                    val paired by viewModel.pairedBands.collectAsState()
                    val address by viewModel.targetBandAddress.collectAsState()
                    DeviceConnectionCard(
                        connectionState, metadata, isSyncing, paired, address,
                        viewModel::syncNow, viewModel::connectBand, viewModel::selectTargetBand,
                        onOpenPermissionGuide
                    )
                    DeviceMenuList { destination ->
                        if (destination == DevicePage.WEATHER) viewModel.enterWeatherPage()
                        onNavigate(destination)
                    }
                }
                DevicePage.HEALTH -> {
                    SettingsPanel {
                        SettingToggle("科学睡眠", metadata.sciSleepEnabled, onChange = viewModel::setSciSleep)
                        SettingDivider()
                        SettingToggle("久坐提醒", metadata.activityRemindEnabled, subtitle = "久坐 1 小时提醒", onChange = viewModel::setActivityRemind)
                        SettingDivider()
                        SettingLink("血氧自动检测", metadata.periodicSpo2Enabled.settingStatus()) { onNavigate(DevicePage.OXYGEN) }
                        SettingDivider()
                        SettingToggle("压力自动检测", metadata.stressMonitoring, onChange = viewModel::setStressMonitoring)
                        SettingDivider()
                        SettingLink("连续测量心率", metadata.heartMonitoring.settingStatus()) { onNavigate(DevicePage.HEART) }
                    }
                }
                DevicePage.OXYGEN -> SettingsPanel {
                    SettingToggle("血氧自动检测", metadata.periodicSpo2Enabled,
                        onChange = viewModel::setContinuousBloodOxygen)
                }
                DevicePage.HEART -> HeartRateSettings(metadata, viewModel)
                DevicePage.SETTINGS, DevicePage.APPS -> {
                    val context = LocalContext.current
                    val lifecycleOwner = LocalLifecycleOwner.current
                    var hasCalendarPermission by remember(context) {
                        mutableStateOf(
                            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
                                PackageManager.PERMISSION_GRANTED
                        )
                    }
                    DisposableEffect(lifecycleOwner, context) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                hasCalendarPermission = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.READ_CALENDAR
                                ) == PackageManager.PERMISSION_GRANTED
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }
                    var pendingEnableAfterPermission by remember { mutableStateOf(false) }
                    val calendarPermissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission()
                    ) { granted ->
                        hasCalendarPermission = granted
                        if (granted) {
                            if (pendingEnableAfterPermission) {
                                viewModel.setScheduleEnabled(true)
                            } else {
                                viewModel.syncCalendarAfterPermission()
                            }
                        } else {
                            viewModel.onCalendarPermissionDenied()
                        }
                        pendingEnableAfterPermission = false
                    }
                    SettingsPanel {
                        SettingToggle("蓝牙断开提醒", metadata.disconnectReminder, onChange = viewModel::setDisconnectReminder)
                        SettingDivider()
                        SettingToggle("抬腕亮屏", metadata.screenAutoLight, onChange = viewModel::setScreenAutoLight)
                        SettingDivider()
                        SettingToggle("手环勿扰模式", metadata.dndEnabled, onChange = viewModel::setDoNotDisturb)
                        SettingDivider()
                        SettingToggle(
                            "同步日历至手环",
                            metadata.scheduleEnabled,
                            subtitle = "同步手机系统日历近 7 天日程至手环"
                        ) { enabled ->
                            if (enabled && !hasCalendarPermission) {
                                pendingEnableAfterPermission = true
                                calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                            } else {
                                viewModel.setScheduleEnabled(enabled)
                            }
                        }
                        if (metadata.scheduleEnabled == true && !hasCalendarPermission) {
                            SettingDivider()
                            SettingLink(
                                "授权读取手机日历",
                                subtitle = "尚未授予日历权限，当前无法向手环推送日程"
                            ) {
                                pendingEnableAfterPermission = false
                                calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                            }
                        }
                    }
                    val syncingGoals by viewModel.isSyncingGoals.collectAsState()
                    TimeSettingsCard(metadata, viewModel::syncTime, viewModel::setTimeDisplayFormat)
                    DailyRingGoalsCard(metadata, syncingGoals, viewModel::syncGoalsToBand)
                }
                DevicePage.NOTIFICATIONS -> NotificationSettings(metadata, viewModel)
                DevicePage.WEATHER, DevicePage.WEATHER_ENTRY ->
                    OnlineWeatherSettings(metadata, viewModel) { onNavigate(DevicePage.WEATHER_GUIDE) }
                DevicePage.WEATHER_GUIDE -> QWeatherSetupGuide()
                DevicePage.MUSIC -> SettingsPanel {
                    SettingToggle("手环控制手机音乐", metadata.musicBridgeEnabled, onChange = viewModel::setMusicBridgeEnabled)
                    if (metadata.musicBridgeEnabled) {
                        SystemNotificationAccess()
                    }
                }
                DevicePage.ALARMS -> DeviceAlarmSettings(viewModel)
                DevicePage.FIND -> SettingsPanel {
                    val busy by viewModel.findBandBusy.collectAsState()
                    SettingLink("让手环响铃", enabled = !busy) { viewModel.findBand(true) }
                    SettingDivider()
                    SettingLink("停止手环响铃", enabled = !busy) { viewModel.findBand(false) }
                }
            }
        }
    }
}

@Composable
private fun DeviceConnectionCard(
    state: ConnectionState,
    metadata: DeviceMetadataUiState,
    isSyncing: Boolean,
    paired: List<PairedBand>,
    targetAddress: String?,
    onSync: () -> Unit,
    onConnect: () -> Unit,
    onSelect: (String) -> Unit,
    onOpenPermissionGuide: () -> Unit
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val normalizedTarget = normalizeBandAddressOrNull(targetAddress)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.BluetoothConnected,
                    contentDescription = null,
                    tint = if (state == ConnectionState.READY) HealthGreen else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(Modifier.weight(1f)) {
                    Text(metadata.model, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        connectionLabel(state) + (metadata.batteryPercent?.let { " · 电量 $it%" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = when (state) {
                        ConnectionState.READY -> onSync
                        ConnectionState.PERMISSION_REQUIRED -> onOpenPermissionGuide
                        else -> onConnect
                    },
                    enabled = !isSyncing
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            isSyncing -> "同步中"
                            state == ConnectionState.READY -> "同步"
                            state == ConnectionState.PERMISSION_REQUIRED -> "去授权"
                            else -> "连接"
                        }
                    )
                }
            }
            if (paired.isNotEmpty() && (paired.size > 1 || paired.none { normalizeBandAddress(it.address) == normalizedTarget })) {
                SettingLink("选择已配对手环") { choosing = true }
            }
            if (isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("选择已配对手环") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    paired.forEach { band ->
                        val bandAddress = normalizeBandAddress(band.address)
                        SettingChoice("${band.name} · ${bandAddress.takeLast(5)}", bandAddress == normalizedTarget) {
                            choosing = false
                            onSelect(bandAddress)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("取消") } }
        )
    }
}

private fun connectionLabel(state: ConnectionState): String = when (state) {
    ConnectionState.READY -> "手环已连接"
    ConnectionState.CONNECTING -> "正在建立蓝牙连接"
    ConnectionState.NEGOTIATING -> "正在链路协商"
    ConnectionState.PERMISSION_REQUIRED -> "缺少蓝牙连接权限"
    ConnectionState.BAND_NOT_FOUND -> "未发现已配对的手环"
    ConnectionState.DISCONNECTED -> "待连接"
}

@Composable
private fun DailyRingGoalsCard(
    metadata: DeviceMetadataUiState,
    isSyncing: Boolean,
    onSyncGoalsToBand: (Int, Int, Int) -> Unit
) {
    var stepGoal by rememberSaveable(metadata.stepGoal) { mutableIntStateOf(metadata.stepGoal) }
    var calorieGoal by rememberSaveable(metadata.calorieGoal) { mutableIntStateOf(metadata.calorieGoal) }
    var exerciseGoal by rememberSaveable(metadata.activeMinutesGoal) { mutableIntStateOf(metadata.activeMinutesGoal) }

    DeviceToolCard("每日活动圆环目标") {
        Text("每日步数目标 $stepGoal 步", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = stepGoal.toFloat(),
            onValueChange = { stepGoal = (it / 500f).roundToInt() * 500 },
            valueRange = 2000f..20000f,
            enabled = !isSyncing
        )

        Text("每日热量目标 $calorieGoal 千卡", style = MaterialTheme.typography.bodySmall, color = HealthTeal)
        Slider(
            value = calorieGoal.toFloat(),
            onValueChange = { calorieGoal = (it / 50f).roundToInt() * 50 },
            valueRange = 150f..1200f,
            enabled = !isSyncing
        )

        Text("每日锻炼时长目标 $exerciseGoal 分钟", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = exerciseGoal.toFloat(),
            onValueChange = { exerciseGoal = it.roundToInt() },
            valueRange = 10f..180f,
            steps = 33,
            enabled = !isSyncing
        )
        FilledTonalButton(
            onClick = { onSyncGoalsToBand(stepGoal, calorieGoal, exerciseGoal) },
            enabled = !isSyncing
        ) {
            Text(if (isSyncing) "正在同步目标" else "同步目标到手环")
        }
    }
}

@Composable
private fun DeviceToolCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeSettingsCard(
    metadata: DeviceMetadataUiState,
    onSyncTime: () -> Unit,
    onSetTimeDisplay: (Int) -> Unit
) {
    DeviceToolCard("时间") {
        FilledTonalButton(onClick = onSyncTime) { Text("校准时间") }
        Text("12/24 小时制跟随手机", style = MaterialTheme.typography.labelLarge)
        Column {
            Text("日期格式", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "YYYY/MM/DD", 2 to "MM/DD/YYYY", 3 to "DD/MM/YYYY").forEach { (code, label) ->
                    FilterChip(
                        selected = metadata.dateFormatCode == code,
                        onClick = { onSetTimeDisplay(code) },
                        label = { Text(label) }
                    )
                }
            }
        }
    }
}
