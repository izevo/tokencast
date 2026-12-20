package dev.tokencast

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Internet path (Connect sheet, Home "Internet" tile): a Cloudflare quick tunnel to this phone's router.
 *
 * cloudflared (official linux-arm64 build, shipped as jniLibs/arm64-v8a/libcloudflared.so) cannot do its own DNS on
 * Android: Go's pure resolver looks for /etc/resolv.conf, which Android doesn't have. So the two steps that need DNS
 * happen here, with Android's resolver:
 *   1. POST https://api.trycloudflare.com/tunnel  -> hostname + tunnel credentials (a new random hostname each time);
 *   2. resolve region1/region2.v2.argotunnel.com  -> edge IPs (port 7844),
 * then cloudflared runs with TUNNEL_TOKEN and `--edge IP:7844`, forwarding to the router on 127.0.0.1:8080.
 * The router always checks the API key; the tunnel never points at llama-server's 8081.
 *
 * state(): "unavailable" (binary missing) | "off" | "starting" | "on" | "error: <reason>"
 * url:     the public https address while "on", else null
 *
 * The user's choice is kept in getSharedPreferences("tunnel") ("on"), so the tunnel comes back with the server:
 * ServerService calls resume(). While wanted, a watchdog restarts cloudflared when it exits or loses all its
 * edge connections, with backoff. Neither the API key nor the tunnel token is ever logged.
 */
object Tunnel {
    const val VERSION = "2026.12.2"          // pinned: the DNS workaround uses a hidden flag (--edge); test before bumping
    private const val API = "https://api.trycloudflare.com/tunnel"
    private val EDGE_HOSTS = listOf("region1.v2.argotunnel.com", "region2.v2.argotunnel.com")
    private const val EDGE_PORT = 7844
    private const val ORIGIN = "http://127.0.0.1:${Prefs.PORT}"   // the router: always needs the API key
    private const val BIN = "libcloudflared.so"
    private const val SP = "tunnel"
    private const val MIN_KEY = 32
    private const val REGISTER_TIMEOUT_MS = 45_000L
    private const val NOT_READY_LIMIT_MS = 120_000L

    @Volatile private var phase = "off"
    @Volatile private var publicUrl: String? = null
    @Volatile private var proc: Process? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var wanted = false
    @Volatile private var binMissing = false
    /** Last problem in plain words, while state() is "error: …". */
    @Volatile var error: String? = null; private set
    /** When the current tunnel registered (wall clock ms), 0 when not on. */
    @Volatile var since = 0L; private set
    /** Called (on a background thread) whenever state() or url changes. */
    @Volatile var onChange: (() -> Unit)? = null

    private val log = ArrayDeque<String>()

    fun state(): String = when {
        binMissing -> "unavailable"
        phase == "error" -> "error: ${error ?: "unknown"}"
        else -> phase
    }

    val url: String? get() = if (phase == "on") publicUrl else null

    /** The user's switch, kept across app and server restarts. */
    fun wanted(ctx: Context): Boolean = sp(ctx).getBoolean("on", false)

    /** The cloudflared lines kept for the Connect sheet / bug reports (no secrets). */
    fun logText(): String = synchronized(log) { log.joinToString("\n") }

    /** Turn the tunnel on (user action). Remembered, and returns at once; watch state(). */
    @Synchronized fun start(ctx: Context) {
        val app = ctx.applicationContext
        sp(app).edit().putBoolean("on", true).apply()
        wanted = true
        if (worker?.isAlive == true) return
        error = null; publicUrl = null; since = 0
        set("starting")
        worker = Thread({ run(app) }, "tc-tunnel").apply { isDaemon = true; start() }
    }

    /** Turn the tunnel off (user action). Remembered. */
    fun stop() {
        (appCtx ?: ServerService.appCtx)?.let { sp(it).edit().putBoolean("on", false).apply() }
        halt()
        error = null
        set("off")
    }

    /** Bring the tunnel back if the user left it on (call when the server service starts). */
    fun resume(ctx: Context) { if (wanted(ctx)) start(ctx) }

    /** Stop the process but keep the user's choice (the server is shutting down; resume() brings it back). */
    fun pause() {
        halt()
        set("off")
    }

    /** Test harness only: SIGKILL cloudflared as if it crashed; the watchdog should bring it back. */
    internal fun killForTest() { proc?.let { p -> pid(p)?.let { android.os.Process.killProcess(it) } } }

    // ---------- internals ----------

    @Volatile private var appCtx: Context? = null

    private fun sp(ctx: Context) = ctx.applicationContext.also { appCtx = it }.getSharedPreferences(SP, Context.MODE_PRIVATE)

    @Synchronized private fun halt() {
        wanted = false
        worker?.interrupt(); worker = null
        proc?.let { p -> proc = null; kill(p) }
        publicUrl = null; since = 0
    }

    private fun set(p: String) {
        val before = state() to url
        phase = p
        if (before != (state() to url)) runCatching { onChange?.invoke() }
    }

    private class Creds(val hostname: String, val token: String, val secret: String)

    private fun run(ctx: Context) {
        val me = Thread.currentThread()
        var backoff = 2_000L
        var creds: Creds? = null
        var http2 = false
        try {
            killStale(ctx)
            while (wanted && worker === me && !me.isInterrupted) {
                val bin = File(ctx.applicationInfo.nativeLibraryDir, BIN)
                if (!bin.canExecute()) { binMissing = true; fail("cloudflared is not in this build"); return }
                if (Prefs(ctx).apiKey.length < MIN_KEY) { fail("API key is too short for the internet; make a stronger key"); return }

                var registered = false
                var ranMs = 0L
                try {
                    if (phase != "error") set("starting")
                    val c = creds ?: requestTunnel().also { creds = it }
                    val edges = resolveEdges()
                    val t0 = SystemClock.elapsedRealtime()
                    registered = runOnce(ctx, bin, c, edges, http2)
                    ranMs = SystemClock.elapsedRealtime() - t0
                    if (!wanted || worker !== me) return
                    error = if (registered) "the tunnel dropped" else "Cloudflare did not accept the connection"
                } catch (e: InterruptedException) {
                    return
                } catch (e: Exception) {
                    if (!wanted || worker !== me) return
                    error = reason(e)
                }
                publicUrl = null; since = 0
                if (registered) {
                    // Same tunnel, same address: CastCode keeps working after a reconnect.
                    if (ranMs > 120_000) backoff = 2_000L
                } else {
                    // Never came up: next time try the other protocol, and after both failed, a fresh tunnel.
                    if (http2) creds = null
                    http2 = !http2
                }
                note("cloudflared: ${error}; retrying in ${backoff / 1000}s")
                set(if (registered) "starting" else "error")
                Thread.sleep(backoff)
                backoff = minOf(backoff * 2, 60_000L)
            }
        } catch (_: InterruptedException) {
        } finally {
            if (worker === me) { worker = null; proc?.let { kill(it) }; proc = null }
        }
    }

    private fun fail(msg: String) { error = msg; publicUrl = null; note("cloudflared: $msg"); set("error") }

    private fun reason(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "no internet (could not look up ${e.message ?: "Cloudflare"})"
        is java.net.SocketTimeoutException -> "Cloudflare did not answer in time"
        is java.io.IOException -> e.message ?: "network error"
        else -> e.message ?: e.javaClass.simpleName
    }

    /** Step 1: ask trycloudflare for a quick tunnel, with Android's DNS. */
    private fun requestTunnel(): Creds {
        val c = URL(API).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", "cloudflared/$VERSION")
            c.outputStream.use { }
            val code = c.responseCode
            if (code == 429) throw java.io.IOException("Cloudflare is rate-limiting new tunnels; try again later")
            if (code !in 200..299) throw java.io.IOException("Cloudflare refused a new tunnel (HTTP $code)")
            val body = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (!body.optBoolean("success")) throw java.io.IOException("Cloudflare refused a new tunnel")
            val r = body.getJSONObject("result")
            val host = r.getString("hostname")
            val secret = r.getString("secret")
            // cloudflared's token: base64 of {"a": account tag, "s": secret (already base64), "t": tunnel id}
            val tok = JSONObject().put("a", r.getString("account_tag")).put("s", secret).put("t", r.getString("id")).toString()
            return Creds(host, Base64.encodeToString(tok.toByteArray(), Base64.NO_WRAP), secret)
        } finally { c.disconnect() }
    }

    /** Step 2: Cloudflare's edge addresses, two per region, with Android's DNS. IPv4 first. */
    private fun resolveEdges(): Pair<List<String>, Int> {
        val all = EDGE_HOSTS.map { h -> InetAddress.getAllByName(h).toList() }
        val v4 = all.flatMap { it.filterIsInstance<Inet4Address>().take(2) }.map { "${it.hostAddress}:$EDGE_PORT" }
        if (v4.isNotEmpty()) return v4 to 4
        val v6 = all.flatMap { it.filterIsInstance<Inet6Address>().take(2) }.map { "[${it.hostAddress?.substringBefore('%')}]:$EDGE_PORT" }
        if (v6.isNotEmpty()) return v6 to 6
        throw java.net.UnknownHostException("Cloudflare's edge")
    }

    /** Step 3: run cloudflared until it exits (or the watchdog kills it). Returns whether it ever registered. */
    private fun runOnce(ctx: Context, bin: File, c: Creds, edges: Pair<List<String>, Int>, http2: Boolean): Boolean {
        val args = mutableListOf(bin.path, "tunnel", "--no-autoupdate", "--edge-ip-version", edges.second.toString())
        edges.first.forEach { args += listOf("--edge", it) }
        if (http2) args += listOf("--protocol", "http2")
        args += listOf("--metrics", "127.0.0.1:0", "--url", ORIGIN, "run")
        note("$ cloudflared " + args.drop(1).joinToString(" "))

        val pb = ProcessBuilder(args).redirectErrorStream(true).directory(ctx.filesDir)
        pb.environment().apply {
            put("HOME", ctx.filesDir.path)
            put("TUNNEL_TOKEN", c.token)
        }
        val pr = pb.start()
        // Turned off (or off and on again) while we were getting here: this run is stale, don't leave it behind.
        synchronized(this) {
            if (!wanted || worker !== Thread.currentThread()) { pr.destroyForcibly(); throw InterruptedException() }
            proc = pr
        }
        val pidFile = File(ctx.filesDir, "tunnel.pid")
        pid(pr)?.let { pidFile.writeText(it.toString()) }

        val regAt = AtomicLong(0L)
        val metricsAt = AtomicReference<String?>(null)
        val keyText = Prefs(ctx).apiKey
        val reader = Thread({
            runCatching {
                pr.inputStream.bufferedReader().forEachLine { raw ->
                    var line = raw.replace(c.token, "…").replace(c.secret, "…")
                    if (keyText.length >= 8) line = line.replace(keyText, "sk-tc-…")
                    keep(line)
                    if (line.contains(" ERR ") || line.contains(" WRN ") || line.contains("Registered tunnel connection")) ServerService.addLog("cloudflared: " + line.substringAfter("Z ", line))
                    Regex("metrics server on (127\\.0\\.0\\.1:\\d+)").find(line)?.let { metricsAt.set(it.groupValues[1]) }
                    if (line.contains("Registered tunnel connection") && proc === pr && regAt.compareAndSet(0L, SystemClock.elapsedRealtime())) {
                        publicUrl = "https://${c.hostname}"; since = System.currentTimeMillis(); error = null
                        set("on")
                    }
                }
            }
        }, "tc-tunnel-log").apply { isDaemon = true; start() }

        // Watchdog: must register in time, and must keep at least one edge connection.
        val started = SystemClock.elapsedRealtime()
        var notReadySince = 0L
        try {
            while (pr.isAlive) {
                if (pr.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) break
                val now = SystemClock.elapsedRealtime()
                if (regAt.get() == 0L) {
                    if (now - started > REGISTER_TIMEOUT_MS) { note("cloudflared: no edge connection after ${REGISTER_TIMEOUT_MS / 1000}s; restarting"); break }
                    continue
                }
                val m = metricsAt.get() ?: continue
                if (ready(m)) notReadySince = 0L
                else if (notReadySince == 0L) notReadySince = now
                else if (now - notReadySince > NOT_READY_LIMIT_MS) { note("cloudflared: lost all edge connections; restarting"); break }
            }
        } finally {
            if (proc === pr) proc = null
            kill(pr)
            reader.join(2000)
            pidFile.delete()
        }
        return regAt.get() != 0L
    }

    /** cloudflared's /ready: 200 while at least one edge connection is up. */
    private fun ready(metrics: String): Boolean = runCatching {
        val c = URL("http://$metrics/ready").openConnection() as HttpURLConnection
        c.connectTimeout = 2000; c.readTimeout = 3000
        val ok = c.responseCode == 200; c.disconnect(); ok
    }.getOrDefault(true) // can't ask: don't kill on that alone; process exit still counts

    private fun pid(p: Process): Int? = Regex("pid=(\\d+)").find(p.toString())?.groupValues?.get(1)?.toIntOrNull()

    private fun kill(p: Process) {
        if (!p.isAlive) return
        p.destroy()
        Thread { runCatching { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly() } }.apply { isDaemon = true; start() }
    }

    /** A cloudflared left over from a killed app process would keep a stale tunnel up. Our own uid may kill it. */
    private fun killStale(ctx: Context) {
        val f = File(ctx.filesDir, "tunnel.pid")
        val old = f.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull() ?: return
        val cmd = runCatching { File("/proc/$old/cmdline").readText() }.getOrDefault("")
        if (cmd.contains("libcloudflared")) { note("cloudflared: killing leftover pid $old"); android.os.Process.killProcess(old); Thread.sleep(500) }
        f.delete()
    }

    private fun keep(line: String) = synchronized(log) { log.addLast(line); while (log.size > 200) log.removeFirst() }

    private fun note(line: String) { keep(line); ServerService.addLog(line) }
}
