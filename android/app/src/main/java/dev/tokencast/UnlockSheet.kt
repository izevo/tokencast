package dev.tokencast

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.ExecutorService

/** Provider marks: `res/drawable/prov_<id>.xml` (white, tinted here), or the old letter mark in the catalog colour. */
object ProviderLogo {
    private val cache = HashMap<String, Int>()

    @SuppressLint("DiscouragedApi")
    fun res(ctx: Context, id: String): Int = cache.getOrPut(id) {
        ctx.resources.getIdentifier("prov_" + id.replace(Regex("[^a-z0-9_]"), "_"), "drawable", ctx.packageName)
    }

    fun color(p: Router.Provider) = runCatching { Color.parseColor(p.color) }.getOrDefault(Ui.SUB)

    private fun light(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255 > 0.66

    /** A [sizeDp] squircle in the provider's colour holding its mark (white, or black on light colours). */
    fun badge(u: Ui, ctx: Context, p: Router.Provider, sizeDp: Int = 29): View {
        val c = color(p)
        val r = res(ctx, p.id)
        val bg = GradientDrawable().apply { setColor(c); cornerRadius = u.dp(sizeDp) * 7f / 29f }
        if (r == 0) return TextView(ctx).apply {
            text = p.name.take(1).uppercase(); gravity = Gravity.CENTER; textSize = sizeDp * 0.48f
            setTextColor(if (light(c)) Color.BLACK else Color.WHITE); typeface = Fonts.inter(700); background = bg
        }
        return ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(r)!!.mutate().apply { setTint(if (light(c)) Color.BLACK else Color.WHITE) })
            scaleType = ImageView.ScaleType.FIT_CENTER; background = bg
            val pad = u.dp(sizeDp) * 4 / 29 + 1; setPadding(pad, pad, pad, pad)
        }
    }
}

/**
 * Unlock (spec section 3.7): one tap opens the provider's key page and arms a catcher for 10 minutes. When the app
 * gets focus back while armed, it reads the clipboard once; text that matches the provider's key shape is tested
 * and saved, anything else is dropped without being stored, logged or shown. The clipboard is never read at any
 * other time. "Paste" stays for people who switch apps differently.
 */
class UnlockSheet(
    private val act: Activity, private val u: Ui, private val io: ExecutorService,
    /** A key worked and is saved. */
    private val onUnlocked: (Router.Provider) -> Unit,
) {
    private var sheet: Sheet? = null
    private lateinit var content: LinearLayout
    private var p: Router.Provider? = null
    private var armedFor: String? = null
    private var armedUntil = 0L
    private var testing = false
    private var chain = false
    private var key: String? = null
    private var account: String? = null
    /** OpenRouter's one-tap sign-in layout is showing (not the copy-a-key steps). */
    private var oauthMode = false
    private var signInBtn: View? = null

    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var actions: LinearLayout
    private var slotKey: TextView? = null
    private var slotAccount: TextView? = null

    /** Opens the sheet for [prov]. [chain]: after it works, offer the next locked provider. */
    fun show(prov: Router.Provider, chain: Boolean = true) {
        this.chain = chain
        sheet?.takeIf { it.dialog.isShowing } ?: Sheet(act, u, null, done = null).also { sh ->
            sheet = sh
            // A zero-size view in the sheet's window: its focus callback is how we know the user came back.
            sh.body.addView(object : View(act) {
                override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) postDelayed({ regained() }, 250) }
            }, LinearLayout.LayoutParams(0, 0))
            content = u.vbox(); sh.body.addView(content)
            sh.onDismiss { armedFor = null; testing = false; sheet = null }
            sh.show()
        }
        full(prov)
    }

    private val catches get() = p?.keyRegex != null

    private fun full(prov: Router.Provider, manualKey: Boolean = false) {
        p = prov; key = null; account = null; testing = false
        oauthMode = prov.id == OpenRouterAuth.PROVIDER && !manualKey
        signInBtn = null
        content.removeAllViews()
        val head = u.hbox().apply { setPadding(0, u.dp(4), 0, u.dp(14)) }
        head.addView(ProviderLogo.badge(u, act, prov, 44), LinearLayout.LayoutParams(u.dp(44), u.dp(44)).apply { rightMargin = u.dp(14) })
        val hc = u.vbox()
        hc.addView(u.t(prov.name, Type.TITLE2))
        val perDay = if (prov.tokensPerDay > 0) "+${RouterView.compact(prov.tokensPerDay)} tokens a day." else "Free tier."
        hc.addView(u.t(perDay + if (prov.blurb.contains("No card", true)) " No card." else "", Type.SUBHEAD, Ui.SUB2).apply { setPadding(0, u.dp(2), 0, 0) })
        head.addView(hc, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(head)

        if (oauthMode) {
            content.addView(u.t("Sign in and approve. TokenCast gets its own key, saved on this phone.", Type.BODY, Ui.SUB2).apply { setPadding(0, 0, 0, u.dp(2)) })
            slotKey = null; slotAccount = null
            signInBtn = u.bigButton("Sign in with OpenRouter") { signIn(prov) }
            content.addView(signInBtn, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(18) })
        } else steps(prov)
        tail(prov)
    }

    /** The copy-a-key steps, the slots and the "Open …" button. */
    private fun steps(prov: Router.Provider) {
        val steps = listOf(
            "We open ${owner(prov)} key page",
            if (Router.needsAccount(prov)) "Create a token and copy it, then copy your account ID" else "Create a key and copy it",
            if (catches) "Come back. We catch it." else "Come back and tap Paste",
        )
        steps.forEachIndexed { i, s ->
            val r = u.hbox().apply { setPadding(0, u.dp(6), 0, u.dp(6)) }
            r.addView(u.t("${i + 1}", Type.FOOTNOTE, Color.WHITE).apply {
                gravity = Gravity.CENTER; typeface = Fonts.inter(600)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.FILL) }
            }, LinearLayout.LayoutParams(u.dp(24), u.dp(24)).apply { rightMargin = u.dp(12) })
            r.addView(u.t(s, Type.BODY), LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(r)
        }
        if (prov.steps.isNotEmpty()) content.addView(u.t(prov.steps, Type.FOOTNOTE, Ui.SUB).apply { setPadding(u.dp(36), u.dp(2), 0, 0) })

        if (Router.needsAccount(prov)) {
            val slots = u.vbox().apply { background = u.round(Ui.FILL, u.dp(12)); setPadding(u.dp(14), u.dp(10), u.dp(14), u.dp(10)) }
            fun slot(label: String): TextView {
                val r = u.hbox().apply { setPadding(0, u.dp(4), 0, u.dp(4)) }
                r.addView(u.t(label, Type.SUBHEAD), LinearLayout.LayoutParams(0, -2, 1f))
                val v = u.t("waiting", Type.SUBHEAD, Ui.SUB); r.addView(v); slots.addView(r); return v
            }
            slotKey = slot("API token"); slotAccount = slot("Account ID")
            content.addView(slots, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(14) })
        } else { slotKey = null; slotAccount = null }

        content.addView(u.bigButton("Open ${prov.label}") { open(prov) }, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(18) })
    }

    /** Status line, the small actions and the privacy lines. */
    private fun tail(prov: Router.Provider) {
        val st = u.hbox().apply { gravity = Gravity.CENTER; setPadding(0, u.dp(12), 0, 0) }
        spinner = ProgressBar(act).apply { isIndeterminate = true; visibility = View.GONE; indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.SUB) }
        st.addView(spinner, LinearLayout.LayoutParams(u.dp(18), u.dp(18)).apply { rightMargin = u.dp(8) })
        status = u.t("", Type.FOOTNOTE, Ui.SUB).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        st.addView(status)
        content.addView(st, LinearLayout.LayoutParams(-1, -2))

        actions = u.hbox().apply { gravity = Gravity.CENTER }
        content.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(4) })
        setActions(paste = true, openAgain = false)

        val trains = when (prov.trains) { "yes" -> "May use free-tier prompts for training."; "no" -> "Says it does not train on API prompts."; else -> "Training policy unknown." }
        content.addView(u.t(trains, Type.FOOTNOTE, if (prov.trains == "yes") Ui.ORANGE else Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(10), 0, 0) })
        content.addView(u.t("Stored encrypted on this phone and sent only to ${prov.name}." + if (prov.privacyNote.isNotEmpty()) " ${prov.privacyNote}" else "",
            Type.FOOTNOTE, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(4), 0, u.dp(4)) })
    }

    private fun owner(p: Router.Provider) = p.label + if (p.label.endsWith("s")) "'" else "'s"

    private fun textButton(s: String, type: Type = Type.HEADLINE, onClick: () -> Unit) = u.t(s, type, Ui.BLUE).apply {
        gravity = Gravity.CENTER; setPadding(u.dp(14), u.dp(12), u.dp(14), u.dp(12))
        setOnClickListener { Motion.tick(this); onClick() }
    }

    private fun setActions(paste: Boolean, openAgain: Boolean) {
        actions.removeAllViews()
        val prov = p ?: return
        if (oauthMode) {
            signInBtn?.let { it.isEnabled = paste; Motion.fade(it, if (paste) 1f else 0.4f) }
            if (paste) actions.addView(textButton("Paste a key instead", Type.SUBHEAD) { OpenRouterAuth.cancel(act); full(prov, manualKey = true) })
            return
        }
        if (openAgain) actions.addView(textButton("Open ${prov.label} again") { open(prov) })
        if (paste) actions.addView(textButton("Paste") { paste() })
    }

    private fun say(s: String, color: Int = Ui.SUB, busy: Boolean = false) {
        status.text = s; status.setTextColor(color); status.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
        spinner.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun open(prov: Router.Provider) {
        if (p?.id != prov.id) full(prov)
        armedFor = prov.id; armedUntil = System.currentTimeMillis() + 10 * 60_000L
        say(if (catches) "Copy the key, then come back." else "Copy the key, then come back and tap Paste.")
        // Only a web page: a bad catalog must not be able to hand the user some other kind of link.
        val page = Uri.parse(prov.keyPage)
        if (page.scheme != "https" || page.host.isNullOrEmpty()) { armedFor = null; say("This provider's page is missing. Update the provider list and try again.", Ui.ORANGE); return }
        runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, page)) }
            .onFailure { say("Could not open the browser.", Ui.ORANGE) }
    }

    /** OpenRouter: open the PKCE sign-in in the browser. The result comes back through [oauthReturn]. */
    private fun signIn(prov: Router.Provider) {
        if (testing) return
        val url = OpenRouterAuth.begin(act)
        say("Approve in the browser, then come back.")
        runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
            .onFailure { OpenRouterAuth.cancel(act); say("Could not open the browser.", Ui.ORANGE) }
    }

    /** The browser came back with tokencast://oauth/openrouter and a pending verifier: trade the code for a key. */
    fun oauthReturn(prov: Router.Provider, cb: OpenRouterAuth.Callback) {
        if (sheet?.dialog?.isShowing != true || p?.id != prov.id || !oauthMode) show(prov)
        val code = cb.code
        if (code == null) { say("Sign-in was cancelled.", Ui.SUB); return }
        testing = true
        setActions(paste = false, openAgain = false)
        say("Signing in…", busy = true)
        io.execute {
            val r = OpenRouterAuth.exchange(code, cb.verifier)
            act.runOnUiThread {
                testing = false
                r.onSuccess { k -> key = k; account = null; test(prov, caught = false, oauth = true) }
                    .onFailure { e ->
                        if (sheet == null) return@runOnUiThread
                        say(e.message ?: "Sign-in failed. Try again.", Ui.RED); Motion.reject(status)
                        setActions(paste = true, openAgain = false)
                    }
            }
        }
    }

    private fun clip(): String? {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(act)?.toString()?.trim() }.getOrNull()
    }

    private val accountShape = Regex("^[0-9a-f]{32}$")

    /** Back in the app: read the clipboard once, only while armed for this provider. */
    private fun regained() {
        val prov = p ?: return
        if (armedFor != prov.id || testing || System.currentTimeMillis() > armedUntil) return
        if (!catches) return
        // One read per return from the browser: disarmed now, re-armed only by "Open … again".
        armedFor = null
        val text = clip()
        val re = prov.keyRegex!!
        when {
            text != null && Router.needsAccount(prov) && accountShape.matches(text) && !re.matches(text) -> { account = text; slotAccount?.caught() }
            text != null && re.matches(text) -> { key = text; slotKey?.caught() }
            else -> { say("Copy the key, then come back."); setActions(paste = true, openAgain = true); return } // dropped, not kept
        }
        if (Router.needsAccount(prov) && (key == null || account == null)) {
            say(if (key == null) "Got the account ID. Now copy the API token." else "Got the token. Now copy your account ID from the dashboard.")
            setActions(paste = true, openAgain = true); return
        }
        test(prov, caught = true)
    }

    private fun TextView.caught() { text = "✓ caught"; setTextColor(Ui.EMERALD) }

    private fun paste() {
        val prov = p ?: return
        val text = clip()
        if (text.isNullOrEmpty()) { say("Nothing to paste. Copy the key first.", Ui.ORANGE); return }
        if (Router.needsAccount(prov) && accountShape.matches(text) && prov.keyRegex?.matches(text) != true) {
            account = text; slotAccount?.caught()
        } else {
            if (text.any { it.isWhitespace() } || text.length < 16) { say("That does not look like a ${prov.label} key.", Ui.ORANGE); Motion.reject(status); return }
            key = text; slotKey?.caught()
        }
        if (Router.needsAccount(prov) && (key == null || account == null)) {
            say(if (key == null) "Now copy your API token and tap Paste." else "Now copy your account ID and tap Paste."); return
        }
        test(prov, caught = false)
    }

    /** Tests [key] against the provider; when it works it is saved (encrypted) and switched on. [oauth]: it came from
     *  the OpenRouter sign-in, so it is saved even if the sheet was closed meanwhile and the clipboard is left alone. */
    private fun test(prov: Router.Provider, caught: Boolean, oauth: Boolean = false) {
        val k = key ?: return
        val acct = account
        testing = true; armedFor = null
        setActions(paste = false, openAgain = false)
        say(if (oauth) "Signed in. Testing…" else if (caught) "Caught a key. Testing…" else "Testing key…", busy = true)
        io.execute {
            val problem = Router.test(prov, k, if (acct != null) prov.baseUrl.replace("{account_id}", acct) else prov.baseUrl)
            act.runOnUiThread {
                testing = false
                if (sheet == null) {
                    if (oauth && problem == null) { Router.setKey(act, prov.id, k); Router.setOn(act, prov.id, true); Router.cooldown.remove(prov.id); Router.lastError.remove(prov.id); onUnlocked(prov) }
                    return@runOnUiThread
                }
                if (problem != null) {
                    key = null; slotKey?.let { it.text = "waiting"; it.setTextColor(Ui.SUB) }
                    say(problem, Ui.RED); Motion.reject(status)
                    setActions(paste = true, openAgain = true)
                    return@runOnUiThread
                }
                if (acct != null) Router.setKey(act, "${prov.id}.account", acct)
                Router.setKey(act, prov.id, k); Router.setOn(act, prov.id, true)
                Router.cooldown.remove(prov.id); Router.lastError.remove(prov.id)
                // The key is saved; don't leave it sitting on the clipboard. (A signed-in key never touched it.)
                if (!oauth) runCatching { (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).clearPrimaryClip() }
                success(prov, if (oauth) "OpenRouter connected." else "${prov.label} unlocked")
            }
        }
    }

    /** The tick, the haptic, the sheet drops; then the short form offers the next provider. */
    private fun success(prov: Router.Provider, line: String) {
        Motion.confirm(content)
        content.animate().alpha(0f).setDuration(140).withEndAction {
            content.removeAllViews()
            content.addView(Tick(act), LinearLayout.LayoutParams(u.dp(72), u.dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = u.dp(12) })
            content.addView(u.t(line, Type.HEADLINE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(12), 0, u.dp(20)) })
            content.animate().alpha(1f).setDuration(180).start()
        }.start()
        content.postDelayed({
            val next = if (chain) next(prov) else null
            sheet?.onDismiss { armedFor = null; sheet = null }
            sheet?.dismiss()
            onUnlocked(prov)
            if (next != null) content.postDelayed({ offerNext(next) }, 1400)
        }, 750)
    }

    /** The next locked provider: quick-setup ones first, then the most tokens a day. */
    private fun next(after: Router.Provider): Router.Provider? {
        val locked = Router.locked(act).filter { it.id != after.id }
        return locked.sortedWith(compareBy<Router.Provider> { Router.quickSetup.indexOf(it.id).let { i -> if (i < 0) 99 else i } }.thenByDescending { it.tokensPerDay }).firstOrNull()
    }

    private fun offerNext(nx: Router.Provider) {
        if (act.isFinishing || sheet != null) return
        val sh = Sheet(act, u, null, done = null)
        sheet = sh
        sh.body.addView(object : View(act) {
            override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) postDelayed({ regained() }, 250) }
        }, LinearLayout.LayoutParams(0, 0))
        content = u.vbox(); sh.body.addView(content)
        sh.onDismiss { armedFor = null; testing = false; sheet = null }
        p = nx
        val r = u.hbox().apply { setPadding(0, u.dp(4), 0, u.dp(16)) }
        r.addView(ProviderLogo.badge(u, act, nx, 29), LinearLayout.LayoutParams(u.dp(29), u.dp(29)).apply { rightMargin = u.dp(12) })
        r.addView(u.t("Next: ${nx.name}" + if (nx.tokensPerDay > 0) ", +${RouterView.compact(nx.tokensPerDay)} a day" else "", Type.HEADLINE), LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(r)
        val b = u.hbox()
        if (nx.id == OpenRouterAuth.PROVIDER) b.addView(u.bigButton("Sign in with OpenRouter") { full(nx); signIn(nx) }, LinearLayout.LayoutParams(0, u.dp(50), 1f))
        else b.addView(u.bigButton("Open ${nx.label}") { full(nx); open(nx) }, LinearLayout.LayoutParams(0, u.dp(50), 1f))
        b.addView(textButton("Later") { sh.dismiss() }, LinearLayout.LayoutParams(-2, u.dp(50)).apply { leftMargin = u.dp(8) })
        content.addView(b)
        sh.show()
    }

    /** An emerald disc with a tick that draws itself in. */
    private class Tick(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Ui.ON_EMERALD }
        private var t = 0f
        init { Spring(0f, Motion.BOUNCY) { t = it; invalidate() }.to(1f) }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val r = w / 2 * (0.8f + 0.2f * t.coerceIn(0f, 1.1f))
            p.color = Ui.EMERALD; c.drawCircle(w / 2, w / 2, r, p)
            s.strokeWidth = w * 0.08f
            val path = android.graphics.Path()
            val q = t.coerceIn(0f, 1f)
            val x0 = w * 0.30f; val y0 = w * 0.52f; val x1 = w * 0.44f; val y1 = w * 0.66f; val x2 = w * 0.71f; val y2 = w * 0.37f
            path.moveTo(x0, y0)
            if (q < 0.4f) path.lineTo(x0 + (x1 - x0) * q / 0.4f, y0 + (y1 - y0) * q / 0.4f)
            else { path.lineTo(x1, y1); val k = (q - 0.4f) / 0.6f; path.lineTo(x1 + (x2 - x1) * k, y1 + (y2 - y1) * k) }
            c.drawPath(path, s)
        }
    }
}

