package dev.lnk.cartrace.dtc

import dev.lnk.cartrace.contract.DtcRecord
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.Events
import dev.lnk.cartrace.contract.Record

/** The codes of the last read and the wall-clock time it was taken. */
data class DtcReading(val active: List<String>, val pending: List<String>, val atMs: Long)

/** A read or clear started on the tablet. [startedMs] is on the elapsed-realtime clock. */
data class DtcRequest(val id: String, val clear: Boolean, val startedMs: Long, val reread: Boolean = false)

enum class DtcOutcome(val text: String) {
    CLEARED("Averías borradas"),
    STILL_PRESENT("Borradas, pero siguen apareciendo"),
    UNVERIFIED("Averías borradas. Pulsa «Leer ahora» para comprobarlo."),
    ENGINE_RUNNING("No se han borrado: el motor está en marcha. Apágalo y deja el contacto puesto."),
    NOT_CONNECTED("Sin conexión con el adaptador OBD."),
    REJECTED("La centralita no ha aceptado el borrado. Prueba con el motor apagado."),
    CLEAR_ERROR("Se perdió la conexión durante el borrado. Pulsa «Leer ahora» para comprobar si se borraron."),
    READ_FAILED("No se han podido leer las averías."),
    CLEAR_NO_ANSWER("No ha habido respuesta. Pulsa «Leer ahora» para comprobar si se borraron."),
    READ_NO_ANSWER("No ha habido respuesta. Prueba otra vez."),
}

/** What the "Averías" screen knows, fed with every record the app emits. */
data class DtcState(
    val reading: DtcReading? = null,
    val request: DtcRequest? = null,
    val outcome: DtcOutcome? = null,
) {
    fun requested(id: String, clear: Boolean, nowMs: Long) =
        copy(request = DtcRequest(id, clear, nowMs), outcome = null)

    /** [atMs] is the wall-clock time of the record. */
    fun onRecord(record: Record, atMs: Long): DtcState = when (record) {
        is DtcRecord -> copy(
            reading = DtcReading(record.active, record.pending, atMs),
            request = request?.copy(reread = true),
            outcome = null,
        )
        is EventRecord -> onResult(record)
        else -> this
    }

    private fun onResult(e: EventRecord): DtcState {
        val req = request ?: return this
        val detail = e.detail?.split(" ", limit = 2) ?: return this
        if (detail[0] != req.id) return this
        val notConnected = detail.getOrNull(1) == "obd_not_connected"
        val result = when (e.event) {
            Events.DTC_SCAN -> null
            Events.DTC_SCAN_FAILED -> if (notConnected) DtcOutcome.NOT_CONNECTED else DtcOutcome.READ_FAILED
            Events.DTC_CLEAR -> when {
                !req.reread -> DtcOutcome.UNVERIFIED
                reading?.let { it.active.isEmpty() && it.pending.isEmpty() } == true -> DtcOutcome.CLEARED
                else -> DtcOutcome.STILL_PRESENT
            }
            Events.DTC_CLEAR_FAILED -> when (detail.getOrNull(1)) {
                "engine_running" -> DtcOutcome.ENGINE_RUNNING
                "obd_not_connected" -> DtcOutcome.NOT_CONNECTED
                "rejected" -> DtcOutcome.REJECTED
                else -> DtcOutcome.CLEAR_ERROR
            }
            else -> return this
        }
        return copy(request = null, outcome = result)
    }

    /** False after [NO_ANSWER_MS] so a lost request (service restart, dead link) never leaves the screen stuck. */
    fun busy(nowMs: Long): Boolean = request != null && nowMs - request.startedMs < NO_ANSWER_MS

    fun result(nowMs: Long): DtcOutcome? = outcome ?: request?.takeUnless { busy(nowMs) }?.let {
        if (it.clear) DtcOutcome.CLEAR_NO_ANSWER else DtcOutcome.READ_NO_ANSWER
    }

    companion object {
        /** Far longer than a clear and its re-read take (rpm, 04 and 03/07 timeouts add up to under 20 s). */
        const val NO_ANSWER_MS = 60_000L
    }
}
