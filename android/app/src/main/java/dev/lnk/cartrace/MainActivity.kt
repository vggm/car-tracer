package dev.lnk.cartrace

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleEventObserver
import dev.lnk.cartrace.service.AppGraph
import dev.lnk.cartrace.service.WakeListener
import dev.lnk.cartrace.service.TelemetryService
import dev.lnk.cartrace.ui.DtcScreen
import dev.lnk.cartrace.ui.LiveScreen
import dev.lnk.cartrace.ui.OnboardingScreen
import dev.lnk.cartrace.ui.OnboardingStep
import dev.lnk.cartrace.ui.Permissions
import dev.lnk.cartrace.ui.Screen
import dev.lnk.cartrace.ui.SettingsScreen
import dev.lnk.cartrace.ui.StartRule
import dev.lnk.cartrace.ui.StartScreenEffect
import dev.lnk.cartrace.ui.StatusScreen
import dev.lnk.cartrace.ui.theme.CarTraceTheme
import dev.lnk.cartrace.ui.theme.Palette

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CarTraceTheme { Surface(Modifier.fillMaxSize(), color = Palette.Bg) { App() } } }
    }
}

private const val UI_PREFS = "car-trace-ui"

private val RUNTIME_PERMISSIONS = listOf(
    Permissions.FINE_LOCATION,
    Permissions.BACKGROUND_LOCATION,
    Permissions.BLUETOOTH_CONNECT,
    Permissions.POST_NOTIFICATIONS,
)

private const val K_SKIPPED = "skipped_steps"

private fun openWithFallbacks(ctx: Context, vararg intents: Intent) {
    for (i in intents) {
        try {
            ctx.startActivity(i)
            return
        } catch (e: ActivityNotFoundException) {
            // try the next fallback
        } catch (e: SecurityException) {
            // try the next fallback
        }
    }
}

private fun appDetails(ctx: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

@Composable
private fun App() {
    val ctx = LocalContext.current
    val activity = remember { ctx.findActivity() }
    val settings = remember { AppGraph.get(ctx).settings }
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    var tick by remember { mutableIntStateOf(0) }  // bump to recompute onboarding state
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var denied by remember { mutableStateOf(setOf<String>()) }
    var requested by remember { mutableStateOf<String?>(null) }

    val granted = remember(tick) {
        RUNTIME_PERMISSIONS.filterTo(mutableSetOf()) {
            ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
    }
    val skipped = remember(tick) {
        prefs.getStringSet(K_SKIPPED, emptySet()).orEmpty().mapNotNull { n ->
            OnboardingStep.entries.firstOrNull { it.name == n }
        }.toSet()
    }
    val current = remember(tick) {
        val exempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        val listener = ctx.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(ctx, WakeListener::class.java))
        Permissions.nextStep(granted, exempt, Settings.canDrawOverlays(ctx), listener, skipped)
    }

    // Re-evaluate when returning from system settings screens.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val p = requested
        if (!ok && p != null && activity != null && !activity.shouldShowRequestPermissionRationale(p)) {
            denied = denied + p
        }
        tick++
    }

    // The activity is visible here, so a location FGS may start (Android 14), but only with the required permissions.
    val canStart = Permissions.canStartService(granted, settings.simulated)
    LaunchedEffect(canStart) {
        if (canStart) ctx.startForegroundService(Intent(ctx, TelemetryService::class.java).setAction("activity"))
    }

    when {
        current == null -> Tabs()
        showSettings -> Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = { showSettings = false }) { Text("Volver") }
            }
            SettingsScreen()
        }
        else -> OnboardingScreen(
            step = current,
            permanentlyDenied = Permissions.permissionFor(current)?.let { it in denied } == true,
            onAction = {
                val perm = Permissions.permissionFor(current)
                when {
                    perm != null -> {
                        requested = perm
                        launcher.launch(perm)
                    }
                    current == OnboardingStep.BATTERY -> openWithFallbacks(
                        ctx,
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        appDetails(ctx),
                    )
                    current == OnboardingStep.OVERLAY -> openWithFallbacks(
                        ctx,
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
                        appDetails(ctx),
                    )
                    current == OnboardingStep.LISTENER -> openWithFallbacks(
                        ctx,
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            ComponentName(ctx, WakeListener::class.java).flattenToString(),
                        ),
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                        appDetails(ctx),
                    )
                }
            },
            onOpenAppSettings = { openWithFallbacks(ctx, appDetails(ctx)) },
            onSkip = if (current in Permissions.SKIPPABLE) {
                {
                    prefs.edit().putStringSet(K_SKIPPED, (skipped + current).map { it.name }.toSet()).apply()
                    tick++
                }
            } else null,
            onOpenSettings = { showSettings = true },
        )
    }
}

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
private fun Tabs() {
    var screen by rememberSaveable { mutableStateOf(Screen.STATUS) }
    var charts by rememberSaveable { mutableStateOf(false) }
    val rule = rememberSaveable(saver = StartRule.Saver) { StartRule() }
    StartScreenEffect(rule, { screen }, { screen = it })
    fun open(s: Screen) {
        rule.cancel()
        screen = s
    }
    Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        NavigationRail(
            containerColor = Palette.Surface,
            header = {
                Box(
                    Modifier.padding(vertical = 8.dp).size(44.dp)
                        .background(Palette.Accent, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_notification), null,
                        Modifier.size(26.dp), colorFilter = ColorFilter.tint(Palette.OnAccent),
                    )
                }
            },
        ) {
            Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                RailItem(screen == Screen.LIVE, { open(Screen.LIVE) }, R.drawable.ic_nav_live, "En marcha")
                RailItem(screen == Screen.DTC, { open(Screen.DTC) }, R.drawable.ic_nav_dtc, "Averías")
                RailItem(screen == Screen.STATUS, { open(Screen.STATUS) }, R.drawable.ic_nav_status, "Estado")
                RailItem(screen == Screen.SETTINGS, { open(Screen.SETTINGS) }, R.drawable.ic_nav_settings, "Ajustes")
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            when (screen) {
                Screen.LIVE -> LiveScreen(charts) { charts = !charts }
                Screen.DTC -> DtcScreen()
                Screen.STATUS -> StatusScreen()
                Screen.SETTINGS -> SettingsScreen()
            }
        }
    }
}

@Composable
private fun RailItem(selected: Boolean, onClick: () -> Unit, icon: Int, label: String) {
    NavigationRailItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(painterResource(icon), null) },
        label = { Text(label) },
        colors = NavigationRailItemDefaults.colors(
            selectedIconColor = Palette.Accent,
            selectedTextColor = Palette.Accent,
            indicatorColor = Palette.AccentContainer,
            unselectedIconColor = Palette.Muted,
            unselectedTextColor = Palette.Muted,
        ),
    )
}
