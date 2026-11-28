package com.thrall.band.data

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class HealthProfileDatabases(context: Context, private val existing: AppDatabase) {
    private val context = context.applicationContext
    private val preferences = context.getSharedPreferences("band_history_owner", Context.MODE_PRIVATE)
    private val databases = mutableMapOf<String, AppDatabase>()
    private val lock = Mutex()

    suspend fun forTarget(address: String?): AppDatabase {
        if (address == null) return existing
        return lock.withLock {
            val owner = preferences.getString("address", null)
                ?: (existing.bandDao().previousSyncTargets().singleOrNull() ?: address).also {
                    preferences.edit().putString("address", it).apply()
                }
            if (owner.equals(address, ignoreCase = true)) existing
            else databases.getOrPut(address) {
                AppDatabase.open(context, "band_health_${address.replace(":", "")}.db")
            }
        }
    }
}
