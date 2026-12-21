package dev.lnk.cartrace.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Same palette as the web panel (server/app/web/app.css, dark): the car screen is always dark. */
object Palette {
    val Bg = Color(0xFF111315)
    val Surface = Color(0xFF1A1D21)
    val SurfaceHigh = Color(0xFF22262B)
    val Line = Color(0xFF2C3137)
    val Text = Color(0xFFE8E6E3)
    val Muted = Color(0xFF9AA0A6)
    val Accent = Color(0xFF5CB8FF)
    val AccentContainer = Color(0xFF16324A)
    val OnAccent = Color(0xFF06121C)
    val Ok = Color(0xFF56D364)
    val OkContainer = Color(0xFF123A1F)
    val Warn = Color(0xFFE3B341)
    val WarnContainer = Color(0xFF3A2E10)
    val Bad = Color(0xFFF85149)
    val BadContainer = Color(0xFF3D1517)
}

/** Health of one part (GPS, OBD, server) or of the whole app. */
enum class Tone { OK, WARN, BAD, IDLE }

fun Tone.color(): Color = when (this) {
    Tone.OK -> Palette.Ok
    Tone.WARN -> Palette.Warn
    Tone.BAD -> Palette.Bad
    Tone.IDLE -> Palette.Muted
}

fun Tone.container(): Color = when (this) {
    Tone.OK -> Palette.OkContainer
    Tone.WARN -> Palette.WarnContainer
    Tone.BAD -> Palette.BadContainer
    Tone.IDLE -> Palette.SurfaceHigh
}

private val Scheme = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.AccentContainer,
    onPrimaryContainer = Palette.Accent,
    secondaryContainer = Palette.AccentContainer,
    onSecondaryContainer = Palette.Accent,
    background = Palette.Bg,
    onBackground = Palette.Text,
    surface = Palette.Bg,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Surface,
    onSurfaceVariant = Palette.Muted,
    surfaceContainerLowest = Palette.Bg,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.SurfaceHigh,
    outline = Palette.Line,
    outlineVariant = Palette.Line,
    error = Palette.Bad,
    onError = Palette.Bg,
    errorContainer = Palette.BadContainer,
    onErrorContainer = Palette.Bad,
)

@Composable
fun CarTraceTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
