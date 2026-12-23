package dev.lnk.cartrace.ui

import android.app.NotificationManager
import android.content.ComponentName
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import dev.lnk.cartrace.R
import dev.lnk.cartrace.ui.theme.Palette
import dev.lnk.cartrace.ui.theme.Tone
import dev.lnk.cartrace.ui.theme.color
import dev.lnk.cartrace.ui.theme.container
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.service.Controls
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.service.WakeListener
import kotlinx.coroutines.delay

@Composable
fun StatusScreen() {
    val running by Status.serviceRunning.collectAsStateWithLifecycle()
    val obd by Status.obd.collectAsStateWithLifecycle()
    val fix by Status.lastFix.collectAsStateWithLifecycle()
    val fixElapsed by Status.lastFixElapsedMs.collectAsStateWithLifecycle()
    val queue by Status.queueSize.collectAsStateWithLifecycle()
    val upload by Status.lastUpload.collectAsStateWithLifecycle()
    val dropped by Status.dropped.collectAsStateWithLifecycle()
    val sessionStart by Status.sessionStart.collectAsStateWithLifecycle()
    val bootCount by Status.bootCount.collectAsStateWithLifecycle()
    val errors by Status.errors.collectAsStateWithLifecycle()
    val liveObd by Status.liveObd.collectAsStateWithLifecycle()
    val obdLog by Status.obdLog.collectAsStateWithLifecycle()
    val nextUploadAt by Status.nextUploadAtMs.collectAsStateWithLifecycle()
    var showTech by remember { mutableStateOf(false) }

    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    val listenerComponent = remember { ComponentName(ctx, WakeListener::class.java) }
    val notificationManager = remember { ctx.getSystemService(NotificationManager::class.java) }
    var listener by remember { mutableStateOf(notificationManager.isNotificationListenerAccessGranted(listenerComponent)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                overlay = Settings.canDrawOverlays(ctx)
                listener = notificationManager.isNotificationListenerAccessGranted(listenerComponent)
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    // One-second tick: refreshes the OBD countdown, the GPS age and the metrics freshness.
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            tick = System.currentTimeMillis()
            delay(1000)
        }
    }
    val nowElapsed = if (tick > 0) SystemClock.elapsedRealtime() else 0L

    val retrying = obd as? ObdState.Retrying
    val untilMs = retrying?.untilMs ?: 0L
    val obdWaiting = running && untilMs > 0
    val fixAge = fixElapsed?.let { nowElapsed - it }
    val gpsText = StatusText.gps(fix?.utcMs, fix?.accM?.toFloat(), fixAge)
    val health = StatusText.health(running, fix?.utcMs, fixAge, obd, upload?.second)
    val gpsTone = health.gps
    val obdText = StatusText.obd(obd)
    val obdTone = health.obd
    val nextAt = nextUploadAt
    val uploadText = upload?.let { (at, o) -> StatusText.upload(o, at, queue) } ?: Described("Aún ninguna")
    val uploadTone = health.upload
    val overall = health.overall

    val connected = obd is ObdState.Connected
    fun metric(key: String) = StatusText.obdValue(liveObd, connected, nowElapsed, key)
    val gpsSpeed = if (gpsTone == Tone.OK && (fixAge ?: 0L) < 15_000) fix?.speedMps else null
    val speed = StatusText.speedKmh(metric("speed_kmh"), gpsSpeed)

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 700.dp
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(overall, if (running) sessionStart else null)

            val cards = listOf<@Composable (Modifier) -> Unit>(
                { m ->
                    StatusCard(m, "GPS", R.drawable.ic_gps, gpsTone, gpsText, StatusText.subtitle(gpsText))
                },
                { m ->
                    StatusCard(
                        m, "OBD", R.drawable.ic_obd, obdTone, obdText, StatusText.subtitle(obdText),
                        wait = if (obdWaiting) StatusText.retryIn(untilMs - nowElapsed) else null,
                        buttonText = if (obdWaiting) "Reconectar" else null,
                        onButton = { Controls.reconnectObd() },
                    )
                },
                { m ->
                    StatusCard(
                        m, "Servidor", R.drawable.ic_cloud, uploadTone, uploadText,
                        StatusText.uploadSubtitle(StatusText.subtitle(uploadText), queue),
                        wait = if (running && nextAt != null) StatusText.retryAt(nextAt) else null,
                        buttonText = if (running && nextAt != null) "Reintentar ahora" else null,
                        onButton = { Controls.retryUpload() },
                    )
                },
            )
            if (wide) {
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    cards.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
                }
            } else {
                cards.forEach { it(Modifier.fillMaxWidth()) }
            }

            Text("Datos del coche", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
            val tiles = listOf(
                Triple("Velocidad", StatusText.integer(speed), "km/h"),
                Triple("Revoluciones", StatusText.grouped(metric("rpm")), "rpm"),
                Triple("Motor", StatusText.integer(metric("coolant_c")), "°C"),
                Triple("Batería", StatusText.decimal(metric("voltage_v")), "V"),
            )
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    tiles.forEach { (l, v, u) -> MetricTile(l, v, u, Modifier.weight(1f)) }
                }
            } else {
                tiles.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        pair.forEach { (l, v, u) -> MetricTile(l, v, u, Modifier.weight(1f)) }
                    }
                }
            }

            Footer(overlay, listener, queue, bootCount, dropped, showTech) { showTech = !showTech }

            if (showTech) TechDetail(errors, obdLog)
        }
    }
}

@Composable
private fun Header(overall: Tone, session: Pair<String, Long>?) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Telemetría 307", style = MaterialTheme.typography.titleLarge)
        Row(
            Modifier.background(overall.container(), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(overall.color(), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(StatusText.overallLabel(overall), style = MaterialTheme.typography.labelLarge, color = overall.color())
        }
        session?.let { (trigger, at) ->
            Text(
                "Desde las ${Formatters.time(at).take(5)} · ${StatusText.lowerFirst(Formatters.sessionOrigin(trigger))}",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Muted,
            )
        }
    }
}

@Composable
private fun Card(modifier: Modifier, padding: Dp = 16.dp, content: @Composable () -> Unit) {
    Column(
        modifier.background(Palette.Surface, RoundedCornerShape(14.dp)).padding(padding),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun StatusCard(
    modifier: Modifier,
    label: String,
    icon: Int,
    tone: Tone,
    value: Described,
    subtitle: String?,
    wait: String? = null,
    buttonText: String? = null,
    onButton: () -> Unit = {},
) {
    Card(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = tone.color())
            Text(label, style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        }
        Text(
            StatusText.title(value),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = if (value.warning) (if (tone == Tone.BAD) Palette.Bad else Palette.Warn) else Palette.Text,
        )
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        value.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        wait?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        value.detail?.let { Text("detalle: $it", style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
        if (buttonText != null) {
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = onButton) { Text(buttonText) }
        }
    }
}

@Composable
internal fun MetricTile(label: String, value: String, unit: String, modifier: Modifier, compact: Boolean = false) {
    Card(modifier, if (compact) 10.dp else 16.dp) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Text(
            buildAnnotatedString {
                append(value)
                if (value != "—") withStyle(SpanStyle(fontSize = if (compact) 12.sp else 14.sp, color = Palette.Muted, fontWeight = FontWeight.Normal)) {
                    append(" $unit")
                }
            },
            fontSize = if (compact) 20.sp else 30.sp,
            fontWeight = FontWeight.Medium,
            color = Palette.Text,
        )
    }
}

@Composable
private fun Footer(
    overlay: Boolean,
    listener: Boolean,
    queue: Int,
    bootCount: Int?,
    dropped: Int,
    showTech: Boolean,
    onToggle: () -> Unit,
) {
    val autostartOk = overlay && listener
    val suspicious = Formatters.isBootCountSuspicious(bootCount)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val small = MaterialTheme.typography.bodySmall
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                painterResource(R.drawable.ic_bolt), null, Modifier.size(16.dp),
                tint = (if (autostartOk) Tone.OK else Tone.WARN).color(),
            )
            Text(
                "Inicio automático: ${StatusText.lowerFirst(Formatters.autostart(overlay, listener))}",
                style = small, color = Palette.Muted,
            )
        }
        Text("En cola: ${StatusText.records(queue)}", style = small, color = Palette.Muted)
        Text(
            "Arranque nº ${Formatters.bootCount(bootCount)}",
            style = small, color = if (suspicious) Palette.Warn else Palette.Muted,
        )
        if (dropped > 0) Text("Descartados: $dropped", style = small, color = Palette.Muted)
        Text(
            if (showTech) "Ocultar detalle ‹" else "Detalle técnico ›",
            style = small, color = Palette.Accent,
            modifier = Modifier.clickable(onClick = onToggle).padding(vertical = 4.dp),
        )
    }
}

@Composable
private fun TechDetail(errors: List<String>, obdLog: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Text("Últimos errores", style = MaterialTheme.typography.titleMedium)
        if (errors.isEmpty()) Text("Ninguno", color = Palette.Muted)
        else errors.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(10.dp))
        Text("Diagnóstico OBD", style = MaterialTheme.typography.titleMedium)
        if (obdLog.isEmpty()) {
            Text("Sin actividad todavía", color = Palette.Muted)
        } else {
            obdLog.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}
