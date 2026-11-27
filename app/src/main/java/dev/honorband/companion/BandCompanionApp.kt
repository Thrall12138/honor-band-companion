package dev.honorband.companion

import android.app.Application
import dev.honorband.companion.ble.BandConnectionManager
import dev.honorband.companion.data.AppDatabase
import dev.honorband.companion.data.BandRepository
import dev.honorband.companion.data.DevicePreferencesStore

class BandCompanionApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var preferencesStore: DevicePreferencesStore
        private set
    lateinit var connectionManager: BandConnectionManager
        private set
    lateinit var repository: BandRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferencesStore = DevicePreferencesStore(this)
        connectionManager = BandConnectionManager(this)
        if (preferencesStore.state.value.isPaused) {
            connectionManager.setPaused(true)
        }
        repository = BandRepository(
            dao = database.bandDao(),
            connectionManager = connectionManager,
            preferences = preferencesStore
        )
    }
}
