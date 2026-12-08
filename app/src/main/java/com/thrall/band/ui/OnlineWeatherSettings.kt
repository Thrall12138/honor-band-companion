package com.thrall.band.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.thrall.band.data.DeviceMetadataUiState
import kotlin.math.roundToInt

private fun readWeatherLocationState(context: Context): Pair<Boolean, Boolean> {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val background = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    return fine to background
}

@Composable
internal fun OnlineWeatherSettings(metadata: DeviceMetadataUiState, viewModel: MainViewModel, openGuide: () -> Unit) {
    val config by viewModel.weatherSettings.collectAsState()
    val online by viewModel.onlineWeather.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var editing by remember { mutableStateOf(false) }
    var locationPermissions by remember(context) { mutableStateOf(readWeatherLocationState(context)) }
    val hasFineLocation = locationPermissions.first
    val hasBackgroundLocation = locationPermissions.second

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val previousReady = locationPermissions.first && locationPermissions.second
                val latest = readWeatherLocationState(context)
                locationPermissions = latest
                if (!previousReady && latest.first && latest.second) {
                    viewModel.checkWeatherAfterLocationPermission()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val latest = readWeatherLocationState(context).let { it.first to (it.second || granted) }
        locationPermissions = latest
        if (latest.first && latest.second) {
            viewModel.checkWeatherAfterLocationPermission()
        }
    }
    val finePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val latest = readWeatherLocationState(context)
        locationPermissions = latest
        if (latest.first && !latest.second) {
            backgroundPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else if (latest.first && latest.second) {
            viewModel.checkWeatherAfterLocationPermission()
        }
    }
    fun requestLocationIfNeeded() {
        val (fine, background) = readWeatherLocationState(context)
        locationPermissions = fine to background
        if (!fine) {
            finePermission.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        } else if (!background) {
            backgroundPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
    SettingsPanel {
        SettingToggle("天气推送", metadata.weatherPushEnabled, onChange = { enabled ->
            viewModel.setWeatherPushEnabled(enabled)
            if (enabled && config.usePhoneLocation) requestLocationIfNeeded()
        })
        SettingDivider()
        SettingLink("和风天气设置", if (config.hasCredential) if (config.usePhoneLocation) "手机位置" else config.city else "待配置") {
            editing = true
        }
        if (metadata.weatherPushEnabled && config.usePhoneLocation && !(hasFineLocation && hasBackgroundLocation)) {
            SettingDivider()
            SettingLink(
                title = if (!hasFineLocation) "授权精确位置权限" else "开启「始终允许」后台定位",
                subtitle = if (!hasFineLocation) {
                    "天气定位要求开启精确位置并始终允许后台访问"
                } else {
                    "请在系统定位设置中选择「始终允许」，以便后台更新天气"
                },
                onClick = ::requestLocationIfNeeded
            )
        }
        SettingDivider()
        SettingLink(
            if (online.busy) "正在更新天气" else "立即更新",
            enabled = metadata.weatherPushEnabled && config.hasCredential && !online.busy
        ) {
            if (config.usePhoneLocation) requestLocationIfNeeded()
            viewModel.updateOnlineWeather()
        }
        if (metadata.weatherPushEnabled && (online.city != null || online.message != null)) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val temperature = online.observation?.celsius?.let {
                    if (metadata.weatherFahrenheit) "${(it * 1.8 + 32).roundToInt()} °F" else "$it °C"
                }
                online.city?.let { city ->
                    Text(listOfNotNull(city, temperature).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                }
                online.message?.let { message ->
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = if (online.warning) {
                        MaterialTheme.colorScheme.error
                    } else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SettingDivider()
        SettingChoice("°C", !metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(false) }
        SettingChoice("°F", metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(true) }
        SettingDivider()
        SettingLink("和风天气配置教程", onClick = openGuide)
    }

    if (editing) {
        var host by remember(config) { mutableStateOf(config.host) }
        var city by remember(config) { mutableStateOf(config.city) }
        var station by remember(config) { mutableStateOf(config.tideStation) }
        var useLocation by remember(config) { mutableStateOf(config.usePhoneLocation) }
        var secret by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!saving) editing = false },
            title = { Text("和风天气设置") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("API Host") },
                        placeholder = { Text("项目专属域名") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(),
                        label = { Text("API Key") },
                        placeholder = { if (config.hasCredential) Text("已保存，留空继续使用") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    SettingToggle("使用手机位置", useLocation, onChange = { useLocation = it })
                    if (!useLocation) OutlinedTextField(city, { city = it }, Modifier.fillMaxWidth(),
                        label = { Text("城市名称或 Location ID") }, singleLine = true)
                    OutlinedTextField(station, { station = it }, Modifier.fillMaxWidth(),
                        label = { Text("潮汐站 Location ID（选填）") }, singleLine = true)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    viewModel.saveOnlineWeather(host, city, useLocation, secret, station) { result ->
                        saving = false
                        error = result
                        if (result == null) {
                            secret = ""
                            editing = false
                            if (useLocation && metadata.weatherPushEnabled) requestLocationIfNeeded()
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { editing = false }) { Text("取消") } }
        )
    }
}

@Composable
internal fun QWeatherSetupGuide() {
    val uriHandler = LocalUriHandler.current
    DetailCard("申请 API Key") {
        Text("登录和风天气控制台，在「项目管理」创建或打开项目。在项目的「凭据设置」点击创建凭据，选择 API KEY，填写名称并创建。")
        Text("在控制台「设置」找到你的 API Host，并复制刚创建的 API Key。")
        TextButton(onClick = { uriHandler.openUri("https://id.qweather.com/") }) { Text("打开和风天气控制台") }
    }
    DetailCard("允许天气接口") {
        Text("在项目凭据的「API 限制」中选择「指定 API」，勾选 GeoAPI、空气质量、时光机、天气预报。")
        Text("使用潮汐推送时，另外勾选「海洋」。")
        TextButton(onClick = { uriHandler.openUri("https://dev.qweather.com/docs/best-practices/security-guidelines/#设置api限制") }) {
            Text("查看和风 API 限制说明")
        }
    }
    DetailCard("在「环」中填写") {
        Text("返回「天气推送 → 和风天气设置」，填写 API Host 和 API Key。选择手机位置或输入城市名称，保存后开启天气推送。")
        TextButton(onClick = { uriHandler.openUri("https://www.qweather.com/") }) { Text("天气服务由和风天气提供") }
    }
}
