package dev.tokencast

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings: four short groups and the Aerless section. Everything else lives behind Advanced.
 * The keep-alive checklist shows at the top only while something is wrong ("Needs attention").
 */
class SettingsPage(private val a: MainActivity) {
    private val u = a.u
    private val prefs = a.prefs
    private lateinit var attention: Ui.Group
    private lateinit var attnRows: Map<String, Ui.Cell>
    private lateinit var phoneOnly: IosSwitch
    private lateinit var perfValue: TextView
    private lateinit var keyValue: TextView
    private lateinit var connValue: TextView
    private lateinit var versionValue: TextView
    private var checking = false

    fun build(col: LinearLayout): LinearLayout {
        // Needs attention (only while a check fails)
        attention = u.group(col, null, "TokenCast keeps serving with the screen off once these are fixed.", first = true)
        attnRows = linkedMapOf(
            "notif" to u.cell("Allow notifications", "Android keeps a server alive while its notification shows"),
            "battery" to u.cell("Let TokenCast use battery freely", "Stops Android pausing the server to save power"),
            "bg" to u.cell("Allow background activity", "Lets the server run while you use other apps"),
        )
        attnRows.forEach { (k, c) ->
            c.view.addView(u.dot(Ui.ORANGE, 8), 0, LinearLayout.LayoutParams(u.dp(8), u.dp(8)).apply { rightMargin = u.dp(12) })
            c.trailing.addView(u.capsule("Allow", Ui.FILL) {
                when (k) { "notif" -> a.askNotifications(); "battery" -> a.askBatteryExemption(); else -> a.openAppInfo() }
            }.apply { setTextColor(Ui.BLUE) }, FrameLayout.LayoutParams(-2, u.dp(30), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = u.dp(8) })
            attention.add(c.view)
        }
        attention.visible = false

        val main = u.group(col, null, "Phone only keeps every request on this phone. No cloud providers are used.")
        main.add(u.switchCell("Start after the phone restarts", null, prefs.startOnBoot) { prefs.startOnBoot = it }.first)
        main.add(u.switchCell("Stay awake while plugged in", "The screen dims after a minute; touch it to brighten", prefs.awakeWhenPlugged) {
            prefs.awakeWhenPlugged = it; a.deskMode(a.plugged)
        }.first)
        val (po, poSw) = u.switchCell("Phone only", null, !Router.cloudOn(a)) { Router.setCloudOn(a, !it) }
        phoneOnly = poSw; main.add(po)
        val perf = u.cell("Performance", value = "", acc = Ui.Acc.CHEVRON) { performanceSheet() }
        perfValue = perf.value; main.add(perf)

        val access = u.group(col, "Access")
        val key = u.cell("API key", value = "", acc = Ui.Acc.CHEVRON) { keySheet() }
        key.value.typeface = Fonts.mono(); key.value.textSize = 14f
        keyValue = key.value; access.add(key)
        val conn = u.cell("Connection", value = "", acc = Ui.Acc.CHEVRON) { ConnectSheet.show(a) }
        connValue = conn.value; access.add(conn)

        val upd = u.group(col, "Updates")
        upd.add(u.switchCell("Update automatically", "Installs when no request has landed for 5 minutes", prefs.autoUpdate) { prefs.autoUpdate = it }.first)
        val ver = u.cell("Version", value = "") {
            if (checking) return@cell
            checking = true; versionValue.text = "${Updater.current(a)} · Checking…"
            a.checkUpdates(true) { checking = false; refresh() }
        }
        versionValue = ver.value; upd.add(ver)

        aerless(col)

        val misc = u.group(col, null, "TokenCast ${Updater.current(a)} · open source")
        misc.add(u.cell("Advanced", acc = Ui.Acc.CHEVRON) { advancedSheet() })
        misc.add(u.cell("Source code", acc = Ui.Acc.EXTERNAL) { a.openUrl("https://github.com/izevo/tokencast") })
        misc.add(u.cell("Licence", value = "MIT", acc = Ui.Acc.CHEVRON) { licenceSheet() })
        refresh()
        return col
    }

    /** Made 100% by Aerless AI: a partner plate (no chamfer: their space), what Aerless makes, one link. */
    private fun aerless(col: LinearLayout) {
        col.addView(u.t("Made 100% by Aerless AI", Type.FOOTNOTE, Ui.SUB).apply { isAllCaps = true; setPadding(u.dp(16), 0, u.dp(16), u.dp(6)) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(Ui.GROUP_GAP) })
        val plate = u.vbox().apply {
            val p = PlateDrawable(a, chamfer = false, radiusDp = Ui.R_GROUP.toFloat()); background = p; outlineProvider = p.outlineProvider(); clipToOutline = true
        }
        val head = u.vbox().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(u.dp(16), u.dp(20), u.dp(16), u.dp(16)) }
        head.addView(ImageView(a).apply { setImageResource(R.drawable.ic_aerless); contentDescription = "Aerless AI" }, LinearLayout.LayoutParams(u.dp(57), u.dp(40)))
        head.addView(u.t("Made 100% by Aerless AI", Type.HEADLINE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(12), 0, u.dp(4)) })
        head.addView(u.t("Every line of TokenCast was written by Aerless AI.", Type.SUBHEAD, Ui.SUB2).apply { gravity = Gravity.CENTER })
        head.addView(u.t("Say what you want. We answer.", Type.SUBHEAD, Color.WHITE).apply { gravity = Gravity.CENTER; typeface = Fonts.inter(500); setPadding(0, u.dp(10), 0, 0) })
        plate.addView(head)
        fun sep(inset: Int) = plate.addView(View(a).apply { setBackgroundColor(Ui.SEPARATOR) }, LinearLayout.LayoutParams(-1, u.hair()).apply { leftMargin = u.dp(inset) })
        sep(0)
        val feats = listOf(
            Triple(R.drawable.ic_feat_api, "API", "OpenAI-compatible, for uncensored open models"),
            Triple(R.drawable.ic_feat_chat, "Web chat", "Chat in the browser"),
            Triple(R.drawable.ic_feat_studio, "Studio", "Pictures and video from the same box"),
            Triple(R.drawable.ic_feat_code, "Aerless Code", "A coding agent for the terminal"),
            Triple(R.drawable.ic_feat_desktop, "Desktop and browser extension", "An app for Mac, Windows and Linux"),
        )
        feats.forEachIndexed { i, (ic, title, line) ->
            val c = u.cell(title, line, icon = u.iconDrawable(ic, Color.WHITE), iconBg = Ui.alpha(Ui.AERLESS, 0.9f), minHeight = 60)
            plate.addView(c.view)
            sep(if (i == feats.lastIndex) 0 else 60)
        }
        plate.addView(u.cell("Visit aerless.ai", titleColor = Ui.BLUE, acc = Ui.Acc.EXTERNAL) { a.openUrl("https://aerless.ai") }.view)
        col.addView(plate, LinearLayout.LayoutParams(-1, -2))
    }

    fun refresh(batt: Device.Battery? = null) {
        if (!::perfValue.isInitialized) return
        perfValue.put(currentPreset() ?: "Custom")
        val k = prefs.apiKey
        keyValue.put(k.take(6) + "…" + k.takeLast(4))
        connValue.put(when {
            Tunnel.state() == "on" -> "Internet"
            prefs.lan && Device.wifiIp() != null -> "Wi-Fi"
            prefs.lan -> "No Wi-Fi"
            else -> "This phone only"
        })
        phoneOnly.isChecked = !Router.cloudOn(a)
        if (!checking) versionValue.put(Updater.current(a) + " · " + when {
            Updater.available != null -> "${Updater.available!!.version} ready"
            Updater.error != null -> "Could not check"
            else -> "Up to date"
        })
        val bad = mapOf(
            "notif" to !Device.notificationsOn(a),
            "battery" to !Device.batteryUnrestricted(a),
            "bg" to Device.backgroundRestricted(a),
        )
        var any = false
        attnRows.forEach { (k2, c) -> c.view.visibility = if (bad[k2] == true) View.VISIBLE else View.GONE; if (bad[k2] == true) any = true }
        attention.visible = any
        // hide separators next to hidden rows
        for (i in 0 until attention.box.childCount) {
            val v = attention.box.getChildAt(i)
            if (v !in attnRows.values.map { it.view }) {
                val prev = attention.box.getChildAt(i - 1); val next = attention.box.getChildAt(i + 1)
                v.visibility = if (prev?.visibility == View.VISIBLE && next?.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            }
        }
    }

    // ---------------- performance presets ----------------

    private fun applyPreset(name: String) {
        val big = Device.bigCoreCount().coerceAtLeast(1)
        when (name) {
            "Cool" -> { prefs.threads = minOf(2, big); prefs.batchThreads = 2; prefs.ctx = 4096; prefs.parallel = 1; prefs.kvQ8 = true; prefs.pinBigCores = true }
            "Balanced" -> { prefs.threads = big; prefs.batchThreads = maxOf(4, big); prefs.ctx = 8192; prefs.parallel = 2; prefs.kvQ8 = false; prefs.pinBigCores = true }
            "Fast" -> { prefs.threads = big; prefs.batchThreads = maxOf(4, big); prefs.ctx = 16384; prefs.parallel = 4; prefs.kvQ8 = true; prefs.pinBigCores = true }
        }
        refresh()
    }

    private fun currentPreset(): String? {
        val big = Device.bigCoreCount().coerceAtLeast(1)
        return when {
            prefs.threads == minOf(2, big) && prefs.batchThreads == 2 && prefs.ctx == 4096 && prefs.parallel == 1 && prefs.kvQ8 -> "Cool"
            prefs.threads == big && prefs.batchThreads == maxOf(4, big) && prefs.ctx == 8192 && prefs.parallel == 2 && !prefs.kvQ8 -> "Balanced"
            prefs.threads == big && prefs.batchThreads == maxOf(4, big) && prefs.ctx == 16384 && prefs.parallel == 4 && prefs.kvQ8 -> "Fast"
            else -> null
        }
    }

    private fun performanceSheet() {
        val sh = Sheet(a, u, "Performance")
        val g = u.group(sh.body, first = true, footer = "Cool runs gently for all-day use. Fast uses every core and a long memory; the phone gets warm. Changes apply when the server restarts.")
        val marks = mutableMapOf<String, ImageView>()
        fun mark() { val cur = currentPreset(); marks.forEach { (n, iv) -> iv.visibility = if (n == cur) View.VISIBLE else View.INVISIBLE } }
        listOf("Cool" to "Two cores, short memory. Cool and quiet.", "Balanced" to "The fast cores, 8K memory, two requests at once.", "Fast" to "Every fast core, 16K memory, four requests at once.").forEach { (n, line) ->
            val c = u.cell(n, line) { applyPreset(n); mark(); a.applyNow() }
            val iv = ImageView(a).apply { setImageResource(R.drawable.ic_check); imageTintList = android.content.res.ColorStateList.valueOf(Ui.BLUE) }
            c.trailing.addView(iv, FrameLayout.LayoutParams(u.dp(20), u.dp(20), Gravity.CENTER))
            marks[n] = iv; g.add(c)
        }
        mark()
        sh.show()
    }

    // ---------------- API key ----------------

    private fun keySheet() {
        val sh = Sheet(a, u, "API key")
        var revealed = false
        val g = u.group(sh.body, first = true, footer = "Every app that uses this phone needs this key. A new key stops the old one working.")
        val k = { prefs.apiKey }
        val shown = u.cell(mask(k()))
        shown.title.typeface = Fonts.mono(); shown.title.textSize = 14f
        g.add(shown)
        g.add(u.cell("Reveal", titleColor = Ui.BLUE) { revealed = !revealed; shown.title.text = if (revealed) k() else mask(k()) })
        g.add(u.cell("Copy", titleColor = Ui.BLUE) { a.copy("API key", k()) })
        g.add(u.cell("Make a new key", titleColor = Ui.RED) { a.confirmNewKey { shown.title.text = if (revealed) k() else mask(k()); refresh() } })
        sh.show()
    }

    private fun mask(k: String) = k.take(6) + "••••••••" + k.takeLast(4)

    // ---------------- licence ----------------

    private fun licenceSheet() {
        val sh = Sheet(a, u, "Licence")
        val g = u.group(sh.body, first = true)
        g.add(u.cell("TokenCast", "MIT licence", acc = Ui.Acc.EXTERNAL) { a.openUrl("https://github.com/izevo/tokencast/blob/main/LICENSE") })
        g.add(u.cell("llama.cpp", "MIT licence", acc = Ui.Acc.EXTERNAL) { a.openUrl("https://github.com/ggml-org/llama.cpp") })
        g.add(u.cell("Gemma models", Models.GEMMA_TERMS + ".", acc = Ui.Acc.EXTERNAL) { a.openUrl("https://ai.google.dev/gemma/terms") })
        g.add(u.cell("Inter", "SIL Open Font License 1.1") { textSheet("Inter", "licenses/Inter-OFL.txt") })
        g.add(u.cell("JetBrains Mono", "SIL Open Font License 1.1") { textSheet("JetBrains Mono", "licenses/JetBrainsMono-OFL.txt") })
        g.add(u.cell("ZXing", "Apache License 2.0", acc = Ui.Acc.EXTERNAL) { a.openUrl("https://github.com/journeyapps/zxing-android-embedded") })
        sh.show()
    }

    private fun textSheet(title: String, asset: String) {
        val sh = Sheet(a, u, title)
        val txt = runCatching { a.assets.open(asset).bufferedReader().use { it.readText() } }.getOrDefault("")
        sh.body.addView(u.t(txt, Type.FOOTNOTE, Ui.SUB2).apply { typeface = Fonts.mono(); textSize = 11f })
        sh.show()
    }

    // ---------------- Advanced ----------------

    private fun advancedSheet() {
        val sh = Sheet(a, u, "Advanced")
        val values = mutableMapOf<String, TextView>()
        fun upd() {
            values["threads"]?.text = prefs.threads.toString()
            values["bthreads"]?.text = prefs.batchThreads.toString()
            values["ctx"]?.text = "${prefs.ctx / 1024}K"
            values["parallel"]?.text = prefs.parallel.toString()
        }
        fun step(g: Ui.Group, key: String, title: String, hint: String, minus: () -> Unit, plus: () -> Unit) {
            val c = u.cell(title, hint)
            c.view.setPadding(u.dp(16), u.dp(8), u.dp(12), u.dp(8))
            val v = u.t("", Type.HEADLINE, tnum = true).apply { gravity = Gravity.END; minWidth = u.dp(36); setPadding(0, 0, u.dp(10), 0) }
            values[key] = v
            val wrap = u.hbox(); wrap.addView(v); wrap.addView(u.stepper({ minus(); upd() }, { plus(); upd() }), LinearLayout.LayoutParams(u.dp(89), u.dp(34)))
            c.trailing.addView(wrap)
            g.add(c)
        }
        val perf = u.group(sh.body, "Server", "Answer speed is limited by memory; one thread per fast core is usually best. TokenCast times this phone once and picks for you.", first = true)
        step(perf, "threads", "Writing threads", "", { prefs.threads = (prefs.threads - 1).coerceAtLeast(1) }, { prefs.threads = (prefs.threads + 1).coerceAtMost(Device.cpuCount()) })
        step(perf, "bthreads", "Reading threads", "", { prefs.batchThreads = (prefs.batchThreads - 1).coerceAtLeast(1) }, { prefs.batchThreads = (prefs.batchThreads + 1).coerceAtMost(Device.cpuCount()) })
        step(perf, "ctx", "Context size", "", { prefs.ctx = (prefs.ctx / 2).coerceAtLeast(2048) }, { prefs.ctx = (prefs.ctx * 2).coerceAtMost(32768) })
        step(perf, "parallel", "Requests at once", "", { prefs.parallel = (prefs.parallel - 1).coerceAtLeast(1) }, { prefs.parallel = (prefs.parallel + 1).coerceAtMost(4) })
        perf.add(u.switchCell("Fast cores only", "Keep answer writing on the big CPU cores", prefs.pinBigCores) { prefs.pinBigCores = it }.first)
        perf.add(u.switchCell("Speed boost", "Predicts repeated text ahead. Big win for code edits.", prefs.spec) { prefs.spec = it }.first)
        perf.add(u.switchCell("Compact memory", "Halves the memory the conversation uses", prefs.kvQ8) { prefs.kvQ8 = it }.first)
        perf.add(u.cell("Apply and restart server", titleColor = Ui.BLUE) { a.applyNow() })
        upd()

        val net = u.group(sh.body, "Network")
        net.add(u.switchCell("Reachable on Wi-Fi", "Other devices on your network can connect. The key is always required.", prefs.lan) { prefs.lan = it; a.applyNow() }.first)

        val keep = u.group(sh.body, "Keep-alive checks", "On Realme also: open App info → Battery usage and turn on Allow auto launch, then open Recents, pull down on TokenCast and tap the lock.")
        fun check(title: String, ok: Boolean, fix: (() -> Unit)?) {
            val c = u.cell(title, value = if (ok) "On" else "Off")
            c.value.setTextColor(if (ok) Ui.EMERALD else Ui.ORANGE)
            if (!ok && fix != null) c.view.setOnClickListener { fix() }
            keep.add(c)
        }
        check("Notifications", Device.notificationsOn(a)) { a.askNotifications() }
        check("Battery unrestricted", Device.batteryUnrestricted(a)) { a.askBatteryExemption() }
        check("Background activity", !Device.backgroundRestricted(a)) { a.openAppInfo() }
        check("Plugged in", a.plugged, null)
        keep.add(u.cell("Open App info", titleColor = Ui.BLUE, acc = Ui.Acc.CHEVRON) { a.openAppInfo() })

        val fx = u.group(sh.body, "Feel")
        fx.add(u.switchCell("Haptic on landed request", "A light tap when a request lands while Router is open", prefs.landHaptic) { prefs.landHaptic = it }.first)

        val lg = u.group(sh.body, "Server log")
        val log = u.t(ServerService.logText().lines().takeLast(30).joinToString("\n").ifEmpty { "Nothing yet. Start the core to see its output here." }, Type.MONO, Ui.SUB2).apply {
            textSize = 10.5f; setHorizontallyScrolling(true)
        }
        lg.add(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; setPadding(u.dp(16), u.dp(12), u.dp(16), u.dp(12)); addView(log) })
        lg.add(u.cell("Copy log", titleColor = Ui.BLUE) { a.copy("Server log", ServerService.logText()) })
        sh.show()
    }
}
