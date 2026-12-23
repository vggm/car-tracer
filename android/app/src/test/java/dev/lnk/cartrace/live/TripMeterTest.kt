package dev.lnk.cartrace.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mirrors server/app/trips.py. 0.001 degrees of latitude is about 111 m. */
class TripMeterTest {
    private val meter = TripMeter(0)

    private fun fix(s: Int, lat: Double, lon: Double = 1.0, acc: Double = 5.0, speed: Double? = 10.0) =
        meter.onFix(s * 1000L, lat, lon, acc, speed)

    @Test fun emptyTrip() {
        val f = meter.figures()
        assertEquals(0.0, f.distanceM, 0.0)
        assertEquals(0L, f.durationMs)
        assertEquals(0.0, f.avgKmh, 0.0)
        assertNull(f.maxKmh)
    }

    @Test fun addsTheHopsBetweenValidPoints() {
        fix(0, 1.0); fix(10, 1.001); fix(20, 1.002)
        assertEquals(222.4, meter.figures().distanceM, 0.5)
    }

    @Test fun ignoresInaccurateNullIslandAndJumpingPoints() {
        fix(0, 1.0)
        fix(3, 1.001, acc = 51.0)
        fix(6, 0.0, 0.0)
        fix(9, 1.1)
        fix(12, 1.001)
        assertEquals(111.2, meter.figures().distanceM, 0.5)
    }

    @Test fun smallHopsCountOnlyWhenMoving() {
        fix(0, 1.0, speed = 0.0)
        fix(3, 1.0001, speed = 0.0) // 11 m while standing: noise
        fix(6, 1.0002, speed = null)
        assertEquals(0.0, meter.figures().distanceM, 0.0)
        fix(9, 1.0003, speed = 2.0)
        assertEquals(11.1, meter.figures().distanceM, 0.5)
    }

    @Test fun timeRunsFromTheStartAndSkipsSilencesOverTwoMinutes() {
        meter.onSample(60_000)
        meter.onSample(180_000)
        meter.onSample(600_000)
        meter.onSample(610_000)
        assertEquals(190_000L, meter.figures().durationMs)
    }

    @Test fun averageIsDistanceOverTime() {
        fix(0, 1.0); fix(10, 1.001)
        assertEquals(40.0, meter.figures().avgKmh, 0.2)
    }

    @Test fun maxPrefersObdOverGps() {
        fix(0, 1.0, speed = 30.0)
        assertEquals(108.0, meter.figures().maxKmh!!, 0.001)
        meter.onObdSpeed(1_000, 90.0)
        meter.onObdSpeed(2_000, 50.0)
        assertEquals(90.0, meter.figures().maxKmh!!, 0.001)
    }

    @Test fun gpsMaxComesFromValidPointsOnly() {
        fix(0, 1.0, speed = 10.0)
        fix(3, 1.0001, acc = 200.0, speed = 60.0)
        assertEquals(36.0, meter.figures().maxKmh!!, 0.001)
    }
}
