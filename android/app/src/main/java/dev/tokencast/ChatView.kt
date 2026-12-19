package dev.tokencast

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Chat with the model on this phone, through the same local API other apps use. */
class ChatView(private val act: Activity, private val u: Ui, private val prefs: Prefs) {

    private val ui = Handler(Looper.getMainLooper())
    private val history = mutableListOf<Pair<String, String>>() // role, text
    private val list = u.vbox().apply { setPadding(u.dp(18), u.dp(8), u.dp(18), u.dp(12)) }
    private val scroll = ScrollView(act).apply { isFillViewport = true; addView(list) }
    private val input = EditText(act).apply {
        hint = "Message"; setTextColor(Color.WHITE); setHintTextColor(Ui.SUB); textSize = 16f
        background = u.round(Ui.CARD, u.dp(20)); setPadding(u.dp(16), u.dp(9), u.dp(16), u.dp(9)); minHeight = u.dp(40)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 5
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { refreshSend() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
    }
    private val send = android.widget.ImageView(act).apply {
        setImageResource(R.drawable.ic_send); scaleType = android.widget.ImageView.ScaleType.CENTER
        background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Ui.BLUE) }
        contentDescription = "Send"
        setOnClickListener { Motion.tick(this); if (busy) stop() else submit() }
        Motion.pressable(this, 0.9f)
    }
    private val emptyOrb = OrbView(act).apply { radiusFrac = 0.26f }
    private val emptyBox = u.vbox().apply { gravity = Gravity.CENTER; setPadding(0, u.dp(80), 0, 0) }
    private val empty = u.text(if (prefs.chatRouter && Router.active(act).isNotEmpty()) "Uses the router: free cloud models first, this phone when they run out." else "Runs on this phone. Nothing you type leaves it.", 15f, Ui.SUB).apply {
        gravity = Gravity.CENTER; setPadding(u.dp(24), u.dp(4), u.dp(24), 0)
    }
    private val offline = u.text("Turn the server on in the Server tab to chat.", 13f, Ui.ORANGE).apply {
        gravity = Gravity.CENTER; setPadding(0, u.dp(6), 0, u.dp(6))
    }

    @Volatile private var busy = false
    @Volatile private var conn: HttpURLConnection? = null

    val view: View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        addView(offline, LinearLayout.LayoutParams(-1, -2))
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = u.hbox().apply { gravity = Gravity.BOTTOM; setPadding(u.dp(14), u.dp(6), u.dp(14), u.dp(90)) }
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(send, LinearLayout.LayoutParams(u.dp(40), u.dp(40)).apply { leftMargin = u.dp(8) })
        addView(bar, LinearLayout.LayoutParams(-1, -2))
        emptyBox.addView(emptyOrb, LinearLayout.LayoutParams(-1, u.dp(150)))
        emptyBox.addView(empty)
        list.addView(emptyBox)
    }

    fun newChat() { if (!busy) { history.clear(); list.removeAllViews(); list.addView(emptyBox) } }

    fun onShown() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    fun onTick(ready: Boolean) {
        emptyOrb.set(if (!ready) OrbView.Mode.OFF else if (busy) OrbView.Mode.WRITING else OrbView.Mode.READY, if (busy) 20.0 else null)
        offline.visibility = if (ready) View.GONE else View.VISIBLE
        this.ready = ready
        refreshSend()
    }

    private var ready = false

    /** Blue only when there is something to send; grey with a dim arrow otherwise, like iMessage. */
    private fun refreshSend() {
        val canSend = ready && input.text.isNotBlank()
        send.isEnabled = busy || canSend
        val fill = when { busy -> Ui.FILL2; canSend -> Ui.BLUE; else -> Ui.FILL2 }
        (send.background as android.graphics.drawable.GradientDrawable).setColor(fill)
        send.imageAlpha = if (busy || canSend) 255 else 77
    }

    private fun bubble(text: String, mine: Boolean): TextView {
        list.removeView(emptyBox)
        val t = u.text(text, 16f, Color.WHITE).apply {
            background = u.round(if (mine) Ui.BLUE else Ui.CARD, u.dp(18))
            setPadding(u.dp(14), u.dp(10), u.dp(14), u.dp(10)); setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
        }
        val lp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = u.dp(10); gravity = if (mine) Gravity.END else Gravity.START
            if (mine) leftMargin = u.dp(48) else rightMargin = u.dp(24)
        }
        list.addView(t, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return t
    }

    private fun meta(s: String): TextView {
        val t = u.text(s, 12f, Ui.SUB).apply { setPadding(u.dp(6), u.dp(4), 0, 0) }
        list.addView(t); return t
    }

    private fun submit() {
        val msg = input.text.toString().trim()
        if (msg.isEmpty()) return
        input.setText("")
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        history += "user" to msg
        bubble(msg, true)
        val out = bubble("…", false)
        busy = true; send.setImageResource(R.drawable.ic_stop); (send.background as android.graphics.drawable.GradientDrawable).setColor(Ui.FILL2)
        Thread { stream(out) }.start()
    }

    /** Just enough markdown for chat: **bold**, `code`, and # headings. */
    private fun md(src: String): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        src.lines().forEachIndexed { li, raw ->
            if (li > 0) sb.append('\n')
            val line = raw.replace(Regex("^#{1,6}\\s+"), "")
            val heading = line != raw
            val start = sb.length
            var i = 0
            while (i < line.length) {
                val bold = line.startsWith("**", i); val code = line[i] == '`'
                val close = when { bold -> line.indexOf("**", i + 2); code -> line.indexOf('`', i + 1); else -> -1 }
                if ((bold || code) && close > 0) {
                    val inner = line.substring(i + if (bold) 2 else 1, close)
                    val s0 = sb.length; sb.append(inner)
                    if (bold) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s0, sb.length, 0)
                    else { sb.setSpan(android.text.style.TypefaceSpan("monospace"), s0, sb.length, 0)
                           sb.setSpan(android.text.style.ForegroundColorSpan(Color.parseColor("#E5E5EA")), s0, sb.length, 0) }
                    i = close + if (bold) 2 else 1
                } else { sb.append(line[i]); i++ }
            }
            if (heading) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, sb.length, 0)
        }
        return sb
    }

    private fun stop() { runCatching { conn?.disconnect() } }

    private fun stream(out: TextView) {
        val sb = StringBuilder()
        var tokens = 0; var tps = 0.0; var err: String? = null; var provider = ""
        val t0 = System.currentTimeMillis(); var tFirst = 0L
        try {
            val msgs = JSONArray()
            // Small models drift without instructions (coding-tuned ones invent a task for "hi"), so set the scene.
            msgs.put(JSONObject().put("role", "system").put("content",
                "You are a friendly assistant in a chat app on the user's phone. Reply to exactly what the user says. " +
                "For greetings or small talk, answer in one short sentence. Only write code when the user asks for code. " +
                "Never invent files, errors or tasks the user did not mention."))
            history.takeLast(8).forEach { (r, c) -> msgs.put(JSONObject().put("role", r).put("content", c)) }
            val viaRouter = prefs.chatRouter && Router.active(act).isNotEmpty()
            val body = JSONObject().put("model", if (viaRouter) Router.AUTO else prefs.modelId).put("messages", msgs).put("stream", true)
                .put("temperature", 0.6).put("top_p", 0.9).put("max_tokens", 1024)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            val c = URL("http://127.0.0.1:${Prefs.PORT}/v1/chat/completions").openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 120_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) throw RuntimeException(runCatching { JSONObject(c.errorStream.bufferedReader().readText()).getJSONObject("error").getString("message") }.getOrNull() ?: "Server answered ${c.responseCode}")
            provider = c.getHeaderField("X-TokenCast-Provider")?.takeIf { it != "this phone" } ?: ""
            var last = 0L
            c.inputStream.bufferedReader().forEachLine { line ->
                if (!line.startsWith("data: ") || line.contains("[DONE]")) return@forEachLine
                val o = JSONObject(line.removePrefix("data: "))
                o.optJSONObject("timings")?.let { tm -> tokens = tm.optInt("predicted_n", tokens); tps = tm.optDouble("predicted_per_second", tps) }
                val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: return@forEachLine
                val delta = ch.optJSONObject("delta")
                val piece = if (delta == null || delta.isNull("content")) "" else delta.optString("content", "")
                if (piece.isNotEmpty()) {
                    if (tFirst == 0L) tFirst = System.currentTimeMillis()
                    sb.append(piece)
                    val now = System.currentTimeMillis()
                    if (now - last > 50) { last = now; val s = sb.toString(); ui.post { out.text = md(s); scroll.fullScroll(View.FOCUS_DOWN) } }
                }
            }
        } catch (e: Exception) {
            if (sb.isEmpty()) err = if (conn == null) e.message else "Stopped"
        }
        conn = null
        val text = sb.toString().trim().ifEmpty { err ?: "(no reply)" }
        if (sb.isNotEmpty()) history += "assistant" to text
        val secs = (System.currentTimeMillis() - t0) / 1000.0
        ui.post {
            out.text = md(text)
            if (sb.isEmpty()) out.setTextColor(Ui.SUB)
            if (provider.isNotEmpty() && sb.isNotEmpty()) meta("$provider, %.1f s".format(secs)) else if (tps > 0) meta("%.0f tok/s, %.1f s".format(tps, secs))
            busy = false; send.setImageResource(R.drawable.ic_send); refreshSend()
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }
}
