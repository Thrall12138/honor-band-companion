package com.thrall.band.data

import android.content.Context
import com.thrall.band.ble.normalizeBandAddress
import com.thrall.band.ble.normalizeBandAddressOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun resolveProfileDatabaseName(
    normalizedAddress: String,
    existingDatabaseNames: Collection<String> = emptyList()
): String {
    val canonical = "band_health_${normalizedAddress.replace(":", "")}.db"
    return existingDatabaseNames.firstOrNull { it.equals(canonical, ignoreCase = true) } ?: canonical
}

internal class HealthProfileDatabases(context: Context, private val existing: AppDatabase) {
    private val context = context.applicationContext
    private val preferences = context.getSharedPreferences("band_history_owner", Context.MODE_PRIVATE)
    private val databases = mutableMapOf<String, AppDatabase>()
    private val lock = Mutex()

    suspend fun forTarget(address: String?): AppDatabase {
        val normalized = normalizeBandAddressOrNull(address) ?: return existing
        return lock.withLock {
            val savedOwner = normalizeBandAddressOrNull(preferences.getString("address", null))
            val owner = savedOwner
                ?: (existing.bandDao().previousSyncTargets().map(::normalizeBandAddress).distinct().singleOrNull() ?: normalized)
                    .also { preferences.edit().putString("address", it).apply() }
            if (owner == normalized) existing
            else databases.getOrPut(normalized) {
                val dbName = resolveProfileDatabaseName(normalized, context.databaseList().asList())
                AppDatabase.open(context, dbName)
            }
        }
    }
}
