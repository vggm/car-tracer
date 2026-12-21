package dev.lnk.cartrace.service

import android.app.ApplicationExitInfo
import android.bluetooth.BluetoothAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutostartTest {
    @Test fun bluetoothOffStates() {
        assertTrue(Autostart.isBluetoothOff(BluetoothAdapter.STATE_TURNING_OFF))
        assertTrue(Autostart.isBluetoothOff(BluetoothAdapter.STATE_OFF))
        assertFalse(Autostart.isBluetoothOff(BluetoothAdapter.STATE_ON))
        assertFalse(Autostart.isBluetoothOff(BluetoothAdapter.STATE_TURNING_ON))
    }

    @Test fun multipleExitsAreReportedOldestFirstUntilThePreviousCursor() {
        val history = listOf(300L, 200L, 100L)
        assertEquals(listOf(200L, 300L), Autostart.unreportedExits(history, 100L) { it })
        assertTrue(Autostart.unreportedExits(history, 300L) { it }.isEmpty())
        assertEquals(history.reversed(), Autostart.unreportedExits(history, null) { it })
        assertEquals(listOf(50L), Autostart.unreportedExits(listOf(50L, 100L), 100L) { it })
    }

    @Test fun listenerWaitsDuringShutdownEvenWithLitScreen() {
        val gate = ListenerGate(1000)
        assertEquals(null, gate.check(1000, btOn = false, interactive = true))
        assertEquals(null, gate.check(30_999, btOn = false, interactive = true))
        assertEquals(WakeReason.TIMEOUT, gate.check(31_000, btOn = false, interactive = true))
    }

    @Test fun bluetoothStartsCaptureWithDarkScreen() {
        val gate = ListenerGate(0)
        assertEquals(WakeReason.BT_ON, gate.check(0, btOn = true, interactive = false))
    }

    @Test fun listenerDetectsScreenTransitionOrExplicitWake() {
        val gate = ListenerGate(0)
        assertEquals(null, gate.check(0, false, false))
        assertEquals(WakeReason.SCREEN_ON, gate.check(2000, false, true))
        assertEquals(WakeReason.SCREEN_ON, ListenerGate(0).check(300, false, true, screenOn = true))
    }

    @Test fun elapsedTimeIncludesOvernightSuspension() {
        assertEquals(WakeReason.TIMEOUT, ListenerGate(0).check(28_800_000, false, true))
    }

    @Test fun reasonNames() {
        assertEquals("USER_REQUESTED", Autostart.reasonName(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("SIGNALED", Autostart.reasonName(ApplicationExitInfo.REASON_SIGNALED))
        assertEquals("LOW_MEMORY", Autostart.reasonName(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals("PACKAGE_UPDATED", Autostart.reasonName(ApplicationExitInfo.REASON_PACKAGE_UPDATED))
        assertEquals("REASON_99", Autostart.reasonName(99))
    }

    @Test fun exitTextWithRecentScreenOff() {
        assertEquals(
            "reason=USER_REQUESTED desc=stop pkg exit_age_s=300 after_screen_off_s=21",
            Autostart.exitText("USER_REQUESTED", "stop pkg", exitMs = 100_000, lastScreenOffMs = 79_000, nowMs = 400_000),
        )
    }

    @Test fun exitTextOmitsStaleOrFutureScreenOff() {
        val stale = Autostart.exitText("SIGNALED", null, exitMs = 1_000_000, lastScreenOffMs = 1_000_000 - 600_001, nowMs = 1_000_000)
        assertEquals("reason=SIGNALED desc=- exit_age_s=0", stale)
        val future = Autostart.exitText("SIGNALED", null, exitMs = 1_000_000, lastScreenOffMs = 1_000_001, nowMs = 1_000_000)
        assertEquals("reason=SIGNALED desc=- exit_age_s=0", future)
        assertEquals("reason=SIGNALED desc=- exit_age_s=0", Autostart.exitText("SIGNALED", null, 1_000_000, null, 1_000_000))
    }

    @Test fun exitTextWithBothMarks() {
        assertEquals(
            "reason=SIGNALED desc=- exit_age_s=0 after_screen_off_s=21 after_bt_off_s=40",
            Autostart.exitText("SIGNALED", null, exitMs = 100_000, lastScreenOffMs = 79_000, lastBtOffMs = 60_000, nowMs = 100_000),
        )
    }

    @Test fun exitTextWithOnlyBtOff() {
        assertEquals(
            "reason=SIGNALED desc=- exit_age_s=0 after_bt_off_s=40",
            Autostart.exitText("SIGNALED", null, exitMs = 100_000, lastScreenOffMs = null, lastBtOffMs = 60_000, nowMs = 100_000),
        )
    }

    @Test fun exitTextOmitsStaleBtOff() {
        assertEquals(
            "reason=SIGNALED desc=- exit_age_s=0",
            Autostart.exitText("SIGNALED", null, exitMs = 1_000_000, lastScreenOffMs = null, lastBtOffMs = 1_000_000 - 600_001, nowMs = 1_000_000),
        )
    }

    @Test fun listenerDecision() {
        assertEquals(ListenerDecision.ALREADY_RUNNING, Autostart.onListenerConnected(true, true))
        assertEquals(ListenerDecision.ALREADY_RUNNING, Autostart.onListenerConnected(true, false))
        assertEquals(ListenerDecision.START, Autostart.onListenerConnected(false, true))
        assertEquals(ListenerDecision.MISSING_PERMISSIONS, Autostart.onListenerConnected(false, false))
    }

    @Test fun listenerTextIncludesBtOffAge() {
        assertEquals("eligible", Autostart.listenerText(ListenerDecision.START, 100_000, null))
        assertEquals("running after_bt_off_s=50", Autostart.listenerText(ListenerDecision.ALREADY_RUNNING, 100_000, 50_000))
        assertEquals("missing_permissions after_bt_off_s=0", Autostart.listenerText(ListenerDecision.MISSING_PERMISSIONS, 100_000, 100_000))
        assertEquals("eligible", Autostart.listenerText(ListenerDecision.START, 100_000, 200_000))
        assertEquals("eligible after_bt_off_s=86400", Autostart.listenerText(ListenerDecision.START, 86_500_000, 100_000))
    }
}
