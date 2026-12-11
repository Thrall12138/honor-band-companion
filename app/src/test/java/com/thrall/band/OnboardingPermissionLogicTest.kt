package com.thrall.band

import android.Manifest
import com.thrall.band.data.PermissionSnapshot
import com.thrall.band.data.PrimaryOnboardingAction
import com.thrall.band.data.isComponentInEnabledListeners
import com.thrall.band.data.shouldShowFirstRunOnboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPermissionLogicTest {
    private val pkg = "com.thrall.band"
    private val serviceClass = "com.thrall.band.ble.BandNotificationService"

    @Test
    fun enabledListenersDetectionHandlesFullAndShorthandComponentNames() {
        assertFalse(isComponentInEnabledListeners(null, pkg, serviceClass))
        assertFalse(isComponentInEnabledListeners("   ", pkg, serviceClass))
        assertFalse(isComponentInEnabledListeners("com.other.app/.OtherListener", pkg, serviceClass))
        assertFalse(
            isComponentInEnabledListeners(
                "$pkg.extra/$serviceClass:$pkg/com.thrall.band.ble.OtherService",
                pkg,
                serviceClass
            )
        )

        assertTrue(
            isComponentInEnabledListeners(
                "com.other.app/.Other:$pkg/$serviceClass",
                pkg,
                serviceClass
            )
        )
        assertTrue(
            isComponentInEnabledListeners(
                " $pkg/.ble.BandNotificationService : com.other/.Listener ",
                pkg,
                serviceClass
            )
        )
    }

    @Test
    fun snapshotComputesCountsMissingPermissionsAndNextPrimaryAction() {
        val none = PermissionSnapshot()
        assertFalse(none.allGranted)
        assertFalse(none.incomingCallGranted)
        assertFalse(none.weatherLocationGranted)
        assertEquals(0, none.grantedCount)
        assertEquals(6, none.totalCount)
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.ANSWER_PHONE_CALLS,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            none.missingRuntimePermissions()
        )
        assertEquals(PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS, none.nextPrimaryAction())

        val coarseOnly = PermissionSnapshot(
            bluetoothConnect = true,
            phoneState = true,
            callLog = true,
            contacts = true,
            answerPhoneCalls = true,
            readCalendar = true,
            coarseLocation = true
        )
        assertTrue(coarseOnly.incomingCallGranted)
        assertFalse(coarseOnly.weatherLocationGranted)
        assertEquals(3, coarseOnly.grantedCount)
        assertEquals(PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS, coarseOnly.nextPrimaryAction())

        val fineWithoutBackground = coarseOnly.copy(fineLocation = true)
        assertFalse(fineWithoutBackground.weatherLocationGranted)
        assertEquals(3, fineWithoutBackground.grantedCount)
        assertTrue(fineWithoutBackground.missingRuntimePermissions().isEmpty())
        assertEquals(PrimaryOnboardingAction.REQUEST_BACKGROUND_LOCATION, fineWithoutBackground.nextPrimaryAction())

        val runtimeAndBackground = fineWithoutBackground.copy(backgroundLocation = true)
        assertTrue(runtimeAndBackground.weatherLocationGranted)
        assertEquals(4, runtimeAndBackground.grantedCount)
        assertEquals(PrimaryOnboardingAction.OPEN_NOTIFICATION_LISTENER, runtimeAndBackground.nextPrimaryAction())

        val needBattery = runtimeAndBackground.copy(notificationListener = true)
        assertEquals(5, needBattery.grantedCount)
        assertEquals(PrimaryOnboardingAction.REQUEST_BATTERY_UNRESTRICTED, needBattery.nextPrimaryAction())

        val all = needBattery.copy(ignoreBatteryOptimizations = true)
        assertTrue(all.allGranted)
        assertEquals(6, all.grantedCount)
        assertEquals(PrimaryOnboardingAction.FINISH, all.nextPrimaryAction())
    }

    @Test
    fun firstRunOnboardingVisibilityDependsOnCompletionAndPermissions() {
        val none = PermissionSnapshot()
        val partial = PermissionSnapshot(
            bluetoothConnect = true,
            notificationListener = true,
            fineLocation = true,
            phoneState = true,
            readCalendar = true
        )
        val all = PermissionSnapshot(
            bluetoothConnect = true,
            notificationListener = true,
            coarseLocation = true,
            fineLocation = true,
            backgroundLocation = true,
            ignoreBatteryOptimizations = true,
            phoneState = true,
            callLog = true,
            contacts = true,
            answerPhoneCalls = true,
            readCalendar = true
        )

        assertTrue(shouldShowFirstRunOnboarding(completed = false, snapshot = none))
        assertTrue(shouldShowFirstRunOnboarding(completed = false, snapshot = partial))
        assertFalse(shouldShowFirstRunOnboarding(completed = false, snapshot = all))
        assertFalse(shouldShowFirstRunOnboarding(completed = true, snapshot = none))
        assertFalse(shouldShowFirstRunOnboarding(completed = true, snapshot = all))
    }
}
