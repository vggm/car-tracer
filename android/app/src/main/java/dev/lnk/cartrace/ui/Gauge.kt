package dev.lnk.cartrace.ui

import kotlin.math.roundToLong

/** Geometry and figures of the dials. Angles in degrees, clockwise from 3 o'clock. */
object Gauge {
    const val START = 135f
    const val SWEEP = 270f

    fun sweep(value: Float, max: Float): Float = SWEEP * (value / max).coerceIn(0f, 1f)

    fun angle(value: Float, max: Float): Float = START + sweep(value, max)

    fun roundToTen(v: Double): Double = (v / 10).roundToLong() * 10.0

    /** Boost over atmospheric pressure, from the intake manifold pressure. */
    fun turboBar(intakeKpa: Double?): Double? = intakeKpa?.let { maxOf(0.0, (it - 100) / 100) }
}
