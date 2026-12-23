package dev.lnk.cartrace.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@ExperimentalCoroutinesApi
class ControlsTest {
    @Test fun commandsReachCollectors() = runTest {
        val got = mutableListOf<Controls.Command>()
        val job = backgroundScope.launch { Controls.commands.collect { got += it } }
        runCurrent()
        Controls.reconnectObd()
        Controls.retryUpload()
        runCurrent()
        assertEquals(listOf(Controls.Command.RECONNECT_OBD, Controls.Command.RETRY_UPLOAD), got)
        job.cancel()
    }

    @Test fun faultCodeRequestsCarryTheirId() = runTest {
        val got = mutableListOf<Controls.Command>()
        val job = backgroundScope.launch { Controls.commands.collect { got += it } }
        runCurrent()
        Controls.readDtc("a")
        Controls.clearDtc("b")
        runCurrent()
        assertEquals(listOf(Controls.Command.ReadDtc("a"), Controls.Command.ClearDtc("b")), got)
        job.cancel()
    }
}
