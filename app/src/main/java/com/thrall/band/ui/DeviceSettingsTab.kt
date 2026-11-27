package com.thrall.band.ui

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhonelinkRing
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.WeatherDraft
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.ui.theme.HealthBlue
import com.thrall.band.ui.theme.HealthGreen
import com.thrall.band.ui.theme.HealthTeal
import kotlin.math.roundToInt

@Composable
fun DeviceSettingsTab(
    connectionState: ConnectionState,
    metadata: DeviceMetadataUiState,
    lastTestNotifId: Int?,
    onSyncTime: () -> Unit,
    onFindBand: (Boolean) -> Unit,
    onTogglePaused: (Boolean) -> Unit,
    onUpdateGoals: (Int, Int, Int) -> Unit,
    onRefreshSwitches: () -> Unit,
    onToggleAutoLight: (Boolean) -> Unit,
    onSetTimeDisplay: (Int, Boolean) -> Unit,
    onUpdateNotifPrefs: (Boolean, Boolean, Boolean, Set<String>) -> Unit,
    onToggleMusicBridge: (Boolean) -> Unit,
    onSendTestNotif: () -> Unit,
    onRecallTestNotif: () -> Unit,
    onPushWeather: (WeatherDraft) -> Unit,
    onPushMusic: () -> Unit,
    onClearMusic: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        DeviceToolCard("设备状态与离线安全") {
            Text(metadata.model, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "固件 ${metadata.firmwareVersion} · 协议 ${metadata.protocolVersion}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(connectionLabel(connectionState), style = MaterialTheme.typography.bodyMedium)

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = HealthGreen.copy(alpha = 0.12f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = HealthGreen, modifier = Modifier.size(16.dp))
                    Text("零网络权限 · 仅本地直连", style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedButton(onClick = onRefreshSwitches, enabled = !metadata.isPaused) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("刷新开关状态")
            }
        }

        HardwareDisplayCard(metadata, onFindBand, onSyncTime, onToggleAutoLight, onSetTimeDisplay)
        NotificationToolsCard(metadata, lastTestNotifId, onUpdateNotifPrefs, onSendTestNotif, onRecallTestNotif)
        WeatherToolsCard(metadata, onPushWeather)

        DeviceToolCard("媒体播放同步与控制") {
            ToolSwitch(
                label = "启用手环音乐联动（切歌 / 音量）",
                checked = metadata.musicBridgeEnabled,
                onCheckedChange = onToggleMusicBridge
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onPushMusic,
                    enabled = !metadata.isPaused,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("同步音乐状态")
                }
                OutlinedButton(
                    onClick = onClearMusic,
                    enabled = !metadata.isPaused,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("清空音乐状态")
                }
            }
        }

        // Yield Switch
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("连接模式与原厂礼让", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("暂停蓝牙接管（礼让荣耀运动健康）", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            text = "开启后立即释放独立 GATT 链路，方便切回原厂 App 同步或安装表盘。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = metadata.isPaused,
                        onCheckedChange = onTogglePaused
                    )
                }
            }
        }

        // Daily Ring Goals
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("每日活动圆环目标", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))

                Text("每日步数目标：${metadata.stepGoal} 步", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = metadata.stepGoal.toFloat(),
                    onValueChange = {
                        val rounded = (it / 500f).roundToInt() * 500
                        onUpdateGoals(rounded, metadata.calorieGoal, metadata.activeMinutesGoal)
                    },
                    valueRange = 2000f..20000f
                )

                Text("每日热量目标：${metadata.calorieGoal} 千卡", style = MaterialTheme.typography.bodySmall, color = HealthTeal)
                Slider(
                    value = metadata.calorieGoal.toFloat(),
                    onValueChange = {
                        val rounded = (it / 50f).roundToInt() * 50
                        onUpdateGoals(metadata.stepGoal, rounded, metadata.activeMinutesGoal)
                    },
                    valueRange = 150f..1200f
                )
            }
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
    onFindBand: (Boolean) -> Unit,
    onSyncTime: () -> Unit,
    onToggleAutoLight: (Boolean) -> Unit,
    onSetTimeDisplay: (Int, Boolean) -> Unit
) {
    val enabled = !metadata.isPaused
    DeviceToolCard("硬件控制与显示偏好") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onFindBand(true) },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.PhonelinkRing, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("查找手环")
            }
            FilledTonalButton(
                onClick = onSyncTime,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.AccessTime, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("校准时间")
            }
        }
        ToolSwitch("抬腕亮屏", metadata.screenAutoLight, onToggleAutoLight, enabled)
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

private val curatedNotificationApps = listOf(
    "微信" to setOf("com.tencent.mm"),
    "QQ" to setOf("com.tencent.mobileqq"),
    "短信" to setOf("com.android.mms", "com.hihonor.mms"),
    "钉钉" to setOf("com.alibaba.android.rimet"),
    "飞书" to setOf("com.ss.android.lark"),
    "支付宝" to setOf("com.eg.android.AlipayGphone")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationToolsCard(
    metadata: DeviceMetadataUiState,
    lastTestNotifId: Int?,
    onUpdateNotifPrefs: (Boolean, Boolean, Boolean, Set<String>) -> Unit,
    onSendTestNotif: () -> Unit,
    onRecallTestNotif: () -> Unit
) {
    val context = LocalContext.current
    fun updatePrefs(
        enabled: Boolean = metadata.notifForwardEnabled,
        vibrate: Boolean = metadata.notifVibrate,
        allowAllApps: Boolean = metadata.notifAllowAllApps,
        allowedPackages: Set<String> = metadata.notifAllowedPackages
    ) {
        onUpdateNotifPrefs(enabled, vibrate, allowAllApps, allowedPackages)
    }

    DeviceToolCard("系统通知转发与过滤") {
        ToolSwitch("开启通知转发到表盘", metadata.notifForwardEnabled, { updatePrefs(enabled = it) })
        ToolSwitch("手环震动提醒", metadata.notifVibrate, { updatePrefs(vibrate = it) })
        Column {
            Text("通知来源", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !metadata.notifAllowAllApps,
                    onClick = { updatePrefs(allowAllApps = false) },
                    label = { Text("精选常用应用") }
                )
                FilterChip(
                    selected = metadata.notifAllowAllApps,
                    onClick = { updatePrefs(allowAllApps = true) },
                    label = { Text("全部应用通知") }
                )
            }
            if (!metadata.notifAllowAllApps) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    curatedNotificationApps.forEach { (label, packages) ->
                        val allowed = metadata.notifAllowedPackages
                        val selected = packages.any { it in allowed }
                        FilterChip(
                            selected = selected,
                            onClick = {
                                updatePrefs(allowedPackages = if (selected) allowed - packages else allowed + packages)
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onSendTestNotif,
                enabled = !metadata.isPaused,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("发测试通知")
            }
            OutlinedButton(
                onClick = onRecallTestNotif,
                enabled = lastTestNotifId != null && !metadata.isPaused,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("撤回测试通知")
            }
        }
        FilledTonalButton(
            onClick = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = HealthBlue)
            Spacer(Modifier.width(8.dp))
            Text("开启系统通知监听保活（通知转发与媒体前置权限）")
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
    var fahrenheit by remember(metadata.weatherFahrenheit) { mutableStateOf(metadata.weatherFahrenheit) }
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
            fahrenheit = fahrenheit,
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
        Column {
            Text("手环显示单位", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !fahrenheit, onClick = { fahrenheit = false }, label = { Text("℃") })
                FilterChip(selected = fahrenheit, onClick = { fahrenheit = true }, label = { Text("℉") })
            }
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
            enabled = draft != null && !metadata.isPaused,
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
