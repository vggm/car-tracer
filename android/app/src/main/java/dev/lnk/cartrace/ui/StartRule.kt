package dev.lnk.cartrace.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.ui.theme.Tone
import kotlinx.coroutines.delay

/** Screens of the rail, in rail order. */
enum class Screen { LIVE, DTC, STATUS, SETTINGS }

/**
 * Owner's rule: the app opens on Estado and moves to En marcha by itself once everything is green,
 * once per session. Green must hold for a second, unless it already was when the app opened.
 */
class StartRule(var session: Long? = null, var armed: Boolean = true, var opened: Boolean = false) {
    private var greenSince: Long? = null

    /** The screen to show, given the one on screen. */
    fun next(screen: Screen, sessionStart: Long?, green: Boolean, nowMs: Long): Screen {
        var shown = screen
        val opening = !opened
        opened = true
        if (sessionStart != null && sessionStart != session) {
            if (session != null) {
                // Whoever is reading faults or changing settings is left alone.
                armed = screen == Screen.LIVE || screen == Screen.STATUS
                if (armed) shown = Screen.STATUS
                greenSince = null
            }
            session = sessionStart
        }
        if (!green) {
            greenSince = null
            return shown
        }
        val since = greenSince ?: nowMs.also { greenSince = it }
        if (armed && shown == Screen.STATUS && (opening || nowMs - since >= HOLD_MS)) {
            armed = false
            return Screen.LIVE
        }
        return shown
    }

    /** The user chose a screen: no more automatic moves this session. */
    fun cancel() {
        armed = false
    }

    companion object {
        const val HOLD_MS = 1_000L
        val Saver = listSaver<StartRule, Any?>(
            save = { listOf(it.session, it.armed, it.opened) },
            restore = { StartRule(it[0] as Long?, it[1] as Boolean, it[2] as Boolean) },
        )
    }
}

/** Elapsed-realtime clock refreshed every second, for freshness checks. */
@Composable
internal fun rememberElapsedNow(): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    return now
}

/** Feeds [rule] with the health of the app and applies what it decides. */
@Composable
internal fun StartScreenEffect(rule: StartRule, screen: () -> Screen, show: (Screen) -> Unit) {
    val running by Status.serviceRunning.collectAsStateWithLifecycle()
    val obd by Status.obd.collectAsStateWithLifecycle()
    val fix by Status.lastFix.collectAsStateWithLifecycle()
    val fixElapsed by Status.lastFixElapsedMs.collectAsStateWithLifecycle()
    val upload by Status.lastUpload.collectAsStateWithLifecycle()
    val session by Status.sessionStart.collectAsStateWithLifecycle()
    val now = rememberElapsedNow()
    val fixAge = fixElapsed?.let { now - it }
    val green = StatusText.health(running, fix?.utcMs, fixAge, obd, upload?.second).overall == Tone.OK

    LaunchedEffect(green, session?.second) {
        show(rule.next(screen(), session?.second, green, SystemClock.elapsedRealtime()))
        if (green) {
            delay(StartRule.HOLD_MS + 50)
            show(rule.next(screen(), session?.second, green, SystemClock.elapsedRealtime()))
        }
    }
}
