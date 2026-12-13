package dev.tokencast

import android.content.Context
import android.app.DownloadManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

data class Model(
    val id: String, val name: String, val note: String, val url: String, val bytes: Long,
    val custom: Boolean = false, val speed: String = "",
)

object Models {
    private const val HF = "https://huggingface.co"

    val catalog = listOf(
        Model("qwen3-0.6b-q4_0", "Qwen3 0.6B", "The fastest. Good for chat and quick tasks.",
            "$HF/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_0.gguf", 382_156_480, speed = "measured 30 tok/s"),
        Model("qwen3-0.6b-q8_0", "Qwen3 0.6B (Q8)", "Same model, more precise answers.",
            "$HF/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf", 639_447_744, speed = "about 20 tok/s"),
        Model("gemma-3-1b-q4_0", "Gemma 3 1B", "Google's small model. Good at writing.",
            "$HF/unsloth/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_0.gguf", 721_918_496, speed = "about 18 tok/s"),
        Model("llama-3.2-1b-q4_0", "Llama 3.2 1B", "Meta's small all-rounder.",
            "$HF/unsloth/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_0.gguf", 773_025_824, speed = "about 17 tok/s"),
        Model("qwen2.5-coder-1.5b-q4_0", "Qwen2.5 Coder 1.5B", "Made for code.",
            "$HF/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_0.gguf", 1_066_227_264, speed = "about 12 tok/s"),
        Model("qwen3-1.7b-q4_0", "Qwen3 1.7B", "Noticeably smarter, still quick.",
            "$HF/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_0.gguf", 1_056_782_912, speed = "about 11 tok/s"),
        Model("mini-coder-1.7b-iq4_nl", "mini-coder 1.7B", "Tuned for coding agents.",
            "$HF/sizzlebop/mini-coder-1.7b-IQ4_NL-GGUF/resolve/main/mini-coder-1.7b-iq4_nl-imat.gguf", 1_054_419_264, speed = "measured 9 tok/s"),
        Model("qwen3-4b-q4_0", "Qwen3 4B", "The smartest that fits. Slow.",
            "$HF/unsloth/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_0.gguf", 2_375_773_472, speed = "about 5 tok/s"),
    )

    // ---------- custom models ----------

    fun custom(ctx: Context): List<Model> = runCatching {
        val a = JSONArray(Prefs(ctx).customModels)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Model(o.getString("id"), o.getString("name"), o.optString("note", "Added by you"),
                o.optString("url", ""), o.optLong("bytes", 0), custom = true)
        }
    }.getOrDefault(emptyList())

    fun all(ctx: Context) = catalog + custom(ctx)
    fun byId(ctx: Context, id: String) = all(ctx).firstOrNull { it.id == id }

    private fun saveCustom(ctx: Context, list: List<Model>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("note", it.note).put("url", it.url).put("bytes", it.bytes)) }
        Prefs(ctx).customModels = a.toString()
    }

    private fun slug(s: String) = s.lowercase().removeSuffix(".gguf").replace(Regex("[^a-z0-9.]+"), "-").trim('-').take(60)

    /** Adds a GGUF by direct link (for Hugging Face use the …/resolve/main/<file>.gguf link). */
    fun addUrl(ctx: Context, url: String): Model {
        val file = url.substringBefore('?').substringAfterLast('/')
        require(file.endsWith(".gguf", ignoreCase = true)) { "Link must end in .gguf" }
        val m = Model("custom-" + slug(file), file.removeSuffix(".gguf"), "Added from link", url, 0, custom = true)
        saveCustom(ctx, custom(ctx).filter { it.id != m.id } + m)
        return m
    }

    /** Copies a GGUF the user picked with the file picker into app storage. */
    fun import(ctx: Context, uri: Uri, displayName: String, onDone: (String?) -> Unit) {
        val name = displayName.ifBlank { "model.gguf" }
        val m = Model("custom-" + slug(name), name.removeSuffix(".gguf"), "Imported file", "", 0, custom = true)
        if (progress.containsKey(m.id)) return
        progress[m.id] = 0
        Thread {
            val out = file(ctx, m); val part = File(out.path + ".part")
            val err = runCatching {
                ctx.contentResolver.openInputStream(uri)!!.use { inp ->
                    FileOutputStream(part).use { o ->
                        val buf = ByteArray(1 shl 20); var n: Int; var done = 0L
                        while (inp.read(buf).also { n = it } >= 0) { o.write(buf, 0, n); done += n; progress[m.id] = done }
                    }
                }
                check(isGguf(part)) { "Not a GGUF model file" }
                check(part.renameTo(out)) { "rename failed" }
                saveCustom(ctx, custom(ctx).filter { it.id != m.id } + m.copy(bytes = out.length()))
            }.exceptionOrNull()?.let { part.delete(); it.message ?: it.javaClass.simpleName }
            progress.remove(m.id)
            if (err != null) errors[m.id] = err
            onDone(err)
        }.start()
    }

    fun remove(ctx: Context, m: Model) {
        cancel(ctx, m)
        file(ctx, m).delete(); File(file(ctx, m).path + ".part").delete()
        if (m.custom) saveCustom(ctx, custom(ctx).filter { it.id != m.id })
    }

    // ---------- files ----------

    fun dir(ctx: Context) = File(ctx.filesDir, "models").apply { mkdirs() }

    /** Models live in app storage; one copied by USB into Android/data/dev.tokencast/files/models also works. */
    fun file(ctx: Context, m: Model): File {
        val ext = ctx.getExternalFilesDir("models")?.let { File(it, "${m.id}.gguf") }
        return if (ext != null && ext.exists() && ext.length() > 0) ext else File(dir(ctx), "${m.id}.gguf")
    }
    fun isReady(ctx: Context, m: Model) = file(ctx, m).let { it.exists() && it.length() > 0 }
    fun sizeOnDisk(ctx: Context, m: Model) = file(ctx, m).takeIf { it.exists() }?.length() ?: 0L

    private fun isGguf(f: File) = runCatching { f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b) == "GGUF" } }.getOrDefault(false)

    // ---------- downloads over Wi-Fi or mobile data, via Android's DownloadManager ----------
    // DownloadManager keeps going with the app closed, resumes after dropped connections,
    // and shows its own progress notification. Files land in Android/data/dev.tokencast/files/models.

    /** Imports in progress: id -> bytes copied. */
    val progress = ConcurrentHashMap<String, Long>()
    val errors = ConcurrentHashMap<String, String>()

    data class Dl(val done: Long, val total: Long, val status: Int)

    private fun ids(ctx: Context) = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private fun dm(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private fun dlFile(ctx: Context, m: Model) = File(ctx.getExternalFilesDir("models"), "${m.id}.gguf.dl")

    fun download(ctx: Context, m: Model) {
        if (m.url.isEmpty() || ids(ctx).contains(m.id)) return
        dlFile(ctx, m).delete(); errors.remove(m.id)
        val req = DownloadManager.Request(Uri.parse(m.url))
            .setTitle(m.name).setDescription("TokenCast model")
            .setDestinationInExternalFilesDir(ctx, "models", "${m.id}.gguf.dl")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true).setAllowedOverRoaming(false)
            .addRequestHeader("User-Agent", "tokencast-android/0.3")
        ids(ctx).edit().putLong(m.id, dm(ctx).enqueue(req)).apply()
    }

    fun cancel(ctx: Context, m: Model) {
        val id = ids(ctx).getLong(m.id, -1L)
        if (id >= 0) runCatching { dm(ctx).remove(id) }
        ids(ctx).edit().remove(m.id).apply(); dlFile(ctx, m).delete()
    }

    fun state(ctx: Context, m: Model): Dl? {
        val id = ids(ctx).getLong(m.id, -1L).takeIf { it >= 0 } ?: return null
        return runCatching {
            dm(ctx).query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (!c.moveToFirst()) null
                else Dl(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)))
            }
        }.getOrNull()
    }

    /** Finishes completed downloads and records failures. Call often; it is cheap. */
    fun poll(ctx: Context) {
        all(ctx).forEach { m ->
            if (!ids(ctx).contains(m.id)) return@forEach
            val s = state(ctx, m)
            when (s?.status) {
                null -> ids(ctx).edit().remove(m.id).apply()
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val f = dlFile(ctx, m)
                    val out = File(ctx.getExternalFilesDir("models"), "${m.id}.gguf")
                    if (isGguf(f) && f.renameTo(out)) {
                        if (m.custom && m.bytes == 0L) saveCustom(ctx, custom(ctx).map { if (it.id == m.id) it.copy(bytes = out.length()) else it })
                    } else { f.delete(); errors[m.id] = "That link is not a GGUF model file" }
                    ids(ctx).edit().remove(m.id).apply()
                }
                DownloadManager.STATUS_FAILED -> {
                    errors[m.id] = "Download failed. Check the connection and try again."
                    cancel(ctx, m)
                }
            }
        }
    }

    fun freeSpaceMb(ctx: Context) = (ctx.getExternalFilesDir("models")?.usableSpace ?: 0L) / 1_048_576
}
