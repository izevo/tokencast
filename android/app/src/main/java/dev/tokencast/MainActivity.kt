package dev.tokencast

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

const val INSTALL_CASTCODE = "curl -fsSL https://github.com/izevo/castcode/releases/latest/download/install.sh | sh"

/** One sample of phone and server state, taken off the UI thread every second. */
class Snap(val slots: Pair<Boolean, Long>?, val at: Long, val rss: Long?, val mem: Pair<Long, Long>?,
           val temp: Double?, val heat: String, val batt: Device.Battery?)

/** Five tabs: Home (the Core), Router, Chat, Models, Settings. Plain Views, built in code. */
class MainActivity : Activity() {

    companion object {
        /**
         * Desk mode has dimmed the screen (plugged in, untouched for a minute). Views with an animation loop (the orb,
         * EdgeGlow, the mesh) should stop posting frames while this is true; the server runs on at full speed and the
         * GPU heat would only slow it down. When it turns false again every view in the window is invalidated once,
         * so a loop that stopped restarts from its next onDraw.
         */
        @Volatile var dimmed = false; private set
        /** The activity is started (on screen, possibly under a dialog). False once it is stopped. */
        @Volatile var visible = false; private set
        /** Animation loops should be paused: dimmed, or nothing of the app is on screen. */
        val calm: Boolean get() = dimmed || !visible
    }

    lateinit var u: Ui
    lateinit var prefs: Prefs
    val ui = Handler(Looper.getMainLooper())
    val io = Executors.newSingleThreadExecutor()

    private lateinit var statusText: TextView
    private lateinit var newChat: TextView
    private val pages = mutableListOf<View>()
    private val tabButtons = mutableListOf<TextView>()
    private val tabIcons = mutableListOf<ImageView>()
    var tab = 0; private set
    private lateinit var navTitle: TextView
    private lateinit var navLine: View
    private val bigTitles = mutableListOf<View?>()
    private lateinit var routerDot: View
    private lateinit var routerBlink: View
    private var lastHitAt = 0L

    lateinit var home: HomePage
    private lateinit var models: ModelsPage
    private lateinit var settings: SettingsPage
    private lateinit var chat: ChatView
    private lateinit var router: RouterView

    private var lastN = -1L
    private var lastT = 0L
    var liveTps = 0.0; private set
    var plugged = false; private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        u = Ui(this); prefs = Prefs(this); prefs.tuneForThisPhone()
        Motion.init(this)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        // First run asks for notifications from its own sheet; existing installs keep the old launch prompt
        // (after the welcome page, if that is showing).
        if (prefs.welcomeDone) launchPermission()
        setContentView(build())
        if (!prefs.welcomeDone) showWelcome()
        Hub.flush(this)
        fetchHub()
        KeepAliveJob.schedule(this)
        ServerService.ensure(this)
        checkUpdates(false)
        val cur = Updater.current(this)
        if (prefs.lastVersion.isNotEmpty() && prefs.lastVersion != cur) home.showUpdated(cur)
        prefs.lastVersion = cur
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    private fun launchPermission() {
        if (prefs.firstRunDone && Build.VERSION.SDK_INT >= 33 && !Device.notificationsOn(this))
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    // ---------- welcome page and hub ----------

    /** The welcome page is over Home (first start only). Home's own prompts wait until it lifts. */
    var welcomeOpen = false; private set

    private fun showWelcome() {
        welcomeOpen = true
        rootFrame.addView(WelcomePage(this) {
            welcomeOpen = false
            revealHome()
            launchPermission()
            home.afterWelcome()
        }, FrameLayout.LayoutParams(-1, -1))
    }

    /** Remote config (announcement, latest version), at most every 6 hours; failures are silent. */
    private fun fetchHub() {
        Hub.refreshConfig(this) {
            ui.post {
                if (isDestroyed) return@post
                home.renderAnnouncement()
                // Only a hint to look sooner: the release itself still comes from GitHub, checksummed, as always.
                val v = Hub.latestVersion(this)
                if (v != null && Updater.available == null && Updater.newer(v, Updater.current(this))) checkUpdates(true)
            }
        }
    }

    val debuggable get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** adb hooks: --ei tab <n>, --ez connect true; debug builds only: --es download <id>, --ez fakeUpdate true.
     *  MainActivity is exported (launcher, pairing links), so anything that costs the user (a multi-GB download) is debug-only. */
    private fun handleIntent(i: Intent?) {
        if (debuggable) i?.getStringExtra("download")?.let { id -> Models.byId(this, id)?.let { Models.download(this, it) } }
        if (i?.hasExtra("tab") == true) showTab(i.getIntExtra("tab", 0))
        if (i?.getBooleanExtra("connect", false) == true) ui.postDelayed({ ConnectSheet.show(this) }, 400)
        if (debuggable && i?.getBooleanExtra("fakeUpdate", false) == true)
            home.fakeRelease = Updater.Release("0.7.0", "TokenCast 0.7.0", "", 14_200_000)
        val d = i?.data ?: return
        // tokencast://oauth/openrouter: only while a sign-in started here is pending (under 10 minutes); else ignored.
        if (OpenRouterAuth.isCallback(d)) {
            val cb = OpenRouterAuth.take(this, d) ?: return
            showTab(1); ui.postDelayed({ router.openRouterReturn(cb) }, 300)
            return
        }
        Pairing.parse(d.toString())?.let { showTab(0); pairWith(it) }
    }

    override fun onStart() { super.onStart(); markVisible(true) }
    override fun onStop() { markVisible(false); super.onStop() }
    override fun onResume() { super.onResume(); tick(); Updater.resume(this); if (::home.isInitialized) fetchHub() }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tickR) }

    private fun markVisible(v: Boolean) {
        val was = calm
        visible = v
        calmChanged(was)
    }

    /** When animation may run again, invalidate every view once so stopped loops pick up from their next frame. */
    private fun calmChanged(was: Boolean) {
        if (calm) { if (::glow.isInitialized) glow.intensity(0f); return }
        if (!was) return
        fun walk(v: View) { v.invalidate(); if (v is android.view.ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k)) }
        window?.decorView?.let { walk(it) }
    }

    private var lastTouch = System.currentTimeMillis()
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouch = System.currentTimeMillis(); if (dimmed) deskMode(plugged)
        return super.dispatchTouchEvent(ev)
    }
    /** Plugged in: keep the screen on so the phone never locks or dozes; after a minute untouched, drop the brightness
     *  to the minimum (the server keeps full speed, the screen just stops using power and wearing the OLED). */
    fun deskMode(isPlugged: Boolean) {
        plugged = isPlugged
        val on = isPlugged && prefs.awakeWhenPlugged
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dim = on && System.currentTimeMillis() - lastTouch > 60_000
        if (dim != dimmed) {
            val was = calm
            dimmed = dim
            window.attributes = window.attributes.apply { screenBrightness = if (dim) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            calmChanged(was)
        }
    }

    @Deprecated("Activity API") override fun onBackPressed() { if (tab != 0) showTab(0) else moveTaskToBack(true) }

    // ================= layout =================

    private lateinit var glow: EdgeGlow
    private lateinit var scrim: View
    private lateinit var pill: View
    private val pillSpring by lazy { Spring(0f, Motion.SNAPPY) { pill.translationX = it } }

    private lateinit var rootFrame: FrameLayout

    private fun build(): View {
        val frame = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        rootFrame = frame
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))

        // Compact nav bar: the small centred title fades in once the large title scrolls away (iOS).
        val nav = FrameLayout(this).apply { setPadding(u.dp(16), u.dp(2), u.dp(16), u.dp(2)) }
        navTitle = u.t("", Type.HEADLINE).apply { gravity = Gravity.CENTER; alpha = 0f }
        nav.addView(navTitle, FrameLayout.LayoutParams(-1, u.dp(40), Gravity.CENTER))
        navTitle.setOnClickListener { if (tab == 2) chat.pickSource(navTitle) }
        val right = u.hbox()
        statusText = u.t("", Type.FOOTNOTE, Ui.SUB).apply { compoundDrawablePadding = u.dp(6) }
        right.addView(statusText)
        newChat = u.t("New chat", Type.BODY, Ui.BLUE).apply { setPadding(u.dp(12), u.dp(6), 0, u.dp(6)); setOnClickListener { Motion.tick(this); chat.newChat() } }
        right.addView(newChat)
        nav.addView(right, FrameLayout.LayoutParams(-2, u.dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(nav)
        navLine = View(this).apply { setBackgroundColor(Ui.alpha(Color.WHITE, 0.12f)); alpha = 0f }
        root.addView(navLine, LinearLayout.LayoutParams(-1, u.hair()))

        val content = FrameLayout(this)
        home = HomePage(this)
        models = ModelsPage(this)
        settings = SettingsPage(this)
        chat = ChatView(this, u, prefs)
        router = RouterView(this, u, prefs, ::baseUrl, ::copy) { showTab(it) }
        val homeCol = home.build(page())
        pages += scroll(homeCol, null, home.wordmarkRow)
        pages += scroll(router.page(page()), "Router")
        pages += chat.view; bigTitles += null
        pages += scroll(models.build(page()), "Models")
        pages += scroll(settings.build(page()), "Settings")
        pages.forEach { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        // Floating glass tab bar: CARD at 92%, a 0.5dp hairline, a FILL2 pill that springs to the selected tab.
        val barWrap = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(Ui.alpha(Ui.CARD, 0.92f)); cornerRadius = u.dp(32).toFloat(); setStroke(u.hair(), Ui.alpha(Color.WHITE, 0.12f)) }
            elevation = u.dp(12).toFloat(); setPadding(u.dp(4), u.dp(4), u.dp(4), u.dp(4))
        }
        pill = View(this).apply { background = GradientDrawable().apply { setColor(Ui.FILL2); cornerRadius = u.dp(28).toFloat() } }
        barWrap.addView(pill, FrameLayout.LayoutParams(0, -1))
        val bar = LinearLayout(this)
        barWrap.addView(bar, FrameLayout.LayoutParams(-1, u.dp(56)))
        val icons = listOf(R.drawable.tab_server, R.drawable.tab_router, R.drawable.tab_chat, R.drawable.tab_models, R.drawable.tab_settings)
        listOf("Home", "Router", "Chat", "Models", "Settings").forEachIndexed { i, name ->
            val cell = FrameLayout(this)
            val col = u.vbox().apply { gravity = Gravity.CENTER }
            val ic = ImageView(this).apply { setImageResource(icons[i]) }
            val t = u.t(name, Type.CAPTION, Ui.SUB).apply { textSize = 10.5f; typeface = Fonts.inter(500); gravity = Gravity.CENTER; setPadding(0, u.dp(2), 0, 0) }
            col.addView(ic, LinearLayout.LayoutParams(u.dp(24), u.dp(24)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(t)
            cell.addView(col, FrameLayout.LayoutParams(-1, -1))
            if (i == 1) {
                routerDot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.ORANGE) }; visibility = View.GONE }
                routerBlink = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.EMERALD) }; alpha = 0f }
                val lp = { FrameLayout.LayoutParams(u.dp(6), u.dp(6), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = u.dp(7); leftMargin = u.dp(16) } }
                cell.addView(routerDot, lp()); cell.addView(routerBlink, lp())
            }
            cell.setOnClickListener { if (tab != i) { Motion.tick(cell); Motion.bounce(ic) }; showTab(i) }
            cell.contentDescription = name
            tabButtons += t; tabIcons += ic
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
        }
        // Content fades to black beneath the floating bar instead of showing through around it.
        scrim = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.parseColor("#B3000000"), Color.BLACK, Color.BLACK)).apply {
                if (Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(Color.TRANSPARENT, Color.parseColor("#B3000000"), Color.BLACK, Color.BLACK), floatArrayOf(0f, 0.2f, 0.36f, 1f))
            }
        }
        frame.addView(scrim, FrameLayout.LayoutParams(-1, u.dp(140), Gravity.BOTTOM))
        frame.addView(barWrap, FrameLayout.LayoutParams(-1, u.dp(64), Gravity.BOTTOM).apply { setMargins(u.dp(16), 0, u.dp(16), u.dp(12)) })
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
        if (prefs.welcomeDone) revealHome()
        return frame
    }

    private fun revealHome() {
        (pages[0] as ScrollView).getChildAt(0).let { col -> (col as LinearLayout).let { for (i in 0 until it.childCount) Motion.reveal(it.getChildAt(i), 60L + i * 30L) } }
    }

    /** A page with an iOS large title that hands over to the nav bar title as you scroll. */
    private fun scroll(v: LinearLayout, title: String?, header: View? = null): ScrollView {
        val big: View = header ?: u.t(title ?: "", Type.LARGE_TITLE).apply { setPadding(0, u.dp(2), 0, u.dp(8)) }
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

    private fun page() = u.vbox().apply { setPadding(u.dp(Ui.MARGIN), 0, u.dp(Ui.MARGIN), u.dp(112)) }

    fun showTab(i: Int) {
        val prev = tab
        tab = i.coerceIn(0, pages.size - 1)
        if (prev != tab) {
            val out = pages[prev]
            out.animate().cancel()
            out.animate().alpha(0f).setDuration(if (Motion.reduced) 0 else 120).withEndAction { if (pages[tab] !== out) { out.visibility = View.GONE; out.alpha = 1f } }.start()
            val v = pages[tab]; val dir = if (tab > prev) 1 else -1
            v.visibility = View.VISIBLE; v.bringToFront()
            v.alpha = 0f; v.translationX = dir * u.dp(12).toFloat()
            Spring(0f, Motion.STANDARD) { p -> v.alpha = p.coerceIn(0f, 1f); v.translationX = (1 - p) * dir * u.dp(12) }.to(1f)
        } else pages.forEachIndexed { j, v -> v.visibility = if (j == tab) View.VISIBLE else View.GONE }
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
        if (tab == 3) models.refresh(force = true)
        if (tab == 4) settings.refresh()
    }

    // ================= actions shared by the pages =================

    /** One tap on the Core: router first (instant), then the local model; never blocked on a download. */
    fun startServer() {
        val m = Models.byId(this, prefs.modelId)
        if (m != null && !Models.isReady(this, m) && Models.state(this, m) == null) Models.download(this, m)
        ServerService.start(this)
        if (!prefs.firstRunDone) ui.postDelayed({ home.firstRunSheet() }, 700)
        ui.removeCallbacks(tickR); ui.postDelayed(tickR, 250)
    }

    fun stopServer() {
        ServerService.stop(this)
        ui.removeCallbacks(tickR); ui.postDelayed(tickR, 250)
    }

    fun applyNow() {
        if (prefs.wantRunning) { ServerService.start(this); toast("Restarting with new settings") }
        else toast("Saved. Used the next time you turn the server on.")
    }

    fun baseUrl(): String {
        val host = if (prefs.lan) Device.wifiIp() ?: "connect-to-wifi" else "127.0.0.1"
        return "http://$host:${Prefs.PORT}/v1"
    }

    fun openCodeConfig(): String {
        val viaRouter = Router.active(this).isNotEmpty()
        val m = Models.byId(this, prefs.modelId)
        val id = if (viaRouter) Router.AUTO else m?.id ?: "model"
        val name = if (viaRouter) "TokenCast router" else "${m?.name ?: id} on my phone"
        val context = if (viaRouter) 65536 else prefs.ctx / prefs.parallel.coerceAtLeast(1)
        return """
{
  "${'$'}schema": "https://opencode.ai/config.json",
  "provider": {
    "tokencast": {
      "npm": "@ai-sdk/openai-compatible",
      "name": "TokenCast (phone)",
      "options": { "baseURL": "${baseUrl()}", "apiKey": "${prefs.apiKey}" },
      "models": { "$id": { "name": "$name", "tool_call": true, "limit": { "context": $context, "output": 2048 } } }
    }
  },
  "model": "tokencast/$id"
}""".trimIndent()
    }

    fun copy(what: String, s: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, s))
        window.decorView.let { Motion.confirm(it) }
        toast("$what copied")
    }

    fun openUrl(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    fun askBatteryExemption() {
        if (Device.batteryUnrestricted(this)) { toast("Already unrestricted"); return }
        runCatching {
            @Suppress("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    fun openAppInfo() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")))

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    fun confirmNewKey(then: (() -> Unit)? = null) {
        val paired = prefs.castBridge.isNotEmpty() || prefs.castName.isNotEmpty()
        val msg = "Apps using the old key will stop working until you paste the new one." +
            if (paired) "\n\nCastCode on ${prefs.castName.ifEmpty { "your computer" }} is disconnected too, including its internet bridge. Pair again to reconnect it." else ""
        AlertDialog.Builder(this).setTitle("Make a new key?")
            .setMessage(msg)
            .setPositiveButton("Make new key") { _, _ -> revokeAccess(); applyNow(); then?.invoke() }
            .setNegativeButton("Cancel", null).show()
    }

    /**
     * A new key locks everyone out, the bridge included: the bridge adds the phone's current key to each job itself,
     * so a paired (or forged) bridge would otherwise keep full access. Its secret is dropped and its workers and any
     * job in flight are cut; pairing again gets a new secret from CastCode. The computer's own sign-in (castWeb) stays,
     * so the phone can still open CastCode.
     */
    private fun revokeAccess() {
        Bridge.stop()
        prefs.castBridge = ""; prefs.castSecret = ""
        prefs.apiKey = Prefs.newKey()
    }

    // ---------- updates ----------

    private var lastCheck = 0L
    fun checkUpdates(force: Boolean, done: (() -> Unit)? = null) {
        lastCheck = System.currentTimeMillis()
        io.execute { Updater.check(this, force); ui.post { home.renderBanner(); done?.invoke() } }
    }

    private var autoTried = ""
    /**
     * "Update automatically": install once nothing has started or finished for 5 minutes, nothing is in flight now,
     * nobody is using the phone, it is on an unmetered network and Android lets TokenCast install without a detour
     * through Settings. Updater re-checks "nothing in flight" right before it commits and holds new requests off.
     */
    private fun maybeAutoInstall() {
        val r = Updater.available ?: return
        if (!prefs.autoUpdate || Updater.progress >= 0 || autoTried == r.version) return
        if (ServerService.busy || RouterServer.inflight.get() > 0 || AutoTune.running) return
        val lastReq = maxOf(Router.recent.peekFirst()?.at ?: 0L, ServerService.recentList().firstOrNull()?.at ?: 0L, RouterServer.lastActivity)
        val now = System.currentTimeMillis()
        if (now - lastReq < 5 * 60_000 || now - lastTouch < 5 * 60_000) return
        if (!packageManager.canRequestPackageInstalls() || !Updater.unmetered(this)) return
        autoTried = r.version
        Updater.install(this, r, auto = true)
    }

    // ---------- CastCode pairing ----------

    fun scanPairing() {
        com.google.zxing.integration.android.IntentIntegrator(this)
            .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
            .setPrompt("Scan the code that castcode pair shows").setBeepEnabled(false).setOrientationLocked(false)
            .initiateScan()
    }

    /**
     * A pairing link (scanned, or opened by any app or web page) never sends anything until the user agrees in a
     * dialog that names the computer's address. Wi-Fi serving is only turned on if the user ticks it there.
     */
    fun pairWith(o: Pairing.Offer) {
        val host = Pairing.hostOf(o.url)
        val remote = o.remote?.let { Pairing.hostOf(it) }
        val pad = u.dp(20)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, u.dp(8), pad, 0) }
        val where = if (Pairing.localPairUrl(o.url) && host.startsWith("127.0.0.1")) "over the USB cable" else "at $host"
        box.addView(TextView(this).apply {
            text = "\"${o.name}\" $where will get this phone's address and API key, and can then use its model" +
                (if (Router.active(this@MainActivity).isNotEmpty()) " and your free cloud providers" else "") + "." +
                (remote?.let { "\n\nIf Wi-Fi doesn't reach it, the phone tries its internet address $it." } ?: "") +
                "\n\nOnly continue if you just ran castcode pair on your own computer."
            setTextColor(Ui.SUB2); textSize = 15f
        })
        val lanBox = android.widget.CheckBox(this).apply {
            text = "Let devices on this Wi-Fi reach the phone"; setTextColor(Color.WHITE); isChecked = false
            setPadding(paddingLeft, u.dp(12), paddingRight, 0)
        }
        if (!prefs.lan) box.addView(lanBox)
        AlertDialog.Builder(this).setTitle("Pair with ${o.name}?")
            .setView(box)
            .setPositiveButton("Pair") { _, _ ->
                if (!prefs.lan && lanBox.isChecked) { prefs.lan = true; applyNow() }
                afterConsent(o)
            }
            .setNegativeButton("Cancel", null)
            .setCancelable(true).show()
    }

    private fun afterConsent(o: Pairing.Offer) {
        val ctxPer = prefs.ctx / prefs.parallel.coerceAtLeast(1)
        if (ctxPer >= 16384 || Router.active(this).isNotEmpty()) return sendPairing(o)
        AlertDialog.Builder(this).setTitle("Give CastCode more room?")
            .setMessage("A coding agent reads a lot of text at once. Each request has ${ctxPer / 1024}K tokens of context now; CastCode works best with 16K or more. Switch to one request at a time with 16K context?")
            .setPositiveButton("Switch") { _, _ -> prefs.ctx = 16384; prefs.parallel = 1; settings.refresh(); applyNow(); sendPairing(o) }
            .setNegativeButton("Keep as is") { _, _ -> sendPairing(o) }
            .setCancelable(false).show()
    }

    private fun sendPairing(o: Pairing.Offer) {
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
                    Motion.confirm(window.decorView); home.paired(); toast("Paired with ${it.name}")
                }.onFailure { Motion.reject(window.decorView); toast("Pairing failed: ${it.message ?: "could not reach ${o.name}"}") }
            }
        }
    }

    fun unpair() {
        prefs.castWeb = ""; prefs.castPass = ""; prefs.castName = ""; prefs.castBridge = ""; prefs.castSecret = ""; Bridge.stop()
    }

    // ---------- models: add from a link or a file ----------

    fun pickFile() {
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
        Models.import(this, uri, name) { err -> ui.post { models.refresh(force = true); toast(err?.let { "Import failed: $it" } ?: "$name is ready") } }
    }

    // ================= refresh =================

    /** True while a sample is being taken. A slow sample skips ticks instead of queueing them, so the screen never lags behind. */
    private val sampling = java.util.concurrent.atomic.AtomicBoolean(false)
    private val tickR = Runnable { tick() }
    private val tuneRe = Regex("tokencast: tune .*?: ([0-9.]+) tok/s")

    private fun tick() {
        ui.removeCallbacks(tickR)
        ui.postDelayed(tickR, 1000)
        if (!sampling.compareAndSet(false, true)) return
        val key = prefs.apiKey
        io.execute {
            try {
                val sl = if (ServerService.ready) Device.slots(key) else null
                ServerService.slotsBusy(sl?.first == true)
                val at = System.currentTimeMillis()
                Models.poll(this)
                val s = Snap(sl, at, Device.rssMb(ServerService.pid), Device.memMb(), Device.batteryTempC(this), Device.thermal(this), Device.battery(this))
                recordBestSpeed()
                if (System.currentTimeMillis() - lastCheck > 3600_000L) { lastCheck = System.currentTimeMillis(); Updater.check(this) }
                ui.post { render(s) }
            } finally { sampling.set(false) }
        }
    }

    /**
     * Keeps the best writing speed this phone has actually measured, per model: real requests served by the current
     * server process, and the auto-tune bench lines (attributed to the model named by the launch line above them).
     * best_tps / best_tps_model always describe the model in use, so Home's daily number follows the user's model.
     */
    private fun recordBestSpeed() {
        val cur = ServerService.modelId.ifEmpty { prefs.modelId }
        if (prefs.bestTps > 0f && prefs.bestTpsModel.isNotEmpty() && prefs.bestTpsFor(prefs.bestTpsModel) == 0f)
            prefs.setBestTpsFor(prefs.bestTpsModel, prefs.bestTps)   // carry over the single value older builds kept
        if (ServerService.modelId.isNotEmpty()) {
            val since = ServerService.startedAt
            val live = ServerService.recentList().filter { it.at >= since }.maxOfOrNull { it.genTps } ?: 0.0
            if (live > prefs.bestTpsFor(cur)) prefs.setBestTpsFor(cur, live.toFloat())
        }
        var model = ""
        ServerService.logText().lineSequence().forEach { l ->
            if (l.startsWith("$ llama-server")) model = launchModel.find(l)?.groupValues?.get(1) ?: ""
            else tuneRe.find(l)?.let { m -> val v = m.groupValues[1].toFloatOrNull() ?: 0f
                if (model.isNotEmpty() && v > prefs.bestTpsFor(model)) prefs.setBestTpsFor(model, v) }
        }
        val best = prefs.bestTpsFor(cur)
        if (prefs.bestTpsModel != cur || kotlin.math.abs(prefs.bestTps - best) > 0.01f) { prefs.bestTps = best; prefs.bestTpsModel = cur }
    }
    private val launchModel = Regex(" -a (\\S+)")

    private fun render(s: Snap) {
        val sv = ServerService
        // Live speed: tokens decoded since the last sample (metrics only update when a request ends).
        val generating = s.slots?.first == true
        if (generating) {
            val n = s.slots!!.second
            if (lastN in 0..n && s.at > lastT) {
                val live = (n - lastN) * 1000.0 / (s.at - lastT)
                if (live > 0) liveTps = if (liveTps <= 0) live else liveTps * 0.6 + live * 0.4
            }
            lastN = n; lastT = s.at
        } else { lastN = -1; liveTps = 0.0 }
        // The edge glow is a full-screen shader at refresh rate: off while dimmed (desk mode) or off screen.
        glow.intensity(if (generating && liveTps > 0 && !calm && !welcomeOpen) (0.45f + (liveTps / 40.0).toFloat() * 0.55f) else 0f)

        home.render(s, generating)
        val (label, dotColor) = when {
            !prefs.wantRunning -> "Off" to Ui.SUB
            generating -> "Writing" to Ui.EMERALD
            sv.ready || Router.active(this).isNotEmpty() -> "Serving" to Ui.EMERALD
            sv.status.startsWith("Download") -> "Needs a model" to Ui.ORANGE
            else -> "Starting" to Ui.ORANGE
        }
        statusText.put(label)
        if (statusText.tag != dotColor) {
            statusText.tag = dotColor
            statusText.setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor); setSize(u.dp(6), u.dp(6)) }, null, null, null)
        }
        // Router tab: orange dot when a provider needs attention; an emerald blink when a request lands elsewhere.
        val now = System.currentTimeMillis()
        val attention = Router.active(this).any { (Router.cooldown[it.id] ?: 0L) > now } ||
            Router.keyed(this).any { Router.urlChanged(this, it.id) }
        routerDot.visibility = if (attention) View.VISIBLE else View.GONE
        val hit = Router.recent.peekFirst()?.at ?: 0L
        if (hit > lastHitAt) {
            if (lastHitAt > 0 && tab != 1) { routerBlink.alpha = 1f; routerBlink.animate().alpha(0f).setStartDelay(300).setDuration(600).start() }
            // Landing haptic on the Router tab comes from MeshView when the last packet lands.
            lastHitAt = hit
        }
        if (tab == 1) router.refresh()
        deskMode(s.batt?.plugged == true)
        if (tab == 4) settings.refresh(s.batt)
        if (tab == 3) models.refresh()
        chat.onTick(sv.ready)
        maybeAutoInstall()
    }
}

/** Sets text only when it changed: a TextView relayouts on every setText, and a relayout every second shows up as a hitch in the orb. */
fun TextView.put(v: CharSequence) { if (text.toString() != v.toString()) text = v }

/** 1234 -> "1.2K", 2_700_000 -> "2.7M", 3.9e9 -> "3.9B". */
fun compactTokens(n: Long): String = when {
    n >= 1_000_000_000 -> trimZero("%.1f".format(n / 1e9)) + "B"
    n >= 1_000_000 -> trimZero("%.1f".format(n / 1e6)) + "M"
    n >= 10_000 -> "%.0f".format(n / 1e3) + "K"
    n >= 1_000 -> trimZero("%.1f".format(n / 1e3)) + "K"
    else -> n.toString()
}
private fun trimZero(s: String) = if (s.endsWith(".0")) s.dropLast(2) else s
