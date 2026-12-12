package dev.lnk.cartrace

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.service.AnchorAction
import dev.lnk.cartrace.service.AppGraph
import dev.lnk.cartrace.service.Autostart
import dev.lnk.cartrace.service.TelemetryService
import dev.lnk.cartrace.ui.Permissions

/**
 * Black, UI-less activity the service puts on top at screen off. The head unit restores it on wake;
 * it then starts the service and closes itself.
 */
class WakeAnchorActivity : Activity() {
    private var woke = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = check()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED)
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
        runCatching { unregisterReceiver(receiver) }
        super.onDestroy()
    }

    private fun check() {
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        when (Autostart.onAnchorVisible(interactive, woke)) {
            AnchorAction.STAY, AnchorAction.NONE -> Unit
            AnchorAction.WAKE -> {
                woke = true
                wake()
            }
        }
    }

    private fun wake() {
        val diag = PrefsPendingDiagStore(this)
        val granted = listOf(
            Permissions.FINE_LOCATION,
            Permissions.BACKGROUND_LOCATION,
            Permissions.BLUETOOTH_CONNECT,
        ).filter { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
        if (Permissions.canStartService(granted, AppGraph.get(this).settings.simulated)) {
            try {
                startForegroundService(Intent(this, TelemetryService::class.java))
                diag.add("autostart.woke", "started")
            } catch (e: Exception) {
                diag.add("autostart.start_failed", "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
            }
        } else {
            diag.add("autostart.woke", "missing permissions")
        }
        finishAndRemoveTask()
    }
}
