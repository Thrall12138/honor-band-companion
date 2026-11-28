package com.thrall.band.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thrall.band.data.AppAppearance
import com.thrall.band.data.ColorStandard
import com.thrall.band.data.ColorStyle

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
internal fun AppSettingsScreen(appearance: AppAppearance, viewModel: MainViewModel) {
    val restoring by viewModel.restoringBackup.collectAsState()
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
            SettingLink("莫奈主题色", themeSeeds.firstOrNull { it.second == appearance.seed }?.first) {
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
        AppearanceOption.SEED -> "莫奈主题色"
        AppearanceOption.STYLE -> "色彩风格"
        AppearanceOption.STANDARD -> "色彩标准"
    }
    AlertDialog(
        onDismissRequest = { option = null },
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                when (activeOption) {
                    AppearanceOption.SEED -> themeSeeds.forEach { (name, color) ->
                        SettingChoice(name, appearance.seed == color) {
                            viewModel.updateAppearance { it.copy(seed = color) }
                            option = null
                        }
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
