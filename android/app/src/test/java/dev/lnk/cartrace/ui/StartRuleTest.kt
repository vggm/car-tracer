package dev.lnk.cartrace.ui

import dev.lnk.cartrace.ui.Screen.DTC
import dev.lnk.cartrace.ui.Screen.LIVE
import dev.lnk.cartrace.ui.Screen.SETTINGS
import dev.lnk.cartrace.ui.Screen.STATUS
import org.junit.Assert.assertEquals
import org.junit.Test

class StartRuleTest {
    private val rule = StartRule()

    @Test fun greenAtOpenGoesStraightToLive() = assertEquals(LIVE, rule.next(STATUS, 1L, true, 0))

    @Test fun greenMustHoldForOneSecond() {
        assertEquals(STATUS, rule.next(STATUS, 1L, false, 0))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 5_000))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 5_999))
        assertEquals(LIVE, rule.next(STATUS, 1L, true, 6_000))
    }

    @Test fun aWarningRestartsTheHold() {
        rule.next(STATUS, 1L, false, 0)
        rule.next(STATUS, 1L, true, 1_000)
        rule.next(STATUS, 1L, false, 1_500)
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 2_100))
        assertEquals(LIVE, rule.next(STATUS, 1L, true, 3_100))
    }

    @Test fun happensOncePerSession() {
        assertEquals(LIVE, rule.next(STATUS, 1L, true, 0))
        assertEquals(LIVE, rule.next(LIVE, 1L, false, 1_000))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 9_000))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 20_000))
    }

    @Test fun touchingTheRailCancels() {
        rule.next(STATUS, 1L, false, 0)
        rule.cancel()
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 1_000))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 9_000))
    }

    @Test fun theFirstSessionArrivingLateIsNotANewOne() {
        rule.next(STATUS, null, false, 0)
        rule.cancel()
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 1_000))
        assertEquals(STATUS, rule.next(STATUS, 1L, true, 9_000))
    }

    @Test fun aNewSessionGoesBackToStatusAndRearms() {
        rule.next(STATUS, 1L, true, 0)
        assertEquals(STATUS, rule.next(LIVE, 2L, true, 60_000))
        assertEquals(STATUS, rule.next(STATUS, 2L, true, 60_999))
        assertEquals(LIVE, rule.next(STATUS, 2L, true, 61_000))
    }

    @Test fun aNewSessionRearmsAfterACancel() {
        rule.next(STATUS, 1L, false, 0)
        rule.cancel()
        rule.next(STATUS, 2L, false, 1_000)
        rule.next(STATUS, 2L, true, 2_000)
        assertEquals(LIVE, rule.next(STATUS, 2L, true, 3_000))
    }

    @Test fun aNewSessionLeavesFaultsAndSettingsAlone() {
        for (screen in listOf(DTC, SETTINGS)) {
            val r = StartRule()
            r.next(STATUS, 1L, false, 0)
            assertEquals(screen, r.next(screen, 2L, true, 1_000))
            assertEquals(screen, r.next(screen, 2L, true, 9_000))
        }
    }

    @Test fun restoredStateDoesNotCountAsOpeningAgain() {
        rule.next(STATUS, 1L, false, 0)
        val restored = StartRule(rule.session, rule.armed, rule.opened)
        assertEquals(STATUS, restored.next(STATUS, 1L, true, 100))
        assertEquals(LIVE, restored.next(STATUS, 1L, true, 1_100))
    }
}
