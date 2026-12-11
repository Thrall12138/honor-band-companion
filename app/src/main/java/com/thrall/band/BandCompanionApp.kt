package com.thrall.band

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandDailyToolsBridge
import com.thrall.band.ble.BandConnectReason
import com.thrall.band.ble.IncomingCallController
import com.thrall.band.ble.NotificationFilterConfig
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.MagicWatchFaceDeployer
import com.thrall.band.ble.protocol.ScheduleProtocol
import com.thrall.band.calendar.CalendarSyncCoordinator
import com.thrall.band.data.AppDatabase
import com.thrall.band.data.BandRepository
import com.thrall.band.data.BandSyncCoordinator
import com.thrall.band.data.HealthProfileDatabases
import com.thrall.band.data.DevicePreferencesStore
import com.thrall.band.data.AppearanceStore
import com.thrall.band.data.OnboardingStore
import com.thrall.band.watchface.MagicWfAssetRenderer
import com.thrall.band.watchface.WatchFaceAssetStore
import com.thrall.band.weather.WeatherCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class BandCompanionApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set
    lateinit var preferencesStore: DevicePreferencesStore
        private set
    lateinit var appearanceStore: AppearanceStore
        private set
    lateinit var onboardingStore: OnboardingStore
        private set
    lateinit var connectionManager: BandConnectionManager
        private set
    lateinit var dailyToolsBridge: BandDailyToolsBridge
        private set
    lateinit var uploadEngine: CommonUploadEngine
        private set
    lateinit var watchFaceAssetStore: WatchFaceAssetStore
        private set
    lateinit var watchFaceRenderer: MagicWfAssetRenderer
        private set
    lateinit var watchFaceDeployer: MagicWatchFaceDeployer
        private set
    lateinit var repository: BandRepository
        private set
    internal lateinit var syncCoordinator: BandSyncCoordinator
        private set
    internal lateinit var calendarSync: CalendarSyncCoordinator
        private set
    internal lateinit var incomingCallController: IncomingCallController
        private set
    internal lateinit var weather: WeatherCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferencesStore = DevicePreferencesStore(this)
        appearanceStore = AppearanceStore(this)
        onboardingStore = OnboardingStore(this)
        connectionManager = BandConnectionManager(this)
        dailyToolsBridge = BandDailyToolsBridge(
            context = this,
            transport = connectionManager,
            configProvider = {
                val settings = preferencesStore.state.value
                NotificationFilterConfig(
                    enabled = settings.notifForwardEnabled,
                    vibrate = settings.notifVibrate,
                    allowAllApps = settings.notifAllowAllApps,
                    onlyWhenLocked = settings.notifOnlyWhenLocked,
                    allowedPackages = settings.notifAllowedPackages
                )
            },
            musicEnabledProvider = { preferencesStore.state.value.musicBridgeEnabled },
            onCallNotification = { sbn ->
                if (!::incomingCallController.isInitialized) false
                else {
                    val title = sbn.notification.extras
                        ?.getCharSequence(android.app.Notification.EXTRA_TITLE)
                        ?.toString()
                    val ongoing = (sbn.notification.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0
                    incomingCallController.onCallNotificationPosted(title, ongoing)
                }
            }
        ).also { it.start(appScope) }
        uploadEngine = CommonUploadEngine(connectionManager)
        watchFaceAssetStore = WatchFaceAssetStore(this)
        watchFaceRenderer = MagicWfAssetRenderer(this, watchFaceAssetStore)
        watchFaceDeployer = MagicWatchFaceDeployer(connectionManager, uploadEngine)
        repository = BandRepository(
            profiles = HealthProfileDatabases(this, database),
            watchFaceDao = database.watchFaceDao(),
            connectionManager = connectionManager,
            uploadEngine = uploadEngine,
            watchFaceDeployer = watchFaceDeployer,
            dailyToolsBridge = dailyToolsBridge,
            preferences = preferencesStore
        )
        weather = WeatherCoordinator(this, connectionManager, preferencesStore, appScope).also { it.start() }
        incomingCallController = IncomingCallController(
            context = this,
            connection = connectionManager,
            preferences = preferencesStore,
            scope = appScope
        ).also { it.start() }
        calendarSync = CalendarSyncCoordinator(
            context = this,
            connection = connectionManager,
            uploadEngine = uploadEngine,
            preferences = preferencesStore,
            scope = appScope,
            isExtraPermissionGranted = { permissionId ->
                permissionId == ScheduleProtocol.PERMISSION_SEND_SMS &&
                    incomingCallController.hasSendSmsPermission() &&
                    preferencesStore.state.value.incomingCallEnabled
            }
        ).also { it.start() }
        connectionManager.onSessionPacket = { session, packet, isReply ->
            repository.acceptSwitchReport(session, packet, isReply)
            weather.onPacket(session, packet)
            calendarSync.onPacket(session, packet, isReply)
            incomingCallController.onPacket(session, packet, isReply)
        }
        syncCoordinator = BandSyncCoordinator(this, connectionManager, repository).also {
            it.start(appScope) { session ->
                weather.onConnection(session)
                calendarSync.onConnection(session)
                incomingCallController.onConnection(session)
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                weather.foreground = true
                syncCoordinator.refreshCalendar()
                syncCoordinator.onForeground(appScope)
                calendarSync.onForeground()
                incomingCallController.onForeground()
                connectionManager.connectFrom(BandConnectReason.FOREGROUND)
            }

            override fun onStop(owner: LifecycleOwner) {
                weather.foreground = false
            }
        })
    }
}
