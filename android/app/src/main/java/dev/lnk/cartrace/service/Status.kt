package dev.lnk.cartrace.service

import dev.lnk.cartrace.dtc.DtcState
import dev.lnk.cartrace.gps.GpsFix
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.ui.Formatters
import dev.lnk.cartrace.upload.UploadOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Latest OBD value per key and the [elapsedMs] (elapsed-realtime clock) of the last reading. */
data class LiveObd(val values: Map<String, Double>, val elapsedMs: Long)

/** Process-wide observable state, written by the service and read by the UI. */
object Status {
    private const val MAX_ERRORS = 20

    private val _sessionStart = MutableStateFlow<Pair<String, Long>?>(null)
    val sessionStart = _sessionStart.asStateFlow()
    fun setSessionStart(trigger: String, at: Long) { _sessionStart.value = trigger to at }

    private val _serviceRunning = MutableStateFlow(false)
    private val _obd = MutableStateFlow<ObdState>(ObdState.Connecting)
    private val _lastFix = MutableStateFlow<GpsFix?>(null)
    private val _lastFixElapsedMs = MutableStateFlow<Long?>(null)
    private val _queueSize = MutableStateFlow(0)
    private val _lastUpload = MutableStateFlow<Pair<Long, UploadOutcome>?>(null)
    private val _dropped = MutableStateFlow(0)
    private val _bootCount = MutableStateFlow<Int?>(null)
    private val _errors = MutableStateFlow<List<String>>(emptyList())
    private val _nextUploadAtMs = MutableStateFlow<Long?>(null)
    private val _obdLog = MutableStateFlow<List<String>>(emptyList())
    private val _liveObd = MutableStateFlow<LiveObd?>(null)

    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()
    val obd: StateFlow<ObdState> = _obd.asStateFlow()
    val lastFix: StateFlow<GpsFix?> = _lastFix.asStateFlow()
    val lastFixElapsedMs: StateFlow<Long?> = _lastFixElapsedMs.asStateFlow()
    val queueSize: StateFlow<Int> = _queueSize.asStateFlow()
    val lastUpload: StateFlow<Pair<Long, UploadOutcome>?> = _lastUpload.asStateFlow()
    val dropped: StateFlow<Int> = _dropped.asStateFlow()
    val bootCount: StateFlow<Int?> = _bootCount.asStateFlow()
    val errors: StateFlow<List<String>> = _errors.asStateFlow()
    /** Wall-clock ms when the failed upload is retried; null when not waiting on a failure. */
    val nextUploadAtMs: StateFlow<Long?> = _nextUploadAtMs.asStateFlow()
    /** Raw ELM327 conversation, oldest first. */
    val obdLog: StateFlow<List<String>> = _obdLog.asStateFlow()

    val liveObd: StateFlow<LiveObd?> = _liveObd.asStateFlow()

    private val _dtc = MutableStateFlow(DtcState())
    val dtc: StateFlow<DtcState> = _dtc.asStateFlow()
    fun updateDtc(change: (DtcState) -> DtcState) { _dtc.update(change) }

    fun setServiceRunning(v: Boolean) { _serviceRunning.value = v }
    fun setObd(v: ObdState) { _obd.value = v }
    fun setLastFix(v: GpsFix, elapsedMs: Long) {
        _lastFixElapsedMs.value = elapsedMs
        _lastFix.value = v
    }
    fun setQueueSize(v: Int) { _queueSize.value = v }
    fun setLastUpload(atMs: Long, outcome: UploadOutcome) { _lastUpload.value = atMs to outcome }
    /** Stores the latest upload outcome and notes data loss (discarded batch, rejected records) in the errors. */
    fun recordUpload(atMs: Long, outcome: UploadOutcome) {
        setLastUpload(atMs, outcome)
        Formatters.uploadError(outcome)?.let { addError(it) }
    }

    fun setBootCount(v: Int) { _bootCount.value = v }
    fun setDropped(v: Int) { _dropped.value = v }
    fun setNextUploadAt(v: Long?) { _nextUploadAtMs.value = v }
    fun setObdLog(lines: List<String>) { _obdLog.value = lines }
    fun mergeLiveObd(values: Map<String, Double>, elapsedMs: Long) {
        _liveObd.update { LiveObd((it?.values ?: emptyMap()) + values, elapsedMs) }
    }

    fun addError(message: String, atMs: Long = System.currentTimeMillis()) {
        val stamped = "${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(atMs))} · $message"
        _errors.update { (it + stamped).takeLast(MAX_ERRORS) }
    }

    fun reset() {
        _sessionStart.value = null
        _serviceRunning.value = false
        _obd.value = ObdState.Connecting
        _lastFix.value = null
        _lastFixElapsedMs.value = null
        _queueSize.value = 0
        _lastUpload.value = null
        _dropped.value = 0
        _bootCount.value = null
        _errors.value = emptyList()
        _nextUploadAtMs.value = null
        _obdLog.value = emptyList()
        _liveObd.value = null
        _dtc.value = DtcState()
    }
}
