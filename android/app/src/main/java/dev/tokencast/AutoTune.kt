package dev.tokencast

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds the fastest thread layout for this exact phone and model by timing it, instead of guessing from the chip.
 * Runs llama-bench (shipped next to llama-server) for a few seconds per candidate while the server is idle:
 * one thread per fast core, one fewer, two more spread over all cores, and the same unpinned.
 * Measured on a OnePlus 9 this picks 4 threads on the fast cores; a phone with 2 fast cores gets 2 or 3.
 */
object AutoTune {
    data class Pick(val threads: Int, val pin: Boolean, val tps: Double)
    private val active = AtomicBoolean(false)
    val running get() = active.get()
    @Volatile var progress = ""; private set
    /** The bench process now running, so [cancel] (server off, app shutting down) can kill it. */
    @Volatile private var bench: Process? = null
    @Volatile private var cancelled = false

    private const val TRY_TIMEOUT_MS = 120_000L
    /** After this many runs that measured nothing, stop trying for this model on this phone. */
    private const val MAX_FAILED_RUNS = 2

    private fun sp(ctx: Context) = ctx.getSharedPreferences("tokencast", Context.MODE_PRIVATE)
    fun tunedFor(ctx: Context, modelId: String) = sp(ctx).getString("tuned_for", "") == key(modelId)
    private fun key(modelId: String) = "$modelId@${android.os.Build.FINGERPRINT.hashCode()}"

    /** Kills a bench in progress; the run ends without saving anything. Safe from any thread. */
    fun cancel() { cancelled = true; bench?.destroyForcibly() }

    /** Plugged in or above half charge: below that, a minute of full-CPU benching is not worth the battery. */
    fun powerOk(ctx: Context): Boolean = Device.battery(ctx)?.let { it.plugged || it.level >= 50 } ?: true

    /**
     * Times each layout; returns the winner (or null if the bench could not run, was cancelled, or a request came in).
     * Blocks for ~20-60 s. A request arriving mid-run cancels it (both would run slower and the numbers would be wrong);
     * it is tried again on a later start.
     */
    fun run(ctx: Context, model: Model): Pick? {
        if (!active.compareAndSet(false, true)) return null
        cancelled = false
        var interrupted = false   // by a request or cancel(): not the bench's fault, so not counted as a failure
        try {
            val bin = File(ctx.applicationInfo.nativeLibraryDir, "libllama_bench.so")
            val gguf = Models.file(ctx, model)
            if (!bin.exists() || !gguf.exists()) return null
            if (!powerOk(ctx)) return null
            val big = Device.bigCoreCount().coerceAtLeast(1)
            val all = Device.cpuCount()
            val mask = Device.bigCoreMask()
            val tries = linkedSetOf(
                big to true, (big - 1).coerceAtLeast(1) to true, big to false, minOf(all, big + 2) to false,
            ).filter { (t, pin) -> t in 1..all && !(pin && mask.isEmpty()) }
            var best: Pick? = null
            val outFile = File(ctx.cacheDir, "tune.json")
            for ((i, layout) in tries.withIndex()) {
                val (t, pin) = layout
                if (cancelled || ServerService.busy) { interrupted = true; break }
                progress = "Trying ${i + 1} of ${tries.size}"
                val args = mutableListOf(bin.path, "-m", gguf.path, "-p", "0", "-n", "48", "-r", "2", "-fa", "1", "-t", t.toString(), "-o", "json")
                if (pin && mask.isNotEmpty() && t <= Device.bigCoreCount()) args += listOf("-C", mask, "--cpu-strict", "1")
                val tps = runCatching {
                    // Output to a file and stderr discarded: nothing can fill a pipe and stall the bench or us.
                    val p = ProcessBuilder(args).directory(ctx.filesDir)
                        .redirectOutput(outFile).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
                    bench = p
                    try {
                        val t0 = System.currentTimeMillis()
                        while (!p.waitFor(250, TimeUnit.MILLISECONDS)) {
                            if (cancelled || ServerService.busy) { interrupted = true; error("interrupted") }
                            if (System.currentTimeMillis() - t0 > TRY_TIMEOUT_MS) error("timeout")
                        }
                    } finally { if (p.isAlive) p.destroyForcibly(); bench = null }
                    val out = outFile.readText()
                    JSONArray(out.substring(out.indexOf('['))).getJSONObject(0).getDouble("avg_ts")
                }.getOrNull()
                outFile.delete()
                if (interrupted) break
                if (tps == null) continue
                ServerService.addLog("tokencast: tune $t threads${if (pin) " on fast cores" else ""}: %.1f tok/s".format(tps))
                if (best == null || tps > best.tps * 1.03) best = Pick(t, pin, tps)
                Thread.sleep(1500) // let clocks settle so later tries are not penalised by heat
            }
            if (interrupted) {
                ServerService.addLog("tokencast: tuning paused (${if (cancelled) "server stopped" else "a request came in"}); it runs again later")
                return null
            }
            val sp = sp(ctx)
            val b = best
            if (b == null) {
                // Nothing measured: after a couple of runs give up for this model, instead of benching on every start.
                val fails = sp.getInt("tune_fails:${key(model.id)}", 0) + 1
                val e = sp.edit().putInt("tune_fails:${key(model.id)}", fails)
                if (fails >= MAX_FAILED_RUNS) e.putString("tuned_for", key(model.id))
                e.apply()
                return null
            }
            // Only the writing threads and pinning: the prompt-reading threads stay as the user set them.
            val prefs = Prefs(ctx)
            prefs.threads = b.threads; prefs.pinBigCores = b.pin
            sp.edit().putString("tuned_for", key(model.id)).remove("tune_fails:${key(model.id)}").apply()
            return b
        } catch (_: InterruptedException) {
            return null
        } finally { bench?.destroyForcibly(); bench = null; active.set(false); progress = "" }
    }
}
