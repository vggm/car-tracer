package dev.lnk.cartrace.core

/** Detects that the device slept: elapsedRealtime advances while uptime does not. */
class SleepDetector(private val clocks: Clocks, private val thresholdMs: Long = 60_000) {
    // The device can suspend before the first scheduled tick.
    private var lastElapsed = clocks.elapsedMs()
    private var lastUptime = clocks.uptimeMs()

    fun tick(): Boolean {
        val e = clocks.elapsedMs()
        val u = clocks.uptimeMs()
        val slept = (e - lastElapsed) - (u - lastUptime) > thresholdMs
        lastElapsed = e
        lastUptime = u
        return slept
    }
}
