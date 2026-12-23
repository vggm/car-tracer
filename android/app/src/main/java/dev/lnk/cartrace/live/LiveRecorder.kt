package dev.lnk.cartrace.live

import android.os.SystemClock
import dev.lnk.cartrace.gps.GpsFix
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.service.LiveObd
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.ui.Gauge
import dev.lnk.cartrace.ui.StatusText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

data class LiveState(val trip: TripFigures = TripFigures(), val samples: List<LiveSample> = emptyList())

/**
 * Keeps the current trip and the chart history for the life of the process, whatever screen is shown.
 * Not thread safe: [start] needs a single-threaded scope.
 */
class LiveRecorder {
    private var session: Long? = null
    private var meter = TripMeter()
    private val history = LiveHistory()
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    fun start(scope: CoroutineScope) {
        fun now() = SystemClock.elapsedRealtime()
        // Every reading checks the session first: it must not land in the previous trip.
        fun syncSession() = onSession(Status.sessionStart.value?.second, now())
        scope.launch { Status.sessionStart.collect { syncSession() } }
        scope.launch {
            Status.lastFix.filterNotNull().collect {
                syncSession()
                val connected = Status.obd.value is ObdState.Connected
                onFix(it, Status.liveObd.value, connected, Status.lastFixElapsedMs.value ?: now())
            }
        }
        scope.launch {
            Status.liveObd.filterNotNull().collect {
                syncSession()
                onObd(it)
            }
        }
    }

    /** A new session starts a new trip. */
    fun onSession(startedAt: Long?, tMs: Long) {
        if (startedAt == null || startedAt == session) return
        session = startedAt
        meter = TripMeter(tMs)
        publish()
    }

    fun onFix(fix: GpsFix, obd: LiveObd?, connected: Boolean, tMs: Long) {
        meter.onFix(tMs, fix.lat, fix.lon, fix.accM, fix.speedMps)
        // The charts follow the gauge: GPS speed only while the car gives none.
        if (fix.speedMps != null && StatusText.obdValue(obd, connected, tMs, "speed_kmh") == null) {
            history.add(tMs, fix.speedMps * 3.6, null, null)
        }
        publish()
    }

    fun onObd(live: LiveObd) {
        val speed = live.values["speed_kmh"]
        meter.onObdSpeed(live.elapsedMs, speed)
        history.add(live.elapsedMs, speed, live.values["rpm"], Gauge.turboBar(live.values["intake_kpa"]))
        publish()
    }

    private fun publish() {
        _state.value = LiveState(meter.figures(), history.samples())
    }

    companion object {
        val shared = LiveRecorder()
    }
}
