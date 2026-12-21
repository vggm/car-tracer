package dev.lnk.cartrace.service

import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.ui.Permissions

/** Rebinding can happen during shutdown. Wait without a wake lock or an open OBD socket. */
class WakeListener : NotificationListenerService() {
    private val pending by lazy { PrefsPendingDiagStore(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var gate: ListenerGate? = null
    private var registered = false
    private val poll = Runnable { checkWake() }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) checkWake(screenOn = true)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        cancelWait()
        gate = ListenerGate(SystemClock.elapsedRealtime())
        checkWake(initial = true)
    }

    private fun checkWake(initial: Boolean = false, screenOn: Boolean = false) {
        val active = gate ?: return
        try {
            val granted = listOf(
                Permissions.FINE_LOCATION, Permissions.BACKGROUND_LOCATION, Permissions.BLUETOOTH_CONNECT,
            ).filter { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
            val simulated = AppGraph.get(this).settings.simulated
            val decision = Autostart.onListenerConnected(
                Status.serviceRunning.value, Permissions.canStartService(granted, simulated),
            )
            if (initial || decision != ListenerDecision.START) {
                val prefs = getSharedPreferences(Autostart.PREFS, MODE_PRIVATE)
                val off = prefs.getLong(Autostart.KEY_LAST_BT_OFF, 0).takeIf { it > 0 }
                pending.add("autostart.listener", Autostart.listenerText(decision, System.currentTimeMillis(), off))
            }
            if (decision != ListenerDecision.START) return cancelWait()

            // Read the adapter itself, even on firmware which does not deliver the Bluetooth broadcast.
            val btOn = runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
                .getOrDefault(false)
            val interactive = getSystemService(PowerManager::class.java).isInteractive
            val reason = active.check(SystemClock.elapsedRealtime(), btOn, interactive, screenOn)
            if (!simulated && reason == null) {
                if (initial) {
                    pending.add("autostart.waiting", "interactive=$interactive")
                    registered = runCatching {
                        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED)
                    }.isSuccess
                }
                handler.postDelayed(poll, 2_000L)
                return
            }
            cancelWait()
            val trigger = if (simulated) "simulated" else requireNotNull(reason).name.lowercase()
            pending.add("autostart.requested", "trigger=listener.$trigger")
            startForegroundService(Intent(this, TelemetryService::class.java).setAction("listener.$trigger"))
        } catch (e: Exception) {
            cancelWait()
            pending.add("autostart.start_failed", "trigger=listener ${e.javaClass.simpleName}: ${e.message.orEmpty()}")
        }
    }

    private fun cancelWait() {
        gate = null
        handler.removeCallbacks(poll)
        if (registered) runCatching { unregisterReceiver(screen) }
        registered = false
    }

    override fun onListenerDisconnected() {
        cancelWait()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        cancelWait()
        super.onDestroy()
    }
}
