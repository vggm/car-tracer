package dev.lnk.cartrace

import android.app.Application
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.diag.installCrashHandler
import dev.lnk.cartrace.live.LiveRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Installs the crash handler as early as possible so a crash is reported on the next start. */
class CarTraceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashHandler(PrefsPendingDiagStore(this), Thread.getDefaultUncaughtExceptionHandler())
        LiveRecorder.shared.start(CoroutineScope(Dispatchers.Default.limitedParallelism(1)))
    }
}
