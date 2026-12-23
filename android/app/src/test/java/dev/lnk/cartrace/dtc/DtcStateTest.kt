package dev.lnk.cartrace.dtc

import dev.lnk.cartrace.contract.DtcRecord
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.Events
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DtcStateTest {
    private fun codes(vararg c: String) = DtcRecord("d", "s", 0, 0, c.toList(), emptyList())
    private fun event(name: String, detail: String) = EventRecord("e", "s", 0, 0, name, detail)

    private val read = DtcState().onRecord(codes("P0401"), 1_000L)
    private val clearing = read.requested("x", clear = true, nowMs = 10_000L)

    @Test fun everyDtcRecordReplacesTheLatestReading() {
        assertNull(DtcState().reading)
        assertEquals(DtcReading(listOf("P0401"), emptyList(), 1_000L), read.reading)
        assertEquals(DtcReading(emptyList(), emptyList(), 2_000L), read.onRecord(codes(), 2_000L).reading)
    }

    @Test fun busyFromTheRequestToItsResult() {
        assertFalse(read.busy(10_000L))
        assertTrue(clearing.busy(10_000L))
        val done = clearing.onRecord(codes(), 2_000L).onRecord(event(Events.DTC_CLEAR, "x"), 2_000L)
        assertFalse(done.busy(10_001L))
    }

    @Test fun resultsOfOtherRequestsAreIgnored() {
        val s = clearing.onRecord(event(Events.DTC_CLEAR, "from-the-bot"), 2_000L)
        assertEquals(clearing, s)
    }

    @Test fun clearedWhenTheRereadHasNothing() {
        val s = clearing.onRecord(codes(), 2_000L).onRecord(event(Events.DTC_CLEAR, "x"), 2_000L)
        assertEquals(DtcOutcome.CLEARED, s.result(10_001L))
    }

    @Test fun stillPresentWhenTheRereadStillHasCodes() {
        val s = clearing.onRecord(codes("P0401"), 2_000L).onRecord(event(Events.DTC_CLEAR, "x"), 2_000L)
        assertEquals(DtcOutcome.STILL_PRESENT, s.result(10_001L))
    }

    @Test fun unverifiedWhenTheClearComesWithoutAReread() {
        val s = clearing.onRecord(event(Events.DTC_CLEAR, "x"), 2_000L)
        assertEquals(DtcOutcome.UNVERIFIED, s.result(10_001L))
    }

    @Test fun clearFailuresByReason() {
        fun failed(reason: String) = clearing.onRecord(event(Events.DTC_CLEAR_FAILED, "x $reason"), 2_000L).result(10_001L)
        assertEquals(DtcOutcome.ENGINE_RUNNING, failed("engine_running"))
        assertEquals(DtcOutcome.NOT_CONNECTED, failed("obd_not_connected"))
        assertEquals(DtcOutcome.REJECTED, failed("rejected"))
        assertEquals(DtcOutcome.CLEAR_ERROR, failed("obd_error"))
    }

    @Test fun aGoodScanSaysNothingAndAFailedOneDoes() {
        val scanning = read.requested("y", clear = false, nowMs = 10_000L)
        assertNull(scanning.onRecord(event(Events.DTC_SCAN, "y"), 2_000L).result(10_001L))
        assertEquals(
            DtcOutcome.READ_FAILED,
            scanning.onRecord(event(Events.DTC_SCAN_FAILED, "y obd_error"), 2_000L).result(10_001L),
        )
        assertEquals(
            DtcOutcome.NOT_CONNECTED,
            scanning.onRecord(event(Events.DTC_SCAN_FAILED, "y obd_not_connected"), 2_000L).result(10_001L),
        )
    }

    @Test fun nobodyAnsweringNeverLeavesItStuck() {
        val later = 10_000L + DtcState.NO_ANSWER_MS
        assertTrue(clearing.busy(later - 1))
        assertNull(clearing.result(later - 1))
        assertFalse(clearing.busy(later))
        assertEquals(DtcOutcome.CLEAR_NO_ANSWER, clearing.result(later))
        assertEquals(DtcOutcome.READ_NO_ANSWER, read.requested("y", false, 10_000L).result(later))
    }

    @Test fun aLateAnswerStillCounts() {
        val s = clearing.onRecord(event(Events.DTC_CLEAR_FAILED, "x engine_running"), 2_000L)
        assertEquals(DtcOutcome.ENGINE_RUNNING, s.result(10_000L + DtcState.NO_ANSWER_MS * 2))
    }

    @Test fun aNewRequestOrAFreshReadingDropsTheOldMessage() {
        val failed = clearing.onRecord(event(Events.DTC_CLEAR_FAILED, "x rejected"), 2_000L)
        assertNull(failed.requested("z", false, 20_000L).result(20_000L))
        assertNull(failed.onRecord(codes(), 3_000L).result(20_000L))
    }
}
