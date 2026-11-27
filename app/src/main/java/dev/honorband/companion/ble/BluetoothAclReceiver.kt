package dev.honorband.companion.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.honorband.companion.BandCompanionApp

class BluetoothAclReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BandCompanion"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? BandCompanionApp ?: return
        val state = app.connectionManager.connectionState.value
        if (app.connectionManager.isPaused() ||
            state == ConnectionState.CONNECTING ||
            state == ConnectionState.NEGOTIATING ||
            state == ConnectionState.READY
        ) {
            return
        }

        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                Log.i(TAG, "ACL_CONNECTED_WAKEUP")
                app.connectionManager.ensureConnectedAsync()
            }
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_ON) {
                    Log.i(TAG, "BT_ON_WAKEUP")
                    app.connectionManager.ensureConnectedAsync()
                }
            }
        }
    }
}
