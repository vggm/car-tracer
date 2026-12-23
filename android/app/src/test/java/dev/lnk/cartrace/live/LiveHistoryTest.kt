package dev.lnk.cartrace.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveHistoryTest {
    private val history = LiveHistory()

    @Test fun keepsOnlyTheLastFiveMinutes() {
        history.add(0, 10.0, null, null)
        history.add(100_000, 20.0, null, null)
        history.add(300_001, 30.0, null, null)
        assertEquals(listOf(100_000L, 300_001L), history.samples().map { it.tMs })
    }

    @Test fun readingsWithinOneSecondShareASample() {
        history.add(0, 10.0, null, null)
        history.add(400, null, 900.0, null)
        history.add(800, 12.0, null, 0.5)
        history.add(1_000, 13.0, null, null)
        assertEquals(listOf(LiveSample(0, 12.0, 900.0, 0.5), LiveSample(1_000, 13.0, null, null)), history.samples())
    }

    @Test fun staysBoundedOnAFastStream() {
        for (i in 0..5_000) history.add(i * 100L, 1.0, 1.0, 1.0)
        assertEquals(true, history.samples().size <= 301)
    }

    @Test fun aGapOverFifteenSecondsBreaksTheLine() {
        val s = listOf(
            LiveSample(0, 1.0, null, null),
            LiveSample(15_000, 2.0, null, null),
            LiveSample(20_000, null, 800.0, null),
            LiveSample(30_001, 3.0, null, null),
        )
        assertEquals(listOf(listOf(0L to 1.0, 15_000L to 2.0), listOf(30_001L to 3.0)), lines(s, LiveSample::speed))
        assertEquals(emptyList<List<Pair<Long, Double>>>(), lines(s, LiveSample::turbo))
        assertNull(s[0].rpm)
    }

    @Test fun scaleGrowsInStepsAboveTheBase() {
        assertEquals(140.0, chartMax(emptyList(), 140.0, 20.0), 0.0)
        assertEquals(160.0, chartMax(listOf(141.0), 140.0, 20.0), 0.0)
        assertEquals(1.6, chartMax(listOf(0.3, 1.45), 1.2, 0.4), 0.0001)
    }

    @Test fun timeAxisMarksWholeMinutes() {
        val whole = 1_700_000_040_000L
        assertEquals(
            listOf(-180_000L, -120_000L, -60_000L, 0L, 60_000L).map { whole + it },
            minuteMarks(whole + 100_000),
        )
    }
}
