package com.thrall.band

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandDailyToolsBridge
import com.thrall.band.ble.BandConnectReason
import com.thrall.band.ble.NotificationFilterConfig
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.MagicWatchFaceDeployer
import com.thrall.band.data.AppDatabase
import com.thrall.band.data.BandRepository
import com.thrall.band.data.BandSyncCoordinator
import com.thrall.band.data.HealthProfileDatabases
import com.thrall.band.data.DevicePreferencesStore
import com.thrall.band.data.AppearanceStore
import com.thrall.band.watchface.MagicWfAssetRenderer
import com.thrall.band.watchface.WatchFaceAssetStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class BandCompanionApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set
    lateinit var preferencesStore: DevicePreferencesStore
        private set
    lateinit var appearanceStore: AppearanceStore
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

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferencesStore = DevicePreferencesStore(this)
        appearanceStore = AppearanceStore(this)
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
            musicEnabledProvider = { preferencesStore.state.value.musicBridgeEnabled }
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
        syncCoordinator = BandSyncCoordinator(this, connectionManager, repository).also { it.start(appScope) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                syncCoordinator.refreshCalendar()
                syncCoordinator.onForeground(appScope)
                connectionManager.connectFrom(BandConnectReason.FOREGROUND)
            }
        })
        appScope.launch {
            connectionManager.incomingPackets.collect { packet ->
                if (!packet.isEncrypted && packet.serviceId == 0x0F && packet.commandId == 0x04) {
                    val body = TlvCursor(packet.body)
                    if (body.next() && body.tag == 0x01 && body.len == 1 && body.asInt() == 1) {
                        repository.respondToWeatherRequest()
                    }
                }
            }
        }
    }
}
