package com.thrall.band.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.thrall.band.BandCompanionApp

class BluetoothAclReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? BandCompanionApp ?: return
        val manager = app.connectionManager
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                val address = runCatching { device?.address }.getOrNull()
                if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                    manager.onAclConnected(address)
                } else {
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                        BluetoothDevice.BOND_BONDED -> manager.onBondState(address, true)
                        BluetoothDevice.BOND_NONE -> manager.onBondState(address, false)
                    }
                }
            }
            BluetoothAdapter.ACTION_STATE_CHANGED ->
                manager.onAdapterState(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR))
        }
    }
}
