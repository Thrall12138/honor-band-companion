package com.thrall.band.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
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
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thrall.band.data.HealthDay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val appearance by viewModel.appearance.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val metadata by viewModel.metadataState.collectAsState()
    val isFindPhoneRinging by viewModel.isFindPhoneRinging.collectAsState()
    val selectedDate by viewModel.selectedHistoryDate.collectAsState()
    val day by viewModel.selectedDay.collectAsState()
    val currentDay = day.takeIf { it.date == selectedDate } ?: HealthDay(selectedDate)
    val selectedWorkoutId by viewModel.selectedWorkoutId.collectAsState()
    val selectedWorkoutPoints by viewModel.selectedWorkoutPoints.collectAsState()
    val selectedWorkoutPaces by viewModel.selectedWorkoutPaces.collectAsState()
    val selectedWorkoutRecovery by viewModel.selectedWorkoutRecovery.collectAsState()
    val calendar by viewModel.phoneCalendar.collectAsState()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val actionMessage by viewModel.actionMessage.collectAsState()
    val installedWatchFaces by viewModel.installedWatchFaces.collectAsState()
    val magicWfSlots by viewModel.magicWfSlots.collectAsState()
    val watchFaceProjects by viewModel.watchFaceProjects.collectAsState()
    val uploadProgress by viewModel.uploadProgress.collectAsState()
    val isDeployingWatchFace by viewModel.isDeployingWatchFace.collectAsState()
    val watchFaceStudioState = rememberWatchFaceStudioState(metadata)

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var returnTab by rememberSaveable { mutableIntStateOf(0) }
    var savedDetail by rememberSaveable { mutableStateOf<HealthMetric?>(null) }
    val detail = savedDetail?.takeUnless { it == HealthMetric.ACTIVITY }
    var detailPeriod by rememberSaveable { mutableStateOf(HealthPeriod.DAY) }
    var savedDevicePage by rememberSaveable { mutableStateOf<DevicePage?>(null) }
    val devicePage = when (savedDevicePage) {
        DevicePage.MORE -> null
        DevicePage.WEATHER_ENTRY -> DevicePage.WEATHER
        else -> savedDevicePage
    }
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    val homeScroll = rememberScrollState()
    val today = calendar.today
    val inDrawerDestination = selectedTab == 1 || selectedTab == 3
    val hasParent = detail != null || devicePage != null || inDrawerDestination
    fun navigateUp() {
        when {
            inDrawerDestination -> selectedTab = returnTab
            detail != null -> {
                viewModel.selectHistoryDate(today)
                savedDetail = null
            }
            devicePage != null -> savedDevicePage = devicePage.parent()
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    fun openDrawerDestination(destination: Int) {
        if (selectedTab == 0 || selectedTab == 2) returnTab = selectedTab
        selectedTab = destination
        scope.launch { drawerState.close() }
    }
    var backProgress by remember { mutableFloatStateOf(0f) }
    var backDirection by remember { mutableFloatStateOf(1f) }
    val backEnabled = hasParent && !drawerState.isOpen
    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
    BackHandler(enabled = backEnabled && !appearance.predictiveBack) { navigateUp() }
    PredictiveBackHandler(enabled = backEnabled && appearance.predictiveBack) { events ->
        try {
            events.collect { event ->
                backProgress = event.progress
                backDirection = if (event.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
            }
            navigateUp()
        } finally {
            backProgress = 0f
        }
    }
    LaunchedEffect(selectedDate) { homeScroll.scrollTo(0) }
    if (showCalendar) {
        val observeDates = remember(detail, calendar.zone) {
            { window: HealthPeriodWindow -> viewModel.observeCalendarDates(detail, window, calendar.zone) }
        }
        HealthDatePicker(selectedDate, today, observeDates, onSelect = {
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

    val titles = listOf("健康", "表盘工坊", "设备", "设置")

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !hasParent || drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Text("环", Modifier.padding(horizontal = 24.dp, vertical = 24.dp), style = MaterialTheme.typography.headlineSmall)
                NavigationDrawerItem(
                    label = { Text("表盘") },
                    selected = selectedTab == 1,
                    onClick = { openDrawerDestination(1) },
                    icon = { Icon(Icons.Rounded.Watch, contentDescription = null) },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                NavigationDrawerItem(
                    label = { Text("设置") },
                    selected = selectedTab == 3,
                    onClick = { openDrawerDestination(3) },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
    ) {
        Scaffold(
            modifier = Modifier.graphicsLayer {
                scaleX = 1f - 0.055f * backProgress
                scaleY = scaleX
                translationX = backDirection * 20.dp.toPx() * backProgress
            },
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text(detail?.title ?: devicePage?.title ?: titles[selectedTab], fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        if (hasParent) {
                            IconButton(onClick = ::navigateUp) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                            }
                        } else {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Rounded.Menu, contentDescription = "打开侧边栏")
                            }
                        }
                    },
                    actions = {
                        if (selectedTab == 0) {
                            IconButton(onClick = { showCalendar = true }) {
                                Icon(Icons.Rounded.CalendarMonth, contentDescription = "按日期查看")
                            }
                        }
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!hasParent) NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                        label = { Text("首页") }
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
                            val metric = detail
                            if (metric != null) {
                                HealthPeriodControls(detailPeriod, selectedDate, today, metric != HealthMetric.BODY_ENERGY,
                                    { detailPeriod = it },
                                    viewModel::selectHistoryDate)
                            } else {
                                HealthDayControls(selectedDate, today, viewModel::shiftHistoryDay)
                            }
                            if (metric == null) {
                                PullToRefreshBox(isRefreshing = isSyncing, onRefresh = viewModel::syncNow) {
                                    HomeTab(currentDay, metadata, calendar.zone, homeScroll) {
                                        detailPeriod = HealthPeriod.DAY
                                        savedDetail = it
                                    }
                                }
                            } else {
                                LaunchedEffect(metric, selectedDate, connectionState) {
                                    if (metric == HealthMetric.SLEEP) viewModel.refreshSleepForToday(selectedDate)
                                }
                                val periodValues = if (detailPeriod != HealthPeriod.DAY) {
                                    val periodWindow = detailPeriod.window(selectedDate)
                                    key(metric, periodWindow, calendar.zone) {
                                        val periods = remember(metric, periodWindow, calendar.zone) {
                                            viewModel.observeHealthPeriod(metric, periodWindow, calendar.zone)
                                        }
                                        val values by periods.collectAsState(initial = emptyMap())
                                        values
                                    }
                                } else emptyMap()
                                HealthDetailScreen(
                                    metric, currentDay, metadata, selectedWorkoutId, selectedWorkoutPoints, selectedWorkoutPaces,
                                    selectedWorkoutRecovery, calendar.zone, detailPeriod, periodValues,
                                    onOpenDay = {
                                        viewModel.selectHistoryDate(it)
                                        detailPeriod = HealthPeriod.DAY
                                    },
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
                            onNavigate = { savedDevicePage = it },
                            connectionState = connectionState,
                            metadata = metadata,
                            isSyncing = isSyncing,
                            viewModel = viewModel
                        )
                        3 -> AppSettingsScreen(appearance, viewModel)
                    }
                }
            }
        }
    }
}
