package dev.lnk.cartrace.service

import android.app.Application
import android.bluetooth.BluetoothManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.ui.Permissions
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakeListenerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val controller = Robolectric.buildService(WakeListener::class.java)
    private val listener get() = controller.get()
    private val adapter get() = app.getSystemService(BluetoothManager::class.java).adapter
    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @Before fun init() {
        Status.reset()
        shadowOf(app).grantPermissions(Permissions.FINE_LOCATION, Permissions.BACKGROUND_LOCATION, Permissions.BLUETOOTH_CONNECT)
        shadowOf(adapter).setEnabled(false)
        controller.create()
    }

    @After fun finish() {
        controller.destroy()
        Status.reset()
    }

    @Test fun delayedBluetoothStartsOnceAndPreservesOriginalDiagnosticTime() {
        listener.onListenerConnected()
        advance(4)
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(adapter).setEnabled(true)
        advance(2)
        assertEquals("listener.bt_on", shadowOf(app).nextStartedService?.action)
        advance(35)
        assertNull(shadowOf(app).nextStartedService)
        val items = PrefsPendingDiagStore(app).drain()
        assertTrue(items.any { it.first == "autostart.waiting" && it.second.startsWith("at_ms=") })
        assertTrue(items.any { it.first == "autostart.requested" })
        assertFalse(items.any { it.second.contains("started") })
    }

    @Test fun permissionLossDuringWaitCancelsTheRequest() {
        listener.onListenerConnected()
        shadowOf(app).denyPermissions(Permissions.BACKGROUND_LOCATION)
        advance(40)
        assertNull(shadowOf(app).nextStartedService)
        val items = PrefsPendingDiagStore(app).drain()
        assertTrue(items.any { it.second.contains("missing_permissions") })
        assertFalse(items.any { it.first == "autostart.requested" })
    }

    @Test fun reconnectReplacesOldTimer() {
        listener.onListenerConnected()
        advance(10)
        listener.onListenerConnected()
        advance(20)
        assertNull(shadowOf(app).nextStartedService)
        advance(10)
        assertEquals("listener.timeout", shadowOf(app).nextStartedService?.action)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun disconnectCancelsFallback() {
        listener.onListenerConnected()
        listener.onListenerDisconnected()
        advance(40)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun manualStartDuringWaitPreventsDuplicateRequest() {
        listener.onListenerConnected()
        Status.setServiceRunning(true)
        advance(40)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun noBluetoothDoesNotBlockGpsForever() {
        listener.onListenerConnected()
        advance(29)
        assertNull(shadowOf(app).nextStartedService)
        advance(1)
        assertEquals("listener.timeout", shadowOf(app).nextStartedService?.action)
    }
}
