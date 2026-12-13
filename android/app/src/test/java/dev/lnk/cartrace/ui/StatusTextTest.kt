package dev.lnk.cartrace.ui

import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.upload.UploadOutcome
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTextTest {
    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    private val at = 1_700_000_000_000L
    private val t = hm(at)

    private fun err(raw: String, text: String, hint: String? = null) {
        val d = StatusText.obdError(raw)
        assertEquals(text, d.text)
        assertEquals(hint, d.hint)
        assertEquals(raw, d.detail)
        assertTrue(d.warning)
    }

    @Test fun obdAdapterNotConfigured() {
        val d = StatusText.obdError("Adapter not configured")
        assertEquals("Falta elegir el adaptador OBD en Ajustes", d.text)
        assertNull(d.hint); assertNull(d.detail); assertTrue(d.warning)
    }
    @Test fun obdBluetoothDisabled() = err("bluetooth disabled", "El Bluetooth está apagado")
    @Test fun obdBluetoothPermission() = err("Bluetooth permission denied", "Falta el permiso de Bluetooth")
    @Test fun obdTimeout() = err("timeout after 5000ms waiting for 0100", "El adaptador no contesta")
    @Test fun obdReadFailed() = err(
        "read failed, socket might closed or timeout, read ret: -1",
        "No responde el adaptador OBD", "¿Está enchufado y con el contacto puesto?",
    )
    @Test fun obdSocket() = err("socket closed", "No responde el adaptador OBD", "¿Está enchufado y con el contacto puesto?")
    @Test fun obdNotOpen() = err("port not open", "No responde el adaptador OBD", "¿Está enchufado y con el contacto puesto?")
    @Test fun obdStreamClosed() = err("stream closed", "Se perdió la conexión con el adaptador")
    @Test fun obdPollEnded() = err("poll ended", "Se perdió la conexión con el adaptador")
    @Test fun obdUnableToConnect() = err("UNABLE TO CONNECT", "El adaptador no consigue hablar con el coche", "¿Está el contacto puesto?")
    @Test fun obdBusInit() = err("BUS INIT ERROR", "Falló el arranque de la comunicación con el coche")
    @Test fun obdNoPids() = err("no supported pids", "El coche no devuelve datos")
    @Test fun obdOther() = err("boom", "Error de conexión con el adaptador")

    @Test fun obdStates() {
        assertEquals(Described("Conectando con el adaptador…"), StatusText.obd(ObdState.Connecting))
        assertEquals(
            Described("Conectado · leyendo datos del coche", detail = "protocolo ISO 15765"),
            StatusText.obd(ObdState.Connected("ISO 15765")),
        )
        assertEquals(StatusText.obdError("stream closed"), StatusText.obd(ObdState.Retrying("stream closed", 1000)))
    }

    @Test fun retryIn() {
        assertEquals("Nuevo intento en 1 s", StatusText.retryIn(1))
        assertEquals("Nuevo intento en 15 s", StatusText.retryIn(14_200))
        assertEquals("Nuevo intento en 0 s", StatusText.retryIn(-5))
    }

    @Test fun retryAt() = assertEquals("Nuevo intento a las $t", StatusText.retryAt(at))

    @Test fun uploadSent() {
        assertEquals(Described("Enviados 12 registros · $t"), StatusText.upload(UploadOutcome.Sent(12, 0, 0), at))
    }
    @Test fun uploadSentSingular() {
        assertEquals(
            Described("Enviado 1 registro · $t · 1 repetido · 1 rechazado", detail = "bad", warning = true),
            StatusText.upload(UploadOutcome.Sent(1, 1, 1, "bad"), at),
        )
    }
    @Test fun uploadSentPlural() {
        assertEquals(
            "Enviados 5 registros · $t · 2 repetidos · 3 rechazados",
            StatusText.upload(UploadOutcome.Sent(5, 2, 3, "x"), at).text,
        )
    }
    @Test fun uploadSentNoRejectedNoDetail() {
        val d = StatusText.upload(UploadOutcome.Sent(2, 1, 0, "ignored"), at)
        assertNull(d.detail); assertFalse(d.warning)
    }
    @Test fun uploadIdle() = assertEquals(Described("Nada pendiente · $t"), StatusText.upload(UploadOutcome.Idle, at))

    private fun retry(reason: String, text: String) {
        assertEquals(Described(text, detail = reason, warning = true), StatusText.upload(UploadOutcome.Retry(reason), at))
    }
    @Test fun retryUnknownHost() = retry("io: UnknownHostException: x", "Sin conexión a internet")
    @Test fun retryTimeout() = retry("io: SocketTimeoutException", "El servidor no responde")
    @Test fun retryIo() = retry("io: ConnectException", "No se puede conectar con el servidor")
    @Test fun retry503() = retry("http 503", "El servidor tiene un problema (error 503)")
    @Test fun retryHttpOther() = retry("http 302", "Respuesta inesperada del servidor")
    @Test fun retryUnexpected() = retry("unexpected response", "Respuesta inesperada del servidor")
    @Test fun retryNotConfigured() = retry("not configured", "Falta configurar el servidor en Ajustes")
    @Test fun retryInvalidUrl() = retry("invalid server url", "La dirección del servidor no es válida")
    @Test fun retryInvalidToken() = retry("invalid token", "Token incorrecto: revísalo en Ajustes")
    @Test fun retryOther() = retry("???", "No se puede conectar con el servidor")

    @Test fun uploadUnauthorized() = assertEquals(
        Described("Token incorrecto: revísalo en Ajustes", detail = "http 401", warning = true),
        StatusText.upload(UploadOutcome.Unauthorized, at),
    )
    @Test fun uploadTooLarge() = assertEquals(
        Described("Lote demasiado grande", detail = "http 413", warning = true),
        StatusText.upload(UploadOutcome.TooLarge, at),
    )
    @Test fun uploadDiscarded() {
        assertEquals(
            Described("El servidor descartó un lote", detail = "HTTP 400: bad", warning = true),
            StatusText.upload(UploadOutcome.Discarded(400, "bad"), at),
        )
        assertEquals("HTTP 422", StatusText.upload(UploadOutcome.Discarded(422), at).detail)
    }

    @Test fun gpsSearching() = assertEquals(Described("Buscando señal GPS…"), StatusText.gps(null, null, null))
    @Test fun gpsLost() = assertEquals(
        Described("Sin señal desde las ${hm(at)}", warning = true),
        StatusText.gps(at, 5f, 120_001),
    )
    @Test fun gpsOk() = assertEquals(
        Described("Con señal · hace 7 s · precisión 4 m"),
        StatusText.gps(at, 3.6f, 7_500),
    )
    @Test fun gpsNoAccuracy() = assertEquals(
        Described("Con señal · hace 0 s"),
        StatusText.gps(at, null, null),
    )

    @Test fun gpsAtThresholdIsStillOk() = assertEquals(
        Described("Con señal · hace 120 s"),
        StatusText.gps(at, null, 120_000),
    )

    @Test fun records() {
        assertEquals("1 registro", StatusText.records(1))
        assertEquals("0 registros", StatusText.records(0))
        assertEquals("12 registros", StatusText.records(12))
    }
}
