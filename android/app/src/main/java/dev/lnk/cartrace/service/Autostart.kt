package dev.lnk.cartrace.service

import android.app.ApplicationExitInfo
import android.bluetooth.BluetoothAdapter

enum class ArmAction { ARM, NO_OVERLAY }

enum class ListenerDecision { ALREADY_RUNNING, START, MISSING_PERMISSIONS }

enum class WakeReason { SCREEN_ON, RESTORED, BT_ON, TIMEOUT }

sealed class AnchorDecision {
    object Stay : AnchorDecision()
    object None : AnchorDecision()
    data class Wake(val reason: WakeReason) : AnchorDecision()
}

/** Pure decision logic for autostart; the Android glue lives elsewhere. */
object Autostart {
    const val SCREEN_OFF_WINDOW_MS = 600_000L
    const val ANCHOR_TIMEOUT_MS = 180_000L
    const val PREFS = "autostart"
    const val KEY_LAST_BT_OFF = "last_bt_off_ms"

    fun onListenerConnected(serviceRunning: Boolean, canStart: Boolean): ListenerDecision = when {
        serviceRunning -> ListenerDecision.ALREADY_RUNNING
        canStart -> ListenerDecision.START
        else -> ListenerDecision.MISSING_PERMISSIONS
    }

    fun listenerText(decision: ListenerDecision, nowMs: Long, lastBtOffMs: Long?): String {
        val base = when (decision) {
            ListenerDecision.START -> "eligible"
            ListenerDecision.ALREADY_RUNNING -> "running"
            ListenerDecision.MISSING_PERMISSIONS -> "missing_permissions"
        }
        val bt = if (lastBtOffMs != null && nowMs >= lastBtOffMs) " after_bt_off_s=${(nowMs - lastBtOffMs) / 1000}" else ""
        return base + bt
    }

    fun onScreenOff(overlayGranted: Boolean): ArmAction =
        if (overlayGranted) ArmAction.ARM else ArmAction.NO_OVERLAY

    fun onBluetoothOff(overlayGranted: Boolean): ArmAction = onScreenOff(overlayGranted)

    fun isBluetoothOff(state: Int): Boolean =
        state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF

    fun onAnchorCheck(
        interactive: Boolean,
        alreadyWoke: Boolean,
        sawSleep: Boolean,
        serviceRunning: Boolean,
        btOn: Boolean,
        ageMs: Long,
    ): AnchorDecision = when {
        alreadyWoke -> AnchorDecision.None
        !interactive -> AnchorDecision.Stay
        sawSleep -> AnchorDecision.Wake(WakeReason.SCREEN_ON)
        !serviceRunning -> AnchorDecision.Wake(WakeReason.RESTORED)
        btOn -> AnchorDecision.Wake(WakeReason.BT_ON)
        ageMs >= ANCHOR_TIMEOUT_MS -> AnchorDecision.Wake(WakeReason.TIMEOUT)
        else -> AnchorDecision.Stay
    }

    /** Android returns newest first. Stop at the previous cursor, even after a clock correction. */
    fun <T> unreportedExits(newestFirst: List<T>, lastReportedMs: Long?, timestamp: (T) -> Long): List<T> =
        newestFirst.takeWhile { timestamp(it) != lastReportedMs }.asReversed()

    fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    fun anchorShownText(referrerHost: String?, restored: Boolean): String =
        "by=${if (referrerHost.isNullOrBlank()) "-" else referrerHost} restored=$restored"

    fun exitText(
        reason: String,
        description: String?,
        exitMs: Long,
        lastScreenOffMs: Long?,
        nowMs: Long,
        lastBtOffMs: Long? = null,
    ): String {
        val desc = if (description.isNullOrBlank()) "-" else description
        val base = "reason=$reason desc=$desc exit_age_s=${(nowMs - exitMs) / 1000}"
        val sinceOff = lastScreenOffMs?.let { exitMs - it }
        val sinceBtOff = lastBtOffMs?.let { exitMs - it }
        val screen = if (sinceOff != null && sinceOff in 0..SCREEN_OFF_WINDOW_MS) " after_screen_off_s=${sinceOff / 1000}" else ""
        val bt = if (sinceBtOff != null && sinceBtOff in 0..SCREEN_OFF_WINDOW_MS) " after_bt_off_s=${sinceBtOff / 1000}" else ""
        return base + screen + bt
    }
}

/** One listener connection. A lit display alone can still be the Junsun shutting down. */
class ListenerGate(private val connectedAtMs: Long) {
    private var sawScreenOff = false

    fun check(nowMs: Long, btOn: Boolean, interactive: Boolean, screenOn: Boolean = false): WakeReason? {
        if (!interactive) sawScreenOff = true
        return when {
            btOn -> WakeReason.BT_ON
            screenOn || (interactive && sawScreenOff) -> WakeReason.SCREEN_ON
            nowMs - connectedAtMs >= FALLBACK_MS -> WakeReason.TIMEOUT
            else -> null
        }
    }

    private companion object {
        const val FALLBACK_MS = 30_000L
    }
}
