package dev.lnk.cartrace.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lnk.cartrace.live.HISTORY_MS
import dev.lnk.cartrace.live.LiveRecorder
import dev.lnk.cartrace.live.LiveSample
import dev.lnk.cartrace.live.TripFigures
import dev.lnk.cartrace.live.chartMax
import dev.lnk.cartrace.live.lines
import dev.lnk.cartrace.live.minuteMarks
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.service.Status
import dev.lnk.cartrace.ui.theme.Palette
import kotlin.math.cos
import kotlin.math.sin

/** A new reading arrives about every 0.7 s: the dials glide from one to the next. */
private const val GLIDE_MS = 700

private data class Tile(val label: String, val value: String, val unit: String)

@Composable
fun LiveScreen(charts: Boolean, onToggleCharts: () -> Unit) {
    val obd by Status.obd.collectAsStateWithLifecycle()
    val fix by Status.lastFix.collectAsStateWithLifecycle()
    val fixElapsed by Status.lastFixElapsedMs.collectAsStateWithLifecycle()
    val liveObd by Status.liveObd.collectAsStateWithLifecycle()
    val state by LiveRecorder.shared.state.collectAsStateWithLifecycle()
    val now = rememberElapsedNow()

    val connected = obd is ObdState.Connected
    fun metric(key: String) = StatusText.obdValue(liveObd, connected, now, key)
    val gpsSpeed = fix?.speedMps.takeIf { fixElapsed?.let { now - it < 15_000 } == true }
    val speed = StatusText.speedKmh(metric("speed_kmh"), gpsSpeed)
    val rpm = metric("rpm")
    val coolant = StatusText.integer(metric("coolant_c"))
    val turbo = StatusText.decimal(Gauge.turboBar(metric("intake_kpa")))
    val load = StatusText.integer(metric("load_pct"))
    val battery = StatusText.decimal(metric("voltage_v"))

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        val roomy = maxWidth >= 1000.dp
        val column = if (wide) Modifier.fillMaxSize() else Modifier.verticalScroll(rememberScrollState())
        Column(column.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!charts) {
                val speedDial: @Composable (Modifier) -> Unit = { m ->
                    Dial(m, speed, 200f, 20, 1, null, "km/h", 84f) { StatusText.integer(it) }
                }
                val rpmDial: @Composable (Modifier) -> Unit = { m ->
                    Dial(m, rpm, 5000f, 500, 1000, 4500f, "rpm", 64f) { StatusText.grouped(Gauge.roundToTen(it)) }
                }
                if (wide) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        speedDial(Modifier.weight(1f).fillMaxHeight())
                        rpmDial(Modifier.weight(1f).fillMaxHeight())
                        TripCard(state.trip, Modifier.width(if (roomy) 300.dp else 220.dp).fillMaxHeight())
                    }
                } else {
                    speedDial(Modifier.fillMaxWidth().height(260.dp))
                    rpmDial(Modifier.fillMaxWidth().height(260.dp))
                    TripCard(state.trip, Modifier.fillMaxWidth())
                }
                Tiles(
                    listOf(
                        Tile("Motor", coolant, "°C"),
                        Tile("Presión del turbo", turbo, "bar"),
                        Tile("Carga del motor", load, "%"),
                        Tile("Batería", battery, "V"),
                    ),
                    wide, compact = false, "Ver gráficas", onToggleCharts,
                )
            } else {
                Tiles(
                    listOf(
                        Tile("Velocidad", StatusText.integer(speed), "km/h"),
                        Tile("Revoluciones", StatusText.grouped(rpm?.let(Gauge::roundToTen)), "rpm"),
                        Tile("Motor", coolant, "°C"),
                        Tile("Turbo", turbo, "bar"),
                        Tile("Carga", load, "%"),
                        Tile("Batería", battery, "V"),
                    ),
                    wide, compact = !roomy, "Ver relojes", onToggleCharts,
                )
                val end = maxOf(now, state.samples.lastOrNull()?.tMs ?: now)
                val chart = if (wide) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(160.dp)
                Chart(chart, "Velocidad (km/h)", state.samples, end, 140.0, 20.0, LiveSample::speed)
                Chart(chart, "Revoluciones (rpm)", state.samples, end, 3500.0, 500.0, LiveSample::rpm)
                Chart(chart, "Presión del turbo (bar)", state.samples, end, 1.2, 0.4, LiveSample::turbo)
            }
        }
    }
}

private fun Modifier.panel() = background(Palette.Surface, RoundedCornerShape(14.dp))

/** The readings in a row (two per row when narrow) and the button that swaps dials and charts. */
@Composable
private fun Tiles(
    tiles: List<Tile>,
    wide: Boolean,
    compact: Boolean,
    button: String,
    onButton: () -> Unit,
) {
    val gap = Arrangement.spacedBy(if (compact) 8.dp else 14.dp)
    val swap: @Composable (Modifier) -> Unit = { m ->
        OutlinedButton(onClick = onButton, modifier = m, shape = RoundedCornerShape(14.dp)) {
            Text(button, textAlign = TextAlign.Center)
        }
    }
    if (wide) {
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = gap) {
            tiles.forEach { MetricTile(it.label, it.value, it.unit, Modifier.weight(1f).fillMaxHeight(), compact) }
            swap(Modifier.width(if (compact) 100.dp else 150.dp).fillMaxHeight())
        }
    } else {
        tiles.chunked(2).forEach { pair ->
            Row(horizontalArrangement = gap) {
                pair.forEach { MetricTile(it.label, it.value, it.unit, Modifier.weight(1f)) }
            }
        }
        swap(Modifier.fillMaxWidth().height(56.dp))
    }
}

@Composable
private fun TripCard(trip: TripFigures, modifier: Modifier) {
    val started = trip.durationMs > 0
    fun value(text: String, unit: String) = if (!started || text == "—") "—" else "$text $unit"
    val figures = listOf(
        "Distancia" to value(StatusText.decimal(trip.distanceM / 1000), "km"),
        "Tiempo" to if (started) StatusText.tripTime(trip.durationMs) else "—",
        "Velocidad media" to value(StatusText.integer(trip.avgKmh), "km/h"),
        "Máxima" to value(StatusText.integer(trip.maxKmh), "km/h"),
    )
    BoxWithConstraints(modifier.panel().padding(16.dp)) {
        // Short screens put the four figures in two columns.
        val perRow = if (constraints.hasBoundedHeight && maxHeight < 290.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Trayecto en curso", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
            figures.chunked(perRow).forEach { row ->
                Row {
                    row.forEach { (label, figure) ->
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                            Text(figure, fontSize = if (perRow == 1) 26.sp else 20.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

/** Dial drawn on the mockup's 320 x 300 box, scaled to the room it gets. */
@Composable
private fun Dial(
    modifier: Modifier,
    value: Double?,
    max: Float,
    step: Int,
    labelDivisor: Int,
    redFrom: Float?,
    unit: String,
    digits: Float,
    format: (Double) -> String,
) {
    val shown by animateFloatAsState(value?.toFloat() ?: 0f, tween(GLIDE_MS, easing = LinearEasing), label = unit)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.panel().padding(6.dp), contentAlignment = Alignment.Center) {
        val box: Dp = min(min(maxWidth / 320, maxHeight / 300), 1.5.dp)
        val scale = box.value
        Canvas(Modifier.size(box * 320, box * 300)) {
            val k = size.width / 320
            val center = Offset(160 * k, 160 * k)
            fun at(angle: Float, radius: Float): Offset {
                val rad = Math.toRadians(angle.toDouble())
                return center + Offset(cos(rad).toFloat(), sin(rad).toFloat()) * (radius * k)
            }
            fun arc(from: Float, sweep: Float, color: Color) = drawArc(
                color, from, sweep, useCenter = false,
                topLeft = center - Offset(146 * k, 146 * k), size = Size(292 * k, 292 * k),
                style = Stroke(12 * k, cap = StrokeCap.Round),
            )
            arc(Gauge.START, Gauge.SWEEP, Palette.Line)
            redFrom?.let { arc(Gauge.angle(it, max), Gauge.SWEEP - Gauge.sweep(it, max), Palette.BadContainer) }
            val sweep = if (value == null) 0f else Gauge.sweep(shown, max)
            if (sweep > 0f) arc(Gauge.START, sweep, Palette.Accent)
            val style = TextStyle(color = Palette.Muted, fontSize = (13 * k).toSp())
            for (mark in 0..max.toInt() step step) {
                val angle = Gauge.angle(mark.toFloat(), max)
                drawLine(Palette.Muted, at(angle, 122f), at(angle, 132f), 2 * k)
                if (mark % labelDivisor == 0) label(measurer.measure("${mark / labelDivisor}", style), at(angle, 103f))
            }
        }
        val digitSize = with(LocalDensity.current) { (digits * scale).dp.toSp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (value == null) "—" else format(shown.toDouble()),
                fontSize = digitSize, lineHeight = digitSize, fontWeight = FontWeight.SemiBold,
            )
            Text(unit, color = Palette.Muted)
        }
    }
}

private fun DrawScope.label(text: TextLayoutResult, center: Offset) =
    drawText(text, topLeft = center - Offset(text.size.width / 2f, text.size.height / 2f))

@Composable
private fun Chart(
    modifier: Modifier,
    title: String,
    samples: List<LiveSample>,
    endMs: Long,
    base: Double,
    step: Double,
    value: (LiveSample) -> Double?,
) {
    val measurer = rememberTextMeasurer()
    Column(modifier.panel().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("$title · últimos 5 minutos", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Canvas(Modifier.fillMaxSize()) {
            val from = endMs - HISTORY_MS
            val visible = samples.filter { it.tMs >= from }
            val max = chartMax(visible.mapNotNull(value), base, step)
            val left = 44.dp.toPx()
            val bottom = size.height - 14.dp.toPx()
            val top = 6.dp.toPx()
            fun x(sinceFrom: Long) = left + (size.width - left) * sinceFrom / HISTORY_MS
            fun y(v: Double) = bottom - (bottom - top) * (v / max).coerceIn(0.0, 1.0).toFloat()
            val style = TextStyle(color = Palette.Muted, fontSize = 11.sp)

            for (q in listOf(0.0, 0.5, 1.0)) {
                val at = y(max * q)
                drawLine(Palette.Line, Offset(left, at), Offset(size.width, at))
                val text = measurer.measure(StatusText.axis(max * q), style)
                drawText(text, topLeft = Offset(0f, at - text.size.height / 2f))
            }
            val wallFrom = System.currentTimeMillis() - HISTORY_MS
            for (mark in minuteMarks(wallFrom + HISTORY_MS)) {
                val at = x(mark - wallFrom)
                drawLine(Palette.Line, Offset(at, top), Offset(at, bottom))
                val text = measurer.measure(Formatters.time(mark).take(5), style)
                val start = at - text.size.width / 2f
                if (start >= left && start + text.size.width <= size.width) drawText(text, topLeft = Offset(start, bottom))
            }
            for (line in lines(visible, value)) {
                val points = line.map { (t, v) -> Offset(x(t - from), y(v)) }
                if (points.size == 1) {
                    drawCircle(Palette.Accent, 1.5.dp.toPx(), points[0])
                    continue
                }
                val path = Path().apply {
                    moveTo(points[0].x, points[0].y)
                    points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(path, Palette.Accent, style = Stroke(2.dp.toPx()))
            }
        }
    }
}
