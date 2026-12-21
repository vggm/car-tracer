package dev.lnk.cartrace

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.service.AppGraph
import dev.lnk.cartrace.service.AnchorDecision
import dev.lnk.cartrace.service.Autostart
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.service.TelemetryService
import dev.lnk.cartrace.ui.Permissions

/**
 * Black, UI-less activity the service puts on top at screen off. The head unit restores it on wake;
 * it then starts the service and closes itself.
 */
class WakeAnchorActivity : Activity() {
    private var woke = false
    private var sawSleep = false
    private var btOn = false
    private var createdAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> sawSleep = true
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_ON) btOn = true
            }
            check()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdAt = SystemClock.elapsedRealtime()
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        handler.postDelayed({ check() }, Autostart.ANCHOR_TIMEOUT_MS)
        PrefsPendingDiagStore(this).add(
            "autostart.anchor_shown",
            Autostart.anchorShownText(referrer?.host, savedInstanceState != null),
        )
    }

    override fun onResume() {
        super.onResume()
        check()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(receiver) }
        super.onDestroy()
    }

    private fun check() {
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        if (!interactive) sawSleep = true
        val age = SystemClock.elapsedRealtime() - createdAt
        when (val d = Autostart.onAnchorCheck(interactive, woke, sawSleep, Status.serviceRunning.value, btOn, age)) {
            AnchorDecision.Stay, AnchorDecision.None -> Unit
            is AnchorDecision.Wake -> {
                woke = true
                wake(d.reason.name.lowercase())
            }
        }
    }

    private fun wake(reason: String) {
        val diag = PrefsPendingDiagStore(this)
        val granted = listOf(
            Permissions.FINE_LOCATION,
            Permissions.BACKGROUND_LOCATION,
            Permissions.BLUETOOTH_CONNECT,
        ).filter { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
        if (Permissions.canStartService(granted, AppGraph.get(this).settings.simulated)) {
            try {
                startForegroundService(Intent(this, TelemetryService::class.java).setAction("anchor.$reason"))
                diag.add("autostart.woke", "requested reason=$reason")
            } catch (e: Exception) {
                diag.add("autostart.start_failed", "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
            }
        } else {
            diag.add("autostart.woke", "missing permissions reason=$reason")
        }
        finishAndRemoveTask()
    }
}
