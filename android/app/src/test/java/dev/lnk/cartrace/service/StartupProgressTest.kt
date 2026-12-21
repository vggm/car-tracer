package dev.lnk.cartrace.service

import org.junit.Assert.*
import org.junit.Test

class StartupProgressTest {
    @Test fun oldRecordsNeverProveTheCurrentSessionIsWorking() {
        val run = StartupProgress(0)
        assertFalse(run.mark("previous", Milestone.UPLOAD, 1000))
        assertEquals(Milestone.entries.toSet(), run.missing(5000))
    }

    @Test fun onlyFirstSampleIsReportedButLaterOnesRefreshHealth() {
        val run = StartupProgress(0)
        val id = run.session.id
        assertTrue(run.mark(id, Milestone.GPS, 1000))
        assertFalse(run.mark(id, Milestone.GPS, 70_000))
        assertTrue(run.mark(id, Milestone.OBD, 5000))
        assertTrue(run.mark(id, Milestone.UPLOAD, 60_000))
        assertEquals(setOf(Milestone.OBD), run.missing(90_000))
    }
}
