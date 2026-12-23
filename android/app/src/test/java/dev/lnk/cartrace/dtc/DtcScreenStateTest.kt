package dev.lnk.cartrace.dtc

import dev.lnk.cartrace.contract.DtcRecord
import dev.lnk.cartrace.service.LiveObd
import dev.lnk.cartrace.ui.theme.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DtcScreenStateTest {
    private val catalog = DtcCatalog.parse(
        """{"groups":{"a":{"title":"A"},"b":{"title":"B"},"otros":{"title":"Otros códigos"}},
            "codes":{"P0001":{"desc":"uno","group":"a"},"P0002":{"desc":"dos","group":"b"}}}""",
    )
    private fun read(active: List<String>, pending: List<String> = emptyList()) =
        DtcState().onRecord(DtcRecord("d", "s", 0, 0, active, pending), AT)

    private fun screen(state: DtcState, rpm: Double? = 0.0, connected: Boolean = true, now: Long = 100_000L) =
        dtcScreenState(state, catalog, connected, rpm?.let { LiveObd(mapOf("rpm" to it), 100_000L) }, now)

    @Test fun neverRead() {
        val s = screen(DtcState())
        assertEquals("Todavía no se han leído", s.chip)
        assertEquals(Tone.IDLE, s.tone)
        assertNull(s.readAt)
        assertTrue(s.groups.isEmpty())
        assertFalse(s.canClear)
        assertFalse(s.showClearHint)
    }

    @Test fun noCodes() {
        val s = screen(read(emptyList()))
        assertEquals("Sin averías", s.chip)
        assertEquals(Tone.OK, s.tone)
        assertEquals("Leídas a las " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(AT)), s.readAt)
        assertFalse(s.canClear)
        assertFalse(s.showClearHint)
    }

    @Test fun countsCodesAndGroups() {
        val s = screen(read(listOf("P0001", "P0002"), listOf("P0001", "P0003")))
        assertEquals("3 códigos en 3 grupos", s.chip)
        assertEquals(Tone.WARN, s.tone)
        assertEquals(3, s.count)
        assertEquals("1 código en 1 grupo", screen(read(listOf("P0001"))).chip)
    }

    @Test fun clearOnlyWithTheAdapterConnectedAndAFreshRpmOfExactlyZero() {
        val st = read(listOf("P0001"))
        assertTrue(screen(st).canClear)
        assertFalse(screen(st).showClearHint)
        for (s in listOf(
            screen(st, rpm = 850.0),
            screen(st, rpm = 1.0),
            screen(st, rpm = null),
            screen(st, connected = false),
            screen(st, now = 115_000L), // the rpm is 15 s old
        )) {
            assertFalse(s.canClear)
            assertTrue(s.showClearHint)
        }
    }

    @Test fun whileARequestRunsNothingCanBePressed() {
        val st = read(listOf("P0001"))
        val idle = screen(st)
        assertFalse(idle.busy)
        assertNull(idle.progress)
        val clearing = screen(st.requested("x", clear = true, nowMs = 100_000L))
        assertTrue(clearing.busy)
        assertFalse(clearing.canClear)
        assertEquals("Borrando…", clearing.progress)
        assertEquals("Leyendo…", screen(st.requested("x", clear = false, nowMs = 100_000L)).progress)
    }

    @Test fun theOutcomeIsShownOnceItIsOver() {
        val st = read(listOf("P0001")).requested("x", clear = true, nowMs = 0L)
        val s = screen(st)
        assertFalse(s.busy)
        assertEquals(DtcOutcome.CLEAR_NO_ANSWER, s.outcome)
    }

    private companion object {
        const val AT = 1_700_000_000_000L
    }
}
