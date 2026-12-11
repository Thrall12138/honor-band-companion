package com.thrall.band.calendar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.protocol.CommonUploadEngine
import com.thrall.band.ble.protocol.DailyScheduleSummary
import com.thrall.band.ble.protocol.ScheduleProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.data.DevicePreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class CalendarSyncCoordinator(
    private val context: Context,
    private val connection: BandConnectionManager,
    private val uploadEngine: CommonUploadEngine,
    private val preferences: DevicePreferencesStore,
    private val scope: CoroutineScope,
    private val isExtraPermissionGranted: (Int) -> Boolean = { false }
) {
    private companion object {
        const val TAG = "BandCompanion"
        const val OBSERVER_DEBOUNCE_MS = 2_000L
    }

    private val started = AtomicBoolean(false)
    private val syncMutex = Mutex()
    private val cachedDays = ConcurrentHashMap<String, DailyScheduleSummary>()
    @Volatile
    private var lastSyncedSignature: String? = null
    @Volatile
    private var lastSyncedSessionGen = -1L
    private var debounceJob: Job? = null

    fun hasCalendarPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                debounceJob?.cancel()
                debounceJob = scope.launch {
                    delay(OBSERVER_DEBOUNCE_MS)
                    syncIfActive(force = false)
                }
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        }.onFailure { Log.w(TAG, "CALENDAR_OBSERVER_UNAVAILABLE") }
    }

    fun onConnection(session: BandSession) {
        scope.launch {
            val transport = connection.transportFor(session)
            if (preferences.state.value.scheduleEnabled == null) {
                transport.request(SettingProtocol.buildQueryDeviceSwitchStatusRequest(), timeoutMs = 2_500L)
            }
            if (preferences.state.value.scheduleEnabled == true && hasCalendarPermission()) {
                syncScheduleIndex(session, force = true)
            }
        }
    }

    fun onForeground() {
        scope.launch {
            syncIfActive(force = false)
        }
    }

    suspend fun syncNow(): Boolean {
        val session = connection.session.value ?: return false
        return syncScheduleIndex(session, force = true)
    }

    fun onPacket(session: BandSession, packet: MbbPacket, isReply: Boolean) {
        if (packet.isEncrypted) return
        if (!isReply && packet.serviceId == ScheduleProtocol.SVC_SETTING &&
            packet.commandId == ScheduleProtocol.CMD_APP_PERMISSION_QUERY
        ) {
            val perms = ScheduleProtocol.parseAppPermissionQuery(packet) ?: return
            val calendarGranted = hasCalendarPermission() && preferences.state.value.scheduleEnabled != false
            val granted = perms.filter { id ->
                when (id) {
                    ScheduleProtocol.PERMISSION_CALENDAR -> calendarGranted
                    else -> isExtraPermissionGranted(id)
                }
            }
            scope.launch {
                connection.transportFor(session)
                    .sendNoReply(ScheduleProtocol.buildAppPermissionResponse(perms, granted))
            }
            return
        }
        if (!isReply && packet.serviceId == ScheduleProtocol.SVC_SETTING &&
            packet.commandId == ScheduleProtocol.CMD_SCHEDULE_QUERY
        ) {
            val dateStr = ScheduleProtocol.parseScheduleQuery(packet) ?: return
            scope.launch {
                val summary = queryOrEmptySummary(dateStr)
                connection.transportFor(session).sendNoReply(ScheduleProtocol.buildScheduleQueryResponse(summary))
            }
            return
        }
        if (!isReply && packet.serviceId == ScheduleProtocol.SVC_UPLOAD &&
            packet.commandId == ScheduleProtocol.CMD_SINGLE_FILE_REQUEST
        ) {
            val requested = ScheduleProtocol.parseScheduleFileRequest(packet) ?: return
            scope.launch {
                if (connection.session.value != session) return@launch
                if (!hasCalendarPermission() || preferences.state.value.scheduleEnabled == false) return@launch
                val today = LocalDate.now()
                val (index, targetDate) = CalendarScheduleBuilder.resolveScheduleDayIndex(requested, today)
                    ?: return@launch
                val dateStr = CalendarScheduleBuilder.formatDate(targetDate)
                val summary = cachedDays[dateStr] ?: buildDaySummary(targetDate).also { cachedDays[dateStr] = it }
                val bytes = summary.icsBytes.takeIf { it.isNotEmpty() }
                    ?: CalendarScheduleBuilder.buildEmptyVCalendarBytes()
                val res = uploadEngine.uploadFile(
                    fileName = "HonorCalendarSchedule${index}.ics",
                    fileBytes = bytes,
                    fileType = CommonUploadEngine.FILE_TYPE_SCHEDULE,
                    waitFor2801TimeoutMs = 0L
                )
                Log.i(TAG, "CALENDAR_ICS_UPLOAD index=$index events=${summary.eventCount} ok=${res.ok}")
            }
            return
        }
        if (!isReply && packet.serviceId == SettingProtocol.SVC_SETTING && packet.commandId == 0x9A) {
            val status = SettingProtocol.parseDeviceSwitchStatus(packet.body) ?: return
            val validMask = status.capMask and status.queryMask
            if ((validMask and 0x08) != 0 && (status.valMask and 0x08) != 0 && hasCalendarPermission()) {
                scope.launch {
                    syncScheduleIndex(session, force = false)
                }
            }
        }
    }

    private suspend fun syncIfActive(force: Boolean) {
        val session = connection.session.value ?: return
        if (preferences.state.value.scheduleEnabled == true && hasCalendarPermission()) {
            syncScheduleIndex(session, force)
        }
    }

    private suspend fun syncScheduleIndex(session: BandSession, force: Boolean): Boolean = syncMutex.withLock {
        if (connection.session.value != session) return@withLock false
        if (!hasCalendarPermission() || preferences.state.value.scheduleEnabled == false) return@withLock false
        val today = LocalDate.now()
        val days = (0L..6L).map { offset -> buildDaySummary(today.plusDays(offset)) }
        cachedDays.clear()
        days.forEach { cachedDays[it.date] = it }

        val signature = days.joinToString("|") { "${it.date}:${it.eventCount}:${it.sha256.toHex()}" }
        if (!force && session.generation == lastSyncedSessionGen && signature == lastSyncedSignature) {
            return@withLock true
        }
        val transport = connection.transportFor(session)
        if (!transport.ensureConnected()) return@withLock false
        val reply = transport.request(ScheduleProtocol.buildScheduleIndexUpdate(days), timeoutMs = 4_000L)
        val ok = reply != null && !reply.isEncrypted &&
            (reply.errorCode < 0 || reply.errorCode == SettingProtocol.STATUS_SUCCESS)
        if (ok) {
            lastSyncedSignature = signature
            lastSyncedSessionGen = session.generation
        }
        Log.i(TAG, "CALENDAR_INDEX_PUSH ok=$ok days=${days.count { it.eventCount > 0 }}")
        ok
    }

    private fun queryOrEmptySummary(dateStr: String): DailyScheduleSummary {
        if (!hasCalendarPermission() || preferences.state.value.scheduleEnabled == false) {
            return DailyScheduleSummary(dateStr, 0)
        }
        val today = LocalDate.now()
        val resolved = CalendarScheduleBuilder.resolveScheduleDayIndex(dateStr, today)
            ?: return DailyScheduleSummary(dateStr, 0)
        val summary = buildDaySummary(resolved.second)
        cachedDays[dateStr] = summary
        return summary
    }

    private fun buildDaySummary(date: LocalDate): DailyScheduleSummary {
        val events = CalendarScheduleBuilder.queryDailyEvents(context, date)
        return CalendarScheduleBuilder.buildDailyScheduleSummary(date, events)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
