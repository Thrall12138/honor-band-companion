package com.thrall.band.ui

import android.app.Application
import android.net.Uri
import android.text.format.DateFormat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.thrall.band.BandCompanionApp
import com.thrall.band.ble.BandConnectReason
import com.thrall.band.ble.ConnectionState
import com.thrall.band.ble.normalizeBandAddressOrNull
import com.thrall.band.ble.protocol.AlarmListRead
import com.thrall.band.ble.protocol.BandAlarm
import com.thrall.band.ble.protocol.MagicWfInfoParsed
import com.thrall.band.ble.protocol.UploadProgress
import com.thrall.band.ble.protocol.WatchFaceItemParsed
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.AppAppearance
import com.thrall.band.data.HealthDataImporter
import com.thrall.band.data.HealthDay
import com.thrall.band.data.WatchFaceProjectEntity
import com.thrall.band.data.WorkoutDetailPointEntity
import com.thrall.band.data.WorkoutPaceEntity
import com.thrall.band.data.WorkoutRecoveryEntity
import com.thrall.band.data.SyncDataset
import com.thrall.band.data.SyncOutcome
import com.thrall.band.watchface.MagicWfBinaryCompiler
import com.thrall.band.watchface.MagicWfProjectSpec
import com.thrall.band.watchface.WatchFaceMetric
import com.thrall.band.weather.WeatherTrigger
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BandCompanionApp
    private val repository = app.repository
    private val syncCoordinator = app.syncCoordinator
    internal val phoneCalendar = syncCoordinator.calendar
    private val watchFaceProjectAssets = Mutex()
    private val watchFaceRefresh = Mutex()

    val connectionState: StateFlow<ConnectionState> = repository.connectionState
    val pairedBands = app.connectionManager.pairedBands
    internal val targetBandAddress = app.connectionManager.target
    val metadataState: StateFlow<DeviceMetadataUiState> = repository.metadataState
    internal val weatherSettings = app.weather.settings
    internal val onlineWeather = app.weather.state
    val uploadProgress: StateFlow<UploadProgress> = repository.uploadProgress
    val isFindPhoneRinging: StateFlow<Boolean> = repository.isFindPhoneRinging
    val appearance = app.appearanceStore.state
    val onboardingCompleted: StateFlow<Boolean> = app.onboardingStore.completed
    private val _restoringBackup = MutableStateFlow(false)
    val restoringBackup = _restoringBackup.asStateFlow()

    fun updateAppearance(transform: (AppAppearance) -> AppAppearance) = app.appearanceStore.update(transform)

    fun completeOnboarding() = app.onboardingStore.markCompleted()

    fun onBluetoothPermissionGranted() {
        app.connectionManager.connectFrom(BandConnectReason.PERMISSION_GRANTED)
        viewModelScope.launch { app.connectionManager.refreshPairedBands() }
    }

    private val _selectedHistoryDate = MutableStateFlow(phoneCalendar.value.today)
    val selectedHistoryDate: StateFlow<LocalDate> = _selectedHistoryDate.asStateFlow()

    internal val earliestHistoryDate: StateFlow<LocalDate?> =
        phoneCalendar.map { it.zone }.distinctUntilChanged()
            .flatMapLatest { zone -> repository.observeEarliestHealthDate(zone) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    internal val selectedDay: StateFlow<HealthDay> = combine(
        _selectedHistoryDate, phoneCalendar.map { it.zone }.distinctUntilChanged()
    ) { date, zone -> date to zone }
        .flatMapLatest { (date, zone) -> repository.observeHealthDay(date, zone) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthDay(_selectedHistoryDate.value))

    internal fun observeHealthPeriod(metric: HealthMetric, window: HealthPeriodWindow, zone: ZoneId) =
        repository.observePeriodValues(metric, window, zone).flowOn(Dispatchers.Default)

    internal fun observeCalendarDates(metric: HealthMetric?, window: HealthPeriodWindow, zone: ZoneId) =
        if (metric == null || metric == HealthMetric.ACTIVITY) {
            repository.observeHealthDates(window.start, window.endExclusive, zone)
        } else {
            observeHealthPeriod(metric, window, zone).map { it.keys.toSet() }
        }

    private val _selectedWorkoutId = MutableStateFlow<Int?>(null)
    val selectedWorkoutId: StateFlow<Int?> = _selectedWorkoutId.asStateFlow()

    private val activeWorkout = combine(_selectedWorkoutId, selectedDay, selectedHistoryDate) { selectedId, day, date ->
        val workouts = day.takeIf { it.date == date }?.workouts.orEmpty()
        workouts.firstOrNull { it.recordId == selectedId } ?: workouts.firstOrNull()
    }.distinctUntilChanged()
    private val activeWorkoutId = activeWorkout.map { it?.recordId }.distinctUntilChanged()

    val selectedWorkoutRecovery: StateFlow<WorkoutRecoveryEntity?> = activeWorkout
        .flatMapLatest { workout -> if (workout == null) flowOf(null) else repository.observeWorkoutRecovery(workout) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    init {
        viewModelScope.launch {
            var last = phoneCalendar.value.today
            phoneCalendar.collect { calendar ->
                if (calendar.today != last) {
                    if (_selectedHistoryDate.value == last) selectHistoryDate(calendar.today)
                    else if (_selectedHistoryDate.value > calendar.today) selectHistoryDate(calendar.today)
                    last = calendar.today
                }
            }
        }
    }

    fun syncNow() {
        if (!_isSyncing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val report = syncCoordinator.syncHealth()
                val failed = report.outcomes.filterValues { it == SyncOutcome.FAILED }.keys
                val unsupported = report.outcomes.filterValues { it == SyncOutcome.UNSUPPORTED }.keys
                _actionMessage.value = when {
                    !report.connected -> "手环连接已断开，下次连接时会补拉"
                    failed.isNotEmpty() -> "这些数据待补拉：${failed.joinToString("、") { it.label }}"
                    unsupported.isNotEmpty() -> "同步完成 · 手环不支持${unsupported.joinToString("、") { it.label }}"
                    report.outcomes.values.none { it == SyncOutcome.READ } -> "暂无可同步的新数据"
                    else -> "手环数据已同步"
                }
            } finally {
                _isSyncing.value = false
            }
        }
    }

    suspend fun refreshPairedBands() = app.connectionManager.refreshPairedBands()

    fun selectTargetBand(address: String) {
        viewModelScope.launch {
            val normalized = normalizeBandAddressOrNull(address) ?: return@launch
            val changed = normalized != app.connectionManager.target.value
            if (!app.connectionManager.selectBand(normalized)) {
                _actionMessage.value = "该手环已不在系统配对列表中"
            } else if (changed) {
                _selectedWorkoutId.value = null
                repository.preferences.update {
                    it.copy(
                        batteryPercent = null, firmwareVersion = "--", protocolVersion = "--",
                        watchFaceWidth = 0, watchFaceHeight = 0, watchFaceAlbumSlots = 0,
                        installedWatchFaceCount = 0, lastSyncEpochSec = 0
                    )
                }
            }
        }
    }

    fun connectBand() {
        viewModelScope.launch {
            if (!app.connectionManager.connectManually()) {
                _actionMessage.value = "连接未建立，请检查手环配对和蓝牙"
            }
        }
    }

    internal fun refreshSleepForToday(date: LocalDate) {
        if (date == phoneCalendar.value.today && connectionState.value == ConnectionState.READY) {
            viewModelScope.launch { syncCoordinator.syncHealth(setOf(SyncDataset.SLEEP)) }
        }
    }

    fun selectHistoryDate(date: LocalDate) {
        val selected = minOf(date, phoneCalendar.value.today)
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
            val ok = syncCoordinator.calibrateTime()
            _actionMessage.value = if (ok) "手环时间、时区和时制已同步" else "手环未确认时间或时制"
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

    fun refreshBattery(force: Boolean = false) {
        viewModelScope.launch {
            repository.refreshBattery(force)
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

    fun setScheduleEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val ok = repository.setScheduleEnabled(enabled)
            if (!ok) {
                _actionMessage.value = "同步日历至手环设置失败"
                return@launch
            }
            if (enabled) {
                val synced = withContext(Dispatchers.IO) { app.calendarSync.syncNow() }
                _actionMessage.value = if (synced) "已开启同步日历至手环并完成同步" else "已开启同步日历至手环"
            } else {
                _actionMessage.value = "已关闭同步日历至手环"
            }
        }
    }

    fun onCalendarPermissionDenied() {
        _actionMessage.value = "需要日历读取权限才能同步日程至手环"
    }

    fun syncCalendarAfterPermission() {
        viewModelScope.launch {
            if (metadataState.value.scheduleEnabled == true) {
                val ok = withContext(Dispatchers.IO) { app.calendarSync.syncNow() }
                _actionMessage.value = if (ok) "手机日历已同步至手环" else "已授权日历，连接手环后将自动同步"
            }
        }
    }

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
        app.weather.setEnabled(enabled)
    }

    internal fun enterWeatherPage() = app.weather.request(WeatherTrigger.PAGE)
    internal fun updateOnlineWeather() = app.weather.request(WeatherTrigger.MANUAL)
    internal fun checkWeatherAfterLocationPermission() = app.weather.request(WeatherTrigger.ENABLE)

    internal fun saveOnlineWeather(
        host: String, city: String, location: Boolean, secret: String, tideStation: String,
        onResult: (String?) -> Unit
    ) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) { app.weather.save(host, city, location, secret, tideStation) }
            if (error == null) _actionMessage.value = "已保存和风天气设置"
            onResult(error)
        }
    }

    fun setTemperatureUnit(fahrenheit: Boolean) {
        viewModelScope.launch {
            val ok = app.weather.setUnit(fahrenheit)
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

    fun setTimeDisplayFormat(dateFormat: Int) {
        viewModelScope.launch {
            val ok = repository.setTimeDisplayFormat(dateFormat) { DateFormat.is24HourFormat(app) }
            _actionMessage.value = if (ok) "已更新手环日期与时间格式" else "日期与时间格式设置失败"
        }
    }

    fun updateNotificationPrefs(update: (DeviceMetadataUiState) -> DeviceMetadataUiState) {
        repository.preferences.update(update)
    }

    fun setIncomingCallEnabled(enabled: Boolean) {
        repository.preferences.update { it.copy(incomingCallEnabled = enabled) }
        app.incomingCallController.onPermissionChanged()
    }

    fun onIncomingCallPermissionUpdated() {
        app.incomingCallController.onPermissionChanged()
    }

    fun onIncomingCallGrantedFromGuide() {
        repository.preferences.update { it.copy(incomingCallEnabled = true) }
        app.incomingCallController.onPermissionChanged()
    }

    fun onIncomingCallPermissionDenied() {
        _actionMessage.value = "需要电话状态权限才能推送来电提醒至手环"
    }

    fun setMusicBridgeEnabled(enabled: Boolean) {
        repository.preferences.update { it.copy(musicBridgeEnabled = enabled) }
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

    internal fun importWatchFaceWidgetFont(
        projectId: String,
        metric: WatchFaceMetric,
        uri: Uri,
        onImported: (String?) -> Unit
    ) = importWatchFaceAsset(onImported) {
        app.watchFaceAssetStore.importFontFromUri(
            projectId,
            uri,
            "widget_${metric.name.lowercase(java.util.Locale.ROOT)}.ttf"
        )
    }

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

    private val _isSyncingGoals = MutableStateFlow(false)
    val isSyncingGoals = _isSyncingGoals.asStateFlow()

    fun syncGoalsToBand(stepGoal: Int, calorieGoal: Int, activeMinutesGoal: Int) {
        if (!_isSyncingGoals.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val ok = repository.syncGoalsToBand(stepGoal, calorieGoal, activeMinutesGoal)
                _actionMessage.value = if (ok) "目标已同步至手环" else "手环目标同步失败"
            } finally {
                _isSyncingGoals.value = false
            }
        }
    }

    fun exportHealthBackupJson(uri: Uri) =
        exportHealthData(uri, "已导出健康数据备份", repository::writeOfflineBackupJson)

    fun exportDailySummaryCsv(uri: Uri) =
        exportHealthData(uri, "已导出每日汇总 CSV", repository::writeDailySummaryCsv)

    private fun exportHealthData(uri: Uri, successMessage: String, write: suspend (Appendable) -> Unit) {
        viewModelScope.launch {
            _actionMessage.value = try {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(app.contentResolver.openOutputStream(uri))
                    java.io.BufferedWriter(java.io.OutputStreamWriter(stream, Charsets.UTF_8), 32 * 1024).use { writer ->
                        write(writer)
                        writer.flush()
                    }
                }
                successMessage
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "导出失败"
            }
        }
    }

    fun restoreHealthBackup(uri: Uri) {
        if (!_restoringBackup.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    val stream = checkNotNull(app.contentResolver.openInputStream(uri))
                    stream.use { HealthDataImporter.restore(repository.currentHealthDatabase(), it) }
                }
                _actionMessage.value = if (added == 0) "没有新记录需要恢复" else "已恢复 ${added} 条记录"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _actionMessage.value = "无法恢复，请选择「环」导出的 JSON 或 CSV 备份"
            } finally {
                _restoringBackup.value = false
            }
        }
    }

    fun clearMessage() {
        _actionMessage.value = null
    }
}
