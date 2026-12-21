package dev.lnk.cartrace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.lnk.cartrace.R
import dev.lnk.cartrace.ui.theme.Palette

@Composable
fun OnboardingScreen(
    step: OnboardingStep,
    permanentlyDenied: Boolean,
    onAction: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSkip: (() -> Unit)?,
    onOpenSettings: () -> Unit,
) {
    val (title, body, button) = when (step) {
        OnboardingStep.FINE_LOCATION -> Triple(
            "Ubicación",
            "Telemetría 307 necesita la ubicación precisa para registrar el recorrido.",
            "Conceder ubicación",
        )
        OnboardingStep.BACKGROUND_LOCATION -> Triple(
            "Ubicación en segundo plano",
            "Para seguir registrando con la pantalla apagada, elige «Permitir siempre» en los ajustes que se abrirán.",
            "Abrir ajustes de ubicación",
        )
        OnboardingStep.BLUETOOTH_CONNECT -> Triple(
            "Bluetooth",
            "Necesario para conectar con el adaptador OBD.",
            "Conceder Bluetooth",
        )
        OnboardingStep.POST_NOTIFICATIONS -> Triple(
            "Notificaciones",
            "Permite la notificación persistente que mantiene el servicio activo.",
            "Conceder notificaciones",
        )
        OnboardingStep.BATTERY -> Triple(
            "Batería",
            "Excluye la app de la optimización de batería para que no se detenga.",
            "Excluir de la optimización",
        )
        OnboardingStep.OVERLAY -> Triple(
            "Inicio automático",
            "Para que Telemetría 307 arranque sola al poner el contacto, activa «Mostrar sobre otras apps» para ella en la pantalla que se abrirá.",
            "Abrir ajustes",
        )
        OnboardingStep.LISTENER -> Triple(
            "Acceso a notificaciones",
            "Para que Telemetría 307 vuelva a arrancar sola al dar el contacto, activa el acceso a notificaciones. La app no lee ni guarda tus notificaciones.",
            "Abrir ajustes",
        )
    }
    val icon = when (step) {
        OnboardingStep.FINE_LOCATION, OnboardingStep.BACKGROUND_LOCATION -> R.drawable.ic_gps
        OnboardingStep.BLUETOOTH_CONNECT -> R.drawable.ic_obd
        OnboardingStep.POST_NOTIFICATIONS, OnboardingStep.LISTENER -> R.drawable.ic_notification
        OnboardingStep.BATTERY, OnboardingStep.OVERLAY -> R.drawable.ic_bolt
    }
    Box(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())
                .background(Palette.Surface, RoundedCornerShape(14.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Configuración inicial", color = Palette.Muted, style = MaterialTheme.typography.labelLarge)
                Text(stepLabel(step), color = Palette.Muted, style = MaterialTheme.typography.labelLarge)
            }
            LinearProgressIndicator(
                progress = { (step.ordinal + 1f) / OnboardingStep.entries.size },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Palette.Accent,
                trackColor = Palette.Line,
            )
            Box(
                Modifier.size(52.dp).background(Palette.AccentContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), null, Modifier.size(28.dp), tint = Palette.Accent)
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(body, color = Palette.Muted)
            Button(onClick = onAction, Modifier.fillMaxWidth()) { Text(button) }
            if (permanentlyDenied) {
                Text("El permiso fue denegado. Concédelo desde los ajustes de la app.", color = Palette.Warn)
                Button(onClick = onOpenAppSettings, Modifier.fillMaxWidth()) { Text("Abrir ajustes de la app") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (onSkip != null) TextButton(onClick = onSkip) { Text("Omitir") } else Spacer(Modifier)
                TextButton(onClick = onOpenSettings) { Text("Ajustes") }
            }
        }
    }
}
