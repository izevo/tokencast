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
import java.util.concurrent.Executors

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
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "tc-router").apply { isDaemon = true } }
    private lateinit var ctx: Context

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
                pool.execute { runCatching { handle(sock) }; runCatching { sock.close() } }
            }
        }, "tc-router-accept").apply { isDaemon = true; start() }
        ServerService.addLog("tokencast: router listening on ${if (lan) "0.0.0.0" else "127.0.0.1"}:${Prefs.PORT}")
    }

    @Synchronized fun stop() { runCatching { server?.close() }; server = null }

    // ---------- HTTP plumbing ----------

    private class Req(val method: String, val path: String, val headers: Map<String, String>, var body: ByteArray = ByteArray(0))
    private const val MAX_BODY = 16 shl 20

    private fun readReq(inp: InputStream): Req? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = inp.read(); if (b < 0) return null
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0d0a0d0a) break
            if (head.size() > 65536) return null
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
    private fun reason(c: Int) = when (c) { 200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"; 429 -> "Too Many Requests"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "Status" }

    // ---------- routing ----------

    private fun handle(sock: Socket) {
        sock.soTimeout = 120_000; sock.tcpNoDelay = true
        val inp = BufferedInputStream(sock.getInputStream()); val out = sock.getOutputStream()
        val req = readReq(inp) ?: return
        // Only plain absolute paths: "@host" or "//host" would point the local proxy somewhere else.
        if (!req.path.startsWith("/") || req.path.startsWith("//") || '@' in req.path.substringBefore('?')) { error(out, 400, "Bad path"); return }
        val path = req.path.substringBefore('?')
        if (req.method == "OPTIONS") { send(out, 204, "text/plain", ByteArray(0)); return }

        val prefs = Prefs(ctx)
        val given = req.headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim() ?: req.headers["x-api-key"]
        if (path != "/health" && given != prefs.apiKey) { error(out, 401, "Invalid API Key", "authentication_error"); return }
        req.body = readBody(inp, req.headers) ?: run { error(out, 413, "Request too large"); return }

        when {
            path == "/health" && !ServerService.ready ->
                if (Router.active(ctx).isNotEmpty()) json(out, 200, JSONObject().put("status", "ok").put("router", true))
                else error(out, 503, "Loading model", "unavailable_error")
            path == "/v1/models" || path == "/models" -> json(out, 200, models())
            req.method == "POST" && (path == "/v1/chat/completions" || path == "/chat/completions") -> chat(req, out)
            else -> proxyLocal(req, out, req.body)
        }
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
        val active = Router.active(ctx)
        // No cloud providers, or the caller asked for the phone: exactly what llama-server would do.
        if (active.isEmpty() || isLocal(model)) { local(req, out, body, fellBack = false, why = ""); return }

        val needTools = (body.optJSONArray("tools")?.length() ?: 0) > 0
        val promptTokens = req.body.size / 4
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
            val key = Router.key(ctx, p.id) ?: continue
            val b = JSONObject(body.toString()); localOnly.forEach { b.remove(it) }; b.put("model", m.id)
            val payload = b.toString().toByteArray()
            val t0 = System.currentTimeMillis()
            val c = try {
                (URL("${Router.url(ctx, p)}/chat/completions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 120_000
                    setFixedLengthStreamingMode(payload.size)
                    setRequestProperty("Content-Type", "application/json"); setRequestProperty("Authorization", "Bearer $key")
                    setRequestProperty("User-Agent", "tokencast-android"); p.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    outputStream.use { it.write(payload) }
                }
            } catch (e: IOException) { fail(p, m, 0, "", null, e.message); skipped += p.name; continue }
            val code = try { c.responseCode } catch (e: IOException) { fail(p, m, 0, "", null, e.message); skipped += p.name; continue }
            if (code !in 200..299) {
                val err = runCatching { (c.errorStream ?: c.inputStream).bufferedReader().use { it.readText() } }.getOrDefault("")
                fail(p, m, code, err, c.getHeaderField("retry-after"), null); if (p.name !in skipped) skipped += p.name; c.disconnect(); continue
            }
            val tokens = pipe(c, out, req.body.size, p.name, m.id)
            Router.lastError.remove(p.id)
            Router.record(ctx, p.id, tokens)
            Router.note(Router.Hit(System.currentTimeMillis(), p.id, m.id, code, System.currentTimeMillis() - t0, tokens, skipped.isNotEmpty()))
            return
        }
        if (Router.localFallback(ctx) && ServerService.ready) {
            local(req, out, body, fellBack = true, why = if (skipped.isEmpty()) "cloud quota used up" else "${skipped.joinToString()} could not answer")
            return
        }
        error(out, 503, if (skipped.isEmpty()) "Every free provider is out of quota for now and the phone's model is off." else "No provider could answer (${skipped.joinToString()}).", "unavailable_error")
    }

    /** Records why a provider failed and benches it for a while. */
    private fun fail(p: Router.Provider, m: Router.PModel, code: Int, body: String, retryAfter: String?, ioMessage: String?) {
        val now = System.currentTimeMillis()
        val daily = Regex("per.?day|daily|PerDay|RPD|tokens per day", RegexOption.IGNORE_CASE).containsMatchIn(body)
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
    }

    /** Streams a provider's answer to the client unchanged and returns the tokens it used (reported, or estimated). */
    private fun pipe(c: HttpURLConnection, out: OutputStream, reqBytes: Int, provider: String, model: String): Long {
        val type = c.contentType ?: "application/json"
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nCache-Control: no-cache\r\n${cors()}X-TokenCast-Provider: ${clean(provider)}\r\nX-TokenCast-Model: ${clean(model)}\r\nConnection: close\r\n\r\n").toByteArray())
        out.flush()
        var total = -1L; var bytes = 0L
        val tail = StringBuilder()
        runCatching {
            c.inputStream.use { inp ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); out.flush(); bytes += n
                    tail.append(String(buf, 0, n, Charsets.UTF_8)); if (tail.length > 4096) tail.delete(0, tail.length - 4096)
                    Regex("\"total_tokens\"\\s*:\\s*(\\d+)").findAll(tail).lastOrNull()?.let { total = it.groupValues[1].toLong() }
                }
            }
        }
        c.disconnect()
        // Without a usage block, guess from size: about 4 bytes a token for the prompt, and the answer's JSON is roughly 3x its text.
        return if (total > 0) total else reqBytes / 4 + bytes / 12
    }

    private fun clean(s: String) = s.replace(Regex("[\\r\\n]"), " ").take(200)

    private fun local(req: Req, out: OutputStream, body: JSONObject, fellBack: Boolean, why: String) {
        if (!ServerService.ready) { error(out, 503, if (ServerService.running) "Loading model" else "The phone's model is off and no cloud provider is set up.", "unavailable_error"); return }
        if (fellBack || body.optString("model") == Router.AUTO || body.optString("model") == "local") body.put("model", ServerService.modelId)
        if (fellBack) ServerService.addLog("router: answering on this phone ($why)")
        val t0 = System.currentTimeMillis()
        proxyLocal(req, out, body.toString().toByteArray())
        Router.note(Router.Hit(System.currentTimeMillis(), "local", ServerService.modelId, 200, System.currentTimeMillis() - t0, 0, fellBack))
    }

    /** Passes a request to llama-server on 127.0.0.1:8081 and streams the answer back as it comes. */
    private fun proxyLocal(req: Req, out: OutputStream, body: ByteArray) {
        val c = try {
            (URL("http://127.0.0.1:${Prefs.LLAMA_PORT}${req.path}").openConnection() as HttpURLConnection).apply {
                requestMethod = req.method; connectTimeout = 3000; readTimeout = 600_000
                req.headers["content-type"]?.let { setRequestProperty("Content-Type", it) }
                req.headers["accept"]?.let { setRequestProperty("Accept", it) }
                setRequestProperty("Authorization", "Bearer ${Prefs(ctx).apiKey}")
                if (req.method == "POST" || req.method == "PUT") { doOutput = true; setFixedLengthStreamingMode(body.size); outputStream.use { it.write(body) } }
            }
        } catch (e: IOException) { error(out, 503, if (ServerService.running) "Loading model" else "The phone's model is off.", "unavailable_error"); return }
        val code = try { c.responseCode } catch (e: IOException) { error(out, 502, "The phone's model stopped answering."); return }
        val stream = (if (code >= 400) c.errorStream else c.inputStream)
        out.write(("HTTP/1.1 $code ${reason(code)}\r\nContent-Type: ${c.contentType ?: "application/json"}\r\nCache-Control: no-cache\r\n${cors()}X-TokenCast-Provider: this phone\r\nConnection: close\r\n\r\n").toByteArray())
        out.flush()
        runCatching { stream?.use { s -> val buf = ByteArray(8192); while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); out.flush() } } }
        c.disconnect()
    }
}
