package com.thrall.band.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.thrall.band.ble.protocol.LinkNegotiationResult
import com.thrall.band.ble.protocol.SettingProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    NEGOTIATING,
    READY,
    PERMISSION_REQUIRED,
    BAND_NOT_FOUND
}

internal data class BandSession(val generation: Long, val deviceKey: String)

class BandConnectionManager(private val context: Context) : BandTransport {
    private companion object {
        const val TAG = "BandCompanion"
        const val ATTEMPT_TIMEOUT_MS = 15_000L
        const val TARGET_ADDRESS = "paired_address"
    }

    private enum class Phase { CONNECTING, DISCOVERING, WAITING_MTU, ENABLING_RX, NEGOTIATING, READY }

    private class ConnectionRound(val device: BluetoothDevice, val address: String, val reason: BandConnectReason) {
        val result = CompletableDeferred<Boolean>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var waiting = false
        var job: Job? = null
    }

    private class Link(val gatt: BluetoothGatt, val address: String) {
        val ready = CompletableDeferred<Boolean>()
        var phase = Phase.CONNECTING
        var descriptor: BluetoothGattDescriptor? = null
        var sentNegotiation = false
        var negotiation: LinkNegotiationResult? = null
    }

    private data class PendingReply(val gatt: BluetoothGatt, val key: Int, val result: CompletableDeferred<MbbPacket?>)
    private data class PendingWrite(val gatt: BluetoothGatt, val result: CompletableDeferred<Int>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val preferences = context.getSharedPreferences("band_target", Context.MODE_PRIVATE)
    private val requestMutex = Mutex()
    private val writeMutex = Mutex()
    private val pendingReply = AtomicReference<PendingReply?>()
    private val pendingWrite = AtomicReference<PendingWrite?>()
    private val assembler = LinkV2StreamAssembler(
        onPacket = ::handleIncomingPacket,
        onProtocolWarning = { Log.w(TAG, "RX_WARN code=$it") }
    )

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()
    private val _session = MutableStateFlow<BandSession?>(null)
    internal val session = _session.asStateFlow()
    private val _target = MutableStateFlow(normalizeBandAddressOrNull(preferences.getString(TARGET_ADDRESS, null)))
    internal val target = _target.asStateFlow()
    private val _pairedBands = MutableStateFlow<List<PairedBand>>(emptyList())
    val pairedBands = _pairedBands.asStateFlow()
    private var sessionGeneration = 0L
    private var link: Link? = null
    private var round: ConnectionRound? = null
    private var automaticAttemptsExhausted = false

    private val _incomingPackets = MutableSharedFlow<MbbPacket>(extraBufferCapacity = 64)
    override val incomingPackets: SharedFlow<MbbPacket> = _incomingPackets.asSharedFlow()
    internal var onSessionPacket: ((BandSession, MbbPacket, Boolean) -> Unit)? = null

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var txChar: BluetoothGattCharacteristic? = null
    @Volatile private var attMtuSize = 23
    @Volatile private var linkMtuSize = 495
    @Volatile private var maxFrameSize = 1018
    @Volatile private var failedWriteGatt: BluetoothGatt? = null

    internal fun connectFrom(reason: BandConnectReason) {
        scope.launch { beginRound(reason) }
    }

    suspend fun connectManually(): Boolean = connectFor(BandConnectReason.MANUAL)

    override suspend fun ensureConnected(): Boolean = connectFor(BandConnectReason.OPERATION)

    private suspend fun connectFor(reason: BandConnectReason): Boolean {
        val completion = withContext(Dispatchers.Main.immediate) { beginRound(reason) } ?: return false
        return completion.await()
    }

    internal fun onAdapterState(state: Int) {
        scope.launch {
            when (state) {
                BluetoothAdapter.STATE_ON -> beginRound(BandConnectReason.BLUETOOTH_ON)
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    cancelRound()
                    releaseLink()
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }
        }
    }

    internal fun onAclConnected(address: String?) {
        scope.launch {
            val bonded = readPairedDevices()
            if (bonded == null) {
                losePermission()
                return@launch
            }
            if (!eligibleAclTarget(address, _target.value, bonded.keys)) {
                Log.d(TAG, "BAND_ACL_IGNORED")
                return@launch
            }
            Log.i(TAG, "BAND_ACL_TARGET")
            beginRound(BandConnectReason.TARGET_ACL)
        }
    }

    internal fun onBondState(address: String?, bonded: Boolean) {
        scope.launch {
            refreshPairedBands()
            val normalized = normalizeBandAddressOrNull(address) ?: return@launch
            if (!bonded && normalized == _target.value) {
                cancelRound()
                releaseLink()
                _connectionState.value = ConnectionState.BAND_NOT_FOUND
                Log.i(TAG, "BAND_TARGET_UNPAIRED")
            } else if (bonded) {
                onAclConnected(normalized)
            }
        }
    }

    suspend fun refreshPairedBands() {
        val bands = withContext(Dispatchers.IO) { readPairedDevices()?.keys.orEmpty().toList() }
        _pairedBands.value = if (hasPermission()) bands else emptyList()
    }

    internal suspend fun selectBand(address: String): Boolean = withContext(Dispatchers.Main.immediate) {
        val normalized = normalizeBandAddressOrNull(address) ?: return@withContext false
        val paired = readPairedDevices()?.keys.orEmpty()
        val selected = paired.firstOrNull { normalizeBandAddress(it.address) == normalized } ?: return@withContext false
        val canonical = normalizeBandAddress(selected.address)
        if (canonical != _target.value) {
            cancelRound()
            releaseLink()
            saveTarget(canonical)
            _connectionState.value = ConnectionState.DISCONNECTED
            Log.i(TAG, "BAND_TARGET_CHANGED")
        }
        beginRound(BandConnectReason.TARGET_SELECTED)
        true
    }

    private fun saveTarget(address: String) {
        val normalized = normalizeBandAddress(address)
        preferences.edit().putString(TARGET_ADDRESS, normalized).apply()
        _target.value = normalized
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    private fun readPairedDevices(): Map<PairedBand, BluetoothDevice>? {
        if (!hasPermission()) return null
        val adapter = adapter() ?: return emptyMap()
        return try {
            adapter.bondedDevices.mapNotNull { device ->
                val address = normalizeBandAddress(device.address)
                val name = device.name
                if (address == _target.value) {
                    PairedBand(address, name ?: "荣耀手环 11 Pro") to device
                } else {
                    name?.takeIf(::isSupportedBandName)?.let { PairedBand(address, it) to device }
                }
            }.sortedWith(compareBy({ it.first.name }, { it.first.address })).toMap()
        } catch (_: SecurityException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun beginRound(reason: BandConnectReason): CompletableDeferred<Boolean>? {
        if (!hasPermission()) {
            losePermission()
            return null
        }
        if (adapter()?.isEnabled != true) {
            cancelRound()
            releaseLink()
            _connectionState.value = ConnectionState.DISCONNECTED
            return null
        }
        if (_session.value != null) return CompletableDeferred(true)
        round?.let { active ->
            if (active.waiting && reason.expedites) active.wake.trySend(Unit)
            return active.result
        }
        if (reason == BandConnectReason.OPERATION && automaticAttemptsExhausted) return null

        val paired = readPairedDevices()
        if (paired == null) {
            losePermission()
            return null
        }
        _pairedBands.value = paired.keys.toList()
        val selection = resolveBandTarget(_target.value, paired.keys)
        val device = selection?.let(paired::get)
        if (selection == null || device == null) {
            _connectionState.value = ConnectionState.BAND_NOT_FOUND
            Log.i(TAG, "BAND_TARGET_UNAVAILABLE choices=${paired.size}")
            return null
        }
        if (_target.value == null) saveTarget(selection.address)
        automaticAttemptsExhausted = false
        val active = ConnectionRound(device, selection.address, reason)
        round = active
        _connectionState.value = ConnectionState.CONNECTING
        active.job = scope.launch { runRound(active) }
        return active.result
    }

    @SuppressLint("MissingPermission")
    private suspend fun runRound(active: ConnectionRound) {
        try {
            for ((index, delayMs) in active.reason.delaysMs.withIndex()) {
                _connectionState.value = ConnectionState.CONNECTING
                if (delayMs > 0) {
                    active.waiting = true
                    try {
                        withTimeoutOrNull(delayMs) { active.wake.receive() }
                    } finally {
                        active.waiting = false
                    }
                }
                if (round !== active || _target.value != active.address) return
                if (!hasPermission()) {
                    losePermission()
                    return
                }
                if (adapter()?.isEnabled != true) return
                if (readPairedDevices()?.keys?.none { it.address == active.address } != false) {
                    _connectionState.value = ConnectionState.BAND_NOT_FOUND
                    return
                }
                Log.i(TAG, "BAND_CONNECT_ATTEMPT cause=${active.reason} attempt=${index + 1}")
                val connection = try {
                    active.device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                } catch (_: SecurityException) {
                    losePermission()
                    return
                }
                if (connection == null) {
                    Log.w(TAG, "BAND_GATT_CREATE_FAILED")
                    continue
                }
                val attempt = Link(connection, active.address)
                link = attempt
                gatt = connection
                val connected = withTimeoutOrNull(ATTEMPT_TIMEOUT_MS) { attempt.ready.await() }
                if (connected == true && link === attempt && _session.value != null) {
                    active.result.complete(true)
                    return
                }
                if (link === attempt) releaseLink()
                if (connected == null) Log.w(TAG, "BAND_HANDSHAKE_TIMEOUT phase=${attempt.phase}")
            }
            automaticAttemptsExhausted = true
            Log.i(TAG, "BAND_CONNECT_EXHAUSTED cause=${active.reason}")
        } finally {
            if (round === active) {
                round = null
                if (_session.value == null && _connectionState.value != ConnectionState.PERMISSION_REQUIRED &&
                    _connectionState.value != ConnectionState.BAND_NOT_FOUND) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }
            active.wake.close()
            active.result.complete(false)
        }
    }

    private fun cancelRound() {
        val active = round ?: return
        round = null
        active.job?.cancel()
        active.wake.close()
        active.result.complete(false)
    }

    private fun losePermission() {
        cancelRound()
        releaseLink()
        _pairedBands.value = emptyList()
        _connectionState.value = ConnectionState.PERMISSION_REQUIRED
        Log.w(TAG, "BAND_PERMISSION_MISSING")
    }

    override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
        if (mbbPayload.size < 2 || !ensureConnected()) return null
        return requestInSession(session.value ?: return null, mbbPayload, timeoutMs)
    }

    internal fun transportFor(session: BandSession): BandTransport = object : BandTransport {
        override val incomingPackets = this@BandConnectionManager.incomingPackets
        override suspend fun ensureConnected() = sessionIsCurrent(session)
        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long) =
            requestInSession(session, mbbPayload, timeoutMs)
        override suspend fun sendNoReply(mbbPayload: ByteArray) = sendInSession(session, mbbPayload)
    }

    private fun sessionIsCurrent(session: BandSession): Boolean {
        if (this.session.value != session) return false
        if (hasPermission()) return true
        scope.launch { if (this@BandConnectionManager.session.value == session) losePermission() }
        return false
    }

    private suspend fun requestInSession(session: BandSession, payload: ByteArray, timeoutMs: Long): MbbPacket? {
        if (payload.size < 2) return null
        return requestMutex.withLock {
            if (!sessionIsCurrent(session)) return@withLock null
            val connection = gatt ?: return@withLock null
            val characteristic = txChar ?: return@withLock null
            val service = payload[0].toInt() and 0xff
            val command = payload[1].toInt() and 0xff
            val reply = PendingReply(connection, (service shl 8) or command, CompletableDeferred())
            pendingReply.set(reply)
            try {
                if (!writePayload(connection, characteristic, payload)) return@withLock null
                withTimeoutOrNull(timeoutMs) { reply.result.await() }.takeIf { sessionIsCurrent(session) }.also {
                    if (!reply.result.isCompleted) Log.w(TAG, "REQ_TIMEOUT svc=$service cmd=$command")
                }
            } finally {
                pendingReply.compareAndSet(reply, null)
            }
        }
    }

    override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
        return sendInSession(session.value ?: return false, mbbPayload)
    }

    private suspend fun sendInSession(session: BandSession, payload: ByteArray): Boolean {
        if (payload.size < 2 || !sessionIsCurrent(session)) return false
        val connection = gatt ?: return false
        val characteristic = txChar ?: return false
        return writePayload(connection, characteristic, payload)
    }

    private suspend fun writePayload(
        connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, payload: ByteArray
    ): Boolean = writeMutex.withLock {
        if (gatt !== connection || txChar !== characteristic || failedWriteGatt === connection) return@withLock false
        val frames = LinkV2Codec.pack(payload, maxFrameSize)
        val limit = minOf((attMtuSize - 3).coerceAtLeast(20), linkMtuSize.coerceAtLeast(20))
        withContext(NonCancellable) {
            for (chunk in LinkV2Codec.splitAttChunks(frames, limit)) {
                if (gatt !== connection) return@withContext false
                if (!writeChunk(connection, characteristic, chunk)) {
                    failedWriteGatt = connection
                    scope.launch { failLink(connection, "write") }
                    return@withContext false
                }
            }
            Log.d(TAG, "BAND_TX svc=${payload[0].toInt() and 0xff} cmd=${payload[1].toInt() and 0xff}")
            true
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeChunk(
        connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray
    ): Boolean {
        val write = PendingWrite(connection, CompletableDeferred())
        pendingWrite.set(write)
        return try {
            connection.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothStatusCodes.SUCCESS && withTimeoutOrNull(4_000L) {
                    write.result.await() == BluetoothGatt.GATT_SUCCESS
                } == true
        } catch (_: SecurityException) {
            false
        } finally {
            pendingWrite.compareAndSet(write, null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun releaseLink() {
        val old = link
        link = null
        _session.value = null
        gatt = null
        txChar = null
        failedWriteGatt = null
        attMtuSize = 23
        linkMtuSize = 495
        maxFrameSize = 1018
        assembler.reset()
        pendingReply.getAndSet(null)?.result?.complete(null)
        pendingWrite.getAndSet(null)?.result?.complete(BluetoothGatt.GATT_FAILURE)
        if (old != null) {
            runCatching { old.gatt.disconnect() }
            runCatching { old.gatt.close() }
            old.ready.complete(false)
        }
    }

    private fun failLink(connection: BluetoothGatt, reason: String) {
        val current = link?.takeIf { it.gatt === connection } ?: return
        val wasReady = current.phase == Phase.READY
        Log.w(TAG, "BAND_LINK_FAILED phase=${current.phase} reason=$reason")
        if (!hasPermission()) {
            losePermission()
            return
        }
        releaseLink()
        _connectionState.value = ConnectionState.DISCONNECTED
        if (wasReady) {
            cancelRound()
            beginRound(BandConnectReason.GATT_LOST)
        }
    }

    private fun readyIfNegotiated(current: Link) {
        val parameters = current.negotiation ?: return
        if (link !== current || current.phase != Phase.NEGOTIATING || !current.sentNegotiation) return
        linkMtuSize = parameters.mtuSize
        maxFrameSize = parameters.maxFrameSize
        current.phase = Phase.READY
        _session.value = BandSession(++sessionGeneration, current.address)
        _connectionState.value = ConnectionState.READY
        Log.i(TAG, "LINK_READY proto=${parameters.protocolVersion} attMtu=$attMtuSize maxFrame=$maxFrameSize")
        current.ready.complete(true)
    }

    private fun handleIncomingPacket(packet: MbbPacket) {
        val current = link ?: return
        if (current.phase == Phase.NEGOTIATING &&
            packet.serviceId == SettingProtocol.SVC_SETTING && packet.commandId == SettingProtocol.CMD_LINK_NEGOTIATE
        ) {
            val parameters = if (!packet.isEncrypted &&
                (packet.errorCode < 0 || packet.errorCode == SettingProtocol.STATUS_SUCCESS)
            ) SettingProtocol.parseLinkNegotiate(packet.body) else null
            if (parameters == null) {
                // Release after the assembler has finished handling this notification.
                mainHandler.post { failLink(current.gatt, "negotiation-response") }
            } else {
                current.negotiation = parameters
                readyIfNegotiated(current)
            }
            return
        }
        if (current.phase != Phase.READY) return
        val session = _session.value ?: return
        val key = (packet.serviceId shl 8) or packet.commandId
        val reply = pendingReply.get()?.takeIf { it.gatt === current.gatt && it.key == key && !it.result.isCompleted }
        onSessionPacket?.invoke(session, packet, reply != null)
        _incomingPackets.tryEmit(packet)
        reply?.result?.complete(packet)
    }

    private fun inPhase(connection: BluetoothGatt, phase: Phase, block: (Link) -> Unit) {
        mainHandler.post {
            val current = link?.takeIf { it.gatt === connection && it.phase == phase } ?: return@post
            try {
                block(current)
            } catch (_: SecurityException) {
                failLink(connection, "permission")
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(connection: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post { failLink(connection, "gatt-state-$status") }
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                inPhase(connection, Phase.CONNECTING) { current ->
                    current.phase = Phase.DISCOVERING
                    if (!connection.discoverServices()) failLink(connection, "services-start")
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(connection: BluetoothGatt, status: Int) {
            inPhase(connection, Phase.DISCOVERING) { current ->
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failLink(connection, "services-$status")
                    return@inPhase
                }
                current.phase = Phase.WAITING_MTU
                scope.launch {
                    delay(50)
                    if (link !== current || current.phase != Phase.WAITING_MTU) return@launch
                    try {
                        if (!connection.requestMtu(517)) failLink(connection, "mtu-start")
                    } catch (_: SecurityException) {
                        failLink(connection, "permission")
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(connection: BluetoothGatt, mtu: Int, status: Int) {
            inPhase(connection, Phase.WAITING_MTU) { current ->
                if (status != BluetoothGatt.GATT_SUCCESS || mtu !in 23..517) {
                    failLink(connection, "mtu-$status")
                    return@inPhase
                }
                attMtuSize = mtu
                val service = connection.getService(BandProtocol.VENDOR_SERVICE_UUID)
                val rx = service?.getCharacteristic(BandProtocol.VENDOR_RX_UUID)
                val tx = service?.getCharacteristic(BandProtocol.VENDOR_TX_UUID)
                val descriptor = rx?.getDescriptor(BandProtocol.CCCD_UUID)
                if (rx == null || tx == null || descriptor == null) {
                    failLink(connection, "vendor-service")
                    return@inPhase
                }
                if (!connection.setCharacteristicNotification(rx, true)) {
                    failLink(connection, "subscribe-rx")
                    return@inPhase
                }
                txChar = tx
                current.descriptor = descriptor
                current.phase = Phase.ENABLING_RX
                val result = connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (result != BluetoothStatusCodes.SUCCESS) failLink(connection, "cccd-start-$result")
            }
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            inPhase(connection, Phase.ENABLING_RX) { current ->
                if (current.descriptor !== descriptor) return@inPhase
                val characteristic = txChar
                if (status != BluetoothGatt.GATT_SUCCESS || characteristic == null) {
                    failLink(connection, "cccd-$status")
                    return@inPhase
                }
                current.phase = Phase.NEGOTIATING
                _connectionState.value = ConnectionState.NEGOTIATING
                scope.launch {
                    val sent = writePayload(connection, characteristic, SettingProtocol.buildLinkNegotiate())
                    if (link !== current) return@launch
                    if (!sent) failLink(connection, "negotiation-write")
                    else {
                        current.sentNegotiation = true
                        readyIfNegotiated(current)
                    }
                }
            }
        }

        override fun onCharacteristicWrite(
            connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int
        ) {
            if (gatt !== connection || txChar !== characteristic) return
            pendingWrite.get()?.takeIf { it.gatt === connection }?.result?.complete(status)
        }

        override fun onCharacteristicChanged(
            connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) {
            if (characteristic.uuid != BandProtocol.VENDOR_RX_UUID) return
            mainHandler.post { if (link?.gatt === connection) assembler.feed(value) }
        }
    }
}
