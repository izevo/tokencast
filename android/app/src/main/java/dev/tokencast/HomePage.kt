package dev.tokencast

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Home: the Core is the one control; everything else on the page reports on it.
 * Wordmark + path chip, update banner, the Core, its state line, the daily free-token hero,
 * the forged status plate (left today), four control tiles, then Speed / This phone / Recent.
 */
class HomePage(private val a: MainActivity) {
    private val u = a.u
    private val prefs = a.prefs

    lateinit var wordmarkRow: LinearLayout; private set
    private lateinit var chip: TextView
    private lateinit var chipIcon: ImageView
    private lateinit var updatedLine: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerTitle: TextView
    private lateinit var bannerSub: TextView
    private lateinit var bannerBtn: TextView
    lateinit var core: CoreView; private set
    private lateinit var stateLine: TextView
    private lateinit var stepLine: TextView
    private lateinit var hero: RollingText
    private lateinit var heroPrefix: TextView
    private lateinit var heroCaption: TextView
    private lateinit var sourceRow: LinearLayout
    private lateinit var sourceLogo: ImageView
    private lateinit var sourceText: TextView
    private lateinit var plateLabel: TextView
    private lateinit var plateValue: TextView
    private lateinit var quota: HomeQuotaBar
    private lateinit var plateNote: TextView
    private lateinit var callout: TextView
    private lateinit var tPair: Tile
    private lateinit var tCopy: Tile
    private lateinit var tNet: Tile
    private lateinit var tPhone: Tile
    private lateinit var graph: SpeedGraph
    private lateinit var tiles: Map<String, RollingText>
    private lateinit var recent: Ui.Group
    private lateinit var odometer: RollingText
    private var recentSig = ""
    private var hint: String? = null
    private var heroTarget = -1L
    private var lastHitSeen = 0L
    private var pairedUntil = 0L
    private var copiedUntil = 0L
    /** Debug builds only (adb --ez fakeUpdate true): shows the banner without a real release. */
    var fakeRelease: Updater.Release? = null
        set(v) { field = v; renderBanner() }

    fun build(col: LinearLayout): LinearLayout {
        // Engraved wordmark left, path chip right (opens the Connect sheet). Acts as this page's large title.
        wordmarkRow = u.hbox().apply { setPadding(0, u.dp(6), 0, u.dp(4)) }
        wordmarkRow.addView(u.t("TokenCast", Type.ENGRAVED, Ui.STEEL_HI).apply { textSize = 13f; letterSpacing = 0.18f }, LinearLayout.LayoutParams(0, -2, 1f))
        val chipBox = u.hbox().apply {
            background = u.round(Ui.FILL, u.dp(15)); setPadding(u.dp(10), 0, u.dp(8), 0)
            setOnClickListener { Motion.tick(this); ConnectSheet.show(a) }
            Motion.pressable(this)
        }
        chipIcon = ImageView(a).apply { imageTintList = ColorStateList.valueOf(Ui.EMERALD) }
        chipBox.addView(chipIcon, LinearLayout.LayoutParams(u.dp(14), u.dp(14)).apply { rightMargin = u.dp(6) })
        chip = u.t("", Type.FOOTNOTE).apply { typeface = Fonts.inter(500) }
        chipBox.addView(chip)
        chipBox.addView(ImageView(a).apply { setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(Ui.SUB) },
            LinearLayout.LayoutParams(u.dp(6), u.dp(10)).apply { leftMargin = u.dp(6) })
        wordmarkRow.addView(chipBox, LinearLayout.LayoutParams(-2, u.dp(30)))

        // Hub announcement: a slim card at the very top of the content (under the wordmark). Hidden when there is none.
        annCard = u.hbox().apply {
            background = u.round(Ui.CARD, u.dp(Ui.R_GROUP)); gravity = Gravity.TOP
            setPadding(u.dp(14), u.dp(12), 0, u.dp(12)); visibility = View.GONE
        }
        col.addView(annCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(8) })

        updatedLine = u.t("", Type.FOOTNOTE, Ui.EMERALD).apply { visibility = View.GONE }
        col.addView(updatedLine)

        // Update banner: a forged plate that slides down when a release is ready.
        banner = u.hbox().apply {
            val p = PlateDrawable(a); background = p; outlineProvider = p.outlineProvider(); clipToOutline = true
            setPadding(u.dp(14), u.dp(8), u.dp(12), u.dp(8)); visibility = View.GONE; minimumHeight = u.dp(56)
        }
        banner.addView(ImageView(a).apply { setImageResource(R.drawable.ic_update); imageTintList = ColorStateList.valueOf(Ui.BLUE) },
            LinearLayout.LayoutParams(u.dp(22), u.dp(22)).apply { rightMargin = u.dp(12) })
        val bcol = u.vbox()
        bannerTitle = u.t("", Type.SUBHEAD).apply { typeface = Fonts.inter(600) }
        bannerSub = u.t("What's new", Type.FOOTNOTE, Ui.BLUE).apply { setOnClickListener { Motion.tick(this); whatsNew() } }
        bcol.addView(bannerTitle); bcol.addView(bannerSub)
        banner.addView(bcol, LinearLayout.LayoutParams(0, -2, 1f))
        bannerBtn = u.capsule("Update") { startUpdate() }
        banner.addView(bannerBtn, LinearLayout.LayoutParams(-2, u.dp(30)))
        col.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(8) })

        core = CoreView(a)
        core.onStart = { hint = null; a.startServer() }
        core.onStop = { a.stopServer(); stateLine.put("Off") }
        core.onHint = { h -> hint = h; renderStateText() }
        core.onA11yStop = {
            android.app.AlertDialog.Builder(a).setTitle("Stop the server?").setMessage("Apps using this phone stop getting answers until you start it again.")
                .setPositiveButton("Stop") { _, _ -> a.stopServer() }.setNegativeButton("Cancel", null).show()
        }
        col.addView(core, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(4) })

        stateLine = u.t("Off", Type.HEADLINE, tnum = true).apply { gravity = Gravity.CENTER }
        col.addView(stateLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(2) })
        stepLine = u.t("", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(2), 0, 0) }
        col.addView(stepLine, LinearLayout.LayoutParams(-1, -2))

        // The hero: free tokens a day, cloud tiers plus this phone's measured capacity, as one number. It is a
        // capacity ("up to"), not a promise: the phone part assumes it writes all day at its measured speed.
        heroPrefix = u.t("up to", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setOnClickListener { Motion.tick(this); explainer() } }
        col.addView(heroPrefix, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(18) })
        hero = RollingText(a, Type.HERO.size, Color.WHITE, w = 300, tracking = Type.HERO.tracking * Type.HERO.size).apply {
            text = "0"; contentDescription = "up to 0 free tokens a day"; setOnClickListener { Motion.tick(this); explainer() }
        }
        col.addView(hero, LinearLayout.LayoutParams(-1, -2))
        heroCaption = u.t("free tokens a day", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setOnClickListener { Motion.tick(this); explainer() } }
        col.addView(heroCaption, LinearLayout.LayoutParams(-1, -2))
        sourceRow = u.hbox().apply { gravity = Gravity.CENTER; setPadding(0, u.dp(6), 0, 0); visibility = View.GONE }
        sourceLogo = ImageView(a)
        sourceRow.addView(sourceLogo, LinearLayout.LayoutParams(u.dp(14), u.dp(14)).apply { rightMargin = u.dp(6) })
        sourceText = u.t("", Type.FOOTNOTE, Ui.SUB2, tnum = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        sourceRow.addView(sourceText)
        col.addView(sourceRow, LinearLayout.LayoutParams(-1, -2))

        // Status plate: forged, chamfered top-right. Left today, quota bar in provider colours. Tap -> Router.
        val plate = u.plate(chamfer = true, pad = 16).apply {
            isClickable = true; setOnClickListener { Motion.tick(this); a.showTab(1) }
            Motion.pressable(this, 0.98f)
        }
        val prow = u.hbox()
        plateLabel = u.t("Left today", Type.ENGRAVED)
        prow.addView(plateLabel, LinearLayout.LayoutParams(0, -2, 1f))
        plateValue = u.t("", Type.HEADLINE, tnum = true)
        prow.addView(plateValue)
        prow.addView(ImageView(a).apply { setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(Ui.STEEL) },
            LinearLayout.LayoutParams(u.dp(7), u.dp(12)).apply { leftMargin = u.dp(8) })
        plate.addView(prow)
        quota = HomeQuotaBar(a)
        plate.addView(quota, LinearLayout.LayoutParams(-1, u.dp(6)).apply { topMargin = u.dp(12) })
        plateNote = u.t("", Type.FOOTNOTE, Ui.EMERALD).apply { visibility = View.GONE; setPadding(0, u.dp(10), 0, 0) }
        plate.addView(plateNote)
        col.addView(plate, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(22) })
        callout = u.t("", Type.FOOTNOTE, Ui.BLUE).apply {
            visibility = View.GONE; setPadding(u.dp(16), u.dp(10), u.dp(16), 0)
            setOnClickListener { Motion.tick(this); visibility = View.GONE; a.showTab(1) }
        }
        col.addView(callout)

        // Control tiles, Control Center style: tap acts, long-press opens the detail.
        val trow = LinearLayout(a)
        tPair = Tile(a, u, R.drawable.ic_tile_pair, "Pair")
        tCopy = Tile(a, u, R.drawable.ic_tile_copy, "Copy address")
        tNet = Tile(a, u, R.drawable.ic_tile_internet, "Internet")
        tPhone = Tile(a, u, R.drawable.ic_tile_phone, "Phone only")
        listOf(tPair, tCopy, tNet, tPhone).forEachIndexed { i, t ->
            trow.addView(t, LinearLayout.LayoutParams(0, u.dp(84), 1f).apply { if (i > 0) leftMargin = u.dp(8) })
        }
        tPair.setOnClickListener { Motion.tick(it); a.scanPairing() }
        tPair.setOnLongClickListener { ConnectSheet.show(a); true }
        tCopy.setOnClickListener { a.copy("Address", a.baseUrl()); copiedUntil = System.currentTimeMillis() + 1500; renderTiles() }
        tCopy.setOnLongClickListener { copyMenu(); true }
        tNet.setOnClickListener { Motion.tick(it); toggleInternet() }
        TunnelWatch.add(tunnelWatch)
        tNet.setOnLongClickListener { ConnectSheet.show(a); true }
        tPhone.setOnClickListener { Motion.tick(it); Router.setCloudOn(a, !Router.cloudOn(a)); renderTiles(); renderNumbers() }
        tPhone.setOnLongClickListener { a.showTab(1); true }
        col.addView(trow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(16) })

        val speed = u.group(col, "Speed", "Measured in the app on a Snapdragon 888: Qwen3 0.6B Turbo writes 52 tok/s for one request, 93 tok/s total with 4 at once.")
        graph = SpeedGraph(a).apply { accent = Ui.EMERALD }
        speed.add(FrameLayout(a).apply { setPadding(u.dp(16), u.dp(12), u.dp(16), u.dp(12)); addView(graph) })
        val phone = u.group(col, "This phone")
        val tbox = u.vbox().apply { setPadding(u.dp(8), u.dp(12), u.dp(8), u.dp(12)) }
        tiles = u.rollTiles(tbox, listOf("ram" to "server RAM", "free" to "free RAM", "heat" to "battery temp", "batt" to "battery"))
        phone.add(tbox)
        recent = u.group(col, "Recent")
        odometer = RollingText(a, Type.FOOTNOTE.size, Ui.SUB, w = 400).apply { gravityCenter = false; text = "" }
        col.addView(odometer, LinearLayout.LayoutParams(-1, -2).apply { setMargins(u.dp(16), u.dp(8), u.dp(16), 0) })

        RouterEvents.add(events)
        renderChip(); renderBanner(); renderNumbers(countUp = true); renderAnnouncement()
        if (!prefs.firstRunDone) core.glint = true
        // No-key providers stay off until the user has seen what they are (once, on first open after install or update).
        if (prefs.welcomeDone) a.ui.postDelayed({ CloudNotice.maybeShow(a) { renderNumbers(); renderTiles() } }, 600)
        return col
    }

    /** The welcome page lifted: now the one-time notices may show. */
    fun afterWelcome() { a.ui.postDelayed({ CloudNotice.maybeShow(a) { renderNumbers(); renderTiles() } }, 700) }

    // ================= hub announcement =================

    private lateinit var annCard: LinearLayout
    private var annShown: String? = null

    /** Shows the hub's announcement (cached config), or hides the card. Called on build and when a new config lands. */
    fun renderAnnouncement() {
        val an = Hub.announcement(a)
        if (an == null) { annCard.visibility = View.GONE; annShown = null; return }
        val sig = "${an.id}|${an.title}|${an.body}|${an.url}"
        if (sig == annShown) return
        val first = annShown == null
        annShown = sig
        annCard.removeAllViews()
        val col = u.vbox()
        if (an.title.isNotEmpty()) col.addView(u.t(an.title, Type.SUBHEAD).apply { typeface = Fonts.inter(600) })
        if (an.body.isNotEmpty()) col.addView(u.t(an.body, Type.FOOTNOTE, Ui.SUB2).apply { setPadding(0, if (an.title.isNotEmpty()) u.dp(2) else 0, 0, 0) })
        an.url?.let { link ->
            col.addView(u.t("Open", Type.FOOTNOTE, Ui.BLUE).apply {
                typeface = Fonts.inter(600); setPadding(0, u.dp(8), u.dp(12), u.dp(2))
                setOnClickListener { Motion.tick(this); if (Hub.safeLink(link)) a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)).addCategory(android.content.Intent.CATEGORY_BROWSABLE)) }
            })
        }
        annCard.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        annCard.addView(u.t("✕", Type.FOOTNOTE, Ui.SUB).apply {
            gravity = Gravity.CENTER; contentDescription = "Close"
            setOnClickListener {
                Motion.tick(this); Hub.dismiss(a, an.id)
                annCard.animate().alpha(0f).setDuration(180).withEndAction { annCard.visibility = View.GONE; annCard.alpha = 1f; annShown = null }.start()
            }
        }, LinearLayout.LayoutParams(u.dp(44), u.dp(32)).apply { topMargin = -u.dp(6) })
        annCard.visibility = View.VISIBLE
        if (first) Motion.reveal(annCard)
    }

    // ================= render =================

    fun render(s: Snap, generating: Boolean) {
        val sv = ServerService
        val on = prefs.wantRunning
        val routerUp = Router.active(a).isNotEmpty()
        val m = Models.byId(a, sv.modelId.ifEmpty { prefs.modelId })
        val dl = m?.let { Models.state(a, it) }
        val upd = Updater.progress
        val state = when {
            !on -> CoreView.State.OFF
            sv.lastProblem.isNotEmpty() && !sv.ready && !routerUp -> CoreView.State.PROBLEM
            generating -> CoreView.State.WRITING
            sv.ready || (routerUp && sv.status.startsWith("Download")) -> CoreView.State.READY
            else -> CoreView.State.STARTING
        }
        val progress: Float? = when {
            upd >= 0 -> upd / 100f
            dl != null && dl.total > 0 -> dl.done.toFloat() / dl.total
            state == CoreView.State.STARTING -> null
            else -> null
        }
        // A cloud provider streaming lights the plasma too (visual energy only; no number is shown for it).
        val cloud = state == CoreView.State.READY && cloudFlights.isNotEmpty()
        core.set(if (cloud) CoreView.State.WRITING else state, if (cloud) 30.0 else a.liveTps, progress)
        if (state != CoreView.State.OFF) core.glint = false
        lastState = state; lastModel = m; lastDl = dl
        renderStateText()

        if (sv.ready) graph.push(if (generating) a.liveTps.toFloat() else 0f)
        recordFullSpeed()
        // A cloud answer landed: lap the bezel in the provider's colour, and name the source under the hero.
        Router.recent.peekFirst()?.let { h ->
            if (h.at > lastHitSeen) {
                lastHitSeen = h.at
            }
            renderSource(h)
        }

        tiles["ram"]?.text = s.rss?.let { if (it >= 1000) "%.1f GB".format(it / 1024.0) else "$it MB" } ?: "–"
        tiles["free"]?.text = s.mem?.let { "%.1f GB".format(it.first / 1024.0) } ?: "–"
        tiles["heat"]?.text = s.temp?.let { "%.0f°C".format(it) } ?: "–"
        tiles["heat"]?.setColor(when (s.heat) { "Cool", "–" -> Color.WHITE; "Warm" -> Ui.ORANGE; else -> Ui.RED })
        tiles["batt"]?.text = s.batt?.let { "${it.level}%" } ?: "–"
        tiles.values.forEach { (it.tag as View).visibility = if (it.text == "–") View.GONE else View.VISIBLE }

        renderChip(); renderBanner(); renderTiles(); renderNumbers(); renderRecent()
    }

    private var lastState = CoreView.State.OFF
    private var lastModel: Model? = null
    private var lastDl: Models.Dl? = null

    /** State line (Headline) + step line (Subhead) under the Core. */
    private fun renderStateText() {
        val sv = ServerService
        val m = lastModel
        val h = hint
        val (top, sub) = when {
            h != null -> h to (if (h.startsWith("Keep")) "Release to keep it running" else "Press and hold the core to stop")
            !prefs.firstRunDone && lastState == CoreView.State.OFF -> "Tap the core" to "Your phone becomes an AI server."
            lastState == CoreView.State.OFF -> "Off" to "Tap the core to start"
            lastState == CoreView.State.PROBLEM -> "Needs attention" to sv.lastProblem
            cloudNow != null && lastState != CoreView.State.WRITING -> "Cloud answering" to "$cloudNow · free tier"
            lastState == CoreView.State.WRITING -> (if (a.liveTps > 0) "%.1f tok/s".format(a.liveTps) else "Reading the prompt") to "On this phone · ${m?.name ?: "local model"}"
            lastState == CoreView.State.STARTING -> "Waking" to when {
                lastDl != null -> "Downloading ${m?.name} for offline" + (lastDl!!.total.takeIf { it > 0 }?.let { ", ${lastDl!!.done * 100 / it}%" } ?: "")
                m != null && !Models.isReady(a, m) -> "No model on this phone yet"
                else -> "Loading ${m?.name ?: "the model"}"
            }
            else -> {
                val routerN = Router.active(a).size
                "Ready" to when {
                    AutoTune.running -> "Tuning for this phone… ${AutoTune.progress}".trim()
                    lastDl != null && lastDl!!.total > 0 -> "Cloud ready. Downloading ${m?.name} for offline, ${lastDl!!.done * 100 / lastDl!!.total}%"
                    !sv.ready && routerN > 0 -> "Cloud ready · $routerN ${if (routerN == 1) "provider" else "providers"}"
                    else -> "up " + ServerService.fmtDuration(System.currentTimeMillis() - sv.serviceSince)
                }
            }
        }
        stateLine.put(top)
        stateLine.setTextColor(if (lastState == CoreView.State.WRITING && h == null) Ui.EMERALD else if (lastState == CoreView.State.PROBLEM && h == null) Ui.RED else Color.WHITE)
        stepLine.put(if (AutoTune.running && lastState == CoreView.State.WRITING) "Tuning for this phone…" else sub)
    }

    private fun renderSource(h: Router.Hit) {
        val fresh = System.currentTimeMillis() - h.at < 10 * 60_000
        sourceRow.visibility = if (fresh) View.VISIBLE else View.GONE
        if (!fresh) return
        val local = h.provider == "local"
        val name = if (local) "This phone" else Router.byId(a, h.provider)?.label ?: h.provider
        sourceText.put("Last answer: $name · ${modelName(h)}")
        val res = if (local) R.drawable.ic_launcher_fg else a.resources.getIdentifier("prov_${h.provider}", "drawable", a.packageName)
        if (sourceLogo.tag != res) { sourceLogo.tag = res; if (res != 0) sourceLogo.setImageResource(res) else sourceLogo.setImageDrawable(null) }
    }

    private fun renderChip() {
        val (label, icon) = when {
            Tunnel.state() == "on" -> "Internet" to R.drawable.ic_tile_internet
            prefs.lan && Device.wifiIp() != null -> "Wi-Fi" to R.drawable.ic_wifi
            Device.usbPlugged(a) -> "USB" to R.drawable.ic_usb
            else -> "This phone only" to R.drawable.ic_tile_phone
        }
        chip.put(label)
        if (chipIcon.tag != icon) { chipIcon.tag = icon; chipIcon.setImageResource(icon) }
    }

    /** Daily capacity: cloud free per day + this phone's measured capacity per day ("up to"). */
    fun dailyTotal(): Long = Router.capacityPerDay(a) + phonePerDay()

    /** The model the phone answers with now. */
    private fun curModel() = ServerService.modelId.ifEmpty { prefs.modelId }
    /** Writing speed for the phone part: the current model only, its best measured speed, capped at the best speed of
     *  a real full request (100+ tokens written, through this app's server), so short bursts and the bench never count. */
    fun phoneTps(): Float {
        val m = curModel(); val full = fullTps(m)
        if (full <= 0f) return 0f
        val best = prefs.bestTpsFor(m)
        return if (best > 0f) minOf(best, full) else full
    }
    fun phonePerDay(): Long = phoneTps().let { if (it > 0f) (it * 86_400.0).toLong() else 0L }

    private val speeds = a.getSharedPreferences("home_speed", android.content.Context.MODE_PRIVATE)
    private fun fullTps(model: String) = speeds.getFloat("full:$model", 0f)
    private var fullSeen = 0L
    /** Real requests the current server process finished (so, the current model) that wrote 100+ tokens. */
    private fun recordFullSpeed() {
        val m = ServerService.modelId; if (m.isEmpty()) return
        val since = maxOf(ServerService.startedAt, fullSeen)
        val best = ServerService.recentList().filter { it.at > since && it.genTok >= 100 && it.genTps > 0 }.maxOfOrNull { it.genTps } ?: return
        fullSeen = System.currentTimeMillis()
        if (best > fullTps(m)) speeds.edit().putFloat("full:$m", best.toFloat()).apply()
    }

    private var counting = false
    private fun renderNumbers(countUp: Boolean = false) {
        val total = dailyTotal()
        if (countUp && total > 0) {
            // count up on open: a few rolling steps on an ease-out curve
            counting = true
            val steps = 6
            for (i in 1..steps) a.ui.postDelayed({
                val f = 1f - (1f - i / steps.toFloat()).let { it * it * it }
                hero.text = compactTokens((total * f).toLong())
                if (i == steps) { counting = false; heroTarget = total }
            }, 350L + i * 150L)
        } else if (!counting && total != heroTarget) { heroTarget = total; hero.text = compactTokens(total) }
        hero.contentDescription = "up to ${compactTokens(total)} free tokens a day"
        // Until the phone has written one full answer with this model, its part is not counted (and says so).
        heroCaption.put(if (phonePerDay() > 0) "free tokens a day" else "free tokens a day · this phone counts after its first full answer")

        val perDay = Router.freePerDay(a)
        val left = Router.freeLeftToday(a)
        if (!Router.cloudOn(a)) {
            plateLabel.text = "Phone only"
            plateValue.put("Cloud paused")
        } else if (perDay > 0) {
            plateLabel.text = "Left today"
            plateValue.put("${compactTokens(left)} of ${compactTokens(perDay)}")
        } else {
            val potential = Router.providers(a).sumOf { it.tokensPerDay }
            plateLabel.text = "Free cloud"
            plateValue.put(if (potential > 0) "About ${compactTokens(potential)} a day" else "Add a provider")
        }
        quota.set(Router.active(a).map { p ->
            val used = Router.used(a, p.id).second
            Triple(providerColor(p.id), p.tokensPerDay, (p.tokensPerDay - used).coerceAtLeast(0))
        })
        // Refilled: first look after the providers' daily reset.
        val today = java.text.SimpleDateFormat("yyyy-DDD", java.util.Locale.US).format(java.util.Date())
        if (prefs.refillDay != today) {
            val first = prefs.refillDay.isEmpty()
            prefs.refillDay = today
            if (!first && perDay > 0) {
                quota.refill()
                plateNote.text = "Refilled. About ${compactTokens(perDay)} free cloud tokens today."
                plateNote.visibility = View.VISIBLE; Motion.confirm(plateNote)
                a.ui.postDelayed({ plateNote.visibility = View.GONE }, 3000)
            }
        }
        // Lifetime odometer: router-counted tokens (cloud and phone); older installs counted phone tokens only.
        val served = maxOf(Router.allTimeTokens(a), prefs.totalTokensOut)
        odometer.text = if (served > 0) "%,d tokens served since install".format(served) else ""
    }

    private fun renderTiles() {
        val now = System.currentTimeMillis()
        tPair.set(if (now < pairedUntil) "Paired" else if (prefs.castName.isNotEmpty()) prefs.castName else "CastCode", if (now < pairedUntil) Ui.EMERALD else null)
        tCopy.set(if (now < copiedUntil) "Copied" else (if (prefs.lan && Device.wifiIp() != null) "Wi-Fi" else "Local"), null)
        val ts = Tunnel.state(); val want = Tunnel.wanted(a)
        tNet.set(when {
            ts == "unavailable" -> "Soon"
            ts == "on" -> "On"
            !want -> "Off"
            ts.startsWith("error") -> "Retrying"
            else -> "Connecting…"
        }, if (want && ts != "unavailable") Ui.BLUE else null)
        tNet.alpha = if (ts == "unavailable") 0.55f else 1f
        val phoneOnly = !Router.cloudOn(a)
        tPhone.set(if (phoneOnly) "On" else "Off", if (phoneOnly) Ui.EMERALD else null)
    }

    private fun renderRecent() {
        val hits = Router.recent.toList().take(5)
        val local = if (hits.isEmpty()) ServerService.recentList().take(5) else emptyList()
        val sig = hits.joinToString { it.at.toString() } + local.joinToString { it.at.toString() } + (System.currentTimeMillis() / 30_000)
        if (sig == recentSig) return
        recentSig = sig
        recent.clear()
        if (hits.isEmpty() && local.isEmpty()) {
            recent.add(u.cell("Requests from your apps show up here", titleColor = Ui.SUB))
        }
        hits.forEach { h ->
            val name = if (h.provider == "local") "This phone" else Router.byId(a, h.provider)?.label ?: h.provider
            val c = u.cell(name, (if (h.fellBack) "Fell back · " else "") + "${modelName(h)} · %,d tok · %.1f s".format(h.tokens, h.ms / 1000.0), ago(h.at))
            c.sub.setTextColor(if (h.fellBack) Ui.ORANGE else Ui.SUB)
            recent.add(c)
        }
        local.forEach { r -> recent.add(u.cell("%.1f tok/s".format(r.genTps), "read ${r.promptTok}, wrote ${r.genTok}", ago(r.at))) }
        recent.add(u.cell("See all", titleColor = Ui.BLUE, acc = Ui.Acc.CHEVRON) { a.showTab(1) })
    }

    private fun modelName(h: Router.Hit) = if (h.provider == "local") Models.byId(a, h.model)?.name ?: h.model
        else Router.byId(a, h.provider)?.models?.firstOrNull { it.id == h.model }?.name ?: h.model

    private fun ago(t: Long): String {
        val s = (System.currentTimeMillis() - t) / 1000
        return when { s < 60 -> "now"; s < 3600 -> "${s / 60}m"; s < 86400 -> "${s / 3600}h"; else -> "${s / 86400}d" }
    }

    private fun providerColor(id: String): Int = if (isLocal(id)) Ui.EMERALD
        else runCatching { Color.parseColor(Router.byId(a, id)?.color) }.getOrDefault(Ui.BLUE)

    // ================= live router events =================

    /** Requests a cloud provider is answering right now: id -> provider. */
    private val cloudFlights = LinkedHashMap<Long, String>()
    private val events = RouterEvents.Listener { e ->
        when (e) {
            is RouterEvents.First -> if (!isLocal(e.provider)) cloudFlights[e.id] = e.provider
            is RouterEvents.Chunk -> if (!isLocal(e.provider)) cloudFlights[e.id] = e.provider
            is RouterEvents.Fail -> core.flash(if (e.code == 401 || e.code == 403) Ui.RED else Ui.ORANGE)
            is RouterEvents.Done -> { cloudFlights.remove(e.id); if (e.fellBack) core.flash(Ui.ORANGE); if (!isLocal(e.provider)) core.lap(providerColor(e.provider)) }
            is RouterEvents.Dead -> { cloudFlights.remove(e.id); core.flash(Ui.RED) }
            else -> {}
        }
        val p = cloudFlights.values.lastOrNull()
        core.cloudColor = p?.let { providerColor(it) }
        cloudNow = p?.let { id -> Router.byId(a, id)?.label ?: id }
        renderStateText()
    }
    private var cloudNow: String? = null
    private fun isLocal(p: String) = p == "local" || p == RouterEvents.PHONE

    // ================= hooks =================

    fun paired() { pairedUntil = System.currentTimeMillis() + 3000; renderTiles(); a.ui.postDelayed({ renderTiles() }, 3100) }

    fun showUpdated(v: String) {
        updatedLine.text = "Updated to $v"; updatedLine.visibility = View.VISIBLE
        a.ui.postDelayed({ updatedLine.visibility = View.GONE }, 5000)
    }

    /** Follows the user's choice ([Tunnel.wanted]): on while it connects or retries after an error, so it can always be turned off. */
    private fun toggleInternet() {
        when {
            Tunnel.state() == "unavailable" -> { a.toast("Internet access is coming in the next update"); ConnectSheet.show(a) }
            Tunnel.wanted(a) -> { Tunnel.stop(); renderTiles() }
            !prefs.internetExplained -> ConnectSheet.internetExplainer(a) { Tunnel.start(a); renderTiles() }
            else -> { Tunnel.start(a); renderTiles() }
        }
    }
    private val tunnelWatch: () -> Unit = { if (a.isDestroyed) TunnelWatch.remove(tunnelWatchRef) else { renderTiles(); renderChip() } }
    private val tunnelWatchRef get() = tunnelWatch

    private fun copyMenu() {
        Motion.tick(core)
        val sh = Sheet(a, u, "Copy")
        val g = u.group(sh.body, first = true)
        g.add(u.cell("Copy key", titleColor = Ui.BLUE) { sh.dismiss(); a.copy("API key", prefs.apiKey) })
        g.add(u.cell("Copy OpenCode config", titleColor = Ui.BLUE) { sh.dismiss(); a.copy("OpenCode config", a.openCodeConfig()) })
        g.add(u.cell("Show QR", titleColor = Ui.BLUE) { sh.dismiss(); ConnectSheet.show(a) })
        sh.show()
    }

    /** The free-tokens-a-day explainer: cloud part, phone part, and how it was measured. */
    private fun explainer() {
        val sh = Sheet(a, u, "Free tokens a day")
        val cloud = Router.capacityPerDay(a)
        val phone = phonePerDay()
        sh.body.addView(u.t("up to", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(4), 0, 0) })
        sh.body.addView(RollingText(a, 48f, Color.WHITE, w = 300, tracking = -1f).apply { text = compactTokens(cloud + phone) },
            LinearLayout.LayoutParams(-1, -2))
        sh.body.addView(u.t("free tokens a day: what the cloud tiers and this phone could give", Type.SUBHEAD, Ui.SUB).apply { gravity = Gravity.CENTER })
        val g = u.group(sh.body, "Where it comes from")
        val active = Router.active(a)
        g.add(u.cell("Free cloud tiers", "${Router.providers(a).size} providers, published free limits; ${active.size} unlocked", "%,d".format(cloud)))
        active.forEach { p -> g.add(u.cell("    " + p.label, null, "%,d".format(p.tokensPerDay)).apply { title.setTextColor(Ui.SUB2); value.textSize = 15f }) }
        val mname = Models.byId(a, curModel())?.name ?: curModel()
        g.add(u.cell("This phone", if (phone > 0) "%s on %s: %.1f tok/s measured in the app, writing nonstop for 24 hours".format(mname, chipName(), phoneTps())
            else "$mname on ${chipName()}: counted once it has written a full answer (100+ tokens) here", if (phone > 0) "%,d".format(phone) else "–"))
        g.add(u.cell("Left today (cloud)", null, "about %,d".format(Router.freeLeftToday(a))))
        g.setFooter("A ceiling, not a forecast. Each provider's quota counted once, from its published free tier, which can change. " +
            "The phone part uses the best speed of one full request with the current model; real use reads prompts, rests and warms up, so it gives less.")
        sh.show()
    }

    /** First run: three things, then it runs itself. The Core keeps animating above the sheet. */
    fun firstRunSheet() {
        if (prefs.firstRunDone) return
        val sh = Sheet(a, u, null, done = null, maxFrac = 0.55f)
        sh.body.addView(u.t("Three things, then it runs itself", Type.TITLE2).apply { setPadding(0, u.dp(4), 0, u.dp(4)) })
        val g = u.group(sh.body, first = true)
        fun row(title: String, act: (() -> Unit)?): Triple<Ui.Cell, View, TextView?> {
            val c = u.cell(title)
            val dot = u.dot(Ui.SUB, 10)
            c.view.addView(dot, 0, LinearLayout.LayoutParams(u.dp(10), u.dp(10)).apply { rightMargin = u.dp(14) })
            var btn: TextView? = null
            if (act != null) { btn = u.capsule("Allow", Ui.FILL) { act() }; c.trailing.addView(btn, FrameLayout.LayoutParams(-2, u.dp(30), Gravity.CENTER)) }
            g.add(c.view)
            return Triple(c, dot, btn)
        }
        val battery = row("Stay on in the background") { a.askBatteryExemption() }
        val notif = row("Show that it is running") { a.askNotifications() }
        val m = Models.byId(a, prefs.modelId)
        val model = row("Offline model  ${m?.name ?: ""}", null)
        sh.body.addView(u.bigButton("Done") { sh.dismiss() }, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(20) })
        val okSet = mutableSetOf<String>()
        fun light(key: String, t: Triple<Ui.Cell, View, TextView?>, ok: Boolean) {
            (t.second.background as GradientDrawable).setColor(if (ok) Ui.EMERALD else Ui.SUB)
            t.third?.visibility = if (ok) View.GONE else View.VISIBLE
            if (ok && okSet.add(key)) Motion.tick(t.second)
        }
        val poll = object : Runnable {
            override fun run() {
                if (!sh.dialog.isShowing) return
                light("b", battery, Device.batteryUnrestricted(a))
                light("n", notif, Device.notificationsOn(a))
                val ready = m != null && Models.isReady(a, m)
                val d = m?.let { Models.state(a, it) }
                model.first.value.visibility = View.VISIBLE
                model.first.value.put(when { ready -> "Ready"; d != null && d.total > 0 -> "${d.done * 100 / d.total}%"; d != null -> "Starting"; else -> "" })
                (model.second.background as GradientDrawable).setColor(if (ready) Ui.EMERALD else Ui.SUB)
                a.ui.postDelayed(this, 1000)
            }
        }
        sh.onDismiss {
            prefs.firstRunDone = true; core.glint = false
            val waiting = Router.providers(a).filter { !Router.isOn(a, it.id) && !it.noKey }.sumOf { it.tokensPerDay }
            if (waiting > 0) { callout.text = "About ${compactTokens(waiting)} more free tokens a day are waiting.  Unlock ›"; callout.visibility = View.VISIBLE }
        }
        sh.show(); poll.run()
    }

    // ================= update banner (section 8) =================

    private var bannerShown = false
    fun renderBanner() {
        val r = fakeRelease ?: Updater.available
        val err = Updater.error
        val want = r != null
        if (want != bannerShown) {
            bannerShown = want
            if (want) {
                banner.visibility = View.VISIBLE
                val off = -u.dp(64).toFloat()
                banner.alpha = 0f
                Spring(0f, Motion.HEAVY) { p -> banner.translationY = off * (1 - p); banner.alpha = p.coerceIn(0f, 1f) }.to(1f)
            } else banner.visibility = View.GONE
        }
        if (r == null) return
        val p = Updater.progress
        when {
            p >= 0 -> { bannerTitle.put("Updating… $p%"); bannerSub.put("TokenCast restarts when it is done"); bannerSub.setTextColor(Ui.SUB); bannerBtn.visibility = View.GONE }
            err != null -> { bannerTitle.put("TokenCast ${r.version} is ready"); bannerSub.put(err); bannerSub.setTextColor(Ui.ORANGE); bannerBtn.put("Try again"); bannerBtn.visibility = View.VISIBLE }
            else -> { bannerTitle.put("TokenCast ${r.version} is ready"); bannerSub.put("What's new"); bannerSub.setTextColor(Ui.BLUE); bannerBtn.put("Update"); bannerBtn.visibility = View.VISIBLE }
        }
    }

    private fun startUpdate() {
        val r = fakeRelease ?: Updater.available ?: return
        Motion.confirm(banner)
        if (fakeRelease != null) { a.toast("Debug build: this update is a preview, nothing is installed"); return }
        if (!a.packageManager.canRequestPackageInstalls()) {
            val sh = Sheet(a, u, null, done = null, maxFrac = 0.4f)
            sh.body.addView(u.t("Allow TokenCast to update itself", Type.TITLE2).apply { setPadding(0, u.dp(4), 0, u.dp(6)) })
            sh.body.addView(u.t("Android asks once. After that, updates install with a tap.", Type.SUBHEAD, Ui.SUB2))
            sh.body.addView(u.bigButton("Continue") { sh.dismiss(); Updater.install(a, r) }, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(20) })
            sh.show()
        } else Updater.install(a, r)
        renderBanner()
    }

    private fun whatsNew() {
        val r = fakeRelease ?: Updater.available ?: return
        val sh = Sheet(a, u, "What's new")
        sh.body.addView(u.t("TokenCast ${r.version}", Type.TITLE2))
        val notes = r.notes.lines().filter { it.isNotBlank() }.take(6).joinToString("\n")
        sh.body.addView(u.t(notes, Type.BODY, Ui.SUB2).apply { setPadding(0, u.dp(8), 0, 0) })
        if (r.size > 0) sh.body.addView(u.t("%.0f MB".format(r.size / 1_048_576.0), Type.FOOTNOTE, Ui.SUB).apply { setPadding(0, u.dp(8), 0, 0) })
        sh.body.addView(u.bigButton("Update now") { sh.dismiss(); startUpdate() }, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(20) })
        sh.body.addView(u.t("Later", Type.BODY, Ui.BLUE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(14), 0, u.dp(4)); setOnClickListener { sh.dismiss() } })
        sh.show()
    }
}

/** A Control Center tile: icon top-left, label and state bottom-left; lit = tinted fill. */
@SuppressLint("ViewConstructor")
class Tile(ctx: Context, private val u: Ui, icon: Int, label: String) : FrameLayout(ctx) {
    private val ic = ImageView(ctx).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(Color.WHITE) }
    private val name = u.t(label, Type.CAPTION).apply { typeface = Fonts.inter(600); maxLines = 2; setLineHeight(u.dp(14)); letterSpacing = -0.01f }
    private val state = u.t("", Type.CAPTION, Ui.SUB).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val bg = GradientDrawable().apply { setColor(Ui.FILL); cornerRadius = u.dp(Ui.R_TILE).toFloat() }
    private var lit: Int? = null
    private var fillNow = Ui.FILL

    init {
        background = bg
        addView(ic, LayoutParams(u.dp(20), u.dp(20)).apply { leftMargin = u.dp(11); topMargin = u.dp(10) })
        val col = u.vbox()
        col.addView(name); col.addView(state)
        addView(col, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(u.dp(11), 0, u.dp(4), u.dp(8)) })
        isClickable = true; isLongClickable = true
        contentDescription = label
        Motion.pressable(this)
    }

    fun set(st: String, litColor: Int?) {
        state.put(st)
        if (litColor == lit) return
        lit = litColor
        val to = litColor ?: Ui.FILL
        val from = fillNow; fillNow = to
        android.animation.ValueAnimator.ofArgb(from, to).apply { duration = 220; addUpdateListener { bg.setColor(it.animatedValue as Int) }; start() }
        val fg = when (litColor) { null -> Color.WHITE; Ui.EMERALD -> Ui.ON_EMERALD; else -> Color.WHITE }
        ic.imageTintList = ColorStateList.valueOf(fg); name.setTextColor(fg)
        state.setTextColor(if (litColor == null) Ui.SUB else Ui.alpha(fg, 0.75f))
        Motion.tick(this)
    }
}

/** Free cloud quota left today, one segment per live provider (width = its daily limit), in provider colours. */
class HomeQuotaBar(ctx: Context) : View(ctx) {
    private var parts: List<Triple<Int, Long, Long>> = emptyList()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var fill = 1f
    private val s = Spring(1f, Motion.STANDARD) { fill = it; invalidate() }

    /** (colour, daily limit, remaining) */
    fun set(list: List<Triple<Int, Long, Long>>) { if (list != parts) { parts = list; invalidate() } }

    /** Refill: the bar fills left to right over about 900 ms. */
    fun refill() { s.snap(0f); s.to(1f) }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val rad = h / 2
        p.color = Ui.alpha(Color.WHITE, 0.08f)
        r.set(0f, 0f, width.toFloat(), h); c.drawRoundRect(r, rad, rad, p)
        val total = parts.sumOf { it.second }.toFloat()
        if (total <= 0f) return
        val gap = 2 * resources.displayMetrics.density
        var x = 0f
        val maxX = width * fill
        c.save(); c.clipPath(android.graphics.Path().apply { addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW) })
        parts.forEach { (col, limit, left) ->
            val w = width * limit / total
            val fw = (w - gap) * (left.toFloat() / limit.coerceAtLeast(1)).coerceIn(0f, 1f)
            p.color = col
            val right = minOf(x + fw, maxX)
            if (right > x) c.drawRect(x, 0f, right, h, p)
            x += w
        }
        c.restore()
    }
}

/** The phone's chip in words where we know it ("Snapdragon 888"), else what Android reports. */
fun chipName(): String {
    if (android.os.Build.VERSION.SDK_INT >= 31) {
        val soc = android.os.Build.SOC_MODEL.orEmpty()
        val known = mapOf(
            "SM8150" to "Snapdragon 855", "SM8250" to "Snapdragon 865", "SM8350" to "Snapdragon 888", "SM8450" to "Snapdragon 8 Gen 1",
            "SM8475" to "Snapdragon 8+ Gen 1", "SM8550" to "Snapdragon 8 Gen 2", "SM8650" to "Snapdragon 8 Gen 3", "SM8750" to "Snapdragon 8 Elite",
            "SM7325" to "Snapdragon 778G", "SM7450" to "Snapdragon 7 Gen 1", "SM6375" to "Snapdragon 695",
        )
        known[soc]?.let { return it }
        if (soc.isNotBlank() && soc != "unknown") return listOf(android.os.Build.SOC_MANUFACTURER.orEmpty().takeIf { it != "unknown" }, soc).filterNotNull().joinToString(" ").trim()
    }
    return "this ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
}

/**
 * The one-time notice about the no-key cloud providers (Kilo Gateway, AI Horde). They get no traffic at all until
 * the user taps OK here; "Phone only" turns the cloud off instead. Shown on the first open after install or update
 * to users who have cloud providers on; the Router tab's Live group reopens it.
 */
object CloudNotice {
    private var open = false

    fun maybeShow(a: MainActivity, after: () -> Unit) {
        if (a.isFinishing || !Router.cloudOn(a) || Router.noKeyAcked(a) || Router.noKeyNoticeSeen(a)) return
        if (Router.noKeyPending(a).isEmpty()) return
        show(a, after)
    }

    fun show(a: MainActivity, after: () -> Unit) {
        val ps = Router.noKeyPending(a)
        if (open || ps.isEmpty()) return
        open = true
        val u = a.u
        val ids = ps.map { it.id }.toSet()
        val who = if (ids == setOf("kilo", "aihorde")) "Kilo Gateway and AI Horde (volunteer-run; don't send private info)"
            else ps.joinToString(" and ") { it.name } + " (don't send private info)"
        val sh = Sheet(a, u, null, done = null, maxFrac = 0.5f)
        sh.body.addView(u.t("Cloud answers are on", Type.TITLE2).apply { setPadding(0, u.dp(4), 0, u.dp(8)) })
        sh.body.addView(u.t("Some prompts go to $who. Turn off anytime: Phone only.", Type.BODY, Ui.SUB2))
        sh.body.addView(u.bigButton("OK") {
            Router.ackNoKey(a); ps.forEach { Router.acceptUrl(a, it.id) }
            Motion.confirm(sh.body); sh.dismiss(); after()
        }, LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(20) })
        sh.body.addView(u.t("Phone only", Type.BODY, Ui.BLUE).apply {
            gravity = Gravity.CENTER; setPadding(0, u.dp(14), 0, u.dp(4))
            setOnClickListener { Motion.tick(this); Router.setNoKeyNoticeSeen(a); Router.setCloudOn(a, false); sh.dismiss(); after() }
        })
        sh.onDismiss { open = false }
        sh.show()
    }
}
