package dev.lnk.cartrace.live

import dev.lnk.cartrace.gps.GpsFix
import dev.lnk.cartrace.service.LiveObd
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveRecorderTest {
    private val recorder = LiveRecorder()
    private fun fix(lat: Double, mps: Double = 10.0) = GpsFix(0, lat, 1.0, 5.0, mps, null, null)
    private val trip get() = recorder.state.value.trip
    private val samples get() = recorder.state.value.samples

    @Test fun aNewSessionResetsTheTripButKeepsTheHistory() {
        recorder.onSession(1L, 0)
        recorder.onFix(fix(1.0), obd = null, connected = false, tMs = 0)
        recorder.onFix(fix(1.001), null, false, 10_000)
        assertEquals(111.2, trip.distanceM, 0.5)
        recorder.onSession(2L, 20_000)
        assertEquals(0.0, trip.distanceM, 0.0)
        assertEquals(2, samples.size)
    }

    @Test fun theSameOrAMissingSessionChangesNothing() {
        recorder.onSession(1L, 0)
        recorder.onFix(fix(1.0), null, false, 0)
        recorder.onFix(fix(1.001), null, false, 10_000)
        recorder.onSession(1L, 11_000)
        recorder.onSession(null, 12_000)
        assertEquals(111.2, trip.distanceM, 0.5)
    }

    @Test fun obdReadingsGoToTheHistoryAndTheMaximum() {
        recorder.onObd(LiveObd(mapOf("speed_kmh" to 80.0, "rpm" to 2000.0, "intake_kpa" to 150.0), 1_000))
        assertEquals(LiveSample(1_000, 80.0, 2000.0, 0.5), samples.single())
        assertEquals(80.0, trip.maxKmh!!, 0.0)
    }

    @Test fun gpsSpeedFillsTheHistoryOnlyWithoutAFreshObdSpeed() {
        val obd = LiveObd(mapOf("speed_kmh" to 80.0), 0)
        recorder.onFix(fix(1.0), obd, connected = true, tMs = 2_000)
        assertEquals(emptyList<LiveSample>(), samples)
        recorder.onFix(fix(1.0), obd, connected = false, tMs = 4_000)
        recorder.onFix(fix(1.0), obd, connected = true, tMs = 20_000)
        assertEquals(listOf(36.0, 36.0), samples.map { it.speed })
    }
}
