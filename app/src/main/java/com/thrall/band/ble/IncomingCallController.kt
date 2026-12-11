package com.thrall.band.ble

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.data.DevicePreferencesStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class PhoneCallPhase {
    IDLE,
    RINGING,
    OFFHOOK
}

internal sealed interface CallPushCommand {
    data class Incoming(val name: String?, val number: String?) : CallPushCommand
    data object Answered : CallPushCommand
    data object Hangup : CallPushCommand
    data class Missed(val name: String?, val number: String?) : CallPushCommand
}

internal class CallAlertStateMachine {
    var phase: PhoneCallPhase = PhoneCallPhase.IDLE
        private set
    private var callerName: String? = null
    private var callerNumber: String? = null
    private var rejectedFromBand = false

    val activeNumber: String?
        get() = callerNumber

    val hasCallerDetails: Boolean
        get() = !callerName.isNullOrBlank() || !callerNumber.isNullOrBlank()

    fun onRinging(name: String?, number: String?): List<CallPushCommand> {
        val cleanNumber = number?.trim()?.takeIf { it.isNotEmpty() }
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() && it != cleanNumber && it != callerNumber }
        val previousNumber = callerNumber
        val previousName = callerName
        if (cleanNumber != null) callerNumber = cleanNumber
        if (cleanName != null) callerName = cleanName
        if (phase == PhoneCallPhase.IDLE) {
            phase = PhoneCallPhase.RINGING
            rejectedFromBand = false
            return listOf(CallPushCommand.Incoming(callerName, callerNumber))
        }
        if (phase == PhoneCallPhase.RINGING &&
            (callerName != previousName || callerNumber != previousNumber)
        ) {
            return listOf(CallPushCommand.Incoming(callerName, callerNumber))
        }
        return emptyList()
    }

    fun markRejectedFromBand() {
        if (phase == PhoneCallPhase.RINGING) {
            rejectedFromBand = true
        }
    }

    fun onOffhook(): List<CallPushCommand> {
        val wasRinging = phase == PhoneCallPhase.RINGING
        phase = PhoneCallPhase.OFFHOOK
        return if (wasRinging) listOf(CallPushCommand.Answered) else emptyList()
    }

    fun onIdle(): List<CallPushCommand> {
        val commands = when (phase) {
            PhoneCallPhase.RINGING -> buildList<CallPushCommand> {
                add(CallPushCommand.Hangup)
                if (!rejectedFromBand) {
                    add(CallPushCommand.Missed(callerName, callerNumber))
                }
            }
            PhoneCallPhase.OFFHOOK -> listOf(CallPushCommand.Hangup)
            PhoneCallPhase.IDLE -> emptyList()
        }
        phase = PhoneCallPhase.IDLE
        callerName = null
        callerNumber = null
        rejectedFromBand = false
        return commands
    }
}

internal class IncomingCallController(
    private val context: Context,
    private val connection: BandConnectionManager,
    private val preferences: DevicePreferencesStore,
    private val scope: CoroutineScope
) {
    private companion object {
        const val TAG = "BandCompanion"
        const val RING_DEBOUNCE_MS = 250L
    }

    private val started = AtomicBoolean(false)
    private val stateMutex = Mutex()
    private val stateMachine = CallAlertStateMachine()
    private var ringDebounceJob: Job? = null
    private var telephonyCallback: TelephonyCallback? = null
    private val telephonyRegistered = AtomicBoolean(false)

    @Volatile
    private var lastCallNotificationTitle: String? = null
    @Volatile
    private var recentCallerNumber: String? = null
    @Volatile
    private var mutedRingerByBand = false

    fun hasPhoneStatePermission(): Boolean = hasPermission(Manifest.permission.READ_PHONE_STATE)
    fun hasCallLogPermission(): Boolean = hasPermission(Manifest.permission.READ_CALL_LOG)
    fun hasContactsPermission(): Boolean = hasPermission(Manifest.permission.READ_CONTACTS)
    fun hasAnswerCallsPermission(): Boolean = hasPermission(Manifest.permission.ANSWER_PHONE_CALLS)
    fun hasSendSmsPermission(): Boolean = hasPermission(Manifest.permission.SEND_SMS)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        ensureTelephonyListener()
        scope.launch {
            preferences.state
                .map { it.notifForwardEnabled to it.incomingCallEnabled }
                .distinctUntilChanged()
                .collect { (notifEnabled, callEnabled) ->
                    if (callEnabled) ensureTelephonyListener()
                    val session = connection.session.value ?: return@collect
                    pushNotificationConfig(session, notifEnabled, callEnabled)
                }
        }
    }

    fun onConnection(session: BandSession) {
        ensureTelephonyListener()
        val settings = preferences.state.value
        scope.launch {
            pushNotificationConfig(session, settings.notifForwardEnabled, settings.incomingCallEnabled)
        }
    }

    fun onForeground() {
        ensureTelephonyListener()
    }

    fun onPermissionChanged() {
        ensureTelephonyListener()
    }

    fun onCallNotificationPosted(title: String?, isOngoing: Boolean): Boolean {
        val settings = preferences.state.value
        if (!settings.incomingCallEnabled) return false
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        if (isOngoing && cleanTitle != null) {
            lastCallNotificationTitle = cleanTitle
            scope.launch {
                stateMutex.withLock {
                    if (stateMachine.phase == PhoneCallPhase.RINGING && !stateMachine.hasCallerDetails) {
                        val cmds = stateMachine.onRinging(name = cleanTitle, number = null)
                        dispatchCommandsLocked(cmds)
                    }
                }
            }
        }
        // Prevent duplicate 0x7F generic notification pushes for native call UI notifications.
        return true
    }

    fun onPhoneStateBroadcast(stateExtra: String?, incomingNumber: String?) {
        val phase = when (stateExtra) {
            TelephonyManager.EXTRA_STATE_RINGING -> PhoneCallPhase.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> PhoneCallPhase.OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> PhoneCallPhase.IDLE
            else -> return
        }
        if (phase == PhoneCallPhase.RINGING && preferences.state.value.incomingCallEnabled) {
            connection.connectFrom(BandConnectReason.MANUAL)
        }
        handlePhoneState(phase, incomingNumber)
    }

    fun onPacket(session: BandSession, packet: MbbPacket, isReply: Boolean) {
        if (packet.isEncrypted || isReply || packet.serviceId != DailyToolsProtocol.SVC_CALL) return
        if (!preferences.state.value.incomingCallEnabled) return
        when (packet.commandId) {
            DailyToolsProtocol.CMD_CALL_OPERATION_REPORT -> {
                val op = DailyToolsProtocol.parseCallOperationReport(packet.body) ?: return
                when (op) {
                    DailyToolsProtocol.CALL_OP_HANG_UP -> scope.launch {
                        stateMutex.withLock {
                            stateMachine.markRejectedFromBand()
                            restoreRingerMuteIfNeeded()
                        }
                        val ok = endActiveCall()
                        Log.i(TAG, "CALL_OP_HANGUP ok=$ok")
                    }
                    DailyToolsProtocol.CALL_OP_MUTE -> scope.launch {
                        val ok = silenceIncomingRinger()
                        Log.i(TAG, "CALL_OP_MUTE ok=$ok")
                    }
                }
            }
            DailyToolsProtocol.CMD_SEND_SMS_REQUEST -> {
                val request = DailyToolsProtocol.parseQuickSmsRequest(packet.body) ?: return
                scope.launch {
                    val target = request.number.ifBlank { recentCallerNumber.orEmpty() }
                    val ok = if (target.isNotBlank()) sendQuickSms(target, request.content) else false
                    Log.i(TAG, "CALL_QUICK_SMS ok=$ok")
                }
            }
        }
    }

    private fun handlePhoneState(phase: PhoneCallPhase, rawNumber: String?) {
        val cleanNumber = rawNumber?.trim()?.takeIf { it.isNotEmpty() }
        if (!preferences.state.value.incomingCallEnabled) {
            if (phase == PhoneCallPhase.IDLE) {
                scope.launch {
                    ringDebounceJob?.cancel()
                    stateMutex.withLock {
                        restoreRingerMuteIfNeeded()
                        stateMachine.onIdle()
                    }
                    lastCallNotificationTitle = null
                }
            }
            return
        }
        when (phase) {
            PhoneCallPhase.RINGING -> {
                if (cleanNumber != null) {
                    recentCallerNumber = cleanNumber
                    ringDebounceJob?.cancel()
                    ringDebounceJob = null
                    scope.launch {
                        val contactName = resolveContactName(cleanNumber)
                            ?: lastCallNotificationTitle?.takeIf { it != cleanNumber }
                        stateMutex.withLock {
                            val cmds = stateMachine.onRinging(name = contactName, number = cleanNumber)
                            dispatchCommandsLocked(cmds)
                        }
                    }
                } else {
                    if (hasCallLogPermission() && ringDebounceJob?.isActive != true &&
                        stateMachine.phase == PhoneCallPhase.IDLE
                    ) {
                        // Android delivers two RINGING broadcasts when READ_CALL_LOG is held:
                        // the first has null number, and the second arrives moments later with caller ID.
                        ringDebounceJob = scope.launch {
                            delay(RING_DEBOUNCE_MS)
                            stateMutex.withLock {
                                val fallback = lastCallNotificationTitle
                                val cmds = stateMachine.onRinging(name = fallback, number = null)
                                dispatchCommandsLocked(cmds)
                            }
                        }
                    } else if (!hasCallLogPermission()) {
                        scope.launch {
                            stateMutex.withLock {
                                val cmds = stateMachine.onRinging(name = lastCallNotificationTitle, number = null)
                                dispatchCommandsLocked(cmds)
                            }
                        }
                    }
                }
            }
            PhoneCallPhase.OFFHOOK -> {
                ringDebounceJob?.cancel()
                ringDebounceJob = null
                scope.launch {
                    stateMutex.withLock {
                        restoreRingerMuteIfNeeded()
                        val cmds = stateMachine.onOffhook()
                        dispatchCommandsLocked(cmds)
                    }
                }
            }
            PhoneCallPhase.IDLE -> {
                ringDebounceJob?.cancel()
                ringDebounceJob = null
                scope.launch {
                    stateMutex.withLock {
                        restoreRingerMuteIfNeeded()
                        val active = stateMachine.activeNumber
                        if (!active.isNullOrBlank()) recentCallerNumber = active
                        val cmds = stateMachine.onIdle()
                        dispatchCommandsLocked(cmds)
                    }
                    lastCallNotificationTitle = null
                }
            }
        }
    }

    private suspend fun dispatchCommandsLocked(commands: List<CallPushCommand>) {
        if (commands.isEmpty()) return
        val session = connection.session.value ?: return
        val transport = connection.transportFor(session)
        if (!transport.ensureConnected()) return
        for (command in commands) {
            val payload = when (command) {
                is CallPushCommand.Incoming -> DailyToolsProtocol.buildIncomingCallPush(
                    name = command.name,
                    number = command.number,
                    vibrate = true
                )
                CallPushCommand.Answered -> DailyToolsProtocol.buildCallAnsweredPush()
                CallPushCommand.Hangup -> DailyToolsProtocol.buildCallHangupPush()
                is CallPushCommand.Missed -> DailyToolsProtocol.buildMissedCallPush(
                    name = command.name,
                    number = command.number,
                    vibrate = true
                )
            }
            val ok = transport.request(payload, timeoutMs = 2_500L) != null
            Log.i(TAG, "CALL_PUSH type=${command::class.simpleName} ok=$ok")
        }
    }

    private suspend fun pushNotificationConfig(
        session: BandSession,
        notificationEnabled: Boolean,
        incomingCallEnabled: Boolean
    ) {
        if (connection.session.value != session) return
        val payload = DailyToolsProtocol.buildNotificationConfig(
            notificationEnabled = notificationEnabled,
            incomingCallEnabled = incomingCallEnabled
        )
        val reply = connection.transportFor(session).request(payload, timeoutMs = 2_500L)
        Log.i(TAG, "CALL_CONFIG_PUSH notif=$notificationEnabled call=$incomingCallEnabled ok=${reply != null}")
    }

    @SuppressLint("MissingPermission")
    private fun ensureTelephonyListener() {
        if (!hasPhoneStatePermission() || !telephonyRegistered.compareAndSet(false, true)) return
        val manager = context.getSystemService(TelephonyManager::class.java)
        if (manager == null) {
            telephonyRegistered.set(false)
            return
        }
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                val phase = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> PhoneCallPhase.RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> PhoneCallPhase.OFFHOOK
                    else -> PhoneCallPhase.IDLE
                }
                handlePhoneState(phase, null)
            }
        }
        val registered = runCatching {
            manager.registerTelephonyCallback(context.mainExecutor, callback)
        }.isSuccess
        if (registered) {
            telephonyCallback = callback
        } else {
            telephonyRegistered.set(false)
        }
    }

    private suspend fun resolveContactName(number: String): String? = withContext(Dispatchers.IO) {
        if (!hasContactsPermission()) return@withContext null
        runCatching {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number)
            )
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() && it != number }
                } else null
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun endActiveCall(): Boolean {
        if (!hasAnswerCallsPermission()) return false
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
        return runCatching { telecom.endCall() }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun silenceIncomingRinger(): Boolean {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val silencedByTelecom = telecom != null && runCatching {
            telecom.silenceRinger()
            true
        }.getOrDefault(false)
        if (silencedByTelecom) return true

        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            if (!audio.isStreamMute(AudioManager.STREAM_RING)) {
                audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                mutedRingerByBand = true
            }
            true
        }.getOrDefault(false)
    }

    private fun restoreRingerMuteIfNeeded() {
        if (!mutedRingerByBand) return
        mutedRingerByBand = false
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendQuickSms(number: String, body: String): Boolean {
        if (!hasSendSmsPermission()) return false
        val smsManager = context.getSystemService(SmsManager::class.java) ?: return false
        return runCatching {
            val parts = smsManager.divideMessage(body)
            smsManager.sendMultipartTextMessage(number, null, parts, null, null)
            true
        }.getOrDefault(false)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
