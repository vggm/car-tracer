package dev.lnk.cartrace.dtc

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Loads the real catalogue the build copies from server/app into the assets. */
@RunWith(RobolectricTestRunner::class)
class DtcCatalogTest {
    private val catalog = DtcCatalog.load(ApplicationProvider.getApplicationContext<Context>())
    private val mockup = listOf("P0401", "P0409", "P0490", "P1162", "P1351")

    @Test fun theMockupCodesMakeTwoGroupsWithItsWording() {
        val (egr, glow) = catalog.group(mockup, emptyList()).also { assertEquals(2, it.size) }
        assertEquals("Recirculación de gases (EGR)", egr.title)
        assertEquals("4 códigos que suelen tener la misma causa", egr.subtitle)
        assertEquals(
            listOf(
                "P0401" to "Pasa menos gas del esperado",
                "P0409" to "Circuito del sensor de la válvula",
                "P0490" to "Control de la válvula: señal alta",
                "P1162" to "Posición de la válvula (código de Peugeot)",
            ),
            egr.codes.map { it.code to it.text },
        )
        assertEquals(4, egr.steps.size)
        assertNull(egr.note)
        assertEquals("Calentadores", glow.title)
        assertEquals("1 código", glow.subtitle)
        assertEquals("Circuito de los calentadores (código de Peugeot)", glow.codes.single().text)
        assertEquals(3, glow.steps.size)
        assertEquals("Se nota sobre todo al arrancar en frío.", glow.note)
    }

    @Test fun groupsFollowTheCatalogueOrderNotTheReadOrder() {
        val titles = catalog.group(listOf("P0563", "P1351", "P0299", "P0401"), emptyList()).map { it.title }
        assertEquals(
            listOf("Recirculación de gases (EGR)", "Calentadores", "Turbo", "Eléctrico y centralita"),
            titles,
        )
    }

    @Test fun unknownCodesGoToOtherWithNoHints() {
        val g = catalog.group(listOf("P0999", "P1999"), emptyList()).single()
        assertEquals("Otros códigos", g.title)
        assertEquals("2 códigos", g.subtitle)
        assertTrue(g.steps.isEmpty())
        assertNull(g.note)
        assertEquals(
            listOf("Código sin descripción en el catálogo", "Código de Peugeot sin descripción en el catálogo"),
            g.codes.map { it.text },
        )
    }

    @Test fun aCodeOnlyPendingIsMarkedAndNoCodeIsListedTwice() {
        val lines = catalog.group(listOf("P0401", "P0401"), listOf("P0401", "P0409")).single().codes
        assertEquals(listOf("P0401" to false, "P0409" to true), lines.map { it.code to it.watching })
    }

    @Test fun codesWithoutShortWordingUseTheDescription() {
        assertEquals("Presión insuficiente del turbo", catalog.group(listOf("P0299"), emptyList()).single().codes.single().text)
    }
}
