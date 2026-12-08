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

    fun start(scope: CoroutineScope, onInitialized: (BandSession) -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.session.collectLatest { session ->
                if (session != null) {
                    try {
                        runSession(session, onInitialized)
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
        if (!connection.connectManually()) return SyncReport(false)
        val session = connection.session.value ?: return SyncReport(false)
        val work = withTimeoutOrNull(3_000L) { active.first { it?.session == session } }
            ?: return SyncReport(false)
        val result = CompletableDeferred<SyncReport>()
        work.enqueue(datasets, result)
        val report = result.await()
        return report.copy(outcomes = report.outcomes.filterKeys { it in datasets })
    }

    suspend fun calibrateTime(): Boolean {
        if (!connection.connectManually()) return false
        val session = connection.session.value ?: return false
        refreshCalendar()
        return repository.syncTime(session) { DateFormat.is24HourFormat(context) }
    }

    fun onForeground(scope: CoroutineScope) {
        val work = active.value ?: return
        if (connection.session.value != work.session) return
        scope.launch {
            if (!connection.transportFor(work.session).ensureConnected()) return@launch
            repository.refreshBattery(work.session, force = false)
            if (work.hasMotionWork() || !work.beginForegroundCheck()) return@launch
            try {
                val decision = repository.checkForegroundSteps(work.session)
                Log.i("BandCompanion", "FOREGROUND_STEPS decision=$decision")
                if (decision == ForegroundStepPull.STEP_DELTA_MET || decision == ForegroundStepPull.ELAPSED_ONLY) {
                    work.enqueueForegroundMotion()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("BandCompanion", "FOREGROUND_STEPS_ERROR", error)
            } finally {
                work.endForegroundCheck()
            }
        }
    }

    private suspend fun runSession(session: BandSession, onInitialized: (BandSession) -> Unit) {
        val work = SessionWork(session)
        active.value = work
        try {
            coroutineScope {
                val clockReady = CompletableDeferred<Unit>()
                launch(start = CoroutineStart.UNDISPATCHED) {
                    connection.incomingPackets.collect { packet ->
                        if (!packet.isEncrypted && packet.serviceId == 0x07 && packet.commandId == 0x0F) {
                            val bits = HealthProtocol.parseDataAvailability(packet.body) ?: return@collect
                            val datasets = datasetsForReport(bits)
                            Log.d("BandCompanion", "SYNC_NOTIFY tasks=$datasets")
                            work.enqueue(datasets)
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
                onInitialized(session)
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

    internal class SessionWork(val session: BandSession) {
        private data class Waiter(
            val remaining: MutableSet<SyncDataset>,
            val result: CompletableDeferred<SyncReport>,
            val outcomes: MutableMap<SyncDataset, SyncOutcome> = linkedMapOf()
        )

        val wake = Channel<Unit>(Channel.CONFLATED)
        private val pending = linkedSetOf<SyncDataset>()
        private val waiters = mutableListOf<Waiter>()
        private var running: Set<SyncDataset> = emptySet()
        private var closed = false
        private var checkingForeground = false

        @Synchronized
        fun hasMotionWork(): Boolean = SyncDataset.MOTION in pending || SyncDataset.MOTION in running

        @Synchronized
        fun beginForegroundCheck(): Boolean {
            if (closed || checkingForeground || hasMotionWork()) return false
            checkingForeground = true
            return true
        }

        @Synchronized
        fun endForegroundCheck() {
            checkingForeground = false
        }

        @Synchronized
        fun enqueueForegroundMotion() {
            if (!closed && !hasMotionWork()) enqueue(setOf(SyncDataset.MOTION))
        }

        @Synchronized
        fun enqueue(datasets: Set<SyncDataset>, waiter: CompletableDeferred<SyncReport>? = null) {
            if (closed) {
                waiter?.complete(SyncReport(false))
                return
            }
            if (datasets.isEmpty()) return
            if (waiter != null) {
                waiters.add(Waiter(datasets.toMutableSet(), waiter))
                pending.addAll(datasets - running)
            } else {
                // Reports arriving during an active read can carry samples newer than its window.
                pending.addAll(datasets)
            }
            if (pending.isNotEmpty()) wake.trySend(Unit)
        }

        @Synchronized
        fun take(): Set<SyncDataset> {
            running = pending.toSet()
            pending.clear()
            return running
        }

        @Synchronized
        fun finish(report: SyncReport) {
            val completed = running
            running = emptySet()
            val iterator = waiters.iterator()
            while (iterator.hasNext()) {
                val waiter = iterator.next()
                report.outcomes.forEach { (dataset, outcome) ->
                    if (dataset in waiter.remaining) waiter.outcomes[dataset] = outcome
                }
                waiter.remaining.removeAll(completed)
                if (!report.connected || waiter.remaining.isEmpty() || waiter.result.isCancelled) {
                    iterator.remove()
                    waiter.result.complete(SyncReport(report.connected, waiter.outcomes.toMap()))
                }
            }
        }

        @Synchronized
        fun close() {
            closed = true
            finish(SyncReport(false))
            wake.close()
        }
    }
}
