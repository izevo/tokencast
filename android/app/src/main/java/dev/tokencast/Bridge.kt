package dev.tokencast

import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

/**
 * Internet bridge to CastCode, for Wi-Fi routers that keep devices apart.
 * The phone dials out to the computer's https address (an OpenTunnel route), long-polls for model requests,
 * runs each against the phone's own router (127.0.0.1:8080, which checks the key like any client) and streams the
 * answer back in pieces. Nothing listens on the phone.
 * It also reports the phone's current addresses (POST /endpoints) so CastCode can move to USB, Wi-Fi or the tunnel.
 *
 * A job can only reach the local router: a fixed host and port, and paths under /v1/ (plus /health). The bridge
 * address must be a CastCode OpenTunnel route ([Pairing.tunnelUrl]); anything else is never dialled.
 */
object Bridge {
    @Volatile private var running = false
    @Volatile var connected = false; private set
    private val workers = mutableListOf<Thread>()
    /** Bumped by [stop]: a worker from an older generation exits even if a new [start] came quickly after. */
    @Volatile private var gen = 0
    /** Open connections, so [stop] can cut a long poll or a job in flight at once (revoking a pairing). */
    private val open = Collections.synchronizedSet(HashSet<HttpURLConnection>())

    private const val LOCAL_HOST = "127.0.0.1"
    private val methods = setOf("GET", "POST", "HEAD")
    /** Only these request headers are passed on; the key and the via marker are always set by the phone itself. */
    private val passHeaders = setOf("content-type", "accept")

    fun usable(prefs: Prefs) = prefs.castBridge.isNotEmpty() && prefs.castSecret.isNotEmpty() &&
        prefs.castBridge.endsWith("/bridge") && Pairing.tunnelUrl(prefs.castBridge.removeSuffix("/bridge"))

    @Synchronized fun start(prefs: Prefs) {
        if (running || prefs.castBridge.isEmpty()) return
        if (!usable(prefs)) { ServerService.addLog("tokencast: CastCode bridge address is not a CastCode route; ignoring it. Pair again."); return }
        running = true
        val g = gen
        repeat(2) { n -> workers += Thread({ loop(prefs, g) }, "tc-bridge-$n").apply { isDaemon = true; start() } }
        ServerService.addLog("tokencast: CastCode bridge on (${prefs.castName})")
    }

    @Synchronized fun stop() {
        gen++; running = false; connected = false; pushed = ""
        workers.forEach { it.interrupt() }; workers.clear()
        synchronized(open) { open.forEach { runCatching { it.disconnect() } }; open.clear() }
    }

    private fun live(g: Int) = running && g == gen

    private fun loop(prefs: Prefs, g: Int) {
        var backoff = 1000L
        while (live(g)) {
            val base = prefs.castBridge; val secret = prefs.castSecret
            if (base.isEmpty() || secret.isEmpty() || !usable(prefs)) break
            try {
                val c = open("$base/poll", secret).apply { readTimeout = 35_000 }
                try {
                    val code = c.responseCode
                    if (!live(g)) break
                    if (code == 403) { ServerService.addLog("tokencast: CastCode refused the bridge; pair again"); Thread.sleep(30_000); continue }
                    connected = true; backoff = 1000L
                    pushEndpoints(base, secret)
                    if (code == 204) continue
                    if (code != 200) throw java.io.IOException("poll answered $code")
                    val job = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    c.disconnect(); open.remove(c)
                    if (live(g)) serve(base, secret, job, g)
                } finally { c.disconnect(); open.remove(c) }
            } catch (_: InterruptedException) { break
            } catch (e: Exception) {
                if (!live(g)) break
                connected = false
                try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
                backoff = minOf(backoff * 2, 15_000L)
            }
        }
    }

    @Volatile private var pushed = ""

    /** Tells CastCode this phone's addresses when they change (tunnel on or off, new Wi-Fi) so it can pick a faster path. */
    private fun pushEndpoints(base: String, secret: String) {
        val now = runCatching { Pairing.candidates().toString() }.getOrNull() ?: return
        if (now == pushed) return
        pushed = now
        // keyHash lets CastCode ignore another phone that holds the same bridge secret (it would have another key).
        val key = ServerService.appCtx?.let { Prefs(it).apiKey } ?: return
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        val body = JSONObject().put("baseURLs", org.json.JSONArray(now)).put("port", Prefs.PORT).put("keyHash", hash)
            .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim())
        runCatching { post("$base/endpoints", secret, body.toString().toByteArray(), "application/json") }
    }

    private fun open(url: String, secret: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 30_000; instanceFollowRedirects = false
        setRequestProperty("x-bridge-secret", secret)
        open.add(this)
    }

    private fun post(url: String, secret: String, bytes: ByteArray, type: String = "application/octet-stream") {
        val c = open(url, secret)
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", type)
            c.setFixedLengthStreamingMode(bytes.size); c.outputStream.use { it.write(bytes) }; c.responseCode
        } finally { c.disconnect(); open.remove(c) }
    }

    /**
     * The local URL for a job's path, or null when the path is not allowed. Built from parts (fixed scheme, host and
     * port), so nothing in the path can turn into userinfo or another host; and the result is checked again.
     */
    internal fun localUrl(path: String): URL? {
        if (path.length > 2048 || !path.startsWith("/") || path.startsWith("//")) return null
        if (path.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it == '@' || it == '#' }) return null
        val p = path.substringBefore('?')
        if (".." in p || "%" in p) return null
        if (!(p.startsWith("/v1/") || p == "/health")) return null
        val u = runCatching { URL("http", LOCAL_HOST, Prefs.PORT, path) }.getOrNull() ?: return null
        return u.takeIf { it.host == LOCAL_HOST && it.port == Prefs.PORT && it.protocol == "http" && it.userInfo == null && it.path == p }
    }

    private fun serve(base: String, secret: String, job: JSONObject, g: Int) {
        val id = job.optString("id").takeIf { it.isNotEmpty() && it.length <= 64 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } } ?: return
        var error: String? = null
        try {
            val method = job.optString("method", "GET").uppercase()
            val url = localUrl(job.optString("path"))
            if (url == null || method !in methods) {
                post("$base/head/$id", secret, JSONObject().put("status", 403).put("headers", JSONObject().put("content-type", "application/json")).toString().toByteArray(), "application/json")
                post("$base/data/$id", secret, JSONObject().put("error", JSONObject().put("message", "The phone only answers model requests over the bridge")).toString().toByteArray())
                throw IllegalArgumentException("refused path")
            }
            val ctx = ServerService.appCtx ?: throw IllegalStateException("phone server is off")
            val local = url.openConnection() as HttpURLConnection
            open.add(local)
            try {
                local.instanceFollowRedirects = false
                local.requestMethod = method; local.connectTimeout = 5000; local.readTimeout = 600_000
                val h = job.optJSONObject("headers")
                h?.keys()?.forEach { k -> if (k.lowercase() in passHeaders) local.setRequestProperty(k, h.optString(k).filter { !it.isISOControl() }.take(256)) }
                local.setRequestProperty("Authorization", "Bearer ${Prefs(ctx).apiKey}")
                // Informational only: the router never relaxes anything for it (a LAN client could send it too).
                local.setRequestProperty("X-TokenCast-Via", "bridge")
                val body = Base64.decode(job.optString("body", ""), Base64.DEFAULT)
                if (body.isNotEmpty() && method == "POST") { local.doOutput = true; local.setFixedLengthStreamingMode(body.size); local.outputStream.use { it.write(body) } }
                val code = local.responseCode
                val headers = JSONObject()
                local.contentType?.let { headers.put("content-type", it) }
                post("$base/head/$id", secret, JSONObject().put("status", code).put("headers", headers).toString().toByteArray(), "application/json")
                val input = (if (code < 400) local.inputStream else local.errorStream)
                if (input != null) {
                    val buf = ByteArray(8192); val out = java.io.ByteArrayOutputStream()
                    var last = System.currentTimeMillis()
                    input.use {
                        while (live(g)) {
                            val n = it.read(buf); if (n < 0) break
                            out.write(buf, 0, n)
                            // Batch small stream pieces so each round trip carries a few tokens.
                            if (out.size() > 16_384 || System.currentTimeMillis() - last > 120) {
                                post("$base/data/$id", secret, out.toByteArray()); out.reset(); last = System.currentTimeMillis()
                            }
                        }
                    }
                    if (out.size() > 0 && live(g)) post("$base/data/$id", secret, out.toByteArray())
                }
            } finally { local.disconnect(); open.remove(local) }
        } catch (e: Exception) { error = e.message ?: "phone error" }
        if (live(g)) runCatching { post("$base/end/$id" + (error?.let { "?error=" + java.net.URLEncoder.encode(it.take(200), "UTF-8") } ?: ""), secret, ByteArray(0)) }
    }
}
