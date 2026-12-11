package com.thrall.band.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thrall.band.data.HealthDay
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.launch

internal enum class RootHorizontalSwipeAction {
    PREVIOUS_DAY,
    NEXT_DAY,
    OPEN_DRAWER,
    SWITCH_TO_DEVICE_TAB,
    SWITCH_TO_HOME_TAB,
    NONE
}

internal fun hasPreviousHistoryData(selectedDate: LocalDate, earliestDate: LocalDate?): Boolean =
    earliestDate != null && selectedDate > earliestDate

internal fun hasNextHistoryData(selectedDate: LocalDate, today: LocalDate): Boolean =
    selectedDate < today

internal fun resolveRootHorizontalSwipe(
    selectedTab: Int,
    hasParent: Boolean,
    swipeRight: Boolean,
    selectedDate: LocalDate,
    today: LocalDate,
    earliestDate: LocalDate?
): RootHorizontalSwipeAction {
    if (hasParent) return RootHorizontalSwipeAction.NONE
    return when (selectedTab) {
        0 -> if (swipeRight) {
            if (hasPreviousHistoryData(selectedDate, earliestDate)) {
                RootHorizontalSwipeAction.PREVIOUS_DAY
            } else {
                RootHorizontalSwipeAction.OPEN_DRAWER
            }
        } else {
            if (hasNextHistoryData(selectedDate, today)) {
                RootHorizontalSwipeAction.NEXT_DAY
            } else {
                RootHorizontalSwipeAction.SWITCH_TO_DEVICE_TAB
            }
        }
        2 -> if (swipeRight) RootHorizontalSwipeAction.SWITCH_TO_HOME_TAB else RootHorizontalSwipeAction.NONE
        else -> RootHorizontalSwipeAction.NONE
    }
}

private data class MainDestination(
    val tab: Int,
    val healthMetric: HealthMetric?,
    val devicePage: DevicePage?,
    val showPermissionGuide: Boolean = false
) {
    val depth: Int
        get() = when {
            showPermissionGuide && (tab == 1 || tab == 3) -> 2
            showPermissionGuide -> 1
            devicePage?.parent() != null -> 2
            devicePage != null || healthMetric != null || tab == 1 || tab == 3 -> 1
            else -> 0
        }
}

private val bottomTabDestinations = listOf(MainDestination(0, null, null), MainDestination(2, null, null))
private val bottomTabHost = MainDestination(-1, null, null)

private data class HealthPageReading(val day: HealthDay, val period: HealthPeriod)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val appearance by viewModel.appearance.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val metadata by viewModel.metadataState.collectAsState()
    val isFindPhoneRinging by viewModel.isFindPhoneRinging.collectAsState()
    val calendar by viewModel.phoneCalendar.collectAsState()
    val selectedDate by viewModel.selectedHistoryDate.collectAsState()
    val earliestDate by viewModel.earliestHistoryDate.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val actionMessage by viewModel.actionMessage.collectAsState()
    val watchFaceStudioState = rememberWatchFaceStudioState(metadata)

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var returnTab by rememberSaveable { mutableIntStateOf(0) }
    var savedDetail by rememberSaveable { mutableStateOf<HealthMetric?>(null) }
    val detail = savedDetail?.takeUnless { it == HealthMetric.ACTIVITY }
    var detailPeriod by rememberSaveable { mutableStateOf(HealthPeriod.DAY) }
    var savedDevicePage by rememberSaveable { mutableStateOf<DevicePage?>(null) }
    val devicePage = when (savedDevicePage) {
        DevicePage.MORE -> null
        DevicePage.APPS -> DevicePage.SETTINGS
        DevicePage.WEATHER_ENTRY -> DevicePage.WEATHER
        else -> savedDevicePage
    }
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    var showPermissionGuide by rememberSaveable { mutableStateOf(false) }
    val homeScroll = rememberLazyListState()
    val today = calendar.today
    val destination = MainDestination(selectedTab, detail, devicePage, showPermissionGuide)
    val layoutDirection = LocalLayoutDirection.current
    val inDrawerDestination = selectedTab == 1 || selectedTab == 3
    val rootTab = if (inDrawerDestination) returnTab else selectedTab
    val hasParent = destination.depth > 0
    val route = if (hasParent) destination else bottomTabHost
    val navigationTransition = updateTransition(route, label = "Page navigation")
    fun navigateUp() {
        when {
            showPermissionGuide -> showPermissionGuide = false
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
    val canSwipeDrawerOpenOnHome = !hasParent && selectedTab == 0 && !hasPreviousHistoryData(selectedDate, earliestDate)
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
    LaunchedEffect(homeScroll) {
        viewModel.selectedHistoryDate.collect { homeScroll.requestScrollToItem(0) }
    }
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
        gesturesEnabled = drawerState.isOpen || canSwipeDrawerOpenOnHome,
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
                    title = {
                        Text(
                            if (showPermissionGuide) "权限与后台引导"
                            else detail?.title ?: devicePage?.title ?: titles[selectedTab],
                            fontWeight = FontWeight.SemiBold
                        )
                    },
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
                        if (selectedTab == 0 && !showPermissionGuide) {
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
                navigationTransition.AnimatedContent(
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                    transitionSpec = {
                        (EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished).using(null)
                    }
                ) { visibleDestination ->
                    val from = navigationTransition.segment.initialState
                    val to = navigationTransition.segment.targetState
                    val forward = when {
                        to.depth != from.depth -> to.depth > from.depth
                        else -> to.tab >= from.tab
                    }
                    val direction = if (forward == (layoutDirection == LayoutDirection.Ltr)) 1f else -1f
                    val pageOffset by transition.animateFloat(
                        transitionSpec = { tween(260) },
                        label = "Horizontal page offset"
                    ) { state ->
                        when (state) {
                            EnterExitState.PreEnter -> direction
                            EnterExitState.Visible -> 0f
                            EnterExitState.PostExit -> -direction
                        }
                    }
                    val active = visibleDestination == route
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer { translationX = pageOffset * size.width }
                            .pageInput(active)
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        val pageContent: @Composable (MainDestination, Boolean) -> Unit = { page, pageActive ->
                            if (page.showPermissionGuide) {
                                PermissionGuideScreen(
                                    isFirstRun = false,
                                    onBluetoothGranted = viewModel::onBluetoothPermissionGranted,
                                    onLocationGranted = viewModel::checkWeatherAfterLocationPermission,
                                    onIncomingCallGranted = viewModel::onIncomingCallGrantedFromGuide,
                                    onCalendarGranted = viewModel::syncCalendarAfterPermission,
                                    onFinish = { showPermissionGuide = false }
                                )
                            } else when (page.tab) {
                                0 -> Column(Modifier.fillMaxSize()) {
                                    val metric = page.healthMetric
                                    val selectedDate by viewModel.selectedHistoryDate.collectAsState()
                                    val day by viewModel.selectedDay.collectAsStateWithLifecycle()
                                    val currentDay = day.takeIf { it.date == selectedDate } ?: HealthDay(selectedDate)
                                    // Keep the leaving detail on its last date while Home resets to today.
                                    var lastReading by remember { mutableStateOf(HealthPageReading(currentDay, detailPeriod)) }
                                    val visibleReading = HealthPageReading(currentDay, detailPeriod)
                                    val reading = if (metric == null || pageActive) visibleReading else lastReading
                                    SideEffect { if (pageActive) lastReading = reading }
                                    val pageDate = reading.day.date
                                    val pagePeriod = reading.period
                                    if (metric != null) {
                                        HealthPeriodControls(pagePeriod, pageDate, today, metric != HealthMetric.BODY_ENERGY,
                                            { detailPeriod = it },
                                            viewModel::selectHistoryDate)
                                    } else {
                                        HealthDayControls(pageDate, today, viewModel::shiftHistoryDay)
                                    }
                                    if (metric == null) {
                                        PullToRefreshBox(isRefreshing = isSyncing, onRefresh = viewModel::syncNow) {
                                            HomeTab(reading.day, metadata, calendar.zone, homeScroll) {
                                                detailPeriod = HealthPeriod.DAY
                                                savedDetail = it
                                            }
                                        }
                                    } else {
                                        LaunchedEffect(metric, pageActive, pageDate, connectionState) {
                                            if (pageActive && metric == HealthMetric.SLEEP) {
                                                viewModel.refreshSleepForToday(pageDate)
                                            }
                                        }
                                        val isWorkout = metric == HealthMetric.WORKOUT
                                        val workoutId = if (isWorkout) viewModel.selectedWorkoutId.collectAsStateWithLifecycle().value else null
                                        val workoutPoints = if (isWorkout) viewModel.selectedWorkoutPoints.collectAsStateWithLifecycle().value else emptyList()
                                        val workoutPaces = if (isWorkout) viewModel.selectedWorkoutPaces.collectAsStateWithLifecycle().value else emptyList()
                                        val workoutRecovery = if (isWorkout) viewModel.selectedWorkoutRecovery.collectAsStateWithLifecycle().value else null
                                        val periodValues = if (pagePeriod != HealthPeriod.DAY) {
                                            val periodWindow = pagePeriod.window(pageDate)
                                            key(metric, periodWindow, calendar.zone) {
                                                val periods = remember(metric, periodWindow, calendar.zone) {
                                                    viewModel.observeHealthPeriod(metric, periodWindow, calendar.zone)
                                                }
                                                val values by periods.collectAsStateWithLifecycle(initialValue = emptyMap())
                                                values
                                            }
                                        } else emptyMap()
                                        HealthDetailScreen(
                                            metric, reading.day, metadata, workoutId, workoutPoints, workoutPaces,
                                            workoutRecovery, calendar.zone, pagePeriod, periodValues,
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
                                    installedWatchFaces = viewModel.installedWatchFaces.collectAsState().value,
                                    magicWfSlots = viewModel.magicWfSlots.collectAsState().value,
                                    watchFaceProjects = viewModel.watchFaceProjects.collectAsState().value,
                                    uploadProgress = viewModel.uploadProgress.collectAsState().value,
                                    isDeployingWatchFace = viewModel.isDeployingWatchFace.collectAsState().value,
                                    onRefreshWatchFaces = viewModel::refreshWatchFaces,
                                    onApplyWatchFace = viewModel::applyWatchFace,
                                    onDeleteWatchFace = viewModel::deleteWatchFace,
                                    onDeleteMagicWfSlot = viewModel::deleteMagicWfSlot,
                                    onSaveWatchFaceProject = viewModel::saveWatchFaceProject,
                                    onDeleteWatchFaceProject = viewModel::deleteWatchFaceProject,
                                    onDeployWatchFaceProject = viewModel::deployWatchFaceProject,
                                    onImportBackground = viewModel::importWatchFaceBackground,
                                    onImportForeground = viewModel::importWatchFaceForeground,
                                    onImportFont = viewModel::importWatchFaceFont,
                                    onImportWidgetFont = viewModel::importWatchFaceWidgetFont
                                )
                                2 -> DeviceSettingsTab(
                                    page = page.devicePage,
                                    onNavigate = { savedDevicePage = it },
                                    connectionState = connectionState,
                                    metadata = metadata,
                                    isSyncing = isSyncing,
                                    viewModel = viewModel,
                                    active = pageActive,
                                    onOpenPermissionGuide = { showPermissionGuide = true }
                                )
                                3 -> AppSettingsScreen(
                                    appearance = appearance,
                                    viewModel = viewModel,
                                    onOpenPermissionGuide = { showPermissionGuide = true }
                                )
                            }
                        }
                        if (visibleDestination == bottomTabHost) {
                            BottomTabPages(
                                selectedTab = rootTab,
                                active = active,
                                swipeEnabled = active && !hasParent && !drawerState.isOpen && (rootTab == 0 || rootTab == 2),
                                delegateOpenDrawerToParent = canSwipeDrawerOpenOnHome,
                                onHorizontalSwipe = { swipeRight ->
                                    when (
                                        resolveRootHorizontalSwipe(
                                            selectedTab = rootTab,
                                            hasParent = hasParent,
                                            swipeRight = swipeRight,
                                            selectedDate = selectedDate,
                                            today = today,
                                            earliestDate = earliestDate
                                        )
                                    ) {
                                        RootHorizontalSwipeAction.PREVIOUS_DAY -> viewModel.shiftHistoryDay(-1)
                                        RootHorizontalSwipeAction.NEXT_DAY -> viewModel.shiftHistoryDay(1)
                                        RootHorizontalSwipeAction.OPEN_DRAWER -> scope.launch { drawerState.open() }
                                        RootHorizontalSwipeAction.SWITCH_TO_DEVICE_TAB -> selectedTab = 2
                                        RootHorizontalSwipeAction.SWITCH_TO_HOME_TAB -> selectedTab = 0
                                        RootHorizontalSwipeAction.NONE -> Unit
                                    }
                                },
                                content = pageContent
                            )
                        } else {
                            pageContent(visibleDestination, active)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomTabPages(
    selectedTab: Int,
    active: Boolean,
    swipeEnabled: Boolean,
    delegateOpenDrawerToParent: Boolean,
    onHorizontalSwipe: (Boolean) -> Unit,
    content: @Composable (MainDestination, Boolean) -> Unit
) {
    val selectedPage = bottomTabDestinations.indexOfFirst { it.tab == selectedTab }
    val position by animateFloatAsState(selectedPage.toFloat(), tween(220), label = "Bottom tab position")
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .rootHorizontalSwipe(
                enabled = swipeEnabled,
                delegateOpenDrawerToParent = delegateOpenDrawerToParent,
                onHorizontalSwipe = onHorizontalSwipe
            )
    ) {
        bottomTabDestinations.forEachIndexed { index, page ->
            val pageActive = active && index == selectedPage
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val offset = index - position
                        translationX = offset * size.width * direction
                        alpha = if (offset > -1f && offset < 1f) 1f else 0f
                    }
                    .pageInput(pageActive)
            ) {
                content(page, pageActive)
            }
        }
    }
}

@Composable
private fun Modifier.rootHorizontalSwipe(
    enabled: Boolean,
    delegateOpenDrawerToParent: Boolean,
    onHorizontalSwipe: (Boolean) -> Unit
): Modifier {
    if (!enabled) return this
    val layoutDirection = LocalLayoutDirection.current
    val currentDelegateDrawer by rememberUpdatedState(delegateOpenDrawerToParent)
    val currentOnSwipe by rememberUpdatedState(onHorizontalSwipe)
    return pointerInput(layoutDirection) {
        val thresholdPx = 56.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var totalDx = 0f
            var totalDy = 0f
            var axisLocked = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id }
                    ?: event.changes.firstOrNull()
                    ?: break
                if (!change.pressed) break
                val delta = change.positionChange()
                totalDx += delta.x
                totalDy += delta.y
                if (!axisLocked) {
                    val slop = viewConfiguration.touchSlop
                    if (abs(totalDx) > slop || abs(totalDy) > slop) {
                        if (abs(totalDx) < abs(totalDy) * 1.25f) {
                            // Vertical scroll owns this gesture; yield immediately.
                            return@awaitEachGesture
                        }
                        val swipeRight = if (layoutDirection == LayoutDirection.Ltr) totalDx > 0f else totalDx < 0f
                        if (swipeRight && currentDelegateDrawer) {
                            // Let ModalNavigationDrawer handle interactive right-swipe when no earlier day exists.
                            return@awaitEachGesture
                        }
                        axisLocked = true
                        change.consume()
                    }
                } else {
                    change.consume()
                }
            }
            if (axisLocked && abs(totalDx) >= thresholdPx) {
                val swipeRight = if (layoutDirection == LayoutDirection.Ltr) totalDx > 0f else totalDx < 0f
                currentOnSwipe(swipeRight)
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.pageInput(active: Boolean): Modifier {
    if (active) return this
    return clearAndSetSemantics { invisibleToUser() }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
}
