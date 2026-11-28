package com.thrall.band.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.WeatherDraft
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
    lastTestNotifId: Int?,
    isSyncing: Boolean,
    viewModel: MainViewModel
) {
    val enabled = !metadata.isPaused
    key(page) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (page) {
                null -> {
                    DeviceConnectionCard(connectionState, metadata, isSyncing, viewModel::syncNow)
                    DeviceMenuList(onNavigate)
                }
                DevicePage.HEALTH -> {
                    LaunchedEffect(enabled) { if (enabled) viewModel.refreshHardwareSwitches() }
                    SettingsPanel {
                        SettingToggle("科学睡眠", metadata.sciSleepEnabled, enabled, onChange = viewModel::setSciSleep)
                        SettingDivider()
                        SettingToggle("久坐提醒", metadata.activityRemindEnabled, enabled, "久坐 1 小时提醒", viewModel::setActivityRemind)
                        SettingDivider()
                        SettingLink("血氧自动检测", metadata.periodicSpo2Enabled.settingStatus()) { onNavigate(DevicePage.OXYGEN) }
                        SettingDivider()
                        SettingToggle("压力自动检测", metadata.stressMonitoring, enabled, onChange = viewModel::setStressMonitoring)
                        SettingDivider()
                        SettingLink("连续测量心率", metadata.heartMonitoring.settingStatus()) { onNavigate(DevicePage.HEART) }
                    }
                }
                DevicePage.OXYGEN -> SettingsPanel {
                    SettingToggle("血氧自动检测", metadata.periodicSpo2Enabled, enabled,
                        onChange = viewModel::setContinuousBloodOxygen)
                }
                DevicePage.HEART -> HeartRateSettings(metadata, viewModel)
                DevicePage.SETTINGS -> {
                    LaunchedEffect(enabled) { if (enabled) viewModel.refreshHardwareSwitches() }
                    SettingsPanel {
                        SettingToggle("蓝牙断开提醒", metadata.disconnectReminder, enabled, onChange = viewModel::setDisconnectReminder)
                        SettingDivider()
                        SettingToggle("抬腕亮屏", metadata.screenAutoLight, enabled, onChange = viewModel::setScreenAutoLight)
                        SettingDivider()
                        SettingLink("应用管理") { onNavigate(DevicePage.APPS) }
                    }
                }
                DevicePage.APPS -> SettingsPanel {
                    SettingToggle("手环日程", metadata.scheduleEnabled, enabled, "管理穿戴设备上的日程开关", viewModel::setScheduleEnabled)
                }
                DevicePage.NOTIFICATIONS -> NotificationSettings(metadata, viewModel)
                DevicePage.WEATHER -> {
                    SettingsPanel {
                        SettingToggle("天气推送", metadata.weatherPushEnabled, subtitle = "使用最近手动推送的天气", onChange = viewModel::setWeatherPushEnabled)
                        SettingDivider()
                        SettingsLabel("气温单位")
                        SettingChoice("°C", !metadata.weatherFahrenheit, enabled && metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(false) }
                        SettingChoice("°F", metadata.weatherFahrenheit, enabled && metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(true) }
                        SettingDivider()
                        SettingLink("填写并推送天气", enabled = metadata.weatherPushEnabled) { onNavigate(DevicePage.WEATHER_ENTRY) }
                    }
                }
                DevicePage.WEATHER_ENTRY -> WeatherToolsCard(metadata, viewModel::pushWeather)
                DevicePage.MUSIC -> SettingsPanel {
                    SettingToggle("手环控制手机音乐", metadata.musicBridgeEnabled, onChange = viewModel::setMusicBridgeEnabled)
                    if (metadata.musicBridgeEnabled) {
                        SystemNotificationAccess()
                    }
                }
                DevicePage.ALARMS -> DeviceAlarmSettings(viewModel, enabled)
                DevicePage.FIND -> SettingsPanel {
                    val busy by viewModel.findBandBusy.collectAsState()
                    SettingLink("让手环响铃", enabled = enabled && !busy) { viewModel.findBand(true) }
                    SettingDivider()
                    SettingLink("停止手环响铃", enabled = enabled && !busy) { viewModel.findBand(false) }
                }
                DevicePage.MORE -> {
                    SettingsPanel {
                        SettingToggle("暂停蓝牙接管", metadata.isPaused, subtitle = "释放与手环的连接，供其他应用使用", onChange = viewModel::setPaused)
                        SettingDivider()
                        SettingToggle("HRV 自动检测", metadata.hrvAutoDetectEnabled, enabled, onChange = viewModel::setHrvAutoDetect)
                        SettingDivider()
                        SettingToggle("手环勿扰模式", metadata.dndEnabled, enabled, onChange = viewModel::setDoNotDisturb)
                    }
                    HardwareDisplayCard(metadata, viewModel::syncTime, viewModel::setTimeDisplayFormat)
                    DailyRingGoalsCard(metadata, viewModel::updateGoals, viewModel::syncGoalsToBand)
                    OfflineBackupCard(viewModel::exportHealthBackupJson, viewModel::exportDailySummaryCsv)
                    DeviceToolCard("连接工具") {
                        SettingToggle("通知振动", metadata.notifVibrate) { vibrate ->
                            viewModel.updateNotificationPrefs(metadata.notifForwardEnabled, vibrate,
                                metadata.notifAllowAllApps, metadata.notifAllowedPackages)
                        }
                        SettingToggle("转发全部应用的通知", metadata.notifAllowAllApps) { all ->
                            viewModel.updateNotificationPrefs(metadata.notifForwardEnabled, metadata.notifVibrate,
                                all, metadata.notifAllowedPackages)
                        }
                        TextButton(onClick = viewModel::refreshHardwareSwitches, enabled = enabled) { Text("刷新手环开关状态") }
                        TextButton(onClick = viewModel::sendTestNotification, enabled = enabled) { Text("发送测试通知") }
                        TextButton(onClick = viewModel::recallLastTestNotification, enabled = enabled && lastTestNotifId != null) {
                            Text("撤回测试通知")
                        }
                        TextButton(onClick = viewModel::pushCurrentOrDemoMusic, enabled = enabled) { Text("同步音乐状态") }
                        TextButton(onClick = viewModel::clearBandMusic, enabled = enabled) { Text("清空音乐状态") }
                    }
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
    onSync: () -> Unit
) {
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
                FilledTonalButton(onClick = onSync, enabled = !isSyncing && !metadata.isPaused) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSyncing) "同步中" else "同步")
                }
            }
            if (isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private fun connectionLabel(state: ConnectionState): String = when (state) {
    ConnectionState.READY -> "手环已连接"
    ConnectionState.CONNECTING -> "正在建立蓝牙连接"
    ConnectionState.NEGOTIATING -> "正在链路协商"
    ConnectionState.PAUSED -> "已暂停蓝牙接管"
    ConnectionState.PERMISSION_REQUIRED -> "缺少蓝牙连接权限"
    ConnectionState.BAND_NOT_FOUND -> "未发现已配对的手环"
    ConnectionState.DISCONNECTED -> "待连接"
}

@Composable
private fun DailyRingGoalsCard(
    metadata: DeviceMetadataUiState,
    onSaveGoals: (Int, Int, Int) -> Unit,
    onSyncGoalsToBand: (Int, Int, Int) -> Unit
) {
    var stepGoal by rememberSaveable(metadata.stepGoal) { mutableIntStateOf(metadata.stepGoal) }
    var calorieGoal by rememberSaveable(metadata.calorieGoal) { mutableIntStateOf(metadata.calorieGoal) }

    DeviceToolCard("每日活动圆环目标") {
        Text("每日步数目标：$stepGoal 步", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = stepGoal.toFloat(),
            onValueChange = { stepGoal = (it / 500f).roundToInt() * 500 },
            valueRange = 2000f..20000f
        )

        Text("每日热量目标：$calorieGoal 千卡", style = MaterialTheme.typography.bodySmall, color = HealthTeal)
        Slider(
            value = calorieGoal.toFloat(),
            onValueChange = { calorieGoal = (it / 50f).roundToInt() * 50 },
            valueRange = 150f..1200f
        )

        OutlinedButton(onClick = { onSaveGoals(stepGoal, calorieGoal, metadata.activeMinutesGoal) }) {
            Text("保存本地目标")
        }
        FilledTonalButton(
            onClick = { onSyncGoalsToBand(stepGoal, calorieGoal, 30) },
            enabled = !metadata.isPaused
        ) {
            Text("同步目标到手环（07 01）")
        }
    }
}

@Composable
private fun OfflineBackupCard(onExportJson: (Uri) -> Unit, onExportCsv: (Uri) -> Unit) {
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) onExportJson(uri)
    }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) onExportCsv(uri)
    }

    DeviceToolCard("纯离线数据备份（零网络）") {
        OutlinedButton(onClick = { jsonLauncher.launch("huan-health-backup.json") }) {
            Text("导出完整 JSON 备份")
        }
        OutlinedButton(onClick = { csvLauncher.launch("huan-daily-summary.csv") }) {
            Text("导出每日汇总 CSV")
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

@Composable
private fun ToolSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HardwareDisplayCard(
    metadata: DeviceMetadataUiState,
    onSyncTime: () -> Unit,
    onSetTimeDisplay: (Int, Boolean) -> Unit
) {
    val enabled = !metadata.isPaused
    DeviceToolCard("硬件控制与显示偏好") {
        FilledTonalButton(onClick = onSyncTime, enabled = enabled) { Text("校准时间") }
        Column {
            Text("时间格式", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = metadata.use24HourFormat,
                    onClick = { onSetTimeDisplay(metadata.dateFormatCode, true) },
                    label = { Text("24小时制") },
                    enabled = enabled
                )
                FilterChip(
                    selected = !metadata.use24HourFormat,
                    onClick = { onSetTimeDisplay(metadata.dateFormatCode, false) },
                    label = { Text("12小时制") },
                    enabled = enabled
                )
            }
        }
        Column {
            Text("日期格式", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "YYYY/MM/DD", 2 to "MM/DD/YYYY", 3 to "DD/MM/YYYY").forEach { (code, label) ->
                    FilterChip(
                        selected = metadata.dateFormatCode == code,
                        onClick = { onSetTimeDisplay(code, metadata.use24HourFormat) },
                        label = { Text(label) },
                        enabled = enabled
                    )
                }
            }
        }
    }
}

private val weatherPhenomena = listOf(
    0 to "晴", 1 to "多云", 2 to "阴", 7 to "小雨",
    8 to "中雨", 4 to "雷阵雨", 14 to "小雪", 53 to "霾"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeatherToolsCard(metadata: DeviceMetadataUiState, onPushWeather: (WeatherDraft) -> Unit) {
    var city by remember(metadata.weatherCity) { mutableStateOf(metadata.weatherCity) }
    var phenomenon by remember(metadata.weatherPhenomenon) { mutableIntStateOf(metadata.weatherPhenomenon) }
    var current by remember(metadata.weatherCurC) { mutableStateOf(metadata.weatherCurC.toString()) }
    var low by remember(metadata.weatherLowC) { mutableStateOf(metadata.weatherLowC.toString()) }
    var high by remember(metadata.weatherHighC) { mutableStateOf(metadata.weatherHighC.toString()) }
    var aqi by remember(metadata.weatherAqi) { mutableStateOf(metadata.weatherAqi.toString()) }

    val currentC = current.toIntOrNull()
    val lowC = low.toIntOrNull()
    val highC = high.toIntOrNull()
    val aqiValue = aqi.toIntOrNull()
    val draft = if (currentC != null && lowC != null && highC != null && aqiValue != null && city.isNotBlank()) {
        WeatherDraft(
            city = city.trim(),
            phenomenon = phenomenon,
            currentC = currentC.coerceIn(-40, 50),
            lowC = lowC.coerceIn(-40, 50),
            highC = highC.coerceIn(-40, 50),
            fahrenheit = metadata.weatherFahrenheit,
            aqi = aqiValue.coerceIn(0, 999)
        )
    } else {
        null
    }

    DeviceToolCard("离线天气实况推送") {
        OutlinedTextField(
            value = city,
            onValueChange = { city = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("城市名称") },
            singleLine = true
        )
        Column {
            Text("天气现象", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                weatherPhenomena.forEach { (code, label) ->
                    FilterChip(
                        selected = phenomenon == code,
                        onClick = { phenomenon = code },
                        label = { Text(label) }
                    )
                }
            }
        }
        Text("输入温度（℃）", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WeatherNumberField("当前温度", current, { current = it }, Modifier.weight(1f), allowNegative = true)
            WeatherNumberField("AQI", aqi, { aqi = it }, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WeatherNumberField("最低温度", low, { low = it }, Modifier.weight(1f), allowNegative = true)
            WeatherNumberField("最高温度", high, { high = it }, Modifier.weight(1f), allowNegative = true)
        }
        Button(
            onClick = {
                if (draft != null) {
                    city = draft.city
                    current = draft.currentC.toString()
                    low = draft.lowC.toString()
                    high = draft.highC.toString()
                    aqi = draft.aqi.toString()
                    onPushWeather(draft)
                }
            },
            enabled = draft != null && !metadata.isPaused && metadata.weatherPushEnabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("推送天气到手环")
        }
    }
}

@Composable
private fun WeatherNumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    allowNegative: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = { input ->
            val number = input.toIntOrNull()
            if (input.isEmpty() || (allowNegative && input == "-") ||
                (number != null && (allowNegative || number >= 0))
            ) {
                onValueChange(input)
            }
        },
        modifier = modifier,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (allowNegative) KeyboardType.Ascii else KeyboardType.Number)
    )
}
