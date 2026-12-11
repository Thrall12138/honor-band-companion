package com.thrall.band.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.thrall.band.ble.BandNotificationService
import com.thrall.band.data.PermissionSnapshot
import com.thrall.band.data.PrimaryOnboardingAction
import com.thrall.band.data.readPermissionSnapshot
import com.thrall.band.ui.theme.HealthGreen

@Composable
internal fun rememberPermissionSnapshot(
    onBluetoothBecameGranted: () -> Unit = {},
    onLocationBecameGranted: () -> Unit = {},
    onIncomingCallBecameGranted: () -> Unit = {},
    onCalendarBecameGranted: () -> Unit = {}
): PermissionSnapshot {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var snapshot by remember(context) { mutableStateOf(readPermissionSnapshot(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val latest = readPermissionSnapshot(context)
                if (!snapshot.bluetoothConnect && latest.bluetoothConnect) onBluetoothBecameGranted()
                if (!snapshot.weatherLocationGranted && latest.weatherLocationGranted) onLocationBecameGranted()
                if (!snapshot.phoneState && latest.phoneState) onIncomingCallBecameGranted()
                if (!snapshot.readCalendar && latest.readCalendar) onCalendarBecameGranted()
                snapshot = latest
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return snapshot
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PermissionGuideScreen(
    isFirstRun: Boolean,
    onBluetoothGranted: () -> Unit,
    onLocationGranted: () -> Unit,
    onIncomingCallGranted: () -> Unit = {},
    onCalendarGranted: () -> Unit = {},
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var snapshot by remember(context) { mutableStateOf(readPermissionSnapshot(context)) }
    var permanentlyDenied by rememberSaveable { mutableStateOf(emptySet<String>()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val latest = readPermissionSnapshot(context)
                if (!snapshot.bluetoothConnect && latest.bluetoothConnect) onBluetoothGranted()
                if (!snapshot.weatherLocationGranted && latest.weatherLocationGranted) onLocationGranted()
                if (!snapshot.phoneState && latest.phoneState) onIncomingCallGranted()
                if (!snapshot.readCalendar && latest.readCalendar) onCalendarGranted()
                snapshot = latest
                val cleared = permanentlyDenied.filterNot { perm ->
                    (perm == Manifest.permission.BLUETOOTH_CONNECT && latest.bluetoothConnect) ||
                        (perm == Manifest.permission.READ_PHONE_STATE && latest.phoneState) ||
                        (perm == Manifest.permission.READ_CALL_LOG && latest.callLog) ||
                        (perm == Manifest.permission.READ_CONTACTS && latest.contacts) ||
                        (perm == Manifest.permission.ANSWER_PHONE_CALLS && latest.answerPhoneCalls) ||
                        (perm == Manifest.permission.READ_CALENDAR && latest.readCalendar) ||
                        (perm == Manifest.permission.ACCESS_COARSE_LOCATION && latest.coarseLocation) ||
                        (perm == Manifest.permission.ACCESS_FINE_LOCATION && latest.fineLocation) ||
                        (perm == Manifest.permission.ACCESS_BACKGROUND_LOCATION && latest.backgroundLocation)
                }.toSet()
                if (cleared != permanentlyDenied) permanentlyDenied = cleared
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val previous = snapshot
        val latest = readPermissionSnapshot(context)
        snapshot = latest
        if (!previous.bluetoothConnect && latest.bluetoothConnect) onBluetoothGranted()
        if (!previous.weatherLocationGranted && latest.weatherLocationGranted) onLocationGranted()
        if (!previous.phoneState && latest.phoneState) onIncomingCallGranted()
        if (!previous.readCalendar && latest.readCalendar) onCalendarGranted()

        val updatedDenied = permanentlyDenied.toMutableSet()
        for ((permission, granted) in results) {
            if (granted) {
                updatedDenied.remove(permission)
            } else if (activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)) {
                updatedDenied.add(permission)
            }
        }
        permanentlyDenied = updatedDenied
    }

    fun requestRuntime(permissions: List<String>) {
        if (permissions.isEmpty()) return
        val requestable = permissions.filterNot { it in permanentlyDenied }
        if (requestable.isEmpty()) {
            openAppDetailsSettings(context)
        } else {
            permissionLauncher.launch(requestable.toTypedArray())
        }
    }

    val body: @Composable (Modifier) -> Unit = { containerModifier ->
        LazyColumn(
            modifier = containerModifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "overview") {
                PermissionOverviewCard(snapshot)
            }
            item(key = "bluetooth") {
                val btBlocked = Manifest.permission.BLUETOOTH_CONNECT in permanentlyDenied
                PermissionGuideCard(
                    icon = Icons.Rounded.Bluetooth,
                    title = "附近设备（蓝牙连接）",
                    badge = "必选",
                    granted = snapshot.bluetoothConnect,
                    description = "读取已配对的荣耀手环 11 Pro，建立 BLE 连接、同步健康与运动记录、上传表盘及校准时间（不用于位置推导）。",
                    actionLabel = if (btBlocked) "前往应用设置开启" else "授权蓝牙连接",
                    onAction = { requestRuntime(listOf(Manifest.permission.BLUETOOTH_CONNECT)) }
                )
            }
            item(key = "notification_listener") {
                PermissionGuideCard(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "通知使用权",
                    badge = "核心推荐",
                    granted = snapshot.notificationListener,
                    description = "提供零轮询系统级后台连接守护、转发手机应用消息到手环、辅助识别来电通知，并支持手环查看与控制手机音乐播放。",
                    actionLabel = "前往开启通知使用权",
                    onAction = { openNotificationListenerSettings(context) },
                    extraContent = if (snapshot.notificationListener) null else {
                        {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Android 13+ 本地安装的 APK 若开关置灰提示「受限设置」，请先在应用信息页右上角菜单允许受限设置。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = { openAppDetailsSettings(context) },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                ) {
                                    Text("打开应用信息页")
                                }
                            }
                        }
                    }
                )
            }
            item(key = "battery") {
                PermissionGuideCard(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "后台无限制运行",
                    badge = "后台保活",
                    granted = snapshot.ignoreBatteryOptimizations,
                    description = "将「环」加入电池优化白名单，避免熄屏待机时系统冻结蓝牙断线重连、来电提醒、手环找手机响铃、日程及后台天气同步。若系统带有省电管家，建议同时允许「自启动 / 后台活动」。",
                    actionLabel = "允许后台无限制运行",
                    onAction = { openBatteryOptimizationSettings(context) },
                    extraContent = {
                        TextButton(
                            onClick = { openAppDetailsSettings(context) },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                        ) {
                            Text("打开应用信息页（配置自启动 / 后台策略）")
                        }
                    }
                )
            }
            item(key = "incoming_call") {
                val missingCall = snapshot.missingCallPermissions()
                val callBlocked = missingCall.isNotEmpty() && missingCall.all { it in permanentlyDenied }
                PermissionGuideCard(
                    icon = Icons.Rounded.Call,
                    title = "来电提醒与手环挂断",
                    badge = "来电",
                    granted = snapshot.incomingCallGranted,
                    description = "检测手机来电状态并匹配通讯录联系人姓名与号码推送至手环，支持在手环端直接挂断或静音来电。",
                    actionLabel = if (callBlocked) "前往应用设置开启" else "授权来电提醒权限",
                    onAction = { requestRuntime(missingCall) }
                )
            }
            item(key = "calendar") {
                val calBlocked = Manifest.permission.READ_CALENDAR in permanentlyDenied
                PermissionGuideCard(
                    icon = Icons.Rounded.CalendarMonth,
                    title = "读取手机系统日历",
                    badge = "日程同步",
                    granted = snapshot.readCalendar,
                    description = "用于「同步日历至手环」读取手机系统日历近 7 天日程，并自动同步至手环日程应用。",
                    actionLabel = if (calBlocked) "前往应用设置开启" else "授权读取日历",
                    onAction = { requestRuntime(listOf(Manifest.permission.READ_CALENDAR)) }
                )
            }
            item(key = "location") {
                val fineMissing = !snapshot.fineLocation
                val permBlocked = if (fineMissing) {
                    Manifest.permission.ACCESS_FINE_LOCATION in permanentlyDenied
                } else {
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION in permanentlyDenied
                }
                val actionLabel = when {
                    fineMissing && permBlocked -> "前往应用设置开启精确位置"
                    fineMissing -> "授权精确位置"
                    permBlocked -> "前往应用设置设为始终允许"
                    else -> "设为「始终允许」后台定位"
                }
                PermissionGuideCard(
                    icon = Icons.Rounded.LocationOn,
                    title = "精确位置与后台始终定位",
                    badge = "天气定位",
                    granted = snapshot.weatherLocationGranted,
                    description = "用于和风天气「使用手机位置」模式在前台与后台实时获取精确位置并更新手环天气；请开启「精确位置」并将定位权限设为「始终允许」。",
                    actionLabel = actionLabel,
                    onAction = {
                        if (fineMissing) {
                            requestRuntime(
                                listOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        } else {
                            requestRuntime(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                        }
                    }
                )
            }
        }
    }

    val bottomBar: @Composable () -> Unit = {
        val nextAction = snapshot.nextPrimaryAction()
        Surface(tonalElevation = 3.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val primaryLabel = when (nextAction) {
                    PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS -> "一键授权基础权限"
                    PrimaryOnboardingAction.REQUEST_BACKGROUND_LOCATION -> "继续设为「始终允许」后台定位"
                    PrimaryOnboardingAction.OPEN_NOTIFICATION_LISTENER -> "继续开启通知使用权"
                    PrimaryOnboardingAction.REQUEST_BATTERY_UNRESTRICTED -> "继续允许后台无限制运行"
                    PrimaryOnboardingAction.FINISH -> if (isFirstRun) "完成并进入「环」" else "完成"
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        when (nextAction) {
                            PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS ->
                                requestRuntime(snapshot.missingRuntimePermissions())
                            PrimaryOnboardingAction.REQUEST_BACKGROUND_LOCATION ->
                                requestRuntime(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                            PrimaryOnboardingAction.OPEN_NOTIFICATION_LISTENER ->
                                openNotificationListenerSettings(context)
                            PrimaryOnboardingAction.REQUEST_BATTERY_UNRESTRICTED ->
                                openBatteryOptimizationSettings(context)
                            PrimaryOnboardingAction.FINISH -> onFinish()
                        }
                    }
                ) {
                    Text(primaryLabel)
                }
                if (isFirstRun && !snapshot.allGranted) {
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onFinish
                    ) {
                        Text(
                            if (snapshot.bluetoothConnect) "已完成所需设置，进入应用"
                            else "稍后在设置中开启，先进入应用"
                        )
                    }
                }
            }
        }
    }

    if (isFirstRun) {
        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text("欢迎使用「环」", fontWeight = FontWeight.SemiBold) }
                )
            },
            bottomBar = bottomBar
        ) { innerPadding ->
            body(Modifier.padding(innerPadding))
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            body(Modifier.weight(1f))
            bottomBar()
        }
    }
}

@Composable
private fun PermissionOverviewCard(snapshot: PermissionSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "连接与后台运行权限",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "已就绪 ${snapshot.grantedCount} / ${snapshot.totalCount} 项",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (snapshot.allGranted) HealthGreen else MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { snapshot.grantedCount.toFloat() / snapshot.totalCount.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "健康数据离线保存在手机本地；授予以下权限可确保手环后台自动重连、来电与消息通知、手机音乐联动、日历日程同步及当地天气推送稳定运行。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PermissionGuideCard(
    icon: ImageVector,
    title: String,
    badge: String,
    granted: Boolean,
    description: String,
    actionLabel: String,
    onAction: () -> Unit,
    extraContent: (@Composable () -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            if (granted) HealthGreen.copy(alpha = 0.14f)
                            else MaterialTheme.colorScheme.secondaryContainer,
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (granted) HealthGreen else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                badge,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                    Text(
                        if (granted) "已授权" else "未开启",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (granted) HealthGreen else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (granted) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "已授权",
                        tint = HealthGreen
                    )
                }
            }
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            extraContent?.invoke()
            if (!granted) {
                FilledTonalButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun Context.startFirstAvailable(vararg intents: Intent) {
    val needNewTask = findActivity() == null
    for (intent in intents) {
        if (needNewTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(intent) }.isSuccess) return
    }
}

private fun appDetailsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

private fun openAppDetailsSettings(context: Context) {
    context.startFirstAvailable(appDetailsIntent(context))
}

private fun openNotificationListenerSettings(context: Context) {
    val component = ComponentName(context, BandNotificationService::class.java).flattenToString()
    val detailIntent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
    val listIntent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    context.startFirstAvailable(detailIntent, listIntent, appDetailsIntent(context))
}

@SuppressLint("BatteryLife")
private fun openBatteryOptimizationSettings(context: Context) {
    val directIntent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.fromParts("package", context.packageName, null)
    )
    val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    context.startFirstAvailable(directIntent, listIntent, appDetailsIntent(context))
}
