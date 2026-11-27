package dev.honorband.companion.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.honorband.companion.BandCompanionApp
import dev.honorband.companion.ble.ConnectionState
import dev.honorband.companion.data.DailySummaryEntity
import dev.honorband.companion.data.DeviceMetadataUiState
import dev.honorband.companion.data.MinuteSampleEntity
import dev.honorband.companion.data.SleepSegmentEntity
import dev.honorband.companion.data.SleepSessionEntity
import dev.honorband.companion.data.WorkoutSummaryEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BandCompanionApp
    private val repository = app.repository

    val connectionState: StateFlow<ConnectionState> = repository.connectionState
    val metadataState: StateFlow<DeviceMetadataUiState> = repository.metadataState

    val dailySummary: StateFlow<DailySummaryEntity?> = repository.observeLatestDailySummary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val minuteSamples: StateFlow<List<MinuteSampleEntity>> = repository.observeTodayMinuteSamples()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val latestSleep: StateFlow<SleepSessionEntity?> = repository.observeLatestSleepSession()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sleepSegments: StateFlow<List<SleepSegmentEntity>> = latestSleep
        .flatMapLatest { session ->
            if (session == null) flowOf(emptyList())
            else repository.observeSleepSegments(session.sessionDaySec)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val workouts: StateFlow<List<WorkoutSummaryEntity>> = repository.observeWorkouts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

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

    fun syncTime() {
        viewModelScope.launch {
            val ok = repository.syncTimeNow()
            _actionMessage.value = if (ok) "时间与时区已校准" else "校时失败，请检查蓝牙连接"
        }
    }

    fun findBand(ring: Boolean) {
        viewModelScope.launch {
            val ok = repository.findBand(ring)
            _actionMessage.value = if (ok) {
                if (ring) "手环正在震动响铃" else "已停止手环查找"
            } else {
                "查找指令未响应"
            }
        }
    }

    fun setPaused(paused: Boolean) {
        repository.setPaused(paused)
        _actionMessage.value = if (paused) "已暂停蓝牙接管，可正常使用荣耀运动健康" else "已恢复手环伴侣连接"
    }

    fun updateGoals(steps: Int, calories: Int, activeMinutes: Int) {
        repository.updateGoals(steps, calories, activeMinutes)
    }

    fun clearMessage() {
        _actionMessage.value = null
    }
}
