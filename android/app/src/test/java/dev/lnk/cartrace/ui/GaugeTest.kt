package dev.lnk.cartrace.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GaugeTest {
    @Test fun sweepCoversThreeQuartersOfACircle() {
        assertEquals(0f, Gauge.sweep(0f, 200f), 0.01f)
        assertEquals(135f, Gauge.sweep(100f, 200f), 0.01f)
        assertEquals(270f, Gauge.sweep(200f, 200f), 0.01f)
    }

    @Test fun sweepIsClamped() {
        assertEquals(270f, Gauge.sweep(6_000f, 5_000f), 0.01f)
        assertEquals(0f, Gauge.sweep(-3f, 5_000f), 0.01f)
    }

    @Test fun anglesRunClockwiseFromBottomLeft() {
        assertEquals(135f, Gauge.angle(0f, 5_000f), 0.01f)
        assertEquals(378f, Gauge.angle(4_500f, 5_000f), 0.01f)
        assertEquals(405f, Gauge.angle(5_000f, 5_000f), 0.01f)
    }

    @Test fun rpmDigitsRoundToTen() {
        assertEquals(1_890.0, Gauge.roundToTen(1_894.0), 0.0)
        assertEquals(1_900.0, Gauge.roundToTen(1_895.0), 0.0)
    }

    @Test fun turboIsBoostAboveAtmosphereAndNeverNegative() {
        assertEquals(0.42, Gauge.turboBar(142.0)!!, 0.001)
        assertEquals(0.0, Gauge.turboBar(35.0)!!, 0.0)
        assertNull(Gauge.turboBar(null))
    }
}
