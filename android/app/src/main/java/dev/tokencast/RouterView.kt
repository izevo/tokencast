package dev.tokencast

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * The Router tab: free cloud providers (the user's own free keys) and this phone behind one address.
 * Design: docs/router-design.md.
 */
class RouterView(
    private val act: Activity, private val u: Ui, private val prefs: Prefs,
    private val baseUrl: () -> String, private val copy: (String, String) -> Unit, private val openTab: (Int) -> Unit,
) {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var hero: RollingText
    private lateinit var heroCaption: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroGain: TextView
    private lateinit var bar: QuotaBar
    private lateinit var emptyBox: LinearLayout
    private lateinit var mainBox: LinearLayout
    private lateinit var addrText: TextView
    private lateinit var keyText: TextView
    private lateinit var providersBox: LinearLayout
    private lateinit var moreBox: LinearLayout
    private lateinit var recentBox: LinearLayout
    private lateinit var listNote: TextView
    private var sig = ""

    fun page(col: LinearLayout): LinearLayout {
        hero = RollingText(act, 64f, Color.WHITE, w = 300, tracking = -1f).apply { text = "0" }
        col.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(8) })
        heroCaption = u.text("free tokens left today", 15f, Ui.SUB).apply { gravity = Gravity.CENTER }
        col.addView(heroCaption)
        heroSub = u.text("", 13f, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(2), 0, 0) }
        col.addView(heroSub)
        heroGain = u.text("", 14f, Ui.GREEN, bold = true).apply { gravity = Gravity.CENTER; alpha = 0f; setPadding(0, u.dp(6), 0, 0) }
        col.addView(heroGain)
        bar = QuotaBar(act)
        col.addView(bar, LinearLayout.LayoutParams(-1, u.dp(8)).apply { setMargins(u.dp(28), u.dp(14), u.dp(28), u.dp(18)) })
        hero.setOnClickListener { toast("Estimated from each provider's published free limits and what this phone has sent today.") }

        // First run: nothing added yet.
        emptyBox = u.vbox().apply { gravity = Gravity.CENTER_HORIZONTAL }
        emptyBox.addView(u.text("Add free keys from AI providers and this phone serves them all behind one address. When they run out, it answers with its own model.", 15f, Color.parseColor("#AEAEB2")).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f); setPadding(u.dp(8), 0, u.dp(8), 0) })
        val qs = u.pill("Quick setup", Ui.BLUE, 17f) { quickSetup() }
        emptyBox.addView(qs, LinearLayout.LayoutParams(u.dp(220), u.dp(50)).apply { topMargin = u.dp(18) })
        emptyBox.addView(u.text("Add a provider myself", 15f, Ui.BLUE).apply { gravity = Gravity.CENTER; setPadding(u.dp(12), u.dp(14), u.dp(12), u.dp(18)); setOnClickListener { pickProvider() } })
        col.addView(emptyBox)

        mainBox = u.vbox()
        col.addView(mainBox)
        val con = u.section(mainBox, "Connect")
        fun line(label: String, value: TextView, onTap: () -> Unit) {
            val r = u.hbox().apply { setPadding(0, u.dp(4), 0, u.dp(4)); setOnClickListener { onTap() } }
            r.addView(u.text(label, 15f, Ui.SUB), LinearLayout.LayoutParams(u.dp(76), -2))
            r.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
            con.addView(r)
        }
        addrText = u.text("", 14f, mono = true); keyText = u.text("", 14f, mono = true)
        line("Address", addrText) { copy("Address", baseUrl()) }
        line("API key", keyText) { copy("API key", prefs.apiKey) }
        line("Model", u.text(Router.AUTO, 14f, mono = true)) { copy("Model", Router.AUTO) }
        val btns = LinearLayout(act).apply { setPadding(0, u.dp(12), 0, 0) }
        btns.addView(u.pill("Copy address", Ui.FILL, 15f) { copy("Address", baseUrl()) }, LinearLayout.LayoutParams(0, u.dp(42), 1f))
        btns.addView(u.pill("Copy key", Ui.FILL, 15f) { copy("API key", prefs.apiKey) }, LinearLayout.LayoutParams(0, u.dp(42), 1f).apply { leftMargin = u.dp(8) })
        con.addView(btns)
        con.addView(u.text("One key and one address for everything below. Keys are stored encrypted on this phone and sent only to the provider they belong to.", 12.5f, Ui.SUB).apply { setPadding(0, u.dp(12), 0, 0) })

        val prov = u.section(mainBox, "Providers")
        providersBox = u.vbox(); prov.addView(providersBox)
        mainBox.addView(u.text("With cloud providers on, prompts leave this phone and go to the provider that answers. Use the model \"local\" to keep a request on the phone.", 12.5f, Ui.SUB).apply { setPadding(u.dp(4), 0, u.dp(4), u.dp(14)) })

        val more = u.section(mainBox, "Add more free providers")
        moreBox = u.vbox(); more.addView(moreBox)
        listNote = u.text("", 12.5f, Ui.SUB).apply { setPadding(u.dp(4), 0, u.dp(4), u.dp(14)); setLineSpacing(0f, 1.2f) }
        mainBox.addView(listNote)

        val rec = u.section(mainBox, "Recent")
        recentBox = u.vbox(); rec.addView(recentBox)

        val opt = u.section(mainBox, "Options")
        opt.addView(u.switchRow("Use cloud providers", "Off keeps every request on this phone.", Router.cloudOn(act)) { Router.setCloudOn(act, it); sig = "" }.first.apply { setPadding(0, 0, 0, 0) })
        opt.addView(u.switchRow("Answer on this phone when the cloud runs out", "Needs a model downloaded in Models.", Router.localFallback(act)) { Router.setLocalFallback(act, it) }.first)
        opt.addView(u.switchRow("Chat tab uses the router", "Off: the Chat tab only talks to this phone's model.", prefs.chatRouter) { prefs.chatRouter = it }.first)
        opt.addView(u.text("Free tiers are for your own use. Don't share this key with other people: most providers' terms forbid passing their free access on.", 12.5f, Ui.SUB).apply { setPadding(0, u.dp(14), 0, 0) })

        io.execute { Router.refresh(act); act.runOnUiThread { sig = ""; refresh() } }
        return col
    }

    // ---------- render ----------

    fun refresh() {
        val keyed = Router.keyed(act)
        val active = Router.active(act)
        val left = Router.freeLeftToday(act)
        // Before any key: show what is on offer, so the first screen says what the tab is for.
        val all = Router.providers(act)
        hero.text = compact(if (keyed.isEmpty()) all.sumOf { it.tokensPerDay } else left)
        heroCaption.text = if (keyed.isEmpty()) "free AI tokens a day, waiting for your keys" else "free tokens left today"
        heroSub.text = when {
            keyed.isEmpty() -> "${all.size} providers with free tiers, one key for all of them"
            !Router.cloudOn(act) -> "Cloud is off. Every request stays on this phone."
            active.isEmpty() -> "Every provider is paused"
            else -> "${active.size} ${if (active.size == 1) "provider" else "providers"}" + if (localReady()) " and this phone" else ""
        }
        if (left == 0L && active.isNotEmpty()) heroSub.text = "Cloud quota used up. Answering on this phone until midnight."
        bar.set((if (keyed.isEmpty()) all else active).map { p -> Triple(color(p), if (keyed.isEmpty()) 0L else Router.used(act, p.id).second, p.tokensPerDay) })
        emptyBox.visibility = if (keyed.isEmpty()) View.VISIBLE else View.GONE
        addrText.text = baseUrl().removePrefix("http://")
        keyText.text = prefs.apiKey.take(10) + "…" + prefs.apiKey.takeLast(4)

        val now = System.currentTimeMillis()
        val s = keyed.joinToString { p -> "${p.id}${Router.isOn(act, p.id)}${Router.used(act, p.id)}${Router.cooldown[p.id]?.let { it > now }}${Router.lastError[p.id]}" } +
            Router.recent.peekFirst()?.at + localReady() + Router.catalogVersion + Router.cloudOn(act) + (now / 30_000)
        if (s == sig) return
        sig = s
        renderProviders(keyed); renderMore(keyed); renderRecent()
        listNote.text = (if (Router.catalogUpdated.isNotEmpty()) "List updated ${Router.catalogUpdated}. " else "") +
            "Limits are each provider's published free tier and can change. New providers appear here without an app update."
    }

    private fun localReady() = ServerService.ready

    private fun renderProviders(keyed: List<Router.Provider>) {
        providersBox.removeAllViews()
        val now = System.currentTimeMillis()
        keyed.forEachIndexed { i, p ->
            val (reqs, used) = Router.used(act, p.id)
            val cool = Router.cooldown[p.id]?.takeIf { it > now }
            val err = Router.lastError[p.id]
            val (right, rightColor) = when {
                Router.urlChanged(act, p.id) -> "Address changed" to Ui.ORANGE
                !Router.isOn(act, p.id) -> "Paused" to Ui.SUB
                cool != null && err?.startsWith("Key") == true -> "Key rejected" to Ui.RED
                cool != null -> "Back at ${hhmm(cool)}" to Ui.ORANGE
                else -> compact((p.tokensPerDay - used).coerceAtLeast(0)) to Color.WHITE
            }
            val sub = when {
                Router.urlChanged(act, p.id) -> "Tap to check the new address before your key is sent"
                cool != null -> err ?: "Paused for now"
                p.tokensPerDay > 0 -> "${compact(used)} of about ${compact(p.tokensPerDay)} used" + if (reqs > 0) ", $reqs requests" else ""
                else -> "$reqs requests today"
            }
            providersBox.addView(row(p.name.take(1), color(p), p.name, right, rightColor, sub,
                if (p.tokensPerDay > 0) (used.toFloat() / p.tokensPerDay).coerceIn(0f, 1f) else null, i > 0) { providerSheet(p) })
        }
        val m = Models.byId(act, prefs.modelId)
        val phoneOk = m != null && Models.isReady(act, m)
        providersBox.addView(row("P", Color.parseColor("#64D2FF"), "This phone",
            if (!phoneOk) "No model" else if (localReady()) "Always available" else "Off", if (phoneOk && localReady()) Ui.GREEN else Ui.SUB,
            if (!phoneOk) "Download a model so the router can always answer." else "${m!!.name}, answers when the cloud runs out",
            null, keyed.isNotEmpty()) { if (!phoneOk) openTab(3) else openTab(0) })
    }

    private fun renderMore(keyed: List<Router.Provider>) {
        moreBox.removeAllViews()
        val rest = Router.providers(act).filter { p -> keyed.none { it.id == p.id } }
        if (rest.isEmpty()) { moreBox.addView(u.text("You've added every provider on the list.", 14f, Ui.SUB)); return }
        rest.forEachIndexed { i, p ->
            val r = u.hbox().apply { setPadding(0, if (i == 0) 0 else u.dp(14), 0, 0); setOnClickListener { keySheet(p, null) } }
            r.addView(mark(p.name.take(1), color(p)), LinearLayout.LayoutParams(u.dp(30), u.dp(30)))
            val t = u.vbox().apply { setPadding(u.dp(12), 0, u.dp(8), 0) }
            t.addView(u.text(p.name, 16f))
            t.addView(u.text(p.blurb.ifEmpty { "${p.models.size} free models" } + if (p.tokensPerDay > 0) " About ${compact(p.tokensPerDay)} tokens a day." else "", 12.5f, Ui.SUB))
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(u.pill("Get key", Ui.FILL, 14f) { keySheet(p, null) }, LinearLayout.LayoutParams(-2, u.dp(34)))
            moreBox.addView(r)
        }
    }

    private fun renderRecent() {
        recentBox.removeAllViews()
        val list = Router.recent.take(12)
        if (list.isEmpty()) { recentBox.addView(u.text("Requests show up here, with the provider that answered.", 14f, Ui.SUB)); return }
        list.forEachIndexed { i, h ->
            val p = Router.byId(act, h.provider)
            val name = p?.name ?: "This phone"
            val r = u.hbox().apply { setPadding(0, if (i == 0) 0 else u.dp(10), 0, 0) }
            r.addView(mark(if (p == null) "P" else name.take(1), p?.let { color(it) } ?: Color.parseColor("#64D2FF")), LinearLayout.LayoutParams(u.dp(24), u.dp(24)))
            val t = u.vbox().apply { setPadding(u.dp(10), 0, u.dp(8), 0) }
            t.addView(u.text(h.model.substringAfterLast('/'), 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            t.addView(u.text(name + (if (h.fellBack) ", after another provider was busy" else "") + ", %.1f s".format(h.ms / 1000.0), 12f, Ui.SUB))
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(u.text((if (h.tokens > 0) compact(h.tokens) + "  " else "") + hhmm(h.at), 12f, Ui.SUB))
            recentBox.addView(r)
        }
    }

    private fun row(letter: String, c: Int, title: String, right: String, rightColor: Int, sub: String, frac: Float?, gap: Boolean, onTap: () -> Unit): View {
        val box = u.vbox().apply { setPadding(0, if (gap) u.dp(14) else 0, 0, 0); setOnClickListener { onTap() } }
        val r = u.hbox()
        r.addView(mark(letter, c), LinearLayout.LayoutParams(u.dp(30), u.dp(30)))
        val t = u.vbox().apply { setPadding(u.dp(12), 0, u.dp(8), 0) }
        t.addView(u.text(title, 16f))
        t.addView(u.text(sub, 12.5f, Ui.SUB))
        r.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(u.text(right, 15f, rightColor, bold = true))
        box.addView(r)
        if (frac != null) box.addView(QuotaBar(act).apply { set(listOf(Triple(c, (frac * 1000).toLong(), 1000L))); invert = true },
            LinearLayout.LayoutParams(-1, u.dp(4)).apply { setMargins(u.dp(42), u.dp(8), 0, 0) })
        return box
    }

    private fun mark(letter: String, c: Int) = TextView(act).apply {
        text = letter.uppercase(); gravity = Gravity.CENTER; textSize = 14f; setTextColor(Color.WHITE); typeface = u.weight(700)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
    }

    // ---------- sheets ----------

    /** Get a free key: open the provider's key page, paste, test. [then] runs after it works (Quick setup). */
    private fun keySheet(p: Router.Provider, then: (() -> Unit)?, step: String = "") {
        val box = u.vbox(u.dp(22))
        if (step.isNotEmpty()) box.addView(u.text(step, 13f, Ui.SUB))
        box.addView(u.text(p.name, 22f, bold = true))
        box.addView(u.text(listOf(p.blurb, if (p.tokensPerDay > 0) "About ${compact(p.tokensPerDay)} tokens a day." else "").filter { it.isNotEmpty() }.joinToString(" "), 14f, Color.parseColor("#AEAEB2")).apply { setPadding(0, u.dp(4), 0, u.dp(14)) })
        if (p.steps.isNotEmpty()) box.addView(u.text(p.steps, 14f).apply { setLineSpacing(0f, 1.2f); setPadding(0, 0, 0, u.dp(10)) })
        box.addView(u.pill("Open ${p.name}", Ui.FILL, 15f) { runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.signupUrl))) } }, LinearLayout.LayoutParams(-1, u.dp(44)))
        val field = EditText(act).apply {
            hint = "Paste your ${p.name} key"; setHintTextColor(Ui.SUB); setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; isSingleLine = true
            background = u.round(Ui.FILL, u.dp(12)); setPadding(u.dp(14), u.dp(12), u.dp(14), u.dp(12))
        }
        box.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(10) })
        val account = if (!Router.needsAccount(p)) null else EditText(act).apply {
            hint = "Account ID (in the dashboard's address bar)"; setHintTextColor(Ui.SUB); setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; isSingleLine = true
            background = u.round(Ui.FILL, u.dp(12)); setPadding(u.dp(14), u.dp(12), u.dp(14), u.dp(12))
            box.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(8) })
        }
        val status = u.text("", 13f, Ui.SUB).apply { setPadding(0, u.dp(8), 0, 0) }
        box.addView(status)
        val trains = when (p.trains) { "yes" -> "May use free-tier prompts to train its models."; "no" -> "Says it does not train on API prompts."; else -> "Training policy unknown." }
        box.addView(u.text("Your key is stored encrypted on this phone and sent only to ${p.name}. $trains" + if (p.privacyNote.isNotEmpty()) " ${p.privacyNote}" else "", 12f, if (p.trains == "yes") Ui.ORANGE else Ui.SUB).apply { setPadding(0, u.dp(10), 0, 0) })
        val d = AlertDialog.Builder(act).setView(android.widget.ScrollView(act).apply { addView(box) })
            .setPositiveButton("Paste and test", null).setNegativeButton(if (then != null) "Skip" else "Cancel", null).create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { d.dismiss(); then?.invoke() }
            val ok = d.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.setOnClickListener {
                var key = field.text.toString().trim()
                if (key.isEmpty()) {
                    key = (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(act)?.toString()?.trim().orEmpty()
                    field.setText(key)
                }
                if (key.isEmpty()) { status.setTextColor(Ui.ORANGE); status.text = "Nothing to paste. Copy the key first."; return@setOnClickListener }
                if (key.contains(' ') || key.length < 16) { status.setTextColor(Ui.ORANGE); status.text = "That does not look like a ${p.name} key."; return@setOnClickListener }
                val acct = account?.text?.toString()?.trim()
                if (account != null && acct.isNullOrEmpty()) { status.setTextColor(Ui.ORANGE); status.text = "Add your account ID too."; return@setOnClickListener }
                ok.isEnabled = false; status.setTextColor(Ui.SUB); status.text = "Testing key…"
                io.execute {
                    val problem = Router.test(p, key, if (acct != null) p.baseUrl.replace("{account_id}", acct) else p.baseUrl)
                    act.runOnUiThread {
                        ok.isEnabled = true
                        if (problem != null) { status.setTextColor(Ui.RED); status.text = problem; ok.text = "Paste again"; return@runOnUiThread }
                        if (acct != null) Router.setKey(act, "${p.id}.account", acct)
                        Router.setKey(act, p.id, key); Router.setOn(act, p.id, true)
                        Router.cooldown.remove(p.id); Router.lastError.remove(p.id)
                        d.dismiss(); celebrate(p)
                        then?.invoke()
                    }
                }
            }
        }
        d.show()
    }

    /** The reward: the number grows, a bar segment appears, one haptic tick. */
    private fun celebrate(p: Router.Provider) {
        sig = ""; refresh()
        Motion.confirm(hero)
        heroGain.text = if (p.tokensPerDay > 0) "+${compact(p.tokensPerDay)} tokens a day from ${p.name}" else "${p.name} added"
        heroGain.animate().cancel(); heroGain.alpha = 0f
        heroGain.animate().alpha(1f).setDuration(250).withEndAction { heroGain.animate().alpha(0f).setStartDelay(3000).setDuration(600).start() }.start()
    }

    private fun providerSheet(p: Router.Provider) {
        if (Router.urlChanged(act, p.id)) {
            AlertDialog.Builder(act).setTitle("${p.name}'s address changed")
                .setMessage("The provider list now sends ${p.name} requests to ${Uri.parse(p.baseUrl).host}. Keep using your key there?")
                .setPositiveButton("Keep using it") { _, _ -> Router.acceptUrl(act, p.id); sig = ""; refresh() }
                .setNegativeButton("Remove key") { _, _ -> Router.setKey(act, p.id, null); sig = ""; refresh() }.show()
            return
        }
        val (reqs, used) = Router.used(act, p.id)
        val msg = buildString {
            append("Today: ${compact(used)} tokens, $reqs requests.\n")
            if (p.limitsNote.isNotEmpty()) append("Free limits: ${p.limitsNote}\n")
            append("\nModels: " + p.models.joinToString { it.name } + "\n")
            Router.lastError[p.id]?.let { append("\nLast problem: $it") }
        }
        val on = Router.isOn(act, p.id)
        AlertDialog.Builder(act).setTitle(p.name).setMessage(msg)
            .setPositiveButton("Try this one first") { _, _ -> Router.tryFirst(act, p.id); sig = ""; refresh(); toast("${p.name} goes first now") }
            .setNeutralButton(if (on) "Pause" else "Resume") { _, _ -> Router.setOn(act, p.id, !on); sig = ""; refresh() }
            .setNegativeButton("Key…") { _, _ ->
                AlertDialog.Builder(act).setTitle(p.name).setItems(arrayOf("Replace key", "Remove")) { _, w ->
                    if (w == 0) keySheet(p, null)
                    else AlertDialog.Builder(act).setMessage("Remove ${p.name}? The key is deleted from this phone.")
                        .setPositiveButton("Remove") { _, _ -> Router.setKey(act, p.id, null); sig = ""; refresh() }.setNegativeButton("Cancel", null).show()
                }.show()
            }.show()
    }

    private fun pickProvider() {
        val list = Router.providers(act).filter { !Router.hasKey(act, it.id) }
        AlertDialog.Builder(act).setTitle("Add a free provider").setItems(list.map { it.name }.toTypedArray()) { _, i -> keySheet(list[i], null) }.show()
    }

    /** Three keys in about two minutes: the providers the catalog marks as quickest to sign up for. */
    fun quickSetup() {
        val ids = Router.quickSetup.ifEmpty { Router.providers(act).take(3).map { it.id } }
        val list = ids.mapNotNull { Router.byId(act, it) }.filter { !Router.hasKey(act, it.id) }
        if (list.isEmpty()) { done(); return }
        AlertDialog.Builder(act).setTitle("${list.size} free keys, about two minutes")
            .setMessage("Each provider gives you a free key. You sign up in the browser, copy the key and paste it here once. Nothing to install on your computer.")
            .setPositiveButton("Start") { _, _ -> stepThrough(list, 0) }.setNegativeButton("Not now", null).show()
    }

    private fun stepThrough(list: List<Router.Provider>, i: Int) {
        if (i >= list.size) { done(); return }
        keySheet(list[i], { stepThrough(list, i + 1) }, "${i + 1} of ${list.size}")
    }

    private fun done() {
        val perDay = Router.freePerDay(act)
        if (perDay <= 0) return
        AlertDialog.Builder(act).setTitle("${compact(perDay)} free tokens a day")
            .setMessage("From a phone on a charger. Point any OpenAI-compatible app at ${baseUrl()} with your key and model \"auto\", or pair CastCode.")
            .setPositiveButton("Share") { _, _ -> share(perDay) }
            .setNeutralButton("Copy address") { _, _ -> copy("Address", baseUrl()) }
            .setNegativeButton("Done", null).show()
    }

    /** A black card with the number on it, for the share sheet. No key or address on it. */
    private fun share(perDay: Long) {
        val w = 1080; val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.WHITE }
        p.typeface = u.weight(800); p.textSize = 260f; c.drawText(compact(perDay), w / 2f, 600f, p)
        p.typeface = u.weight(500); p.textSize = 64f; p.color = Color.parseColor("#AEAEB2"); c.drawText("free AI tokens a day", w / 2f, 720f, p)
        p.textSize = 48f; c.drawText("from an old phone on a charger", w / 2f, 800f, p)
        var x = 140f
        val act2 = Router.active(act)
        val seg = (w - 280f) / act2.size.coerceAtLeast(1)
        act2.forEach { pr -> p.color = color(pr); c.drawRoundRect(RectF(x + 6, 900f, x + seg - 6, 924f), 12f, 12f, p); x += seg }
        p.color = Color.WHITE; p.typeface = u.weight(700); p.textSize = 56f; c.drawText("TokenCast", w / 2f, 1180f, p)
        p.color = Color.parseColor("#8E8E93"); p.typeface = u.weight(400); p.textSize = 38f; c.drawText("github.com/izevo/tokencast", w / 2f, 1240f, p)
        runCatching {
            val values = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, "tokencast-${System.currentTimeMillis()}.png"); put(MediaStore.Images.Media.MIME_TYPE, "image/png") }
            val uri = act.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            act.contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TEXT, "My old phone serves ${compact(perDay)} free AI tokens a day. github.com/izevo/tokencast")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
        }.onFailure { toast("Could not make the picture: ${it.message}") }
    }

    // ---------- helpers ----------

    private fun color(p: Router.Provider) = runCatching { Color.parseColor(p.color) }.getOrDefault(Ui.SUB)
    private fun toast(s: String) = android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_LONG).show()
    private fun hhmm(t: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))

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

/** One rounded bar split into coloured segments: each provider's quota left (or used, when [invert]). */
class QuotaBar(ctx: Context) : View(ctx) {
    private var parts: List<Triple<Int, Long, Long>> = emptyList()
    var invert = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2C2C2E") }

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
