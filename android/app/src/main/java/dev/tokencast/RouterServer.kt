package dev.tokencast

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The front door on port 8080: one address and one API key for the phone's own model and every free cloud provider
 * the user added. llama-server itself listens on 127.0.0.1:8081 behind it.
 *
 * Model "auto" (or any name we don't know) goes to the first cloud provider with free quota left; a rate limit or
 * error moves on to the next one, and when the cloud is out the phone's own model answers. "provider/model" asks for
 * one cloud model (still falling back), "local" or the local model's id stays on the phone. Everything that isn't a
 * chat request (completions, embeddings, health, metrics) goes straight to llama-server, unchanged.
 */
object RouterServer {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var boundLan = false
    private lateinit var ctx: Context

    /** At most this many connections are handled at once; more are turned away at once instead of each pinning a thread. */
    private const val MAX_CONNS = 48
    /** Per client address. Loopback carries the bridge, adb forward, the tunnel and the in-app chat, so it gets more. */
    private const val MAX_PER_IP = 12
    private const val MAX_PER_LOOPBACK = 32
    /** Until the request line and headers are in: a client that dribbles bytes is dropped after this long. */
    private const val HEADER_MS = 10_000
    private val pool = ThreadPoolExecutor(0, MAX_CONNS, 30, TimeUnit.SECONDS, SynchronousQueue()) { r -> Thread(r, "tc-router").apply { isDaemon = true } }
    private val perIp = ConcurrentHashMap<String, AtomicInteger>()

    /** Requests being served right now (after the key checked out). Read by [ServerService.busy] and the updater. */
    val inflight = AtomicInteger()
    /** When a request last started or finished (ms). The updater waits for a quiet spell after it. */
    @Volatile var lastActivity = 0L; private set
    /** New requests are answered 503 + Retry-After until then (ms); the updater sets it for the moment it replaces the app. */
    @Volatile private var heldUntil = 0L
    fun hold(ms: Long) { heldUntil = System.currentTimeMillis() + ms }
    fun release() { heldUntil = 0L }

    /** Wrong keys per client address: 5 within 10 minutes locks that address out with 429 for 15 minutes. */
    private class Strikes(var count: Int, var first: Long, var lockedUntil: Long)
    private val strikes = ConcurrentHashMap<String, Strikes>()
    private const val STRIKE_LIMIT = 5
    private const val STRIKE_WINDOW = 10 * 60_000L
    private const val LOCKOUT = 15 * 60_000L

    /** llama.cpp sampling knobs that cloud providers don't know and some reject with a 400. */
    private val localOnly = listOf("chat_template_kwargs", "cache_prompt", "top_k", "min_p", "typical_p", "repeat_penalty",
        "repeat_last_n", "dry_multiplier", "dry_base", "dry_allowed_length", "dry_penalty_last_n", "mirostat", "mirostat_tau",
        "mirostat_eta", "ignore_eos", "n_predict", "id_slot", "samplers", "n_probs", "slot_id", "xtc_probability", "xtc_threshold")

    @Synchronized fun start(c: Context, lan: Boolean) {
        ctx = c.applicationContext
        if (server?.isClosed == false && boundLan == lan) return
        stop()
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress(), Prefs.PORT), 64)
        server = s; boundLan = lan
        Thread({
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (_: IOException) { break }
                val ip = sock.inetAddress?.hostAddress ?: "?"
                val n = perIp.compute(ip) { _, c -> (c ?: AtomicInteger()).apply { incrementAndGet() } }!!.get()
                val cap = if (sock.inetAddress?.isLoopbackAddress == true) MAX_PER_LOOPBACK else MAX_PER_IP
                fun done() { perIp.computeIfPresent(ip) { _, c -> if (c.decrementAndGet() <= 0) null else c } }
                if (n > cap) { done(); busyClose(sock); continue }
                try {
                    pool.execute { try { runCatching { handle(sock) } } finally { runCatching { sock.close() }; done() } }
                } catch (_: RejectedExecutionException) { done(); busyClose(sock) }
            }
        }, "tc-router-accept").apply { isDaemon = true; start() }
        ServerService.addLog("tokencast: router listening on ${if (lan) "0.0.0.0" else "127.0.0.1"}:${Prefs.PORT}")
    }

    @Synchronized fun stop() { runCatching { server?.close() }; server = null }

    /** Turned away for lack of room: a short 503 written from the accept thread, never blocking it for long. */
    private fun busyClose(sock: Socket) {
        runCatching {
            sock.soTimeout = 1000; sock.setSoLinger(true, 0)
            sock.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }
        runCatching { sock.close() }
    }

    // ---------- HTTP plumbing ----------

    private class Req(val method: String, val path: String, val headers: Map<String, String>, var body: ByteArray = ByteArray(0))
    private const val MAX_BODY = 16 shl 20

    private fun readReq(inp: InputStream): Req? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        val deadline = System.currentTimeMillis() + HEADER_MS
        while (true) {
            val b = inp.read(); if (b < 0) return null
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0d0a0d0a) break
            if (head.size() > 65536 || System.currentTimeMillis() > deadline) return null
        }
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val parts = lines[0].split(" "); if (parts.size < 2) return null
        val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return Req(parts[0].uppercase(), parts[1], headers)
    }

    /** Reads the body; called only after the API key checked out. Null when it is too big. */
    private fun readBody(inp: InputStream, headers: Map<String, String>): ByteArray? = when {
        headers["transfer-encoding"]?.contains("chunked", true) == true -> readChunked(inp)
        else -> {
            val n = headers["content-length"]?.toIntOrNull() ?: 0
            if (n < 0 || n > MAX_BODY) null
            else ByteArray(n).also { var off = 0; while (off < n) { val r = inp.read(it, off, n - off); if (r < 0) break; off += r } }
        }
    }

    private fun readChunked(inp: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        fun line(): String { val sb = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }; return sb.toString() }
        while (true) {
            val n = line().substringBefore(';').trim().toIntOrNull(16) ?: 0
            if (n == 0) { line(); break }
            if (n < 0 || out.size() + n > MAX_BODY) return null
            val buf = ByteArray(n); var off = 0
            while (off < n) { val r = inp.read(buf, off, n - off); if (r < 0) break; off += r }
            out.write(buf, 0, off); line()
        }
        return out.toByteArray()
    }

    private fun cors() = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\n"

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, extra: String = "") {
        out.write(("HTTP/1.1 $code ${reason(code)}\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n${cors()}${extra}Connection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }
    private fun json(out: OutputStream, code: Int, o: JSONObject) = send(out, code, "application/json", o.toString().toByteArray())
    private fun error(out: OutputStream, code: Int, msg: String, type: String = "router_error") =
        json(out, code, JSONObject().put("error", JSONObject().put("message", msg).put("type", type).put("code", code)))
    private fun reason(c: Int) = when (c) {
        200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; 422 -> "Unprocessable Entity"
        429 -> "Too Many Requests"; 500 -> "Internal Server Error"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"
        else -> "Status"
    }
    private val methods = setOf("GET", "POST", "HEAD", "OPTIONS", "PUT", "DELETE")

    /** Constant-time: how long the comparison takes says nothing about how much of the key was right. */
    private fun keyOk(given: String?, key: String) =
        given != null && MessageDigest.isEqual(given.toByteArray(), key.toByteArray())

    /** The address a wrong key is counted against. Tunnel requests arrive from cloudflared on loopback with the real
     *  client in CF-Connecting-IP (set by Cloudflare's edge); everything else is the socket's peer. */
    private fun clientOf(sock: Socket, headers: Map<String, String>): String {
        val peer = sock.inetAddress
        val cf = headers["cf-connecting-ip"]?.trim()?.take(64)
        return if (peer?.isLoopbackAddress == true && !cf.isNullOrEmpty()) "cf:$cf" else peer?.hostAddress ?: "?"
    }

    /** Records a wrong key; true when the address is (now) locked out. */
    private fun strike(who: String): Boolean {
        val now = System.currentTimeMillis()
        if (strikes.size > 4096) strikes.entries.removeIf { it.value.lockedUntil < now && now - it.value.first > STRIKE_WINDOW }
        val s = strikes.compute(who) { _, old ->
            when {
                old == null || (old.lockedUntil < now && now - old.first > STRIKE_WINDOW) -> Strikes(1, now, 0)
                else -> old.apply { count++ }
            }
        }!!
        if (s.count >= STRIKE_LIMIT && s.lockedUntil < now) {
            s.lockedUntil = now + LOCKOUT
            ServerService.addLog("tokencast: $STRIKE_LIMIT wrong API keys from ${who.removePrefix("cf:")}; refusing it for 15 minutes")
        }
        return s.lockedUntil > now
    }
    private fun lockedOut(who: String) = (strikes[who]?.lockedUntil ?: 0L) > System.currentTimeMillis()

    // ---------- routing ----------

    private fun handle(sock: Socket) {
        // Short timeout until the headers are in and the key checked out, so idle or dribbling sockets don't pin threads.
        sock.soTimeout = HEADER_MS; sock.tcpNoDelay = true
        val inp = BufferedInputStream(sock.getInputStream()); val out = sock.getOutputStream()
        val req = readReq(inp) ?: return
        // Only plain absolute paths: "@host" or "//host" would point the local proxy somewhere else.
        if (!req.path.startsWith("/") || req.path.startsWith("//") || '@' in req.path.substringBefore('?')) { error(out, 400, "Bad path"); return }
        if (req.method !in methods) { error(out, 405, "Method not allowed"); return }
        val path = req.path.substringBefore('?')
        if (req.method == "OPTIONS") { send(out, 204, "text/plain", ByteArray(0)); return }

        val prefs = Prefs(ctx)
        val given = req.headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim() ?: req.headers["x-api-key"]
        if (path != "/health") {
            val who = clientOf(sock, req.headers)
            // A wrong key counts against the address; the right key always gets in (a 192-bit key can't be guessed,
            // and a neighbour on the same NAT must not be able to lock the owner out).
            if (!keyOk(given, prefs.apiKey)) {
                if (lockedOut(who) || strike(who)) send(out, 429, "application/json",
                    JSONObject().put("error", JSONObject().put("message", "Too many wrong API keys. Try again in 15 minutes.").put("type", "authentication_error").put("code", 429)).toString().toByteArray(),
                    "Retry-After: 900\r\n")
                else error(out, 401, "Invalid API Key", "authentication_error")
                return
            }
            strikes.remove(who)
        }
        req.body = readBody(inp, req.headers) ?: run { error(out, 413, "Request too large"); return }
        sock.soTimeout = 120_000

        if (path == "/health" || path == "/v1/models" || path == "/models") {
            when {
                path == "/health" && !ServerService.ready ->
                    if (Router.active(ctx).isNotEmpty()) json(out, 200, JSONObject().put("status", "ok").put("router", true))
                    else error(out, 503, "Loading model", "unavailable_error")
                path == "/health" -> proxyLocal(req, out, req.body)
                else -> json(out, 200, models())
            }
            return
        }
        // Counted before the hold check, so the updater (which sets the hold, then reads the count) never misses one.
        inflight.incrementAndGet(); lastActivity = System.currentTimeMillis()
        try {
            if (heldUntil > System.currentTimeMillis()) {
                send(out, 503, "application/json", JSONObject().put("error", JSONObject().put("message", "TokenCast is updating. Try again in a minute.")
                    .put("type", "unavailable_error").put("code", 503)).toString().toByteArray(), "Retry-After: 60\r\n")
                return
            }
            when {
                req.method == "POST" && (path == "/v1/chat/completions" || path == "/chat/completions") -> chat(req, out)
                else -> proxyLocal(req, out, req.body)
            }
        } finally { inflight.decrementAndGet(); lastActivity = System.currentTimeMillis() }
    }

    private fun models(): JSONObject {
        val data = JSONArray()
        fun add(id: String, owner: String, ctxLen: Int? = null) = data.put(JSONObject().put("id", id).put("object", "model").put("owned_by", owner).apply { ctxLen?.let { put("context_length", it) } })
        val active = Router.active(ctx)
        if (active.isNotEmpty()) add(Router.AUTO, "tokencast-router", active.flatMap { it.models }.maxOfOrNull { it.context })
        if (ServerService.ready) add(ServerService.modelId, "this-phone", Prefs(ctx).ctx)
        active.forEach { p -> p.models.forEach { add("${p.id}/${it.id}", p.name, it.context) } }
        return JSONObject().put("object", "list").put("data", data)
    }

    private fun isLocal(model: String) = model == "local" || model == ServerService.modelId || Models.byId(ctx, model) != null

    private fun chat(req: Req, out: OutputStream) {
        val body = runCatching { JSONObject(String(req.body)) }.getOrNull() ?: run { error(out, 400, "Body is not JSON"); return }
        val model = body.optString("model", Router.AUTO)
        val id = RouterEvents.nextId()
        val promptTokens = req.body.size / 4
        RouterEvents.emit(RouterEvents.Start(id, System.currentTimeMillis(), promptTokens, body.optBoolean("stream", false)))
        val active = Router.active(ctx)
        // No cloud providers, or the caller asked for the phone: exactly what llama-server would do.
        if (active.isEmpty() || isLocal(model)) { local(req, out, body, fellBack = false, why = "", id = id); return }

        val needTools = (body.optJSONArray("tools")?.length() ?: 0) > 0
        val chain = mutableListOf<Pair<Router.Provider, Router.PModel>>()
        if ('/' in model) {
            val pid = model.substringBefore('/'); val mid = model.substringAfter('/')
            Router.byId(ctx, pid)?.takeIf { Router.isOn(ctx, it.id) }?.let { p -> chain += p to (p.models.firstOrNull { it.id == mid } ?: Router.PModel(mid, mid, 32768, true)) }
        } else active.forEach { p -> p.models.firstOrNull { it.id == model }?.let { chain += p to it } }
        Router.candidates(ctx, promptTokens, needTools).forEach { c -> if (chain.none { it.first.id == c.first.id }) chain += c }

        val skipped = mutableListOf<String>()
        var tries = 0
        for ((p, m) in chain) {
            val now = System.currentTimeMillis()
            if ((Router.cooldown[p.id] ?: 0) > now || (Router.cooldown["${p.id}/${m.id}"] ?: 0) > now) continue
            if (++tries > 6) break // keep the wait short; the phone answers next
            // No-key providers get no Authorization header at all.
            val key = if (p.noKey) "" else Router.key(ctx, p.id) ?: continue
            val b = JSONObject(body.toString()); localOnly.forEach { b.remove(it) }; b.put("model", m.id)
            val payload = b.toString().toByteArray()
            val t0 = System.currentTimeMillis()
            RouterEvents.emit(RouterEvents.Attempt(id, t0, p.id, m.id))
            val c = try {
                (URL("${Router.url(ctx, p)}/chat/completions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 120_000
                    setFixedLengthStreamingMode(payload.size)
                    setRequestProperty("Content-Type", "application/json")
                    if (key.isNotEmpty()) setRequestProperty("Authorization", "Bearer $key")
                    setRequestProperty("User-Agent", "tokencast-android"); p.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    outputStream.use { it.write(payload) }
                }
            } catch (e: IOException) { fail(p, m, 0, "", null, e.message, id); skipped += p.name; continue }
            val code = try { c.responseCode } catch (e: IOException) { fail(p, m, 0, "", null, e.message, id); skipped += p.name; continue }
            if (code !in 200..299) {
                val err = runCatching { (c.errorStream ?: c.inputStream).bufferedReader().use { it.readText() } }.getOrDefault("")
                fail(p, m, code, err, c.getHeaderField("retry-after"), null, id, c.getHeaderField("x-should-retry") == "false"); if (p.name !in skipped) skipped += p.name; c.disconnect(); continue
            }
            val fellBack = skipped.isNotEmpty()
            val tokens = pipe(c, out, req.body.size, p.name, m.id, fellBack, Flow(id, p.id, t0))
            Router.lastError.remove(p.id)
            Router.record(ctx, p.id, tokens)
            val end = System.currentTimeMillis()
            Router.note(Router.Hit(end, p.id, m.id, code, end - t0, tokens, fellBack))
            RouterEvents.emit(RouterEvents.Done(id, end, p.id, m.id, tokens, end - t0, fellBack))
            return
        }
        if (Router.localFallback(ctx) && ServerService.ready) {
            local(req, out, body, fellBack = true, why = if (skipped.isEmpty()) "cloud quota used up" else "${skipped.joinToString()} could not answer", id = id)
            return
        }
        error(out, 503, if (skipped.isEmpty()) "Every free provider is out of quota for now and the phone's model is off." else "No provider could answer (${skipped.joinToString()}).", "unavailable_error")
        RouterEvents.emit(RouterEvents.Dead(id, System.currentTimeMillis(), 503))
    }

    /** One request's place in the event stream, for the helpers that stream its answer. */
    private class Flow(val id: Long, val provider: String, val t0: Long)

    /** Watches an answer as it streams and emits [RouterEvents.First] and throttled [RouterEvents.Chunk] events.
     *  Completion tokens are estimated from the streamed text: one per content chunk, or a token per 4 characters,
     *  whichever is more. The exact count, when the provider reports one, arrives with [RouterEvents.Done]. */
    private class Meter(private val f: Flow?, private val sse: Boolean) {
        private var first = false
        private var chunks = 0L; private var chars = 0L; private var sent = 0L; private var sentAt = 0L
        private val line = StringBuilder()
        private val content = Regex("\"(?:content|reasoning_content|reasoning)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        val estimate get() = maxOf(chunks, chars / 4)
        fun feed(s: String) {
            f ?: return
            if (!first) { first = true; RouterEvents.emit(RouterEvents.First(f.id, System.currentTimeMillis(), f.provider, System.currentTimeMillis() - f.t0)) }
            if (!sse) return
            for (ch in s) {
                if (ch != '\n') { if (line.length < 65536) line.append(ch); continue }
                if (line.startsWith("data:")) {
                    var n = 0
                    content.findAll(line).forEach { n += it.groupValues[1].length }
                    if (n > 0) { chunks++; chars += n }
                }
                line.setLength(0)
            }
            val now = System.currentTimeMillis()
            if (estimate != sent && now - sentAt >= 100) { sent = estimate; sentAt = now; RouterEvents.emit(RouterEvents.Chunk(f.id, now, f.provider, sent)) }
        }
    }

    /** Records why a provider failed and benches it for a while. */
    private fun fail(p: Router.Provider, m: Router.PModel, code: Int, body: String, retryAfter: String?, ioMessage: String?, id: Long, noRetry: Boolean = false) {
        val now = System.currentTimeMillis()
        // A limit shared by the whole provider (Kilo's free allowance per IP): bench all of it, not one model.
        if (code == 429 && (noRetry || "PROMOTION_MODEL_LIMIT_REACHED" in body)) {
            Router.cooldown[p.id] = now + 10 * 60_000L
            Router.lastError[p.id] = "Free allowance used up for now"
            ServerService.addLog("router: ${p.name} ${m.id} 429 - free allowance used up, skipping it for 10 minutes")
            RouterEvents.emit(RouterEvents.Fail(id, now, p.id, code, "allowance used up"))
            return
        }
        val daily = dailyRe.containsMatchIn(body)
        val (until, why) = when (code) {
            429 -> if (daily) Router.midnight() to "Daily limit reached"
                   else now + ((retryAfter?.toDoubleOrNull()?.times(1000))?.toLong() ?: 60_000L).coerceIn(5_000, 3_600_000) to "Minute limit reached"
            401, 403 -> now + 3_600_000 to "Key rejected. Check that you copied the whole key."
            404 -> now + 6 * 3_600_000L to "${m.name} is not available any more"
            400, 413, 422 -> 0L to "Could not take this request ($code)"
            0 -> now + 120_000 to "Could not reach ${p.name}"
            else -> now + 300_000 to "${p.name} is having problems ($code). Skipping it for 5 minutes."
        }
        // A rate limit benches that model only; a bad key, an outage or no connection benches the whole provider.
        if (until > 0) Router.cooldown[if (code == 429 || code == 404) "${p.id}/${m.id}" else p.id] = until
        if ((code == 429 || code == 404) && p.models.all { (Router.cooldown["${p.id}/${it.id}"] ?: 0) > now }) Router.cooldown[p.id] = p.models.minOf { Router.cooldown["${p.id}/${it.id}"]!! }
        Router.lastError[p.id] = why
        ServerService.addLog("router: ${p.name} ${m.id} ${if (code == 0) ioMessage else code} - $why")
        RouterEvents.emit(RouterEvents.Fail(id, now, p.id, code, why))
    }

    /** Streams a provider's answer to the client unchanged and returns the tokens it used (reported, or estimated). */
    private fun pipe(c: HttpURLConnection, out: OutputStream, reqBytes: Int, provider: String, model: String, fellBack: Boolean, f: Flow): Long {
        val type = c.contentType ?: "application/json"
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nCache-Control: no-cache\r\n${cors()}X-TokenCast-Provider: ${clean(provider)}\r\nX-TokenCast-Model: ${clean(model)}\r\n" +
            (if (fellBack) "X-TokenCast-Fallback: 1\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
        out.flush()
        var total = -1L; var bytes = 0L; var pendingUsage = false
        val tail = StringBuilder()
        val meter = Meter(f, type.contains("event-stream"))
        runCatching {
            c.inputStream.use { inp ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); out.flush(); bytes += n
                    val s = String(buf, 0, n, Charsets.UTF_8)
                    meter.feed(s)
                    tail.append(s); if (tail.length > 4096) tail.delete(0, tail.length - 4096)
                    // Only scan when this chunk (or the seam with the last one) mentions the usage block; scan the next
                    // chunk too, in case the number itself was split across the seam.
                    val seen = tail.indexOf("total_tokens", (tail.length - s.length - 16).coerceAtLeast(0)) >= 0
                    if (seen || pendingUsage) totalRe.findAll(tail).lastOrNull()?.let { total = it.groupValues[1].toLong() }
                    pendingUsage = seen
                }
            }
        }
        c.disconnect()
        // Without a usage block, guess from size: about 4 bytes a token for the prompt, and the answer's JSON is roughly 3x its text.
        return if (total > 0) total else reqBytes / 4 + bytes / 12
    }

    private val totalRe = Regex("\"total_tokens\"\\s*:\\s*(\\d+)")
    private val dailyRe = Regex("per.?day|daily|PerDay|RPD|tokens per day", RegexOption.IGNORE_CASE)
    private val crlf = Regex("[\\r\\n]")
    private fun clean(s: String) = s.replace(crlf, " ").take(200)

    private fun local(req: Req, out: OutputStream, body: JSONObject, fellBack: Boolean, why: String, id: Long) {
        if (!ServerService.ready) {
            error(out, 503, if (ServerService.running) "Loading model" else "The phone's model is off and no cloud provider is set up.", "unavailable_error")
            RouterEvents.emit(RouterEvents.Dead(id, System.currentTimeMillis(), 503))
            return
        }
        if (fellBack || body.optString("model") == Router.AUTO || body.optString("model") == "local") body.put("model", ServerService.modelId)
        if (fellBack) ServerService.addLog("router: answering on this phone ($why)")
        val t0 = System.currentTimeMillis()
        val model = ServerService.modelId
        RouterEvents.emit(RouterEvents.Attempt(id, t0, RouterEvents.PHONE, model))
        val (code, tokens) = proxyLocal(req, out, body.toString().toByteArray(), Flow(id, RouterEvents.PHONE, t0), fellBack)
        val end = System.currentTimeMillis()
        if (code !in 200..299) {
            RouterEvents.emit(RouterEvents.Fail(id, end, RouterEvents.PHONE, code, "The phone's model could not answer ($code)"))
            RouterEvents.emit(RouterEvents.Dead(id, end, code))
            return
        }
        Router.record(ctx, "local", tokens)
        Router.note(Router.Hit(end, "local", model, code, end - t0, tokens, fellBack))
        RouterEvents.emit(RouterEvents.Done(id, end, RouterEvents.PHONE, model, tokens, end - t0, fellBack))
    }

    /** Passes a request to llama-server on 127.0.0.1:8081 and streams the answer back as it comes.
     *  Returns the status code and the tokens used (llama-server's own count, else an estimate). */
    private fun proxyLocal(req: Req, out: OutputStream, body: ByteArray, f: Flow? = null, fellBack: Boolean = false): Pair<Int, Long> {
        val c = try {
            (URL("http://127.0.0.1:${Prefs.LLAMA_PORT}${req.path}").openConnection() as HttpURLConnection).apply {
                requestMethod = req.method; connectTimeout = 3000; readTimeout = 600_000
                req.headers["content-type"]?.let { setRequestProperty("Content-Type", it) }
                req.headers["accept"]?.let { setRequestProperty("Accept", it) }
                setRequestProperty("Authorization", "Bearer ${Prefs(ctx).apiKey}")
                if (req.method == "POST" || req.method == "PUT") { doOutput = true; setFixedLengthStreamingMode(body.size); outputStream.use { it.write(body) } }
            }
        } catch (e: IOException) { error(out, 503, if (ServerService.running) "Loading model" else "The phone's model is off.", "unavailable_error"); return 503 to 0L }
        val code = try { c.responseCode } catch (e: IOException) { error(out, 502, "The phone's model stopped answering."); return 502 to 0L }
        val stream = (if (code >= 400) c.errorStream else c.inputStream)
        val type = c.contentType ?: "application/json"
        val extra = if (f == null) "" else "X-TokenCast-Model: ${clean(ServerService.modelId)}\r\n" + if (fellBack) "X-TokenCast-Fallback: 1\r\n" else ""
        out.write(("HTTP/1.1 $code ${reason(code)}\r\nContent-Type: $type\r\nCache-Control: no-cache\r\n${cors()}X-TokenCast-Provider: this phone\r\n${extra}Connection: close\r\n\r\n").toByteArray())
        out.flush()
        val meter = if (f != null && code in 200..299) Meter(f, type.contains("event-stream")) else null
        val tail = StringBuilder(); var bytes = 0L
        runCatching {
            stream?.use { s ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    out.write(buf, 0, n); out.flush(); bytes += n
                    if (meter != null) {
                        val t = String(buf, 0, n, Charsets.UTF_8); meter.feed(t)
                        tail.append(t); if (tail.length > 4096) tail.delete(0, tail.length - 4096)
                    }
                }
            }
        }
        c.disconnect()
        if (meter == null) return code to 0L
        return code to localTokens(tail.toString(), body.size, bytes, meter.estimate)
    }

    /** llama-server's own count from the end of its answer: usage.total_tokens, or timings prompt_n + predicted_n. */
    private fun localTokens(tail: String, reqBytes: Int, bytes: Long, est: Long): Long {
        fun last(k: String) = Regex("\"$k\"\\s*:\\s*(\\d+)").findAll(tail).lastOrNull()?.groupValues?.get(1)?.toLong()
        last("total_tokens")?.takeIf { it > 0 }?.let { return it }
        val pn = last("prompt_n"); val dn = last("predicted_n")
        if (pn != null && dn != null) return pn + dn
        return reqBytes / 4 + if (est > 0) est else bytes / 12
    }
}
