package dev.lnk.cartrace.service

import android.app.Notification
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.toArgb
import dev.lnk.cartrace.BuildConfig
import dev.lnk.cartrace.MainActivity
import dev.lnk.cartrace.R
import dev.lnk.cartrace.contract.EventRecord
import dev.lnk.cartrace.contract.Command
import dev.lnk.cartrace.contract.Events
import dev.lnk.cartrace.contract.GpsRecord
import dev.lnk.cartrace.contract.HealthRecord
import dev.lnk.cartrace.contract.ObdRecord
import dev.lnk.cartrace.contract.Record
import dev.lnk.cartrace.diag.Diagnostics
import dev.lnk.cartrace.diag.HealthProbe
import dev.lnk.cartrace.diag.PrefsPendingDiagStore
import dev.lnk.cartrace.diag.UploadDiagTracker
import dev.lnk.cartrace.diag.flushPending
import dev.lnk.cartrace.diag.healthValues
import dev.lnk.cartrace.diag.obdStateCode
import dev.lnk.cartrace.core.OffsetRecorder
import dev.lnk.cartrace.core.Session
import dev.lnk.cartrace.core.SleepDetector
import dev.lnk.cartrace.core.Stamp
import dev.lnk.cartrace.core.stamp
import dev.lnk.cartrace.gps.AndroidGpsSource
import dev.lnk.cartrace.gps.GpsFix
import dev.lnk.cartrace.gps.GpsSource
import dev.lnk.cartrace.obd.BluetoothElmTransport
import dev.lnk.cartrace.obd.ElmLog
import dev.lnk.cartrace.obd.LoggingElmTransport
import dev.lnk.cartrace.obd.ObdSource
import dev.lnk.cartrace.obd.ObdState
import dev.lnk.cartrace.ui.StatusText
import dev.lnk.cartrace.ui.theme.Palette
import dev.lnk.cartrace.ui.theme.Tone
import dev.lnk.cartrace.settings.SettingsSnapshot
import dev.lnk.cartrace.sim.FakeElmTransport
import dev.lnk.cartrace.sim.FakeGpsSource
import dev.lnk.cartrace.upload.UploadOutcome
import dev.lnk.cartrace.upload.UploadPolicy
import dev.lnk.cartrace.upload.Uploader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.Manifest
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class TelemetryService : Service() {
    private var scope: CoroutineScope? = null
    private lateinit var graph: AppGraph
    private lateinit var supervisor: Supervisor
    @Volatile private lateinit var capture: StartupProgress
    private lateinit var sleepDetector: SleepDetector
    private var childrenStarted = false
    private var gps: GpsSource? = null
    private var obdJob: Job? = null
    @Volatile private var currentObd: ObdSource? = null
    private var started = false
    private val gpsLock = Any()
    private val obdMutex = Mutex()
    private var uploadLoop: UploadLoop? = null
    private lateinit var pendingDiag: PrefsPendingDiagStore
    private lateinit var diag: Diagnostics
    private lateinit var noFix: GpsNoFixWatcher
    private val healthProbe by lazy { HealthProbe(this) }
    /** One adapter probe of ATPPS per service start, shared by every ObdSource we build. */
    private val atppsProbed = AtomicBoolean(false)
    private var serviceStartMs = 0L
    @Volatile private var lastUploadOkMs: Long? = null
    @Volatile private var lastAccM: Double? = null
    private val uploadDiag = UploadDiagTracker()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph.get(this)
        sleepDetector = SleepDetector(graph.clocks)
        capture = StartupProgress(graph.clocks.elapsedMs())
        Status.reset()
        val bootCount = graph.clocks.bootCount()
        Status.setBootCount(bootCount)
        Log.i(TAG, "BOOT_COUNT=$bootCount")
        pendingDiag = PrefsPendingDiagStore(this)
        // Monotonic clock: wall time can jump when the tablet resyncs.
        diag = Diagnostics(nowMs = { graph.clocks.elapsedMs() }, emit = { _, text -> emitDiag(text) })
        serviceStartMs = graph.clocks.elapsedMs()
        noFix = GpsNoFixWatcher({ graph.clocks.elapsedMs() })
        createChannel()
        if (!enterForeground()) {
            stopSelf()
            return
        }
        val handler = CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "uncaught exception in service scope", e)
            Status.addError("uncaught: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
            reportAsync("service.uncaught", "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        }
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        scope = s
        supervisor = Supervisor(s, onCrash = { name, e ->
            diag.report("service.child_crash", "$name: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        })
        started = true
        Status.setServiceRunning(true)
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "network callback registration failed", e)
        }
    }

    private var networkCallbackRegistered = false

    /** At wake there is no mobile network yet: retry as soon as one shows up instead of sitting out the backoff. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope?.launch {
                safely("network available") {
                    val detail = UploadPolicy.networkRetryDetail(Status.nextUploadAtMs.value, System.currentTimeMillis())
                        ?: return@safely
                    uploadLoop?.resetBackoff()
                    diag.report("upload.network_available", detail)
                }
            }
        }
    }

    private fun startCapture(trigger: String) {
        Status.setSessionStart(trigger, System.currentTimeMillis())
        scope?.launch {
            // session_start goes in before any source can take a seq number
            safely("session_start") { emitEvent(capture.session, Events.SESSION_START, null) }
            diag.reportNow("autostart.foreground", "trigger=$trigger version=${BuildConfig.VERSION_NAME}")
            safely("flush pending diag") { diag.flushPending(pendingDiag) }
            safely("exit info") { reportRecentExits() }
            startChildren()
            scheduleStartupCheck(capture)
        }
    }

    private val autostartPrefs by lazy { getSharedPreferences(Autostart.PREFS, Context.MODE_PRIVATE) }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            autostartPrefs.edit().putLong(KEY_LAST_SCREEN_OFF, System.currentTimeMillis()).apply()
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_ON) {
                if (Status.obd.value is ObdState.Retrying) currentObd?.retryNow()
                return
            }
            if (!Autostart.isBluetoothOff(state)) return
            autostartPrefs.edit().putLong(Autostart.KEY_LAST_BT_OFF, System.currentTimeMillis()).apply()
        }
    }

    /** A second firmware stop may have occurred before the first one was reported. */
    private suspend fun reportRecentExits() {
        val am = getSystemService(ActivityManager::class.java)
        val exits = am.getHistoricalProcessExitReasons(packageName, 0, 10)
        val last = if (autostartPrefs.contains(KEY_LAST_EXIT_REPORTED)) autostartPrefs.getLong(KEY_LAST_EXIT_REPORTED, 0) else null
        for (info in Autostart.unreportedExits(exits, last) { it.timestamp }) {
            val off = if (autostartPrefs.contains(KEY_LAST_SCREEN_OFF)) autostartPrefs.getLong(KEY_LAST_SCREEN_OFF, 0) else null
            val btOff = if (autostartPrefs.contains(Autostart.KEY_LAST_BT_OFF)) autostartPrefs.getLong(Autostart.KEY_LAST_BT_OFF, 0) else null
            val detail = Autostart.exitText(
                Autostart.reasonName(info.reason), info.description, info.timestamp, off, System.currentTimeMillis(), btOff,
            )
            diag.reportNow("app.exit", "at_ms=${info.timestamp} $detail")
            autostartPrefs.edit().putLong(KEY_LAST_EXIT_REPORTED, info.timestamp).apply()
        }
    }

    /** Emits a diag event; never throws into callers (failures are logged and the diag dropped). */
    private suspend fun emitDiag(text: String) {
        try {
            emitEvent(capture.session, Events.DIAG, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "diag emit failed, dropped", e)
        }
    }

    private fun reportAsync(code: String, text: String) {
        val s = scope ?: return
        s.launch {
            try {
                diag.report(code, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "diag report failed", e)
            }
        }
    }

    private fun startChildren() {
        val loop = buildUploadLoop()
        uploadLoop = loop
        supervisor.launch("sources") {
            graph.settings.changes
                .map { Triple(it.simulated, it.adapterAddress, it.obdProtocol) }
                .distinctUntilChanged()
                .collect { restartSources(graph.settings.snapshot()) }
        }
        supervisor.launch("uploader") { loop.run() }
        supervisor.launch("controls") {
            Controls.commands.collect {
                when (it) {
                    Controls.Command.RECONNECT_OBD -> currentObd?.retryNow()
                    Controls.Command.RETRY_UPLOAD -> uploadLoop?.resetBackoff()
                    is Controls.Command.ReadDtc -> requestDtc(it.id, clear = false)
                    is Controls.Command.ClearDtc -> requestDtc(it.id, clear = true)
                }
            }
        }
        supervisor.launch("upload-config") {
            graph.settings.changes
                .map { it.serverUrl to it.token }
                .distinctUntilChanged()
                .drop(1)
                .collect { loop.resetBackoff() }
        }
        supervisor.launch("sleep") {
            while (true) {
                delay(SLEEP_TICK_MS)
                if (sleepDetector.tick()) onResumed()
            }
        }
        supervisor.launch("health") {
            while (true) {
                safely("health") { emitHealth() }
                delay(HEALTH_EVERY_MS)
            }
        }
        supervisor.launch("gps-watch") {
            while (true) {
                delay(GPS_WATCH_TICK_MS)
                if (noFix.tick()) diag.report("gps.no_fix", "no GPS fix for more than 120 s")
            }
        }
        supervisor.launch("dropped-watch") {
            var last = graph.queue.droppedCount.value
            graph.queue.droppedCount.collect { now ->
                if (now > last) diag.report("queue.dropped", "dropped ${now - last} records")
                last = now
            }
        }
        supervisor.launch("status") {
            while (true) {
                // A listener can bind after the service has already entered the foreground.
                safely("flush pending diag") { diag.flushPending(pendingDiag) }
                Status.setQueueSize(graph.queue.size())
                Status.setDropped(graph.queue.droppedCount.value)
                notify(Status.queueSize.value)
                delay(NOTIFY_EVERY_MS)
            }
        }
    }

    /** Enters foreground with the types currently allowed; false if the service must stop. */
    private fun enterForeground(): Boolean {
        val btGranted = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val full = foregroundTypes(btGranted)
        val locationOnly = foregroundTypes(false)
        val attempts = if (full == locationOnly) listOf(full) else listOf(full, locationOnly)
        for (types in attempts) {
            try {
                startForeground(NOTIFICATION_ID, buildNotification(0), types)
                return true
            } catch (e: Exception) {
                Log.e(TAG, "startForeground failed (types=$types)", e)
                val msg = "startForeground: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
                Status.addError(msg)
                pendingDiag.add("service.foreground_failed", msg)
            }
        }
        // Last resort, so the system does not kill us for not calling startForeground.
        runCatching { startForeground(NOTIFICATION_ID, buildNotification(0)) }
        return false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started && !childrenStarted) {
            childrenStarted = true
            startCapture(intent?.action ?: "system")
        } else if (started) {
            scope?.launch { safely("flush pending diag") { diag.flushPending(pendingDiag) } }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        runCatching { unregisterReceiver(bluetoothReceiver) }
        if (networkCallbackRegistered) runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        scope?.cancel()
        scope = null
        synchronized(gpsLock) {
            gps?.stop()
            gps = null
        }
        if (started) Status.setServiceRunning(false)
        super.onDestroy()
    }

    private val motion by lazy { MotionTracker { graph.clocks.elapsedMs() } }

    private fun buildUploadLoop(): UploadLoop {
        val uploader = Uploader(
            queue = graph.queue,
            settings = graph.settings,
            http = graph.http,
            appVersion = BuildConfig.VERSION_NAME,
            offsets = {
                OffsetRecorder.usablePersisted(graph.dao.offsets()) + graph.sessionClock.offsets()
            },
            currentBoot = { graph.clocks.bootCount() },
            onCommands = ::handleCommands,
            onAcknowledged = { ids ->
                val run = capture
                if (run.session.id in ids) mark(run.session.id, Milestone.UPLOAD)
            },
        )
        return UploadLoop(
            uploadOnce = { uploader.uploadOnce() },
            remaining = { graph.queue.size() },
            onWaiting = { d -> Status.setNextUploadAt(d?.let { System.currentTimeMillis() + it }) },
            idleMs = { if (motion.isMoving()) UploadLoop.MOVING_IDLE_MS else UploadLoop.IDLE_MS },
            onOutcome = { o: UploadOutcome ->
                Status.recordUpload(System.currentTimeMillis(), o)
                if (o is UploadOutcome.Unauthorized) Log.w(TAG, "upload rejected: 401")
                onUploadOutcome(o)
            },
        )
    }

    private fun onUploadOutcome(o: UploadOutcome) {
        if (o is UploadOutcome.Sent) lastUploadOkMs = graph.clocks.elapsedMs()
        uploadDiag.onOutcome(o)?.let { (code, text) -> reportAsync(code, text) }
    }

    private suspend fun emitHealth() {
        val now = graph.clocks.elapsedMs()
        val inputs = healthProbe.read().copy(
            queuePending = try { graph.queue.size().toLong() } catch (e: Exception) { null },
            queueDroppedTotal = graph.queue.droppedCount.value.toLong(),
            uploadOkAgeS = lastUploadOkMs?.let { (now - it) / 1000 },
            uploadFailures = uploadDiag.takeFailures().toLong(),
            gpsFixAgeS = noFix.fixAgeS(),
            gpsAccM = lastAccM.takeIf { (noFix.fixAgeS() ?: Long.MAX_VALUE) <= 120 },
            obdState = if (currentObd == null) 0 else obdStateCode(Status.obd.value),
            serviceUptimeS = (now - serviceStartMs) / 1000,
        )
        val sess = capture.session
        graph.queue.add(
            HealthRecord(UUID.randomUUID().toString(), sess.id, sess.nextSeq(), 0, healthValues(inputs)),
            graph.clocks.stamp(),
        )
    }

    private fun handleCommands(commands: List<Command>) {
        for (c in commands) {
            when (c.type) {
                "read_dtc" -> requestDtc(c.id, clear = false)
                "clear_dtc" -> requestDtc(c.id, clear = true)
            }
        }
    }

    /** A read or clear asked by the server or by the "Averías" screen: both end up in [ObdSource]. */
    private fun requestDtc(id: String, clear: Boolean) {
        scope?.launch {
            safely(if (clear) "clear_dtc request" else "read_dtc request") {
                val obd = currentObd
                when {
                    obd == null -> failDtcRequest(id, if (clear) Events.DTC_CLEAR_FAILED else Events.DTC_SCAN_FAILED)
                    clear -> obd.requestDtcClear(id)
                    else -> obd.requestDtcScan(id)
                }
            }
        }
    }

    /** No ObdSource (simulated mode without OBD, adapter not configured): answer the request as a failure. */
    private suspend fun failDtcRequest(id: String, failedEvent: String) {
        if (!handledScans.add(id)) return
        emitEvent(capture.session, failedEvent, "$id obd_not_connected")
        uploadLoop?.resetBackoff() // the bot is waiting: do not sit out the upload interval
    }

    private val handledScans: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private suspend fun restartSources(snap: SettingsSnapshot) {
        restartGps(snap)
        restartObd(snap)
    }

    private fun restartGps(snap: SettingsSnapshot) {
        val s = scope ?: return
        synchronized(gpsLock) {
            if (!s.isActive) return
            gps?.stop()
            val source: GpsSource = if (snap.simulated) FakeGpsSource.fromAssets(this, s) else AndroidGpsSource(this, ::reportAsync)
            gps = source
            source.start { fix -> s.launch { safely("gps fix") { handleFix(fix) } } }
        }
    }

    private suspend fun restartObd(snap: SettingsSnapshot = graph.settings.snapshot()) = obdMutex.withLock {
        obdJob?.cancelAndJoin()
        obdJob = null
        currentObd = null
        if (scope?.isActive != true) return@withLock
        if (!snap.simulated && snap.adapterAddress.isBlank()) {
            Status.setObd(ObdState.Retrying("adapter not configured", 0))
            return@withLock
        }
        val ctx = this
        obdJob = supervisor.launch("obd") {
            // One log per OBD run, so the screen keeps the history across reconnect attempts.
            val elmLog = ElmLog(sink = Status::setObdLog)
            val obd = ObdSource(
                transportFactory = {
                    val inner = if (snap.simulated) FakeElmTransport() else BluetoothElmTransport(ctx, snap.adapterAddress)
                    LoggingElmTransport(inner, elmLog)
                },
                clocks = graph.clocks,
                emit = { record, stamp ->
                    noteDtc(record) // before the queue: a disk failure must not hide the outcome
                    graph.queue.add(record, stamp)
                    if (record is ObdRecord && record.values.keys.any { it != "voltage_v" }) {
                        mark(record.session_id, Milestone.OBD)
                    }
                    if (record is EventRecord && record.event in SCAN_RESULT_EVENTS) uploadLoop?.resetBackoff()
                },
                sessionProvider = { capture.session },
                protocolStore = graph.protocolStore,
                adapterAddress = snap.adapterAddress,
                protocolPreference = snap.obdProtocol,
                handledScans = handledScans,
                probeOnce = atppsProbed,
                // The simulator answers at once: pause as a real K-line step would take.
                cycleDelayMs = if (snap.simulated) SIM_STEP_MS else 1,
                onLive = { Status.mergeLiveObd(it, SystemClock.elapsedRealtime()) },
            )
            currentObd = obd
            coroutineScope {
                launch {
                    var prev: ObdState? = null
                    obd.state.collect {
                        if (prev is ObdState.Connected && it is ObdState.Retrying) {
                            Status.addError(StatusText.obdError(it.error).text)
                        }
                        prev = it
                        Status.setObd(it)
                    }
                }
                obd.run()
            }
        }
    }

    private suspend fun onResumed() {
        val fresh = Session()
        safely("resumed") {
            emitEvent(fresh, Events.SESSION_START, null)
            emitEvent(fresh, Events.RESUMED, null)
        }
        capture = StartupProgress(graph.clocks.elapsedMs(), fresh)
        Status.setSessionStart("resume", System.currentTimeMillis())
        scheduleStartupCheck(capture)
        noFix.onResume() // the monotonic clock advanced during sleep: not a GPS outage
        safely("health") { emitHealth() }
        uploadLoop?.resetBackoff() // first upload after deep sleep must not wait out an old backoff
        if (!graph.settings.simulated) safely("gps resume") { restartGps(graph.settings.snapshot()) }
        restartObd()
    }

    private fun mark(sessionId: String, kind: Milestone) {
        val run = capture
        val now = graph.clocks.elapsedMs()
        if (!run.mark(sessionId, kind, now)) return
        scope?.launch {
            safely("startup milestone") {
                val detail = "autostart.first_${kind.name.lowercase()} elapsed_ms=${now - run.startedMs}"
                emitEvent(run.session, Events.DIAG, detail)
            }
        }
    }

    /** One check per start or resume. No periodic restarts while GPS is unavailable in a garage. */
    private fun scheduleStartupCheck(run: StartupProgress) {
        scope?.launch {
            delay(90_000L)
            if (capture !== run) return@launch
            val missing = run.missing(graph.clocks.elapsedMs())
            val snap = graph.settings.snapshot()
            val summary = missing.joinToString(",").ifEmpty { "none" }
            safely("startup health") {
                emitEvent(run.session, Events.DIAG, "autostart.check missing=$summary")
            }
            if (Milestone.UPLOAD in missing && Status.lastUpload.value?.second !is UploadOutcome.Unauthorized) {
                uploadLoop?.resetBackoff()
            }
            if (Milestone.GPS in missing && !snap.simulated) safely("gps retry") { restartGps(snap) }
            if (Milestone.OBD in missing && currentObd != null && !snap.simulated) {
                if (Status.obd.value is ObdState.Retrying) currentObd?.retryNow()
                else safely("obd retry") { restartObd(snap) }
            }
        }
    }

    /** Runs [block]; failures (queue/disk) are logged and recorded instead of crashing the process. */
    private suspend fun safely(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$what failed", e)
            Status.addError("$what: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        }
    }

    private suspend fun handleFix(fix: GpsFix) {
        val stamp = graph.clocks.stamp()
        graph.offsetRecorder.onFix(stamp.bootCount, fix.utcMs, stamp.elapsedMs, fix.simulated)
        Status.setLastFix(fix, SystemClock.elapsedRealtime())
        noFix.onFix()
        lastAccM = fix.accM.takeIf { it < 9999.0 }
        motion.onFix(fix.speedMps)
        val sess = capture.session
        graph.queue.add(
            GpsRecord(
                id = UUID.randomUUID().toString(),
                session_id = sess.id,
                seq = sess.nextSeq(),
                ts = 0,
                lat = fix.lat,
                lon = fix.lon,
                acc_m = fix.accM,
                speed_mps = fix.speedMps,
                bearing = fix.bearing,
                alt_m = fix.altM,
            ),
            stamp,
        )
        if (fix.accM <= 50.0 && (fix.lat != 0.0 || fix.lon != 0.0)) mark(sess.id, Milestone.GPS)
        // The queue was waiting for this fix to know its time: send it now.
        if (!fix.simulated && Status.lastUpload.value?.second == UploadOutcome.Idle) uploadLoop?.resetBackoff()
    }

    private suspend fun emitEvent(sess: Session, event: String, detail: String?) {
        val stamp: Stamp = graph.clocks.stamp()
        val record = EventRecord(UUID.randomUUID().toString(), sess.id, sess.nextSeq(), 0, event, detail)
        noteDtc(record)
        graph.queue.add(record, stamp)
    }

    private fun noteDtc(record: Record) {
        Status.updateDtc { it.onRecord(record, System.currentTimeMillis()) }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Telemetría", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun buildNotification(pending: Int): Notification {
        val upload = Status.lastUpload.value?.second
        val gps = StatusText.gpsTone(
            Status.lastFix.value?.utcMs,
            Status.lastFixElapsedMs.value?.let { SystemClock.elapsedRealtime() - it },
        )
        val obd = StatusText.obdTone(Status.obd.value)
        val overall = StatusText.overall(Status.serviceRunning.value, gps, obd, StatusText.uploadTone(upload))
        fun mark(t: Tone) = if (t == Tone.OK) "✓" else "✗"
        val queued = when (pending) {
            0 -> "nada pendiente"
            1 -> "1 pendiente de enviar"
            else -> "$pending pendientes de enviar"
        }
        val text = if (upload is UploadOutcome.Unauthorized) "Token incorrecto (401)"
        else "GPS ${mark(gps)} · OBD ${mark(obd)} · $queued"
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(Palette.Accent.toArgb())
            .setContentTitle("Telemetría 307 · ${StatusText.overallLabel(overall)}")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun notify(pending: Int) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(pending))
    }

    private companion object {
        val SCAN_RESULT_EVENTS = setOf(Events.DTC_SCAN, Events.DTC_SCAN_FAILED, Events.DTC_CLEAR, Events.DTC_CLEAR_FAILED)
        const val TAG = "CarTrace"
        const val KEY_LAST_SCREEN_OFF = "last_screen_off_ms"
        const val KEY_LAST_EXIT_REPORTED = "last_exit_reported_ms"
        const val CHANNEL_ID = "telemetry"
        const val NOTIFICATION_ID = 307
        const val SIM_STEP_MS = 700L
        const val SLEEP_TICK_MS = 5_000L
        const val NOTIFY_EVERY_MS = 10_000L
        const val HEALTH_EVERY_MS = 300_000L
        const val GPS_WATCH_TICK_MS = 10_000L
    }
}
