package dev.honorband.companion

import android.app.Application
import dev.honorband.companion.ble.BandConnectionManager
import dev.honorband.companion.ble.protocol.CommonUploadEngine
import dev.honorband.companion.ble.protocol.MagicWatchFaceDeployer
import dev.honorband.companion.data.AppDatabase
import dev.honorband.companion.data.BandRepository
import dev.honorband.companion.data.DevicePreferencesStore
import dev.honorband.companion.watchface.MagicWfAssetRenderer
import dev.honorband.companion.watchface.WatchFaceAssetStore

class BandCompanionApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var preferencesStore: DevicePreferencesStore
        private set
    lateinit var connectionManager: BandConnectionManager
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

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferencesStore = DevicePreferencesStore(this)
        connectionManager = BandConnectionManager(this)
        uploadEngine = CommonUploadEngine(connectionManager)
        watchFaceAssetStore = WatchFaceAssetStore(this)
        watchFaceRenderer = MagicWfAssetRenderer(this, watchFaceAssetStore)
        watchFaceDeployer = MagicWatchFaceDeployer(connectionManager, uploadEngine)
        if (preferencesStore.state.value.isPaused) {
            connectionManager.setPaused(true)
        }
        repository = BandRepository(
            dao = database.bandDao(),
            watchFaceDao = database.watchFaceDao(),
            connectionManager = connectionManager,
            uploadEngine = uploadEngine,
            watchFaceDeployer = watchFaceDeployer,
            preferences = preferencesStore
        )
    }
}
