package dev.honorband.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import dev.honorband.companion.ui.MainScreen
import dev.honorband.companion.ui.MainViewModel
import dev.honorband.companion.ui.theme.HonorBandTheme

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
            HonorBandTheme {
                MainScreen(viewModel = viewModel)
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
        if (!granted) {
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
}
