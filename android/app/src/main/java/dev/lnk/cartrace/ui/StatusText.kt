package dev.lnk.cartrace.ui

import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.service.LiveObd
import dev.lnk.cartrace.ui.theme.Tone
import dev.lnk.cartrace.upload.UploadOutcome
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One status line: main [text], optional second line [hint], optional grey technical [detail]. */
data class Described(
    val text: String,
    val hint: String? = null,
    val detail: String? = null,
    val warning: Boolean = false,
)

data class Health(val gps: Tone, val obd: Tone, val upload: Tone, val overall: Tone)

object StatusText {
    private const val PLUGGED_HINT = "¿Está enchufado y con el contacto puesto?"
    private val HTTP_5XX = Regex("^http (5\\d\\d)$")

    private fun hm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    fun obd(state: ObdState): Described = when (state) {
        ObdState.Connecting -> Described("Conectando con el adaptador…")
        is ObdState.Connected -> Described("Conectado · leyendo datos del coche", detail = "protocolo ${state.protocol}")
        is ObdState.Retrying -> obdError(state.error)
    }

    fun obdError(raw: String): Described {
        val r = raw.lowercase()
        fun has(vararg k: String) = k.any { r.contains(it) }
        fun d(text: String, hint: String? = null) = Described(text, hint, raw, warning = true)
        return when {
            has("adapter not configured") ->
                Described("Falta elegir el adaptador OBD en Ajustes", warning = true)
            has("bluetooth disabled") -> d("El Bluetooth está apagado")
            has("bluetooth permission denied") -> d("Falta el permiso de Bluetooth")
            has("timeout after") -> d("El adaptador no contesta")
            has("read failed", "socket", "not open") -> d("No responde el adaptador OBD", PLUGGED_HINT)
            has("stream closed", "poll ended") -> d("Se perdió la conexión con el adaptador")
            has("unable to connect") -> d("El adaptador no consigue hablar con el coche", "¿Está el contacto puesto?")
            has("bus init error") -> d("Falló el arranque de la comunicación con el coche")
            has("no supported pids") -> d("El coche no devuelve datos")
            else -> d("Error de conexión con el adaptador")
        }
    }

    fun retryIn(remainingMs: Long): String {
        val s = maxOf(0L, (remainingMs + 999) / 1000)
        return "Nuevo intento en $s s"
    }

    fun retryAt(atWallMs: Long): String = "Nuevo intento a las ${hm(atWallMs)}"

    /** [queue]: records still on the tablet. Nothing sent with a queue means their time is not known yet. */
    fun upload(outcome: UploadOutcome, atWallMs: Long, queue: Int = 0): Described = when (outcome) {
        is UploadOutcome.Sent -> {
            val n = outcome.accepted
            val sb = StringBuilder(if (n == 1) "Enviado 1 registro" else "Enviados $n registros")
            sb.append(" · ").append(hm(atWallMs))
            if (outcome.duplicates > 0) {
                sb.append(" · ").append(if (outcome.duplicates == 1) "1 repetido" else "${outcome.duplicates} repetidos")
            }
            if (outcome.rejected > 0) {
                sb.append(" · ").append(if (outcome.rejected == 1) "1 rechazado" else "${outcome.rejected} rechazados")
            }
            Described(sb.toString(), detail = if (outcome.rejected > 0) outcome.firstError else null, warning = outcome.rejected > 0)
        }
        UploadOutcome.Idle ->
            Described(if (queue > 0) "Esperando la hora del GPS" else "Nada pendiente · ${hm(atWallMs)}")
        is UploadOutcome.Retry -> {
            val r = outcome.reason
            val text = when {
                r.startsWith("io: UnknownHostException") -> "Sin conexión a internet"
                r.startsWith("io: SocketTimeoutException") -> "El servidor no responde"
                r.startsWith("io:") -> "No se puede conectar con el servidor"
                HTTP_5XX.matches(r) -> "El servidor tiene un problema (error ${HTTP_5XX.find(r)!!.groupValues[1]})"
                r.startsWith("http ") || r == "unexpected response" -> "Respuesta inesperada del servidor"
                r == "not configured" -> "Falta configurar el servidor en Ajustes"
                r == "invalid server url" -> "La dirección del servidor no es válida"
                r == "invalid token" -> "Token incorrecto: revísalo en Ajustes"
                else -> "No se puede conectar con el servidor"
            }
            Described(text, detail = r, warning = true)
        }
        UploadOutcome.Unauthorized ->
            Described("Token incorrecto: revísalo en Ajustes", detail = "http 401", warning = true)
        UploadOutcome.TooLarge -> Described("Lote demasiado grande", detail = "http 413", warning = true)
        is UploadOutcome.Discarded -> Described(
            "El servidor descartó un lote",
            detail = "HTTP ${outcome.status}" + (outcome.reason?.let { ": $it" } ?: ""),
            warning = true,
        )
    }

    /** [ageMs] is measured on the elapsed-realtime clock, not against the GPS UTC time (the unit's wall clock can be wrong). */
    fun gps(fixUtcMs: Long?, accM: Float?, ageMs: Long?): Described {
        if (fixUtcMs == null) return Described("Buscando señal GPS…")
        val age = ageMs ?: 0L
        if (age > 120_000) return Described("Sin señal desde las ${hm(fixUtcMs)}", warning = true)
        val acc = accM?.let { " · precisión ${"%.0f".format(Locale.ROOT, it)} m" } ?: ""
        return Described("Con señal · hace ${maxOf(0L, age / 1000)} s$acc")
    }

    fun records(n: Int): String = if (n == 1) "1 registro" else "$n registros"

    /** Title = text before the first " · ", subtitle = the rest. */
    fun title(d: Described): String = d.text.substringBefore(" · ")
    fun subtitle(d: Described): String? = if (" · " in d.text) d.text.substringAfter(" · ") else null

    fun gpsTone(fixUtcMs: Long?, ageMs: Long?): Tone = when {
        fixUtcMs == null -> Tone.IDLE
        (ageMs ?: 0L) > 120_000 -> Tone.BAD
        else -> Tone.OK
    }

    fun obdTone(state: ObdState): Tone = when (state) {
        ObdState.Connecting -> Tone.IDLE
        is ObdState.Connected -> Tone.OK
        is ObdState.Retrying -> Tone.WARN
    }

    /** Idle is not OK: nothing was sent, so the server has not been reached. */
    fun uploadTone(outcome: UploadOutcome?): Tone = when (outcome) {
        null, UploadOutcome.Idle -> Tone.IDLE
        UploadOutcome.Unauthorized -> Tone.BAD
        else -> if (upload(outcome, 0).warning) Tone.WARN else Tone.OK
    }

    /** OK only when running and the three parts are fine; a part still connecting counts as a warning. */
    fun overall(running: Boolean, gps: Tone, obd: Tone, upload: Tone): Tone = when {
        !running -> Tone.BAD
        gps == Tone.OK && obd == Tone.OK && upload == Tone.OK -> Tone.OK
        else -> Tone.WARN
    }

    fun health(
        running: Boolean,
        fixUtcMs: Long?,
        fixAgeMs: Long?,
        obd: ObdState,
        upload: UploadOutcome?,
    ): Health {
        val g = gpsTone(fixUtcMs, fixAgeMs)
        val o = obdTone(obd)
        val u = uploadTone(upload)
        return Health(g, o, u, overall(running, g, o, u))
    }

    fun overallLabel(t: Tone): String = when (t) {
        Tone.OK -> "Registrando"
        Tone.WARN -> "Con avisos"
        else -> "Detenido"
    }

    fun uploadSubtitle(base: String?, queue: Int): String? {
        if (queue <= 0) return base
        val q = if (queue == 1) "1 pendiente" else "$queue pendientes"
        return if (base == null) q else "$base · $q"
    }

    fun lowerFirst(s: String): String = s.replaceFirstChar { it.lowercase() }

    // Live metrics
    private const val FRESH_MS = 15_000L
    private val es = Locale("es", "ES")

    /** OBD value only while connected and read less than 15 s ago. */
    fun obdValue(live: LiveObd?, connected: Boolean, nowElapsedMs: Long, key: String): Double? =
        if (connected && live != null && nowElapsedMs - live.elapsedMs < FRESH_MS) live.values[key] else null

    fun speedKmh(obdKmh: Double?, gpsMps: Double?): Double? = obdKmh ?: gpsMps?.times(3.6)

    fun integer(v: Double?): String = number(v, "#")
    fun grouped(v: Double?): String = number(v, "#,##0")
    fun decimal(v: Double?): String = number(v, "0.0")
    fun axis(v: Double): String = number(v, "#,##0.#")

    fun tripTime(ms: Long): String = "${ms / 3_600_000} h ${ms / 60_000 % 60} min"

    private fun number(v: Double?, pattern: String): String =
        if (v == null) "—" else DecimalFormat(pattern, DecimalFormatSymbols(es)).format(v)
}
