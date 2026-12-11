package com.thrall.band.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LocationSearching
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings as SettingsIcon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.AlarmProtocol
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.data.DeviceMetadataUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

internal enum class DevicePage(val title: String) {
    HEALTH("健康提醒"),
    SETTINGS("设备设置"),
    NOTIFICATIONS("消息通知"),
    WEATHER("天气推送"),
    MUSIC("音乐管理"),
    ALARMS("穿戴设备闹钟"),
    FIND("查找设备"),
    OXYGEN("血氧自动检测"),
    HEART("连续测量心率"),
    WEATHER_GUIDE("和风天气配置教程"),
    // Retained for navigation state saved by earlier versions.
    APPS(""),
    WEATHER_ENTRY(""),
    MORE("");

    fun parent(): DevicePage? = when (this) {
        OXYGEN, HEART -> HEALTH
        WEATHER_ENTRY, WEATHER_GUIDE -> WEATHER
        else -> null
    }
}

internal val DeviceMetadataUiState.heartMonitoring: Boolean
    get() = continuousHrEnabled || smartHeartRate == true

internal fun Boolean?.settingStatus(): String = when (this) {
    true -> "已开启"
    false -> "已关闭"
    null -> "待读取"
}

@Composable
internal fun DeviceMenuList(onNavigate: (DevicePage) -> Unit) {
    val rows = listOf(
        DevicePage.HEALTH to Icons.Rounded.FavoriteBorder,
        DevicePage.SETTINGS to Icons.Rounded.SettingsIcon,
        DevicePage.NOTIFICATIONS to Icons.Rounded.Notifications,
        DevicePage.WEATHER to Icons.Rounded.Cloud,
        DevicePage.MUSIC to Icons.Rounded.MusicNote,
        DevicePage.ALARMS to Icons.Rounded.Alarm,
        DevicePage.FIND to Icons.Rounded.LocationSearching
    )
    SettingsPanel {
        rows.forEachIndexed { index, (page, icon) ->
            if (index != 0) SettingDivider()
            SettingLink(page.title, icon = icon) { onNavigate(page) }
        }
    }
}

@Composable
internal fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp
    ) {
        Column(content = content)
    }
}

@Composable
internal fun SettingDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
}

@Composable
internal fun SettingsLabel(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 14.dp), style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun SettingLink(
    title: String,
    detail: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    SettingsRow(
        title, subtitle, enabled, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        leading = if (icon == null) null else {
            {
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
        }
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SettingToggle(
    title: String,
    checked: Boolean?,
    enabled: Boolean = true,
    subtitle: String? = null,
    onChange: (Boolean) -> Unit
) {
    SettingsRow(
        title, subtitle ?: if (checked == null) "待读取手环状态" else null, enabled,
        Modifier.toggleable(value = checked == true, enabled = enabled && checked != null,
            role = Role.Switch, onValueChange = onChange)
    ) {
        Switch(checked = checked == true, onCheckedChange = null, enabled = enabled && checked != null)
    }
}

@Composable
internal fun SettingChoice(
    title: String,
    selected: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    SettingsRow(title, subtitle, enabled, Modifier.selectable(selected, enabled, Role.RadioButton, onClick)) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String?,
    enabled: Boolean,
    modifier: Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    ListItem(
        headlineContent = {
            Text(title, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        modifier = modifier,
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = leading,
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
internal fun HeartRateSettings(metadata: DeviceMetadataUiState, viewModel: MainViewModel) {
    var editing by remember { mutableStateOf<Boolean?>(null) }
    SettingsPanel {
        SettingToggle("连续测量心率", metadata.heartMonitoring, onChange = viewModel::setHeartMonitoring)
        SettingDivider()
        SettingToggle("HRV 自动检测", metadata.hrvAutoDetectEnabled, onChange = viewModel::setHrvAutoDetect)
        SettingDivider()
        SettingsLabel("心率测量方式")
        SettingChoice("智能", metadata.smartHeartRate == true, metadata.heartMonitoring,
            "随活动状态调整测量频率") { viewModel.selectHeartMode(true) }
        SettingChoice("实时", metadata.continuousHrEnabled && metadata.smartHeartRate != true,
            metadata.heartMonitoring, "提高测量频率，会增加耗电") { viewModel.selectHeartMode(false) }
        SettingDivider()
        SettingsLabel("心率提醒")
        SettingLink("心率过高提醒", thresholdLabel(metadata.heartHighAlert), enabled = metadata.heartHighAlert != null) { editing = true }
        SettingDivider()
        SettingLink("心率过低提醒", thresholdLabel(metadata.heartLowAlert), enabled = metadata.heartLowAlert != null) { editing = false }
    }
    val high = editing
    if (high != null) {
        val current = if (high) metadata.heartHighAlert else metadata.heartLowAlert
        val supported = if (high) (100..150 step 10).toList() else (40..60 step 5).toList()
        val limits = (listOf(0) + supported + listOfNotNull(current)).distinct().sorted().filter { value ->
            value == 0 || if (high) value > (metadata.heartLowAlert ?: 0)
            else metadata.heartHighAlert?.takeIf { it > 0 }?.let { value < it } ?: true
        }
        var limit by remember(high, current) { mutableStateOf(current ?: 0) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (high) "心率过高提醒" else "心率过低提醒") },
            text = {
                Column(Modifier.padding(bottom = 4.dp)) {
                    for (value in limits) SettingChoice(thresholdLabel(value), limit == value) { limit = value }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.setHeartRateAlert(high, limit); editing = null }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } }
        )
    }
}

private fun thresholdLabel(value: Int?): String = when (value) {
    null -> "待读取"
    0 -> "关闭"
    else -> "$value 次/分"
}

@Composable
internal fun SystemNotificationAccess() {
    val context = LocalContext.current
    SettingLink("系统通知访问") {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
}

@Composable
internal fun NotificationSettings(metadata: DeviceMetadataUiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val apps by produceState<List<Pair<String, String>>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val manager = context.packageManager
            val collator = Collator.getInstance()
            manager.queryIntentActivities(launch, 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { it.activityInfo.packageName to it.loadLabel(manager).toString() }
                .sortedWith { a, b -> collator.compare(a.second, b.second) }
        }
    }
    val packages = apps.orEmpty()
    val orderedApps = remember(packages, metadata.notifAllowedPackages, metadata.notifAllowAllApps) {
        if (metadata.notifAllowAllApps) packages
        else packages.sortedByDescending { it.first in metadata.notifAllowedPackages }
    }
    val enabled = metadata.notifForwardEnabled
    SettingsPanel {
        LazyColumn {
            item { NotificationControls(metadata, viewModel) }
            if (packages.isEmpty()) {
                item {
                    Text(if (apps == null) "正在读取应用…" else "暂无可列出的应用",
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(orderedApps, key = { it.first }) { (pkg, title) ->
                SettingToggle(title, metadata.notifAllowAllApps || pkg in metadata.notifAllowedPackages, enabled) { allowed ->
                    viewModel.updateNotificationPrefs { settings ->
                        val previous = if (settings.notifAllowAllApps) {
                            settings.notifAllowedPackages + packages.map { it.first }
                        } else settings.notifAllowedPackages
                        settings.copy(notifAllowAllApps = false, notifAllowedPackages = if (allowed) previous + pkg else previous - pkg)
                    }
                }
                SettingDivider()
            }
        }
    }
}

@Composable
private fun NotificationControls(metadata: DeviceMetadataUiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val callCorePermissions = remember {
        arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ANSWER_PHONE_CALLS
        )
    }
    fun checkGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    var hasPhoneState by remember(context) { mutableStateOf(checkGranted(Manifest.permission.READ_PHONE_STATE)) }
    var hasCallLog by remember(context) { mutableStateOf(checkGranted(Manifest.permission.READ_CALL_LOG)) }
    var hasContacts by remember(context) { mutableStateOf(checkGranted(Manifest.permission.READ_CONTACTS)) }
    var hasAnswerCalls by remember(context) { mutableStateOf(checkGranted(Manifest.permission.ANSWER_PHONE_CALLS)) }
    var hasSendSms by remember(context) { mutableStateOf(checkGranted(Manifest.permission.SEND_SMS)) }

    fun refreshCallPermissions() {
        hasPhoneState = checkGranted(Manifest.permission.READ_PHONE_STATE)
        hasCallLog = checkGranted(Manifest.permission.READ_CALL_LOG)
        hasContacts = checkGranted(Manifest.permission.READ_CONTACTS)
        hasAnswerCalls = checkGranted(Manifest.permission.ANSWER_PHONE_CALLS)
        hasSendSms = checkGranted(Manifest.permission.SEND_SMS)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshCallPermissions()
                viewModel.onIncomingCallPermissionUpdated()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingEnableCall by remember { mutableStateOf(false) }
    val callPermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshCallPermissions()
        viewModel.onIncomingCallPermissionUpdated()
        if (hasPhoneState) {
            if (pendingEnableCall) viewModel.setIncomingCallEnabled(true)
        } else if (pendingEnableCall) {
            viewModel.onIncomingCallPermissionDenied()
        }
        pendingEnableCall = false
    }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasSendSms = granted
        viewModel.onIncomingCallPermissionUpdated()
    }

    val missingCallPerms = buildList {
        if (!hasPhoneState) add("电话状态")
        if (!hasCallLog) add("通话记录（显示来电号码）")
        if (!hasContacts) add("通讯录（显示联系人姓名）")
        if (!hasAnswerCalls) add("挂断通话")
    }

    val enabled = metadata.notifForwardEnabled
    Column {
        SettingsLabel("来电")
        SettingToggle(
            title = "来电提醒",
            checked = metadata.incomingCallEnabled,
            subtitle = "手环震动显示来电联系人，支持手环挂断、静音与快捷短信回复"
        ) { checked ->
            if (!checked) {
                viewModel.setIncomingCallEnabled(false)
            } else {
                refreshCallPermissions()
                val missing = callCorePermissions.filterNot(::checkGranted)
                if (missing.isEmpty()) {
                    viewModel.setIncomingCallEnabled(true)
                } else {
                    pendingEnableCall = true
                    callPermissionsLauncher.launch(missing.toTypedArray())
                }
            }
        }
        if (metadata.incomingCallEnabled && missingCallPerms.isNotEmpty()) {
            SettingLink(
                title = "补充来电显示与挂断权限",
                detail = "去授权",
                subtitle = "缺少：${missingCallPerms.joinToString("、")}"
            ) {
                val missing = callCorePermissions.filterNot(::checkGranted)
                if (missing.isNotEmpty()) {
                    pendingEnableCall = false
                    callPermissionsLauncher.launch(missing.toTypedArray())
                } else {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                    )
                }
            }
        }
        if (metadata.incomingCallEnabled && !hasSendSms) {
            SettingLink(
                title = "授权手环快捷短信回复（可选）",
                detail = "去授权",
                subtitle = "允许在手环拒接来电时发送快捷回复短信"
            ) {
                smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
            }
        }
        SettingDivider()
        SettingToggle("消息通知", enabled) { checked ->
            viewModel.updateNotificationPrefs { it.copy(notifForwardEnabled = checked) }
        }
        SystemNotificationAccess()
        SettingDivider()
        SettingToggle("通知振动", metadata.notifVibrate, enabled) { checked ->
            viewModel.updateNotificationPrefs { it.copy(notifVibrate = checked) }
        }
        SettingDivider()
        SettingsLabel("转发时机")
        Column(Modifier.selectableGroup()) {
            SettingChoice("始终转发", !metadata.notifOnlyWhenLocked, enabled) {
                viewModel.updateNotificationPrefs { it.copy(notifOnlyWhenLocked = false) }
            }
            SettingChoice("仅锁屏时转发", metadata.notifOnlyWhenLocked, enabled) {
                viewModel.updateNotificationPrefs { it.copy(notifOnlyWhenLocked = true) }
            }
        }
        SettingDivider()
        SettingToggle("转发全部应用的通知", metadata.notifAllowAllApps, enabled) { checked ->
            viewModel.updateNotificationPrefs { it.copy(notifAllowAllApps = checked) }
        }
        SettingDivider()
        SettingsLabel("应用")
    }
}

@Composable
internal fun DeviceAlarmSettings(viewModel: MainViewModel) {
    val alarms by viewModel.deviceAlarms.collectAsState()
    val busy by viewModel.alarmBusy.collectAsState()
    var editing by remember { mutableStateOf<BandAlarm?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmingEmpty by remember { mutableStateOf(false) }
    var confirmedEmpty by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.refreshAlarms() }

    SettingsPanel {
        SettingsLabel("事务闹钟")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        when (val current = alarms) {
            AlarmListRead.Unavailable -> {
                if (!busy) Text("尚未读到手环闹钟列表", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                SettingLink("读取手环闹钟", enabled = !busy, onClick = viewModel::refreshAlarms)
            }
            AlarmListRead.EmptyUnconfirmed -> {
                Text("请先在手环上确认事务闹钟列表为空。", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                SettingLink("添加首个闹钟", enabled = !busy) { confirmingEmpty = true }
                SettingDivider()
                SettingLink("重新读取", enabled = !busy, onClick = viewModel::refreshAlarms)
            }
            is AlarmListRead.Entries -> {
                for (alarm in current.alarms.sortedWith(compareBy(BandAlarm::hour, BandAlarm::minute))) {
                    val time = String.format(Locale.ROOT, "%02d:%02d", alarm.hour, alarm.minute)
                    SettingLink(time, alarm.enabled.settingStatus(), enabled = !busy,
                        subtitle = alarm.name.ifEmpty { repeatLabel(alarm.repeatMask) }) { editing = alarm }
                    SettingDivider()
                }
                SettingLink("添加闹钟", enabled = !busy && current.alarms.size < AlarmProtocol.LIMIT) {
                    confirmedEmpty = false
                    adding = true
                }
                SettingDivider()
                SettingLink("重新读取", enabled = !busy, onClick = viewModel::refreshAlarms)
            }
        }
    }
    if (confirmingEmpty) {
        AlertDialog(
            onDismissRequest = { confirmingEmpty = false },
            title = { Text("手环上没有事务闹钟？") },
            text = { Text("保存会写入整份事务闹钟列表。请先在手环上确认列表为空。") },
            confirmButton = { TextButton(onClick = {
                confirmedEmpty = true
                confirmingEmpty = false
                adding = true
            }) { Text("已确认，继续添加") } },
            dismissButton = { TextButton(onClick = { confirmingEmpty = false }) { Text("取消") } }
        )
    }
    if (editing != null || adding) {
        val previous = editing
        AlarmDialog(
            previous, busy,
            dismiss = { editing = null; adding = false },
            save = { updated ->
                viewModel.changeAlarm(previous, updated, confirmedEmpty) {
                    editing = null
                    adding = false
                }
            },
            delete = {
                viewModel.changeAlarm(previous, null, confirmedEmpty = false) { editing = null }
            }
        )
    }
}

private val weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

private fun repeatLabel(mask: Int): String =
    weekdays.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.joinToString("、").ifEmpty { "仅一次" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmDialog(previous: BandAlarm?, busy: Boolean, dismiss: () -> Unit, save: (BandAlarm) -> Unit, delete: () -> Unit) {
    var hour by remember(previous) { mutableStateOf((previous?.hour ?: 7).toString().padStart(2, '0')) }
    var minute by remember(previous) { mutableStateOf((previous?.minute ?: 0).toString().padStart(2, '0')) }
    var name by remember(previous) { mutableStateOf(previous?.name.orEmpty()) }
    var enabled by remember(previous) { mutableStateOf(previous?.enabled ?: true) }
    var repeat by remember(previous) { mutableStateOf(previous?.repeatMask ?: 0) }
    var confirmDelete by remember { mutableStateOf(false) }
    val hh = hour.toIntOrNull()?.takeIf { it in 0..23 }
    val mm = minute.toIntOrNull()?.takeIf { it in 0..59 }
    val validName = name == previous?.name || name.encodeToByteArray().size <= 24
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (previous == null) "添加闹钟" else "编辑闹钟") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(hour, { hour = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f),
                        label = { Text("小时") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(minute, { minute = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f),
                        label = { Text("分钟") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(name, { name = it }, label = { Text("备注") }, singleLine = true, isError = !validName)
                SettingToggle("启用闹钟", enabled) { enabled = it }
                Text("重复", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((i, day) in weekdays.withIndex()) {
                        val bit = 1 shl i
                        FilterChip(selected = repeat and bit != 0, onClick = { repeat = repeat xor bit }, label = { Text(day) })
                    }
                }
                if (previous != null) TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("删除闹钟") }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && hh != null && mm != null && validName, onClick = {
                if (hh != null && mm != null) save(BandAlarm(previous?.id ?: 0, hh, mm, enabled, repeat, name))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("取消") } }
    )
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("删除这个闹钟？") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; delete() }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
    }
}
