package dev.tokencast

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Talks to the phone's own API (the router on :8080) for the Chat tab. Blocking; call off the main thread. */
object ChatApi {

    /** Where chat messages go: the router's `auto`, this phone only, or one provider. */
    data class Source(val kind: String, val providerId: String = "") {
        val isPhone get() = kind == "phone"
        fun key() = if (kind == "provider") "p:$providerId" else kind
        companion object {
            fun parse(s: String?): Source? = when {
                s == null -> null
                s == "auto" || s == "phone" -> Source(s)
                s.startsWith("p:") -> Source("provider", s.removePrefix("p:"))
                else -> null
            }
        }
    }

    data class Window(val tokens: Int, val estimate: Boolean, val why: String)

    const val SYSTEM = "You are a friendly assistant in a chat app on the user's phone. Reply to exactly what the user says. " +
        "For greetings or small talk, answer in one short sentence. Only write code when the user asks for code. " +
        "Never invent files, errors or tasks the user did not mention."

    const val SUMMARY_PROMPT = "Summarise this conversation so it can continue: facts, decisions, open questions, " +
        "code and names verbatim. Under 300 words."

    // ---------- context window ----------

    @Volatile private var localCtx = 0
    @Volatile private var localCtxAt = 0L

    /** The phone's real context per request slot, from llama-server's /props (n_ctx), cached for a minute. */
    fun phoneContext(prefs: Prefs): Int {
        if (localCtx > 0 && System.currentTimeMillis() - localCtxAt < 60_000) return localCtx
        val n = runCatching {
            val c = URL("http://127.0.0.1:${Prefs.LLAMA_PORT}/props").openConnection() as HttpURLConnection
            c.connectTimeout = 1500; c.readTimeout = 3000; c.setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            o.optJSONObject("default_generation_settings")?.optInt("n_ctx", 0)?.takeIf { it > 0 }
                ?: o.optJSONObject("default_generation_settings")?.optJSONObject("params")?.optInt("n_ctx", 0) ?: 0
        }.getOrDefault(0)
        if (n > 0) { localCtx = n; localCtxAt = System.currentTimeMillis() }
        return if (n > 0) n else localCtx
    }

    fun window(ctx: Context, prefs: Prefs, src: Source): Window {
        fun phone(): Window {
            val n = phoneContext(prefs)
            return if (n > 0) Window(n, false, "This phone's model holds ${kWindow(n)} tokens (%,d) per request.".format(n))
            else Window(prefs.ctx, true, "This phone's configured context size. The model is not answering yet.")
        }
        return when (src.kind) {
            "phone" -> phone()
            "provider" -> {
                val p = Router.byId(ctx, src.providerId) ?: return phone()
                val m = p.models.firstOrNull() ?: return phone()
                Window(m.context, false, "${p.name} · ${m.name} holds ${kWindow(m.context)} tokens (from the provider list).")
            }
            else -> {
                if (Router.active(ctx).isEmpty()) return phone()
                val cands = Router.candidates(ctx, 0, false)
                if (cands.isEmpty()) Window(32768, true, "Estimate. No cloud model can answer right now, so the router's window is a guess.")
                else {
                    val min = cands.minOf { it.second.context }
                    val local = if (Router.localFallback(ctx) && ServerService.ready) phoneContext(prefs) else 0
                    Window(min, false, "Smallest window among the ${cands.size} models the router can use now." +
                        if (local in 1 until min) " If every cloud model is busy, this phone answers, and it holds ${kWindow(local)}." else "")
                }
            }
        }
    }

    // ---------- requests ----------

    class Reply {
        var text = StringBuilder()
        var provider = ""; var model = ""; var fellBack = ""; var respModel = ""
        var promptTokens = -1; var completionTokens = -1; var exact = false; var usageSeen = false
        /** Hidden thinking tokens inside completionTokens: billed, but not part of the text the model will see again. */
        var reasoningTokens = 0
        var tps = 0.0; var ttftMs = 0L; var totalMs = 0L
        var stopped = false; var error: String? = null
    }

    /** "This phone" always sends model "local", which the router never forwards to any cloud provider. */
    fun modelFor(ctx: Context, src: Source): String = when (src.kind) {
        "phone" -> "local"
        "provider" -> Router.byId(ctx, src.providerId)?.let { p -> p.models.firstOrNull()?.let { "${p.id}/${it.id}" } } ?: "local"
        else -> if (Router.active(ctx).isEmpty()) "local" else Router.AUTO
    }

    fun messages(store: ChatStore, extra: List<ChatMsg> = emptyList()): JSONArray {
        val a = JSONArray()
        a.put(JSONObject().put("role", "system").put("content", SYSTEM))
        if (store.summary.isNotBlank()) a.put(JSONObject().put("role", "system").put("content", "Summary of the earlier conversation:\n" + store.summary))
        (store.context() + extra).forEach { a.put(JSONObject().put("role", it.role).put("content", it.text)) }
        return a
    }

    private fun open(prefs: Prefs, body: JSONObject, readTimeout: Int): HttpURLConnection {
        val c = URL("http://127.0.0.1:${Prefs.PORT}/v1/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = readTimeout
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        return c
    }

    private fun errorOf(c: HttpURLConnection): String {
        val raw = runCatching { (c.errorStream ?: c.inputStream).bufferedReader().use { it.readText() } }.getOrDefault("")
        return runCatching { JSONObject(raw).getJSONObject("error").getString("message") }.getOrNull() ?: "Server answered ${c.responseCode}"
    }

    private fun headers(c: HttpURLConnection, r: Reply) {
        r.provider = c.getHeaderField("X-TokenCast-Provider").orEmpty()
        r.model = c.getHeaderField("X-TokenCast-Model").orEmpty()
        val fb = (c.getHeaderField("X-TokenCast-Fallback") ?: c.getHeaderField("X-TokenCast-Fell-Back")).orEmpty().trim()
        r.fellBack = when (fb.lowercase()) { "", "0", "false", "no" -> ""; "1", "true", "yes" -> "yes"; else -> fb }
    }

    private fun usage(o: JSONObject, r: Reply) {
        // The model that actually answered, as the response names it (a gateway's "auto" resolves to a real model here).
        o.optString("model").takeIf { it.isNotBlank() }?.let { r.respModel = it }
        o.optJSONObject("usage")?.let { u ->
            val p = u.optInt("prompt_tokens", -1); val cpl = u.optInt("completion_tokens", -1)
            if (p >= 0) r.promptTokens = p
            if (cpl >= 0) { r.completionTokens = cpl; r.exact = true; r.usageSeen = true }
            u.optJSONObject("completion_tokens_details")?.optInt("reasoning_tokens", 0)?.let { r.reasoningTokens = it }
        }
        // llama-server: decode speed it measured itself, and running token counts (per-token timings) until usage arrives.
        o.optJSONObject("timings")?.let { t ->
            t.optDouble("predicted_per_second", 0.0).takeIf { it > 0 && !it.isNaN() }?.let { r.tps = it }
            if (!r.usageSeen && t.has("predicted_n")) { r.completionTokens = t.optInt("predicted_n"); r.exact = true }
            if (!r.usageSeen && t.has("prompt_n") && t.has("cache_n")) r.promptTokens = t.optInt("prompt_n") + t.optInt("cache_n")
        }
    }

    /**
     * Streams one reply. [onFirst] fires on the first token, [onText] with the text so far, on this thread: a live view
     * of the buffer, so the caller copies it (toString) only when its own throttle lets an update through.
     * [conn] hands the live connection out so the UI can close it (Stop).
     */
    fun stream(ctx: Context, prefs: Prefs, src: Source, msgs: JSONArray, conn: (HttpURLConnection?) -> Unit,
               stopFlag: () -> Boolean, onFirst: () -> Unit, onText: (CharSequence) -> Unit): Reply {
        val r = Reply()
        val t0 = System.currentTimeMillis(); var tFirst = 0L
        try {
            val model = modelFor(ctx, src)
            val body = JSONObject().put("model", model).put("messages", msgs).put("stream", true)
                .put("stream_options", JSONObject().put("include_usage", true))
                .put("temperature", 0.6).put("top_p", 0.9).put("max_tokens", 1024)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            // Per-token timings let a stopped local reply still report its exact token count. Cloud never sees it.
            if (model == "local") body.put("timings_per_token", true)
            val c = open(prefs, body, 120_000)
            conn(c)
            if (c.responseCode != 200) throw RuntimeException(errorOf(c))
            headers(c, r)
            c.inputStream.bufferedReader().forEachLine { line ->
                if (!line.startsWith("data:")) return@forEachLine
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]" || data.isEmpty()) return@forEachLine
                val o = runCatching { JSONObject(data) }.getOrNull() ?: return@forEachLine
                usage(o, r)
                val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: return@forEachLine
                val delta = ch.optJSONObject("delta")
                val piece = if (delta == null || delta.isNull("content")) "" else delta.optString("content", "")
                if (piece.isNotEmpty()) {
                    if (tFirst == 0L) { tFirst = System.currentTimeMillis(); onFirst() }
                    r.text.append(piece); onText(r.text)
                }
            }
        } catch (e: Exception) {
            if (stopFlag()) r.stopped = true
            else if (r.text.isEmpty()) r.error = e.message ?: "Could not reach the server"
            else r.stopped = true // connection dropped mid-reply: keep what arrived
        }
        conn(null)
        val end = System.currentTimeMillis()
        r.totalMs = end - t0
        r.ttftMs = if (tFirst > 0) tFirst - t0 else 0
        // Cloud speed: real tokens over the real time they took to arrive.
        if (r.tps <= 0 && r.exact && r.completionTokens > 1 && tFirst > 0 && end - tFirst > 150)
            r.tps = (r.completionTokens - 1) * 1000.0 / (end - tFirst)
        return r
    }

    /** One non-streaming request (used for compaction). */
    fun complete(ctx: Context, prefs: Prefs, src: Source, msgs: JSONArray, maxTokens: Int): Reply {
        val r = Reply(); val t0 = System.currentTimeMillis()
        try {
            val body = JSONObject().put("model", modelFor(ctx, src)).put("messages", msgs).put("stream", false)
                .put("temperature", 0.3).put("max_tokens", maxTokens)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            val c = open(prefs, body, 180_000)
            if (c.responseCode != 200) throw RuntimeException(errorOf(c))
            headers(c, r)
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            usage(o, r)
            r.text.append(o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty())
        } catch (e: Exception) { r.error = e.message ?: "Could not reach the server" }
        r.totalMs = System.currentTimeMillis() - t0
        return r
    }

    /** Drops an empty or leftover <think> block some models emit even with thinking off. */
    fun clean(s: String): String = if ("<think>" !in s) s.trimStart() else s.replace(thinkBlock, "").replace(thinkOpen, "").trimStart()
    private val thinkBlock = Regex("(?s)<think>.*?</think>")
    private val thinkOpen = Regex("(?s)^<think>.*")
}
