package dev.lnk.cartrace.live

import kotlin.math.ceil

/** One point of the charts; [tMs] is on the elapsed-realtime clock. */
data class LiveSample(val tMs: Long, val speed: Double?, val rpm: Double?, val turbo: Double?)

const val HISTORY_MS = 300_000L
private const val SAMPLE_MS = 1_000L
private const val LINE_GAP_MS = 15_000L
private const val MINUTE_MS = 60_000L

/** The last five minutes, at most one sample per second. */
class LiveHistory {
    private val buffer = ArrayDeque<LiveSample>()

    fun add(tMs: Long, speed: Double?, rpm: Double?, turbo: Double?) {
        val last = buffer.lastOrNull()
        if (last != null && tMs - last.tMs < SAMPLE_MS) {
            buffer[buffer.lastIndex] =
                last.copy(speed = speed ?: last.speed, rpm = rpm ?: last.rpm, turbo = turbo ?: last.turbo)
        } else {
            buffer.addLast(LiveSample(tMs, speed, rpm, turbo))
        }
        while (buffer.first().tMs < tMs - HISTORY_MS) buffer.removeFirst()
    }

    fun samples(): List<LiveSample> = buffer.toList()
}

/** The points of one series, split where nothing was read for more than 15 s. */
fun lines(samples: List<LiveSample>, value: (LiveSample) -> Double?): List<List<Pair<Long, Double>>> {
    val out = mutableListOf<MutableList<Pair<Long, Double>>>()
    for (s in samples) {
        val v = value(s) ?: continue
        val previous = out.lastOrNull()?.last()?.first
        if (previous == null || s.tMs - previous > LINE_GAP_MS) out.add(mutableListOf())
        out.last().add(s.tMs to v)
    }
    return out
}

/** Top of a chart: [base], or the next multiple of [step] that holds every value. */
fun chartMax(values: List<Double>, base: Double, step: Double): Double =
    maxOf(base, ceil((values.maxOrNull() ?: 0.0) / step) * step)

/** Whole minutes (wall clock) inside the charted window that ends at [nowWallMs]. */
fun minuteMarks(nowWallMs: Long): List<Long> {
    val first = (nowWallMs - HISTORY_MS + MINUTE_MS - 1) / MINUTE_MS * MINUTE_MS
    return (first..nowWallMs step MINUTE_MS).toList()
}
