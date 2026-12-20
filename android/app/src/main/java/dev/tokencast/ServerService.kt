package dev.tokencast

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Always-on supervisor for llama.cpp's llama-server.
 *
 * The server runs as a child process inside a sticky foreground service that holds a wake lock
 * and Wi-Fi locks, so it keeps serving with the screen off. A supervisor thread restarts the
 * server if it crashes or stops answering /health. If Android kills the whole app, START_STICKY,
 * a restart alarm, the boot receiver and a 15-minute keep-alive job bring it back, as long as
 * the user left it switched on (Prefs.wantRunning).
 *
 * adb extras (test harness): model, key, threads, bthreads, ctx, parallel, spec, lan, pin, kvq8.
 */
class ServerService : Service() {

    data class Req(val at: Long, val promptTok: Int, val promptTps: Double, val genTok: Int, val genTps: Double)

    companion object {
        @Volatile var appCtx: Context? = null
        const val ACTION_START = "dev.tokencast.START"     // (re)start with current settings, switches it on
        const val ACTION_STOP = "dev.tokencast.STOP"       // switches it off
        const val ACTION_ENSURE = "dev.tokencast.ENSURE"   // start only if switched on and not running
        private const val CHANNEL = "server"
        private const val NOTE_ID = 1

        @Volatile var alive = false          // service is up (supervising)
        @Volatile var status = "Stopped"
        @Volatile var running = false        // llama-server process exists
        @Volatile var ready = false          // llama-server is answering
        /**
         * Something is being served right now: a request in flight through the router on :8080 (API clients, CastCode,
         * the bridge, the tunnel, the in-app chat), or llama-server reported a busy slot in the last few seconds (the
         * app samples /slots every second while it is open, which also covers its own speed test on :8081).
         * Boost, AutoTune and the updater all go by this.
         */
        val busy: Boolean get() = RouterServer.inflight.get() > 0 || System.currentTimeMillis() - slotsBusyAt < 3_000
        @Volatile private var slotsBusyAt = 0L
        /** Called with each /slots sample. */
        fun slotsBusy(b: Boolean) { if (b) slotsBusyAt = System.currentTimeMillis() }
        @Volatile var pid = -1
        @Volatile var startedAt = 0L         // this server process
        @Volatile var serviceSince = 0L      // this always-on session
        @Volatile var loadMs = 0L
        @Volatile var modelId = ""
        @Volatile var cpuMask = ""
        @Volatile var restarts = 0
        @Volatile var lastProblem = ""
        val log = ArrayDeque<String>()
        val recent = ArrayDeque<Req>()

        fun addLog(line: String) = synchronized(log) { log.addLast(line); while (log.size > 300) log.removeFirst() }
        fun logText(): String = synchronized(log) { log.joinToString("\n") }
        fun recentList(): List<Req> = synchronized(recent) { recent.toList().reversed() }

        private fun intent(ctx: Context, action: String) = Intent(ctx, ServerService::class.java).setAction(action)

        /** Switch on and (re)start with the current settings. */
        fun start(ctx: Context) { Prefs(ctx).wantRunning = true; fg(ctx, intent(ctx, ACTION_START)) }
        /** Switch off. */
        fun stop(ctx: Context) { Prefs(ctx).wantRunning = false; ctx.startService(intent(ctx, ACTION_STOP)) }
        /** Bring it back if it should be on (boot, keep-alive job, app open). */
        fun ensure(ctx: Context) { if (Prefs(ctx).wantRunning && !alive) fg(ctx, intent(ctx, ACTION_ENSURE)) }

        private fun fg(ctx: Context, i: Intent) = runCatching {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }.onFailure { addLog("tokencast: could not start from background (${it.javaClass.simpleName}); will retry") }

        fun fmtDuration(ms: Long): String {
            val s = ms / 1000; val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
            return when { d > 0 -> "${d}d ${h}h"; h > 0 -> "${h}h ${m}m"; m > 0 -> "${m}m"; else -> "${s}s" }
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()
    @Volatile private var proc: Process? = null
    @Volatile private var supervisor: Thread? = null
    @Volatile private var restartNow = false
    @Volatile private var stopping = false
    private lateinit var prefs: Prefs

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        appCtx = applicationContext
        super.onCreate()
        prefs = Prefs(this); prefs.tuneForThisPhone()
        if (Build.VERSION.SDK_INT >= 26)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Server", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService: must go foreground right away, whatever happens next.
        goForeground("Starting…")
        when (intent?.action) {
            ACTION_STOP -> { prefs.wantRunning = false; shutdown(); return START_NOT_STICKY }
            ACTION_START -> { prefs.wantRunning = true; stopping = false; applyExtras(intent); restartNow = true }
            else -> if (intent == null) addLog("tokencast: Android restarted the service; resuming")
        }
        if (!prefs.wantRunning) { shutdown(); return START_NOT_STICKY }
        alive = true
        if (serviceSince == 0L) serviceSince = System.currentTimeMillis()
        acquireLocks()
        runCatching { RouterServer.start(this, prefs.lan) }.onFailure { lastProblem = "Router could not start: ${it.message}"; addLog("tokencast: $lastProblem") }
        runCatching { Discovery.start(this) }
        Thread({ Router.refresh(this) }, "tc-catalog").start()
        Bridge.start(prefs)
        runCatching { Tunnel.resume(this) }
        if (supervisor?.isAlive != true) {
            restartNow = false
            supervisor = Thread({ supervise() }, "tc-supervisor").apply { start() }
        } else if (restartNow) {
            proc?.destroy() // supervisor relaunches with the new settings
        }
        return START_STICKY
    }

    /** User swiped TokenCast away from Recents. The service normally survives; on aggressive ROMs it may not. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (prefs.wantRunning) scheduleRevive(3_000)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (prefs.wantRunning && !stopping) { addLog("tokencast: service destroyed by system; scheduling revive"); scheduleRevive(5_000) }
        AutoTune.cancel()
        killProc(); releaseLocks(); alive = false
        RouterServer.stop(); runCatching { Discovery.stop() }
        super.onDestroy()
    }

    private fun shutdown() {
        stopping = true
        Bridge.stop()
        runCatching { Tunnel.pause() } // keeps the user's choice; resume() brings it back with the server
        AutoTune.cancel()
        RouterServer.stop(); runCatching { Discovery.stop() }
        supervisor?.interrupt(); supervisor = null
        killProc(); releaseLocks(); Boost.stop()
        alive = false; running = false; ready = false; slotsBusyAt = 0L; pid = -1
        status = "Stopped"; serviceSince = 0L
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun scheduleRevive(delayMs: Long) {
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getForegroundService(this, 7, intent(this, ACTION_ENSURE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val at = SystemClock.elapsedRealtime() + delayMs
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
    }

    private fun applyExtras(i: Intent) {
        i.getStringExtra("model")?.let { prefs.modelId = it }
        i.getStringExtra("key")?.takeIf { it.length >= 16 }?.let { prefs.apiKey = it }
        if (i.hasExtra("threads")) prefs.threads = i.getIntExtra("threads", prefs.threads)
        if (i.hasExtra("bthreads")) prefs.batchThreads = i.getIntExtra("bthreads", prefs.batchThreads)
        if (i.hasExtra("ctx")) prefs.ctx = i.getIntExtra("ctx", prefs.ctx)
        if (i.hasExtra("parallel")) prefs.parallel = i.getIntExtra("parallel", prefs.parallel)
        if (i.hasExtra("spec")) prefs.spec = i.getBooleanExtra("spec", prefs.spec)
        if (i.hasExtra("lan")) prefs.lan = i.getBooleanExtra("lan", prefs.lan)
        if (i.hasExtra("pin")) prefs.pinBigCores = i.getBooleanExtra("pin", prefs.pinBigCores)
        if (i.hasExtra("extra")) prefs.extraArgs = i.getStringExtra("extra") ?: ""
        if (i.hasExtra("kvq8")) prefs.kvQ8 = i.getBooleanExtra("kvq8", prefs.kvQ8)
    }

    // ---------- supervisor ----------

    private fun supervise() {
        var backoff = 2_000L
        while (prefs.wantRunning && !Thread.currentThread().isInterrupted) {
            val launchedAt = SystemClock.elapsedRealtime()
            val code = try { runOnce() } catch (e: InterruptedException) { break } catch (e: Exception) {
                lastProblem = "Failed to start: ${e.message}"; addLog("tokencast: $lastProblem"); -1
            }
            if (!prefs.wantRunning || Thread.currentThread().isInterrupted) break
            if (restartNow) { restartNow = false; backoff = 2_000L; continue } // settings change, not a crash
            if (code == -2) { // no model: nothing to supervise
                status = "Download a model first"; updateNote(status)
                try { Thread.sleep(30_000) } catch (e: InterruptedException) { break }
                continue
            }
            // Unexpected exit: count it and come back, slower if it keeps crashing.
            restarts++; prefs.totalRestarts = prefs.totalRestarts + 1
            if (SystemClock.elapsedRealtime() - launchedAt > 120_000) backoff = 2_000L
            lastProblem = "Server exited (code $code); restarting in ${backoff / 1000}s"
            addLog("tokencast: $lastProblem"); status = "Restarting…"; updateNote(status)
            try { Thread.sleep(backoff) } catch (e: InterruptedException) { break }
            backoff = minOf(backoff * 2, 60_000L)
        }
    }

    /** Launches llama-server and blocks until it exits. Returns the exit code (-2 = no model). */
    private fun runOnce(): Int {
        val model = Models.byId(this, prefs.modelId)
        if (model == null || !Models.isReady(this, model)) return -2
        killStale()

        val bin = File(applicationInfo.nativeLibraryDir, "libllama_server.so")
        cpuMask = if (prefs.pinBigCores) Device.bigCoreMask() else ""
        val kv = if (prefs.kvQ8) "q8_0" else "f16"
        val args = mutableListOf(
            bin.path,
            "-m", Models.file(this, model).path,
            "-a", model.id,
            "--host", "127.0.0.1", // the router on :8080 is the public door
            "--port", Prefs.LLAMA_PORT.toString(),
            // From a 0600 file, not the command line, where any process could read it from /proc/<pid>/cmdline.
            "--api-key-file", keyFile().path,
            "-t", prefs.threads.toString(),
            "-tb", prefs.batchThreads.toString(),
            "-c", prefs.ctx.toString(),
            "-np", prefs.parallel.toString(), "--kv-unified",
            "-fa", "on", "-ctk", kv, "-ctv", kv,
            "--cache-reuse", "256",
            "--jinja", "--metrics", "--no-webui",
            "--threads-http", "4",
        )
        if (cpuMask.isNotEmpty()) args += listOf("-C", cpuMask, "--cpu-strict", "1")
        if (prefs.spec) args += listOf("--spec-type", "ngram-mod")
        // Advanced: extra llama-server flags (set by adb: --es extra "--poll 100"), for tuning on a new phone.
        prefs.extraArgs.trim().takeIf { it.isNotEmpty() }?.let { args += it.split(Regex("\\s+")) }

        addLog("$ llama-server " + args.drop(1).joinToString(" ").replace(prefs.apiKey, "sk-tc-…"))
        modelId = model.id; ready = false; running = true
        status = "Loading ${model.name}…"; updateNote(status)
        startedAt = System.currentTimeMillis(); loadMs = 0

        val pb = ProcessBuilder(args).redirectErrorStream(true).directory(filesDir)
        pb.environment()["HOME"] = filesDir.path
        val pr = pb.start()
        proc = pr
        pid = Regex("pid=(\\d+)").find(pr.toString())?.groupValues?.get(1)?.toInt() ?: -1
        File(filesDir, "server.pid").writeText(pid.toString())
        Boost.start(this, pid)

        val reader = Thread({ readOutput(pr) }, "tc-log").apply { start() }
        val watchdog = Thread({ watch(pr) }, "tc-watchdog").apply { start() }
        val code = try { pr.waitFor() } finally {
            // Also when shutdown() interrupts us: Boost must not outlive the server it boosts, nor the bench.
            Boost.stop(); AutoTune.cancel()
            watchdog.interrupt()
            if (pr.isAlive) { pr.destroy(); runCatching { Thread.sleep(1500) }; if (pr.isAlive) pr.destroyForcibly() }
        }
        reader.join(2000)
        if (proc === pr) proc = null
        prefs.servingMs = prefs.servingMs + (System.currentTimeMillis() - startedAt)
        running = false; ready = false; pid = -1
        File(filesDir, "server.pid").delete()
        return code
    }

    private val promptRe = Regex("prompt eval time =\\s*([0-9.]+) ms /\\s*(\\d+) tokens.*?([0-9.]+) tokens per second")
    private val evalRe = Regex("(?<!prompt )\\beval time =\\s*([0-9.]+) ms /\\s*(\\d+) tokens.*?([0-9.]+) tokens per second")

    private fun readOutput(pr: Process) {
        var pTok = 0; var pTps = 0.0
        // Stopping the server closes this stream under us; that must not crash the app.
        runCatching {
            pr.inputStream.bufferedReader().forEachLine { line ->
                addLog(line)
                promptRe.find(line)?.let { pTok = it.groupValues[2].toInt(); pTps = it.groupValues[3].toDouble() }
                evalRe.find(line)?.let {
                    val r = Req(System.currentTimeMillis(), pTok, pTps, it.groupValues[2].toInt(), it.groupValues[3].toDouble())
                    synchronized(recent) { recent.addLast(r); while (recent.size > 50) recent.removeFirst() }
                    prefs.totalRequests = prefs.totalRequests + 1
                    prefs.totalTokensOut = prefs.totalTokensOut + r.genTok
                    prefs.totalTokensIn = prefs.totalTokensIn + r.promptTok
                    pTok = 0; pTps = 0.0
                }
            }
        }
    }

    /** Kills the server if it stops answering, so the supervisor can restart it. Also refreshes the notification. */
    private fun watch(pr: Process) {
        var fails = 0; var tick = 0
        var lastThermal = ""
        val model = Models.byId(this, prefs.modelId)
        try {
            // Ready = answering /health (log wording changes between llama.cpp versions; the API doesn't).
            while (pr.isAlive && !ready) {
                Thread.sleep(500)
                if (health()) {
                    ready = true; loadMs = System.currentTimeMillis() - startedAt
                    status = "Running"; lastProblem = ""
                    model?.let { updateNote(noteText(it)) }
                    // First run of this model on this phone: time the thread layouts once, restart if a faster one wins.
                    if (model != null && !AutoTune.tunedFor(this, model.id) && prefs.extraArgs.isBlank() && AutoTune.powerOk(this)) Thread({
                        try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
                        if (busy || !prefs.wantRunning || stopping) return@Thread
                        val before = prefs.threads to prefs.pinBigCores
                        val pick = AutoTune.run(this, model)
                        if (pick != null && (pick.threads to pick.pin) != before && prefs.wantRunning) {
                            addLog("tokencast: tuned for this phone: ${pick.threads} threads${if (pick.pin) " on the fast cores" else ""}, %.0f tok/s; restarting".format(pick.tps))
                            start(this)
                        }
                    }, "tc-tune").start()
                } else if (System.currentTimeMillis() - startedAt > 180_000) {
                    addLog("tokencast: model load took over 3 min; restarting"); pr.destroy(); return
                }
            }
            while (pr.isAlive) {
                Thread.sleep(10_000)
                val ok = health()
                fails = if (ok) 0 else fails + 1
                if (fails >= 3) { lastProblem = "Server stopped answering; restarting"; addLog("tokencast: $lastProblem"); pr.destroy(); return }
                val th = Device.thermal(this)
                if (th != lastThermal) { if (lastThermal.isNotEmpty()) addLog("tokencast: phone is now $th"); lastThermal = th }
                if (++tick % 3 == 0 && model != null) updateNote(noteText(model))
            }
        } catch (_: InterruptedException) {}
    }

    /** llama-server's key, in a file only this app can read (mode 0600), rewritten on every launch. */
    private fun keyFile(): File {
        val f = File(filesDir, "llama.key")
        val tmp = File(filesDir, "llama.key.tmp")
        tmp.delete(); tmp.createNewFile()
        runCatching { android.system.Os.chmod(tmp.path, "600".toInt(8)) }
        tmp.writeText(prefs.apiKey + "\n")
        if (!tmp.renameTo(f)) { f.writeText(prefs.apiKey + "\n"); tmp.delete() }
        runCatching { android.system.Os.chmod(f.path, "600".toInt(8)) }
        return f
    }

    private fun health(): Boolean = runCatching {
        val c = URL("http://127.0.0.1:${Prefs.LLAMA_PORT}/health").openConnection() as HttpURLConnection
        c.connectTimeout = 1000; c.readTimeout = 8000
        val code = c.responseCode; c.disconnect(); code == 200
    }.getOrDefault(false)

    /** A server left over from a killed app process would hold the port. Our own uid may kill it. */
    private fun killStale() {
        val f = File(filesDir, "server.pid")
        val old = f.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull() ?: return
        val cmd = runCatching { File("/proc/$old/cmdline").readText() }.getOrDefault("")
        if (cmd.contains("libllama_server")) { addLog("tokencast: killing leftover server pid $old"); android.os.Process.killProcess(old); Thread.sleep(800) }
        f.delete()
    }

    private fun killProc() {
        val pr = proc ?: return
        proc = null
        pr.destroy()
        Thread { Thread.sleep(3000); if (pr.isAlive) pr.destroyForcibly() }.start()
    }

    // ---------- locks & notification ----------

    private fun acquireLocks() {
        if (wake?.isHeld != true) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tokencast:server").apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLocks.isEmpty()) {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val modes = if (Build.VERSION.SDK_INT >= 29) listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
                        else listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            modes.forEach { m -> runCatching { wifiLocks += wm.createWifiLock(m, "tokencast:server$m").apply { setReferenceCounted(false); acquire() } } }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wake?.isHeld == true) wake?.release() }; wake = null
        wifiLocks.forEach { runCatching { if (it.isHeld) it.release() } }; wifiLocks.clear()
    }

    private fun noteText(m: Model): String {
        val ip = if (prefs.lan) Device.wifiIp() ?: "no Wi-Fi" else "this phone only"
        return "${m.name} on $ip:${Prefs.PORT}"
    }

    private fun updateNote(text: String) = runCatching {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, buildNote(text))
    }

    private fun buildNote(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setContentTitle(if (ready) "TokenCast is on" else "TokenCast is starting").setContentText(text)
            .setSmallIcon(R.drawable.ic_stat).setContentIntent(open).setOngoing(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    private fun goForeground(text: String) {
        val n = buildNote(text)
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, n)
    }
}
