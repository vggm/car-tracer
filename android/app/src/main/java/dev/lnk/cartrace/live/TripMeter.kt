package dev.lnk.cartrace.live

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class TripFigures(val distanceM: Double = 0.0, val durationMs: Long = 0, val maxKmh: Double? = null) {
    val avgKmh: Double get() = if (durationMs <= 0) 0.0 else distanceM / durationMs * 3600.0
}

/**
 * Figures of the trip being driven, fed reading by reading. Same definitions as server/app/trips.py and
 * location.py, so they match the panel: valid points, minimum hop, silences that split a trip.
 */
class TripMeter(startMs: Long? = null) {
    private class Point(val tMs: Long, val lat: Double, val lon: Double)

    private var lastMs = startMs
    private var durationMs = 0L
    private var distanceM = 0.0
    private var last: Point? = null
    private var maxObd: Double? = null
    private var maxGps: Double? = null

    fun onSample(tMs: Long) {
        val step = tMs - (lastMs ?: tMs)
        if (step > TRIP_GAP_MS) last = null else if (step > 0) durationMs += step
        lastMs = maxOf(tMs, lastMs ?: tMs)
    }

    fun onFix(tMs: Long, lat: Double, lon: Double, accM: Double, speedMps: Double?) {
        onSample(tMs)
        if (accM > MAX_ACC_M || (lat in -1e-6..1e-6 && lon in -1e-6..1e-6)) return
        val point = Point(tMs, lat, lon)
        last?.let { prev ->
            val hop = haversineM(prev, point)
            val dt = (tMs - prev.tMs) / 1000.0
            if (if (dt <= 0) hop >= 1.0 else hop / dt > MAX_SPEED_MPS) return
            val moving = speedMps != null && speedMps * 3.6 >= MOVING_MIN_KMH
            if (moving || hop >= MIN_HOP_M) distanceM += hop
        }
        last = point
        speedMps?.let { maxGps = maxOf(maxGps ?: 0.0, it * 3.6) }
    }

    fun onObdSpeed(tMs: Long, kmh: Double?) {
        onSample(tMs)
        kmh?.let { maxObd = maxOf(maxObd ?: 0.0, it) }
    }

    fun figures() = TripFigures(distanceM, durationMs, maxObd ?: maxGps)

    private fun haversineM(a: Point, b: Point): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lon - a.lon)
        val h = sin((p2 - p1) / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * 6_371_000.0 * asin(sqrt(h))
    }

    private companion object {
        const val TRIP_GAP_MS = 120_000L
        const val MIN_HOP_M = 20.0
        const val MAX_ACC_M = 50.0
        const val MAX_SPEED_MPS = 70.0
        const val MOVING_MIN_KMH = 5.0
    }
}
