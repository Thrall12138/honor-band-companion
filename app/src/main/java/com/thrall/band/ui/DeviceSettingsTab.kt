package com.thrall.band.ui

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.PairedBand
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
    isSyncing: Boolean,
    viewModel: MainViewModel
) {
    key(page) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (page) {
                null, DevicePage.MORE -> {
                    val paired by viewModel.pairedBands.collectAsState()
                    val address by viewModel.targetBandAddress.collectAsState()
                    LaunchedEffect(Unit) { viewModel.refreshPairedBands() }
                    DeviceConnectionCard(
                        connectionState, metadata, isSyncing, paired, address,
                        viewModel::syncNow, viewModel::connectBand, viewModel::selectTargetBand
                    )
                    DeviceMenuList(onNavigate)
                }
                DevicePage.HEALTH -> {
                    LaunchedEffect(Unit) { viewModel.refreshHardwareSwitches() }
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
                DevicePage.SETTINGS -> {
                    LaunchedEffect(Unit) { viewModel.refreshHardwareSwitches() }
                    SettingsPanel {
                        SettingToggle("蓝牙断开提醒", metadata.disconnectReminder, onChange = viewModel::setDisconnectReminder)
                        SettingDivider()
                        SettingToggle("抬腕亮屏", metadata.screenAutoLight, onChange = viewModel::setScreenAutoLight)
                        SettingDivider()
                        SettingToggle("手环勿扰模式", metadata.dndEnabled, onChange = viewModel::setDoNotDisturb)
                        SettingDivider()
                        SettingLink("应用管理") { onNavigate(DevicePage.APPS) }
                    }
                    val syncingGoals by viewModel.isSyncingGoals.collectAsState()
                    TimeSettingsCard(metadata, viewModel::syncTime, viewModel::setTimeDisplayFormat)
                    DailyRingGoalsCard(metadata, syncingGoals, viewModel::syncGoalsToBand)
                }
                DevicePage.APPS -> SettingsPanel {
                    SettingToggle("手环日程", metadata.scheduleEnabled, subtitle = "管理穿戴设备上的日程开关", onChange = viewModel::setScheduleEnabled)
                }
                DevicePage.NOTIFICATIONS -> NotificationSettings(metadata, viewModel)
                DevicePage.WEATHER -> {
                    SettingsPanel {
                        SettingToggle("天气推送", metadata.weatherPushEnabled, subtitle = "使用最近手动推送的天气", onChange = viewModel::setWeatherPushEnabled)
                        SettingDivider()
                        SettingsLabel("气温单位")
                        SettingChoice("°C", !metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(false) }
                        SettingChoice("°F", metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(true) }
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
    onSelect: (String) -> Unit
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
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
                    onClick = if (state == ConnectionState.READY) onSync else onConnect,
                    enabled = !isSyncing
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSyncing) "同步中" else if (state == ConnectionState.READY) "同步" else "连接")
                }
            }
            if (paired.isNotEmpty() && (paired.size > 1 || paired.none { it.address == targetAddress })) {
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
                        SettingChoice("${band.name} · ${band.address.takeLast(5)}", band.address == targetAddress) {
                            choosing = false
                            onSelect(band.address)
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
            enabled = draft != null && metadata.weatherPushEnabled,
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
