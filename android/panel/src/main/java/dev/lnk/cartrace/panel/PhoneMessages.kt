package dev.lnk.cartrace.panel

/** What the phone tells the panel page, kept free of Android types so it is unit-testable. */
object PhoneMessages {
    /** Data of the message that carries the port; the page listens for it. */
    const val MARKER = "car-trace-phone"

    fun position(lat: Double, lon: Double, accM: Double, heading: Double?): String =
        """{"lat":$lat,"lon":$lon,"acc_m":$accM,"heading":$heading}"""

    /** [refused]: the user has already said no; [enabled]: the phone's location switch. */
    fun permission(granted: Boolean, refused: Boolean, enabled: Boolean): String {
        val state = when {
            !granted -> if (refused) "denied" else "prompt"
            !enabled -> "off"
            else -> "granted"
        }
        return """{"perm":"$state"}"""
    }

    /** Degrees from true north, from a compass azimuth in radians and the magnetic declination. */
    fun heading(azimuthRad: Float, declinationDeg: Float): Double =
        (Math.toDegrees(azimuthRad.toDouble()) + declinationDeg + 360.0) % 360.0
}
