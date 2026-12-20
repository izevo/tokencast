package dev.tokencast

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * The Chat tab: Messages-grade transcript, reply badges from the router's real response headers, stop / regenerate /
 * copy, a context meter fed by the server's exact `usage`, compaction that summarises older turns through a real
 * request, and the current conversation saved to filesDir so it survives a restart.
 */
class ChatView(private val act: Activity, private val u: Ui, private val prefs: Prefs) {

    private val ui = Handler(Looper.getMainLooper())
    private val store = ChatStore(act).apply { load() }
    private val sp = act.getSharedPreferences("chat", Context.MODE_PRIVATE)

    // ---------- state ----------
    @Volatile private var busy = false
    @Volatile private var compacting = false
    @Volatile private var stopRequested = false
    /** Just sent: keep the newest text in view until the reader scrolls away. */
    private var follow = false
    @Volatile private var conn: HttpURLConnection? = null
    /** A streamed update is waiting on the main thread; the next one is skipped until it ran. */
    @Volatile private var uiPending = false
    private var ready = false
    private var win: ChatApi.Window? = null
    private var winAt = 0L
    private var flashMsg: String? = null
    private var flashColor = Ui.ORANGE
    private val rows = HashMap<Long, Row>()

    private var autoCompact: Boolean
        get() = sp.getBoolean("autoCompact", true)
        set(v) { sp.edit().putBoolean("autoCompact", v).apply() }

    /** Router (auto) / This phone / one provider. Falls back when the saved choice is no longer available. */
    private var source: ChatApi.Source
        get() {
            val s = ChatApi.Source.parse(sp.getString("source", null))
            val active = Router.active(act)
            return when {
                s == null -> if (prefs.chatRouter && active.isNotEmpty()) ChatApi.Source("auto") else ChatApi.Source("phone")
                s.kind == "provider" && active.none { it.id == s.providerId } -> if (active.isNotEmpty()) ChatApi.Source("auto") else ChatApi.Source("phone")
                s.kind == "auto" && active.isEmpty() -> ChatApi.Source("phone")
                else -> s
            }
        }
        set(v) { sp.edit().putString("source", v.key()).apply() }

    // ---------- views ----------
    private val list = u.vbox().apply { setPadding(u.dp(Ui.MARGIN), u.dp(10), u.dp(Ui.MARGIN), u.dp(16)) }
    private val scroll = ScrollView(act).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(list) }
    private val downPill = FrameLayout(act).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.alpha(Ui.CARD, 0.92f)); setStroke(u.hair(), Ui.alpha(Color.WHITE, 0.12f)) }
        elevation = u.dpf(6f); visibility = View.GONE; contentDescription = "Scroll to the newest message"
        addView(Glyph(act, "down", Color.WHITE), FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { Motion.tick(this); scroll.smoothScrollTo(0, list.height) }
    }

    private val sourceLabel = u.t("", Type.FOOTNOTE, Ui.BLUE)
    private val sourceChev = Glyph(act, "chev", Ui.BLUE)
    private val meterLabel = u.t("", Type.CAPTION, Ui.SUB, tnum = true).apply {
        typeface = Fonts.mono(); gravity = Gravity.END; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val meterBar = MeterBar(act)
    private val meter = u.vbox().apply {
        setPadding(u.dp(Ui.MARGIN), u.dp(2), u.dp(Ui.MARGIN), u.dp(8))
        val top = u.hbox()
        val src = u.hbox().apply {
            addView(sourceLabel); addView(sourceChev, LinearLayout.LayoutParams(u.dp(16), u.dp(16)).apply { leftMargin = u.dp(2) })
            setPadding(0, u.dp(4), u.dp(12), u.dp(4))
            setOnClickListener { Motion.tick(this); pickSource(this) }
        }
        top.addView(src)
        top.addView(meterLabel, LinearLayout.LayoutParams(0, -2, 1f))
        addView(top, LinearLayout.LayoutParams(-1, -2))
        addView(meterBar, LinearLayout.LayoutParams(-1, u.dp(3)).apply { topMargin = u.dp(4) })
        contentDescription = "Context used. Opens the context sheet."
        setOnClickListener { Motion.tick(this); contextSheet() }
    }

    private val input = EditText(act).apply {
        hint = "Message"; setTextColor(Color.WHITE); setHintTextColor(Ui.TERTIARY)
        u.style(this, Type.CALLOUT)
        background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = u.dpf(20f); setStroke(u.hair(), Ui.SEPARATOR) }
        setPadding(u.dp(16), u.dp(8), u.dp(16), u.dp(8)); minHeight = u.dp(36)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 6
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { refreshSend(); refreshMeter(false) }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
    }
    private val sendFill = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.FILL2) }
    private val arrow = ImageView(act).apply { setImageResource(R.drawable.ic_send); scaleType = ImageView.ScaleType.CENTER }
    private val square = ImageView(act).apply { setImageResource(R.drawable.ic_stop); scaleType = ImageView.ScaleType.CENTER; alpha = 0f }
    private val send = FrameLayout(act).apply {
        background = sendFill; contentDescription = "Send"
        addView(arrow, FrameLayout.LayoutParams(-1, -1)); addView(square, FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { Motion.tick(this); if (busy) stop() else submit() }
        Motion.pressable(this, 0.9f)
    }
    private val morph = Spring(0f, Motion.SNAPPY) { p ->
        arrow.alpha = (1f - p).coerceIn(0f, 1f) * (if (send.isEnabled) 1f else 0.3f); arrow.rotation = 90f * p
        square.alpha = p.coerceIn(0f, 1f); square.rotation = -90f * (1f - p)
    }

    private val emptyOrb = OrbView(act).apply { radiusFrac = 0.26f }
    private val emptyLine = u.t("", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(u.dp(24), u.dp(4), u.dp(24), 0) }
    private val emptyBox = u.vbox().apply {
        gravity = Gravity.CENTER; setPadding(0, u.dp(60), 0, 0)
        addView(emptyOrb, LinearLayout.LayoutParams(-1, u.dp(150))); addView(emptyLine)
    }
    private val offline = u.t("Turn the server on in the Home tab to chat.", Type.FOOTNOTE, Ui.ORANGE).apply {
        gravity = Gravity.CENTER; setPadding(0, u.dp(6), 0, u.dp(6))
    }
    private val composer = u.hbox().apply {
        gravity = Gravity.BOTTOM; setPadding(u.dp(Ui.MARGIN), u.dp(6), u.dp(Ui.MARGIN), u.dp(90))
        addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        addView(send, LinearLayout.LayoutParams(u.dp(34), u.dp(34)).apply { leftMargin = u.dp(8); bottomMargin = u.dp(1) })
    }

    val view: View = FrameLayout(act).apply {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(offline, LinearLayout.LayoutParams(-1, -2))
        col.addView(meter, LinearLayout.LayoutParams(-1, -2))
        col.addView(View(act).apply { setBackgroundColor(Ui.SEPARATOR) }, LinearLayout.LayoutParams(-1, u.hair()))
        val mid = FrameLayout(act)
        mid.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        mid.addView(downPill, FrameLayout.LayoutParams(u.dp(32), u.dp(32), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = u.dp(8) })
        col.addView(mid, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(composer, LinearLayout.LayoutParams(-1, -2))
        addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    init {
        // A reply that was still streaming when the app died: keep what arrived, mark it.
        store.msgs.filter { it.role == "assistant" && it.totalMs == 0L && !it.error }.forEach {
            if (it.text.isBlank()) { it.error = true; it.text = "Interrupted before the reply arrived." } else it.stopped = true
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> if (nearBottom()) showPill(false) }
        // Dragging the transcript hands scrolling back to the reader until they return to the bottom.
        @Suppress("ClickableViewAccessibility")
        scroll.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_MOVE) follow = false; false }
        // The tab bar hides while the keyboard is up, so the composer drops its tab-bar clearance then.
        view.viewTreeObserver.addOnGlobalLayoutListener {
            val r = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(r)
            val h = view.rootView.height
            val keyboard = h - r.bottom > h / 4
            val want = if (keyboard) u.dp(8) else u.dp(90)
            if (composer.paddingBottom != want) {
                composer.setPadding(composer.paddingLeft, composer.paddingTop, composer.paddingRight, want)
                if (follow) scroll.post { scroll.scrollTo(0, list.height) }
            }
        }
        rebuild()
        refreshSource()
        refreshSend()
    }

    // ================= public API used by MainActivity =================

    fun newChat() {
        if (busy || compacting) return
        store.clear(); rebuild(); refreshMeter(true)
    }

    fun onShown() {
        refreshSource(); refreshWindow(force = true)
        scroll.post { scroll.scrollTo(0, list.height); showPill(false) }
    }

    fun onTick(ready: Boolean) {
        emptyOrb.set(if (!ready) OrbView.Mode.OFF else if (busy) OrbView.Mode.WRITING else OrbView.Mode.READY, if (busy) 20.0 else null)
        offline.visibility = if (ready) View.GONE else View.VISIBLE
        val changed = ready != this.ready
        this.ready = ready
        refreshSend()
        if (changed || System.currentTimeMillis() - winAt > 30_000) refreshWindow(force = changed)
    }

    /** Opens the source menu (Router / This phone / one provider). MainActivity may call this from the nav title. */
    fun pickSource(anchor: View) {
        val cur = source
        val items = mutableListOf<MenuItem>()
        val active = Router.active(act)
        if (active.isNotEmpty()) items += MenuItem("Router (auto)", checked = cur.kind == "auto") { chooseSource(ChatApi.Source("auto")) }
        items += MenuItem("This phone", checked = cur.kind == "phone") { chooseSource(ChatApi.Source("phone")) }
        active.forEach { p -> items += MenuItem(p.name, checked = cur.kind == "provider" && cur.providerId == p.id) { chooseSource(ChatApi.Source("provider", p.id)) } }
        menu(anchor, items, footer = privacyLine(cur), below = true)
    }

    // ================= source, meter =================

    private fun chooseSource(s: ChatApi.Source) {
        if (s == source) return
        source = s
        // Different model, different tokenizer: the last exact count no longer applies.
        store.usedExact = -1; store.save()
        refreshSource(); refreshWindow(force = true)
    }

    private fun sourceName(s: ChatApi.Source) = when (s.kind) {
        "auto" -> "Router (auto)"
        "provider" -> Router.byId(act, s.providerId)?.name ?: s.providerId
        else -> "This phone"
    }

    private fun privacyLine(s: ChatApi.Source) = when (s.kind) {
        "phone" -> "Runs on this phone. Nothing you type leaves it."
        "provider" -> "Messages go to ${sourceName(s)}."
        else -> "Messages may go to a cloud provider."
    }

    private fun refreshSource() {
        val s = source
        sourceLabel.text = sourceName(s)
        emptyLine.text = privacyLine(s)
    }

    private fun refreshWindow(force: Boolean) {
        if (!force && win != null && System.currentTimeMillis() - winAt < 30_000) return
        winAt = System.currentTimeMillis()
        val s = source
        Thread {
            val w = ChatApi.window(act, prefs, s)
            ui.post { win = w; refreshMeter(true) }
        }.start()
    }

    private fun est(s: String) = (s.length + 3) / 4

    /** Tokens the next request would carry, and whether any of it is an estimate. */
    private fun usedNow(): Pair<Int, Boolean> {
        val typed = input.text.toString().trim().let { if (it.isEmpty() || it == "/compact") 0 else est(it) }
        val ctxMsgs = store.context()
        if (store.usedExact >= 0) {
            val after = store.msgs.drop(store.usedAt).filter { it in ctxMsgs }.sumOf { est(it.text) }
            return store.usedExact + after + typed to (after + typed > 0)
        }
        if (ctxMsgs.isEmpty() && store.summary.isBlank()) return typed to (typed > 0)
        val base = est(ChatApi.SYSTEM) + (if (store.summary.isBlank()) 0 else store.summaryTokens + 8) + ctxMsgs.sumOf { est(it.text) + 4 }
        return base + typed to true
    }

    private fun refreshMeter(animate: Boolean) {
        val w = win
        val (used, approx) = usedNow()
        val f = flashMsg
        if (f != null) { meterLabel.text = f; meterLabel.setTextColor(flashColor); meterLabel.typeface = Fonts.inter(400) }
        else {
            meterLabel.setTextColor(Ui.SUB); meterLabel.typeface = Fonts.mono()
            meterLabel.text = when {
                compacting -> "Compacting…"
                w == null -> (if (approx) "~" else "") + kTokens(used)
                else -> (if (approx) "~" else "") + kTokens(used) + " of " + (if (w.estimate) "~" else "") + kWindow(w.tokens)
            }
        }
        meterBar.set(if (w == null || w.tokens <= 0) 0f else used.toFloat() / w.tokens, animate)
    }

    private fun flash(msg: String, color: Int = Ui.ORANGE, ms: Long = 4000) {
        flashMsg = msg; flashColor = color; refreshMeter(false)
        ui.postDelayed({ if (flashMsg == msg) { flashMsg = null; refreshMeter(false) } }, ms)
    }

    // ================= composer =================

    /** Blue only when there is something to send; grey with a dim arrow otherwise, like iMessage. */
    private fun refreshSend() {
        val canSend = ready && input.text.isNotBlank() && !compacting
        send.isEnabled = busy || canSend
        sendFill.setColor(if (busy) Ui.FILL2 else if (canSend) Ui.BLUE else Ui.FILL2)
        send.contentDescription = if (busy) "Stop" else "Send"
        morph.to(if (busy) 1f else 0f)
        if (!morph.isRunning) arrow.alpha = if (busy) 0f else if (canSend) 1f else 0.3f
    }

    private fun hideKeyboard() =
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)

    private fun submit() {
        val msg = input.text.toString().trim()
        if (msg.isEmpty() || busy || compacting) return
        if (msg == "/compact") { input.setText(""); compact(auto = false); return }
        val w = win
        if (w != null && est(msg) > w.tokens) {
            flash("This message is larger than the model's context (${kWindow(w.tokens)}).", Ui.RED, 5000); Motion.reject(send); return
        }
        input.setText(""); hideKeyboard(); follow = true
        val go = {
            val user = ChatMsg("user", msg)
            store.msgs += user; append(user)
            val reply = ChatMsg("assistant", "")
            store.msgs += reply; append(reply)
            store.save()
            startReply(reply)
        }
        // Over 80% with this message added: summarise older turns first, then send.
        val (used, _) = usedNow()
        if (autoCompact && w != null && (used + est(msg)) >= 0.8 * w.tokens && store.context().size > 4) compact(auto = true, then = go)
        else go()
    }

    private fun stop() { stopRequested = true; runCatching { conn?.disconnect() } }

    // ================= streaming a reply =================

    private fun startReply(msg: ChatMsg) {
        val row = rows[msg.id] ?: return
        busy = true; stopRequested = false; refreshSend(); refreshActions()
        msg.text = ""; msg.error = false; msg.stopped = false; msg.provider = ""; msg.model = ""; msg.fellBack = ""
        msg.promptTokens = -1; msg.completionTokens = -1; msg.tps = 0.0; msg.totalMs = 0; msg.ttftMs = 0; msg.tokensExact = false
        row.badge.visibility = View.GONE; row.detail.visibility = View.GONE
        val src = source
        val msgs = ChatApi.messages(store)
        var last = 0L; var lastSave = System.currentTimeMillis()
        uiPending = false
        Thread {
            val r = ChatApi.stream(act, prefs, src, msgs, { conn = it }, { stopRequested },
                onFirst = { ui.post { row.showText(); row.md.recolor(Color.WHITE); row.bubble.animate().alpha(1f).setDuration(150).start() } },
                onText = { s ->
                    // About 15 updates a second: the text is copied and cleaned only when one goes through, and at
                    // most one update waits on the main thread at a time.
                    val now = System.currentTimeMillis()
                    if (now - last > 66 && !uiPending) {
                        last = now; uiPending = true; val t = ChatApi.clean(s.toString())
                        ui.post {
                            uiPending = false
                            val stick = nearBottom(); row.md.set(t); afterGrow(stick)
                            msg.text = t
                            // Keep the partial reply on disk too (just this reply, off the main thread), so a kill
                            // mid-answer loses at most a second and a half.
                            if (System.currentTimeMillis() - lastSave > 1500) { lastSave = System.currentTimeMillis(); store.savePartial(msg); refreshMeter(false) }
                        }
                    }
                })
            ui.post { finishReply(msg, row, r) }
        }.start()
    }

    private fun finishReply(msg: ChatMsg, row: Row, r: ChatApi.Reply) {
        val text = ChatApi.clean(r.text.toString()).trim()
        msg.provider = r.provider; msg.model = r.respModel.ifEmpty { r.model }; msg.fellBack = r.fellBack
        msg.providerId = providerIdFor(r.provider)
        msg.promptTokens = r.promptTokens; msg.completionTokens = r.completionTokens; msg.tokensExact = r.exact
        msg.tps = r.tps; msg.ttftMs = r.ttftMs; msg.totalMs = r.totalMs; msg.stopped = r.stopped
        if (text.isEmpty()) {
            msg.error = true
            msg.text = when { r.error != null -> r.error!!; r.stopped -> "Stopped before the first word."; else -> "No reply." }
        } else {
            msg.text = text
            // Exact: the server's own count of what the model now holds (prompt + this reply).
            if (r.promptTokens >= 0 && r.completionTokens >= 0 && r.exact) {
                store.usedExact = r.promptTokens + r.completionTokens; store.usedAt = store.msgs.size
            }
        }
        val stick = nearBottom()
        row.bind(msg); row.bubble.alpha = 1f
        busy = false; refreshSend(); refreshActions()
        store.save()
        refreshMeter(true)
        afterGrow(stick)
        refreshWindow(force = false)
        if (!msg.error) Motion.tick(row.bubble)
        // Automatic compaction at 80% of the real window.
        val w = win
        if (autoCompact && w != null && !msg.error && store.usedExact >= 0 && store.usedExact >= 0.8 * w.tokens && store.context().size > 4)
            ui.postDelayed({ compact(auto = true) }, 400)
    }

    private fun providerIdFor(name: String): String = when {
        name.isEmpty() -> ""
        name.equals("this phone", true) -> "local"
        else -> Router.providers(act).firstOrNull { it.name.equals(name, true) || it.id.equals(name, true) }?.id ?: ""
    }

    private fun regenerate(msg: ChatMsg) {
        if (busy || compacting) return
        val i = store.msgs.indexOf(msg); if (i < 0) return
        // Anything after this reply goes; the reply itself is rewritten in place.
        if (i < store.msgs.size - 1) { store.msgs.subList(i + 1, store.msgs.size).clear(); store.usedExact = -1; rebuild() }
        val row = rows[msg.id] ?: return
        follow = true
        row.bubble.animate().alpha(0.4f).setDuration(200).start()
        if (store.usedAt > i) store.usedExact = -1
        startReply(msg)
    }

    // ================= compaction =================

    private fun compact(auto: Boolean, then: (() -> Unit)? = null) {
        if (busy || compacting) return
        val ctxMsgs = store.context()
        if (ctxMsgs.size <= 4) { if (!auto) flash("Nothing to compact yet."); then?.invoke(); return }
        val old = ctxMsgs.dropLast(4)
        compacting = true; refreshSend(); refreshMeter(false)
        val src = source
        // The instruction goes after the transcript too: small models follow whatever they read last.
        val transcript = buildString {
            append("Here is a conversation between a user and an assistant.\n\n<conversation>\n")
            if (store.summary.isNotBlank()) append("(Summary of what came before: ").append(store.summary).append(")\n\n")
            old.forEach { append(if (it.role == "user") "User: " else "Assistant: ").append(it.text.trim()).append("\n\n") }
            append("</conversation>\n\n").append(ChatApi.SUMMARY_PROMPT)
        }
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You write short, faithful summaries of conversations. " + ChatApi.SUMMARY_PROMPT))
            .put(JSONObject().put("role", "user").put("content", transcript))
        Thread {
            val r = ChatApi.complete(act, prefs, src, msgs, 500)
            ui.post {
                compacting = false
                val summary = ChatApi.clean(r.text.toString()).trim()
                if (r.error != null || summary.isEmpty()) {
                    refreshSend(); flash("Could not compact. Try again.", Ui.RED, 6000); Motion.reject(meter)
                    then?.invoke(); return@post
                }
                old.forEach { it.compacted = true }
                store.summary = summary
                // The summary's own size: completion tokens minus any hidden reasoning the model spent on it.
                store.summaryTokens = if (r.exact && r.completionTokens - r.reasoningTokens > 0) r.completionTokens - r.reasoningTokens else est(summary)
                val note = ChatMsg("note", summary).apply { noteCount = old.size; noteTokens = store.summaryTokens; tokensExact = r.exact }
                store.msgs.add(store.msgs.indexOf(old.last()) + 1, note)
                store.usedExact = -1
                store.save()
                rebuild()
                rows[note.id]?.view?.let { v -> v.alpha = 0f; v.animate().alpha(1f).setDuration(if (Motion.reduced) 0 else 400).setStartDelay(150).start() }
                Motion.confirm(meter)
                refreshSend(); refreshMeter(true)
                scroll.post { scroll.scrollTo(0, list.height) }
                then?.invoke()
            }
        }.start()
    }

    // ================= transcript rows =================

    private inner class Row(val msg: ChatMsg, val view: LinearLayout) {
        lateinit var bubble: LinearLayout
        lateinit var md: MdView
        lateinit var plain: TextView
        lateinit var dots: TypingDots
        lateinit var badge: LinearLayout
        lateinit var badgeIcon: FrameLayout
        lateinit var badgeText: TextView
        lateinit var detail: TextView
        lateinit var actions: LinearLayout

        fun showText() { dots.visibility = View.GONE; md.visibility = View.VISIBLE }

        /** Fills the row from the message (used on load and when a reply finishes). */
        fun bind(m: ChatMsg) {
            if (m.role == "user") { plain.text = m.text; return }
            dots.visibility = if (m.text.isEmpty() && !m.error) View.VISIBLE else View.GONE
            md.visibility = if (dots.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            md.recolor(if (m.error) Ui.SUB2 else Color.WHITE)
            md.set(m.text)
            bindBadge(m)
        }

        fun bindBadge(m: ChatMsg) {
            badgeIcon.removeAllViews()
            if (m.error || (m.provider.isEmpty() && !m.stopped)) { badge.visibility = View.GONE; return }
            badge.visibility = View.VISIBLE
            val sb = android.text.SpannableStringBuilder()
            fun dim(s: String, c: Int) { val a = sb.length; sb.append(s); sb.setSpan(android.text.style.ForegroundColorSpan(c), a, sb.length, 0) }
            val phone = m.providerId == "local"
            if (m.fellBack.isNotEmpty()) dim(if (m.fellBack == "yes") "Fell back · " else "Fell back from ${m.fellBack} · ", Ui.ORANGE)
            if (m.stopped) {
                val k = if (m.tokensExact && m.completionTokens >= 0) m.completionTokens else est(m.text)
                val n = (if (m.tokensExact && m.completionTokens >= 0) "" else "about ") + "%,d ".format(k) + if (k == 1) "token" else "tokens"
                sb.append("Stopped · $n")
                if (m.provider.isNotEmpty()) sb.append(" · ").append(if (phone) "On this phone" else m.provider)
            } else {
                sb.append(if (phone) "On this phone" else m.provider)
                val model = if (phone) Models.byId(act, ServerService.modelId.ifEmpty { prefs.modelId })?.name ?: m.model else m.model
                if (model.isNotEmpty()) sb.append(" · ").append(model)
                if (m.tps > 0) sb.append(" · ").append("%.0f tok/s".format(m.tps))
            }
            badgeText.text = sb
            if (phone) badgeIcon.addView(u.dot(Ui.EMERALD, 6), FrameLayout.LayoutParams(u.dp(6), u.dp(6), Gravity.CENTER))
            else {
                val res = if (m.providerId.isEmpty()) 0 else act.resources.getIdentifier("prov_${m.providerId}", "drawable", act.packageName)
                if (res != 0) badgeIcon.addView(ImageView(act).apply { setImageResource(res); alpha = 0.85f }, FrameLayout.LayoutParams(u.dp(14), u.dp(14), Gravity.CENTER))
                else badgeIcon.addView(u.dot(Ui.BLUE, 6), FrameLayout.LayoutParams(u.dp(6), u.dp(6), Gravity.CENTER))
            }
            // Tap: the timing and token facts of this reply.
            val facts = mutableListOf<String>()
            if (m.ttftMs > 0) facts += "First token %.2f s".format(m.ttftMs / 1000.0)
            if (m.totalMs > 0) facts += "total %.1f s".format(m.totalMs / 1000.0)
            if (m.promptTokens >= 0 && m.completionTokens >= 0 && m.tokensExact) facts += "%,d prompt + %,d completion tokens".format(m.promptTokens, m.completionTokens)
            else if (m.promptTokens >= 0) facts += "%,d prompt tokens".format(m.promptTokens)
            detail.text = facts.joinToString(" · ")
        }
    }

    private fun isFirstOfRun(i: Int): Boolean {
        val m = store.msgs[i]
        val prev = store.msgs.getOrNull(i - 1) ?: return true
        return prev.role != m.role
    }

    private fun build(m: ChatMsg, first: Boolean): Row {
        val box = u.vbox()
        val row = Row(m, box)
        if (m.role == "note") {
            val line = u.hbox().apply { gravity = Gravity.CENTER_VERTICAL }
            fun rule() = View(act).apply { setBackgroundColor(Ui.SEPARATOR) }
            line.addView(rule(), LinearLayout.LayoutParams(0, u.hair(), 1f))
            line.addView(u.t("Earlier messages summarized to save space", Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(10), 0, u.dp(10), 0) })
            line.addView(rule(), LinearLayout.LayoutParams(0, u.hair(), 1f))
            box.addView(line, LinearLayout.LayoutParams(-1, -2))
            val n = if (m.tokensExact) "%,d".format(m.noteTokens) else "about %,d".format(m.noteTokens)
            box.addView(u.t("Compacted ${m.noteCount} messages into $n tokens · Tap to read", Type.CAPTION, Ui.TERTIARY).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(2) })
            box.setPadding(0, u.dp(8), 0, u.dp(8))
            box.setOnClickListener { Motion.tick(box); summarySheet(m) }
            return row
        }
        val mine = m.role == "user"
        val wrap = MaxWidth(act, if (mine) 0.75f else 0.82f)
        val bubble = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = bubbleBg(u, if (mine) Ui.BLUE else Ui.BUBBLE_IN, mine, first)
            setPadding(u.dp(12), u.dp(8), u.dp(12), u.dp(8))
        }
        row.bubble = bubble
        if (mine) {
            row.plain = u.t(m.text, Type.BODY, Color.WHITE)
            bubble.addView(row.plain)
            row.plain.setOnLongClickListener { bubbleMenu(row); true }
        } else {
            row.dots = TypingDots(act)
            bubble.addView(row.dots, LinearLayout.LayoutParams(u.dp(52), u.dp(22)))
            row.md = MdView(act, u).apply { onLongPress = { bubbleMenu(row) } }
            bubble.addView(row.md, LinearLayout.LayoutParams(-2, -2))
        }
        bubble.setOnLongClickListener { bubbleMenu(row); true }
        wrap.addView(bubble, FrameLayout.LayoutParams(-2, -2, if (mine) Gravity.END else Gravity.START))
        box.addView(wrap, LinearLayout.LayoutParams(-1, -2))
        if (!mine) {
            row.badge = u.hbox().apply { setPadding(u.dp(4), u.dp(5), u.dp(8), u.dp(1)); visibility = View.GONE }
            row.badgeIcon = FrameLayout(act)
            row.badge.addView(row.badgeIcon, LinearLayout.LayoutParams(u.dp(14), u.dp(14)).apply { rightMargin = u.dp(6) })
            row.badgeText = u.t("", Type.FOOTNOTE, Ui.SUB, tnum = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
            row.badge.addView(row.badgeText, LinearLayout.LayoutParams(0, -2, 1f))
            row.detail = u.t("", Type.CAPTION, Ui.SUB, tnum = true).apply { setPadding(u.dp(24), u.dp(1), 0, 0); visibility = View.GONE }
            row.badge.setOnClickListener {
                if (row.detail.text.isNotEmpty()) {
                    Motion.tick(it); val stick = nearBottom()
                    row.detail.visibility = if (row.detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    afterGrow(stick)
                }
            }
            box.addView(row.badge, LinearLayout.LayoutParams(-1, -2))
            box.addView(row.detail, LinearLayout.LayoutParams(-1, -2))
            row.actions = u.hbox().apply { visibility = View.GONE }
            row.actions.addView(action("copy", "Copy reply") { v -> copyReply(row, v) }, LinearLayout.LayoutParams(u.dp(36), u.dp(32)))
            row.actions.addView(action("regen", "Regenerate") { v -> Motion.tick(v); regenerate(row.msg) }, LinearLayout.LayoutParams(u.dp(36), u.dp(32)))
            box.addView(row.actions, LinearLayout.LayoutParams(-2, -2))
            row.bind(m)
        }
        if (m.compacted) box.alpha = 0.5f
        return row
    }

    private fun action(kind: String, desc: String, click: (Glyph) -> Unit): View = Glyph(act, kind, Ui.SUB).apply {
        contentDescription = desc; setOnClickListener { click(this) }
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Ui.alpha(Color.WHITE, 0.12f)), null,
            GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = u.dpf(8f) })
    }

    private fun copyReply(row: Row, g: Glyph) {
        copyText(act, row.msg.text); Motion.confirm(g)
        g.kind = "check"; g.tint = Ui.EMERALD; g.invalidate()
        g.postDelayed({ g.kind = "copy"; g.tint = Ui.SUB; g.invalidate() }, 1200)
    }

    /** Copy and regenerate sit under the last reply only. */
    private fun refreshActions() {
        val lastA = store.msgs.lastOrNull { it.role == "assistant" }
        rows.values.forEach { r ->
            if (r.msg.role == "assistant") r.actions.visibility = if (r.msg === lastA && !busy && !compacting) View.VISIBLE else View.GONE
        }
        // a failed reply can be retried, but copying the error is pointless
        lastA?.let { rows[it.id] }?.let { r -> r.actions.getChildAt(0).visibility = if (r.msg.error) View.GONE else View.VISIBLE }
    }

    private fun gapFor(i: Int): Int {
        if (i == 0) return 0
        val m = store.msgs[i]; val p = store.msgs[i - 1]
        return if (m.role == p.role && m.role != "note") u.dp(2) else u.dp(8)
    }

    private fun rebuild() {
        list.removeAllViews(); rows.clear()
        if (store.msgs.isEmpty()) { list.addView(emptyBox); refreshActions(); return }
        store.msgs.forEachIndexed { i, m ->
            val r = build(m, isFirstOfRun(i)); rows[m.id] = r
            list.addView(r.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gapFor(i) })
        }
        refreshActions()
    }

    /** Adds the newest message with the bubble entrance: scale 0.9 -> 1 and up 12dp from its own corner. */
    private fun append(m: ChatMsg) {
        list.removeView(emptyBox)
        val i = store.msgs.indexOf(m)
        val r = build(m, isFirstOfRun(i)); rows[m.id] = r
        list.addView(r.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gapFor(i) })
        val v = r.view
        v.alpha = 0f
        v.post {
            v.pivotX = if (m.role == "user") v.width.toFloat() else 0f; v.pivotY = v.height.toFloat()
            Spring(0f, Motion.STANDARD) { p ->
                v.alpha = (p * 1.6f).coerceIn(0f, 1f); val s = 0.9f + 0.1f * p; v.scaleX = s; v.scaleY = s
                v.translationY = (1f - p) * u.dpf(12f)
            }.to(1f)
        }
        refreshActions()
        afterGrow(true)
    }

    private fun nearBottom(): Boolean = list.height - (scroll.scrollY + scroll.height) <= u.dp(80)

    /** After content grows: follow it if the reader was at the bottom, else offer the ↓ pill. */
    private fun afterGrow(stick: Boolean) {
        scroll.post { if (stick || follow) { scroll.scrollTo(0, list.height); showPill(false) } else if (!nearBottom()) showPill(true) }
    }

    private fun showPill(on: Boolean) {
        val want = if (on) View.VISIBLE else View.GONE
        if (downPill.visibility == want) return
        if (on) { downPill.visibility = View.VISIBLE; downPill.alpha = 0f; downPill.scaleX = 0.8f; downPill.scaleY = 0.8f
            downPill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start() }
        else downPill.animate().alpha(0f).setDuration(120).withEndAction { downPill.visibility = View.GONE }.start()
    }

    // ================= menus and sheets =================

    private class MenuItem(val title: String, val checked: Boolean = false, val destructive: Boolean = false, val run: () -> Unit)

    private var blurred: View? = null
    private fun blurBehind(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        val content = act.findViewById<View>(android.R.id.content) ?: return
        content.setRenderEffect(if (on) RenderEffect.createBlurEffect(u.dpf(10f), u.dpf(10f), Shader.TileMode.CLAMP) else null)
        blurred = if (on) content else null
    }

    /**
     * iOS context menu: CARD at 90%, radius 14, 44dp rows, 250dp wide, scaling in from the anchor's corner.
     * With [lift], the bubble is drawn lifted above a dimmed, blurred screen.
     */
    private fun menu(anchor: View, items: List<MenuItem>, footer: String? = null, below: Boolean = false, lift: Row? = null) {
        val full = FrameLayout(act)
        val dim = View(act).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        full.addView(dim, FrameLayout.LayoutParams(-1, -1))
        val pop = PopupWindow(full, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true)
        pop.isClippingEnabled = false
        pop.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val card = u.vbox().apply {
            background = GradientDrawable().apply { setColor(Ui.alpha(Ui.CARD, 0.94f)); cornerRadius = u.dpf(14f); setStroke(u.hair(), Ui.alpha(Color.WHITE, 0.08f)) }
            elevation = u.dpf(16f); clipToOutline = true
        }
        items.forEachIndexed { i, it ->
            if (i > 0) card.addView(View(act).apply { setBackgroundColor(Ui.SEPARATOR) }, LinearLayout.LayoutParams(-1, u.hair()))
            val r = u.hbox().apply {
                setPadding(u.dp(16), 0, u.dp(16), 0); background = u.rowBg()
                addView(u.t(it.title, Type.BODY, if (it.destructive) Ui.RED else Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
                if (it.checked) addView(Glyph(act, "check", Ui.BLUE), LinearLayout.LayoutParams(u.dp(22), u.dp(22)))
                setOnClickListener { _ -> Motion.tick(this); pop.dismiss(); it.run() }
            }
            card.addView(r, LinearLayout.LayoutParams(-1, u.dp(44)))
        }
        if (footer != null) {
            card.addView(View(act).apply { setBackgroundColor(Ui.alpha(Color.BLACK, 0.35f)) }, LinearLayout.LayoutParams(-1, u.dp(6)))
            card.addView(u.t(footer, Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(16), u.dp(8), u.dp(16), u.dp(10)) })
        }
        val cardW = u.dp(250)
        full.addView(card, FrameLayout.LayoutParams(cardW, -2))
        var liftView: ImageView? = null
        if (lift != null) {
            val b = lift.bubble
            if (b.width > 0 && b.height > 0) {
                val bmp = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
                b.draw(Canvas(bmp))
                liftView = ImageView(act).apply { setImageBitmap(bmp); elevation = u.dpf(12f); outlineProvider = android.view.ViewOutlineProvider.BOUNDS }
                full.addView(liftView, FrameLayout.LayoutParams(b.width, b.height))
            }
        }
        full.setOnClickListener { pop.dismiss() }
        pop.setOnDismissListener { blurBehind(false); lift?.bubble?.alpha = 1f }
        pop.showAtLocation(act.window.decorView, Gravity.NO_GRAVITY, 0, 0)
        blurBehind(lift != null)
        full.post {
            val o = IntArray(2); full.getLocationOnScreen(o)
            val a = IntArray(2); anchor.getLocationOnScreen(a)
            val ax = a[0] - o[0]; val ay = a[1] - o[1]
            val mine = lift?.msg?.role == "user"
            liftView?.let { lv ->
                val b = IntArray(2); lift!!.bubble.getLocationOnScreen(b)
                lv.x = (b[0] - o[0]).toFloat(); lv.y = (b[1] - o[1]).toFloat()
                lv.pivotX = if (mine) lv.width.toFloat() else 0f; lv.pivotY = lv.height / 2f
                lift.bubble.alpha = 0f
                Spring(1f, Motion.SNAPPY) { s -> lv.scaleX = s; lv.scaleY = s }.to(1.03f)
            }
            val ch = card.height; val fh = full.height
            val anchorBottom = ay + anchor.height
            val x = if (mine) (ax + anchor.width - cardW).coerceAtLeast(u.dp(Ui.MARGIN)) else ax.coerceIn(u.dp(Ui.MARGIN), full.width - cardW - u.dp(Ui.MARGIN))
            val y = when {
                below || anchorBottom + u.dp(8) + ch < fh - u.dp(24) -> anchorBottom + u.dp(8)
                else -> (ay - ch - u.dp(8)).coerceAtLeast(u.dp(40))
            }
            card.x = x.toFloat(); card.y = y.toFloat()
            card.pivotX = if (mine) cardW.toFloat() else 0f; card.pivotY = if (y > ay) 0f else ch.toFloat()
            card.alpha = 0f
            Spring(0f, Motion.SNAPPY) { p -> card.alpha = p.coerceIn(0f, 1f); val s = 0.8f + 0.2f * p; card.scaleX = s; card.scaleY = s }.to(1f)
            dim.animate().alpha(if (lift != null) 0.4f else 0.15f).setDuration(200).start()
        }
    }

    private fun bubbleMenu(row: Row) {
        if (row.msg.role == "note" || row.msg.text.isEmpty()) return
        Motion.tick(row.bubble)
        val m = row.msg
        val items = mutableListOf(
            MenuItem("Copy") { copyText(act, m.text); Motion.confirm(row.bubble) },
            MenuItem("Select text") { selectSheet(m) },
        )
        if (m.role == "assistant" && !busy && !compacting) items += MenuItem("Regenerate") { regenerate(m) }
        if (m.role == "user" && !busy && !compacting) items += MenuItem("Edit and resend") {
            deleteFrom(m); input.setText(m.text); input.setSelection(input.text.length); input.requestFocus()
            input.postDelayed({ (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0) }, 250)
        }
        if (!busy && !compacting) items += MenuItem("Delete from here", destructive = true) { deleteFrom(m) }
        menu(row.bubble, items, lift = row)
    }

    /** Removes [m] and everything after it. Cutting above a compaction divider drops that summary too. */
    private fun deleteFrom(m: ChatMsg) {
        val i = store.msgs.indexOf(m); if (i < 0) return
        store.msgs.subList(i, store.msgs.size).clear()
        if (store.msgs.none { it.role == "note" } && store.summary.isNotEmpty()) {
            store.summary = ""; store.summaryTokens = 0; store.msgs.forEach { it.compacted = false }
        } else if (store.msgs.lastOrNull { it.role == "note" }?.let { it.text != store.summary } == true) {
            // the newest surviving divider's summary becomes current again
            val note = store.msgs.last { it.role == "note" }
            store.summary = note.text; store.summaryTokens = note.noteTokens
            val cut = store.msgs.indexOf(note)
            store.msgs.forEachIndexed { j, x -> x.compacted = j < cut && x.role != "note" }
        }
        store.usedExact = -1; store.save(); rebuild(); refreshMeter(true)
    }

    /** The shared glass sheet (Sheet.kt); [build] gets its body and a way to close it. */
    private fun sheet(title: String, build: (LinearLayout, Sheet) -> Unit): Sheet {
        val sh = Sheet(act, u, title)
        build(sh.body, sh)
        return sh.show()
    }

    private fun contextSheet() {
        val w = win
        val (used, approx) = usedNow()
        sheet("Context") { b, d ->
            val total = if (w == null) "–" else "%,d".format(w.tokens)
            b.addView(u.t((if (approx) "about " else "") + "%,d of ".format(used) + (if (w?.estimate == true) "about " else "") + "$total tokens", Type.TITLE2).apply { fontFeatureSettings = "tnum" })
            val bar = MeterBar(act)
            b.addView(bar, LinearLayout.LayoutParams(-1, u.dp(6)).apply { topMargin = u.dp(10); bottomMargin = u.dp(8) })
            bar.post { bar.set(if (w == null || w.tokens <= 0) 0f else used.toFloat() / w.tokens, false) }
            if (w != null) b.addView(u.t(w.why, Type.FOOTNOTE, Ui.SUB), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = u.dp(12) })
            val g = u.vbox().apply { background = u.round(Ui.FILL, u.dp(Ui.R_GROUP)) }
            fun row(k: String, v: String) {
                if (g.childCount > 0) g.addView(View(act).apply { setBackgroundColor(Ui.SEPARATOR) }, LinearLayout.LayoutParams(-1, u.hair()).apply { leftMargin = u.dp(16) })
                val r = u.hbox().apply { setPadding(u.dp(16), u.dp(11), u.dp(16), u.dp(11)); minimumHeight = u.dp(44) }
                r.addView(u.t(k, Type.BODY), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(u.t(v, Type.BODY, Ui.SUB, tnum = true))
                g.addView(r)
            }
            val sys = est(ChatApi.SYSTEM)
            val ctxMsgs = store.context()
            row("System prompt", "~$sys")
            row("Compacted summary", if (store.summary.isBlank()) "none" else "%,d".format(store.summaryTokens))
            // Whatever the total holds beyond the system prompt and summary is the messages (and their chat-format overhead).
            val msgsTok = (used - sys - (if (store.summary.isBlank()) 0 else store.summaryTokens)).coerceAtLeast(0)
            row("Messages (${ctxMsgs.size})", "~%,d".format(msgsTok))
            b.addView(g, LinearLayout.LayoutParams(-1, -2))
            b.addView(u.t("Totals come from the model's last reply. ~ marks estimates (characters ÷ 4).", Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(16), u.dp(6), u.dp(16), 0) })
            val compactBtn = u.pill(if (compacting) "Compacting…" else "Compact now", Ui.FILL, 17f) { d.dismiss(); compact(auto = false) }
            compactBtn.isEnabled = !busy && !compacting && ctxMsgs.size > 4
            compactBtn.alpha = if (compactBtn.isEnabled) 1f else 0.4f
            b.addView(compactBtn, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(18) })
            if (ctxMsgs.size <= 4) b.addView(u.t("The last 4 messages always stay as they are, so there is nothing to compact yet.", Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(16), u.dp(6), u.dp(16), 0) })
            val (cell, _) = u.switchRow("Compact automatically", "", autoCompact) { autoCompact = it }
            b.addView(cell, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(10) })
            b.addView(u.t("At 80% full, older messages are replaced by a short summary.", Type.FOOTNOTE, Ui.SUB).apply { setPadding(0, u.dp(4), 0, 0) })
            val nc = u.pill("New chat", Ui.FILL, 17f) { d.dismiss(); newChat() }
            nc.setTextColor(Ui.BLUE); nc.isEnabled = !busy && !compacting
            b.addView(nc, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(18) })
        }
    }

    private fun summarySheet(note: ChatMsg) = sheet("Summary") { b, _ ->
        val n = if (note.tokensExact) "%,d".format(note.noteTokens) else "about %,d".format(note.noteTokens)
        b.addView(u.t("${note.noteCount} earlier messages, summarized into $n tokens. The model sees this summary instead of them.", Type.FOOTNOTE, Ui.SUB),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = u.dp(10) })
        b.addView(MdView(act, u).apply { set(note.text) }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun selectSheet(m: ChatMsg) = sheet("Select text") { b, _ ->
        b.addView(u.t(m.text, Type.BODY).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(-1, -2))
    }
}
