package com.thrall.band.ble

import android.app.KeyguardManager
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.KeyEvent
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.MusicControlEventParsed
import com.thrall.band.ble.protocol.SettingProtocol
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val DEFAULT_ALLOWED_PACKAGES: Set<String> = setOf(
    "com.tencent.mm",
    "com.tencent.mobileqq",
    "com.android.mms",
    "com.hihonor.mms",
    "com.alibaba.android.rimet",
    "com.ss.android.lark",
    "com.eg.android.AlipayGphone"
)

data class NotificationFilterConfig(
    val enabled: Boolean = false,
    val vibrate: Boolean = true,
    val allowAllApps: Boolean = false,
    val allowedPackages: Set<String> = DEFAULT_ALLOWED_PACKAGES,
    val onlyWhenLocked: Boolean = false
)

data class IncomingNotification(
    val key: String,
    val packageName: String,
    val title: String?,
    val contact: String?,
    val content: String?,
    val isOngoing: Boolean = false
)

data class MediaPlaybackSnapshot(
    val artist: String,
    val song: String,
    val state: Int, // 1 = stopped, 2 = paused, 3 = playing
    val maxVol: Int,
    val curVol: Int
)

data class WeatherDraft(
    val city: String = "北京",
    val phenomenon: Int = 0,
    val currentC: Int = 22,
    val lowC: Int = 16,
    val highC: Int = 26,
    val fahrenheit: Boolean = false,
    val windDir: Int = 2,
    val windLevel: Int = 1,
    val pm25: Int = 35,
    val aqi: Int = 45
)

class NotificationForwarder(
    private val transport: BandTransport,
    private val selfPackageName: String,
    private val configProvider: () -> NotificationFilterConfig,
    private val isPhoneLocked: () -> Boolean = { false },
    private val logInfo: (String) -> Unit = { Log.i("BandCompanion", it) }
) {
    // Serialize ID changes and BLE writes so a removal cannot overtake an in-flight post.
    private val notificationMutex = Mutex()
    private val activeIds = ConcurrentHashMap<String, Int>()
    private val reservedIds = mutableSetOf<Int>()
    private val nextId = AtomicInteger(100)

    suspend fun onNotificationPosted(item: IncomingNotification): Int? {
        if (item.isOngoing || item.packageName == selfPackageName) return null
        if (item.title.isNullOrBlank() && item.contact.isNullOrBlank() && item.content.isNullOrBlank()) {
            return null
        }
        val lockedAtPost = isPhoneLocked()
        return notificationMutex.withLock {
            if (!configProvider().canForward(item.packageName, lockedAtPost)) return@withLock null
            if (!transport.ensureConnected()) return@withLock null

            val config = configProvider()
            if (!config.canForward(item.packageName, lockedAtPost && isPhoneLocked())) return@withLock null
            val msgId = activeIds[item.key] ?: nextAvailableId()?.also {
                activeIds[item.key] = it
                reservedIds.add(it)
            } ?: return@withLock null
            val payload = DailyToolsProtocol.buildNotificationPush(
                msgId = msgId,
                messageType = 0x7F,
                vibrate = config.vibrate,
                title = item.title,
                contact = item.contact,
                content = item.content,
                sourcePackage = item.packageName
            )
            if (!transport.request(payload).isReadableSuccess()) return@withLock null
            logInfo("NOTIF_FORWARD_OK")
            msgId
        }
    }

    private fun NotificationFilterConfig.canForward(packageName: String, locked: Boolean): Boolean =
        enabled && (!onlyWhenLocked || locked) && (allowAllApps || packageName in allowedPackages)

    suspend fun onNotificationRemoved(key: String): Boolean = notificationMutex.withLock {
        val msgId = activeIds.remove(key) ?: return@withLock false
        reservedIds.remove(msgId)
        if (!transport.ensureConnected()) return@withLock false
        val ok = requestDelete(msgId)
        if (ok) logInfo("NOTIF_DELETE_OK")
        ok
    }

    private suspend fun requestDelete(msgId: Int): Boolean =
        transport.request(DailyToolsProtocol.buildDeleteNotification(messageType = 0x7F, msgId = msgId))
            .isReadableSuccess()

    private fun nextAvailableId(): Int? {
        repeat(MAX_MESSAGE_ID) {
            val id = nextId.getAndUpdate { if (it == MAX_MESSAGE_ID) 1 else it + 1 }
            if (id !in reservedIds) return id
        }
        return null
    }

    private companion object {
        const val MAX_MESSAGE_ID = 65534
    }
}

class BandMusicController(
    private val transport: BandTransport,
    private val isEnabled: () -> Boolean,
    private val readSnapshot: () -> MediaPlaybackSnapshot?,
    private val onBandCommand: (MusicControlEventParsed) -> Unit,
    private val logInfo: (String) -> Unit = { Log.i("BandCompanion", it) }
) {
    private var collectorJob: Job? = null

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (collectorJob?.isCompleted == false) return
        collectorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incomingPackets.collect { packet ->
                if (packet.isEncrypted || packet.serviceId != 0x25 || !isEnabled()) return@collect
                when (packet.commandId) {
                    0x01 -> {
                        val snapshot = readSnapshot()
                        if (snapshot != null) {
                            pushPlaybackInfo(snapshot)
                        } else {
                            transport.sendNoReply(TlvCodec.buildMessage(0x25, 0x01) {
                                putU32BE(0x7F, 136002L)
                            })
                        }
                    }
                    0x03 -> {
                        val event = DailyToolsProtocol.parseMusicControlEvent(packet.body) ?: return@collect
                        onBandCommand(event)
                        transport.sendNoReply(DailyToolsProtocol.buildMusicControlAck())
                        logInfo("MUSIC_CMD_ACK")
                        readSnapshot()?.let { pushPlaybackInfo(it) }
                    }
                }
            }
        }
    }

    suspend fun pushPlaybackInfo(snapshot: MediaPlaybackSnapshot): Boolean {
        if (!transport.ensureConnected()) return false
        val maxVol = snapshot.maxVol.coerceIn(1, 100)
        val payload = DailyToolsProtocol.buildMusicPlayInfo(
            snapshot.artist,
            snapshot.song,
            snapshot.state.coerceIn(1, 3),
            maxVol,
            snapshot.curVol.coerceIn(0, maxVol)
        )
        val ok = transport.request(payload).isReadableSuccess()
        logInfo("MUSIC_PUSH_OK ok=$ok")
        return ok
    }
}

class BandFindPhoneController(
    private val transport: BandTransport,
    private val onRingStateChanged: (Boolean) -> Unit,
    private val logInfo: (String) -> Unit = { Log.i("BandCompanion", it) }
) {
    private var collectorJob: Job? = null

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (collectorJob?.isCompleted == false) return
        collectorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incomingPackets.collect { packet ->
                if (packet.isEncrypted || packet.serviceId != SettingProtocol.SVC_LOST || packet.commandId != 0x01) {
                    return@collect
                }
                val ring = SettingProtocol.parseFindPhoneEvent(packet.body)
                if (ring == null) {
                    logInfo("FIND_PHONE_EVENT_INVALID size=${packet.body.size}")
                    return@collect
                }
                onRingStateChanged(ring)
                logInfo("FIND_PHONE_EVENT ring=$ring")
            }
        }
    }

    suspend fun stopPhoneRingAndAck(): Boolean {
        onRingStateChanged(false)
        if (!transport.ensureConnected()) return false
        val ok = transport.request(SettingProtocol.buildFindPhoneActionRequest(stop = true)).isReadableSuccess()
        logInfo("FIND_PHONE_STOP_ACK ok=$ok")
        return ok
    }
}

object BandWeatherPusher {
    private val weatherMutex = Mutex()

    suspend fun pushWeather(
        transport: BandTransport,
        draft: WeatherDraft,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        sendUnit: Boolean = true
    ): Boolean = weatherMutex.withLock {
        if (!transport.ensureConnected()) return@withLock false
        if (sendUnit && !transport.request(DailyToolsProtocol.buildTempUnitSet(draft.fahrenheit)).isReadableSuccess()) {
            return@withLock false
        }

        val payload = DailyToolsProtocol.buildTodayWeatherPush(
            phenomenon = draft.phenomenon,
            dir = draft.windDir,
            level = draft.windLevel,
            pm25 = draft.pm25.coerceIn(0, 999),
            lowC = draft.lowC.coerceIn(-60, 60),
            highC = draft.highC.coerceIn(-60, 60),
            city = draft.city.ifBlank { "北京" },
            curC = draft.currentC.coerceIn(-60, 60),
            unit = 0,
            aqi = draft.aqi.coerceIn(0, 999),
            publishSec = nowSec
        )
        transport.request(payload).isReadableSuccess()
    }
}

class BandDailyToolsBridge(
    private val context: Context,
    private val transport: BandTransport,
    configProvider: () -> NotificationFilterConfig,
    private val musicEnabledProvider: () -> Boolean,
    private val onCallNotification: (StatusBarNotification) -> Boolean = { false }
) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val notificationForwarder = NotificationForwarder(
        transport, context.packageName, configProvider, isPhoneLocked = { keyguard?.isKeyguardLocked == true }
    )
    val musicController = BandMusicController(
        transport,
        musicEnabledProvider,
        ::readCurrentMediaSnapshot,
        ::dispatchMediaCommand
    )
    private val _isFindPhoneRinging = MutableStateFlow(false)
    val isFindPhoneRinging: StateFlow<Boolean> = _isFindPhoneRinging.asStateFlow()
    val findPhoneController = BandFindPhoneController(transport, ::handleFindPhoneRingState)

    private var activeRingtone: Ringtone? = null
    private var ringTimeout: Job? = null
    private val findPhoneVibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator

    @Volatile
    private var listenerComponent: ComponentName? = null

    @Volatile
    private var bridgeScope: CoroutineScope? = null

    fun start(scope: CoroutineScope) {
        bridgeScope = scope
        musicController.start(scope)
        findPhoneController.start(scope)
    }

    suspend fun stopFindPhoneRinging(): Boolean = findPhoneController.stopPhoneRingAndAck()

    private fun handleFindPhoneRingState(ring: Boolean) {
        val scope = bridgeScope ?: return
        scope.launch(Dispatchers.Main.immediate) {
            ringTimeout?.cancel()
            ringTimeout = null
            if (!ring) {
                stopLocalFinder()
                return@launch
            }

            if (!_isFindPhoneRinging.value) startLocalFinder()
            _isFindPhoneRinging.value = true
            ringTimeout = launch {
                delay(60_000)
                stopLocalFinder()
            }
        }
    }

    private fun startLocalFinder() {
        runCatching {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            activeRingtone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = true
                play()
            }
        }.onFailure { Log.w("BandCompanion", "FIND_PHONE_RINGTONE_FAILED", it) }
        runCatching {
            findPhoneVibrator?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 550, 350, 550, 850), 0),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
            )
        }.onFailure { Log.w("BandCompanion", "FIND_PHONE_VIBRATION_FAILED", it) }
    }

    private fun stopLocalFinder() {
        _isFindPhoneRinging.value = false
        runCatching { activeRingtone?.stop() }
        activeRingtone = null
        runCatching { findPhoneVibrator?.cancel() }
    }

    fun updateActiveListenerComponent(component: ComponentName?) {
        listenerComponent = component
    }

    fun onSystemNotificationPosted(sbn: StatusBarNotification?) {
        val scope = bridgeScope ?: return
        if (sbn == null) return
        val notification = sbn.notification
        if (notification.category == Notification.CATEGORY_CALL && onCallNotification(sbn)) {
            return
        }
        val extras = notification.extras
        val item = IncomingNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            contact = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            content = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        )
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            notificationForwarder.onNotificationPosted(item)
        }
    }

    fun onSystemNotificationRemoved(sbn: StatusBarNotification?) {
        val scope = bridgeScope ?: return
        val key = sbn?.key ?: return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            notificationForwarder.onNotificationRemoved(key)
        }
    }

    fun readCurrentMediaSnapshot(): MediaPlaybackSnapshot? {
        val controller = activeMediaController() ?: return null
        val metadata = controller.metadata
        val audio = context.getSystemService(AudioManager::class.java)
        val maxVol = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
        val curVol = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        return MediaPlaybackSnapshot(
            artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            song = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            state = when (controller.playbackState?.state) {
                PlaybackState.STATE_PLAYING -> 3
                PlaybackState.STATE_PAUSED -> 2
                else -> 1
            },
            maxVol = maxVol,
            curVol = curVol.coerceIn(0, maxVol)
        )
    }

    fun dispatchMediaCommand(event: MusicControlEventParsed) {
        val controls = activeMediaController()?.transportControls
        val audio = context.getSystemService(AudioManager::class.java)
        try {
            when (event.op) {
                1 -> {
                    if (controls != null) controls.play()
                    else audio?.dispatchMediaKeyPress(KeyEvent.KEYCODE_MEDIA_PLAY)
                }
                2 -> {
                    if (controls != null) controls.pause()
                    else audio?.dispatchMediaKeyPress(KeyEvent.KEYCODE_MEDIA_PAUSE)
                }
                3 -> {
                    if (controls != null) controls.skipToPrevious()
                    else audio?.dispatchMediaKeyPress(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                }
                4 -> {
                    if (controls != null) controls.skipToNext()
                    else audio?.dispatchMediaKeyPress(KeyEvent.KEYCODE_MEDIA_NEXT)
                }
                5 -> audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                6 -> audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            }
            val volume = event.vol
            if (audio != null && volume != null && volume in 0..audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
            }
        } catch (_: SecurityException) {
            // Listener access or permission to change volume can be revoked.
        }
    }

    private fun AudioManager.dispatchMediaKeyPress(keyCode: Int) {
        dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun activeMediaController(): MediaController? {
        val component = listenerComponent ?: return null
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        return try {
            manager.getActiveSessions(component).firstOrNull()
        } catch (_: SecurityException) {
            null
        }
    }
}

private fun MbbPacket?.isReadableSuccess(): Boolean =
    this != null && !isEncrypted && (errorCode < 0 || errorCode == SettingProtocol.STATUS_SUCCESS)
