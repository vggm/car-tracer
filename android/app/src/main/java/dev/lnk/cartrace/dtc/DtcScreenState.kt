package dev.lnk.cartrace.dtc

import dev.lnk.cartrace.service.LiveObd
import dev.lnk.cartrace.ui.StatusText
import dev.lnk.cartrace.ui.theme.Tone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DtcScreenState(
    val chip: String,
    val tone: Tone,
    val readAt: String?,
    val groups: List<DtcGroup>,
    val count: Int,
    val canClear: Boolean,
    val showClearHint: Boolean,
    val busy: Boolean,
    val progress: String?,
    val outcome: DtcOutcome?,
)

fun dtcScreenState(
    state: DtcState,
    catalog: DtcCatalog,
    connected: Boolean,
    live: LiveObd?,
    nowElapsedMs: Long,
): DtcScreenState {
    val reading = state.reading
    val groups = reading?.let { catalog.group(it.active, it.pending) }.orEmpty()
    val count = groups.sumOf { it.codes.size }
    val busy = state.busy(nowElapsedMs)
    val engineOff = StatusText.obdValue(live, connected, nowElapsedMs, "rpm") == 0.0
    return DtcScreenState(
        chip = when {
            reading == null -> "Todavía no se han leído"
            count == 0 -> "Sin averías"
            else -> "${plural(count, "código", "códigos")} en ${plural(groups.size, "grupo", "grupos")}"
        },
        tone = when {
            reading == null -> Tone.IDLE
            count == 0 -> Tone.OK
            else -> Tone.WARN
        },
        readAt = reading?.let { "Leídas a las " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it.atMs)) },
        groups = groups,
        count = count,
        canClear = count > 0 && engineOff && !busy,
        showClearHint = count > 0 && !engineOff,
        busy = busy,
        progress = if (!busy) null else if (state.request?.clear == true) "Borrando…" else "Leyendo…",
        outcome = state.result(nowElapsedMs),
    )
}
