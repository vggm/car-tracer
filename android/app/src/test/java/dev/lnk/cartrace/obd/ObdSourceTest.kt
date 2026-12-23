package dev.lnk.cartrace.obd

import dev.lnk.cartrace.contract.DtcRecord
import dev.lnk.cartrace.contract.Events
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.ObdRecord
import dev.lnk.cartrace.contract.Record
import dev.lnk.cartrace.core.FakeClocks
import dev.lnk.cartrace.core.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

private const val MASK_0100 = "41 00 18 38 80 01\r\r>"
private const val MASK_0120 = "41 20 00 00 00 01\r\r>"
private const val MASK_0140 = "41 40 00 00 00 00\r\r>"
/** Like [MASK_0100] plus 0110 (MAF). */
private const val MASK_MAF = "41 00 18 39 80 01\r\r>"
private const val NO_DATA = "NO DATA\r\r>"
/** Pause between steps for the fakes that answer in no time. */
private const val PACE_MS = 100L

/** Scripted transport: [failAfter] commands succeed, then every command throws IOException. */
private class ScriptedTransport(
    val log: MutableList<String>,
    val failAfter: Int = Int.MAX_VALUE,
    val openError: IOException? = null,
    val on0100: String = MASK_0100,
    val dpn: String = "A6",
    val failOnSp: String? = null,
    val failSps: Set<String> = emptySet(),
    val lostMessage: String = "link lost",
    val timeouts: MutableMap<String, Long> = mutableMapOf(),
    val atrv: String = "12.6V\r\r>",
    val timeoutOn0100: String? = null,
    /** Real transport behaviour: a timeout closes the socket, so later commands fail until open() again. */
    val timeoutOnceOn: String? = null,
    /** Answers to the first 0100 requests, in order (the probe first); later ones use [on0100]. */
    seq0100: List<String> = emptyList(),
    /** By default the probe 0100 (before any ATZ/ATE0) finds no live session, as on a fresh adapter. */
    val deadProbe: Boolean = true,
) : ElmTransport {
    private var setupSeen = false
    private val seq0100 = seq0100.toMutableList()
    private var dead = false
    private var timedOut = false
    var closed = false
    var failOn03 = false
    /** One-shot reply to the next ATZ (e.g. STOPPED after an unfinished bus init). */
    var atzFirst: String? = null
    var answer03: String? = null
    var answer04: String = "44\r\r>"
    var failOn04 = false
    var rpmAnswer = "41 0C 1A F8\r\r>"
    /** Replies that replace the scripted ones, by command. */
    val answers = mutableMapOf<String, String>()
    /** Accepts the expected-response count suffix; by default it gets the unknown-command reply. */
    var counts = false
    private var count = 0
    private var lastSp = ""
    override suspend fun open() { openError?.let { throw it }; dead = false }
    override suspend fun command(cmd: String, timeoutMs: Long): String {
        if (dead) throw IOException("not open")
        if (cmd == timeoutOnceOn && !timedOut) {
            timedOut = true
            dead = true
            throw IOException("timeout after ${timeoutMs}ms waiting for $cmd")
        }
        if (count++ >= failAfter) throw IOException(lostMessage)
        if (failOn03 && cmd == "03") throw IOException("link lost mid-scan")
        if (failOn04 && cmd == "04") throw IOException("link lost mid-clear")
        log += cmd
        if (cmd == "ATZ" || cmd == "ATE0") setupSeen = true
        timeouts.putIfAbsent(cmd, timeoutMs)
        if (cmd.startsWith("ATSP")) lastSp = cmd
        val bare = if (counts && cmd.length == 5 && cmd.startsWith("01")) cmd.dropLast(1) else cmd
        answers[bare]?.let { return it }
        return when (bare) {
            "ATZ" -> atzFirst?.also { atzFirst = null } ?: "ELM327 v1.5\r\r>"
            "ATDPN" -> "$dpn\r\r>"
            "0100" -> if (seq0100.isNotEmpty()) seq0100.removeAt(0) else if (deadProbe && !setupSeen) "BUS INIT:UNABLE TO CONNECT\r>" else if (timeoutOn0100 != null) throw IOException(timeoutOn0100) else if (lastSp == failOnSp || lastSp in failSps) "UNABLE TO CONNECT\r\r>" else on0100
            "0120" -> MASK_0120
            "0140" -> MASK_0140
            "03" -> answer03 ?: "43 01 33 00 00 00 00\r\r>"
            "07" -> "47 02 00 00 00 00 00\r\r>"
            "ATRV" -> atrv
            "04" -> answer04
            "010C" -> rpmAnswer
            "010D" -> "41 0D 32\r\r>"
            "0105" -> "41 05 5A\r\r>"
            "010B" -> "41 0B 63\r\r>"
            "0104" -> "41 04 40\r\r>"
            "0110" -> "41 10 02 8F\r\r>"
            "0111" -> "41 11 33\r\r>"
            "015E" -> "NO DATA\r\r>"
            else -> "OK\r\r>"
        }
    }
    override fun close() { closed = true }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ObdSourceTest {
    private val records = mutableListOf<Record>()
    private val session = Session("s1")

    private fun TestScope.source(factory: () -> ElmTransport) = ObdSource(
        transportFactory = factory,
        clocks = FakeClocks(),
        emit = { r, _ -> records += r },
        sessionProvider = { session },
        nowMs = { currentTime },
        cycleDelayMs = PACE_MS,
        delayFn = {},
    )

    private fun events() = records.filterIsInstance<EventRecord>().filter { it.event != Events.OBD_TRACE }

    private fun traces() = records.filterIsInstance<EventRecord>().filter { it.event == Events.OBD_TRACE }.map { it.detail!! }

    /** Every command takes [ms] of virtual time, like a request on the K-line. */
    private class Slow(private val inner: ElmTransport, private val ms: Long = 230) : ElmTransport {
        override suspend fun open() = inner.open()
        override suspend fun command(cmd: String, timeoutMs: Long): String {
            delay(ms)
            return inner.command(cmd, timeoutMs)
        }
        override fun close() = inner.close()
    }

    private val live = mutableListOf<Map<String, Double>>()
    private val sent = mutableListOf<Pair<Long, String>>()

    /** A source over a slow MAF-capable ECU that records when each command went out. */
    private fun TestScope.liveSource(
        onLive: (Map<String, Double>) -> Unit = { live += it },
        factory: () -> ElmTransport,
    ) = ObdSource(
        transportFactory = {
            val inner = Slow(factory())
            object : ElmTransport by inner {
                override suspend fun command(cmd: String, timeoutMs: Long): String {
                    sent += currentTime to cmd
                    return inner.command(cmd, timeoutMs)
                }
            }
        },
        clocks = FakeClocks(),
        emit = { r, _ -> records += r },
        sessionProvider = { session },
        nowMs = { currentTime },
        delayFn = {},
        onLive = onLive,
    )

    private fun ecu(configure: ScriptedTransport.() -> Unit = {}) =
        ScriptedTransport(mutableListOf(), on0100 = MASK_MAF).apply(configure)

    /** Commands after the post-connect DTC read. */
    private fun polled() = sent.map { it.second }.let { it.drop(it.indexOf("07") + 1) }

    private fun obdRecords() = records.filterIsInstance<ObdRecord>().map { it.values }

    private fun diags() = events().filter { it.event == Events.DIAG }.map { it.detail }

    @Test
    fun eachStepReadsRpmSpeedAndOneSlowerPidCoolantFirst() = runTest {
        val src = liveSource { ecu() }
        val job = launch { src.run() }
        advanceTimeBy(12_000)
        assertEquals(
            listOf(
                "010C1",
                "010C", "010D", "0105", "ATRV",
                "010C", "010D", "0104",
                "010C", "010D", "010B",
                "010C", "010D", "0110",
                "010C", "010D", "0111",
                "010C", "010D", "0104",
            ),
            polled().take(20),
        )
        job.cancel()
    }

    @Test
    fun stepsFollowEachOtherWithoutAPause() = runTest {
        val src = liveSource { ecu() }
        val job = launch { src.run() }
        advanceTimeBy(20_000)
        val rpmAt = sent.filter { it.second == "010C" }.map { it.first }
        // three 230 ms requests and at most a 1 ms yield (the voltage step has a fourth)
        assertTrue(rpmAt.zipWithNext { a, b -> b - a }.drop(1).all { it in 690..700 })
        job.cancel()
    }

    @Test
    fun coolantIsReadAgainOnlyAfterFifteenSeconds() = runTest {
        val src = liveSource { ecu() }
        val job = launch { src.run() }
        advanceTimeBy(60_000)
        val gaps = sent.filter { it.second == "0105" }.map { it.first }.zipWithNext { a, b -> b - a }
        assertEquals(3, gaps.size)
        assertTrue(gaps.toString(), gaps.all { it in 15_000..16_000 })
        job.cancel()
    }

    @Test
    fun everyReadingIsPublishedAtOnce() = runTest {
        val src = liveSource { ecu() }
        val job = launch { src.run() }
        advanceTimeBy(12_000)
        assertEquals(
            listOf("rpm", "speed_kmh", "coolant_c", "voltage_v", "rpm", "speed_kmh", "load_pct"),
            live.take(7).map { it.keys.single() },
        )
        assertEquals(1726.0, live[0]["rpm"]!!, 0.01)
        assertEquals(6.55, live.first { "maf_gps" in it }["maf_gps"]!!, 0.001)
        job.cancel()
    }

    @Test
    fun aFailingLiveCallbackDoesNotDisturbTheLink() = runTest {
        val src = liveSource(onLive = { throw IllegalStateException("ui") }) { ecu() }
        val job = launch { src.run() }
        advanceTimeBy(12_000)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(obdRecords().isNotEmpty())
        job.cancel()
    }

    @Test
    fun recordsKeepTheThreeSecondCadenceAndTheLatestValueOfEveryPid() = runTest {
        val stamps = mutableListOf<Long>()
        val src = ObdSource(
            transportFactory = { Slow(ecu()) },
            clocks = FakeClocks(),
            emit = { r, _ -> if (r is ObdRecord) { stamps += currentTime; records += r } },
            sessionProvider = { session },
            nowMs = { currentTime },
        )
        val job = launch { src.run() }
        advanceTimeBy(70_000)
        assertTrue(stamps.zipWithNext { a, b -> b - a }.all { it in 3_000..4_000 })
        val all = setOf("rpm", "speed_kmh", "coolant_c", "load_pct", "intake_kpa", "maf_gps", "throttle_pct")
        obdRecords().drop(1).forEach { assertTrue(it.keys.toString(), it.keys.containsAll(all)) }
        assertEquals(2, obdRecords().count { "voltage_v" in it })
        job.cancel()
    }

    @Test
    fun aValueThatStopsAnsweringLeavesTheRecords() = runTest {
        val elm = ecu()
        val src = liveSource { elm }
        val job = launch { src.run() }
        advanceTimeBy(10_000)
        elm.answers["010C"] = NO_DATA
        elm.answers["0105"] = NO_DATA
        elm.answers["0110"] = NO_DATA
        advanceTimeBy(4_000) // coolant is not due again yet: its last value is repeated
        records.clear()
        advanceTimeBy(3_500)
        assertTrue(obdRecords().isNotEmpty())
        obdRecords().forEach {
            assertFalse("rpm" in it)
            assertFalse("maf_gps" in it)
            assertEquals(50.0, it["coolant_c"]!!, 0.01)
        }
        advanceTimeBy(10_000)
        records.clear()
        advanceTimeBy(3_500)
        assertTrue(obdRecords().isNotEmpty())
        obdRecords().forEach { assertFalse("coolant_c" in it) }
        job.cancel()
    }

    @Test
    fun acceptedCountSuffixIsUsedForPollingOnly() = runTest {
        val elm = ecu { counts = true; rpmAnswer = "41 0C 00 00\r\r>" }
        val src = liveSource { elm }
        val job = launch { src.run() }
        advanceTimeBy(10_000)
        assertEquals(listOf("010C1", "010C1", "010D1", "01051", "ATRV", "010C1", "010D1", "01041"), polled().take(8))
        sent.clear()
        src.requestDtcClear("c1")
        advanceTimeBy(3_000)
        val commands = sent.map { it.second }
        val clear = commands.indexOf("04")
        assertEquals("010C", commands[clear - 1]) // the safety check asks without the suffix
        assertEquals(listOf("03", "07"), commands.subList(clear + 1, clear + 3))
        job.cancel()
    }

    @Test
    fun rejectedCountSuffixIsNeverTriedAgain() = runTest {
        var calls = 0
        val src = liveSource {
            if (calls++ == 0) ScriptedTransport(mutableListOf(), failAfter = 30) else ecu { counts = true }
        }
        val job = launch { src.run() }
        advanceTimeBy(20_000)
        assertEquals(2, calls)
        assertEquals(1, sent.count { it.second.length == 5 && it.second.startsWith("01") })
        job.cancel()
    }

    @Test
    fun countSuffixThatThrowsFallsBackToThePlainCommand() = runTest {
        val elm = ecu { counts = true }
        val src = liveSource {
            object : ElmTransport by elm {
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    if (cmd == "010C1") throw IllegalStateException("clone") else elm.command(cmd, timeoutMs)
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(8_000)
        assertTrue(src.state.value is ObdState.Connected)
        assertEquals(1, sent.count { it.second == "010C1" })
        assertTrue(obdRecords().all { "rpm" in it })
        job.cancel()
    }

    @Test
    fun countSuffixTimeoutReconnectsAndStaysPlain() = runTest {
        var calls = 0
        val src = liveSource {
            if (calls++ == 0) ScriptedTransport(mutableListOf(), timeoutOnceOn = "010C1") else ecu { counts = true }
        }
        val job = launch { src.run() }
        advanceTimeBy(20_000)
        assertTrue(src.state.value is ObdState.Connected)
        assertEquals(1, sent.count { it.second == "010C1" })
        assertTrue(obdRecords().isNotEmpty())
        job.cancel()
    }

    @Test
    fun countSuffixFailingSoonAfterTheTrialIsDropped() = runTest {
        // the trial works, the next suffixed replies are unreadable
        val elm = ecu { counts = true }
        var suffixed = 0
        val src = liveSource {
            object : ElmTransport by elm {
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    if (cmd.length == 5 && cmd.endsWith("1") && cmd.startsWith("01") && suffixed++ > 0) "?\r\r>"
                    else elm.command(cmd, timeoutMs)
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(8_000)
        assertEquals(listOf("010C1", "010C1", "010D", "0105"), polled().take(4))
        assertEquals(2, sent.count { it.second.length == 5 && it.second.startsWith("01") })
        job.cancel()
    }

    @Test
    fun linkDroppedSoonAfterTheTrialDropsTheSuffix() = runTest {
        var calls = 0
        val src = liveSource {
            if (calls++ == 0) ScriptedTransport(mutableListOf(), timeoutOnceOn = "010D1").apply { counts = true }
            else ecu { counts = true }
        }
        val job = launch { src.run() }
        advanceTimeBy(20_000)
        assertTrue(src.state.value is ObdState.Connected)
        assertEquals(1, sent.count { it.second == "010D1" })
        assertEquals(2, sent.count { it.second == "010C1" }) // the trial and the first step
        job.cancel()
    }

    @Test
    fun linkDroppedLaterKeepsTheSuffix() = runTest {
        var calls = 0
        val first = ecu { counts = true }
        val src = liveSource {
            if (calls++ > 0) ecu { counts = true }
            else object : ElmTransport by first {
                var steps = 0
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    if (cmd == "010D1" && steps++ == 30) throw IOException("gone") else first.command(cmd, timeoutMs)
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(40_000)
        assertEquals("010D1", sent.last { it.second.startsWith("010D") }.second)
        job.cancel()
    }

    @Test
    fun stepTimeIsReportedOncePerConnection() = runTest {
        val src = liveSource { ecu { counts = true } }
        val job = launch { src.run() }
        advanceTimeBy(13_000)
        assertEquals(emptyList<String?>(), diags()) // 19 steps at most
        advanceTimeBy(30_000)
        assertEquals(listOf("obd.poll count=on step_ms=690"), diags())
        job.cancel()
    }

    @Test
    fun stepReportSaysWhenTheSuffixIsOffAndRepeatsAfterReconnecting() = runTest {
        var calls = 0
        val src = liveSource {
            val first = calls++ == 0
            val inner = ecu()
            if (!first) inner
            else object : ElmTransport by inner {
                var reads = 0
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    if (cmd == "010D" && reads++ == 25) throw IOException("gone") else inner.command(cmd, timeoutMs)
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(60_000)
        assertEquals(List(2) { "obd.poll count=off step_ms=690" }, diags())
        job.cancel()
    }

    @Test
    fun initSequenceAndConnectedEvent() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(
            listOf("ATI", "AT@1", "ATDP", "ATDPN", "ATRV", "ATPPS", "0100", "ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0", "0100", "0120", "0140"),
            log.take(16),
        )
        assertEquals(ObdState.Connected("A6"), src.state.value)
        assertEquals(listOf(Events.OBD_CONNECTED), events().map { it.event })
        job.cancel()
    }

    @Test
    fun atzStoppedReplyResendsReset() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log).apply { atzFirst = "STOPPED\r\r>" } }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val i = log.indexOf("ATZ")
        assertEquals(listOf("ATZ", "ATZ", "ATE0"), log.subList(i, i + 3))
        assertEquals(ObdState.Connected("A6"), src.state.value)
        job.cancel()
    }

    @Test
    fun atzQuestionMarkReplyResendsReset() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log).apply { atzFirst = "?\r\r>" } }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(2, log.count { it == "ATZ" })
        job.cancel()
    }

    @Test
    fun emitsDtcOnConnect() = runTest {
        val src = source { ScriptedTransport(mutableListOf()) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val dtc = records.filterIsInstance<DtcRecord>().single()
        assertEquals(listOf("P0133"), dtc.active)
        assertEquals(listOf("P0200"), dtc.pending)
        assertEquals("s1", dtc.session_id)
        job.cancel()
    }

    @Test
    fun emitsObdEvery3s() = runTest {
        val src = source { ScriptedTransport(mutableListOf()) }
        val job = launch { src.run() }
        advanceTimeBy(9_050)
        val obd = records.filterIsInstance<ObdRecord>()
        assertEquals(3, obd.size)
        assertEquals(1726.0, obd[0].values["rpm"]!!, 0.01)
        assertEquals(50.0, obd[0].values["speed_kmh"]!!, 0.01)
        assertEquals(50.0, obd[0].values["coolant_c"]!!, 0.01)
        assertFalse(obd[0].values.containsKey("fuel_rate_lph"))
        assertEquals(3, obd.map { it.seq }.distinct().size)
        job.cancel()
    }

    @Test
    fun voltageEvery60s() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log) }
        val job = launch { src.run() }
        advanceTimeBy(125_000)
        assertEquals(4, log.count { it == "ATRV" }) // 1 probe + 3 polls
        val obd = records.filterIsInstance<ObdRecord>()
        val withV = obd.count { it.values.containsKey("voltage_v") }
        assertEquals(3, withV)
        assertEquals(12.6, obd.first { it.values.containsKey("voltage_v") }.values["voltage_v"]!!, 0.01)
        job.cancel()
    }

    @Test
    fun skipsUnsupportedPid() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log) }
        val job = launch { src.run() }
        advanceTimeBy(10_000)
        assertTrue(log.contains("010C"))
        assertFalse(log.contains("015E"))
        job.cancel()
    }

    @Test
    fun retryingCarriesAbsoluteDeadline() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), openError = IOException("gone")) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val st = src.state.value as ObdState.Retrying
        assertEquals(5_000L, st.nextInMs)
        assertEquals(5_000L, st.untilMs) // the failure happened at virtual time 0
        job.cancel()
    }

    @Test
    fun retryNowCutsTheBackoffWaitShort() = runTest {
        var calls = 0
        val src = source { calls++; ScriptedTransport(mutableListOf(), openError = IOException("gone")) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(1, calls)
        src.retryNow()
        advanceTimeBy(100)
        assertEquals(2, calls) // well before the 5 s wait elapsed
        assertEquals(10_000L, (src.state.value as ObdState.Retrying).nextInMs)
        job.cancel()
    }

    @Test
    fun retryNowWhileConnectedDoesNotShortenALaterWait() = runTest {
        var calls = 0
        val src = source {
            when (calls++) {
                0 -> ScriptedTransport(mutableListOf(), failAfter = 30)
                else -> ScriptedTransport(mutableListOf(), openError = IOException("gone"))
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(50)
        assertTrue(src.state.value is ObdState.Connected)
        src.retryNow()
        advanceTimeBy(500)
        assertEquals(5_000L, (src.state.value as ObdState.Retrying).nextInMs) // not cycled on to the next backoff step
        val before = calls
        advanceTimeBy(4_000)
        assertEquals(before, calls) // still waiting out the 5 s backoff
        job.cancel()
    }

    @Test
    fun ioErrorEmitsLostAndBacksOff() = runTest {
        var calls = 0
        val src = source {
            when (calls++) {
                0 -> ScriptedTransport(mutableListOf(), failAfter = 20)
                else -> ScriptedTransport(mutableListOf(), openError = IOException("gone"))
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(500)
        assertEquals(
            listOf(Events.OBD_CONNECTED, Events.OBD_LOST),
            events().map { it.event }.filter { it != Events.OBD_ATTEMPT_FAILED },
        )
        val first = src.state.value as ObdState.Retrying
        assertEquals(5_000L, first.nextInMs)
        advanceTimeBy(5_100)
        assertEquals(10_000L, (src.state.value as ObdState.Retrying).nextInMs)
        // never connected again: no extra obd_lost
        assertEquals(1, events().count { it.event == Events.OBD_LOST })
        assertEquals(2, events().count { it.event != Events.OBD_ATTEMPT_FAILED })
        job.cancel()
    }

    @Test
    fun transportOpenFailsKeepsRetrying() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), openError = IOException("not paired")) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val st = src.state.value as ObdState.Retrying
        assertTrue(st.error.contains("not paired"))
        assertEquals(5_000L, st.nextInMs)
        assertTrue(job.isActive)
        assertEquals(listOf(Events.OBD_ATTEMPT_FAILED), events().map { it.event })
        job.cancel()
    }

    @Test
    fun backoffCapsAtTwoMinutes() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), openError = IOException("x")) }
        val job = launch { src.run() }
        advanceTimeBy(5_000 + 10_000 + 20_000 + 40_000 + 80_000 + 120_000 + 1_000)
        assertEquals(120_000L, (src.state.value as ObdState.Retrying).nextInMs)
        job.cancel()
    }

    @Test
    fun emitFailureDoesNotStopSource() = runTest {
        var thrown = false
        val src = ObdSource(
            transportFactory = { ScriptedTransport(mutableListOf()) },
            clocks = FakeClocks(),
            emit = { r, _ ->
                if (!thrown) { thrown = true; throw IllegalStateException("disk full") }
                records += r
            },
            sessionProvider = { session },
            nowMs = { currentTime },
        )
        val job = launch { src.run() }
        advanceTimeBy(7_000)
        assertTrue(thrown)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(records.filterIsInstance<ObdRecord>().isNotEmpty())
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun factoryThrowingKeepsRetrying() = runTest {
        var calls = 0
        val src = source {
            if (calls++ == 0) throw IllegalStateException("boom")
            ScriptedTransport(mutableListOf())
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Retrying)
        advanceTimeBy(5_100)
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    @Test
    fun unableToConnectThreeTimesEmitsObdError() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "UNABLE TO CONNECT\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(5_000 + 10_000 + 1_000)
        assertEquals(1, events().count { it.event == Events.OBD_ERROR })
        advanceTimeBy(20_000 + 40_000 + 80_000 + 1_000) // more failures: still just one obd_error
        val errs = events().filter { it.event == Events.OBD_ERROR }
        assertEquals(1, errs.size)
        assertTrue(errs[0].detail!!.contains("UNABLE TO CONNECT"))
        assertTrue(src.state.value is ObdState.Retrying)
        assertTrue(events().none { it.event == Events.OBD_CONNECTED })
        job.cancel()
    }

    private fun attempts() = events().filter { it.event == Events.OBD_ATTEMPT_FAILED }.map { it.detail!! }

    @Test
    fun openFailureIsReportedAsAttempt() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), openError = IOException("connect failed")) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(attempts().single().startsWith("n=1 t=0s v=? | open: connect failed"))
        job.cancel()
    }

    @Test
    fun unableOnEveryCandidateListsThemAndVoltage() = runTest {
        val src = source {
            ScriptedTransport(mutableListOf(), on0100 = "UNABLE TO CONNECT\r\r>", atrv = "12.4V\r\r>")
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(
            "n=1 t=0s v=12.4V | 0: UNABLE TO CONNECT | 5: UNABLE TO CONNECT | 4: UNABLE TO CONNECT | 3: UNABLE TO CONNECT var=V1",
            attempts().first(),
        )
        job.cancel()
    }

    @Test
    fun noSupportedPidsKeepsRawResponse() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "7F0112\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(attempts().first().contains("| 0: no supported PIDs [7F0112] |"))
        job.cancel()
    }

    @Test
    fun firstPidTimeoutEndsLoopAndSkipsVoltage() = runTest {
        val log = mutableListOf<String>()
        val src = source {
            ScriptedTransport(log, timeoutOn0100 = "timeout after 30000ms waiting for 0100")
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(
            "n=1 t=0s v=? | 0: timeout after 30000ms waiting for 0100 var=V1",
            attempts().single(),
        )
        assertEquals(1, log.count { it == "ATRV" }) // only the probe's
        job.cancel()
    }

    @Test
    fun secondAttemptCountsAndUsesVirtualTime() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), openError = IOException("connect failed")) }
        val job = launch { src.run() }
        advanceTimeBy(5_100)
        val a = attempts()
        assertEquals(2, a.size)
        assertTrue(a[1].startsWith("n=2 t=5s v=? | open:"))
        job.cancel()
    }

    @Test
    fun connectedDetailCarriesAttemptAndRestartsAfterLoss() = runTest {
        var created = 0
        val src = source {
            when (++created) {
                1 -> ScriptedTransport(mutableListOf(), on0100 = "UNABLE TO CONNECT\r\r>")
                2 -> ScriptedTransport(mutableListOf(), failAfter = 20)
                else -> ScriptedTransport(mutableListOf())
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(20_000)
        val connected = events().filter { it.event == Events.OBD_CONNECTED }.map { it.detail!! }
        assertEquals("A6 n=2 t=5s var=V1", connected[0])
        assertTrue(connected[1].startsWith("A6 n=1 t="))
        job.cancel()
    }

    @Test
    fun attemptEventPrecedesObdError() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "UNABLE TO CONNECT\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(5_000 + 10_000 + 1_000)
        val names = events().map { it.event }
        assertEquals(3, names.count { it == Events.OBD_ATTEMPT_FAILED })
        assertEquals(listOf(Events.OBD_ATTEMPT_FAILED, Events.OBD_ATTEMPT_FAILED, Events.OBD_ATTEMPT_FAILED, Events.OBD_ERROR), names)
        job.cancel()
    }

    private class MemStore(val map: MutableMap<String, String> = mutableMapOf()) : ProtocolStore {
        override fun get(address: String) = map[address]
        override fun put(address: String, protocol: String) { map[address] = protocol }
    }

    private fun TestScope.sourceWith(
        store: ProtocolStore,
        pref: String = "0",
        factory: () -> ElmTransport,
    ) = ObdSource(
        transportFactory = factory,
        clocks = FakeClocks(),
        emit = { r, _ -> records += r },
        sessionProvider = { session },
        nowMs = { currentTime },
        protocolStore = store,
        adapterAddress = "AA:BB",
        protocolPreference = pref,
        cycleDelayMs = PACE_MS,
        delayFn = {},
    )

    @Test
    fun storesProtocolFromAtdpnWithoutAutoPrefix() = runTest {
        val store = MemStore()
        val src = sourceWith(store) { ScriptedTransport(mutableListOf()) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals("6", store.get("AA:BB"))
        assertEquals(ObdState.Connected("A6"), src.state.value)
        job.cancel()
    }

    @Test
    fun usesStoredProtocolInsteadOfAuto() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore(mutableMapOf("AA:BB" to "6"))) { ScriptedTransport(log, dpn = "6") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(log.contains("ATSP6"))
        assertFalse(log.contains("ATSP0"))
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    @Test
    fun fallsBackToAutoWhenStoredProtocolFails() = runTest {
        val log = mutableListOf<String>()
        val store = MemStore(mutableMapOf("AA:BB" to "9"))
        val src = sourceWith(store) { ScriptedTransport(log, failOnSp = "ATSP9") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.indexOf("ATSP9") in 0 until log.indexOf("ATSP0"))
        assertEquals("6", store.get("AA:BB"))
        job.cancel()
    }

    @Test
    fun autoFallsBackToKwpFastWhenSearchFails() = runTest {
        val log = mutableListOf<String>()
        val store = MemStore()
        val src = sourceWith(store) { ScriptedTransport(log, failSps = setOf("ATSP0"), dpn = "5") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(ObdState.Connected("5"), src.state.value)
        assertTrue(log.indexOf("ATSP0") in 0 until log.indexOf("ATSP5"))
        assertEquals("ATKW0", log[log.indexOf("ATSP5") + 1])
        assertFalse(log.contains("ATSP4"))
        assertEquals("5", store.get("AA:BB"))
        job.cancel()
    }

    @Test
    fun autoSearchDoesNotSendAtkw0() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore()) { ScriptedTransport(log) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertFalse(log.contains("ATKW0"))
        job.cancel()
    }

    @Test
    fun manualProtocolTriesOnlyThatOne() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore(), pref = "5") { ScriptedTransport(log, dpn = "5") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertEquals(1, log.count { it.startsWith("ATSP") })
        assertEquals("ATSP5", log.first { it.startsWith("ATSP") })
        assertTrue(log.contains("ATKW0"))
        job.cancel()
    }

    @Test
    fun manualProtocolIgnoresStoredAndDoesNotFallBack() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore(mutableMapOf("AA:BB" to "6")), pref = "5") {
            ScriptedTransport(log, failSps = setOf("ATSP5"))
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(listOf("ATSP5"), log.filter { it.startsWith("ATSP") })
        val st = src.state.value as ObdState.Retrying
        assertTrue(st.error.contains("UNABLE TO CONNECT"))
        job.cancel()
    }

    @Test
    fun canProtocolDoesNotGetAtkw0() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore(), pref = "6") { ScriptedTransport(log, dpn = "6") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertFalse(log.contains("ATKW0"))
        job.cancel()
    }

    @Test
    fun storedProtocolIsTriedFirstThenAutoSequence() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore(mutableMapOf("AA:BB" to "3"))) {
            ScriptedTransport(log, failSps = setOf("ATSP3", "ATSP0", "ATSP5"), dpn = "4")
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        // stored 3 first, then 0, 5, 4 (3 not repeated)
        assertEquals(listOf("ATSP3", "ATSP0", "ATSP5", "ATSP4"), log.filter { it.startsWith("ATSP") })
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    @Test
    fun allCandidatesFailKeepsObdErrorBehaviour() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore()) { ScriptedTransport(log, on0100 = "UNABLE TO CONNECT\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(listOf("ATSP0", "ATSP5", "ATSP4", "ATSP3"), log.filter { it.startsWith("ATSP") })
        val st = src.state.value as ObdState.Retrying
        assertTrue(st.error.contains("UNABLE TO CONNECT"))
        advanceTimeBy(5_000 + 10_000 + 1_000)
        assertEquals(1, events().count { it.event == Events.OBD_ERROR })
        assertTrue(events().none { it.event == Events.OBD_CONNECTED })
        job.cancel()
    }

    @Test
    fun lastInitFailureIsRethrown() = runTest {
        // ATSP0/5/4 say UNABLE TO CONNECT, ATSP3 (last) gives a non-connection error: that one is reported
        val src = sourceWith(MemStore()) {
            object : ElmTransport {
                var sp = ""
                override suspend fun open() {}
                override suspend fun command(cmd: String, timeoutMs: Long): String {
                    if (cmd.startsWith("ATSP")) sp = cmd
                    return if (cmd == "0100") {
                        if (sp == "ATSP3") "?\r\r>" else "UNABLE TO CONNECT\r\r>"
                    } else "OK\r\r>"
                }
                override fun close() {}
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val st = src.state.value as ObdState.Retrying
        assertTrue(st.error.startsWith("init error"))
        job.cancel()
    }

    @Test
    fun ioErrorDuringFirstCandidatePropagatesWithoutFallback() = runTest {
        val log = mutableListOf<String>()
        val src = sourceWith(MemStore()) { ScriptedTransport(log, failAfter = 8, lostMessage = "gone") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(1, log.count { it == "ATZ" })
        assertTrue((src.state.value as ObdState.Retrying).error.contains("gone"))
        job.cancel()
    }

    @Test
    fun firstPidSearchGetsThirtySeconds() = runTest {
        val timeouts = mutableMapOf<String, Long>()
        val src = source { ScriptedTransport(mutableListOf(), timeouts = timeouts, dpn = "0") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(30_000L, timeouts["0100"])
        job.cancel()
    }

    @Test
    fun emptyPidSearchIsInitFailure() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Retrying)
        assertTrue(events().none { it.event == Events.OBD_CONNECTED })
        advanceTimeBy(5_000 + 10_000 + 1_000)
        assertEquals(1, events().count { it.event == Events.OBD_ERROR })
        job.cancel()
    }

    @Test
    fun busInitErrorIsInitFailure() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "BUS INIT: ...ERROR\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Retrying)
        assertTrue(events().none { it.event == Events.OBD_CONNECTED })
        job.cancel()
    }

    @Test
    fun busInitUnableToConnectIsClassified() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "BUS INIT: UNABLE TO CONNECT\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val state = src.state.value as ObdState.Retrying
        assertEquals("UNABLE TO CONNECT", state.error)
        job.cancel()
    }

    @Test
    fun dtcScanWhileConnectedEmitsDtcThenEventAndDedupes() = runTest {
        val src = source { ScriptedTransport(mutableListOf()) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        records.clear()
        src.requestDtcScan("x")
        advanceTimeBy(500)
        val relevant = records.filter { it is DtcRecord || (it is EventRecord && it.event == Events.DTC_SCAN) }
        assertEquals(2, relevant.size)
        val dtc = relevant[0] as DtcRecord
        assertEquals(listOf("P0133"), dtc.active)
        val ev = relevant[1] as EventRecord
        assertEquals("x", ev.detail)
        records.clear()
        src.requestDtcScan("x")
        advanceTimeBy(500)
        assertTrue(records.none { it is DtcRecord })
        assertTrue(events().isEmpty())
        job.cancel()
    }

    @Test
    fun dtcScanWhenNotConnectedEmitsFailureImmediately() = runTest {
        val src = source { ScriptedTransport(mutableListOf()) }
        src.requestDtcScan("x")
        val ev = events().single()
        assertEquals(Events.DTC_SCAN_FAILED, ev.event)
        assertEquals("x obd_not_connected", ev.detail)
        src.requestDtcScan("x")
        assertEquals(1, events().size)
    }

    @Test
    fun dtcScanFailingMidReadEmitsObdError() = runTest {
        val transport = ScriptedTransport(mutableListOf())
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        transport.failOn03 = true
        src.requestDtcScan("x")
        advanceTimeBy(500)
        val failed = events().filter { it.event == Events.DTC_SCAN_FAILED }
        assertEquals(listOf("x obd_error"), failed.map { it.detail })
        assertTrue(events().none { it.event == Events.DTC_SCAN })
        assertTrue(src.state.value is ObdState.Retrying)
        job.cancel()
    }

    @Test
    fun dtcScanWithElmErrorEmitsObdErrorAndKeepsLink() = runTest {
        val transport = ScriptedTransport(mutableListOf())
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val before = records.size
        transport.answer03 = "STOPPED\r\r>"
        src.requestDtcScan("x")
        advanceTimeBy(500)
        val after = records.drop(before)
        assertEquals(listOf("x obd_error"), events().filter { it.event == Events.DTC_SCAN_FAILED }.map { it.detail })
        assertTrue(events().none { it.event == Events.DTC_SCAN })
        assertTrue(after.none { it is DtcRecord })
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    @Test
    fun dtcScanWithNoDataIsAValidEmptyScan() = runTest {
        val transport = ScriptedTransport(mutableListOf())
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        transport.answer03 = "NO DATA\r\r>"
        src.requestDtcScan("x")
        advanceTimeBy(500)
        assertEquals(listOf("x"), events().filter { it.event == Events.DTC_SCAN }.map { it.detail })
        job.cancel()
    }

    @Test
    fun sharedHandledIdsAreNotAnsweredTwice() = runTest {
        val shared: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        val a = ObdSource({ ScriptedTransport(mutableListOf()) }, FakeClocks(), { r, _ -> records += r }, { session }, { currentTime }, handledScans = shared)
        val b = ObdSource({ ScriptedTransport(mutableListOf()) }, FakeClocks(), { r, _ -> records += r }, { session }, { currentTime }, handledScans = shared)
        a.requestDtcScan("x")
        b.requestDtcScan("x")
        assertEquals(1, events().count { it.event == Events.DTC_SCAN_FAILED })
    }

    private val engineOff = "41 0C 00 00\r\r>"

    private fun TestScope.connectedStopped(configure: (ScriptedTransport) -> Unit = {}): Triple<ObdSource, ScriptedTransport, kotlinx.coroutines.Job> {
        val transport = ScriptedTransport(mutableListOf())
        transport.rpmAnswer = engineOff
        configure(transport)
        val src = source { transport }
        val job = launch { src.run() }
        return Triple(src, transport, job)
    }

    private fun clearFailures() = events().filter { it.event == Events.DTC_CLEAR_FAILED }.map { it.detail }

    @Test
    fun dtcClearAcceptedRereadsThenEmitsEvent() = runTest {
        val (src, transport, job) = connectedStopped()
        advanceTimeBy(100)
        records.clear()
        src.requestDtcClear("x")
        advanceTimeBy(500)
        val relevant = records.filter { it is DtcRecord || (it is EventRecord && it.event == Events.DTC_CLEAR) }
        assertEquals(2, relevant.size)
        assertTrue(relevant[0] is DtcRecord)
        assertEquals("x", (relevant[1] as EventRecord).detail)
        assertEquals(session.id, (relevant[0] as DtcRecord).session_id)
        assertEquals(10_000L, transport.timeouts["04"])
        assertTrue(clearFailures().isEmpty())
        job.cancel()
    }

    @Test
    fun dtcClearNegativeResponseIsRejected() = runTest {
        val (src, _, job) = connectedStopped { it.answer04 = "7F 04 22\r\r>" }
        advanceTimeBy(100)
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x rejected"), clearFailures())
        assertTrue(events().none { it.event == Events.DTC_CLEAR })
        job.cancel()
    }

    @Test
    fun dtcClearElmErrorIsRejected() = runTest {
        val (src, _, job) = connectedStopped { it.answer04 = "?\r\r>" }
        advanceTimeBy(100)
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x rejected"), clearFailures())
        assertTrue(events().none { it.event == Events.DTC_CLEAR })
        job.cancel()
    }

    @Test
    fun dtcClearWithEngineRunningNeverSendsMode04() = runTest {
        val log = mutableListOf<String>()
        val transport = ScriptedTransport(log)
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x engine_running"), clearFailures())
        assertFalse("04" in log)
        assertTrue(events().none { it.event == Events.DTC_CLEAR })
        job.cancel()
    }

    @Test
    fun dtcClearWhenNotConnectedEmitsFailureImmediately() = runTest {
        val src = source { ScriptedTransport(mutableListOf()) }
        src.requestDtcClear("x")
        assertEquals(listOf("x obd_not_connected"), clearFailures())
        src.requestDtcClear("x")
        assertEquals(1, events().size)
    }

    @Test
    fun dtcClearLinkFailureEmitsObdErrorAndDropsLink() = runTest {
        val (src, transport, job) = connectedStopped()
        advanceTimeBy(100)
        transport.failOn04 = true
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x obd_error"), clearFailures())
        assertTrue(src.state.value is ObdState.Retrying)
        job.cancel()
    }

    @Test
    fun dtcClearRereadErrorStillEmitsEventWithoutDtcRecord() = runTest {
        val (src, transport, job) = connectedStopped()
        advanceTimeBy(100)
        records.clear()
        transport.answer03 = "STOPPED\r\r>"
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x"), events().filter { it.event == Events.DTC_CLEAR }.map { it.detail })
        assertTrue(records.none { it is DtcRecord })
        job.cancel()
    }

    @Test
    fun dtcClearSameIdTwiceIsHandledOnce() = runTest {
        val (src, _, job) = connectedStopped()
        advanceTimeBy(100)
        records.clear()
        src.requestDtcClear("x")
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(1, events().count { it.event == Events.DTC_CLEAR })
        job.cancel()
    }

    @Test
    fun clearAndScanWithDifferentIdsAreBothHandled() = runTest {
        val (src, _, job) = connectedStopped()
        advanceTimeBy(100)
        records.clear()
        src.requestDtcClear("c")
        src.requestDtcScan("s")
        advanceTimeBy(500)
        assertEquals(listOf("c"), events().filter { it.event == Events.DTC_CLEAR }.map { it.detail })
        assertEquals(listOf("s"), events().filter { it.event == Events.DTC_SCAN }.map { it.detail })
        job.cancel()
    }

    @Test
    fun dtcClearReadsRpmFreshAndRefusesWhenRunning() = runTest {
        val log = mutableListOf<String>()
        val transport = ScriptedTransport(log)
        transport.rpmAnswer = engineOff
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        transport.rpmAnswer = "41 0C 0C 80\r\r>" // started after the last poll sample
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x engine_running"), clearFailures())
        assertFalse("04" in log)
        job.cancel()
    }

    @Test
    fun dtcClearWithoutRpmValueIsObdErrorAndNeverSends04() = runTest {
        val log = mutableListOf<String>()
        val transport = ScriptedTransport(log)
        transport.rpmAnswer = "NO DATA\r\r>"
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertEquals(listOf("x obd_error"), clearFailures())
        assertFalse("04" in log)
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    @Test
    fun dtcClearWithRpmZeroSends04() = runTest {
        val log = mutableListOf<String>()
        val transport = ScriptedTransport(log)
        transport.rpmAnswer = engineOff
        val src = source { transport }
        val job = launch { src.run() }
        advanceTimeBy(100)
        src.requestDtcClear("x")
        advanceTimeBy(500)
        assertTrue("04" in log)
        assertEquals(1, events().count { it.event == Events.DTC_CLEAR })
        job.cancel()
    }

    @Test
    fun queuedClearIsFailedWhenLinkDropsBeforeItRuns() = runTest {
        val (src, transport, job) = connectedStopped()
        advanceTimeBy(100)
        transport.failOn04 = true
        src.requestDtcClear("a")
        src.requestDtcClear("b")
        advanceTimeBy(500)
        assertEquals(listOf("a obd_error", "b obd_not_connected"), clearFailures())
        job.cancel()
    }

    @Test
    fun eventDetailTruncatedTo200() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), failAfter = 20, lostMessage = "x".repeat(500)) }
        val job = launch { src.run() }
        advanceTimeBy(500)
        val lost = events().first { it.event == Events.OBD_LOST }
        assertEquals(200, lost.detail!!.length)
        job.cancel()
    }

    // ---- probe, variants and trace (app 0.1.7) ----

    private fun TestScope.prefSource(pref: String, factory: () -> ElmTransport) = sourceWith(MemStore(), pref, factory)

    @Test
    fun probeRunsBeforeAtz() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log, dpn = "0") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(listOf("ATI", "AT@1", "ATDP", "ATDPN", "ATRV", "ATPPS", "ATZ"), log.take(7))
        job.cancel()
    }

    @Test
    fun probeUsesTwoSecondTimeout() = runTest {
        val timeouts = mutableMapOf<String, Long>()
        val src = source { ScriptedTransport(mutableListOf(), timeouts = timeouts) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertEquals(2_000L, timeouts["ATI"])
        assertEquals(2_000L, timeouts["ATPPS"])
        job.cancel()
    }

    @Test
    fun atppsOnlyOnFirstAttempt() = runTest {
        val logs = mutableListOf<MutableList<String>>()
        val src = source {
            val l = mutableListOf<String>()
            logs += l
            ScriptedTransport(l, on0100 = "UNABLE TO CONNECT\r\r>")
        }
        val job = launch { src.run() }
        advanceTimeBy(5_100)
        assertTrue(logs.size >= 2)
        assertTrue(logs[0].contains("ATPPS"))
        assertFalse(logs[1].contains("ATPPS"))
        job.cancel()
    }

    @Test
    fun probe0100WhenProtocolDetermined() = runTest {
        for ((dpn, expected) in listOf("A5" to true, "5" to true, "0" to false, "A0" to false, "ATDPN\rA0" to false, "ATDPN\r5" to true)) {
            val log = mutableListOf<String>()
            val src = source { ScriptedTransport(log, dpn = dpn, failAfter = 9) }
            val job = launch { src.run() }
            advanceTimeBy(100)
            assertEquals("dpn=$dpn", expected, log.take(7).contains("0100"))
            job.cancel()
        }
    }

    @Test
    fun atppsIsSharedAcrossInstances() = runTest {
        val flag = java.util.concurrent.atomic.AtomicBoolean(false)
        val logs = mutableListOf<MutableList<String>>()
        repeat(2) {
            val l = mutableListOf<String>()
            logs += l
            val src = ObdSource(
                transportFactory = { ScriptedTransport(l) },
                clocks = FakeClocks(),
                emit = { r, _ -> records += r },
                sessionProvider = { session },
                nowMs = { currentTime },
                delayFn = {},
                probeOnce = flag,
            )
            val job = launch { src.run() }
            advanceTimeBy(100)
            job.cancel()
        }
        assertTrue(logs[0].contains("ATPPS"))
        assertFalse(logs[1].contains("ATPPS"))
    }

    @Test
    fun probeTimeoutReopensAndStillRunsVariant() = runTest {
        val log = mutableListOf<String>()
        val src = prefSource("5") { ScriptedTransport(log, dpn = "5", timeoutOnceOn = "0100") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.contains("ATZ"))
        assertTrue(log.indexOf("ATSP5") > log.indexOf("ATDPN"))
        val first = traces().first()
        assertTrue(first.contains("result=ok"))
        assertEquals(2, first.lines().count { it.contains("> open |") })
        assertTrue(first.contains("probe failed"))
        job.cancel()
    }

    @Test
    fun probeTimeoutWithFailingReopenFailsTheAttemptTraced() = runTest {
        var opens = 0
        val src = source {
            object : ElmTransport {
                val inner = ScriptedTransport(mutableListOf(), dpn = "5", timeoutOnceOn = "0100")
                override suspend fun open() { if (opens++ > 0) throw IOException("reopen refused"); inner.open() }
                override suspend fun command(cmd: String, timeoutMs: Long) = inner.command(cmd, timeoutMs)
                override fun close() = inner.close()
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(attempts().first().contains("open: reopen refused"))
        assertTrue(traces().first().contains("result=fail"))
        job.cancel()
    }

    private fun TestScope.atfiQuestionSource(sid: String, log: MutableList<String>) = ObdSource(
        transportFactory = {
            object : ElmTransport {
                val inner = ScriptedTransport(log, dpn = "5")
                override suspend fun open() = inner.open()
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    if (cmd == "ATFI") "?\r\r>" else inner.command(cmd, timeoutMs)
                override fun close() = inner.close()
            }
        },
        clocks = FakeClocks(),
        emit = { r, _ -> records += r },
        sessionProvider = { Session(sid) },
        nowMs = { currentTime },
        protocolPreference = "5",
        delayFn = {},
    )

    @Test
    fun atfiQuestionMarkDoesNotCountTowardsObdError() = runTest {
        val sid = (1..500).map { "q$it" }.first { variantFor(it, 1) == InitVariant.V2 }
        val src = atfiQuestionSource(sid, mutableListOf())
        val job = launch { src.run() }
        advanceTimeBy(5_000 + 10_000 + 1_000)
        assertEquals(0, attempts().size)
        assertEquals(0, events().count { it.event == Events.OBD_ERROR })
        job.cancel()
    }

    @Test
    fun atfiUnsupportedContinuesToConnect() = runTest {
        val sid = (1..500).map { "q$it" }.first { variantFor(it, 1) == InitVariant.V2 }
        val log = mutableListOf<String>()
        val src = atfiQuestionSource(sid, log)
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.indexOf("0100") > log.indexOf("ATFI") || log.lastIndexOf("0100") > log.indexOf("ATSP5"))
        assertTrue(traces().first().contains("ATFI unsupported"))
        job.cancel()
    }

    @Test
    fun probeReconnectWaitsOneSecondBetweenCloseAndOpen() = runTest {
        val order = mutableListOf<String>()
        val src = ObdSource(
            transportFactory = {
                object : ElmTransport {
                    val inner = ScriptedTransport(mutableListOf(), dpn = "5", timeoutOnceOn = "0100")
                    override suspend fun open() { order += "open"; inner.open() }
                    override suspend fun command(cmd: String, timeoutMs: Long) = inner.command(cmd, timeoutMs)
                    override fun close() { order += "close"; inner.close() }
                }
            },
            clocks = FakeClocks(),
            emit = { r, _ -> records += r },
            sessionProvider = { session },
            nowMs = { currentTime },
            protocolPreference = "5",
            delayFn = { order += "delay$it" },
        )
        val job = launch { src.run() }
        advanceTimeBy(100)
        val i = order.indexOf("close")
        assertEquals(listOf("close", "delay1000", "open"), order.subList(i, i + 3))
        job.cancel()
    }

    @Test
    fun lostTraceIsTruncatedInTheMiddleKeepingTheError() = runTest {
        val src = source {
            object : ElmTransport {
                val inner = ScriptedTransport(mutableListOf(), failAfter = 30, lostMessage = "link lost")
                override suspend fun open() = inner.open()
                override suspend fun command(cmd: String, timeoutMs: Long) =
                    inner.command(cmd, timeoutMs).replace("\r\r>", "Y".repeat(700) + "\r\r>")
                override fun close() = inner.close()
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(500)
        val trace = traces().last()
        assertTrue(trace.length <= 4000)
        assertEquals("lost", trace.lineSequence().first())
        assertTrue(trace.contains("líneas omitidas"))
        assertTrue(trace.lines().last().contains("ERR link lost"))
        job.cancel()
    }

    @Test
    fun probeFailureDoesNotAbortAttempt() = runTest {
        val log = mutableListOf<String>()
        val src = source {
            object : ElmTransport {
                val inner = ScriptedTransport(log)
                override suspend fun open() = inner.open()
                override suspend fun command(cmd: String, timeoutMs: Long): String {
                    if (cmd == "ATI" || cmd == "ATPPS") throw IOException("probe timeout")
                    return inner.command(cmd, timeoutMs)
                }
                override fun close() = inner.close()
            }
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.contains("ATZ"))
        job.cancel()
    }

    @Test
    fun traceEmittedForFailedAndSuccessfulAttempts() = runTest {
        var n = 0
        val src = source { if (n++ == 0) ScriptedTransport(mutableListOf(), on0100 = "UNABLE TO CONNECT\r\r>") else ScriptedTransport(mutableListOf()) }
        val job = launch { src.run() }
        advanceTimeBy(5_100)
        val t = traces()
        assertTrue(t[0].lineSequence().first().let { it.startsWith("attempt n=1 variant=V1 result=fail session_age=0s") })
        assertTrue(t[1].lineSequence().first().let { it.startsWith("attempt n=2 variant=V1 result=ok session_age=5s") })
        assertTrue(t[0].contains("> ATZ"))
        assertTrue(t[0].length <= 4000)
        job.cancel()
    }

    @Test
    fun gluedDataIsFlaggedInTraceHeader() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "BUS INIT: ...OK41 00 18 38 80 01\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(traces().first().lineSequence().first().contains("glued=1"))
        job.cancel()
    }

    @Test
    fun attemptEventsCarryVariant() = runTest {
        var n = 0
        val src = prefSource("5") { if (n++ == 0) ScriptedTransport(mutableListOf(), dpn = "5", on0100 = "UNABLE TO CONNECT\r\r>") else ScriptedTransport(mutableListOf(), dpn = "5") }
        val job = launch { src.run() }
        advanceTimeBy(5_100)
        val v1 = variantFor("s1", 1)
        val v2 = variantFor("s1", 2)
        assertTrue(attempts().first().endsWith(" var=$v1"))
        assertTrue(events().first { it.event == Events.OBD_CONNECTED }.detail!!.endsWith(" var=$v2"))
        assertTrue(traces()[0].startsWith("attempt n=1 variant=$v1"))
        job.cancel()
    }

    @Test
    fun longAttemptDetailKeepsVariantWithin200() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), on0100 = "7F0112".repeat(30) + "\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        val d = attempts().first()
        assertEquals(200, d.length)
        assertTrue(d.endsWith(" var=V1"))
        job.cancel()
    }

    @Test
    fun lostEmitsTraceBeforeObdLost() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), failAfter = 30, lostMessage = "link lost") }
        val job = launch { src.run() }
        advanceTimeBy(500)
        val all = records.filterIsInstance<EventRecord>().map { it.event }
        val lostIdx = all.indexOf(Events.OBD_LOST)
        assertEquals(Events.OBD_TRACE, all[lostIdx - 1])
        val trace = traces().last()
        assertEquals("lost", trace.lineSequence().first())
        assertTrue(trace.lines().size - 1 <= 20)
        assertTrue(trace.contains("ERR link lost"))
        job.cancel()
    }

    @Test
    fun variantV5SendsPhysicalHeaderAfterFastInit() = runTest {
        val sid = (1..200).map { "sess$it" }.first { variantFor(it, 1) == InitVariant.V5 }
        val log = mutableListOf<String>()
        val src = ObdSource(
            transportFactory = { ScriptedTransport(log, dpn = "5") },
            clocks = FakeClocks(),
            emit = { r, _ -> records += r },
            sessionProvider = { Session(sid) },
            nowMs = { currentTime },
            protocolPreference = "5",
            delayFn = {},
        )
        val job = launch { src.run() }
        advanceTimeBy(100)
        val fi = log.indexOf("ATFI")
        assertTrue(fi > 0)
        assertEquals("ATSH 81 10 F1", log[fi + 1])
        assertEquals("0100", log[fi + 2])
        job.cancel()
    }

    @Test
    fun atfiErrorFailsTheAttempt() = runTest {
        val sid = (1..200).map { "sess$it" }.first { variantFor(it, 1) == InitVariant.V2 }
        val log = mutableListOf<String>()
        val src = ObdSource(
            transportFactory = {
                object : ElmTransport {
                    val inner = ScriptedTransport(log, dpn = "5")
                    override suspend fun open() = inner.open()
                    override suspend fun command(cmd: String, timeoutMs: Long) =
                        if (cmd == "ATFI") "BUS INIT: ...ERROR\r\r>" else inner.command(cmd, timeoutMs)
                    override fun close() = inner.close()
                }
            },
            clocks = FakeClocks(),
            emit = { r, _ -> records += r },
            sessionProvider = { Session(sid) },
            nowMs = { currentTime },
            protocolPreference = "5",
            delayFn = {},
        )
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(attempts().first().contains("5: BUS INIT ERROR"))
        assertTrue(traces().first().contains("result=fail"))
        job.cancel()
    }

    @Test
    fun protocol5InitWithGluedBusInitWithoutOkConnects() = runTest {
        val src = prefSource("5") { ScriptedTransport(mutableListOf(), dpn = "0", on0100 = "BUS INIT:4100983B4011\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        job.cancel()
    }

    // ---- reuse of the live session found by the probe ----

    private val RESETS = setOf("ATZ", "ATWS", "ATFI")
    private fun hasReset(log: List<String>) = log.any { it in RESETS || it.startsWith("ATSP") }

    @Test
    fun liveSessionIsAdoptedWithoutResetting() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log, dpn = "A5", deadProbe = false, on0100 = "4100983B4011\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertFalse(log.toString(), hasReset(log))
        val probe0100 = log.indexOf("0100")
        assertEquals(listOf("ATE0", "ATL0", "ATS0", "ATH0", "0100"), log.subList(probe0100 + 1, probe0100 + 6))
        assertTrue(events().single().detail!!.contains(" live "))
        assertTrue(traces().first().contains("reusing live session"))
        job.cancel()
    }

    @Test
    fun liveSessionWithHeadersIsAdoptedAfterAth0() = runTest {
        val log = mutableListOf<String>()
        val src = source {
            ScriptedTransport(log, dpn = "A5", deadProbe = false, seq0100 = listOf("86F1104100983B4011EC\r\n\r\n>"), on0100 = "4100983B4011\r\r>")
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertFalse(log.toString(), hasReset(log))
        job.cancel()
    }

    @Test
    fun deadProbeGoesThroughNormalInit() = runTest {
        val log = mutableListOf<String>()
        val src = source { ScriptedTransport(log, dpn = "A5", deadProbe = false, seq0100 = listOf("BUS INIT:UNABLE TO CONNECT\r>")) }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.contains("ATZ"))
        assertFalse(events().single().detail!!.contains(" live "))
        job.cancel()
    }

    @Test
    fun failedAdoptionFallsBackToNormalInit() = runTest {
        val log = mutableListOf<String>()
        val src = source {
            ScriptedTransport(log, dpn = "A5", deadProbe = false, seq0100 = listOf("4100983B4011\r\r>", "BUS INIT:UNABLE TO CONNECT\r>"))
        }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertTrue(log.contains("ATZ"))
        job.cancel()
    }

    @Test
    fun failedAdoptionIsReportedInAttemptDetail() = runTest {
        val src = source { ScriptedTransport(mutableListOf(), dpn = "A5", deadProbe = false, seq0100 = listOf("4100983B4011\r\r>"), on0100 = "BUS INIT:UNABLE TO CONNECT\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(events().first { it.event == Events.OBD_ATTEMPT_FAILED }.detail!!.contains("live: UNABLE TO CONNECT"))
        job.cancel()
    }

    @Test
    fun manualPreferenceDifferentFromLiveProtocolDoesNotAdopt() = runTest {
        val log = mutableListOf<String>()
        val src = prefSource("4") { ScriptedTransport(log, dpn = "A5", deadProbe = false, on0100 = "4100983B4011\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(log.contains("ATZ"))
        assertTrue(log.contains("ATSP4"))
        job.cancel()
    }

    @Test
    fun manualPreferenceEqualToLiveProtocolAdopts() = runTest {
        val log = mutableListOf<String>()
        val src = prefSource("5") { ScriptedTransport(log, dpn = "A5", deadProbe = false, on0100 = "4100983B4011\r\r>") }
        val job = launch { src.run() }
        advanceTimeBy(100)
        assertTrue(src.state.value is ObdState.Connected)
        assertFalse(log.toString(), hasReset(log))
        job.cancel()
    }
}
