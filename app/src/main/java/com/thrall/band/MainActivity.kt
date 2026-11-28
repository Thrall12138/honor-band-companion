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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.thrall.band.ui.MainScreen
import com.thrall.band.ui.MainViewModel
import com.thrall.band.ui.theme.HonorBandTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            (application as BandCompanionApp).connectionManager.ensureConnectedAsync()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ensureBluetoothPermission()
        handleAutoSyncIntent(intent)

        setContent {
            val appearance by viewModel.appearance.collectAsState()
            HonorBandTheme(appearance) {
                MainScreen(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoSyncIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        val app = application as BandCompanionApp
        app.syncCoordinator.refreshCalendar()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED) app.connectionManager.ensureConnectedAsync()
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
        if (granted) {
            (application as BandCompanionApp).connectionManager.ensureConnectedAsync()
        } else {
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
}
