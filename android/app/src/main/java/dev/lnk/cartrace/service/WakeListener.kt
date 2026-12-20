package dev.lnk.cartrace.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.util.Log
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.ui.Permissions

/**
 * Notification listener used only to come back after a firmware force-stop: the system rebinds
 * enabled listeners, which restarts the process. It never reads notifications.
 */
class WakeListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val pending = PrefsPendingDiagStore(this)
            val granted = listOf(
                Permissions.FINE_LOCATION,
                Permissions.BACKGROUND_LOCATION,
                Permissions.BLUETOOTH_CONNECT,
            ).filter { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
            val canStart = Permissions.canStartService(granted, AppGraph.get(this).settings.simulated)
            val decision = Autostart.onListenerConnected(Status.serviceRunning.value, canStart)
            if (decision == ListenerDecision.START) {
                try {
                    startForegroundService(Intent(this, TelemetryService::class.java))
                } catch (e: Exception) {
                    pending.add("autostart.start_failed", "trigger=listener ${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
                }
            }
            val prefs = getSharedPreferences(Autostart.PREFS, Context.MODE_PRIVATE)
            val lastBtOff = if (prefs.contains(Autostart.KEY_LAST_BT_OFF)) prefs.getLong(Autostart.KEY_LAST_BT_OFF, 0) else null
            pending.add("autostart.listener", Autostart.listenerText(decision, System.currentTimeMillis(), lastBtOff))
        } catch (e: Exception) {
            Log.w("CarTrace", "listener connected failed", e)
        }
    }
}
