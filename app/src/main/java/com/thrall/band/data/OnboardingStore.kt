package com.thrall.band.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.thrall.band.ble.BandNotificationService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class PrimaryOnboardingAction {
    REQUEST_RUNTIME_PERMISSIONS,
    REQUEST_BACKGROUND_LOCATION,
    OPEN_NOTIFICATION_LISTENER,
    REQUEST_BATTERY_UNRESTRICTED,
    FINISH
}

internal data class PermissionSnapshot(
    val bluetoothConnect: Boolean = false,
    val notificationListener: Boolean = false,
    val coarseLocation: Boolean = false,
    val fineLocation: Boolean = false,
    val backgroundLocation: Boolean = false,
    val ignoreBatteryOptimizations: Boolean = false,
    val phoneState: Boolean = false,
    val callLog: Boolean = false,
    val contacts: Boolean = false,
    val answerPhoneCalls: Boolean = false,
    val readCalendar: Boolean = false
) {
    val weatherLocationGranted: Boolean
        get() = fineLocation && backgroundLocation

    val incomingCallGranted: Boolean
        get() = phoneState && callLog && contacts && answerPhoneCalls

    val allGranted: Boolean
        get() = bluetoothConnect &&
            notificationListener &&
            ignoreBatteryOptimizations &&
            incomingCallGranted &&
            readCalendar &&
            weatherLocationGranted

    val grantedCount: Int
        get() = listOf(
            bluetoothConnect,
            notificationListener,
            ignoreBatteryOptimizations,
            incomingCallGranted,
            readCalendar,
            weatherLocationGranted
        ).count { it }

    val totalCount: Int get() = 6

    fun missingCallPermissions(): List<String> = buildList {
        if (!phoneState) add(Manifest.permission.READ_PHONE_STATE)
        if (!callLog) add(Manifest.permission.READ_CALL_LOG)
        if (!contacts) add(Manifest.permission.READ_CONTACTS)
        if (!answerPhoneCalls) add(Manifest.permission.ANSWER_PHONE_CALLS)
    }

    fun missingRuntimePermissions(): List<String> = buildList {
        if (!bluetoothConnect) add(Manifest.permission.BLUETOOTH_CONNECT)
        addAll(missingCallPermissions())
        if (!readCalendar) add(Manifest.permission.READ_CALENDAR)
        if (!fineLocation) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    fun nextPrimaryAction(): PrimaryOnboardingAction = when {
        missingRuntimePermissions().isNotEmpty() -> PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS
        !backgroundLocation -> PrimaryOnboardingAction.REQUEST_BACKGROUND_LOCATION
        !notificationListener -> PrimaryOnboardingAction.OPEN_NOTIFICATION_LISTENER
        !ignoreBatteryOptimizations -> PrimaryOnboardingAction.REQUEST_BATTERY_UNRESTRICTED
        else -> PrimaryOnboardingAction.FINISH
    }
}

internal fun isComponentInEnabledListeners(
    enabledListeners: String?,
    packageName: String,
    serviceClassName: String
): Boolean {
    if (enabledListeners.isNullOrBlank()) return false
    return enabledListeners.split(':').any { rawEntry ->
        val entry = rawEntry.trim()
        if (entry.isEmpty()) return@any false
        val parts = entry.split('/', limit = 2)
        if (parts.size != 2) return@any false
        val pkg = parts[0].trim()
        val rawClass = parts[1].trim()
        if (pkg != packageName || rawClass.isEmpty()) return@any false
        val resolvedClass = if (rawClass.startsWith('.')) pkg + rawClass else rawClass
        resolvedClass == serviceClassName
    }
}

internal fun shouldShowFirstRunOnboarding(completed: Boolean, snapshot: PermissionSnapshot): Boolean =
    !completed && !snapshot.allGranted

internal fun readPermissionSnapshot(context: Context): PermissionSnapshot {
    val appContext = context.applicationContext
    val packageName = appContext.packageName
    val bluetoothGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.BLUETOOTH_CONNECT
    ) == PackageManager.PERMISSION_GRANTED
    val coarseLocationGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    val fineLocationGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    val backgroundLocationGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.ACCESS_BACKGROUND_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    val enabledListenersRaw = runCatching {
        Settings.Secure.getString(appContext.contentResolver, "enabled_notification_listeners")
    }.getOrNull()
    val notificationGranted = isComponentInEnabledListeners(
        enabledListenersRaw,
        packageName,
        BandNotificationService::class.java.name
    ) || NotificationManagerCompat.getEnabledListenerPackages(appContext).contains(packageName)

    val batteryIgnoring = appContext.getSystemService(PowerManager::class.java)
        ?.isIgnoringBatteryOptimizations(packageName) == true
    val phoneStateGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.READ_PHONE_STATE
    ) == PackageManager.PERMISSION_GRANTED
    val callLogGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.READ_CALL_LOG
    ) == PackageManager.PERMISSION_GRANTED
    val contactsGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.READ_CONTACTS
    ) == PackageManager.PERMISSION_GRANTED
    val answerCallsGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.ANSWER_PHONE_CALLS
    ) == PackageManager.PERMISSION_GRANTED
    val readCalendarGranted = ContextCompat.checkSelfPermission(
        appContext, Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED

    return PermissionSnapshot(
        bluetoothConnect = bluetoothGranted,
        notificationListener = notificationGranted,
        coarseLocation = coarseLocationGranted,
        fineLocation = fineLocationGranted,
        backgroundLocation = backgroundLocationGranted,
        ignoreBatteryOptimizations = batteryIgnoring,
        phoneState = phoneStateGranted,
        callLog = callLogGranted,
        contacts = contactsGranted,
        answerPhoneCalls = answerCallsGranted,
        readCalendar = readCalendarGranted
    )
}

class OnboardingStore(context: Context) {
    private val prefs = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
    private val _completed = MutableStateFlow(prefs.getBoolean(KEY_COMPLETED, false))
    val completed: StateFlow<Boolean> = _completed.asStateFlow()

    fun isCompleted(): Boolean = _completed.value

    @Synchronized
    fun markCompleted() {
        if (_completed.value) return
        prefs.edit().putBoolean(KEY_COMPLETED, true).apply()
        _completed.value = true
    }

    private companion object {
        const val KEY_COMPLETED = "completed"
    }
}
