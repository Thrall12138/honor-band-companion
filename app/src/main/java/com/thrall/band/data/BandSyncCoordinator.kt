package com.thrall.band.data

import android.content.Context
import android.text.format.DateFormat
import android.util.Log
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.protocol.HealthProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class BandSyncCoordinator(
    private val context: Context,
    private val connection: BandConnectionManager,
    private val repository: BandRepository
) {
    private val active = MutableStateFlow<SessionWork?>(null)
    private val _calendar = MutableStateFlow(PhoneCalendar.current())
    val calendar = _calendar.asStateFlow()

    fun refreshCalendar() {
        _calendar.value = PhoneCalendar.current()
    }

    fun start(scope: CoroutineScope) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.session.collectLatest { session ->
                if (session != null) {
                    try {
                        runSession(session)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w("BandCompanion", "SYNC_SESSION_ERROR", failure)
                    }
                }
            }
        }
    }

    suspend fun syncHealth(datasets: Set<SyncDataset> = healthDatasets): SyncReport {
        if (!connection.ensureConnected()) return SyncReport(false)
        val session = connection.session.value ?: return SyncReport(false)
        val work = withTimeoutOrNull(3_000L) { active.first { it?.session == session } }
            ?: return SyncReport(false)
        val result = CompletableDeferred<SyncReport>()
        work.enqueue(datasets, result)
        val report = result.await()
        return report.copy(outcomes = report.outcomes.filterKeys { it in datasets })
    }

    suspend fun calibrateTime(): Boolean {
        if (!connection.ensureConnected()) return false
        val session = connection.session.value ?: return false
        refreshCalendar()
        return repository.syncTime(session) { DateFormat.is24HourFormat(context) }
    }

    private suspend fun runSession(session: BandSession) {
        val work = SessionWork(session)
        active.value = work
        try {
            coroutineScope {
                val clockReady = CompletableDeferred<Unit>()
                launch(start = CoroutineStart.UNDISPATCHED) {
                    connection.incomingPackets.collect { packet ->
                        if (!packet.isEncrypted && packet.serviceId == 0x07 && packet.commandId == 0x0F) {
                            val bits = HealthProtocol.parseDataAvailability(packet.body) ?: return@collect
                            work.enqueue(datasetsForReport(bits))
                        }
                    }
                }
                work.enqueue(healthDatasets + setOf(SyncDataset.WORKOUT, SyncDataset.RECOVERY))
                launch {
                    try {
                        BandClockEvents(context).observe(onReady = { clockReady.complete(Unit) }) {
                            refreshCalendar()
                            repository.syncTime(session) { DateFormat.is24HourFormat(context) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w("BandCompanion", "CLOCK_EVENTS_ERROR", failure)
                    } finally {
                        clockReady.complete(Unit)
                    }
                }
                clockReady.await()
                repository.prepareSync(session)
                for (ignored in work.wake) {
                    val datasets = work.take()
                    if (datasets.isNotEmpty()) work.finish(repository.syncDatasets(session, datasets))
                }
            }
        } finally {
            work.close()
            active.value = null
        }
    }

    private class SessionWork(val session: BandSession) {
        val wake = Channel<Unit>(Channel.CONFLATED)
        private val pending = linkedSetOf<SyncDataset>()
        private val pendingWaiters = mutableListOf<CompletableDeferred<SyncReport>>()
        private val runningWaiters = mutableListOf<CompletableDeferred<SyncReport>>()
        private var running: Set<SyncDataset> = emptySet()
        private var closed = false

        @Synchronized
        fun enqueue(datasets: Set<SyncDataset>, waiter: CompletableDeferred<SyncReport>? = null) {
            if (closed) {
                waiter?.complete(SyncReport(false))
                return
            }
            if (datasets.isEmpty()) return
            if (waiter != null && running.containsAll(datasets)) {
                runningWaiters.add(waiter)
                return
            }
            pending.addAll(datasets)
            if (waiter != null) pendingWaiters.add(waiter)
            wake.trySend(Unit)
        }

        @Synchronized
        fun take(): Set<SyncDataset> {
            running = pending.toSet()
            pending.clear()
            runningWaiters.addAll(pendingWaiters)
            pendingWaiters.clear()
            return running
        }

        @Synchronized
        fun finish(report: SyncReport) {
            running = emptySet()
            runningWaiters.forEach { it.complete(report) }
            runningWaiters.clear()
        }

        @Synchronized
        fun close() {
            closed = true
            finish(SyncReport(false))
            pendingWaiters.forEach { it.complete(SyncReport(false)) }
            pendingWaiters.clear()
            wake.close()
        }
    }
}
