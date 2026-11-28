package com.thrall.band.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.thrall.band.BandCompanionApp
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.MediaPlaybackSnapshot
import com.thrall.band.ble.WeatherDraft
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.ble.protocol.MagicWfInfoParsed
import com.thrall.band.ble.protocol.UploadProgress
import com.thrall.band.ble.protocol.WatchFaceItemParsed
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.HealthDay
import com.thrall.band.data.WatchFaceProjectEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.watchface.MagicWfBinaryCompiler
import com.thrall.band.watchface.MagicWfProjectSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BandCompanionApp
    private val repository = app.repository
    private val watchFaceProjectAssets = Mutex()
    private val watchFaceRefresh = Mutex()

    val connectionState: StateFlow<ConnectionState> = repository.connectionState
    val metadataState: StateFlow<DeviceMetadataUiState> = repository.metadataState
    val uploadProgress: StateFlow<UploadProgress> = repository.uploadProgress
    val isFindPhoneRinging: StateFlow<Boolean> = repository.isFindPhoneRinging

    private val _selectedHistoryDate = MutableStateFlow(LocalDate.now())
    val selectedHistoryDate: StateFlow<LocalDate> = _selectedHistoryDate.asStateFlow()

    internal val selectedDay: StateFlow<HealthDay> = _selectedHistoryDate
        .flatMapLatest(repository::observeHealthDay)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthDay(_selectedHistoryDate.value))

    private val _selectedWorkoutId = MutableStateFlow<Int?>(null)
    val selectedWorkoutId: StateFlow<Int?> = _selectedWorkoutId.asStateFlow()

    private val activeWorkoutId = combine(_selectedWorkoutId, selectedDay, selectedHistoryDate) { selectedId, day, date ->
        val workouts = day.takeIf { it.date == date }?.workouts.orEmpty()
        workouts.firstOrNull { it.recordId == selectedId }?.recordId ?: workouts.firstOrNull()?.recordId
    }.distinctUntilChanged()

    val selectedWorkoutPoints: StateFlow<List<WorkoutDetailPointEntity>> = activeWorkoutId
        .flatMapLatest { recordId ->
            if (recordId == null) flowOf(emptyList())
            else repository.observeWorkoutDetailPoints(recordId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val selectedWorkoutPaces: StateFlow<List<WorkoutPaceEntity>> = activeWorkoutId
        .flatMapLatest { recordId ->
            if (recordId == null) flowOf(emptyList())
            else repository.observeWorkoutPaces(recordId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val watchFaceProjects: StateFlow<List<WatchFaceProjectEntity>> = repository.observeWatchFaceProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _installedWatchFaces = MutableStateFlow<List<WatchFaceItemParsed>>(emptyList())
    val installedWatchFaces: StateFlow<List<WatchFaceItemParsed>> = _installedWatchFaces.asStateFlow()

    private val _magicWfSlots = MutableStateFlow<MagicWfInfoParsed?>(null)
    val magicWfSlots: StateFlow<MagicWfInfoParsed?> = _magicWfSlots.asStateFlow()

    private val _isDeployingWatchFace = MutableStateFlow(false)
    val isDeployingWatchFace: StateFlow<Boolean> = _isDeployingWatchFace.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _lastTestNotifId = MutableStateFlow<Int?>(null)
    val lastTestNotifId: StateFlow<Int?> = _lastTestNotifId.asStateFlow()

    fun syncNow() {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            _actionMessage.value = "正在同步手环数据…"
            val report = repository.syncAll()
            _isSyncing.value = false
            _actionMessage.value = if (report.ok) "数据已同步至本地数据库" else "同步未就绪 (${report.summaryMarker})"
        }
    }

    fun selectHistoryDate(date: LocalDate) {
        val selected = minOf(date, LocalDate.now())
        if (_selectedHistoryDate.value == selected) return
        _selectedWorkoutId.value = null
        _selectedHistoryDate.value = selected
    }

    fun shiftHistoryDay(deltaDays: Long) {
        selectHistoryDate(selectedHistoryDate.value.plusDays(deltaDays))
    }

    fun selectWorkout(recordId: Int?) {
        _selectedWorkoutId.value = recordId
    }

    fun refreshSelectedWorkoutDetail(recordId: Int) {
        viewModelScope.launch {
            _actionMessage.value = "正在刷新锻炼详情…"
            val ok = repository.syncWorkoutDetail(recordId)
            _actionMessage.value = if (ok) "已完成锻炼详情刷新" else "刷新锻炼详情失败，请检查蓝牙连接"
        }
    }

    fun syncTime() {
        viewModelScope.launch {
            val ok = repository.syncTimeNow()
            _actionMessage.value = if (ok) "时间与时区已校准" else "校时失败，请检查蓝牙连接"
        }
    }

    private val _findBandBusy = MutableStateFlow(false)
    internal val findBandBusy = _findBandBusy.asStateFlow()

    fun findBand(ring: Boolean) {
        if (!_findBandBusy.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val ok = repository.findBand(ring)
                _actionMessage.value = when {
                    !ok -> "手环未确认查找指令"
                    ring -> "手环已接收查找指令"
                    else -> "手环已确认停止查找"
                }
            } finally {
                _findBandBusy.value = false
            }
        }
    }

    fun stopFindPhoneRing() {
        viewModelScope.launch {
            val acknowledged = repository.stopFindPhoneRing()
            _actionMessage.value = if (acknowledged) "已停止手机响铃" else "已停止手机响铃，手环未确认"
        }
    }

    fun refreshHardwareSwitches() {
        viewModelScope.launch {
            val ok = repository.refreshHardwareSwitches()
            if (!ok) _actionMessage.value = "无法读取手环开关状态"
        }
    }

    fun setScreenAutoLight(enabled: Boolean) {
        viewModelScope.launch {
            val ok = repository.setScreenAutoLight(enabled)
            _actionMessage.value = when {
                !ok -> "抬腕亮屏设置失败"
                enabled -> "已开启抬腕亮屏"
                else -> "已关闭抬腕亮屏"
            }
        }
    }

    fun setActivityRemind(enabled: Boolean) = setHealthSwitch("久坐提醒", enabled, repository::setActivityRemind)

    fun setContinuousHeartRate(enabled: Boolean) =
        setHealthSwitch("连续心率监测", enabled, repository::setContinuousHeartRate)

    fun setContinuousBloodOxygen(enabled: Boolean) =
        setHealthSwitch("血氧自动监测", enabled, repository::setContinuousBloodOxygen)

    fun setSciSleep(enabled: Boolean) = setHealthSwitch("科学睡眠监测", enabled, repository::setSciSleep)

    fun setHrvAutoDetect(enabled: Boolean) = setHealthSwitch("HRV 自动检测", enabled, repository::setHrvAutoDetect)

    fun setDoNotDisturb(enabled: Boolean) = setHealthSwitch("手环勿扰模式", enabled, repository::setDoNotDisturb)

    fun setDisconnectReminder(enabled: Boolean) = setHealthSwitch("蓝牙断开提醒", enabled, repository::setDisconnectReminder)

    fun setStressMonitoring(enabled: Boolean) = setHealthSwitch("压力自动检测", enabled, repository::setStressMonitoring)

    fun setScheduleEnabled(enabled: Boolean) = setHealthSwitch("手环日程", enabled, repository::setScheduleEnabled)

    fun setHeartMonitoring(enabled: Boolean) {
        val settings = metadataState.value
        val smart = settings.smartHeartRate == true || !settings.continuousHrEnabled
        setHealthSwitch("连续测量心率", enabled) { repository.setHeartRateMode(smart, it) }
    }

    fun selectHeartMode(smart: Boolean) {
        viewModelScope.launch {
            val ok = repository.setHeartRateMode(smart)
            _actionMessage.value = if (ok) "已更新心率测量方式" else "手环未确认心率测量方式"
        }
    }

    fun setHeartRateAlert(high: Boolean, limit: Int) {
        viewModelScope.launch {
            val ok = repository.setHeartRateAlert(high, limit)
            _actionMessage.value = if (ok) "已更新心率提醒" else "手环未确认心率提醒"
        }
    }

    fun setWeatherPushEnabled(enabled: Boolean) {
        repository.preferences.update { it.copy(weatherPushEnabled = enabled) }
    }

    fun setTemperatureUnit(fahrenheit: Boolean) {
        viewModelScope.launch {
            val ok = repository.setTemperatureUnit(fahrenheit)
            _actionMessage.value = if (ok) "已更新气温单位" else "手环未确认气温单位"
        }
    }

    private val _deviceAlarms = MutableStateFlow<AlarmListRead>(AlarmListRead.Unavailable)
    internal val deviceAlarms = _deviceAlarms.asStateFlow()
    private val _alarmBusy = MutableStateFlow(false)
    internal val alarmBusy = _alarmBusy.asStateFlow()

    fun refreshAlarms() = updateAlarmList {
        _deviceAlarms.value = repository.readAlarms()
    }

    internal fun changeAlarm(original: BandAlarm?, updated: BandAlarm?, confirmedEmpty: Boolean, onSaved: () -> Unit) =
        updateAlarmList {
            val result = repository.changeAlarm(original, updated, confirmedEmpty)
            _deviceAlarms.value = result.read
            _actionMessage.value = result.message
            if (result.saved) onSaved()
        }

    private fun updateAlarmList(operation: suspend () -> Unit) {
        if (!_alarmBusy.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                operation()
            } finally {
                _alarmBusy.value = false
            }
        }
    }

    private fun setHealthSwitch(label: String, enabled: Boolean, write: suspend (Boolean) -> Boolean) {
        viewModelScope.launch {
            _actionMessage.value = when {
                !write(enabled) -> "${label}设置失败"
                enabled -> "已开启$label"
                else -> "已关闭$label"
            }
        }
    }

    fun setTimeDisplayFormat(dateFormat: Int, use24Hour: Boolean) {
        viewModelScope.launch {
            val timeFormat = if (use24Hour) 2 else 1
            val ok = repository.setTimeDisplayFormat(dateFormat, timeFormat)
            _actionMessage.value = if (ok) "已更新手环日期与时间格式" else "日期与时间格式设置失败"
        }
    }

    fun updateNotificationPrefs(
        enabled: Boolean,
        vibrate: Boolean,
        allowAllApps: Boolean,
        allowedPackages: Set<String>
    ) {
        repository.preferences.update {
            it.copy(
                notifForwardEnabled = enabled,
                notifVibrate = vibrate,
                notifAllowAllApps = allowAllApps,
                notifAllowedPackages = allowedPackages
            )
        }
    }

    fun setMusicBridgeEnabled(enabled: Boolean) {
        repository.preferences.update { it.copy(musicBridgeEnabled = enabled) }
    }

    fun sendTestNotification() {
        viewModelScope.launch {
            val id = repository.sendTestNotification(metadataState.value.notifVibrate)
            if (id != null) {
                _lastTestNotifId.value = id
                _actionMessage.value = "已发送测试通知到表盘（可撤回）"
            } else {
                _actionMessage.value = "测试通知发送失败"
            }
        }
    }

    fun recallLastTestNotification() {
        viewModelScope.launch {
            val id = _lastTestNotifId.value ?: return@launch
            if (repository.recallTestNotification(id)) {
                _lastTestNotifId.compareAndSet(id, null)
                _actionMessage.value = "已从手环撤回测试通知"
            } else {
                _actionMessage.value = "测试通知撤回失败"
            }
        }
    }

    fun pushWeather(draft: WeatherDraft) {
        viewModelScope.launch {
            val ok = repository.pushWeather(draft)
            _actionMessage.value = if (ok) "天气实况已同步至手环" else "天气推送失败"
        }
    }

    fun pushCurrentOrDemoMusic() {
        viewModelScope.launch {
            val snapshot = app.dailyToolsBridge.readCurrentMediaSnapshot()
                ?: MediaPlaybackSnapshot("环 · 本地媒体", "蓝牙媒体控制已就绪", state = 3, maxVol = 15, curVol = 8)
            val ok = repository.pushMusicSnapshot(snapshot)
            _actionMessage.value = if (ok) "已同步媒体播放信息至手环" else "媒体播放信息推送失败"
        }
    }

    fun clearBandMusic() {
        viewModelScope.launch {
            val ok = repository.pushMusicSnapshot(MediaPlaybackSnapshot("", "", state = 1, maxVol = 15, curVol = 0))
            _actionMessage.value = if (ok) "已清除手环媒体播放信息" else "无法清除手环媒体播放信息"
        }
    }

    fun setPaused(paused: Boolean) {
        repository.setPaused(paused)
        _actionMessage.value = if (paused) "已暂停蓝牙接管，可正常使用荣耀运动健康" else "已恢复手环伴侣连接"
    }

    fun refreshWatchFaces() {
        viewModelScope.launch { refreshWatchFaceState() }
    }

    private suspend fun refreshWatchFaceState() = watchFaceRefresh.withLock {
        repository.refreshWatchFaceParams()
        _installedWatchFaces.value = repository.listInstalledWatchFaces()
        _magicWfSlots.value = repository.queryMagicWfSlots()
    }

    fun applyWatchFace(id: String, version: String) {
        viewModelScope.launch {
            val ok = repository.applyWatchFace(id, version)
            if (ok) _installedWatchFaces.value = repository.listInstalledWatchFaces()
            _actionMessage.value = if (ok) "表盘已切换" else "表盘切换失败"
        }
    }

    fun deleteWatchFace(id: String, version: String) {
        viewModelScope.launch {
            val ok = repository.deleteWatchFace(id, version)
            if (ok) _installedWatchFaces.value = repository.listInstalledWatchFaces()
            _actionMessage.value = if (ok) "手环表盘已删除" else "无法删除手环表盘"
        }
    }

    fun deleteMagicWfSlot(slotName: String) {
        viewModelScope.launch {
            val ok = repository.deleteMagicWfSlot(slotName)
            if (ok) _magicWfSlots.value = repository.queryMagicWfSlots()
            _actionMessage.value = if (ok) "相册槽位已删除" else "无法删除相册槽位"
        }
    }

    fun saveWatchFaceProject(spec: MagicWfProjectSpec) {
        viewModelScope.launch {
            try {
                watchFaceProjectAssets.withLock {
                    val rendered = withContext(Dispatchers.Default) { app.watchFaceRenderer.render(spec) }
                    repository.saveWatchFaceProject(spec, rendered.previewPath)
                }
                _actionMessage.value = "表盘方案已保存"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _actionMessage.value = "无法保存表盘方案，请检查表盘素材"
            }
        }
    }

    fun deleteWatchFaceProject(projectId: String) {
        viewModelScope.launch {
            try {
                watchFaceProjectAssets.withLock {
                    repository.deleteWatchFaceProject(projectId)
                    withContext(Dispatchers.IO) { app.watchFaceAssetStore.deleteProjectFiles(projectId) }
                }
                _actionMessage.value = "表盘方案已删除"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _actionMessage.value = "无法删除表盘方案或清理素材"
            }
        }
    }

    fun deployWatchFaceProject(spec: MagicWfProjectSpec) {
        viewModelScope.launch {
            if (!_isDeployingWatchFace.compareAndSet(expect = false, update = true)) return@launch
            _actionMessage.value = "正在生成表盘并准备上传…"
            try {
                val result = watchFaceProjectAssets.withLock {
                    val (previewPath, containerBytes) = withContext(Dispatchers.Default) {
                        val rendered = app.watchFaceRenderer.render(spec)
                        val container = MagicWfBinaryCompiler.compile(rendered.compiledAssets)
                        rendered.previewPath to container
                    }
                    repository.deployWatchFaceContainer(spec.projectId, spec, previewPath, containerBytes)
                }
                refreshWatchFaceState()
                _actionMessage.value = when {
                    !result.ok -> "表盘上传失败（${result.errorReason ?: "手环未确认上传"}）"
                    result.activatedPhotoHost -> "表盘已上传并启用"
                    else -> "表盘已上传，请在手环上切换到相册表盘"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _actionMessage.value = "无法部署表盘，请检查表盘素材和手环连接"
            } finally {
                _isDeployingWatchFace.value = false
            }
        }
    }

    fun importWatchFaceBackground(
        projectId: String,
        uri: Uri,
        widthPx: Int,
        heightPx: Int,
        onImported: (String?) -> Unit
    ) = importWatchFaceAsset(onImported) {
        app.watchFaceAssetStore.importImageFromUri(
            projectId, uri, "background.png", widthPx, heightPx, preserveAlpha = false
        )
    }

    fun importWatchFaceForeground(
        projectId: String,
        uri: Uri,
        widthPx: Int,
        heightPx: Int,
        onImported: (String?) -> Unit
    ) = importWatchFaceAsset(onImported) {
        app.watchFaceAssetStore.importImageFromUri(
            projectId, uri, "foreground.png", widthPx, heightPx, preserveAlpha = true
        )
    }

    fun importWatchFaceFont(projectId: String, uri: Uri, onImported: (String?) -> Unit) =
        importWatchFaceAsset(onImported) { app.watchFaceAssetStore.importFontFromUri(projectId, uri) }

    private fun importWatchFaceAsset(onImported: (String?) -> Unit, importAsset: () -> String?) {
        viewModelScope.launch {
            val path = try {
                watchFaceProjectAssets.withLock {
                    withContext(Dispatchers.IO) { importAsset() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            onImported(path)
        }
    }

    fun updateGoals(steps: Int, calories: Int, activeMinutes: Int) {
        repository.updateGoals(steps, calories, activeMinutes)
        _actionMessage.value = "目标已保存到本地"
    }

    fun syncGoalsToBand(stepGoal: Int, calorieGoal: Int, activeMinutesGoal: Int) {
        viewModelScope.launch {
            val ok = repository.syncGoalsToBand(stepGoal, calorieGoal, activeMinutesGoal)
            _actionMessage.value = if (ok) "目标已同步至手环" else "目标已保存到本地，手环同步失败"
        }
    }

    fun exportHealthBackupJson(uri: Uri) =
        exportHealthData(uri, "已导出完整 JSON 备份", repository::buildOfflineBackupJson)

    fun exportDailySummaryCsv(uri: Uri) =
        exportHealthData(uri, "已导出每日汇总 CSV", repository::buildDailySummaryCsv)

    private fun exportHealthData(uri: Uri, successMessage: String, build: suspend () -> String) {
        viewModelScope.launch {
            _actionMessage.value = try {
                withContext(Dispatchers.IO) {
                    val bytes = build().toByteArray(Charsets.UTF_8)
                    val stream = checkNotNull(app.contentResolver.openOutputStream(uri))
                    stream.use { it.write(bytes) }
                }
                successMessage
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "导出失败"
            }
        }
    }

    fun clearMessage() {
        _actionMessage.value = null
    }
}
