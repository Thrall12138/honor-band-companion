package com.thrall.band.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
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
import java.util.Locale

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    NEGOTIATING,
    READY,
    PERMISSION_REQUIRED,
    BAND_NOT_FOUND
}

internal data class BandSession(val generation: Long, val deviceKey: String)

/**
 * Single-process GATT client mirroring stock Honor Health's zero-polling connection model:
 * ACL wakeup + connectGatt(autoConnect=false) + serial request queue + manual yield toggle.
 */
class BandConnectionManager(private val context: Context) : BandTransport {
    companion object {
        private const val TAG = "BandCompanion"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectMutex = Mutex()
    private val requestMutex = Mutex()
    private val writeMutex = Mutex()
    private val replyLock = Any()
    private val assembler = LinkV2StreamAssembler(
        onPacket = ::handleIncomingPacket,
        onProtocolWarning = { code -> Log.w(TAG, "RX_WARN code=$code") }
    )

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()
    private val _session = MutableStateFlow<BandSession?>(null)
    internal val session = _session.asStateFlow()
    private var sessionGeneration = 0L

    private val _incomingPackets = MutableSharedFlow<MbbPacket>(extraBufferCapacity = 64)
    override val incomingPackets: SharedFlow<MbbPacket> = _incomingPackets.asSharedFlow()

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var txChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var attMtuSize = 23

    @Volatile
    private var linkMtuSize = 495

    @Volatile
    private var maxFrameSize = 1018

    private var failedWriteGatt: BluetoothGatt? = null

    @Volatile
    private var readyDeferred: CompletableDeferred<Boolean>? = null

    private var pendingCmdKey: Int? = null

    private var pendingReply: CompletableDeferred<MbbPacket?>? = null

    @Volatile
    private var pendingWriteDeferred: CompletableDeferred<Int>? = null

    fun ensureConnectedAsync() {
        val state = _connectionState.value
        if (state == ConnectionState.READY ||
            state == ConnectionState.CONNECTING ||
            state == ConnectionState.NEGOTIATING
        ) {
            return
        }
        scope.launch {
            if (!ensureConnected() && _connectionState.value == ConnectionState.DISCONNECTED) {
                delay(2_000)
                if (_connectionState.value == ConnectionState.DISCONNECTED) ensureConnected()
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun ensureConnected(): Boolean {
        val existingDeferred = connectMutex.withLock {
            if (ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.BLUETOOTH_CONNECT
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                _connectionState.value = ConnectionState.PERMISSION_REQUIRED
                Log.w(TAG, "PERMISSION_MISSING")
                return false
            }
            if (_connectionState.value == ConnectionState.READY && _session.value != null && gatt != null && txChar != null) {
                return true
            }
            val activeDeferred = readyDeferred
            if (activeDeferred != null &&
                !activeDeferred.isCompleted &&
                (_connectionState.value == ConnectionState.CONNECTING ||
                    _connectionState.value == ConnectionState.NEGOTIATING)
            ) {
                activeDeferred
            } else {
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter: BluetoothAdapter? = manager?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    Log.w(TAG, "BLUETOOTH_OFF")
                    return false
                }

                val band = selectTargetBand(adapter.bondedDevices)
                    ?: selectTargetBand(manager.getConnectedDevices(BluetoothProfile.GATT))
                if (band == null) {
                    _connectionState.value = ConnectionState.BAND_NOT_FOUND
                    Log.w(TAG, "BAND_MISSING")
                    return false
                }

                val deferred = CompletableDeferred<Boolean>()
                readyDeferred = deferred
                _connectionState.value = ConnectionState.CONNECTING
                mainHandler.post {
                    if (readyDeferred !== deferred) {
                        deferred.complete(false)
                        return@post
                    }
                    closeGattOnly()
                    synchronized(assembler) { assembler.reset() }
                    Log.i(TAG, "CONNECTING")
                    val created = try {
                        band.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                    } catch (se: SecurityException) {
                        _connectionState.value = ConnectionState.PERMISSION_REQUIRED
                        null
                    }
                    if (created == null) {
                        _connectionState.value = ConnectionState.DISCONNECTED
                        deferred.complete(false)
                    } else {
                        gatt = created
                    }
                }
                deferred
            }
        }
        val connected = withTimeoutOrNull(15_000L) { existingDeferred.await() }
        if (connected == null) {
            disconnectInternal(ConnectionState.DISCONNECTED, expectedReady = existingDeferred)
        }
        return connected == true
    }

    override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
        if (mbbPayload.size < 2) return null
        if (!ensureConnected()) return null
        val current = session.value ?: return null
        return requestInSession(current, mbbPayload, timeoutMs)
    }

    internal fun transportFor(session: BandSession): BandTransport = object : BandTransport {
        override val incomingPackets = this@BandConnectionManager.incomingPackets
        override suspend fun ensureConnected() = this@BandConnectionManager.session.value == session
        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long) =
            requestInSession(session, mbbPayload, timeoutMs)
        override suspend fun sendNoReply(mbbPayload: ByteArray) = sendInSession(session, mbbPayload)
    }

    private suspend fun requestInSession(
        session: BandSession, mbbPayload: ByteArray, timeoutMs: Long
    ): MbbPacket? {
        if (mbbPayload.size < 2) return null
        return requestMutex.withLock {
            if (_session.value != session) return@withLock null
            val activeGatt = gatt ?: return@withLock null
            val activeTx = txChar ?: return@withLock null
            val svc = mbbPayload[0].toInt() and 0xFF
            val cmd = mbbPayload[1].toInt() and 0xFF
            val key = (svc shl 8) or cmd
            val reply = CompletableDeferred<MbbPacket?>()
            synchronized(replyLock) {
                pendingCmdKey = key
                pendingReply = reply
            }
            try {
                if (!writeMbbPayload(activeGatt, activeTx, mbbPayload)) return@withLock null
                withTimeoutOrNull(timeoutMs) {
                    reply.await()
                }.takeIf { _session.value == session }.also {
                    if (!reply.isCompleted) Log.w(TAG, "REQ_TIMEOUT svc=$svc cmd=$cmd")
                }
            } finally {
                synchronized(replyLock) {
                    if (pendingReply === reply) {
                        pendingCmdKey = null
                        pendingReply = null
                    }
                }
            }
        }
    }

    override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
        val current = session.value ?: return false
        return sendInSession(current, mbbPayload)
    }

    private suspend fun sendInSession(session: BandSession, mbbPayload: ByteArray): Boolean {
        if (mbbPayload.size < 2 || _session.value != session || _connectionState.value != ConnectionState.READY) return false
        val activeGatt = gatt ?: return false
        val activeTx = txChar ?: return false
        return writeMbbPayload(activeGatt, activeTx, mbbPayload)
    }

    private suspend fun writeMbbPayload(
        activeGatt: BluetoothGatt,
        activeTx: BluetoothGattCharacteristic,
        mbbPayload: ByteArray
    ): Boolean = writeMutex.withLock {
        if (gatt !== activeGatt || txChar !== activeTx || failedWriteGatt === activeGatt) {
            return@withLock false
        }
        failedWriteGatt = null
        val frames = LinkV2Codec.pack(mbbPayload, maxFrameSize)
        val attLimit = minOf((attMtuSize - 3).coerceAtLeast(20), linkMtuSize.coerceAtLeast(20))
        val chunks = LinkV2Codec.splitAttChunks(frames, attLimit)
        // Finish an in-flight MBB message before releasing the writer to another sender.
        withContext(NonCancellable) {
            for (chunk in chunks) {
                if (gatt !== activeGatt) return@withContext false
                if (!writeFrameBlocking(activeGatt, activeTx, chunk)) {
                    failedWriteGatt = activeGatt
                    disconnectInternal(ConnectionState.DISCONNECTED, activeGatt)
                    return@withContext false
                }
            }
            true
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeFrameBlocking(
        activeGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray
    ): Boolean {
        val writeDeferred = CompletableDeferred<Int>()
        pendingWriteDeferred = writeDeferred
        return try {
            val initiated = activeGatt.writeCharacteristic(
                characteristic,
                frame,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            ) == BluetoothGatt.GATT_SUCCESS
            initiated && withTimeoutOrNull(4_000L) {
                writeDeferred.await() == BluetoothGatt.GATT_SUCCESS
            } == true
        } catch (_: SecurityException) {
            false
        } finally {
            pendingWriteDeferred = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattOnly() {
        val current = gatt
        gatt = null
        txChar = null
        attMtuSize = 23
        linkMtuSize = 495
        maxFrameSize = 1018
        if (current != null) {
            try {
                current.disconnect()
                current.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun disconnectInternal(
        targetState: ConnectionState,
        expectedGatt: BluetoothGatt? = null,
        expectedReady: CompletableDeferred<Boolean>? = null
    ) {
        mainHandler.post {
            if (expectedGatt != null && gatt !== expectedGatt) return@post
            if (expectedReady != null && (readyDeferred !== expectedReady || expectedReady.isCompleted)) return@post
            val hadSession = _session.value != null
            _session.value = null
            closeGattOnly()
            synchronized(assembler) { assembler.reset() }
            val reply = synchronized(replyLock) {
                pendingReply.also {
                    pendingCmdKey = null
                    pendingReply = null
                }
            }
            reply?.complete(null)
            pendingWriteDeferred?.complete(BluetoothGatt.GATT_FAILURE)
            readyDeferred?.complete(false)
            readyDeferred = null
            _connectionState.value = targetState
            if (hadSession && targetState == ConnectionState.DISCONNECTED) {
                mainHandler.postDelayed({
                    if (_connectionState.value == ConnectionState.DISCONNECTED) ensureConnectedAsync()
                }, 2_000L)
            }
        }
    }

    private fun selectTargetBand(devices: Collection<BluetoothDevice>?): BluetoothDevice? {
        if (devices == null) return null
        var matched: BluetoothDevice? = null
        for (d in devices) {
            val rawName = try {
                d.name
            } catch (_: SecurityException) {
                null
            } ?: continue
            val normalized = rawName.lowercase(Locale.ROOT).replace(Regex("[\\s_-]+"), "")
            if (normalized.startsWith("honorband11pro") || normalized.startsWith("荣耀手环11pro")) {
                if (matched != null && matched.address != d.address) return null
                matched = d
            }
        }
        return matched
    }

    @SuppressLint("MissingPermission")
    private fun handleIncomingPacket(packet: MbbPacket) {
        if (packet.serviceId == BandProtocol.SVC_SETTING &&
            packet.commandId == BandProtocol.CMD_LINK_NEGOTIATE &&
            _connectionState.value == ConnectionState.NEGOTIATING
        ) {
            val negotiated = BandProtocol.parseLinkNegotiate(packet.body)
            if (negotiated != null) {
                val device = gatt?.device ?: return
                maxFrameSize = negotiated.maxFrameSize
                linkMtuSize = negotiated.mtuSize
                _session.value = BandSession(++sessionGeneration, device.address)
                _connectionState.value = ConnectionState.READY
                Log.i(TAG, "LINK_READY proto=${negotiated.protocolVersion} maxFrame=${negotiated.maxFrameSize}")
                readyDeferred?.complete(true)
                readyDeferred = null
                return
            }
        }
        _incomingPackets.tryEmit(packet)
        val key = (packet.serviceId shl 8) or packet.commandId
        val target = synchronized(replyLock) {
            pendingReply.takeIf { pendingCmdKey == key }
        }
        target?.complete(packet)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(connection: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== connection) return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "CONNECTED")
                if (!connection.discoverServices()) {
                    disconnectInternal(ConnectionState.DISCONNECTED, connection)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "DISCONNECTED status=$status")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(connection: BluetoothGatt, status: Int) {
            if (gatt !== connection) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "SERVICES_DISCOVERED_ERR status=$status")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            Log.i(TAG, "SERVICES_DISCOVERED status=$status")
            mainHandler.postDelayed({
                if (gatt === connection) {
                    try {
                        val reqOk = connection.requestMtu(517)
                        Log.i(TAG, "MTU_REQUESTED ok=$reqOk")
                    } catch (_: SecurityException) {
                        disconnectInternal(ConnectionState.PERMISSION_REQUIRED, connection)
                    }
                }
            }, 50L)
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(connection: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== connection) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "MTU_ERR mtu=$mtu status=$status")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            attMtuSize = mtu
            Log.i(TAG, "MTU_CHANGED mtu=$mtu status=$status")
            val svc = connection.getService(BandProtocol.VENDOR_SERVICE_UUID) ?: run {
                Log.w(TAG, "VENDOR_SERVICE_ABSENT")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            val rx = svc.getCharacteristic(BandProtocol.VENDOR_RX_UUID)
            val tx = svc.getCharacteristic(BandProtocol.VENDOR_TX_UUID)
            if (rx == null || tx == null) {
                Log.w(TAG, "VENDOR_CHARS_ABSENT")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            txChar = tx
            if (!connection.setCharacteristicNotification(rx, true)) {
                Log.w(TAG, "SET_NOTIFY_FAILED")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            val cccd = rx.getDescriptor(BandProtocol.CCCD_UUID) ?: run {
                Log.w(TAG, "CCCD_ABSENT")
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            val code = connection.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            Log.i(TAG, "CCCD_WRITE_QUEUED code=$code")
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== connection || descriptor.uuid != BandProtocol.CCCD_UUID) return
            Log.i(TAG, "CCCD_WRITTEN status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                disconnectInternal(ConnectionState.DISCONNECTED, connection)
                return
            }
            val activeTx = txChar ?: return
            _connectionState.value = ConnectionState.NEGOTIATING
            scope.launch {
                val allOk = writeMbbPayload(connection, activeTx, BandProtocol.buildLinkNegotiate())
                Log.i(TAG, "TX_0101_SENT ok=$allOk")
            }
        }

        override fun onCharacteristicWrite(
            connection: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (gatt !== connection || characteristic !== txChar) return
            pendingWriteDeferred?.complete(status)
        }

        override fun onCharacteristicChanged(
            connection: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (gatt !== connection || characteristic.uuid != BandProtocol.VENDOR_RX_UUID) return
            synchronized(assembler) { assembler.feed(value) }
        }
    }
}
