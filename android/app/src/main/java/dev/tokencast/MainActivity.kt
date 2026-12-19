package dev.tokencast

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

private const val INSTALL = "curl -fsSL https://github.com/izevo/castcode/releases/latest/download/install.sh | sh"

/** Five tabs: Server (status + connect), Router, Chat, Models, Settings. Plain Views, built in code. */
class MainActivity : Activity() {

    private lateinit var u: Ui
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var statusText: TextView
    private lateinit var titleText: TextView
    private lateinit var newChat: TextView
    private val pages = mutableListOf<View>()
    private val tabButtons = mutableListOf<TextView>()
    private var tab = 0

    // Server tab
    private lateinit var orb: OrbView
    private lateinit var heroBig: RollingText
    private lateinit var heroCaption: TextView
    private lateinit var graph: SpeedGraph
    private lateinit var navTitle: TextView
    private lateinit var navLine: View
    private val bigTitles = mutableListOf<TextView?>()
    private val tabIcons = mutableListOf<android.widget.ImageView>()
    private lateinit var modelLine: TextView
    private lateinit var problemLine: TextView
    private lateinit var powerBtn: Button
    private var powerFill = 0
    private lateinit var tiles: Map<String, RollingText>
    private lateinit var totalsLine: TextView
    private lateinit var urlText: TextView
    private lateinit var keyText: TextView
    private lateinit var recentBox: LinearLayout
    private lateinit var castBox: LinearLayout
    private var recentSig = ""

    // Models tab
    private lateinit var modelsBox: LinearLayout
    private lateinit var storageText: TextView
    private var modelsSig = ""

    // Settings tab
    private val values = mutableMapOf<String, TextView>()
    private val switches = mutableMapOf<String, IosSwitch>()
    private var presetSegs: Map<String, TextView> = emptyMap()
    private val checks = mutableMapOf<String, Triple<View, TextView, Button>>()
    private lateinit var logText: TextView

    private lateinit var chat: ChatView
    private lateinit var router: RouterView
    private lateinit var routerLine: TextView
    private var lastN = -1L
    private var lastT = 0L
    private var liveTps = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        u = Ui(this); prefs = Prefs(this); prefs.tuneForThisPhone()
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        if (Build.VERSION.SDK_INT >= 33 && !Device.notificationsOn(this))
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        setContentView(build())
        KeepAliveJob.schedule(this)
        ServerService.ensure(this)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /** adb hooks: --es download <id>, --ei tab <n> */
    private fun handleIntent(i: Intent?) {
        i?.getStringExtra("download")?.let { id -> Models.byId(this, id)?.let { Models.download(this, it) } }
        if (i?.hasExtra("tab") == true) showTab(i.getIntExtra("tab", 0))
        i?.data?.let { d -> Pairing.parse(d.toString())?.let { showTab(0); pairWith(it) } }
    }

    override fun onResume() { super.onResume(); tick() }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }

    @Deprecated("Activity API") override fun onBackPressed() { if (tab != 0) showTab(0) else moveTaskToBack(true) }

    // ================= layout =================

    private lateinit var glow: EdgeGlow
    private lateinit var scrim: View
    private lateinit var pill: View
    private var pillX = 0f
    private val pillSpring by lazy { Spring(0f, 0.45f, 0.78f) { pillX = it; pill.translationX = it } }

    private fun build(): View {
        val frame = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))

        // Compact nav bar: the small centred title fades in once the large title scrolls away (iOS).
        val nav = FrameLayout(this).apply { setPadding(u.dp(16), u.dp(2), u.dp(16), u.dp(2)) }
        navTitle = u.text("", 17f, bold = true).apply { gravity = Gravity.CENTER; alpha = 0f }
        nav.addView(navTitle, FrameLayout.LayoutParams(-1, u.dp(32), Gravity.CENTER))
        val right = u.hbox()
        statusText = u.text("", 13f, Ui.SUB).apply { compoundDrawablePadding = u.dp(6) }
        right.addView(statusText)
        newChat = u.text("New chat", 16f, Ui.BLUE).apply { setPadding(u.dp(12), u.dp(6), 0, u.dp(6)); setOnClickListener { Motion.tick(this); chat.newChat() } }
        right.addView(newChat)
        nav.addView(right, FrameLayout.LayoutParams(-2, u.dp(32), Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(nav)
        navLine = View(this).apply { setBackgroundColor(Color.parseColor("#26FFFFFF")); alpha = 0f }
        root.addView(navLine, LinearLayout.LayoutParams(-1, 1))

        val content = FrameLayout(this)
        chat = ChatView(this, u, prefs)
        router = RouterView(this, u, prefs, ::baseUrl, ::copy) { showTab(it) }
        pages += scroll(serverPage(), "TokenCast"); pages += scroll(router.page(page()), "Router"); pages += chat.view; bigTitles += null
        pages += scroll(modelsPage(), "Models"); pages += scroll(settingsPage(), "Settings")
        pages.forEach { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        // Floating glass tab bar: capsule with a hairline edge; a highlight pill springs to the selected tab.
        val barWrap = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2E")); cornerRadius = u.dp(32).toFloat(); setStroke(maxOf(1, (0.5f * resources.displayMetrics.density).toInt()), Color.parseColor("#14FFFFFF")) }
            elevation = u.dp(12).toFloat(); setPadding(u.dp(4), u.dp(4), u.dp(4), u.dp(4))
        }
        pill = View(this).apply { background = GradientDrawable().apply { setColor(Color.parseColor("#1FFFFFFF")); cornerRadius = u.dp(28).toFloat() } }
        barWrap.addView(pill, FrameLayout.LayoutParams(0, -1))
        val bar = LinearLayout(this)
        barWrap.addView(bar, FrameLayout.LayoutParams(-1, u.dp(56)))
        val icons = listOf(R.drawable.tab_server, R.drawable.tab_router, R.drawable.tab_chat, R.drawable.tab_models, R.drawable.tab_settings)
        listOf("Server", "Router", "Chat", "Models", "Settings").forEachIndexed { i, name ->
            val cell = u.vbox().apply { gravity = Gravity.CENTER }
            val ic = android.widget.ImageView(this).apply { setImageResource(icons[i]) }
            val t = u.text(name, 10.5f, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(2), 0, 0) }
            cell.addView(ic, LinearLayout.LayoutParams(u.dp(24), u.dp(24)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            cell.addView(t)
            cell.setOnClickListener { if (tab != i) { Motion.tick(cell); Motion.bounce(ic) }; showTab(i) }
            tabButtons += t; tabIcons += ic
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
        }
        // Content fades to black beneath the floating bar instead of showing through around it.
        // 120dp scrim: clear at the top, fully black from the capsule's midline down.
        scrim = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.parseColor("#B3000000"), Color.BLACK, Color.BLACK)).apply {
                // opaque from 12dp above the capsule top (capsule top = 78dp from the bottom)
                if (Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(Color.TRANSPARENT, Color.parseColor("#B3000000"), Color.BLACK, Color.BLACK), floatArrayOf(0f, 0.2f, 0.36f, 1f))
            }
        }
        frame.addView(scrim, FrameLayout.LayoutParams(-1, u.dp(140), Gravity.BOTTOM))
        frame.addView(barWrap, FrameLayout.LayoutParams(-1, u.dp(64), Gravity.BOTTOM).apply { setMargins(u.dp(18), 0, u.dp(18), u.dp(14)) })
        bar.viewTreeObserver.addOnGlobalLayoutListener {
            val cw = bar.width / 5
            if (cw > 0 && pill.layoutParams.width != cw) { pill.layoutParams = (pill.layoutParams as FrameLayout.LayoutParams).apply { width = cw }; pillSpring.snap(tab * cw.toFloat()) }
        }
        glow = EdgeGlow(this)
        // Lives on the window's decor view so it reaches the real display edges and corners.
        frame.post { (window.decorView as android.view.ViewGroup).addView(glow, android.view.ViewGroup.LayoutParams(-1, -1)) }
        // Hide the tab bar while the keyboard is up, so typing gets the whole screen.
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val r = android.graphics.Rect(); root.getWindowVisibleDisplayFrame(r)
            val keyboard = root.rootView.height - r.bottom > root.rootView.height / 4
            val want = if (keyboard) View.GONE else View.VISIBLE
            if (barWrap.visibility != want) { barWrap.visibility = want; scrim.visibility = if (keyboard || tab == 2) View.GONE else View.VISIBLE }
        }
        showTab(0)
        (pages[0] as ScrollView).getChildAt(0).let { col -> (col as LinearLayout).let { for (i in 0 until it.childCount) Motion.reveal(it.getChildAt(i), 60L + i * 30L) } }
        return frame
    }

    /** A page with an iOS large title that hands over to the nav bar title as you scroll. */
    private fun scroll(v: LinearLayout, title: String): ScrollView {
        val big = u.text(title, 34f).apply { typeface = u.weight(700); setPadding(u.dp(4), u.dp(2), 0, u.dp(10)) }
        v.addView(big, 0)
        bigTitles += big
        return ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_ALWAYS
            addView(v)
            setOnScrollChangeListener { _, _, y, _, _ -> if (pages.getOrNull(tab) === this) applyScroll(y) }
        }
    }

    private fun applyScroll(y: Int) {
        val p = ((y - u.dp(18)) / u.dp(26).toFloat()).coerceIn(0f, 1f)
        navTitle.alpha = p; navLine.alpha = p
        bigTitles.getOrNull(tab)?.let { it.alpha = 1f - p * 0.9f; val sc = 1f + (-y).coerceAtLeast(0) / 1400f; it.pivotX = 0f; it.scaleX = sc; it.scaleY = sc }
    }

    private fun page() = u.vbox().apply { setPadding(u.dp(18), u.dp(0), u.dp(18), u.dp(104)) }

    private fun showTab(i: Int) {
        val prev = tab
        tab = i.coerceIn(0, pages.size - 1)
        pages.forEachIndexed { j, v -> v.visibility = if (j == tab) View.VISIBLE else View.GONE }
        if (prev != tab) {
            val v = pages[tab]; val dir = if (tab > prev) 1 else -1
            v.alpha = 0f; v.translationX = dir * u.dp(24).toFloat()
            Spring(0f, 0.42f, 0.9f) { p -> v.alpha = p.coerceIn(0f, 1f); v.translationX = (1 - p) * dir * u.dp(24) }.to(1f)
        }
        tabButtons.forEachIndexed { j, t -> t.setTextColor(if (j == tab) Color.WHITE else Ui.SUB) }
        if (::pill.isInitialized && pill.layoutParams.width > 0) pillSpring.to(tab * pill.layoutParams.width.toFloat())
        tabIcons.forEachIndexed { j, ic -> ic.setColorFilter(if (j == tab) Color.WHITE else Ui.SUB) }
        navTitle.text = listOf("TokenCast", "Router", "Chat", "Models", "Settings")[tab]
        if (tab == 2) { navTitle.alpha = 1f; navLine.alpha = 1f } else applyScroll((pages[tab] as ScrollView).scrollY)
        newChat.visibility = if (tab == 2) View.VISIBLE else View.GONE
        if (::scrim.isInitialized) scrim.visibility = if (tab == 2) View.GONE else View.VISIBLE
        statusText.visibility = if (tab == 1 || tab == 3 || tab == 4) View.VISIBLE else View.GONE
        if (tab == 2) chat.onShown()
        if (tab == 1 && ::router.isInitialized) router.refresh()
        if (tab == 3) { modelsSig = ""; refreshModels() }
        if (tab == 4) refreshSettings()
    }

    // ---------- Server ----------

    private fun serverPage(): LinearLayout {
        val col = page()
        orb = OrbView(this)
        col.addView(orb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -u.dp(24) })
        heroBig = RollingText(this, 56f, Color.WHITE, w = 300, tracking = -0.5f).apply { text = "Off" }
        col.addView(heroBig, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -u.dp(20) })
        heroCaption = u.text("", 15f, Ui.SUB).apply { gravity = Gravity.CENTER }
        col.addView(heroCaption, LinearLayout.LayoutParams(-1, -2))
        modelLine = u.text("", 13f, Color.parseColor("#AEAEB2")).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(10), 0, 0) }
        col.addView(modelLine, LinearLayout.LayoutParams(-1, -2))
        routerLine = u.text("", 13f, Ui.BLUE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(4), 0, 0); setOnClickListener { showTab(1) } }
        col.addView(routerLine, LinearLayout.LayoutParams(-1, -2))
        problemLine = u.text("", 13f, Ui.ORANGE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(4), 0, 0) }
        col.addView(problemLine, LinearLayout.LayoutParams(-1, -2))
        powerBtn = u.pill("Turn on", Ui.BLUE, 17f) { Motion.confirm(powerBtn); togglePower() }
        Motion.pressable(powerBtn)
        (powerBtn.background as GradientDrawable).cornerRadius = u.dp(14).toFloat()
        col.addView(powerBtn, LinearLayout.LayoutParams(u.dp(220), u.dp(50)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = u.dp(18); bottomMargin = u.dp(12) })

        val speed = u.section(col, "Speed")
        graph = SpeedGraph(this)
        speed.addView(graph, LinearLayout.LayoutParams(-1, -2))
        val live = u.section(col, "This phone")
        tiles = u.rollTiles(live, listOf("ram" to "server RAM", "free" to "free RAM", "heat" to "battery temp", "batt" to "battery"))

        val con = u.section(col, "Connect")
        con.addView(u.label("Base URL")); urlText = u.text("", 16f, mono = true); con.addView(urlText)
        con.addView(u.label("API key").apply { setPadding(0, u.dp(12), 0, u.dp(2)) })
        keyText = u.text("", 15f, Ui.SUB, mono = true); con.addView(keyText)
        urlText.setOnClickListener { copy("Base URL", baseUrl()) }
        keyText.setOnClickListener { copy("API key", prefs.apiKey) }
        val btns = LinearLayout(this).apply { setPadding(0, u.dp(14), 0, 0) }
        btns.addView(u.pill("Copy URL", Ui.FILL, 15f) { copy("Base URL", baseUrl()) }, LinearLayout.LayoutParams(0, u.dp(42), 1f))
        btns.addView(u.pill("Copy key", Ui.FILL, 15f) { copy("API key", prefs.apiKey) }, LinearLayout.LayoutParams(0, u.dp(42), 1f).apply { leftMargin = u.dp(8) })
        con.addView(btns)
        con.addView(u.pill("Copy OpenCode config", Ui.FILL, 15f) { copy("OpenCode config", openCodeConfig()) }, LinearLayout.LayoutParams(-1, u.dp(42)).apply { topMargin = u.dp(8) })
        con.addView(u.text("Any app that speaks the OpenAI API can use this phone: paste the URL and key into its custom provider settings.", 12.5f, Ui.SUB).apply { setPadding(0, u.dp(12), 0, 0) })

        val cc = u.section(col, "CastCode")
        castBox = u.vbox(); cc.addView(castBox); renderCast()

        totalsLine = u.text("", 13f, Ui.SUB).apply { setPadding(u.dp(4), u.dp(4), u.dp(4), u.dp(14)); setLineSpacing(0f, 1.25f) }
        col.addView(totalsLine)

        val rec = u.section(col, "Recent requests")
        recentBox = u.vbox(); rec.addView(recentBox)
        return col
    }

    // ---------- Models ----------

    private fun modelsPage(): LinearLayout {
        val col = page()
        storageText = u.text("", 13f, Ui.SUB).apply { setPadding(u.dp(4), u.dp(4), 0, u.dp(10)) }
        col.addView(storageText)
        modelsBox = u.vbox()
        col.addView(modelsBox)
        val add = u.section(col, "Add your own")
        add.addView(u.text("Any GGUF model works. Paste a direct download link, or pick a file already on the phone.", 13f, Ui.SUB))
        val row = LinearLayout(this).apply { setPadding(0, u.dp(12), 0, 0) }
        row.addView(u.pill("Paste link") { addFromLink() }, LinearLayout.LayoutParams(0, u.dp(44), 1f))
        row.addView(u.pill("Pick file") { pickFile() }, LinearLayout.LayoutParams(0, u.dp(44), 1f).apply { leftMargin = u.dp(8) })
        add.addView(row)
        return col
    }

    // ---------- Settings ----------

    private fun settingsPage(): LinearLayout {
        val col = page()

        val perf = u.section(col, "Performance")
        presetSegs = u.segmented(perf, listOf("Cool", "Balanced", "Max")) { applyPreset(it) }
        perf.addView(u.text("Cool runs gently for all-day use. Max uses every core and a long memory; the phone will get warm.", 12.5f, Ui.SUB).apply { setPadding(0, u.dp(10), 0, u.dp(2)) })
        perf.addView(step("threads", "Writing threads", "Answer speed is limited by memory; 2 fast cores is usually best", { prefs.threads = (prefs.threads - 1).coerceAtLeast(1) }, { prefs.threads = (prefs.threads + 1).coerceAtMost(Device.cpuCount()) }))
        perf.addView(step("bthreads", "Reading threads", "More cores read long prompts faster", { prefs.batchThreads = (prefs.batchThreads - 1).coerceAtLeast(1) }, { prefs.batchThreads = (prefs.batchThreads + 1).coerceAtMost(Device.cpuCount()) }))
        perf.addView(step("ctx", "Memory", "How much conversation it can see at once", { prefs.ctx = (prefs.ctx / 2).coerceAtLeast(2048) }, { prefs.ctx = (prefs.ctx * 2).coerceAtMost(32768) }))
        perf.addView(step("parallel", "Requests at once", "Agents often send two; they share the memory", { prefs.parallel = (prefs.parallel - 1).coerceAtLeast(1) }, { prefs.parallel = (prefs.parallel + 1).coerceAtMost(4) }))
        sw(perf, "pin", "Fast cores only", "Keep answer writing on the big CPU cores", prefs.pinBigCores) { prefs.pinBigCores = it }
        sw(perf, "spec", "Speed boost", "Predicts repeated text ahead. Big win for code edits.", prefs.spec) { prefs.spec = it }
        sw(perf, "kvq8", "Compact memory", "Halves the memory the conversation uses", prefs.kvQ8) { prefs.kvQ8 = it }
        perf.addView(u.pill("Apply and restart server", Ui.FILL2, 15f) { applyNow() }, LinearLayout.LayoutParams(-1, u.dp(44)).apply { topMargin = u.dp(14) })

        val net = u.section(col, "Network")
        sw(net, "lan", "Reachable on Wi-Fi", "Other devices on your network can connect. The key is always required.", prefs.lan) { prefs.lan = it }
        val keyRow = LinearLayout(this).apply { setPadding(0, u.dp(12), 0, 0) }
        keyRow.addView(u.pill("Make a new key", Ui.FILL, 15f) { confirmNewKey() }, LinearLayout.LayoutParams(-1, u.dp(42)))
        net.addView(keyRow)

        val keep = u.section(col, "Stay on all the time")
        keep.addView(u.text("Four things keep the server running with the screen off.", 13f, Ui.SUB))
        check(keep, "notif", "Notifications allowed") { askNotifications() }
        check(keep, "battery", "Battery: unrestricted") { askBatteryExemption() }
        check(keep, "bg", "Background activity allowed") { openAppInfo() }
        check(keep, "power", "Plugged in") {}
        sw(keep, "boot", "Start after the phone restarts", "", prefs.startOnBoot) { prefs.startOnBoot = it }
        keep.addView(u.text("On Realme also: open App info → Battery usage and turn on Allow auto launch, then open Recents, pull down on TokenCast and tap the lock.", 12.5f, Ui.SUB).apply { setPadding(0, u.dp(14), 0, 0) })
        keep.addView(u.pill("Open App info", Ui.FILL, 15f) { openAppInfo() }, LinearLayout.LayoutParams(-1, u.dp(42)).apply { topMargin = u.dp(10) })

        val lg = u.section(col, "Server log")
        logText = u.text("", 11f, Ui.SUB, mono = true).apply { setHorizontallyScrolling(true) }
        lg.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(logText) })
        lg.addView(u.pill("Copy log", Ui.FILL, 14f) { copy("Server log", ServerService.logText()) }, LinearLayout.LayoutParams(-2, u.dp(38)).apply { topMargin = u.dp(10) })

        val by = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, u.dp(10), 0, u.dp(4))
            addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_aerless) }, LinearLayout.LayoutParams(u.dp(23), u.dp(16)).apply { rightMargin = u.dp(8) })
            addView(u.text("Made by Aerless AI", 14f, Color.WHITE, bold = true))
            contentDescription = "Made by Aerless AI, open aerless.ai"
            setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aerless.ai"))) } catch (_: Exception) {} }
        }
        col.addView(by, LinearLayout.LayoutParams(-1, -2))
        col.addView(u.text("TokenCast 0.6, open source, built on llama.cpp", 12f, Ui.SUB).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        return col
    }

    private fun step(key: String, title: String, hint: String, minus: () -> Unit, plus: () -> Unit): View {
        val v = u.text("", 17f, bold = true); values[key] = v
        return u.stepRow(title, hint, v, { minus(); refreshSettings() }, { plus(); refreshSettings() })
    }

    private fun sw(parent: LinearLayout, key: String, title: String, hint: String, on: Boolean, change: (Boolean) -> Unit) {
        val (row, s) = u.switchRow(title, hint, on) { change(it); refreshSettings() }
        switches[key] = s; parent.addView(row)
    }

    private fun check(parent: LinearLayout, key: String, title: String, fix: () -> Unit) {
        val t = u.checkRow(title); t.third.setOnClickListener { fix() }
        checks[key] = t; parent.addView(t.first)
    }

    // ================= actions =================

    private fun togglePower() {
        if (prefs.wantRunning) { ServerService.stop(this); toast("Server off") }
        else {
            val m = Models.byId(this, prefs.modelId)
            if ((m == null || !Models.isReady(this, m)) && Router.keyed(this).isEmpty()) { toast("Download a model or add a free provider in Router first"); showTab(3); return }
            ServerService.start(this)
        }
        ui.removeCallbacks(tickR); ui.postDelayed(tickR, 250)
    }

    private fun applyNow() {
        if (prefs.wantRunning) { ServerService.start(this); toast("Restarting with new settings") }
        else toast("Saved. Used the next time you turn the server on.")
    }

    private fun applyPreset(name: String) {
        val big = Device.bigCoreCount().coerceAtLeast(1)
        when (name) {
            "Cool" -> { prefs.threads = minOf(2, big); prefs.batchThreads = 2; prefs.ctx = 4096; prefs.parallel = 1; prefs.kvQ8 = true; prefs.pinBigCores = true }
            "Balanced" -> { prefs.threads = big; prefs.batchThreads = maxOf(4, big); prefs.ctx = 8192; prefs.parallel = 2; prefs.kvQ8 = false; prefs.pinBigCores = true }
            "Max" -> { prefs.threads = big; prefs.batchThreads = maxOf(4, big); prefs.ctx = 16384; prefs.parallel = 4; prefs.kvQ8 = true; prefs.pinBigCores = true }
        }
        switches["kvq8"]?.isChecked = prefs.kvQ8; switches["pin"]?.isChecked = prefs.pinBigCores
        refreshSettings()
        toast("$name settings chosen. Tap Apply to use them now.")
    }

    private fun currentPreset(): String? {
        val big = Device.bigCoreCount().coerceAtLeast(1)
        return when {
            prefs.threads == minOf(2, big) && prefs.batchThreads == 2 && prefs.ctx == 4096 && prefs.parallel == 1 && prefs.kvQ8 -> "Cool"
            prefs.threads == big && prefs.batchThreads == maxOf(4, big) && prefs.ctx == 8192 && prefs.parallel == 2 && !prefs.kvQ8 -> "Balanced"
            prefs.threads == big && prefs.batchThreads == maxOf(4, big) && prefs.ctx == 16384 && prefs.parallel == 4 && prefs.kvQ8 -> "Max"
            else -> null
        }
    }

    private fun confirmNewKey() {
        AlertDialog.Builder(this).setTitle("Make a new key?")
            .setMessage("Apps using the old key will stop working until you paste the new one.")
            .setPositiveButton("Make new key") { _, _ -> prefs.apiKey = Prefs.newKey(); applyNow() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addFromLink() {
        val input = EditText(this).apply {
            hint = "https://huggingface.co/…/resolve/main/model.gguf"; setSingleLine(); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(Ui.SUB)
        }
        val wrap = FrameLayout(this).apply { setPadding(u.dp(20), u.dp(8), u.dp(20), 0); addView(input) }
        AlertDialog.Builder(this).setTitle("Download a model from a link").setView(wrap)
            .setPositiveButton("Download") { _, _ ->
                runCatching { Models.addUrl(this, input.text.toString().trim()) }
                    .onSuccess { Models.download(this, it); modelsSig = ""; toast("Downloading ${it.name}") }
                    .onFailure { toast(it.message ?: "That link did not work") }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 42)
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(requestCode, resultCode, data)?.let { r ->
            val text = r.contents ?: return
            Pairing.parse(text)?.let { pairWith(it) } ?: toast("That is not a CastCode pairing code")
            return
        }
        val uri = data?.data ?: return
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "model.gguf"
        toast("Copying $name")
        Models.import(this, uri, name) { err -> ui.post { modelsSig = ""; toast(err?.let { "Import failed: $it" } ?: "$name is ready") } }
    }

    // ---------- CastCode ----------

    private fun renderCast() {
        castBox.removeAllViews()
        if (prefs.castWeb.isEmpty()) {
            castBox.addView(u.text("Code with this phone from your computer. Install CastCode, run castcode pair in a terminal, then scan the code it shows.", 13f, Ui.SUB))
            castBox.addView(u.pill("Scan pairing code", Ui.BLUE, 15f) { scanPairing() }, LinearLayout.LayoutParams(-1, u.dp(44)).apply { topMargin = u.dp(12) })
            castBox.addView(u.pill("Copy install command", Ui.FILL, 14f) { copy("Install command", INSTALL) }, LinearLayout.LayoutParams(-1, u.dp(40)).apply { topMargin = u.dp(8) })
        } else {
            castBox.addView(u.label("Paired with"))
            castBox.addView(u.text(prefs.castName, 17f, Color.WHITE, bold = true))
            castBox.addView(u.text(prefs.castWeb, 12.5f, Ui.SUB, mono = true).apply { setPadding(0, u.dp(2), 0, 0) })
            castBox.addView(u.pill("Open CastCode", Ui.BLUE, 15f) { startActivity(Intent(this, RemoteActivity::class.java)) }, LinearLayout.LayoutParams(-1, u.dp(44)).apply { topMargin = u.dp(12) })
            val row = LinearLayout(this).apply { setPadding(0, u.dp(8), 0, 0) }
            row.addView(u.pill("Pair again", Ui.FILL, 14f) { scanPairing() }, LinearLayout.LayoutParams(0, u.dp(40), 1f))
            row.addView(u.pill("Unpair", Ui.FILL, 14f) { prefs.castWeb = ""; prefs.castPass = ""; prefs.castName = ""; prefs.castBridge = ""; prefs.castSecret = ""; Bridge.stop(); renderCast() }, LinearLayout.LayoutParams(0, u.dp(40), 1f).apply { leftMargin = u.dp(8) })
            castBox.addView(row)
        }
    }

    private fun scanPairing() {
        com.google.zxing.integration.android.IntentIntegrator(this)
            .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
            .setPrompt("Scan the code that castcode pair shows").setBeepEnabled(false).setOrientationLocked(false)
            .initiateScan()
    }

    private fun pairWith(o: Pairing.Offer) {
        val ctxPer = prefs.ctx / prefs.parallel.coerceAtLeast(1)
        if (ctxPer >= 16384 || Router.active(this).isNotEmpty()) return sendPairing(o)
        AlertDialog.Builder(this).setTitle("Give CastCode more room?")
            .setMessage("A coding agent reads a lot of text at once. Each request has ${ctxPer / 1024}K tokens of context now; CastCode works best with 16K or more. Switch to one request at a time with 16K context?")
            .setPositiveButton("Switch") { _, _ -> prefs.ctx = 16384; prefs.parallel = 1; refreshSettings(); applyNow(); sendPairing(o) }
            .setNegativeButton("Keep as is") { _, _ -> sendPairing(o) }
            .setCancelable(false).show()
    }

    private fun sendPairing(o: Pairing.Offer) {
        if (!prefs.lan) { prefs.lan = true; applyNow() }
        toast("Pairing with ${o.name}")
        val m = Models.byId(this, prefs.modelId); val url = baseUrl(); val key = prefs.apiKey
        val ctxPer = prefs.ctx / prefs.parallel.coerceAtLeast(1)
        io.execute {
            val viaRouter = Router.active(this).isNotEmpty()
            val r = runCatching { Pairing.pair(o, url, key, m, ctxPer, viaRouter) }
            ui.post {
                r.onSuccess {
                    prefs.castName = it.name; prefs.castWeb = it.web; prefs.castConnect = it.connect
                    prefs.castUser = it.user; prefs.castPass = it.pass
                    prefs.castBridge = it.bridge; prefs.castSecret = it.secret
                    Bridge.stop(); if (it.bridge.isNotEmpty()) Bridge.start(prefs)
                    renderCast(); toast("Paired with ${it.name}")
                }.onFailure { toast("Pairing failed: ${it.message ?: "could not reach ${o.name}"}") }
            }
        }
    }

    private fun baseUrl(): String {
        val host = if (prefs.lan) Device.wifiIp() ?: "connect-to-wifi" else "127.0.0.1"
        return "http://$host:${Prefs.PORT}/v1"
    }

    private fun openCodeConfig(): String {
        val m = Models.byId(this, prefs.modelId)
        val id = m?.id ?: "model"
        return """
{
  "${'$'}schema": "https://opencode.ai/config.json",
  "provider": {
    "tokencast": {
      "npm": "@ai-sdk/openai-compatible",
      "name": "TokenCast (phone)",
      "options": { "baseURL": "${baseUrl()}", "apiKey": "${prefs.apiKey}" },
      "models": { "$id": { "name": "${m?.name ?: id} on my phone", "tool_call": true, "limit": { "context": ${prefs.ctx / prefs.parallel.coerceAtLeast(1)}, "output": 2048 } } }
    }
  },
  "model": "tokencast/$id"
}""".trimIndent()
    }

    private fun copy(what: String, s: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, s))
        toast("$what copied")
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun askBatteryExemption() {
        if (Device.batteryUnrestricted(this)) { toast("Already unrestricted"); return }
        runCatching {
            @Suppress("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun openAppInfo() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")))

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ================= refresh =================

    private class Snap(val met: Device.Metrics?, val slots: Pair<Boolean, Long>?, val at: Long, val rss: Long?, val mem: Pair<Long, Long>?, val mhz: Long?,
                       val temp: Double?, val heat: String, val batt: Device.Battery?)

    /** True while a sample is being taken. A slow sample skips ticks instead of queueing them, so the screen never lags behind. */
    private val sampling = java.util.concurrent.atomic.AtomicBoolean(false)

    private val tickR = Runnable { tick() }

    private fun tick() {
        ui.removeCallbacks(tickR)
        ui.postDelayed(tickR, 1000)
        if (!sampling.compareAndSet(false, true)) return
        val key = prefs.apiKey; val pid = ServerService.pid
        io.execute {
            try {
                // live speed first, timed where it was read
                val sl = if (ServerService.ready) Device.slots(key) else null
                val at = System.currentTimeMillis()
                Models.poll(this)
                val met = if (ServerService.ready) Device.metrics(key) else null
                val s = Snap(met, sl, at, Device.rssMb(pid), Device.memMb(),
                    Device.bigCoreMhz(), Device.batteryTempC(this), Device.thermal(this), Device.battery(this))
                ui.post { render(s) }
            } finally { sampling.set(false) }
        }
    }

    private fun render(s: Snap) {
        val sv = ServerService
        val model = Models.byId(this, sv.modelId.ifEmpty { prefs.modelId })
        // Live speed: tokens decoded since the last sample (metrics only update when a request ends).
        val now = System.currentTimeMillis()
        val generating = s.slots?.first == true
        if (generating) {
            val n = s.slots!!.second
            if (lastN in 0..n && s.at > lastT) {
                val live = (n - lastN) * 1000.0 / (s.at - lastT)
                if (live > 0) liveTps = if (liveTps <= 0) live else liveTps * 0.6 + live * 0.4
            }
            lastN = n; lastT = s.at
        } else { lastN = -1; liveTps = 0.0 }
        val mode = when {
            !prefs.wantRunning -> OrbView.Mode.OFF
            sv.status.startsWith("Download") -> if (Router.active(this).isNotEmpty()) OrbView.Mode.READY else OrbView.Mode.PROBLEM
            !sv.ready -> OrbView.Mode.LOADING
            generating -> OrbView.Mode.WRITING  // reading the prompt until the first tokens arrive
            else -> OrbView.Mode.READY
        }
        orb.set(mode, if (mode == OrbView.Mode.WRITING) liveTps else null)
        glow.intensity(if (mode == OrbView.Mode.WRITING) (0.45f + (liveTps / 40.0).toFloat() * 0.55f) else 0f)
        if (sv.ready) graph.push(if (generating) liveTps.toFloat() else 0f)
        graph.accent = if (mode == OrbView.Mode.WRITING) Color.parseColor("#BC82F3") else Color.parseColor("#64D2FF")
        heroBig.text = when (mode) {
            OrbView.Mode.WRITING -> if (liveTps > 0) "%.1f".format(liveTps) else "Reading"
            OrbView.Mode.READY -> "Ready"
            OrbView.Mode.LOADING -> "Waking"
            OrbView.Mode.PROBLEM -> "No model"
            OrbView.Mode.OFF -> "Off"
        }
        heroCaption.put(when (mode) {
            OrbView.Mode.WRITING -> if (liveTps > 0) "tok/s" else "the prompt"
            OrbView.Mode.READY -> "up " + ServerService.fmtDuration(now - sv.serviceSince)
            OrbView.Mode.LOADING -> "loading the model"
            OrbView.Mode.PROBLEM -> "download one in Models"
            OrbView.Mode.OFF -> "asleep"
        })
        statusText.put(when (mode) {
            OrbView.Mode.WRITING -> if (liveTps > 0) "Writing" else "Reading"; OrbView.Mode.READY -> "Serving"
            OrbView.Mode.LOADING -> "Starting"; OrbView.Mode.PROBLEM -> "Needs a model"; OrbView.Mode.OFF -> "Off"
        })
        val dotColor = when (mode) { OrbView.Mode.READY, OrbView.Mode.WRITING -> Ui.GREEN; OrbView.Mode.LOADING -> Ui.ORANGE; OrbView.Mode.PROBLEM -> Ui.RED; else -> Ui.SUB }
        if (statusText.tag != dotColor) {
            statusText.tag = dotColor
            statusText.setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor); setSize(u.dp(6), u.dp(6)) }, null, null, null)
        }
        if (tab == 0) modelLine.put((model?.name ?: "No model chosen") + if (sv.ready && prefs.lan) " on ${Device.wifiIp() ?: "this phone"}" else "")
        val ra = Router.active(this)
        if (tab == 0) routerLine.put(when {
            Router.keyed(this).isEmpty() -> "Router: add free cloud keys"
            ra.isEmpty() -> "Router: cloud is paused, answering on this phone"
            else -> "Router: ${ra.size} ${if (ra.size == 1) "provider" else "providers"}, ${RouterView.compact(Router.freeLeftToday(this))} free tokens left today"
        })
        routerLine.setTextColor(if (ra.isEmpty() && Router.keyed(this).isNotEmpty()) Ui.ORANGE else Ui.BLUE)
        if (tab == 1) router.refresh()
        problemLine.put(sv.lastProblem)
        problemLine.visibility = if (sv.lastProblem.isEmpty()) View.GONE else View.VISIBLE
        powerBtn.put(if (prefs.wantRunning) "Turn off" else "Turn on")
        val fill = if (prefs.wantRunning) Ui.FILL2 else Ui.BLUE
        if (powerFill != fill) {
            val from = powerFill; powerFill = fill
            if (from == 0) (powerBtn.background as GradientDrawable).setColor(fill)
            else android.animation.ValueAnimator.ofArgb(from, fill).apply {
                duration = 250; addUpdateListener { (powerBtn.background as GradientDrawable).setColor(it.animatedValue as Int) }; start()
            }
        }

        if (tab == 0) {
        tiles["ram"]?.text = s.rss?.let { if (it >= 1000) "%.1f GB".format(it / 1024.0) else "$it MB" } ?: "–"
        tiles["free"]?.text = s.mem?.let { "%.1f GB".format(it.first / 1024.0) } ?: "–"
        tiles["heat"]?.text = s.temp?.let { "%.0f°C".format(it) } ?: "–"
        tiles["heat"]?.setColor(when (s.heat) { "Cool", "–" -> Color.WHITE; "Warm" -> Ui.ORANGE; else -> Ui.RED })
        tiles["batt"]?.text = s.batt?.let { "${it.level}%" } ?: "–"
        tiles.values.forEach { (it.tag as View).visibility = if (it.text == "–") View.GONE else View.VISIBLE }

        urlText.put(baseUrl())
        keyText.put(prefs.apiKey.take(14) + "…")
        val serving = prefs.servingMs + if (sv.running) System.currentTimeMillis() - sv.startedAt else 0
        val r = prefs.totalRestarts
        totalsLine.put("Since install: ${compact(prefs.totalRequests)}\u00A0requests, ${compact(prefs.totalTokensOut)}\u00A0tokens written, " +
            (if (serving < 60_000) "under a minute" else ServerService.fmtDuration(serving)) + " serving" +
            (if (r > 0) ", $r\u00A0automatic ${if (r == 1L) "restart" else "restarts"}." else "."))
        renderRecent()
        }

        if (tab == 4) { refreshSettings(); refreshChecks(s.batt) }
        if (tab == 3) refreshModels()
        if (tab == 4) logText.put(ServerService.logText().lines().takeLast(12).joinToString("\n").ifEmpty { "Nothing yet. Turn the server on to see its output here." })
        chat.onTick(sv.ready)
    }

    private fun compact(n: Long) = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 10_000 -> "%.0fk".format(n / 1e3)
        n >= 1_000 -> "%.1fk".format(n / 1e3)
        else -> n.toString()
    }

    private fun renderRecent() {
        val list = ServerService.recentList().take(8)
        val sig = list.joinToString { it.at.toString() } + (System.currentTimeMillis() / 30_000)
        if (sig == recentSig) return
        recentSig = sig
        recentBox.removeAllViews()
        if (list.isEmpty()) { recentBox.addView(u.text("Requests from your apps will show up here.", 13f, Ui.SUB)); return }
        list.forEachIndexed { i, r ->
            val row = u.hbox().apply { setPadding(0, if (i == 0) 0 else u.dp(10), 0, 0) }
            row.addView(u.text("%.1f tok/s".format(r.genTps), 15f, bold = true), LinearLayout.LayoutParams(u.dp(96), -2))
            row.addView(u.text("read ${r.promptTok}, wrote ${r.genTok}", 13f, Ui.SUB), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(u.text(ago(r.at), 12f, Ui.SUB))
            recentBox.addView(row)
        }
    }

    private fun ago(t: Long): String {
        val s = (System.currentTimeMillis() - t) / 1000
        return when { s < 60 -> "just now"; s < 3600 -> "${s / 60}m ago"; s < 86400 -> "${s / 3600}h ago"; else -> "${s / 86400}d ago" }
    }

    private fun refreshSettings() {
        values["threads"]?.text = prefs.threads.toString()
        values["bthreads"]?.text = prefs.batchThreads.toString()
        values["ctx"]?.text = "${prefs.ctx / 1024}k"
        values["parallel"]?.text = prefs.parallel.toString()
        val cur = currentPreset()
        u.selectSegment(presetSegs, cur)
    }

    private fun refreshChecks(batt: Device.Battery?) {
        fun set(key: String, ok: Boolean, done: String, todo: String, hint: String, fixable: Boolean = true) {
            val (row, h, btn) = checks[key] ?: return
            u.setCheck(row.tag as TextView, ok)
            (h.tag as TextView).text = if (ok) done else todo
            h.text = hint
            btn.text = "Allow"
            btn.visibility = if (ok || !fixable) View.GONE else View.VISIBLE
        }
        set("notif", Device.notificationsOn(this), "Notifications allowed", "Allow notifications", "Android keeps a server alive while its notification shows")
        set("battery", Device.batteryUnrestricted(this), "Battery unrestricted", "Let TokenCast use battery freely", "Stops Android pausing the server to save power")
        set("bg", !Device.backgroundRestricted(this), "Background activity allowed", "Allow background activity", "Lets the server run while you use other apps")
        val plugged = batt?.plugged == true
        set("power", plugged, "Plugged in", "Not charging", if (plugged) "Charging" else "All-day serving empties the battery in a few hours", fixable = false)
        checks["power"]?.second?.let { (it.tag as TextView).setTextColor(if (plugged) Color.WHITE else Ui.ORANGE) }
        switches["boot"]?.isChecked = prefs.startOnBoot
    }

    private fun refreshModels() {
        val all = Models.all(this)
        val sig = prefs.modelId + all.joinToString { m ->
            val d = Models.state(this, m)
            "${m.id}:${Models.isReady(this, m)}:${d?.let { if (it.total > 0) it.done * 100 / it.total else -1 }}:${d?.status}:${Models.progress[m.id]?.div(10_000_000)}:${Models.errors[m.id]}"
        }
        if (sig == modelsSig) return
        modelsSig = sig
        val ram = Models.phoneRamGb()
        storageText.text = (if (ram > 0) "This phone: $ram GB RAM, " else "") + "%.1f GB free storage".format(Models.freeSpaceMb(this) / 1024.0)
        modelsBox.removeAllViews()
        val (have, get) = all.partition { Models.isReady(this, it) }
        if (have.isNotEmpty()) {
            val box = u.section(modelsBox, "On this phone"); have.forEachIndexed { i, m -> box.addView(modelRow(m, i)) }
            if (have.size > 1) modelsBox.addView(u.text("Hold a model to delete it.", 12f, Ui.SUB).apply { setPadding(u.dp(4), 0, 0, u.dp(8)) })
        }
        // Grouped by size; models too big for this phone go last so nobody downloads 17 GB onto a 6 GB phone by mistake.
        val (fit, tooBig) = get.partition { Models.fits(it, ram) }
        for (tier in Models.tiers + "") {
            val list = fit.filter { it.tier == tier }
            if (list.isEmpty()) continue
            val box = u.section(modelsBox, tier.ifEmpty { "Added by you" })
            list.forEachIndexed { i, m -> box.addView(modelRow(m, i)) }
        }
        if (tooBig.isNotEmpty()) {
            val box = u.section(modelsBox, "Needs a phone with more RAM")
            tooBig.forEachIndexed { i, m -> box.addView(modelRow(m, i)) }
        }
    }

    private fun modelRow(m: Model, i: Int): View {
        val row = u.hbox().apply { setPadding(0, if (i == 0) 0 else u.dp(16), 0, 0) }
        val t = u.vbox()
        val selected = prefs.modelId == m.id
        val ready = Models.isReady(this, m)
        val title = android.text.SpannableString((if (selected && ready) "●  " else "") + m.name)
        if (selected && ready) title.setSpan(android.text.style.ForegroundColorSpan(Ui.GREEN), 0, 1, 0)
        t.addView(u.text("", 16.5f, bold = selected && ready).apply { text = title })
        if (!ready && Models.bestFor(Models.phoneRamGb())?.id == m.id)
            t.addView(u.text("Best for this phone", 12f, Ui.GREEN, bold = true).apply { setPadding(0, u.dp(2), 0, u.dp(2)) })
        val dl = Models.state(this, m)
        val imp = Models.progress[m.id]
        val sizeMb = (if (m.bytes > 0) m.bytes else Models.sizeOnDisk(this, m)) / 1_048_576
        val size = if (sizeMb >= 1000) "%.1f GB".format(sizeMb / 1024.0) else "$sizeMb MB"
        val detail = when {
            dl != null && dl.status == android.app.DownloadManager.STATUS_PAUSED -> "Waiting for a connection…"
            dl != null && dl.total > 0 -> "Downloading ${dl.done * 100 / dl.total}%  (${dl.done / 1_048_576} of ${dl.total / 1_048_576} MB)"
            dl != null -> "Starting download…"
            imp != null -> "Copying… ${imp / 1_048_576} MB"
            Models.errors[m.id] != null -> Models.errors[m.id]!!
            else -> m.note + "\n" + listOf(if (sizeMb > 0) size else "", if (m.minRam > 0) "needs ${m.minRam} GB RAM" else "", m.speed).filter { it.isNotEmpty() }.joinToString(", ")
        }
        t.addView(u.text(detail, 12.5f, if (Models.errors[m.id] != null && dl == null) Ui.RED else Ui.SUB))
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val lp = LinearLayout.LayoutParams(-2, u.dp(36)).apply { leftMargin = u.dp(8) }
        when {
            dl != null -> row.addView(u.pill("Cancel", Ui.FILL2, 14f) { Models.cancel(this, m); modelsSig = "" }, lp)
            imp != null -> {}
            !ready -> row.addView(u.text("Download", 15f, Ui.BLUE, bold = true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(u.dp(12), u.dp(8), 0, u.dp(8)); setOnClickListener {
                val ram = Models.phoneRamGb()
                val go = { Models.download(this@MainActivity, m); modelsSig = ""; toast("Downloading ${m.name}. You can close the app.") }
                if (m.bytes / 1_048_576 > Models.freeSpaceMb(this@MainActivity)) toast("Not enough free space")
                else if (!Models.fits(m, ram)) AlertDialog.Builder(this@MainActivity).setTitle("${m.name} may not run here")
                    .setMessage("It needs a phone with about ${m.minRam} GB of RAM, and this one has $ram GB. Android may close the server while it loads.")
                    .setPositiveButton("Download anyway") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
                else go()
            } })
            selected -> row.addView(u.pill("Test speed", Ui.FILL2, 14f) { speedTest(m) }, lp)
            else -> {
                row.addView(u.pill("Use", Ui.BLUE, 14f) {
                    prefs.modelId = m.id; modelsSig = ""
                    if (prefs.wantRunning) { ServerService.start(this); toast("Switching to ${m.name}") } else toast("${m.name} chosen")
                }, lp)
            }
        }
        if (ready && !selected) row.setOnLongClickListener { confirmDelete(m); true }
        return row
    }

    /** Measures this phone with the loaded model, through the running server, and offers the result to share. */
    private fun speedTest(m: Model) {
        if (!ServerService.alive || !ServerService.ready) { toast("Turn the server on first"); return }
        val dlg = AlertDialog.Builder(this).setTitle("Testing ${m.name}…").setMessage("Reading a long prompt, then writing 128 tokens. This takes a few seconds to a minute.")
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
            ui.post {
                dlg.dismiss()
                res.onSuccess { (pn, pp, tg) ->
                    val soc = if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else android.os.Build.HARDWARE
                    val line = "TokenCast ${packageManager.getPackageInfo(packageName, 0).versionName}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} ($soc, ${Models.phoneRamGb()} GB), ${m.name}: " +
                        "writes %.1f tok/s, reads %.0f tok/s".format(tg, pp)
                    AlertDialog.Builder(this).setTitle("%.1f tokens/s".format(tg))
                        .setMessage("Writing: %.1f tokens per second\nReading the prompt: %.0f tokens per second ($pn tokens)\n\n%s".format(tg, pp, line))
                        .setPositiveButton("Copy result") { _, _ ->
                            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("TokenCast speed", line))
                            toast("Copied. Share it in a GitHub issue or the comments.")
                        }.setNegativeButton("Close", null).show()
                }.onFailure { toast("Speed test failed: ${it.message}") }
            }
        }.start()
    }

    private fun confirmDelete(m: Model) {
        AlertDialog.Builder(this).setTitle("Delete ${m.name}?")
            .setMessage("Frees ${Models.sizeOnDisk(this, m) / 1_048_576} MB. You can download it again later.")
            .setPositiveButton("Delete") { _, _ -> Models.remove(this, m); modelsSig = ""; toast("${m.name} deleted") }
            .setNegativeButton("Cancel", null).show()
    }
}

/** Sets text only when it changed: a TextView relayouts on every setText, and a relayout every second shows up as a hitch in the orb. */
private fun TextView.put(v: CharSequence) { if (text.toString() != v.toString()) text = v }
