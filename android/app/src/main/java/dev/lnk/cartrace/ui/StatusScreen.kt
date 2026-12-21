package dev.lnk.cartrace.ui

import android.app.NotificationManager
import android.content.ComponentName
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Line("Servicio", Described(if (running) "Activo" else "Detenido"))
        // One-second tick: refreshes the OBD countdown and the GPS age while the screen is shown.
        var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
        val retrying = obd as? ObdState.Retrying
        val untilMs = retrying?.untilMs ?: 0L
        LaunchedEffect(Unit) {
            while (true) {
                tick = System.currentTimeMillis()
                delay(1000)
            }
        }
        val obdWaiting = running && untilMs > 0
        Line(
            "OBD",
            StatusText.obd(obd),
            wait = if (obdWaiting && tick > 0) StatusText.retryIn(untilMs - SystemClock.elapsedRealtime()) else null,
            buttonText = if (obdWaiting) "Reconectar" else null,
            onButton = { Controls.reconnectObd() },
        )
        Line("GPS", StatusText.gps(
            fix?.utcMs,
            fix?.accM?.toFloat(),
            if (tick > 0) fixElapsed?.let { SystemClock.elapsedRealtime() - it } else null,
        ))
        val nextAt = nextUploadAt
        Line(
            "Envío al servidor",
            upload?.let { (at, o) -> StatusText.upload(o, at) } ?: Described("Aún ninguna"),
            wait = if (running && nextAt != null) StatusText.retryAt(nextAt) else null,
            buttonText = if (running && nextAt != null) "Reintentar ahora" else null,
            onButton = { Controls.retryUpload() },
        )
        Line("En cola", Described(StatusText.records(queue)))
        Line("Descartados (cola llena)", Described(dropped.toString()))
        Line("Arranque nº", Described(Formatters.bootCount(bootCount), warning = Formatters.isBootCountSuspicious(bootCount)))
        Line("Inicio automático", Described(Formatters.autostart(overlay, listener), warning = !overlay || !listener))
        if (running) sessionStart?.let { (trigger, at) ->
            Line("Inicio de la sesión", Described("${Formatters.sessionOrigin(trigger)} · ${Formatters.time(at)}"))
        }
        Text("Últimos errores", style = MaterialTheme.typography.titleMedium)
        if (errors.isEmpty()) Text("Ninguno") else errors.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(
            if (showTech) "▾ Ocultar detalle técnico" else "▸ Ver detalle técnico",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth().clickable { showTech = !showTech },
        )
        if (showTech) {
            Text("Diagnóstico OBD", style = MaterialTheme.typography.titleMedium)
            if (obdLog.isEmpty()) {
                Text("Sin actividad todavía")
            } else {
                obdLog.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
private fun Line(
    label: String,
    value: Described,
    wait: String? = null,
    buttonText: String? = null,
    onButton: () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Column(Modifier.weight(1f).padding(start = 16.dp), horizontalAlignment = Alignment.End) {
            Text(
                value.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (value.warning) MaterialTheme.colorScheme.error else Color.Unspecified,
                fontWeight = if (value.warning) FontWeight.Bold else null,
                textAlign = TextAlign.End,
            )
            value.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End) }
            value.detail?.let {
                Text(
                    "detalle: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
            wait?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End) }
            if (buttonText != null) OutlinedButton(onClick = onButton) { Text(buttonText) }
        }
    }
}
