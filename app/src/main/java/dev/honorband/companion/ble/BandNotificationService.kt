package dev.honorband.companion.ble

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import dev.honorband.companion.BandCompanionApp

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
        if (!app.connectionManager.isPaused()) {
            app.connectionManager.ensureConnectedAsync()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Notification forwarding hook reserved for Milestone 4.1.
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Synced dismissal hook reserved for Milestone 4.1.
    }
}
