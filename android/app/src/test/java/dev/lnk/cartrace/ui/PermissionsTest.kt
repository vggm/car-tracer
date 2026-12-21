package dev.lnk.cartrace.ui

import dev.lnk.cartrace.upload.UploadOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionsTest {
    private val all = setOf(
        Permissions.FINE_LOCATION, Permissions.BACKGROUND_LOCATION,
        Permissions.BLUETOOTH_CONNECT, Permissions.POST_NOTIFICATIONS,
    )

    @Test fun sessionOriginDistinguishesARealStartFromOpeningTheApp() {
        assertEquals("Automático por Bluetooth", Formatters.sessionOrigin("listener.bt_on"))
        assertEquals("Automático tras la espera", Formatters.sessionOrigin("listener.timeout"))
        assertEquals("Tras la suspensión", Formatters.sessionOrigin("resume"))
        assertEquals("Pantalla principal", Formatters.sessionOrigin("activity"))
    }

    @Test fun orderIsFineThenBackground() {
        assertEquals(OnboardingStep.FINE_LOCATION, Permissions.nextStep(emptySet(), false, false, true))
        assertEquals(
            OnboardingStep.BACKGROUND_LOCATION,
            Permissions.nextStep(setOf(Permissions.FINE_LOCATION), false, false, true),
        )
        assertEquals(
            OnboardingStep.BLUETOOTH_CONNECT,
            Permissions.nextStep(setOf(Permissions.FINE_LOCATION, Permissions.BACKGROUND_LOCATION), false, false, true),
        )
    }

    @Test fun skipsGranted() {
        assertEquals(OnboardingStep.BATTERY, Permissions.nextStep(all, false, true, true))
        assertEquals(OnboardingStep.OVERLAY, Permissions.nextStep(all, true, false, true))
        assertEquals(
            OnboardingStep.POST_NOTIFICATIONS,
            Permissions.nextStep(all - Permissions.POST_NOTIFICATIONS, true, true, true),
        )
    }

    @Test fun doneWhenAllGranted() {
        assertNull(Permissions.nextStep(all, true, true, true))
    }

    @Test fun outcomeTexts() {
        assertEquals("Enviado · 1/0/0", Formatters.outcome(UploadOutcome.Sent(1, 0, 0)))
        assertEquals("Enviado · 2/1/3", Formatters.outcome(UploadOutcome.Sent(2, 1, 3, "bad ts")))
        assertEquals("Descartado", Formatters.outcome(UploadOutcome.Discarded(400)))
        assertEquals("Token incorrecto", Formatters.outcome(UploadOutcome.Unauthorized))
        assertEquals("Reintentando: timeout", Formatters.outcome(UploadOutcome.Retry("timeout")))
        assertEquals("Sin datos", Formatters.outcome(UploadOutcome.Idle))
    }

    @Test fun uploadErrorTexts() {
        assertEquals(null, Formatters.uploadError(UploadOutcome.Sent(1, 0, 0)))
        assertEquals(null, Formatters.uploadError(UploadOutcome.Idle))
        assertEquals(
            "Servidor rechazó 3 registros: ts out of range",
            Formatters.uploadError(UploadOutcome.Sent(5, 0, 3, "ts out of range")),
        )
        assertEquals("Servidor rechazó 1 registros", Formatters.uploadError(UploadOutcome.Sent(5, 0, 1)))
        assertEquals("Lote descartado (HTTP 400): bad json", Formatters.uploadError(UploadOutcome.Discarded(400, "bad json")))
        assertEquals("Lote descartado (HTTP 413)", Formatters.uploadError(UploadOutcome.Discarded(413)))
    }

    @Test fun urlValidation() {
        assertTrue(Formatters.isValidUrl("https://a.b/ingest"))
        assertTrue(Formatters.isValidUrl(" http://10.0.0.1:8000 "))
        assertFalse(Formatters.isValidUrl("ftp://x"))
        assertFalse(Formatters.isValidUrl("https://"))
        assertFalse(Formatters.isValidUrl(""))
    }

    @Test fun skippedOptionalStepsAreSkipped() {
        val base = all - Permissions.POST_NOTIFICATIONS
        assertEquals(OnboardingStep.POST_NOTIFICATIONS, Permissions.nextStep(base, false, false, true))
        assertEquals(
            OnboardingStep.BATTERY,
            Permissions.nextStep(base, false, false, true, setOf(OnboardingStep.POST_NOTIFICATIONS)),
        )
        assertEquals(
            OnboardingStep.OVERLAY,
            Permissions.nextStep(base, false, false, true, setOf(OnboardingStep.POST_NOTIFICATIONS, OnboardingStep.BATTERY)),
        )
        assertNull(Permissions.nextStep(base, false, false, true, Permissions.SKIPPABLE))
    }

    @Test fun overlayStepComesLastAndIsSkippable() {
        assertEquals(OnboardingStep.OVERLAY, Permissions.nextStep(all, batteryExempt = true, overlayGranted = false, listenerGranted = true))
        assertNull(Permissions.nextStep(all, batteryExempt = true, overlayGranted = true, listenerGranted = true))
        assertNull(Permissions.nextStep(all, true, false, true, setOf(OnboardingStep.OVERLAY)))
        assertEquals(OnboardingStep.BATTERY, Permissions.nextStep(all, batteryExempt = false, overlayGranted = false, listenerGranted = true))
    }

    @Test fun autostartStatusTexts() {
        assertEquals("Permisos concedidos", Formatters.autostart(true, true))
        assertEquals("Falta permiso «Mostrar sobre otras apps»", Formatters.autostart(false, true))
        assertEquals("Falta «Acceso a notificaciones»", Formatters.autostart(true, false))
        assertEquals(
            "Faltan «Mostrar sobre otras apps» y «Acceso a notificaciones»",
            Formatters.autostart(false, false),
        )
    }

    @Test fun listenerStepComesAfterOverlayAndIsSkippable() {
        assertEquals(OnboardingStep.LISTENER, Permissions.nextStep(all, true, true, false))
        assertEquals(OnboardingStep.OVERLAY, Permissions.nextStep(all, true, false, false))
        assertNull(Permissions.nextStep(all, true, true, false, setOf(OnboardingStep.LISTENER)))
        assertNull(Permissions.nextStep(all, true, true, true))
        assertTrue(OnboardingStep.LISTENER in Permissions.SKIPPABLE)
    }

    @Test fun requiredStepsCannotBeSkipped() {
        assertEquals(OnboardingStep.FINE_LOCATION, Permissions.nextStep(emptySet(), false, false, true, OnboardingStep.entries.toSet()))
    }

    @Test fun serviceStartRequirements() {
        val loc = setOf(Permissions.FINE_LOCATION, Permissions.BACKGROUND_LOCATION)
        assertFalse(Permissions.canStartService(loc, false))
        assertTrue(Permissions.canStartService(loc, true))
        assertTrue(Permissions.canStartService(loc + Permissions.BLUETOOTH_CONNECT, false))
        assertFalse(Permissions.canStartService(setOf(Permissions.FINE_LOCATION), true))
    }

    @Test fun urlRejectsWhitespaceAndMissingHost() {
        assertFalse(Formatters.isValidUrl("https://a b/x"))
        assertFalse(Formatters.isValidUrl("http:///path"))
        assertFalse(Formatters.isValidUrl("https://:8000/x"))
        assertFalse(Formatters.isValidUrl("https:/host"))
        assertFalse(Formatters.isValidUrl("https://host\n/x"))
        assertTrue(Formatters.isValidUrl("https://example.com:8443/ingest?x=1"))
    }

    @Test fun bootCountFormatting() {
        assertEquals("42", Formatters.bootCount(42))
        assertEquals("1", Formatters.bootCount(1))
        assertEquals("desconocido (0)", Formatters.bootCount(0))
        assertEquals("desconocido (0)", Formatters.bootCount(-1))
        assertEquals("—", Formatters.bootCount(null))
        assertFalse(Formatters.isBootCountSuspicious(42))
        assertTrue(Formatters.isBootCountSuspicious(0))
        assertTrue(Formatters.isBootCountSuspicious(-3))
        assertFalse(Formatters.isBootCountSuspicious(null))
    }

    @Test fun stepLabelCountsFromOne() {
        assertEquals("Paso 1 de 7", stepLabel(OnboardingStep.FINE_LOCATION))
        assertEquals("Paso 7 de 7", stepLabel(OnboardingStep.LISTENER))
    }
}
