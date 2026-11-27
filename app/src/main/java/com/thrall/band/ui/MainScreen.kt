package com.thrall.band.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val connectionState by viewModel.connectionState.collectAsState()
    val metadata by viewModel.metadataState.collectAsState()
    val dailySummary by viewModel.dailySummary.collectAsState()
    val minuteSamples by viewModel.minuteSamples.collectAsState()
    val hrvSamples by viewModel.hrvSamples.collectAsState()
    val latestSleep by viewModel.latestSleep.collectAsState()
    val sleepSegments by viewModel.sleepSegments.collectAsState()
    val workouts by viewModel.workouts.collectAsState()
    val intensityStates by viewModel.intensityStates.collectAsState()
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

    var selectedTab by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(actionMessage) {
        val msg = actionMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearMessage()
    }

    val titles = listOf("环 · 今日健康", "趋势与睡眠", "表盘工坊", "设备与工具")

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(text = titles[selectedTab], fontWeight = FontWeight.SemiBold)
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("今日") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.AutoGraph, contentDescription = null) },
                    label = { Text("趋势") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Watch, contentDescription = null) },
                    label = { Text("表盘") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Rounded.Bluetooth, contentDescription = null) },
                    label = { Text("设备") }
                )
            }
        }
    ) { innerPadding ->
        androidx.compose.foundation.layout.Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> HomeTab(
                    connectionState = connectionState,
                    metadata = metadata,
                    dailySummary = dailySummary,
                    minuteSamples = minuteSamples,
                    hrvSamples = hrvSamples,
                    latestSleep = latestSleep,
                    workouts = workouts,
                    isSyncing = isSyncing,
                    onSyncClick = viewModel::syncNow,
                    onOpenWorkout = { recordId ->
                        viewModel.selectWorkout(recordId)
                        selectedTab = 1
                    }
                )
                1 -> TrendsSleepTab(
                    minuteSamples = minuteSamples,
                    hrvSamples = hrvSamples,
                    latestSleep = latestSleep,
                    sleepSegments = sleepSegments,
                    intensityStates = intensityStates,
                    workouts = workouts,
                    selectedWorkoutId = selectedWorkoutId,
                    selectedWorkoutPoints = selectedWorkoutPoints,
                    selectedWorkoutPaces = selectedWorkoutPaces,
                    onSelectWorkout = viewModel::selectWorkout,
                    onRefreshWorkoutDetail = viewModel::refreshSelectedWorkoutDetail
                )
                2 -> WatchFaceStudioTab(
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
                3 -> DeviceSettingsTab(
                    connectionState = connectionState,
                    metadata = metadata,
                    lastTestNotifId = lastTestNotifId,
                    onSyncTime = viewModel::syncTime,
                    onFindBand = viewModel::findBand,
                    onTogglePaused = viewModel::setPaused,
                    onUpdateGoals = viewModel::updateGoals,
                    onRefreshSwitches = viewModel::refreshHardwareSwitches,
                    onToggleAutoLight = viewModel::setScreenAutoLight,
                    onSetTimeDisplay = viewModel::setTimeDisplayFormat,
                    onUpdateNotifPrefs = viewModel::updateNotificationPrefs,
                    onToggleMusicBridge = viewModel::setMusicBridgeEnabled,
                    onSendTestNotif = viewModel::sendTestNotification,
                    onRecallTestNotif = viewModel::recallLastTestNotification,
                    onPushWeather = viewModel::pushWeather,
                    onPushMusic = viewModel::pushCurrentOrDemoMusic,
                    onClearMusic = viewModel::clearBandMusic
                )
            }
        }
    }
}
