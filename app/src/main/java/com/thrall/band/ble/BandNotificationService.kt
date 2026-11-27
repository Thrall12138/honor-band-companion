package com.thrall.band.ble

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.thrall.band.BandCompanionApp

/**
 * System-bound NotificationListenerService providing stock-equivalent OS keep-alive
 * without idle BLE polling.
 */
class BandNotificationService : NotificationListenerService() {
    companion object {
        private const val TAG = "BandCompanion"
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "NOTIF_LISTENER_CONNECTED")
        val app = application as? BandCompanionApp ?: return
        app.dailyToolsBridge.updateActiveListenerComponent(
            ComponentName(this, BandNotificationService::class.java)
        )
        if (!app.connectionManager.isPaused()) {
            app.connectionManager.ensureConnectedAsync()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val app = application as? BandCompanionApp ?: return
        app.dailyToolsBridge.updateActiveListenerComponent(null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as? BandCompanionApp ?: return
        app.dailyToolsBridge.onSystemNotificationPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as? BandCompanionApp ?: return
        app.dailyToolsBridge.onSystemNotificationRemoved(sbn)
    }
}
