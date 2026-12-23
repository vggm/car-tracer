package dev.lnk.cartrace.panel

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneMessagesTest {
    // Invented coordinates.
    @Test fun positionWithHeading() = assertEquals(
        """{"lat":10.5,"lon":-20.25,"acc_m":8.0,"heading":90.0}""",
        PhoneMessages.position(10.5, -20.25, 8.0, 90.0),
    )

    @Test fun positionWithoutCompass() = assertEquals(
        """{"lat":10.5,"lon":-20.25,"acc_m":8.0,"heading":null}""",
        PhoneMessages.position(10.5, -20.25, 8.0, null),
    )

    @Test fun headingIsCorrectedToTrueNorthWithin0And360() {
        assertEquals(92.0, PhoneMessages.heading(Math.PI.toFloat() / 2, 2f), 0.001)
        assertEquals(269.0, PhoneMessages.heading(-Math.PI.toFloat() / 2, -1f), 0.001)
        assertEquals(1.0, PhoneMessages.heading(-Math.PI.toFloat() / 180, 2f), 0.001)
    }

    @Test fun permissionStates() {
        assertEquals("""{"perm":"granted"}""", PhoneMessages.permission(true, false, true))
        assertEquals("""{"perm":"off"}""", PhoneMessages.permission(true, false, false))
        assertEquals("""{"perm":"prompt"}""", PhoneMessages.permission(false, false, true))
        assertEquals("""{"perm":"denied"}""", PhoneMessages.permission(false, true, true))
    }
}
