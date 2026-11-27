package dev.honorband.companion.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhonelinkRing
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.honorband.companion.ble.ConnectionState
import dev.honorband.companion.data.DeviceMetadataUiState
import dev.honorband.companion.ui.theme.HealthBlue
import dev.honorband.companion.ui.theme.HealthGreen
import dev.honorband.companion.ui.theme.HealthTeal
import kotlin.math.roundToInt

@Composable
fun DeviceSettingsTab(
    connectionState: ConnectionState,
    metadata: DeviceMetadataUiState,
    onSyncTime: () -> Unit,
    onFindBand: (Boolean) -> Unit,
    onTogglePaused: (Boolean) -> Unit,
    onUpdateGoals: (Int, Int, Int) -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Device Hardware Info + Offline Security Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(metadata.model, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    text = "固件版本：${metadata.firmwareVersion} · 协议版本：${metadata.protocolVersion} · 状态：${connectionLabel(connectionState)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = HealthGreen)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "纯离线本地直连（零网络权限 · 数据仅存手机 Room）",
                        style = MaterialTheme.typography.labelMedium,
                        color = HealthGreen
                    )
                }
            }
        }

        // Band Immediate Controls (Find Band & Time Sync)
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("硬件控制与校准", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onFindBand(true) },
                        enabled = !metadata.isPaused,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.PhonelinkRing, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("查找手环")
                    }
                    FilledTonalButton(
                        onClick = onSyncTime,
                        enabled = !metadata.isPaused,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.AccessTime, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("校准时间")
                    }
                }
            }
        }

        // Keep-alive & Yield Switch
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

                FilledTonalButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = HealthBlue)
                    Spacer(Modifier.width(8.dp))
                    Text("开启系统通知监听保活（同款零轮询机制）")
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
