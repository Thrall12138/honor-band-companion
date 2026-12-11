package com.thrall.band

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.thrall.band.data.readPermissionSnapshot
import com.thrall.band.ui.MainScreen
import com.thrall.band.ui.MainViewModel
import com.thrall.band.ui.PermissionGuideScreen
import com.thrall.band.ui.theme.HonorBandTheme
import com.thrall.band.ble.BandConnectReason

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            (application as BandCompanionApp).connectionManager.connectFrom(BandConnectReason.PERMISSION_GRANTED)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as BandCompanionApp
        val initialPermissions = readPermissionSnapshot(this)
        if (!app.onboardingStore.isCompleted() && initialPermissions.allGranted) {
            app.onboardingStore.markCompleted()
        }
        if (app.onboardingStore.isCompleted()) {
            ensureBluetoothPermission()
        }
        handleAutoSyncIntent(intent)

        setContent {
            val appearance by viewModel.appearance.collectAsState()
            val onboardingCompleted by viewModel.onboardingCompleted.collectAsState()
            HonorBandTheme(appearance) {
                AnimatedContent(
                    targetState = onboardingCompleted,
                    label = "App onboarding"
                ) { completed ->
                    if (!completed) {
                        PermissionGuideScreen(
                            isFirstRun = true,
                            onBluetoothGranted = viewModel::onBluetoothPermissionGranted,
                            onLocationGranted = viewModel::checkWeatherAfterLocationPermission,
                            onIncomingCallGranted = viewModel::onIncomingCallGrantedFromGuide,
                            onCalendarGranted = viewModel::syncCalendarAfterPermission,
                            onFinish = viewModel::completeOnboarding
                        )
                    } else {
                        MainScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoSyncIntent(intent)
    }

    private fun handleAutoSyncIntent(intent: Intent?) {
        val extras = intent?.extras ?: return
        val autoSync = extras.getBoolean("auto_sync", false) ||
            extras.getString("auto_sync")?.equals("true", ignoreCase = true) == true
        if (autoSync) {
            viewModel.syncNow()
        }
    }

    private fun ensureBluetoothPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }
}
