package dev.lnk.cartrace.service

import dev.lnk.cartrace.dtc.DtcState
import dev.lnk.cartrace.upload.UploadOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StatusRecordTest {
    @Before fun reset() = Status.reset()

    private fun assertErrors(vararg messages: String) {
        val re = Regex("""\d{2}:\d{2} · """)
        assertEquals(messages.toList(), Status.errors.value.map { it.replace(re, "") })
        assertTrue(Status.errors.value.all { re.containsMatchIn(it) })
    }

    @Test fun discardedIsRecordedInErrors() {
        Status.recordUpload(1_000L, UploadOutcome.Discarded(400, "bad json"))
        assertEquals(1_000L to UploadOutcome.Discarded(400, "bad json"), Status.lastUpload.value)
        assertErrors("Lote descartado (HTTP 400): bad json")
    }

    @Test fun sentWithRejectedIsRecordedInErrors() {
        Status.recordUpload(1_000L, UploadOutcome.Sent(4, 0, 2, "ts out of range"))
        assertErrors("Servidor rechazó 2 registros: ts out of range")
    }

    @Test fun cleanSentAndRetriesAddNoErrors() {
        Status.recordUpload(1L, UploadOutcome.Sent(4, 1, 0))
        Status.recordUpload(2L, UploadOutcome.Retry("http 500"))
        Status.recordUpload(3L, UploadOutcome.Idle)
        assertEquals(emptyList<String>(), Status.errors.value)
    }

    @Test fun addErrorPrefixesTheTime() {
        val at = 1_700_000_000_000L
        Status.addError("boom", at)
        val hhmm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at))
        assertEquals(listOf("$hhmm · boom"), Status.errors.value)
    }

    @Test fun nextUploadAtIsSetAndClearedByReset() {
        Status.setNextUploadAt(5L)
        assertEquals(5L, Status.nextUploadAtMs.value)
        Status.reset()
        assertEquals(null, Status.nextUploadAtMs.value)
    }

    @Test fun dtcStateIsUpdatedAndReset() {
        Status.updateDtc { it.requested("x", clear = false, nowMs = 1L) }
        assertEquals("x", Status.dtc.value.request?.id)
        Status.reset()
        assertEquals(DtcState(), Status.dtc.value)
    }

    @Test fun liveObdMergesValuesAndResets() {
        Status.mergeLiveObd(mapOf("rpm" to 900.0), 10L)
        Status.mergeLiveObd(mapOf("speed_kmh" to 30.0), 20L)
        assertEquals(LiveObd(mapOf("rpm" to 900.0, "speed_kmh" to 30.0), 20L), Status.liveObd.value)
        Status.reset()
        assertEquals(null, Status.liveObd.value)
    }
}
