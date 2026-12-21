package dev.tokencast

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The Router tab (spec section 3): the mesh, the free tokens left today, and the providers, live and locked.
 * The word "key" appears only inside the unlock sheet.
 */
class RouterView(
    private val act: Activity, private val u: Ui, private val prefs: Prefs,
    @Suppress("unused") private val baseUrl: () -> String, @Suppress("unused") private val copy: (String, String) -> Unit,
    private val openTab: (Int) -> Unit,
) {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var mesh: MeshView
    private lateinit var testBtn: TextView
    private lateinit var hero: RollingText
    private lateinit var heroCaption: TextView
    private lateinit var heroPrefix: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroGain: TextView
    private lateinit var unlockBtn: View
    private lateinit var liveGroup: Ui.Group
    private lateinit var lockedGroup: Ui.Group
    private lateinit var recentGroup: Ui.Group
    private lateinit var unlock: UnlockSheet
    private var sig = ""
    private var meshSig = ""
    private var testing = false

    fun page(col: LinearLayout): LinearLayout {
        unlock = UnlockSheet(act, u, io) { p -> unlocked(p) }

        mesh = MeshView(act)
        col.addView(mesh, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(4) })
        mesh.onUnlock = { id -> Router.byId(act, id)?.let { unlock.show(it) } }
        mesh.onLongPress = { id -> Router.byId(act, id)?.let { providerSheet(it) } }
        mesh.onShare = { share() }
        mesh.onStartCore = { openTab(0) }
        mesh.onLanded = { sig = ""; refresh() }
        mesh.landHaptic = { prefs.landHaptic }
        mesh.phoneCallout = {
            val m = Models.byId(act, prefs.modelId)
            "This phone" + (m?.let { " · ${it.name}" } ?: "") to when {
                !ServerService.running -> "Off. Start the core on Home."
                ServerService.ready -> "Answers when the cloud runs out"
                else -> "Model not loaded"
            }
        }
        // Each time the tab opens: a catalog older than an hour is refreshed.
        mesh.onShown = { io.execute { if (Router.refresh(act, maxAgeMs = 3_600_000L)) act.runOnUiThread { sig = ""; meshSig = ""; refresh() } } }

        // After 20 s of quiet with the server on: one real request, so the mesh can show what it does.
        testBtn = u.t("Send a test request", Type.SUBHEAD, Ui.BLUE).apply {
            gravity = Gravity.CENTER; alpha = 0f; visibility = View.INVISIBLE
            setOnClickListener { Motion.tick(this); testRequest() }
        }
        col.addView(testBtn, LinearLayout.LayoutParams(-1, u.dp(40)))

        // An estimate from published limits, so it says "about".
        heroPrefix = u.t("about", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER }
        col.addView(heroPrefix, LinearLayout.LayoutParams(-1, -2))
        hero = RollingText(act, 64f, Color.WHITE, w = 300, tracking = -1.4f).apply { text = "0" }
        col.addView(hero, LinearLayout.LayoutParams(-1, -2))
        heroCaption = u.t("free tokens left today", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER }
        col.addView(heroCaption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(2) })
        heroSub = u.t("", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(2), 0, 0) }
        col.addView(heroSub, LinearLayout.LayoutParams(-1, -2))
        heroGain = u.t("", Type.SUBHEAD, Ui.EMERALD).apply { gravity = Gravity.CENTER; alpha = 0f; setPadding(0, u.dp(6), 0, 0); typeface = Fonts.inter(600) }
        col.addView(heroGain, LinearLayout.LayoutParams(-1, -2))
        val tip = View.OnClickListener { toast("Estimated from each provider's published free limits and what this phone has sent today.") }
        hero.setOnClickListener(tip); heroCaption.setOnClickListener(tip); heroPrefix.setOnClickListener(tip)

        unlockBtn = u.bigButton("Unlock more") { nextLocked()?.let { unlock.show(it) } }
        col.addView(unlockBtn, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(16) })

        liveGroup = u.group(col, "Live")
        lockedGroup = u.group(col, "Locked", footer = "")
        recentGroup = u.group(col, "Recent")

        val opt = u.group(col, "Options", footer = "Free tiers are for your own use. Don't pass this phone's address and access on to other people: most providers' terms forbid sharing free access.")
        opt.add(u.switchCell("Use cloud providers", "Off keeps every request on this phone.", Router.cloudOn(act)) { Router.setCloudOn(act, it); sig = ""; meshSig = ""; refresh() }.first)
        opt.add(u.switchCell("Answer on this phone when the cloud runs out", "Needs a model downloaded in Models.", Router.localFallback(act)) { Router.setLocalFallback(act, it) }.first)
        col.addView(u.t("With cloud providers on, prompts leave this phone and go to the provider that answers. Use the model \"local\" to keep a request on the phone.",
            Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(16), u.dp(14), u.dp(16), 0) })

        io.execute { Router.refresh(act); act.runOnUiThread { sig = ""; meshSig = ""; refresh() } }
        return col
    }

    // ---------- render ----------

    fun refresh() {
        if (!::mesh.isInitialized) return
        val keyed = Router.keyed(act)
        val active = Router.active(act)
        val locked = Router.locked(act)
        val all = Router.providers(act)
        val left = Router.freeLeftToday(act)
        // "none": nothing with a published daily allowance is unlocked yet, so show what is on offer.
        val none = keyed.none { it.tokensPerDay > 0 }
        val noKeyLive = active.filter { it.noKey }
        hero.text = compact(if (none) all.sumOf { it.tokensPerDay } else left)
        heroCaption.text = if (none) "free tokens a day, ready to unlock" else "free tokens left today"
        hero.contentDescription = "about ${compact(if (none) all.sumOf { it.tokensPerDay } else left)} ${heroCaption.text}"
        heroSub.text = when {
            !Router.cloudOn(act) -> "Cloud is off. Every request stays on this phone."
            none && noKeyLive.isNotEmpty() -> "${noKeyLive.joinToString(" and ") { it.label }} answer now, no sign-up"
            none -> "${all.count { it.tokensPerDay > 0 }} providers, one tap each"
            active.isEmpty() -> "Every provider is paused"
            left == 0L -> "Cloud quota used up. Answering on this phone until midnight."
            else -> "${active.size} ${if (active.size == 1) "provider" else "providers"}" + if (localReady()) " and this phone" else ""
        }
        val more = locked.sumOf { it.tokensPerDay }
        unlockBtn.visibility = if (locked.isEmpty()) View.GONE else View.VISIBLE
        (unlockBtn as TextView).text = if (more > 0) "Unlock ${compact(more)} more a day" else "Unlock more providers"

        renderMesh(active, keyed, locked)
        updateTestButton()

        val now = System.currentTimeMillis()
        val s = keyed.joinToString { p -> "${p.id}${Router.isOn(act, p.id)}${Router.used(act, p.id)}${Router.cooldown[p.id]?.let { it > now }}${Router.lastError[p.id]}" } +
            Router.recent.peekFirst()?.at + localReady() + ServerService.running + Router.catalogVersion + Router.cloudOn(act) + Router.noKeyAcked(act) + (now / 30_000)
        if (s == sig) return
        sig = s
        renderLive(keyed); renderLocked(locked); renderRecent()
        lockedGroup.setFooter((if (Router.catalogUpdated.isNotEmpty()) "List updated ${dayMonth(Router.catalogUpdated)}. " else "") +
            "Limits are each provider's published free tier and can change.")
    }

    private fun localReady() = ServerService.ready

    private fun state(p: Router.Provider, now: Long): MeshView.State {
        val cool = Router.cooldown[p.id]?.takeIf { it > now }
        return when {
            !Router.unlocked(act, p.id) -> MeshView.State.LOCKED
            !Router.isOn(act, p.id) -> MeshView.State.PAUSED
            cool != null && Router.lastError[p.id]?.startsWith("Key") == true -> MeshView.State.BROKEN
            cool != null -> MeshView.State.COOLING
            else -> MeshView.State.LIVE
        }
    }

    private fun renderMesh(active: List<Router.Provider>, keyed: List<Router.Provider>, locked: List<Router.Provider>) {
        val now = System.currentTimeMillis()
        val order = active + keyed.filter { k -> active.none { it.id == k.id } } + locked.sortedByDescending { it.tokensPerDay }
        val specs = order.map { p ->
            val used = Router.used(act, p.id).second
            val st = state(p, now)
            val rem = (p.tokensPerDay - used).coerceAtLeast(0)
            val label = when (st) {
                MeshView.State.LOCKED -> if (p.tokensPerDay > 0) "+${compact(p.tokensPerDay)}" else "locked"
                MeshView.State.PAUSED -> if (waitingOk(p)) "off" else "paused"
                MeshView.State.BROKEN -> "rejected"
                MeshView.State.COOLING -> "back ${hhmm(Router.cooldown[p.id] ?: now)}"
                MeshView.State.LIVE -> if (p.tokensPerDay > 0) compact(rem) else "live"
            }
            val last = Router.recent.firstOrNull { it.provider == p.id }
            MeshView.Spec(p.id, p.label, ProviderLogo.color(p), ProviderLogo.res(act, p.id), st, rem, p.tokensPerDay, label,
                p.label + if (p.tokensPerDay > 0) " · ${compact(used)} of ${compact(p.tokensPerDay)} used" else "",
                "${p.models.size} ${if (p.models.size == 1) "model" else "models"}" + (last?.let { " · last answer %.1f s".format(it.ms / 1000.0) } ?: ""))
        }
        val offline = !ServerService.running
        val ms = specs.toString() + offline
        if (ms == meshSig) return
        meshSig = ms
        mesh.setNodes(specs, offline)
    }

    private fun updateTestButton() {
        val want = !testing && ServerService.running && (Router.active(act).isNotEmpty() || ServerService.ready) && mesh.idleFor(20_000)
        val vis = testBtn.visibility == View.VISIBLE && testBtn.alpha > 0.5f
        if (want && !vis) { testBtn.visibility = View.VISIBLE; Motion.fade(testBtn, 1f, 400) }
        else if (!want && vis) { Motion.fade(testBtn, 0f); testBtn.postDelayed({ if (testBtn.alpha < 0.05f) testBtn.visibility = View.INVISIBLE }, 260) }
    }

    /** One real request to model "auto" through this phone's own router; the mesh shows what really happens. */
    private fun testRequest() {
        if (testing) return
        testing = true; updateTestButton()
        val key = prefs.apiKey
        io.execute {
            runCatching {
                val c = URL("http://127.0.0.1:${Prefs.PORT}/v1/chat/completions").openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 120_000
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Authorization", "Bearer $key")
                val body = JSONObject().put("model", Router.AUTO).put("stream", true).put("max_tokens", 48)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Say hello from TokenCast in one short sentence.")))
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.use { s -> val b = ByteArray(8192); while (s.read(b) >= 0) { } }
                c.disconnect()
            }
            act.runOnUiThread { testing = false; refresh() }
        }
    }

    // ---------- lists ----------

    private fun arrow() = android.widget.ImageView(act).apply {
        setImageResource(R.drawable.ic_chevron); imageTintList = android.content.res.ColorStateList.valueOf(Ui.TERTIARY)
    }

    /** A 29dp-icon row: [icon] title / sub (with an optional quota bar), value on the right. */
    private fun row(icon: View, title: String, sub: String, value: String, valueColor: Int, frac: Float?, barColor: Int, chevron: Boolean, trailing: View? = null, sub2: String = "", onTap: (() -> Unit)?): View {
        val r = u.hbox().apply { minimumHeight = u.dp(Ui.ROW_MIN); setPadding(u.dp(16), u.dp(11), u.dp(16), u.dp(11)) }
        r.addView(icon, LinearLayout.LayoutParams(u.dp(29), u.dp(29)).apply { rightMargin = u.dp(15) })
        val col = u.vbox()
        col.addView(u.t(title, Type.BODY).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (frac != null) {
            val line = u.hbox().apply { setPadding(0, u.dp(5), 0, 0) }
            line.addView(QuotaBar(act).apply { set(listOf(Triple(barColor, (frac * 1000).toLong(), 1000L))); invert = true }, LinearLayout.LayoutParams(u.dp(64), u.dp(4)).apply { rightMargin = u.dp(8) })
            line.addView(u.t(sub, Type.FOOTNOTE, Ui.SUB, tnum = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            col.addView(line)
        } else if (sub.isNotEmpty()) col.addView(u.t(sub, Type.FOOTNOTE, Ui.SUB).apply { setPadding(0, u.dp(2), 0, 0); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (sub2.isNotEmpty()) col.addView(u.t(sub2, Type.FOOTNOTE, Ui.SUB).apply { setPadding(0, u.dp(2), 0, 0); maxLines = 1 })
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) r.addView(u.t(value, Type.BODY, valueColor, tnum = true).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = u.dp(8) })
        if (trailing != null) r.addView(trailing, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = u.dp(8) })
        if (chevron) r.addView(arrow(), LinearLayout.LayoutParams(u.dp(9), u.dp(15)).apply { leftMargin = u.dp(10) })
        if (onTap != null) { r.background = u.rowBg(); r.isClickable = true; r.setOnClickListener { Motion.tick(r); onTap() } }
        return r
    }

    /** A no-key provider that gets nothing until the user taps OK on the cloud notice. */
    private fun waitingOk(p: Router.Provider) = p.noKey && !Router.noKeyAcked(act) && !Router.urlChanged(act, p.id)
    private fun cloudNotice() { (act as? MainActivity)?.let { CloudNotice.show(it) { sig = ""; meshSig = ""; refresh() } } }

    private fun renderLive(keyed: List<Router.Provider>) {
        liveGroup.clear()
        val now = System.currentTimeMillis()
        if (Router.cloudOn(act) && !Router.noKeyAcked(act) && Router.noKeyPending(act).isNotEmpty())
            liveGroup.add(u.cell("Tap to turn on free no-sign-up providers", Router.noKeyPending(act).joinToString(" and ") { it.name }, titleColor = Ui.BLUE) { cloudNotice() })
        val active = Router.active(act)
        val ordered = active + keyed.filter { k -> active.none { it.id == k.id } }
        ordered.forEach { p ->
            val (reqs, used) = Router.used(act, p.id)
            val cool = Router.cooldown[p.id]?.takeIf { it > now }
            val err = Router.lastError[p.id]
            val st = state(p, now)
            val (value, vc) = when {
                Router.urlChanged(act, p.id) -> "Address changed" to Ui.ORANGE
                !Router.cloudOn(act) -> "Off" to Ui.SUB
                waitingOk(p) -> "Off" to Ui.SUB
                st == MeshView.State.PAUSED -> "Paused" to Ui.SUB
                st == MeshView.State.BROKEN -> "Key rejected" to Ui.RED
                cool != null -> "Back at ${hhmm(cool)}" to Ui.ORANGE
                p.tokensPerDay > 0 -> compact((p.tokensPerDay - used).coerceAtLeast(0)) to Ui.SUB
                else -> "Live" to Ui.SUB
            }
            val sub = when {
                Router.urlChanged(act, p.id) -> "Tap to check the new address first"
                waitingOk(p) && Router.cloudOn(act) -> "No sign-up · waiting for your OK"
                st == MeshView.State.BROKEN -> "Tap to unlock it again"
                cool != null -> err ?: "Paused for now"
                p.tokensPerDay > 0 -> "${compact(used)} of ${compact(p.tokensPerDay)} used"
                p.noKey -> "No sign-up" + if (reqs > 0) " · $reqs requests today" else ""
                else -> "$reqs requests today"
            }
            val frac = if (p.tokensPerDay > 0 && st != MeshView.State.BROKEN && !Router.urlChanged(act, p.id)) (used.toFloat() / p.tokensPerDay).coerceIn(0f, 1f) else null
            val sub2 = if (p.noKey && p.tokensPerDay > 0) "No sign-up" else ""
            liveGroup.add(row(ProviderLogo.badge(u, act, p), p.name, sub, value, vc, frac, ProviderLogo.color(p), chevron = true, sub2 = sub2) {
                when {
                    Router.urlChanged(act, p.id) -> urlSheet(p)
                    waitingOk(p) && Router.cloudOn(act) -> cloudNotice()
                    st == MeshView.State.BROKEN -> unlock.show(p, chain = false)
                    else -> providerSheet(p)
                }
            }, 60)
        }
        // This phone, pinned last
        val m = Models.byId(act, prefs.modelId)
        val phoneOk = m != null && Models.isReady(act, m)
        val (v, vc) = when {
            !phoneOk -> "No model" to Ui.SUB
            localReady() -> "Always available" to Ui.EMERALD
            ServerService.running -> "Loading" to Ui.ORANGE
            else -> "Off" to Ui.SUB
        }
        val phoneIcon = PhoneMark(act).apply { background = u.round(Ui.GUNMETAL, u.dp(7)) }
        val dot = if (v == "Always available") u.dot(Ui.EMERALD, 6) else null
        val row = row(phoneIcon, "This phone", if (!phoneOk) "Download a model so the router can always answer." else m!!.name,
            v, vc, null, 0, chevron = false, trailing = null) { if (!phoneOk) openTab(3) else openTab(0) }
        if (dot != null) (row as LinearLayout).addView(dot, row.childCount - 1, LinearLayout.LayoutParams(u.dp(6), u.dp(6)).apply { rightMargin = u.dp(6) })
        liveGroup.add(row, 60)
    }

    private fun renderLocked(locked: List<Router.Provider>) {
        lockedGroup.clear()
        lockedGroup.visible = locked.isNotEmpty()
        if (locked.isEmpty()) return
        locked.forEach { p ->
            val btn = u.t("Unlock", Type.HEADLINE, Ui.BLUE).apply { setPadding(u.dp(6), u.dp(6), 0, u.dp(6)) }
            val r = row(ProviderLogo.badge(u, act, p), p.name, if (p.tokensPerDay > 0) "+${compact(p.tokensPerDay)} tokens a day" else "Free tier", "", Ui.SUB, null, 0,
                chevron = false, trailing = btn) { unlock.show(p) }
            lockedGroup.add(r, 60)
        }
    }

    private fun renderRecent() {
        recentGroup.clear()
        val list = Router.recent.take(12)
        if (list.isEmpty()) { recentGroup.add(u.cell("Requests show up here, with the provider that answered.").view); return }
        list.forEach { h ->
            val p = Router.byId(act, h.provider)
            val name = p?.name ?: "This phone"
            val icon = p?.let { ProviderLogo.badge(u, act, it) } ?: PhoneMark(act).apply { background = u.round(Ui.GUNMETAL, u.dp(7)) }
            val sub = name + (if (h.fellBack) ", after another provider was busy" else "") + ", %.1f s".format(h.ms / 1000.0)
            recentGroup.add(row(icon, h.model.substringAfterLast('/'), sub, (if (h.tokens > 0) compact(h.tokens) + "  " else "") + hhmm(h.at),
                if (h.fellBack) Ui.ORANGE else Ui.SUB, null, 0, chevron = false) { recentSheet(h) }, 60)
        }
    }

    private fun recentSheet(h: Router.Hit) {
        val p = Router.byId(act, h.provider)
        val sh = Sheet(act, u, "Request")
        val g = u.group(sh.body, first = true)
        g.add(u.cell("Answered by", value = p?.name ?: "This phone"))
        g.add(u.cell("Model", value = h.model.substringAfterLast('/')))
        g.add(u.cell("Time", value = "%.1f s".format(h.ms / 1000.0)))
        g.add(u.cell("Tokens", value = if (h.tokens > 0) "%,d".format(h.tokens) else "not reported"))
        g.add(u.cell("At", value = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(h.at))))
        if (h.fellBack) sh.body.addView(u.t("Another provider was busy first, so this one answered.", Type.FOOTNOTE, Ui.ORANGE).apply { setPadding(u.dp(16), u.dp(8), u.dp(16), 0) })
        sh.show()
    }

    // ---------- unlock and provider sheets ----------

    /** OpenRouter's sign-in came back (MainActivity checked the pending verifier). */
    fun openRouterReturn(cb: OpenRouterAuth.Callback) {
        val p = Router.byId(act, OpenRouterAuth.PROVIDER) ?: return
        unlock.oauthReturn(p, cb)
    }

    /** The next one to offer: quick-setup providers first, then the most tokens a day. */
    private fun nextLocked(): Router.Provider? = Router.locked(act).sortedWith(
        compareBy<Router.Provider> { Router.quickSetup.indexOf(it.id).let { i -> if (i < 0) 99 else i } }.thenByDescending { it.tokensPerDay }).firstOrNull()

    /** The success moment on the page: the node ignites in the mesh, the number counts up, a line in emerald. */
    private fun unlocked(p: Router.Provider) {
        sig = ""; meshSig = ""; refresh()
        heroGain.text = if (p.tokensPerDay > 0) "+${compact(p.tokensPerDay)} tokens a day from ${p.label}" else "${p.label} unlocked"
        heroGain.animate().cancel(); heroGain.alpha = 0f
        heroGain.animate().alpha(1f).setDuration(250).withEndAction { heroGain.animate().alpha(0f).setStartDelay(3000).setDuration(600).start() }.start()
    }

    private fun urlSheet(p: Router.Provider) {
        AlertDialog.Builder(act).setTitle("${p.name}'s address changed")
            .setMessage("The provider list now sends ${p.name} requests to ${Uri.parse(p.baseUrl).host}. Keep using ${p.name} there?")
            .setPositiveButton("Keep using it") { _, _ -> Router.acceptUrl(act, p.id); sig = ""; meshSig = ""; refresh() }
            .setNegativeButton(if (p.noKey) "Keep it off" else "Remove") { _, _ ->
                if (p.noKey) Router.setOn(act, p.id, false) else Router.setKey(act, p.id, null); sig = ""; meshSig = ""; refresh() }.show()
    }

    private fun providerSheet(p: Router.Provider) {
        if (Router.urlChanged(act, p.id)) { urlSheet(p); return }
        if (waitingOk(p) && Router.cloudOn(act)) { cloudNotice(); return }
        val (reqs, used) = Router.used(act, p.id)
        val sh = Sheet(act, u, p.name)
        val head = u.hbox().apply { gravity = Gravity.CENTER; setPadding(0, u.dp(4), 0, u.dp(12)) }
        head.addView(ProviderLogo.badge(u, act, p, 56), LinearLayout.LayoutParams(u.dp(56), u.dp(56)))
        sh.body.addView(head)
        val g = u.group(sh.body, first = true, footer = p.limitsNote.ifEmpty { null })
        g.add(u.cell("Today", value = "${compact(used)} tokens, $reqs requests"))
        if (p.tokensPerDay > 0) g.add(u.cell("Free a day", value = "about ${compact(p.tokensPerDay)}"))
        Router.lastError[p.id]?.let { g.add(u.cell("Last problem", it)) }
        if (p.noKey) g.add(u.cell("Sign-up", value = "None needed"))
        val mg = u.group(sh.body, "Models")
        p.models.forEach { m -> mg.add(u.cell(m.name, value = if (m.context >= 1000) "${m.context / 1000}K" else "")) }
        val ag = u.group(sh.body)
        val on = Router.isOn(act, p.id)
        ag.add(u.cell("Try this one first", titleColor = Ui.BLUE) { Router.tryFirst(act, p.id); sig = ""; meshSig = ""; refresh(); sh.dismiss(); toast("${p.name} goes first now") })
        ag.add(u.cell(if (on || !Router.cloudOn(act)) "Pause" else "Resume", titleColor = Ui.BLUE) { Router.setOn(act, p.id, !on); sig = ""; meshSig = ""; refresh(); sh.dismiss() })
        if (!p.noKey) {
            ag.add(u.cell("Unlock again", titleColor = Ui.BLUE) { sh.dismiss(); unlock.show(p, chain = false) })
            ag.add(u.cell("Remove", titleColor = Ui.RED) {
                AlertDialog.Builder(act).setMessage("Remove ${p.name}? Its access is deleted from this phone.")
                    .setPositiveButton("Remove") { _, _ -> Router.setKey(act, p.id, null); sig = ""; meshSig = ""; refresh(); sh.dismiss() }.setNegativeButton("Cancel", null).show()
            })
        }
        sh.show()
    }

    // ---------- sharing ----------

    /** The share card: the mesh as it stands and today's real routed total (or the daily capacity under 1,000). */
    private fun share() {
        val today = Router.routedToday(act)
        val active = Router.active(act)
        val bmp = if (today >= 1000) mesh.card(compact(today), "tokens routed today", "${active.size} ${if (active.size == 1) "provider" else "providers"} · one phone · one key")
        else {
            val cap = Router.capacityPerDay(act)
            mesh.card(compact(cap), "free tokens a day, estimated", "${Router.providers(act).size} providers · one phone · one key")
        }
        // PNG compression and the MediaStore write take a few hundred ms: off the main thread.
        io.execute {
            runCatching {
                val values = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, "tokencast-${System.currentTimeMillis()}.png"); put(MediaStore.Images.Media.MIME_TYPE, "image/png") }
                val uri = act.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                act.contentResolver.openOutputStream(uri)!!.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                uri
            }.let { r -> act.runOnUiThread {
                r.onSuccess { uri ->
                    act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_TEXT, "Free AI tokens, routed by an old phone. github.com/izevo/tokencast")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                }.onFailure { toast("Could not make the picture: ${it.message}") }
            } }
        }
    }

    // ---------- helpers ----------

    private fun toast(s: String) = android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_LONG).show()
    private fun hhmm(t: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))
    private fun dayMonth(iso: String) = runCatching {
        java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!)
    }.getOrDefault(iso)

    companion object {
        fun compact(n: Long) = when {
            n >= 1_000_000_000 -> "%.1fB".format(n / 1e9)
            n >= 10_000_000 -> "%.0fM".format(n / 1e6)
            n >= 1_000_000 -> "%.1fM".format(n / 1e6)
            n >= 10_000 -> "%.0fK".format(n / 1e3)
            n >= 1_000 -> "%.1fK".format(n / 1e3)
            else -> n.toString()
        }
    }
}

/** "This phone" in lists: the TokenCast mark on a dark squircle. */
class PhoneMark(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND }
    private val path = android.graphics.Path(); private val tok = android.graphics.Path()
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        path.reset(); tok.reset()
        val s = w * 0.68f / 404f; val ox = w / 2f - 256f * s; val oy = h / 2f - 255f * s
        fun poly(t: android.graphics.Path, vararg v: Float) { t.moveTo(ox + v[0] * s, oy + v[1] * s); var i = 2; while (i < v.size) { t.lineTo(ox + v[i] * s, oy + v[i + 1] * s); i += 2 }; t.close() }
        poly(path, 146f, 100f, 448f, 100f, 394f, 186f, 92f, 186f); poly(path, 176f, 230f, 272f, 230f, 160f, 410f, 64f, 410f); poly(path, 320f, 230f, 404f, 230f, 360f, 300f, 276f, 300f)
        poly(tok, 249f, 344f, 317f, 344f, 276f, 410f, 208f, 410f)
        p.strokeWidth = 20f * s
    }
    override fun onDraw(c: Canvas) { p.color = Ui.BLUE; c.drawPath(path, p); p.color = Ui.EMERALD; c.drawPath(tok, p) }
}

/** One rounded bar split into coloured segments: each provider's quota left (or used, when [invert]). */
class QuotaBar(ctx: Context) : View(ctx) {
    private var parts: List<Triple<Int, Long, Long>> = emptyList()
    var invert = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3A3A3C") }

    /** (colour, used, limit) per provider. */
    fun set(p: List<Triple<Int, Long, Long>>) { if (p != parts) { parts = p; invalidate() } }

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, track)
        val total = parts.sumOf { it.third }.takeIf { it > 0 } ?: return
        var x = 0f
        c.save()
        val clip = android.graphics.Path().apply { addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, android.graphics.Path.Direction.CW) }
        c.clipPath(clip)
        for ((col, used, limit) in parts) {
            val share = width * limit.toFloat() / total
            val fill = if (invert) used.toFloat() / limit else ((limit - used).coerceAtLeast(0)).toFloat() / limit
            paint.color = col
            c.drawRect(x, 0f, x + share * fill.coerceIn(0f, 1f), height.toFloat(), paint)
            x += share
            if (!invert && x < width) { paint.color = Color.BLACK; c.drawRect(x - 2f, 0f, x, height.toFloat(), paint) }
        }
        c.restore()
    }
}

