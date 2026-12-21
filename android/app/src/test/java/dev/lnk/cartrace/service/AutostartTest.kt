package dev.lnk.cartrace.service

import android.app.ApplicationExitInfo
import android.bluetooth.BluetoothAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutostartTest {
    @Test fun armsOnlyWithOverlay() {
        assertEquals(ArmAction.ARM, Autostart.onScreenOff(true))
        assertEquals(ArmAction.NO_OVERLAY, Autostart.onScreenOff(false))
    }

    private fun check(
        interactive: Boolean = true,
        alreadyWoke: Boolean = false,
        sawSleep: Boolean = false,
        serviceRunning: Boolean = true,
        btOn: Boolean = false,
        ageMs: Long = 0,
    ) = Autostart.onAnchorCheck(interactive, alreadyWoke, sawSleep, serviceRunning, btOn, ageMs)

    @Test fun anchorStaysWhileScreenOffAndWakesOnce() {
        // armed by screen off: created non-interactive, so sawSleep is true
        assertEquals(AnchorDecision.Stay, check(interactive = false, sawSleep = true))
        assertEquals(AnchorDecision.Wake(WakeReason.SCREEN_ON), check(interactive = true, sawSleep = true))
        assertEquals(AnchorDecision.None, check(interactive = true, alreadyWoke = true, sawSleep = true))
        assertEquals(AnchorDecision.None, check(interactive = false, alreadyWoke = true, sawSleep = true))
    }

    @Test fun anchorArmedByBluetoothStaysWithScreenOn() {
        assertEquals(AnchorDecision.Stay, check())
        assertEquals(AnchorDecision.Stay, check(ageMs = 179_999))
    }

    @Test fun anchorWakesWhenProcessWasRestored() {
        assertEquals(AnchorDecision.Wake(WakeReason.RESTORED), check(serviceRunning = false))
    }

    @Test fun anchorWakesOnBluetoothOn() {
        assertEquals(AnchorDecision.Wake(WakeReason.BT_ON), check(btOn = true))
    }

    @Test fun anchorWakesOnTimeout() {
        assertEquals(AnchorDecision.Wake(WakeReason.TIMEOUT), check(ageMs = 180_000))
        assertEquals(AnchorDecision.Wake(WakeReason.TIMEOUT), check(ageMs = 500_000))
    }

    @Test fun anchorDecisionPrecedence() {
        assertEquals(AnchorDecision.Wake(WakeReason.SCREEN_ON), check(sawSleep = true, serviceRunning = false, btOn = true, ageMs = 999_999))
        assertEquals(AnchorDecision.Wake(WakeReason.RESTORED), check(serviceRunning = false, btOn = true, ageMs = 999_999))
        assertEquals(AnchorDecision.Wake(WakeReason.BT_ON), check(btOn = true, ageMs = 999_999))
        assertEquals(AnchorDecision.Stay, check(interactive = false, serviceRunning = false, btOn = true, ageMs = 999_999))
        assertEquals(AnchorDecision.None, check(alreadyWoke = true, interactive = false, sawSleep = true, btOn = true, ageMs = 999_999))
    }

    @Test fun bluetoothOffStates() {
        assertTrue(Autostart.isBluetoothOff(BluetoothAdapter.STATE_TURNING_OFF))
        assertTrue(Autostart.isBluetoothOff(BluetoothAdapter.STATE_OFF))
        assertFalse(Autostart.isBluetoothOff(BluetoothAdapter.STATE_ON))
        assertFalse(Autostart.isBluetoothOff(BluetoothAdapter.STATE_TURNING_ON))
    }

    @Test fun armsOnBluetoothOffOnlyWithOverlay() {
        assertEquals(ArmAction.ARM, Autostart.onBluetoothOff(true))
        assertEquals(ArmAction.NO_OVERLAY, Autostart.onBluetoothOff(false))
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

    @Test fun anchorShownText() {
        assertEquals("by=dev.lnk.cartrace restored=false", Autostart.anchorShownText("dev.lnk.cartrace", false))
        assertEquals("by=- restored=true", Autostart.anchorShownText(null, true))
        assertEquals("by=- restored=false", Autostart.anchorShownText("", false))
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
