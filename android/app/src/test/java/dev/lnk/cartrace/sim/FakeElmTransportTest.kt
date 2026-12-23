package dev.lnk.cartrace.sim

import dev.lnk.cartrace.obd.ElmParser
import kotlinx.coroutines.test.runTest
import dev.lnk.cartrace.contract.Events
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.Record
import dev.lnk.cartrace.core.FakeClocks
import dev.lnk.cartrace.core.Session
import dev.lnk.cartrace.dtc.DtcOutcome
import dev.lnk.cartrace.dtc.DtcState
import dev.lnk.cartrace.obd.InitVariant
import dev.lnk.cartrace.obd.ObdSource
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.obd.Pid
import dev.lnk.cartrace.obd.variantFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class FakeElmTransportTest {
    @Test
    fun everyKwpVariantConnectsThroughObdSource() = runTest {
        for (v in InitVariant.entries) {
            val sid = (1..500).map { "f$it" }.first { variantFor(it, 1) == v }
            val records = mutableListOf<Record>()
            val src = ObdSource(
                transportFactory = { FakeElmTransport(nowMs = { currentTime }) },
                clocks = FakeClocks(),
                emit = { r, _ -> records += r },
                sessionProvider = { Session(sid) },
                nowMs = { currentTime },
                protocolPreference = "5",
                delayFn = {},
            )
            val job = launch { src.run() }
            advanceTimeBy(200)
            assertTrue("variant $v", src.state.value is ObdState.Connected)
            val connected = records.filterIsInstance<EventRecord>().first { it.event == Events.OBD_CONNECTED }
            assertTrue(connected.detail!!.endsWith(" var=$v"))
            job.cancel()
        }
    }

    @Test
    fun advertisesAndAnswersMaf() = runTest {
        val t = FakeElmTransport(nowMs = { 0L })
        t.open()
        assertTrue("0110" in ElmParser.supportedPids(listOf(t.command("0100"))))
        assertTrue(ElmParser.value(Pid.MAF, t.command("0110"))!! > 0)
    }

    @Test
    fun answersTheFiveCodesUntilTheyAreCleared() = runTest {
        val t = FakeElmTransport(nowMs = { 0L })
        t.open()
        val five = listOf("P0401", "P0409", "P0490", "P1162", "P1351")
        assertEquals(five, ElmParser.dtcs(t.command("03"), '3'))
        assertEquals(five, ElmParser.dtcs(t.command("07"), '7'))
        assertTrue(t.command("04").startsWith("44"))
        assertEquals(emptyList<String>(), ElmParser.dtcs(t.command("03"), '3'))
        assertEquals(emptyList<String>(), ElmParser.dtcs(t.command("07"), '7'))
    }

    @Test
    fun theEngineIsOffForTheFirstHalfMinute() = runTest {
        var now = 0L
        val t = FakeElmTransport(nowMs = { now })
        t.open()
        now = 29_999L
        assertEquals(0.0, ElmParser.value(Pid.RPM, t.command("010C"))!!, 0.0)
        assertEquals(0.0, ElmParser.value(Pid.SPEED, t.command("010D"))!!, 0.0)
        now = 30_000L
        assertTrue(ElmParser.value(Pid.RPM, t.command("010C"))!! > 0)
        assertTrue(ElmParser.value(Pid.SPEED, t.command("010D"))!! > 0)
    }

    @Test
    fun aTabletClearWorksWithTheEngineOffAndIsRefusedOnceItRuns() = runTest {
        for ((askAtMs, expected) in listOf(1_000L to DtcOutcome.CLEARED, 40_000L to DtcOutcome.ENGINE_RUNNING)) {
            var state = DtcState()
            val start = currentTime
            val src = ObdSource(
                transportFactory = { FakeElmTransport(nowMs = { currentTime }) },
                clocks = FakeClocks(),
                emit = { r, _ -> state = state.onRecord(r, currentTime) },
                sessionProvider = { Session("s") },
                nowMs = { currentTime },
                cycleDelayMs = 100,
                delayFn = {},
            )
            val job = launch { src.run() }
            advanceTimeBy(askAtMs)
            assertEquals(5, state.reading!!.active.size)
            state = state.requested("local", clear = true, nowMs = currentTime - start)
            src.requestDtcClear("local")
            advanceTimeBy(1_000)
            assertEquals(expected, state.result(currentTime - start))
            job.cancel()
        }
    }

    @Test
    fun toleratesTheResponseCountSuffix() = runTest {
        val t = FakeElmTransport(nowMs = { 0L })
        t.open()
        assertEquals(t.command("010C"), t.command("010C1"))
        assertEquals(t.command("0110"), t.command("01101"))
    }

    @Test
    fun voltageIsLocaleIndependent() = runTest {
        val old = Locale.getDefault()
        Locale.setDefault(Locale("es", "ES"))
        try {
            val t = FakeElmTransport(nowMs = { 0L })
            t.open()
            val v = ElmParser.voltage(t.command("ATRV"))
            assertEquals(13.6, v!!, 0.3)
        } finally {
            Locale.setDefault(old)
        }
    }
}
