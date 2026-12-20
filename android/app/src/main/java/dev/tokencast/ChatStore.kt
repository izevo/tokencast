package dev.tokencast

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One row in the transcript. `role` is user, assistant, or note (the compaction divider). */
class ChatMsg(
    var role: String,
    var text: String,
    val id: Long = System.nanoTime(),
) {
    // Reply facts, all from the real response (0 / "" when unknown).
    var provider = ""          // "this phone" or the provider's display name
    var providerId = ""        // logo lookup: "local" or catalog id
    var model = ""
    var fellBack = ""          // "" when it did not fall back; else "yes" or the providers that failed
    var promptTokens = -1
    var completionTokens = -1
    var tokensExact = false    // completion count came from the server, not an estimate
    var tps = 0.0
    var ttftMs = 0L
    var totalMs = 0L
    var stopped = false
    var error = false
    /** Summarised into the compacted summary: still shown (dimmed), no longer sent to the model. */
    var compacted = false
    // For a note row: how many messages it replaced and the summary's size.
    var noteCount = 0
    var noteTokens = 0

    fun toJson(): JSONObject = JSONObject().put("role", role).put("text", text).put("id", id)
        .put("provider", provider).put("providerId", providerId).put("model", model).put("fellBack", fellBack)
        .put("pt", promptTokens).put("ct", completionTokens).put("exact", tokensExact).put("tps", tps)
        .put("ttft", ttftMs).put("total", totalMs).put("stopped", stopped).put("error", error)
        .put("compacted", compacted).put("nCount", noteCount).put("nTokens", noteTokens)

    companion object {
        fun from(o: JSONObject) = ChatMsg(o.optString("role"), o.optString("text"), o.optLong("id", System.nanoTime())).apply {
            provider = o.optString("provider"); providerId = o.optString("providerId"); model = o.optString("model")
            fellBack = o.optString("fellBack"); promptTokens = o.optInt("pt", -1); completionTokens = o.optInt("ct", -1)
            tokensExact = o.optBoolean("exact"); tps = o.optDouble("tps", 0.0); ttftMs = o.optLong("ttft"); totalMs = o.optLong("total")
            stopped = o.optBoolean("stopped"); error = o.optBoolean("error"); compacted = o.optBoolean("compacted")
            noteCount = o.optInt("nCount"); noteTokens = o.optInt("nTokens")
        }
    }
}

/** The current conversation, saved as JSON in filesDir so it survives the app being killed. */
class ChatStore(private val ctx: Context) {
    private companion object { val io: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "tc-chat-save").apply { isDaemon = true } } }
    val msgs = mutableListOf<ChatMsg>()
    /** The compacted summary that stands in for every message marked `compacted`. */
    var summary = ""
    var summaryTokens = 0
    /** prompt_tokens + completion_tokens from the last response: exactly what the model held. -1 = unknown. */
    var usedExact = -1
    /** msgs.size when usedExact was measured; anything after it is estimated. */
    var usedAt = 0

    private val file = File(ctx.filesDir, "chat_current.json")

    private val partFile = File(ctx.filesDir, "chat_partial.json")

    fun load() {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        msgs.clear()
        o.optJSONArray("msgs")?.let { a -> for (i in 0 until a.length()) msgs += ChatMsg.from(a.getJSONObject(i)) }
        summary = o.optString("summary"); summaryTokens = o.optInt("summaryTokens")
        usedExact = o.optInt("used", -1); usedAt = o.optInt("usedAt")
        // A reply that was streaming when the app died: its newest text lives in the small partial file.
        runCatching { JSONObject(partFile.readText()) }.getOrNull()?.let { p ->
            msgs.firstOrNull { it.id == p.optLong("id") && it.totalMs == 0L }?.let { m -> p.optString("text").takeIf { it.length > m.text.length }?.let { m.text = it } }
        }
    }

    /**
     * Snapshots the conversation here (the caller's thread, where [msgs] lives) and writes it on a background thread.
     * Atomic write (temp file + rename) so a kill mid-write never leaves half a file. Writes run in order, and a
     * newer snapshot replaces one still waiting, so a burst of saves costs one write.
     */
    fun save() {
        val a = JSONArray(); msgs.forEach { a.put(it.toJson()) }
        val o = JSONObject().put("v", 1).put("msgs", a).put("summary", summary).put("summaryTokens", summaryTokens)
            .put("used", usedExact).put("usedAt", usedAt)
        val json = o.toString()
        synchronized(this) { pending = json }
        io.execute {
            val text = synchronized(this) { pending.also { pending = null } } ?: return@execute
            runCatching {
                val tmp = File(ctx.filesDir, "chat_current.json.tmp")
                tmp.writeText(text); tmp.renameTo(file)
                partFile.delete()
            }
        }
    }
    @Volatile private var pending: String? = null

    /** While a reply streams: only that reply's text, a few hundred bytes, written in the background. */
    fun savePartial(m: ChatMsg) {
        val text = JSONObject().put("id", m.id).put("text", m.text).toString()
        io.execute { runCatching { val tmp = File(ctx.filesDir, "chat_partial.json.tmp"); tmp.writeText(text); tmp.renameTo(partFile) } }
    }

    fun clear() { msgs.clear(); summary = ""; summaryTokens = 0; usedExact = -1; usedAt = 0; save() }

    /** Messages the model still sees (not summarised, not notes, not failed). */
    fun context(): List<ChatMsg> = msgs.filter { (it.role == "user" || it.role == "assistant") && !it.compacted && !it.error && it.text.isNotBlank() }
}
