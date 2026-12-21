package dev.lnk.cartrace.ui

import android.Manifest
import dev.lnk.cartrace.upload.UploadOutcome
import java.net.URI
import java.net.URISyntaxException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class OnboardingStep { FINE_LOCATION, BACKGROUND_LOCATION, BLUETOOTH_CONNECT, POST_NOTIFICATIONS, BATTERY, OVERLAY, LISTENER }

/** "Paso N de M" shown above the onboarding progress bar. */
fun stepLabel(step: OnboardingStep): String = "Paso ${step.ordinal + 1} de ${OnboardingStep.entries.size}"

object Permissions {
    const val FINE_LOCATION = Manifest.permission.ACCESS_FINE_LOCATION
    const val BACKGROUND_LOCATION = Manifest.permission.ACCESS_BACKGROUND_LOCATION
    const val BLUETOOTH_CONNECT = Manifest.permission.BLUETOOTH_CONNECT
    const val POST_NOTIFICATIONS = Manifest.permission.POST_NOTIFICATIONS

    /** First pending onboarding step, or null when everything is done. [granted] holds granted runtime permissions. */
    fun nextStep(
        granted: Set<String>,
        batteryExempt: Boolean,
        overlayGranted: Boolean,
        listenerGranted: Boolean,
        skipped: Set<OnboardingStep> = emptySet(),
    ): OnboardingStep? = when {
        FINE_LOCATION !in granted -> OnboardingStep.FINE_LOCATION
        BACKGROUND_LOCATION !in granted -> OnboardingStep.BACKGROUND_LOCATION
        BLUETOOTH_CONNECT !in granted -> OnboardingStep.BLUETOOTH_CONNECT
        POST_NOTIFICATIONS !in granted && OnboardingStep.POST_NOTIFICATIONS !in skipped -> OnboardingStep.POST_NOTIFICATIONS
        !batteryExempt && OnboardingStep.BATTERY !in skipped -> OnboardingStep.BATTERY
        !overlayGranted && OnboardingStep.OVERLAY !in skipped -> OnboardingStep.OVERLAY
        !listenerGranted && OnboardingStep.LISTENER !in skipped -> OnboardingStep.LISTENER
        else -> null
    }

    /** Steps the user may skip (optional for the service to run). */
    val SKIPPABLE = setOf(OnboardingStep.POST_NOTIFICATIONS, OnboardingStep.BATTERY, OnboardingStep.OVERLAY, OnboardingStep.LISTENER)

    /** Runtime permission requested by a step, or null for non-permission steps. */
    fun permissionFor(step: OnboardingStep): String? = when (step) {
        OnboardingStep.FINE_LOCATION -> FINE_LOCATION
        OnboardingStep.BACKGROUND_LOCATION -> BACKGROUND_LOCATION
        OnboardingStep.BLUETOOTH_CONNECT -> BLUETOOTH_CONNECT
        OnboardingStep.POST_NOTIFICATIONS -> POST_NOTIFICATIONS
        else -> null
    }

    /** The service needs FINE + BACKGROUND location, and Bluetooth unless simulated. */
    fun canStartService(granted: Set<String>, simulated: Boolean): Boolean =
        FINE_LOCATION in granted && BACKGROUND_LOCATION in granted && (simulated || BLUETOOTH_CONNECT in granted)
}

object Formatters {
    fun outcome(o: UploadOutcome): String = when (o) {
        is UploadOutcome.Sent -> "Enviado · ${o.accepted}/${o.duplicates}/${o.rejected}"
        is UploadOutcome.Discarded -> "Descartado"
        UploadOutcome.Unauthorized -> "Token incorrecto"
        UploadOutcome.TooLarge -> "Reintentando: lote demasiado grande"
        is UploadOutcome.Retry -> "Reintentando: ${o.reason}"
        UploadOutcome.Idle -> "Sin datos"
    }

    /** Error-log line for outcomes that lose data (never contains the token); null otherwise. */
    fun uploadError(o: UploadOutcome): String? = when (o) {
        is UploadOutcome.Sent ->
            if (o.rejected > 0) "Servidor rechazó ${o.rejected} registros" + (o.firstError?.let { ": $it" } ?: "") else null
        is UploadOutcome.Discarded ->
            "Lote descartado (HTTP ${o.status})" + (o.reason?.let { ": $it" } ?: "")
        else -> null
    }

    /** Boot counter text for the status screen: "desconocido (0)" when the system reports <= 0, "—" before the service starts. */
    fun bootCount(n: Int?): String = when {
        n == null -> "—"
        n <= 0 -> "desconocido (0)"
        else -> n.toString()
    }

    fun autostart(overlayGranted: Boolean, listenerGranted: Boolean): String = when {
        overlayGranted && listenerGranted -> "Permisos concedidos"
        listenerGranted -> "Falta permiso «Mostrar sobre otras apps»"
        overlayGranted -> "Falta «Acceso a notificaciones»"
        else -> "Faltan «Mostrar sobre otras apps» y «Acceso a notificaciones»"
    }

    fun sessionOrigin(trigger: String): String = when {
        trigger == "activity" -> "Pantalla principal"
        trigger == "resume" -> "Tras la suspensión"
        trigger == "boot_or_update" -> "Arranque o actualización"
        trigger.startsWith("anchor.") -> "Pantalla de reactivación"
        trigger == "listener.bt_on" -> "Automático por Bluetooth"
        trigger == "listener.screen_on" -> "Automático al encender la pantalla"
        trigger == "listener.timeout" -> "Automático tras la espera"
        trigger == "listener.simulated" -> "Automático en simulación"
        else -> "Sistema"
    }

    fun isBootCountSuspicious(n: Int?): Boolean = n != null && n <= 0

    fun isValidUrl(raw: String): Boolean {
        val u = raw.trim()
        if (u.isEmpty() || u.any { it.isWhitespace() }) return false
        return try {
            val uri = URI(u)
            (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrEmpty()
        } catch (e: URISyntaxException) {
            false
        }
    }

    fun time(ms: Long): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
