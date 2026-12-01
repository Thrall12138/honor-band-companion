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
        assertEquals(0, none.grantedCount)
        assertEquals(4, none.totalCount)
        assertEquals(
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_COARSE_LOCATION),
            none.missingRuntimePermissions()
        )
        assertEquals(PrimaryOnboardingAction.REQUEST_RUNTIME_PERMISSIONS, none.nextPrimaryAction())

        val runtimeOnly = PermissionSnapshot(bluetoothConnect = true, coarseLocation = true)
        assertEquals(2, runtimeOnly.grantedCount)
        assertTrue(runtimeOnly.missingRuntimePermissions().isEmpty())
        assertEquals(PrimaryOnboardingAction.OPEN_NOTIFICATION_LISTENER, runtimeOnly.nextPrimaryAction())

        val needBattery = runtimeOnly.copy(notificationListener = true)
        assertEquals(3, needBattery.grantedCount)
        assertEquals(PrimaryOnboardingAction.REQUEST_BATTERY_UNRESTRICTED, needBattery.nextPrimaryAction())

        val all = needBattery.copy(ignoreBatteryOptimizations = true)
        assertTrue(all.allGranted)
        assertEquals(4, all.grantedCount)
        assertEquals(PrimaryOnboardingAction.FINISH, all.nextPrimaryAction())
    }

    @Test
    fun firstRunOnboardingVisibilityDependsOnCompletionAndPermissions() {
        val none = PermissionSnapshot()
        val partial = PermissionSnapshot(bluetoothConnect = true, notificationListener = true)
        val all = PermissionSnapshot(
            bluetoothConnect = true,
            notificationListener = true,
            coarseLocation = true,
            ignoreBatteryOptimizations = true
        )

        assertTrue(shouldShowFirstRunOnboarding(completed = false, snapshot = none))
        assertTrue(shouldShowFirstRunOnboarding(completed = false, snapshot = partial))
        assertFalse(shouldShowFirstRunOnboarding(completed = false, snapshot = all))
        assertFalse(shouldShowFirstRunOnboarding(completed = true, snapshot = none))
        assertFalse(shouldShowFirstRunOnboarding(completed = true, snapshot = all))
    }
}
