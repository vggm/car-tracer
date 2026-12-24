package dev.lnk.cartrace.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelLinksTest {
    private val panel = "http://example.test:8090/"

    @Test fun sameOriginRootIsInternal() = assertTrue(PanelLinks.isInternal("http://example.test:8090/", panel))
    @Test fun sameOriginWithPathAndHashIsInternal() =
        assertTrue(PanelLinks.isInternal("http://example.test:8090/index.html#/trayectos/12?x=1", panel))
    @Test fun hostComparisonIsCaseInsensitive() =
        assertTrue(PanelLinks.isInternal("http://EXAMPLE.test:8090/a", panel))
    @Test fun differentPortIsExternal() = assertFalse(PanelLinks.isInternal("http://example.test:8091/", panel))
    @Test fun differentSchemeIsExternal() = assertFalse(PanelLinks.isInternal("https://example.test:8090/", panel))
    @Test fun differentHostIsExternal() = assertFalse(PanelLinks.isInternal("http://other.test:8090/", panel))
    @Test fun mailtoIsExternal() = assertFalse(PanelLinks.isInternal("mailto:a@b.c", panel))
    @Test fun geoIsExternal() = assertFalse(PanelLinks.isInternal("geo:40.4,-3.7?q=40.4,-3.7", panel))
    @Test fun googleMapsIsExternal() =
        assertFalse(PanelLinks.isInternal("https://www.google.com/maps/search/?api=1&query=1,2", panel))
    @Test fun malformedUrlIsExternal() = assertFalse(PanelLinks.isInternal("http://exa mple:80 /%%", panel))
    @Test fun malformedPanelUrlIsExternal() = assertFalse(PanelLinks.isInternal("http://example.test:8090/", "not a url"))
    @Test fun defaultPortsAreNormalized() {
        assertTrue(PanelLinks.isInternal("http://example.test/x", "http://example.test:80/"))
        assertFalse(PanelLinks.isInternal("http://example.test:8090/x", "http://example.test/"))
    }
    @Test fun retryUrlDetected() = assertTrue(PanelLinks.isRetry("cartrace://retry"))
    @Test fun otherUrlIsNotRetry() {
        assertFalse(PanelLinks.isRetry("http://example.test:8090/"))
        assertFalse(PanelLinks.isRetry("cartrace://other"))
    }
    @Test fun originDropsPathAndKeepsPort() =
        assertEquals("http://example.test:8090", PanelLinks.originOf("http://EXAMPLE.test:8090/a?b=1#/c"))
    @Test fun originOfMalformedUrlIsNull() = assertNull(PanelLinks.originOf("not a url"))

    // As the page builds it: "cartrace://share?text=" + encodeURIComponent(text).
    private val shared =
        "El coche está aparcado aquí: https://www.google.com/maps/search/?api=1&query=10.000000,20.000000"
    private val encoded = "El%20coche%20est%C3%A1%20aparcado%20aqu%C3%AD%3A%20https%3A%2F%2Fwww.google.com" +
        "%2Fmaps%2Fsearch%2F%3Fapi%3D1%26query%3D10.000000%2C20.000000"

    @Test fun shareUrlYieldsDecodedText() =
        assertEquals(shared, PanelLinks.shareText("cartrace://share?text=$encoded"))
    @Test fun encodedPlusAndPercentAreKept() =
        assertEquals("a+b 100%", PanelLinks.shareText("cartrace://share?text=a%2Bb%20100%25"))
    @Test fun shareWithoutTextIsNull() {
        assertNull(PanelLinks.shareText("cartrace://share"))
        assertNull(PanelLinks.shareText("cartrace://share?text="))
        assertNull(PanelLinks.shareText("cartrace://share?text"))
        assertNull(PanelLinks.shareText("cartrace://share?other=a"))
    }
    @Test fun otherUrlsAreNotShare() {
        assertNull(PanelLinks.shareText("cartrace://retry"))
        assertNull(PanelLinks.shareText("cartrace://other?text=a"))
        assertNull(PanelLinks.shareText("cartrace://share/x?text=a"))
        assertNull(PanelLinks.shareText("http://share?text=a"))
        assertNull(PanelLinks.shareText("http://example.test:8090/?text=a"))
    }
    @Test fun malformedShareUrlIsNull() {
        assertNull(PanelLinks.shareText("cartrace://share?text=a b"))
        assertNull(PanelLinks.shareText("cartrace://share?text=%zz"))
        assertNull(PanelLinks.shareText("cartrace://share?text=%"))
        assertNull(PanelLinks.shareText("not a url"))
    }
}
