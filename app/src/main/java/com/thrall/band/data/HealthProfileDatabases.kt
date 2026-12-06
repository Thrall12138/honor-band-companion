package com.thrall.band.data

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.thrall.band.ble.normalizeBandAddress
import com.thrall.band.ble.normalizeBandAddressOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

private const val LEGACY_MERGE_PAGE_SIZE = 5_000
private const val DAILY_LEDGER_RETENTION_SEC = 14L * 86_400L
private val LEGACY_DB_REGEX = Regex("^band_health_([0-9A-Fa-f]{12})\\.db$")

internal data class DeviceDailyTotals(
    val steps: Int,
    val calories: Int,
    val distanceMeters: Int,
    val activeMinutes: Int,
    val climbMeters: Int
)

internal fun DailySummaryEntity.toDeviceTotals(): DeviceDailyTotals = DeviceDailyTotals(
    steps = totalSteps,
    calories = totalCalories,
    distanceMeters = totalDistanceMeters,
    activeMinutes = activeMinutes,
    climbMeters = climbHeightMeters
)

internal fun legacyProfileAddress(databaseName: String): String? {
    val hex = LEGACY_DB_REGEX.matchEntire(databaseName)?.groupValues?.get(1)?.uppercase() ?: return null
    return hex.chunked(2).joinToString(":")
}

internal fun namespacedWorkoutId(slot: Int, wireRecordId: Int): Int =
    ((slot and 0x7FFF) shl 16) or (wireRecordId and 0xFFFF)

internal fun workoutSlot(storedRecordId: Int): Int = (storedRecordId ushr 16) and 0x7FFF

internal fun wireWorkoutId(storedRecordId: Int): Int = storedRecordId and 0xFFFF

internal fun combineDailySummary(
    dayEpochSec: Long,
    previous: DailySummaryEntity?,
    existingByDevice: Map<String, DeviceDailyTotals>,
    seedOwner: String?,
    deviceKey: String,
    incoming: DeviceDailyTotals,
    restingHr: Int? = previous?.restingHr,
    updatedAtEpochSec: Long
): Pair<Map<String, DeviceDailyTotals>, DailySummaryEntity> {
    val key = normalizeBandAddress(deviceKey)
    val owner = normalizeBandAddressOrNull(seedOwner)
    val updated = existingByDevice.toMutableMap()
    if (updated.isEmpty() && previous != null) {
        val seedKey = if (owner != null && owner != key) owner else key
        updated[seedKey] = previous.toDeviceTotals()
    }
    updated[key] = incoming
    var steps = 0L
    var calories = 0L
    var distanceMeters = 0L
    var activeMinutes = 0L
    var climbMeters = 0L
    for (totals in updated.values) {
        steps += totals.steps.coerceAtLeast(0)
        calories += totals.calories.coerceAtLeast(0)
        distanceMeters += totals.distanceMeters.coerceAtLeast(0)
        activeMinutes += totals.activeMinutes.coerceAtLeast(0)
        climbMeters += totals.climbMeters.coerceAtLeast(0)
    }
    val summary = DailySummaryEntity(
        dayEpochSec = dayEpochSec,
        totalSteps = steps.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        totalCalories = calories.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        totalDistanceMeters = distanceMeters.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        activeMinutes = activeMinutes.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        climbHeightMeters = climbMeters.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        restingHr = restingHr ?: previous?.restingHr,
        updatedAtEpochSec = updatedAtEpochSec
    )
    return updated to summary
}

internal fun otherDevicesStepsForDay(
    existingByDevice: Map<String, DeviceDailyTotals>,
    previous: DailySummaryEntity?,
    seedOwner: String?,
    currentDeviceKey: String
): Long {
    val key = normalizeBandAddress(currentDeviceKey)
    val owner = normalizeBandAddressOrNull(seedOwner)
    if (existingByDevice.isNotEmpty()) {
        return existingByDevice.entries.filter { it.key != key }.sumOf { it.value.steps.coerceAtLeast(0).toLong() }
    }
    if (previous != null && owner != null && owner != key) {
        return previous.totalSteps.coerceAtLeast(0).toLong()
    }
    return 0L
}

internal suspend fun mergeLegacyBandData(
    mainDao: BandDao,
    legacyDao: BandDao,
    legacyAddress: String,
    legacySlot: Int,
    mergeDaily: suspend (DailySummaryEntity) -> DailySummaryEntity
) {
    val normalizedLegacy = normalizeBandAddress(legacyAddress)
    for (cursor in legacyDao.getAllSyncCursors()) {
        val cursorKey = normalizeBandAddressOrNull(cursor.deviceKey) ?: normalizedLegacy
        val prev = mainDao.syncCursor(cursorKey, cursor.dataset)
        if (prev == null || cursor.confirmedThrough > prev) {
            mainDao.putSyncCursor(BandSyncCursorEntity(cursorKey, cursor.dataset, cursor.confirmedThrough))
        }
    }

    for (row in legacyDao.getAllDailySummaries()) {
        mainDao.upsertDailySummary(mergeDaily(row))
    }

    copyPaged(
        firstPage = { legacyDao.getMinuteSamplesFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getMinuteSamplesAfter(last.epochMinuteSec, last.metricCode, LEGACY_MERGE_PAGE_SIZE) }
    ) { page -> mainDao.restoreMinuteSamples(page) }

    copyPaged(
        firstPage = { legacyDao.getSleepSegmentsFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getSleepSegmentsAfter(last.sessionDaySec, last.startEpochSec, LEGACY_MERGE_PAGE_SIZE) }
    ) { page -> mainDao.restoreSleepSegments(page) }

    for (session in legacyDao.getAllSleepSessions()) {
        val existingSleep = mainDao.getSleepSessionByDay(session.sessionDaySec)
        if (existingSleep == null) {
            mainDao.upsertSleepSession(session)
        } else {
            val legacyPrimary = session.deepMinutes + session.lightMinutes + session.remMinutes
            val existingPrimary = existingSleep.deepMinutes + existingSleep.lightMinutes + existingSleep.remMinutes
            when {
                legacyPrimary > existingPrimary -> mainDao.upsertSleepSession(
                    session.copy(napMinutes = maxOf(existingSleep.napMinutes, session.napMinutes))
                )
                session.napMinutes > existingSleep.napMinutes -> mainDao.upsertSleepSession(
                    existingSleep.copy(napMinutes = session.napMinutes)
                )
            }
        }
    }

    val hrvSamples = legacyDao.getAllHrvSamples()
    if (hrvSamples.isNotEmpty()) mainDao.restoreHrvSamples(hrvSamples)

    copyPaged(
        firstPage = { legacyDao.getIntensityStatesFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getIntensityStatesAfter(last.startEpochSec, LEGACY_MERGE_PAGE_SIZE) }
    ) { page -> mainDao.restoreIntensityStates(page) }

    val workouts = legacyDao.getAllWorkouts().map { workout ->
        workout.copy(recordId = namespacedWorkoutId(legacySlot, wireWorkoutId(workout.recordId)))
    }
    if (workouts.isNotEmpty()) mainDao.restoreWorkouts(workouts)

    copyPaged(
        firstPage = { legacyDao.getWorkoutPacesFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getWorkoutPacesAfter(last.recordId, last.pointIndex, LEGACY_MERGE_PAGE_SIZE) }
    ) { page ->
        mainDao.restoreWorkoutPaces(page.map { pace ->
            pace.copy(recordId = namespacedWorkoutId(legacySlot, wireWorkoutId(pace.recordId)))
        })
    }

    copyPaged(
        firstPage = { legacyDao.getWorkoutDetailPointsFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getWorkoutDetailPointsAfter(last.recordId, last.epochSec, LEGACY_MERGE_PAGE_SIZE) }
    ) { page ->
        mainDao.restoreWorkoutDetailPoints(page.map { point ->
            point.copy(recordId = namespacedWorkoutId(legacySlot, wireWorkoutId(point.recordId)))
        })
    }

    copyPaged(
        firstPage = { legacyDao.getWorkoutRecoveryFirstPage(LEGACY_MERGE_PAGE_SIZE) },
        nextPage = { last -> legacyDao.getWorkoutRecoveryAfter(last.recordId, last.startEpochSec, LEGACY_MERGE_PAGE_SIZE) }
    ) { page ->
        mainDao.restoreWorkoutRecovery(page.map { recovery ->
            recovery.copy(recordId = namespacedWorkoutId(legacySlot, wireWorkoutId(recovery.recordId)))
        })
    }
}

private suspend inline fun <T> copyPaged(
    firstPage: suspend () -> List<T>,
    nextPage: suspend (T) -> List<T>,
    write: suspend (List<T>) -> Unit
) {
    var page = firstPage()
    while (page.isNotEmpty()) {
        write(page)
        if (page.size < LEGACY_MERGE_PAGE_SIZE) break
        page = nextPage(page.last())
    }
}

internal class HealthProfileDatabases(context: Context, private val existing: AppDatabase) {
    private val context = context.applicationContext
    private val preferences = this.context.getSharedPreferences("band_history_owner", Context.MODE_PRIVATE)
    private val lock = Mutex()
    @Volatile
    private var ready = false

    suspend fun database(): AppDatabase {
        if (ready) return existing
        return lock.withLock {
            if (!ready) {
                ensureOwnerLocked()
                val legacyFiles = context.databaseList()
                    .mapNotNull { name -> legacyProfileAddress(name)?.let { name to it } }
                    .sortedBy { it.first }
                var mergedCount = 0
                val mainDao = existing.bandDao()
                for ((dbName, legacyAddress) in legacyFiles) {
                    val legacySlot = slotForLocked(legacyAddress)
                    val legacyDb = AppDatabase.open(context, dbName)
                    try {
                        existing.withTransaction {
                            mergeLegacyBandData(mainDao, legacyDb.bandDao(), legacyAddress, legacySlot) { row ->
                                val previous = mainDao.getDailySummary(row.dayEpochSec)
                                combineDailySummaryLocked(
                                    dayEpochSec = row.dayEpochSec,
                                    previous = previous,
                                    deviceKey = legacyAddress,
                                    incoming = row.toDeviceTotals(),
                                    restingHr = row.restingHr ?: previous?.restingHr,
                                    updatedAtEpochSec = maxOf(row.updatedAtEpochSec, previous?.updatedAtEpochSec ?: 0L)
                                )
                            }
                        }
                    } finally {
                        legacyDb.close()
                    }
                    if (context.deleteDatabase(dbName)) mergedCount++
                }
                if (mergedCount > 0) Log.i("BandCompanion", "HEALTH_DB_MERGED count=$mergedCount")
                ready = true
            }
            existing
        }
    }

    suspend fun slotFor(address: String?): Int {
        database()
        val normalized = normalizeBandAddressOrNull(address) ?: return 0
        return lock.withLock { slotForLocked(normalized) }
    }

    suspend fun otherDevicesStepsForDay(dayEpochSec: Long, currentDeviceKey: String, previous: DailySummaryEntity?): Long {
        database()
        return lock.withLock {
            val owner = ensureOwnerLocked()
            val byDevice = loadDailyLedger()[dayEpochSec].orEmpty()
            com.thrall.band.data.otherDevicesStepsForDay(byDevice, previous, owner, currentDeviceKey)
        }
    }

    suspend fun recordDailySummary(
        dayEpochSec: Long,
        deviceKey: String,
        previous: DailySummaryEntity?,
        incoming: DeviceDailyTotals,
        updatedAtEpochSec: Long
    ): DailySummaryEntity {
        database()
        return lock.withLock {
            combineDailySummaryLocked(
                dayEpochSec = dayEpochSec,
                previous = previous,
                deviceKey = deviceKey,
                incoming = incoming,
                restingHr = previous?.restingHr,
                updatedAtEpochSec = updatedAtEpochSec
            )
        }
    }

    private suspend fun ensureOwnerLocked(): String? {
        val saved = normalizeBandAddressOrNull(preferences.getString("address", null))
        if (saved != null) return saved
        val inferred = existing.bandDao().allSyncTargets().mapNotNull(::normalizeBandAddressOrNull).distinct().singleOrNull()
        if (inferred != null) {
            preferences.edit().putString("address", inferred).apply()
            val slots = loadSlots().toMutableMap()
            if (slots[inferred] != 0) {
                slots[inferred] = 0
                saveSlots(slots)
            }
        }
        return inferred
    }

    private suspend fun slotForLocked(normalizedAddress: String): Int {
        val owner = ensureOwnerLocked()
        val slots = loadSlots().toMutableMap()
        if (owner == null) {
            preferences.edit().putString("address", normalizedAddress).apply()
            slots[normalizedAddress] = 0
            saveSlots(slots)
            return 0
        }
        if (normalizedAddress == owner) {
            if (slots[owner] != 0) {
                slots[owner] = 0
                saveSlots(slots)
            }
            return 0
        }
        slots[normalizedAddress]?.let { return it }
        if (slots[owner] != 0) slots[owner] = 0
        val nextSlot = ((slots.values.maxOrNull() ?: 0) + 1).coerceAtMost(0x7FFF)
        slots[normalizedAddress] = nextSlot
        saveSlots(slots)
        return nextSlot
    }

    private suspend fun combineDailySummaryLocked(
        dayEpochSec: Long,
        previous: DailySummaryEntity?,
        deviceKey: String,
        incoming: DeviceDailyTotals,
        restingHr: Int?,
        updatedAtEpochSec: Long
    ): DailySummaryEntity {
        val owner = ensureOwnerLocked()
        val ledger = loadDailyLedger().toMutableMap()
        val existingDay = ledger[dayEpochSec].orEmpty()
        val (updatedDay, combined) = combineDailySummary(
            dayEpochSec = dayEpochSec,
            previous = previous,
            existingByDevice = existingDay,
            seedOwner = owner,
            deviceKey = deviceKey,
            incoming = incoming,
            restingHr = restingHr,
            updatedAtEpochSec = updatedAtEpochSec
        )
        ledger[dayEpochSec] = updatedDay
        val cutoff = (ledger.keys.maxOrNull() ?: dayEpochSec) - DAILY_LEDGER_RETENTION_SEC
        val pruned = ledger.filterKeys { it >= cutoff }
        saveDailyLedger(pruned)
        return combined
    }

    private fun loadSlots(): Map<String, Int> {
        val raw = preferences.getString("slots", null) ?: return emptyMap()
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
        return buildMap {
            for ((key, value) in obj) {
                val address = normalizeBandAddressOrNull(key) ?: continue
                val slot = (value as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..0x7FFF } ?: continue
                put(address, slot)
            }
        }
    }

    private fun saveSlots(slots: Map<String, Int>) {
        val encoded = JsonObject(slots.mapValues { JsonPrimitive(it.value) }).toString()
        preferences.edit().putString("slots", encoded).apply()
    }

    private fun loadDailyLedger(): Map<Long, Map<String, DeviceDailyTotals>> {
        val raw = preferences.getString("daily_device_totals", null) ?: return emptyMap()
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
        return buildMap {
            for ((dayKey, dayElement) in root) {
                val daySec = dayKey.toLongOrNull() ?: continue
                val devicesObj = dayElement as? JsonObject ?: continue
                val deviceMap = buildMap {
                    for ((addrKey, totalsElement) in devicesObj) {
                        val address = normalizeBandAddressOrNull(addrKey) ?: continue
                        val obj = totalsElement as? JsonObject ?: continue
                        val steps = obj.intField("steps") ?: continue
                        val calories = obj.intField("cal") ?: continue
                        val distanceMeters = obj.intField("dist") ?: continue
                        val activeMinutes = obj.intField("active") ?: continue
                        val climbMeters = obj.intField("climb") ?: continue
                        put(address, DeviceDailyTotals(steps, calories, distanceMeters, activeMinutes, climbMeters))
                    }
                }
                if (deviceMap.isNotEmpty()) put(daySec, deviceMap)
            }
        }
    }

    private fun saveDailyLedger(ledger: Map<Long, Map<String, DeviceDailyTotals>>) {
        val encoded = JsonObject(
            ledger.entries.associate { (daySec, devices) ->
                daySec.toString() to JsonObject(
                    devices.entries.associate { (address, totals) ->
                        address to JsonObject(
                            mapOf(
                                "steps" to JsonPrimitive(totals.steps),
                                "cal" to JsonPrimitive(totals.calories),
                                "dist" to JsonPrimitive(totals.distanceMeters),
                                "active" to JsonPrimitive(totals.activeMinutes),
                                "climb" to JsonPrimitive(totals.climbMeters)
                            )
                        )
                    }
                )
            }
        ).toString()
        preferences.edit().putString("daily_device_totals", encoded).apply()
    }

    private fun JsonObject.intField(name: String): Int? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
}
