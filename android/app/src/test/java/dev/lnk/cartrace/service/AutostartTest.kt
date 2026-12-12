package dev.lnk.cartrace.service

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutostartTest {
    @Test fun armsOnlyWithOverlay() {
        assertEquals(ArmAction.ARM, Autostart.onScreenOff(true))
        assertEquals(ArmAction.NO_OVERLAY, Autostart.onScreenOff(false))
    }

    @Test fun anchorStaysWhileScreenOffAndWakesOnce() {
        assertEquals(AnchorAction.STAY, Autostart.onAnchorVisible(interactive = false, alreadyWoke = false))
        assertEquals(AnchorAction.WAKE, Autostart.onAnchorVisible(interactive = true, alreadyWoke = false))
        assertEquals(AnchorAction.NONE, Autostart.onAnchorVisible(interactive = true, alreadyWoke = true))
        assertEquals(AnchorAction.NONE, Autostart.onAnchorVisible(interactive = false, alreadyWoke = true))
    }

    @Test fun newExitWhenDifferentFromReported() {
        assertTrue(Autostart.isNewExit(1_000, null))
        assertTrue(Autostart.isNewExit(2_000, 1_000))
        assertFalse(Autostart.isNewExit(1_000, 1_000))
        assertTrue(Autostart.isNewExit(500, 1_000))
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
}
