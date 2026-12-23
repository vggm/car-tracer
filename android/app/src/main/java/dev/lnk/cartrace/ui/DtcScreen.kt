package dev.lnk.cartrace.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lnk.cartrace.dtc.DtcCatalog
import dev.lnk.cartrace.dtc.DtcGroup
import dev.lnk.cartrace.dtc.DtcLine
import dev.lnk.cartrace.dtc.DtcOutcome
import dev.lnk.cartrace.dtc.DtcScreenState
import dev.lnk.cartrace.dtc.dtcScreenState
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.service.Controls
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.ui.theme.Palette
import dev.lnk.cartrace.ui.theme.color
import dev.lnk.cartrace.ui.theme.container
import kotlinx.coroutines.delay
import java.util.UUID

private val DangerLine = Color(0xFF6D2A2C)
private val DangerText = Color(0xFFFF8A84)

/** "Averías": the codes of the last read, grouped, with "Leer ahora" and "Borrar averías". */
@Composable
fun DtcScreen() {
    val ctx = LocalContext.current
    val catalog = remember { DtcCatalog.load(ctx) }
    val dtc by Status.dtc.collectAsStateWithLifecycle()
    val obd by Status.obd.collectAsStateWithLifecycle()
    val live by Status.liveObd.collectAsStateWithLifecycle()
    var confirming by rememberSaveable { mutableStateOf(false) }

    // One-second tick: the rpm goes stale and an unanswered request expires on their own.
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            tick = System.currentTimeMillis()
            delay(1000)
        }
    }
    val nowElapsed = if (tick > 0) SystemClock.elapsedRealtime() else 0L
    val screen = dtcScreenState(dtc, catalog, obd is ObdState.Connected, live, nowElapsed)

    fun request(clear: Boolean) {
        val id = UUID.randomUUID().toString()
        // Before the command goes out, so that a fast answer finds its request.
        Status.updateDtc { it.requested(id, clear, SystemClock.elapsedRealtime()) }
        if (clear) Controls.clearDtc(id) else Controls.readDtc(id)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Header(screen, onRead = { request(clear = false) }, onClear = { confirming = true })
            Messages(screen)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                screen.groups.chunked(if (wide) 2 else 1).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        pair.forEach { GroupCard(it, Modifier.weight(1f)) }
                        if (wide && pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                Text(
                    "Orientativo: ayuda a saber por dónde mirar, no sustituye a un diagnóstico.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Muted,
                )
            }
        }
    }

    if (confirming) {
        ClearDialog(
            count = screen.count,
            enabled = screen.canClear,
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                request(clear = true)
            },
        )
    }
}

@Composable
private fun Header(screen: DtcScreenState, onRead: () -> Unit, onClear: () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Averías", style = MaterialTheme.typography.titleLarge)
        Text(
            screen.chip,
            Modifier.background(screen.tone.container(), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            color = screen.tone.color(),
        )
        screen.readAt?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        Spacer(Modifier.weight(1f))
        PlainButton("Leer ahora", !screen.busy, onRead)
        DangerButton("Borrar averías", screen.canClear, onClear)
    }
}

@Composable
private fun PlainButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = Palette.Text,
            disabledContentColor = Palette.Text.copy(alpha = 0.45f),
        ),
    ) { Text(text) }
}

@Composable
private fun DangerButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        border = BorderStroke(1.dp, if (enabled) DangerLine else DangerLine.copy(alpha = 0.45f)),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = DangerText,
            disabledContentColor = DangerText.copy(alpha = 0.45f),
        ),
    ) { Text(text) }
}

/** Progress, the outcome of the last request and why clearing is not possible. */
@Composable
private fun Messages(screen: DtcScreenState) {
    val style = MaterialTheme.typography.bodyMedium
    screen.progress?.let {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(it, style = style, color = Palette.Muted)
        }
    }
    screen.outcome?.let {
        Text(
            it.text,
            Modifier.fillMaxWidth(),
            style = style,
            color = if (it == DtcOutcome.CLEARED) Palette.Ok else Palette.Warn,
            textAlign = TextAlign.End,
        )
    }
    if (screen.showClearHint && !screen.busy) {
        Text(
            "Para borrar, apaga el motor y deja el contacto puesto",
            Modifier.fillMaxWidth(),
            style = style,
            color = Palette.Muted,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun GroupCard(group: DtcGroup, modifier: Modifier) {
    Column(modifier.background(Palette.Surface, RoundedCornerShape(14.dp)).padding(16.dp)) {
        Text(group.title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Text(group.subtitle, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        Spacer(Modifier.height(8.dp))
        group.codes.forEach { CodeRow(it) }
        if (group.steps.isNotEmpty()) {
            Column(
                Modifier.padding(top = 12.dp).fillMaxWidth()
                    .background(Palette.SurfaceHigh, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Por dónde empezar", fontWeight = FontWeight.Bold)
                group.steps.forEachIndexed { i, step -> Text("${i + 1}. $step") }
            }
        }
        group.note?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
    }
}

@Composable
private fun CodeRow(line: DtcLine) {
    HorizontalDivider(color = Palette.Line)
    Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(line.code, Modifier.width(66.dp), fontWeight = FontWeight.SemiBold)
        Text(line.text, Modifier.weight(1f))
        if (line.watching) {
            Text("en observación", style = MaterialTheme.typography.labelMedium, color = Palette.Warn)
        }
    }
}

@Composable
private fun ClearDialog(count: Int, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.SurfaceHigh,
        title = { Text(if (count == 1) "¿Borrar la avería?" else "¿Borrar las $count averías?") },
        text = {
            Text(
                "Se borran todas a la vez de la centralita. Las que ves aquí quedan guardadas en el historial. " +
                    "Si el fallo sigue ahí, volverán a salir.",
                color = Palette.Muted,
            )
        },
        dismissButton = {
            PlainButton("Cancelar", true, onDismiss)
        },
        confirmButton = { DangerButton("Sí, borrar", enabled, onConfirm) },
    )
}
