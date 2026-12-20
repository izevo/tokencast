package dev.tokencast

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Models: grouped inset lists. On this phone, downloads by size (App Store get-buttons that become progress
 * rings), add from a link or a file, and one external group: uncensored models on Aerless.
 */
class ModelsPage(private val a: MainActivity) {
    private val u = a.u
    private val prefs = a.prefs
    private lateinit var storage: TextView
    private lateinit var box: LinearLayout
    private var sig = ""

    companion object {
        const val UNCENSORED_URL = "https://aerless.ai/abliterated-model-api/"
        val UNCENSORED = listOf("DeepSeek V4.1 Flash", "GLM 5.3", "Kimi K3.1 Pro", "Qwen 4 35B")
    }

    fun build(col: LinearLayout): LinearLayout {
        storage = u.t("", Type.SUBHEAD, Ui.SUB, tnum = true)
        col.addView(storage)
        box = u.vbox()
        col.addView(box)

        val add = u.group(col, null, "Any GGUF model works: a direct download link, or a file already on the phone.")
        add.add(u.cell("Add from a link", titleColor = Ui.BLUE) { addFromLink() })
        add.add(u.cell("Add from a file", titleColor = Ui.BLUE) { a.pickFile() })

        // The one exception to "runs on this phone": a link out to Aerless.
        val more = u.group(col, "More", "Opens aerless.ai in your browser. These models run on Aerless, not on this phone. 18+ only.")
        val row = u.cell("Uncensored models", "via Aerless AI", minHeight = 64, acc = Ui.Acc.EXTERNAL) { a.openUrl(UNCENSORED_URL) }
        row.view.addView(FrameLayout(a).apply {
            background = u.round(Ui.alpha(Color.WHITE, 0.08f), u.dp(7))
            addView(ImageView(a).apply { setImageResource(R.drawable.ic_aerless) }, FrameLayout.LayoutParams(u.dp(22), u.dp(16), Gravity.CENTER))
        }, 0, LinearLayout.LayoutParams(u.dp(29), u.dp(29)).apply { rightMargin = u.dp(15) })
        row.value.visibility = View.VISIBLE
        row.value.text = "18+"; row.value.setTextColor(Ui.SUB); row.value.textSize = 12f
        row.value.background = u.round(Ui.FILL, u.dp(6)); row.value.setPadding(u.dp(6), u.dp(1), u.dp(6), u.dp(1))
        more.add(row.view, 60)
        UNCENSORED.forEach { name ->
            more.add(u.cell(name, acc = Ui.Acc.EXTERNAL) { a.openUrl(UNCENSORED_URL) }.apply { view.setPadding(u.dp(60), u.dp(11), u.dp(16), u.dp(11)) }.view, 60)
        }
        refresh(force = true)
        return col
    }

    fun refresh(force: Boolean = false) {
        val all = Models.all(a)
        val s = prefs.modelId + all.joinToString { m ->
            val d = Models.state(a, m)
            "${m.id}:${Models.isReady(a, m)}:${d?.let { if (it.total > 0) it.done * 100 / it.total else -1 }}:${d?.status}:${Models.progress[m.id]?.div(10_000_000)}:${Models.errors[m.id]}"
        } + ServerService.ready
        if (s == sig && !force) return
        sig = s
        val ram = Models.phoneRamGb()
        storage.text = "%.1f GB free on this phone".format(Models.freeSpaceMb(a) / 1024.0) + if (ram > 0) " · $ram GB RAM" else ""
        box.removeAllViews()
        val (have, get) = all.partition { Models.isReady(a, it) }
        var first = true
        if (have.isNotEmpty()) {
            val g = u.group(box, "On this phone", if (have.size > 1) "Hold a model to delete it." else null, first = true); first = false
            have.sortedByDescending { it.id == prefs.modelId }.forEach { g.add(haveRow(it)) }
            have.firstOrNull { it.id == prefs.modelId }?.let { m -> g.add(u.cell("Test speed", titleColor = Ui.BLUE) { speedTest(m) }) }
        }
        // Grouped by size; models too big for this phone go last so nobody downloads 17 GB onto a 6 GB phone by mistake.
        val (fit, tooBig) = get.partition { Models.fits(it, ram) }
        for (tier in Models.tiers + "") {
            val list = fit.filter { it.tier == tier }
            if (list.isEmpty()) continue
            val g = u.group(box, if (first) "Download · " + tier.ifEmpty { "Added by you" } else tier.ifEmpty { "Added by you" }, first = first); first = false
            list.forEach { g.add(getRow(it)) }
        }
        if (tooBig.isNotEmpty()) {
            val g = u.group(box, "Needs a phone with more RAM")
            tooBig.forEach { g.add(getRow(it)) }
        }
    }

    private fun size(m: Model): String {
        val mb = (if (m.bytes > 0) m.bytes else Models.sizeOnDisk(a, m)) / 1_048_576
        return if (mb >= 1000) "%.1f GB".format(mb / 1024.0) else "$mb MB"
    }

    /** "measured" numbers say so; catalog estimates say "about". The best speed seen on this phone wins. */
    private fun speed(m: Model): String = when {
        prefs.bestTpsFor(m.id) > 0 -> "measured %.0f tok/s on this phone".format(prefs.bestTpsFor(m.id))
        else -> m.speed
    }

    /** Gemma's licence line, shown on every Gemma row. */
    private fun gemma(m: Model) = if (m.id.startsWith("gemma")) "\n" + Models.GEMMA_TERMS + "." else ""

    private fun haveRow(m: Model): Ui.Cell {
        val inUse = prefs.modelId == m.id
        val c = u.cell(m.name, listOf(size(m), speed(m)).filter { it.isNotEmpty() }.joinToString(" · ") + gemma(m), if (inUse) "In use" else null)
        if (inUse) {
            c.title.typeface = Fonts.inter(600)
            c.view.addView(u.dot(Ui.EMERALD, 8), 0, LinearLayout.LayoutParams(u.dp(8), u.dp(8)).apply { rightMargin = u.dp(10) })
            c.value.setTextColor(Ui.EMERALD)
        } else {
            c.trailing.addView(u.capsule("Use", Ui.FILL) {
                prefs.modelId = m.id; refresh(force = true)
                if (prefs.wantRunning) { ServerService.start(a); a.toast("Switching to ${m.name}") } else a.toast("${m.name} chosen")
            }.apply { setTextColor(Ui.BLUE) }, FrameLayout.LayoutParams(-2, u.dp(30), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = u.dp(8) })
            c.view.setOnLongClickListener { confirmDelete(m); true }
        }
        return c
    }

    private fun getRow(m: Model): Ui.Cell {
        val dl = Models.state(a, m)
        val imp = Models.progress[m.id]
        val err = Models.errors[m.id]
        val detail = when {
            dl != null && dl.status == android.app.DownloadManager.STATUS_PAUSED -> "Waiting for a connection…"
            dl != null && dl.total > 0 -> "Downloading ${dl.done * 100 / dl.total}% · ${dl.done / 1_048_576} of ${dl.total / 1_048_576} MB"
            dl != null -> "Starting download…"
            imp != null -> "Copying… ${imp / 1_048_576} MB"
            err != null -> err
            else -> m.note + "\n" + listOf(size(m), if (m.minRam > 0) "needs ${m.minRam} GB RAM" else "", speed(m)).filter { it.isNotEmpty() }.joinToString(" · ") + gemma(m)
        }
        val c = u.cell(m.name, detail)
        if (err != null && dl == null) c.sub.setTextColor(Ui.RED)
        if (dl == null && imp == null && Models.bestFor(Models.phoneRamGb())?.id == m.id)
            c.title.text = android.text.SpannableStringBuilder(m.name + "  ").append("Best for this phone",
                android.text.style.ForegroundColorSpan(Ui.EMERALD), 0).also {
                it.setSpan(android.text.style.RelativeSizeSpan(0.76f), m.name.length + 2, it.length, 0)
            }
        val btn = GetButton(a)
        btn.progress = when { dl != null && dl.total > 0 -> dl.done.toFloat() / dl.total; dl != null -> 0f; else -> -1f }
        if (imp == null) c.trailing.addView(btn, FrameLayout.LayoutParams(u.dp(30), u.dp(30), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = u.dp(12) })
        btn.contentDescription = if (dl != null) "Stop downloading ${m.name}" else "Download ${m.name}"
        btn.setOnClickListener {
            Motion.tick(btn)
            if (dl != null) { Models.cancel(a, m); refresh(force = true); return@setOnClickListener }
            val ram = Models.phoneRamGb()
            val go = { Models.download(a, m); refresh(force = true); a.toast("Downloading ${m.name}. You can close the app.") }
            if (m.bytes / 1_048_576 > Models.freeSpaceMb(a)) a.toast("Not enough free space")
            else if (!Models.fits(m, ram)) AlertDialog.Builder(a).setTitle("${m.name} may not run here")
                .setMessage("It needs a phone with about ${m.minRam} GB of RAM, and this one has $ram GB. Android may close the server while it loads.")
                .setPositiveButton("Download anyway") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
            else go()
        }
        return c
    }

    private fun addFromLink() {
        val input = EditText(a).apply {
            hint = "https://huggingface.co/…/resolve/main/model.gguf"; setSingleLine(); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(Ui.TERTIARY); typeface = Fonts.mono()
        }
        val wrap = FrameLayout(a).apply { setPadding(u.dp(20), u.dp(8), u.dp(20), 0); addView(input) }
        AlertDialog.Builder(a).setTitle("Download a model from a link").setView(wrap)
            .setPositiveButton("Download") { _, _ ->
                runCatching { Models.addUrl(a, input.text.toString().trim()) }
                    .onSuccess { Models.download(a, it); refresh(force = true); a.toast("Downloading ${it.name}") }
                    .onFailure { a.toast(it.message ?: "That link did not work") }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(m: Model) {
        AlertDialog.Builder(a).setTitle("Delete ${m.name}?")
            .setMessage("Frees ${Models.sizeOnDisk(a, m) / 1_048_576} MB. You can download it again later.")
            .setPositiveButton("Delete") { _, _ -> Models.remove(a, m); refresh(force = true); a.toast("${m.name} deleted") }
            .setNegativeButton("Cancel", null).show()
    }

    /** Measures this phone with the loaded model, through the running server, and offers the result to share. */
    private fun speedTest(m: Model) {
        if (!ServerService.alive || !ServerService.ready) { a.toast("Start the core first"); return }
        val dlg = AlertDialog.Builder(a).setTitle("Testing ${m.name}…").setMessage("Reading a long prompt, then writing 128 tokens. This takes a few seconds to a minute.")
            .setNegativeButton("Close", null).show()
        Thread {
            val res = runCatching {
                // A fresh random prefix so the prompt cache cannot skip work.
                val text = "Note ${System.nanoTime()}. " + "The phone in your drawer can run a language model and serve it to every computer on your network. ".repeat(24) +
                    "Write a long story about a robot who learns to cook."
                val body = org.json.JSONObject().put("messages", org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("content", text)))
                    .put("max_tokens", 128).put("temperature", 0.7).put("ignore_eos", true).put("stream", false)
                    .put("chat_template_kwargs", org.json.JSONObject().put("enable_thinking", false))
                val c = java.net.URL("http://127.0.0.1:${Prefs.LLAMA_PORT}/v1/chat/completions").openConnection() as java.net.HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 300_000
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                check(c.responseCode == 200) { "The server answered ${c.responseCode}" }
                val tm = org.json.JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONObject("timings")
                Triple(tm.optInt("prompt_n"), tm.optDouble("prompt_per_second"), tm.optDouble("predicted_per_second"))
            }
            a.ui.post {
                dlg.dismiss()
                res.onSuccess { (pn, pp, tg) ->
                    if (tg > prefs.bestTpsFor(m.id)) prefs.setBestTpsFor(m.id, tg.toFloat())
                    val soc = if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else android.os.Build.HARDWARE
                    val line = "TokenCast ${Updater.current(a)}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} ($soc, ${Models.phoneRamGb()} GB), ${m.name}: " +
                        "writes %.1f tok/s, reads %.0f tok/s".format(tg, pp)
                    AlertDialog.Builder(a).setTitle("%.1f tokens/s".format(tg))
                        .setMessage("Writing: %.1f tokens per second\nReading the prompt: %.0f tokens per second ($pn tokens)\n\n%s".format(tg, pp, line))
                        .setPositiveButton("Copy result") { _, _ -> a.copy("Speed result", line) }
                        .setNegativeButton("Close", null).show()
                    refresh(force = true)
                }.onFailure { a.toast("Speed test failed: ${it.message}") }
            }
        }.start()
    }
}

/** App Store get-button: a 30dp circle with a blue down arrow; while downloading, a progress ring around a stop square. */
@SuppressLint("ViewConstructor")
class GetButton(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    /** -1 = idle; 0..1 = downloading. */
    var progress = -1f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init { isClickable = true; Motion.pressable(this, 0.9f) }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val rad = minOf(width, height) / 2f
        if (progress < 0f) {
            p.style = Paint.Style.FILL; p.color = Ui.FILL
            c.drawCircle(cx, cy, rad, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * d; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = Ui.BLUE
            c.drawLine(cx, cy - 6 * d, cx, cy + 5.5f * d, p)
            c.drawLine(cx - 4.5f * d, cy + 1f * d, cx, cy + 5.5f * d, p)
            c.drawLine(cx + 4.5f * d, cy + 1f * d, cx, cy + 5.5f * d, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = Ui.FILL2; p.strokeCap = Paint.Cap.ROUND
            val rr = rad - 2 * d
            c.drawCircle(cx, cy, rr, p)
            p.color = Ui.BLUE
            r.set(cx - rr, cy - rr, cx + rr, cy + rr)
            c.drawArc(r, -90f, 360f * progress.coerceIn(0.02f, 1f), false, p)
            p.style = Paint.Style.FILL
            r.set(cx - 4 * d, cy - 4 * d, cx + 4 * d, cy + 4 * d)
            c.drawRoundRect(r, 1.5f * d, 1.5f * d, p)
        }
    }
}
