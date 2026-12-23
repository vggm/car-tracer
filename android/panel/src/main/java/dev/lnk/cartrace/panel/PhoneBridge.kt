package dev.lnk.cartrace.panel

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions

/**
 * Gives the panel page the phone's position through a message port that only the panel's
 * origin receives. The position is not stored, logged or sent anywhere else.
 * Must be created before the activity starts (it registers the permission request).
 */
class PhoneBridge(private val activity: ComponentActivity) : LocationListener, SensorEventListener {
    private val locations = activity.getSystemService(LocationManager::class.java)
    private val sensors = activity.getSystemService(SensorManager::class.java)

    private var port: WebMessagePort? = null
    private var wanted = false // the page is showing the location view
    private var resumed = false
    private var refused = false

    private var location: Location? = null
    private var heading: Double? = null
    private var lastPush = 0L

    private val permissionRequest = activity.registerForActivityResult(RequestMultiplePermissions()) { result ->
        refused = result.isNotEmpty() && result.values.none { it }
        apply()
    }

    /** Hands a new port to the loaded page; the WebView drops it unless the page is on [panelUrl]'s origin. */
    fun connect(webView: WebView, panelUrl: String) {
        if (port != null) return
        val origin = PanelLinks.originOf(panelUrl) ?: return
        val (ours, theirs) = webView.createWebMessageChannel()
        ours.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) {
                if (source === port) onPageMessage(message.data)
            }
        })
        port = ours
        webView.postWebMessage(WebMessage(PhoneMessages.MARKER, arrayOf(theirs)), Uri.parse(origin))
    }

    /** The page is going away. */
    fun disconnect() {
        wanted = false
        stop()
        port?.close()
        port = null
    }

    fun resume() {
        resumed = true
        apply()
    }

    fun pause() {
        resumed = false
        stop()
    }

    private fun onPageMessage(message: String?) {
        when (message) {
            "start" -> {
                wanted = true
                apply()
            }
            "ask" -> {
                wanted = true
                permissionRequest.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
            "stop" -> {
                wanted = false
                stop()
            }
            "settings" -> activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null),
                )
            )
        }
    }

    private fun granted(permission: String) =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun send(message: String) {
        port?.postMessage(WebMessage(message))
    }

    private fun sendState(enabled: Boolean) {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val granted = granted(fine) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val saidNo = refused || activity.shouldShowRequestPermissionRationale(fine)
        send(PhoneMessages.permission(granted, saidNo, enabled))
    }

    /** Reports the permission state and runs the sensors only while wanted and in the foreground. */
    @SuppressLint("MissingPermission")
    private fun apply() {
        stop()
        if (!wanted || !resumed) return
        sendState(locations.isLocationEnabled)
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!fine && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return
        val provider = when {
            LocationManager.FUSED_PROVIDER in locations.allProviders -> LocationManager.FUSED_PROVIDER
            fine -> LocationManager.GPS_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        if (provider !in locations.allProviders) return
        val request = LocationRequest.Builder(1_000L).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        locations.requestLocationUpdates(provider, request, activity.mainExecutor, this)
        sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun stop() {
        locations.removeUpdates(this)
        sensors.unregisterListener(this)
        location = null
        heading = null
    }

    private fun push() {
        val fix = location ?: return
        lastPush = SystemClock.elapsedRealtime()
        send(PhoneMessages.position(fix.latitude, fix.longitude, fix.accuracy.toDouble(), heading))
    }

    override fun onLocationChanged(location: Location) {
        if (!location.hasAccuracy()) return
        this.location = location
        push()
    }

    override fun onProviderEnabled(provider: String) = sendState(true)

    override fun onProviderDisabled(provider: String) = sendState(false)

    override fun onSensorChanged(event: SensorEvent) {
        val fix = location ?: return
        val matrix = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        // "Forward" is the top of the screen as the user holds it.
        val (x, y) = when (activity.display?.rotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        val screen = FloatArray(9)
        SensorManager.remapCoordinateSystem(matrix, x, y, screen)
        val azimuth = SensorManager.getOrientation(screen, FloatArray(3))[0]
        val declination = GeomagneticField(
            fix.latitude.toFloat(), fix.longitude.toFloat(), fix.altitude.toFloat(), System.currentTimeMillis()
        ).declination
        heading = PhoneMessages.heading(azimuth, declination)
        if (SystemClock.elapsedRealtime() - lastPush >= HEADING_INTERVAL_MS) push()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private companion object {
        const val HEADING_INTERVAL_MS = 200L
    }
}
