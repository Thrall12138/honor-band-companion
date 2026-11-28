package com.thrall.band.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.data.HealthDay
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val connectionState by viewModel.connectionState.collectAsState()
    val metadata by viewModel.metadataState.collectAsState()
    val isFindPhoneRinging by viewModel.isFindPhoneRinging.collectAsState()
    val selectedDate by viewModel.selectedHistoryDate.collectAsState()
    val day by viewModel.selectedDay.collectAsState()
    val currentDay = day.takeIf { it.date == selectedDate } ?: HealthDay(selectedDate)
    val selectedWorkoutId by viewModel.selectedWorkoutId.collectAsState()
    val selectedWorkoutPoints by viewModel.selectedWorkoutPoints.collectAsState()
    val selectedWorkoutPaces by viewModel.selectedWorkoutPaces.collectAsState()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val actionMessage by viewModel.actionMessage.collectAsState()
    val lastTestNotifId by viewModel.lastTestNotifId.collectAsState()
    val installedWatchFaces by viewModel.installedWatchFaces.collectAsState()
    val magicWfSlots by viewModel.magicWfSlots.collectAsState()
    val watchFaceProjects by viewModel.watchFaceProjects.collectAsState()
    val uploadProgress by viewModel.uploadProgress.collectAsState()
    val isDeployingWatchFace by viewModel.isDeployingWatchFace.collectAsState()
    val watchFaceStudioState = rememberWatchFaceStudioState(metadata)

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var savedDetail by rememberSaveable { mutableStateOf<HealthMetric?>(null) }
    val detail = savedDetail?.takeUnless { it == HealthMetric.ACTIVITY }
    var devicePage by rememberSaveable { mutableStateOf<DevicePage?>(null) }
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    val homeScroll = rememberScrollState()
    val today = LocalDate.now()
    BackHandler(enabled = detail != null || devicePage != null) {
        if (devicePage != null) devicePage = devicePage?.parent() else savedDetail = null
    }
    LaunchedEffect(selectedDate) { homeScroll.scrollTo(0) }
    if (showCalendar) {
        HealthDatePicker(selectedDate, today, onSelect = {
            viewModel.selectHistoryDate(it)
            showCalendar = false
        }, onDismiss = { showCalendar = false })
    }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(actionMessage) {
        val msg = actionMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearMessage()
    }

    val titles = listOf("环 · 健康", "表盘工坊", "设备与工具")

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(detail?.title ?: devicePage?.title ?: titles[selectedTab], fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    if (detail != null) {
                        IconButton(onClick = { savedDetail = null }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回首页")
                        }
                    } else if (devicePage != null) {
                        IconButton(onClick = { devicePage = devicePage?.parent() }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    if (selectedTab == 0) {
                        IconButton(onClick = { showCalendar = true }) {
                            Icon(Icons.Rounded.CalendarMonth, contentDescription = "按日期查看")
                        }
                    } else if (selectedTab == 2 && devicePage == null) {
                        IconButton(onClick = { devicePage = DevicePage.MORE }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "更多工具")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (detail == null && devicePage == null) NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("首页") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Watch, contentDescription = null) },
                    label = { Text("表盘") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Bluetooth, contentDescription = null) },
                    label = { Text("设备") }
                )
            }
        }
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().padding(innerPadding)) {
            if (isFindPhoneRinging) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("手环正在查找此手机", modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::stopFindPhoneRing) {
                            Text("停止响铃", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTab) {
                    0 -> Column(Modifier.fillMaxSize()) {
                        HealthDayControls(selectedDate, today, viewModel::shiftHistoryDay)
                        val metric = detail
                        if (metric == null) {
                            HomeTab(currentDay, metadata, homeScroll) { savedDetail = it }
                        } else {
                            HealthDetailScreen(
                                metric, currentDay, metadata, selectedWorkoutId, selectedWorkoutPoints, selectedWorkoutPaces,
                                viewModel::selectWorkout, viewModel::refreshSelectedWorkoutDetail
                            )
                        }
                    }
                    1 -> WatchFaceStudioTab(
                        metadata = metadata,
                        state = watchFaceStudioState,
                        installedWatchFaces = installedWatchFaces,
                        magicWfSlots = magicWfSlots,
                        watchFaceProjects = watchFaceProjects,
                        uploadProgress = uploadProgress,
                        isDeployingWatchFace = isDeployingWatchFace,
                        onRefreshWatchFaces = viewModel::refreshWatchFaces,
                        onApplyWatchFace = viewModel::applyWatchFace,
                        onDeleteWatchFace = viewModel::deleteWatchFace,
                        onDeleteMagicWfSlot = viewModel::deleteMagicWfSlot,
                        onSaveWatchFaceProject = viewModel::saveWatchFaceProject,
                        onDeleteWatchFaceProject = viewModel::deleteWatchFaceProject,
                        onDeployWatchFaceProject = viewModel::deployWatchFaceProject,
                        onImportBackground = viewModel::importWatchFaceBackground,
                        onImportForeground = viewModel::importWatchFaceForeground,
                        onImportFont = viewModel::importWatchFaceFont
                    )
                    2 -> DeviceSettingsTab(
                        page = devicePage,
                        onNavigate = { devicePage = it },
                        connectionState = connectionState,
                        metadata = metadata,
                        lastTestNotifId = lastTestNotifId,
                        isSyncing = isSyncing,
                        viewModel = viewModel
                    )
                }
            }
        }
    }
}
