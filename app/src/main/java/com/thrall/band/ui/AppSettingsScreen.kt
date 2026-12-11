package com.thrall.band.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thrall.band.data.AppAppearance
import com.thrall.band.data.ColorStandard
import com.thrall.band.data.ColorStyle
import com.thrall.band.ui.theme.monetScheme
import com.thrall.band.ui.theme.wallpaperThemeSeed

private enum class AppearanceOption { SEED, STYLE, STANDARD }

private val themeSeeds: List<Pair<String, Int?>> = listOf(
    "跟随系统壁纸" to null,
    "蓝色" to 0xff3568c0.toInt(),
    "青绿" to 0xff007c72.toInt(),
    "紫色" to 0xff7752a1.toInt(),
    "橙色" to 0xffad4d20.toInt(),
    "玫红" to 0xffa33767.toInt()
)

@Composable
internal fun AppSettingsScreen(
    appearance: AppAppearance,
    viewModel: MainViewModel,
    onOpenPermissionGuide: () -> Unit = {}
) {
    val restoring by viewModel.restoringBackup.collectAsState()
    val permissions = rememberPermissionSnapshot(
        onBluetoothBecameGranted = viewModel::onBluetoothPermissionGranted,
        onLocationBecameGranted = viewModel::checkWeatherAfterLocationPermission,
        onIncomingCallBecameGranted = viewModel::onIncomingCallGrantedFromGuide,
        onCalendarBecameGranted = viewModel::syncCalendarAfterPermission
    )
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(viewModel::exportHealthBackupJson)
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        it?.let(viewModel::exportDailySummaryCsv)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(viewModel::restoreHealthBackup)
    }
    var option by rememberSaveable { mutableStateOf<AppearanceOption?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SettingsPanel {
            SettingsLabel("主题设置")
            SettingLink("主题色") {
                option = AppearanceOption.SEED
            }
            SettingDivider()
            SettingLink("色彩风格", appearance.style.label) { option = AppearanceOption.STYLE }
            SettingDivider()
            SettingLink("色彩标准", appearance.standard.label) { option = AppearanceOption.STANDARD }
            SettingDivider()
            SettingToggle("预测性返回手势", appearance.predictiveBack) { enabled ->
                viewModel.updateAppearance { it.copy(predictiveBack = enabled) }
            }
        }
        SettingsPanel {
            SettingsLabel("权限与连接保障")
            SettingLink(
                "权限设置与引导",
                detail = "已开启 ${permissions.grantedCount}/${permissions.totalCount}",
                subtitle = "蓝牙连接、通知使用权、后台保活、来电提醒、日历与天气定位权限",
                onClick = onOpenPermissionGuide
            )
        }
        SettingsPanel {
            SettingsLabel("备份与恢复")
            SettingLink("导出健康数据备份", detail = "JSON", enabled = !restoring) {
                json.launch("huan-health-backup.json")
            }
            SettingDivider()
            SettingLink("导出每日汇总", detail = "CSV", enabled = !restoring) {
                csv.launch("huan-daily-summary.csv")
            }
            SettingDivider()
            SettingLink(
                if (restoring) "正在恢复" else "从备份恢复",
                subtitle = "选择导出的 JSON 或 CSV，补入缺失记录",
                enabled = !restoring
            ) { restore.launch(arrayOf("*/*")) }
        }
    }

    val activeOption = option ?: return
    val title = when (activeOption) {
        AppearanceOption.SEED -> "主题色"
        AppearanceOption.STYLE -> "色彩风格"
        AppearanceOption.STANDARD -> "色彩标准"
    }
    AlertDialog(
        onDismissRequest = { option = null },
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                when (activeOption) {
                    AppearanceOption.SEED -> ThemeColorChoices(appearance) { seed ->
                        viewModel.updateAppearance { it.copy(seed = seed) }
                        option = null
                    }
                    AppearanceOption.STYLE -> ColorStyle.entries.forEach { style ->
                        SettingChoice(style.label, appearance.style == style) {
                            viewModel.updateAppearance { it.copy(style = style) }
                            option = null
                        }
                    }
                    AppearanceOption.STANDARD -> ColorStandard.entries.forEach { standard ->
                        SettingChoice(standard.label, appearance.standard == standard) {
                            viewModel.updateAppearance { it.copy(standard = standard) }
                            option = null
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { option = null }) { Text("关闭") } }
    )
}

@Composable
private fun ThemeColorChoices(appearance: AppAppearance, onSelect: (Int?) -> Unit) {
    val context = LocalContext.current
    val wallpaperSeed = wallpaperThemeSeed(context)
    val dark = isSystemInDarkTheme()
    val appColors = MaterialTheme.colorScheme

    themeSeeds.chunked(3).forEach { row ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            row.forEach { (name, seed) ->
                val colors = remember(seed, wallpaperSeed, appearance.style, appearance.standard, dark) {
                    monetScheme(seed ?: wallpaperSeed, appearance.style, appearance.standard, dark)
                }
                val selected = appearance.seed == seed
                Box(
                    Modifier.size(64.dp).clip(CircleShape)
                        .selectable(selected, role = Role.RadioButton, onClick = { onSelect(seed) })
                        .semantics { contentDescription = name }
                        .border(BorderStroke(
                            if (selected) 2.dp else 1.dp,
                            if (selected) appColors.primary else appColors.outlineVariant
                        ), CircleShape)
                        .padding(5.dp)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(1f).background(Color(colors.primary)))
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            Box(Modifier.weight(1f).fillMaxSize().background(Color(colors.secondaryContainer)))
                            Box(Modifier.weight(1f).fillMaxSize().background(Color(colors.tertiaryContainer)))
                        }
                    }
                    if (selected || seed == null) {
                        Icon(
                            if (selected) Icons.Rounded.Check else Icons.Rounded.Wallpaper,
                            contentDescription = null,
                            tint = Color(colors.onPrimary),
                            modifier = Modifier.size(26.dp)
                                .background(Color(colors.primary), CircleShape).padding(4.dp)
                        )
                    }
                }
            }
        }
    }
}
