package dev.lnk.cartrace.obd

import dev.lnk.cartrace.contract.DtcRecord
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.Events
import dev.lnk.cartrace.contract.MAX_TRACE_DETAIL
import dev.lnk.cartrace.contract.ObdRecord
import dev.lnk.cartrace.contract.Record
import dev.lnk.cartrace.core.Clocks
import dev.lnk.cartrace.core.Session
import dev.lnk.cartrace.core.Stamp
import dev.lnk.cartrace.core.stamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import android.util.Log
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ConcurrentHashMap

sealed interface ObdState {
    data object Connecting : ObdState
    data class Connected(val protocol: String) : ObdState
    /** [untilMs] is the absolute end of the wait on the [ObdSource] clock; 0 = no retry scheduled. */
    data class Retrying(val error: String, val nextInMs: Long, val untilMs: Long = 0L) : ObdState
}

/**
 * Reads an ELM327 forever: connect, init, read supported PIDs and DTCs, then poll.
 * Never returns until cancelled; every failure becomes a Retrying state with backoff.
 * [nowMs] is a monotonic ms clock used for the 3 s / 15 s / 60 s cadences (virtual time in tests).
 */
class ObdSource(
    private val transportFactory: () -> ElmTransport,
    private val clocks: Clocks,
    private val emit: suspend (Record, Stamp) -> Unit,
    private val sessionProvider: () -> Session,
    private val nowMs: () -> Long = { clocks.elapsedMs() },
    /** Pause between poll steps: just enough to stay cancellable over a transport that never suspends. */
    private val cycleDelayMs: Long = 1,
    private val protocolStore: ProtocolStore = NoProtocolStore,
    private val adapterAddress: String = "",
    private val protocolPreference: String = "0",
    /** Scan ids already answered; the service shares one set across ObdSource instances. */
    private val handledScans: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    /** Pauses between init steps; replaced in tests so they do not wait. */
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    /** ATPPS (long output) is probed once per service start: the service shares this flag. */
    private val probeOnce: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
    /** Every reading as soon as it arrives, ahead of the record that will carry it. */
    private val onLive: (Map<String, Double>) -> Unit = {},
) {
    private val _state = MutableStateFlow<ObdState>(ObdState.Connecting)
    val state: StateFlow<ObdState> = _state
    private val retryNow = Channel<Unit>(Channel.CONFLATED)

    /** Cuts the current backoff wait short so the next attempt starts now; no effect outside a wait. */
    fun retryNow() {
        retryNow.trySend(Unit)
    }

    private val pendingScans = ConcurrentLinkedQueue<String>()
    /**
     * Server asked for a DTC read. Thread-safe; ids already handled are ignored. While Connected the scan
     * runs between poll cycles, otherwise `dtc_scan_failed` is emitted right away.
     */
    suspend fun requestDtcScan(id: String) {
        if (!handledScans.add(id)) return
        pendingScans.add(id)
        if (_state.value !is ObdState.Connected) failPendingScans()
    }

    private val pendingClears = ConcurrentLinkedQueue<String>()
    /** Server asked to clear the stored DTCs (mode 04). Same dedupe and queueing rules as [requestDtcScan]. */
    suspend fun requestDtcClear(id: String) {
        if (!handledScans.add(id)) return
        pendingClears.add(id)
        if (_state.value !is ObdState.Connected) failPendingScans()
    }

    private suspend fun failPendingScans() {
        while (true) {
            val id = pendingScans.poll() ?: break
            send(Events.DTC_SCAN_FAILED, "$id obd_not_connected")
        }
        while (true) {
            val id = pendingClears.poll() ?: break
            send(Events.DTC_CLEAR_FAILED, "$id obd_not_connected")
        }
    }

    private suspend fun runPendingClears(t: ElmTransport) {
        while (true) {
            val id = pendingClears.poll() ?: return
            // Destructive: never trust an old sample; only a fresh rpm of exactly 0 allows 04.
            val accepted = try {
                val rpm = ElmParser.value(Pid.RPM, t.command(Pid.RPM.cmd))
                if (rpm == null) {
                    send(Events.DTC_CLEAR_FAILED, "$id obd_error")
                    continue
                }
                if (rpm > 0) {
                    send(Events.DTC_CLEAR_FAILED, "$id engine_running")
                    continue
                }
                ElmParser.clean(t.command("04", LONG_TIMEOUT)).any { it.startsWith("44") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                send(Events.DTC_CLEAR_FAILED, "$id obd_error")
                throw e
            }
            if (!accepted) {
                send(Events.DTC_CLEAR_FAILED, "$id rejected")
                continue
            }
            try {
                readDtcs(t, strict = true) // emits the record only when the re-read is valid
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // the clear itself was accepted: report it, then let the link recover
                send(Events.DTC_CLEAR, id)
                throw e
            }
            send(Events.DTC_CLEAR, id)
        }
    }

    private suspend fun runPendingScans(t: ElmTransport) {
        runPendingClears(t)
        while (true) {
            val id = pendingScans.poll() ?: return
            try {
                if (!readDtcs(t, strict = true)) {
                    // ELM error (not NO DATA): an empty list would be a false "no faults"
                    send(Events.DTC_SCAN_FAILED, "$id obd_error")
                    continue
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                send(Events.DTC_SCAN_FAILED, "$id obd_error")
                throw e
            }
            send(Events.DTC_SCAN, id)
        }
    }

    private class InitFailure(
        message: String,
        val unableToConnect: Boolean,
        /** Cleaned raw PID responses, kept for the diagnostic part only. */
        val raw: String? = null,
    ) : Exception(message)

    suspend fun run() {
        var backoffIdx = 0
        var unableCount = 0
        var attempt = 0
        val startMs = nowMs()
        while (true) {
            var connected = false
            var opened = false
            var error: String
            var transport: ElmTransport? = null
            var recorder: TraceRecorder? = null
            val parts = mutableListOf<String>()
            attempt++
            variant = if (protocolPreference == "5") variantFor(sessionProvider().id, attempt) else InitVariant.V1
            glued = false
            try {
                val rec = TraceRecorder(transportFactory(), nowMs)
                recorder = rec
                transport = rec
                attemptAgeS = (nowMs() - startMs) / 1000
                attemptN = attempt
                rec.begin("attempt")
                _state.value = ObdState.Connecting
                rec.open()
                opened = true
                val probed = probe(rec)
                if (!probed.ok) {
                    // A timed-out probe command leaves the real socket closed: start over on a fresh one.
                    opened = false
                    rec.close()
                    delayFn(1_000) // some SPP modules reject an immediate reconnect
                    rec.open()
                    opened = true
                }
                var live = false
                var adopted: String? = null
                val liveProtocol = probed.liveProtocol
                if (liveProtocol != null && (protocolPreference == "0" || protocolPreference == liveProtocol)) {
                    try {
                        adopted = adoptLiveSession(rec)
                        live = true
                    } catch (e: InitFailure) {
                        parts += "live: ${e.message}" + (e.raw?.let { " [$it]" } ?: "")
                    }
                }
                val protocol = adopted ?: initializeWithStoredProtocol(rec, parts)
                connected = true
                backoffIdx = 0
                unableCount = 0
                _state.value = ObdState.Connected(protocol)
                send(Events.OBD_CONNECTED, withVariant("$protocol${if (live) " live" else ""} n=$attempt t=${(nowMs() - startMs) / 1000}s"))
                sendTrace(rec, ok = true)
                attempt = 0
                readDtcs(transport)
                poll(transport) // only returns by throwing
                error = "poll ended"
            } catch (e: CancellationException) {
                throw e
            } catch (e: InitFailure) {
                error = e.message ?: "init failed"
                reportAttempt(attempt, startMs, parts, transport)
                sendTrace(recorder, ok = false)
                if (e.unableToConnect) {
                    if (++unableCount == UNABLE_LIMIT) send(Events.OBD_ERROR, error)
                } else {
                    unableCount = 0
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                if (e !is IOException) error = "${e.javaClass.simpleName}: $error"
                if (!connected) {
                    if (!opened) parts += "open: ${e.message ?: e.javaClass.simpleName}"
                    reportAttempt(attempt, startMs, parts, null)
                    sendTrace(recorder, ok = false)
                }
                unableCount = 0
            } finally {
                transport?.close()
            }
            if (connected) {
                if (recorder != null) {
                    send(Events.OBD_TRACE, recorder.renderLast("lost", LOST_LINES), MAX_TRACE_DETAIL)
                }
                send(Events.OBD_LOST, error)
            }
            val wait = BACKOFF_MS[minOf(backoffIdx++, BACKOFF_MS.lastIndex)]
            retryNow.tryReceive() // a press while not waiting must not shorten this wait
            _state.value = ObdState.Retrying(error, wait, nowMs() + wait)
            failPendingScans()
            withTimeoutOrNull(wait) { retryNow.receive() }
        }
    }

    /**
     * Emits `obd_attempt_failed`. [voltageOn] is only given when the socket is still usable (InitFailure):
     * a best-effort ATRV is read on it before the caller closes it.
     */
    private suspend fun reportAttempt(attempt: Int, startMs: Long, parts: List<String>, voltageOn: ElmTransport?) {
        val voltage = voltageOn?.let {
            try {
                ElmParser.voltage(it.command("ATRV", VOLTAGE_TIMEOUT))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        val v = voltage?.let { String.format(Locale.US, "%.1fV", it) } ?: "?"
        val t = (nowMs() - startMs) / 1000
        val detail = (listOf("n=$attempt t=${t}s v=$v") + parts.map { it.take(MAX_PART) }).joinToString(" | ")
        send(Events.OBD_ATTEMPT_FAILED, withVariant(detail))
    }

    private var variant = InitVariant.V1
    private var glued = false
    private var attemptAgeS = 0L
    private var attemptN = 0

    /** Appends ` var=Vx`, trimming the rest so the whole detail stays within [MAX_DETAIL]. */
    private fun withVariant(detail: String): String {
        val suffix = " var=$variant"
        return detail.take(MAX_DETAIL - suffix.length) + suffix
    }

    /** Emits the attempt trace: header plus `result=` (and `glued=1`), then the recorded lines. */
    private suspend fun sendTrace(recorder: TraceRecorder?, ok: Boolean) {
        if (recorder == null) return
        val header = "attempt n=$attemptN variant=$variant result=${if (ok) "ok" else "fail"} session_age=${attemptAgeS}s" +
            if (glued) " glued=1" else ""
        val text = recorder.render(MAX_TRACE_DETAIL - 64)
        val nl = text.indexOf('\n').let { if (it < 0) text.length else it }
        send(Events.OBD_TRACE, header + text.substring(nl), MAX_TRACE_DETAIL)
    }

    /** [ok] false: a probe command failed (socket maybe dead). [liveProtocol]: number of a live ECU session the probe 0100 found. */
    private class ProbeResult(val ok: Boolean, val liveProtocol: String? = null)

    /**
     * Read-only look at the adapter before ATZ wipes its state. [ProbeResult.ok] is false when a command failed:
     * the probe stops (the socket may be dead) and the caller reopens it.
     */
    private suspend fun probe(t: TraceRecorder): ProbeResult {
        suspend fun cmd(c: String, timeoutMs: Long): String =
            t.command(c, timeoutMs)
        try {
            cmd("ATI", PROBE_TIMEOUT)
            cmd("AT@1", PROBE_TIMEOUT)
            cmd("ATDP", PROBE_TIMEOUT)
            // The probe runs before ATE0: ignore an echoed command line.
            val dpn = ElmParser.clean(cmd("ATDPN", PROBE_TIMEOUT)).lastOrNull { it != "ATDPN" }.orEmpty()
            cmd("ATRV", PROBE_TIMEOUT)
            if (probeOnce.compareAndSet(false, true)) cmd("ATPPS", PROBE_TIMEOUT)
            // A determined protocol (anything but 0 / A0) may mean a live ECU session left by another app.
            val p = dpn.removePrefix("A")
            if (dpn.isNotEmpty() && p != "0" && PROTOCOL_NUMBER.matches(p)) {
                val raw = cmd("0100", PROBE_0100_TIMEOUT)
                // Loose gate: headers (86F110...EC) may surround the 41 00 answer.
                val live = !ElmParser.isError(raw) && ElmParser.clean(raw).any { it.contains("4100") }
                return ProbeResult(true, if (live) p else null)
            }
            return ProbeResult(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            t.note("probe failed: ${e.message ?: e.javaClass.simpleName}; reopening")
            return ProbeResult(false)
        }
    }

    /**
     * The probe 0100 found a live ECU session: keep it. Only adapter formatting commands that do not reset the bus
     * (no ATZ/ATWS/ATSP/ATFI), then the normal supported-PIDs read. Throws [InitFailure] if the session is not usable.
     */
    private suspend fun adoptLiveSession(t: TraceRecorder): String {
        t.note("reusing live session")
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0")) t.command(c)
        return readSupportedPids(t)
    }

    /**
     * Manual preference: only that protocol. Automatic: stored protocol, then the ELM search (0),
     * then the K-line protocols the search often misses on clones. Rethrows the last failure.
     */
    private suspend fun initializeWithStoredProtocol(t: ElmTransport, parts: MutableList<String>): String {
        val candidates = if (protocolPreference != "0") {
            listOf(protocolPreference)
        } else {
            val stored = protocolStore.get(adapterAddress)?.takeIf { PROTOCOL_NUMBER.matches(it) }
            listOfNotNull(stored, "0", "5", "4", "3").distinct()
        }
        var last: InitFailure? = null
        for (candidate in candidates) {
            try {
                return initialize(t, candidate)
            } catch (e: InitFailure) {
                parts += "$candidate: ${e.message}" + (e.raw?.let { " [$it]" } ?: "")
                last = e
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                parts += "$candidate: ${e.message ?: e.javaClass.simpleName}"
                throw e
            } catch (e: Exception) {
                parts += "$candidate: ${e.javaClass.simpleName}: ${e.message}"
                throw e
            }
        }
        throw last!!
    }

    private suspend fun initialize(t: ElmTransport, protocolNumber: String): String {
        if (protocolNumber == "5") {
            runSteps(t, commandsFor(variant))
        } else {
            resetAdapter(t, "ATZ", LONG_TIMEOUT)
            val setup = mutableListOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP$protocolNumber")
            // Some PSA ECUs send non-standard key bytes on K-line; replies (clones answer "?") are ignored.
            if (protocolNumber in K_LINE) setup += "ATKW0"
            for (c in setup) t.command(c)
        }
        return readSupportedPids(t)
    }

    /** 0100 -> 0120 -> 0140 with strict validation, then ATDPN + store. Returns the ATDPN answer. */
    private suspend fun readSupportedPids(t: ElmTransport): String {
        supported = emptySet()
        var next: String? = "0100"
        val found = linkedSetOf<String>()
        val raws = mutableListOf<String>()
        var first = true
        while (next != null) {
            // The first request may run the whole protocol search (K-line inits take > 10 s).
            val raw = t.command(next, if (first) FIRST_PID_TIMEOUT else LONG_TIMEOUT)
            raws += ElmParser.clean(raw).joinToString(" ")
            noteGlued(raw)
            if (ElmParser.isError(raw)) {
                val unable = ElmParser.isUnableToConnect(raw)
                val busInit = ElmParser.isBusInitError(raw)
                if (first || unable) {
                    throw InitFailure(
                        when {
                            unable -> "UNABLE TO CONNECT"
                            busInit -> "BUS INIT ERROR"
                            else -> "init error: ${ElmParser.clean(raw).joinToString(" ")}"
                        },
                        unable || busInit,
                    )
                }
                break
            }
            first = false
            val pids = ElmParser.supportedPids(listOf(raw))
            found += pids
            next = when (next) {
                "0100" -> "0120".takeIf { it in pids }
                "0120" -> "0140".takeIf { it in pids }
                else -> null
            }
        }
        // Ignition in ACC (ECU unpowered) can answer nothing readable: not a connection.
        if (found.isEmpty()) throw InitFailure("no supported PIDs", true, raws.joinToString(" / "))
        supported = found
        // After the first OBD request, so the protocol has already been resolved.
        val dpn = ElmParser.clean(t.command("ATDPN")).firstOrNull().orEmpty()
        val number = dpn.removePrefix("A")
        if (PROTOCOL_NUMBER.matches(number)) protocolStore.put(adapterAddress, number)
        return dpn
    }

    /** A pending bus init (probe 0100) can make the ELM answer a reset with STOPPED and shift replies. */
    private fun needsResync(raw: String): Boolean =
        raw.contains("STOPPED", ignoreCase = true) || ElmParser.clean(raw).singleOrNull() == "?"

    private suspend fun resetAdapter(t: ElmTransport, cmd: String, timeoutMs: Long) {
        if (needsResync(t.command(cmd, timeoutMs))) t.command(cmd, timeoutMs)
    }

    private var supported: Set<String> = emptySet()

    private fun noteGlued(raw: String) {
        if (ElmParser.hasGluedData(raw)) glued = true
    }

    private suspend fun runSteps(t: ElmTransport, steps: List<Step>) {
        for (step in steps) when (step) {
            is Step.Wait -> delayFn(step.ms)
            is Step.Cmd -> {
                val raw = t.command(step.text, step.timeoutMs)
                if (step.text == "ATZ" || step.text == "ATWS") {
                    if (needsResync(raw)) t.command(step.text, step.timeoutMs)
                } else if (step.text == "ATFI") {
                    noteGlued(raw)
                    if (ElmParser.clean(raw).singleOrNull() == "?") {
                        (t as? TraceRecorder)?.note("ATFI unsupported")
                    } else if (ElmParser.isError(raw)) {
                        val unable = ElmParser.isUnableToConnect(raw)
                        throw InitFailure(
                            when {
                                unable -> "UNABLE TO CONNECT"
                                ElmParser.isBusInitError(raw) -> "BUS INIT ERROR"
                                else -> "ATFI error: ${ElmParser.clean(raw).joinToString(" ")}"
                            },
                            unable || ElmParser.isBusInitError(raw),
                        )
                    }
                }
            }
        }
    }

    /** With [strict], returns false (emitting nothing) if 03/07 answered an ELM error other than NO DATA. */
    private suspend fun readDtcs(t: ElmTransport, strict: Boolean = false): Boolean {
        val rawActive = t.command("03")
        val rawPending = t.command("07")
        if (strict && (isFailure(rawActive) || isFailure(rawPending))) return false
        val active = ElmParser.dtcs(rawActive, '3')
        val pending = ElmParser.dtcs(rawPending, '7')
        val s = sessionProvider()
        safeEmit(DtcRecord(newId(), s.id, s.nextSeq(), 0, active, pending))
        return true
    }

    private fun isFailure(raw: String) =
        ElmParser.isError(raw) && ElmParser.clean(raw).none { it.contains("NODATA") }

    /** Set once the adapter refuses the expected-response count: this instance never sends it again. */
    private var countRefused = false

    /** Told how many responses to expect, ELM327 answers without waiting out its own timeout. Tried on rpm. */
    private suspend fun tryCountSuffix(t: ElmTransport) {
        if (countRefused) return
        countRefused = try {
            ElmParser.value(Pid.RPM, t.command(Pid.RPM.cmd + ONE_RESPONSE)) == null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            true // a closed socket surfaces on the next plain command
        }
    }

    /**
     * One poll request. While [onTrial] a counted request that drops the link or gets an unreadable answer
     * (NO DATA aside) also turns the count off, so a clone that only passes the first try recovers.
     */
    private suspend fun read(t: ElmTransport, pid: Pid, onTrial: Boolean): Double? {
        val counted = !countRefused
        val raw = try {
            t.command(if (counted) pid.cmd + ONE_RESPONSE else pid.cmd)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (counted && onTrial) countRefused = true
            throw e
        }
        val value = ElmParser.value(pid, raw)
        if (value == null && counted && onTrial && ElmParser.clean(raw).none { it.contains("NODATA") }) {
            countRefused = true
        }
        return value
    }

    /** Each step reads rpm, speed and one slower PID; a record with the latest values goes out every 3 s. */
    private suspend fun poll(t: ElmTransport) {
        val fast = FAST_PIDS.filter { it.cmd in supported }
        val slow = SLOW_PIDS.filter { it.cmd in supported }
        val latest = linkedMapOf<String, Double>()
        var lastEmit = nowMs()
        var lastVoltage = Long.MIN_VALUE
        var lastCoolant = Long.MIN_VALUE
        var slowIdx = 0
        val stepTimes = mutableListOf<Long>()
        tryCountSuffix(t)

        suspend fun sample(pid: Pid) {
            val v = read(t, pid, onTrial = stepTimes.size < DIAG_STEPS)
            if (v != null) {
                latest[pid.key] = v
                publish(pid.key, v)
            } else if (pid !in fast) {
                latest.remove(pid.key)
            }
        }

        while (true) {
            runPendingScans(t)
            val start = nowMs()
            for (pid in fast) sample(pid)
            val coolantDue = lastCoolant == Long.MIN_VALUE || start - lastCoolant >= COOLANT_EVERY_MS
            if (coolantDue && Pid.COOLANT.cmd in supported) {
                lastCoolant = start
                sample(Pid.COOLANT)
            } else if (slow.isNotEmpty()) {
                sample(slow[slowIdx++ % slow.size])
            }
            if (stepTimes.size < DIAG_STEPS) {
                stepTimes += nowMs() - start
                if (stepTimes.size == DIAG_STEPS) sendStepTime(stepTimes)
            }
            val now = nowMs()
            if (lastVoltage == Long.MIN_VALUE || now - lastVoltage >= VOLTAGE_EVERY_MS) {
                lastVoltage = now
                ElmParser.voltage(t.command("ATRV"))?.let {
                    latest["voltage_v"] = it
                    publish("voltage_v", it)
                }
            }
            if (now - lastEmit >= EMIT_EVERY_MS && latest.isNotEmpty()) {
                lastEmit = now
                val s = sessionProvider()
                safeEmit(ObdRecord(newId(), s.id, s.nextSeq(), 0, latest.toMap()))
                // rpm, speed and voltage go out once per reading; the slower values repeat until replaced
                fast.forEach { latest.remove(it.key) }
                latest.remove("voltage_v")
            }
            delay(cycleDelayMs)
        }
    }

    private suspend fun sendStepTime(stepTimes: List<Long>) {
        val sorted = stepTimes.sorted()
        val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        send(Events.DIAG, "obd.poll count=${if (countRefused) "off" else "on"} step_ms=$median")
    }

    /** A failing listener must not look like a link loss. */
    private fun publish(key: String, value: Double) {
        try {
            onLive(mapOf(key to value))
        } catch (e: Exception) {
            runCatching { Log.w("ObdSource", "live callback failed", e) }
        }
    }

    private suspend fun send(event: String, detail: String?, max: Int = MAX_DETAIL) {
        val s = sessionProvider()
        safeEmit(EventRecord(newId(), s.id, s.nextSeq(), 0, event, detail?.take(max)))
    }

    /** Emit failures (queue/disk) must neither end the loop nor look like a link loss. */
    private suspend fun safeEmit(record: Record) {
        try {
            emit(record, clocks.stamp())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { Log.w("ObdSource", "emit failed, record dropped", e) }
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
        val BACKOFF_MS = longArrayOf(5_000, 10_000, 20_000, 40_000, 80_000, 120_000)
        const val EMIT_EVERY_MS = 3_000L
        const val VOLTAGE_EVERY_MS = 60_000L
        const val COOLANT_EVERY_MS = 15_000L
        const val DIAG_STEPS = 20
        const val ONE_RESPONSE = "1"
        val FAST_PIDS = listOf(Pid.RPM, Pid.SPEED)
        val SLOW_PIDS = listOf(Pid.LOAD, Pid.INTAKE, Pid.MAF, Pid.THROTTLE, Pid.FUEL_RATE)
        const val UNABLE_LIMIT = 3
        const val LONG_TIMEOUT = 10_000L
        const val FIRST_PID_TIMEOUT = 30_000L
        const val MAX_DETAIL = 200
        const val MAX_PART = 60
        const val PROBE_TIMEOUT = 2_000L
        const val PROBE_0100_TIMEOUT = 3_000L
        const val LOST_LINES = 20
        const val VOLTAGE_TIMEOUT = 3_000L
        val K_LINE = setOf("3", "4", "5")
        val PROTOCOL_NUMBER = Regex("[1-9A-C]")
    }
}
