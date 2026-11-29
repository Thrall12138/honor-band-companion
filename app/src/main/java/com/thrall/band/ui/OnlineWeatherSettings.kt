package com.thrall.band.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.weather.QWeatherAuth
import kotlin.math.roundToInt

@Composable
internal fun OnlineWeatherSettings(metadata: DeviceMetadataUiState, viewModel: MainViewModel, openManual: () -> Unit) {
    val config by viewModel.weatherSettings.collectAsState()
    val online by viewModel.onlineWeather.collectAsState()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var editing by remember { mutableStateOf(false) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.checkWeatherAfterLocationPermission()
    }
    fun requestLocationIfNeeded() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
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
        SettingDivider()
        SettingLink(
            if (online.busy) "正在更新天气" else "立即更新",
            enabled = metadata.weatherPushEnabled && !online.busy
        ) {
            if (config.usePhoneLocation) requestLocationIfNeeded()
            viewModel.updateOnlineWeather()
        }
        SettingDivider()
        SettingChoice("°C", !metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(false) }
        SettingChoice("°F", metadata.weatherFahrenheit, metadata.weatherPushEnabled) { viewModel.setTemperatureUnit(true) }
        SettingDivider()
        SettingLink("填写并推送天气", enabled = metadata.weatherPushEnabled, onClick = openManual)
    }
    val weather = online.observation
    if (weather != null) {
        val temperature = if (metadata.weatherFahrenheit) (weather.celsius * 1.8 + 32).roundToInt() else weather.celsius
        val unit = if (metadata.weatherFahrenheit) "°F" else "°C"
        Text("${online.city.orEmpty()}  $temperature$unit", style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { uriHandler.openUri("https://www.qweather.com") }) { Text("天气服务由和风天气提供") }
        weather.airAttributions.distinct().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    online.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

    if (editing) {
        var host by remember(config) { mutableStateOf(config.host) }
        var auth by remember(config) { mutableStateOf(config.auth) }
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
                    SettingChoice("API Key", auth == QWeatherAuth.API_KEY, true) { auth = QWeatherAuth.API_KEY }
                    SettingChoice("JWT Token", auth == QWeatherAuth.JWT, true) { auth = QWeatherAuth.JWT }
                    OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(),
                        label = { Text(if (auth == QWeatherAuth.JWT) "JWT Token" else "API Key") },
                        placeholder = { if (config.hasCredential && config.auth == auth) Text("已保存，留空继续使用") },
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
                    viewModel.saveOnlineWeather(host, auth, city, useLocation, secret, station) { result ->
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
