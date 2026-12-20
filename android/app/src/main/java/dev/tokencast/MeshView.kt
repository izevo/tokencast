package dev.tokencast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Router tab's hero: this phone in the centre, each provider on an ellipse around it, and every request drawn as
 * it really happens (spec section 3.3 to 3.5). Runs on [RouterEvents]; a packet is drawn only for a real event.
 * While the view is not visible it unsubscribes and draws nothing.
 */
@SuppressLint("ViewConstructor")
class MeshView(ctx: Context) : View(ctx), RouterEvents.Listener {

    enum class State { LIVE, COOLING, BROKEN, PAUSED, LOCKED }

    /** What the mesh shows for one provider. [label] is the line under the name ("1.02M" or "+500K"). */
    data class Spec(
        val id: String, val name: String, val color: Int, val logo: Int, val state: State,
        val remaining: Long, val limit: Long, val label: String, val callout1: String, val callout2: String,
    )

    var onUnlock: (String) -> Unit = {}
    var onLongPress: (String) -> Unit = {}
    var onShare: () -> Unit = {}
    var onStartCore: () -> Unit = {}
    var onShown: () -> Unit = {}
    /** A request's last packet landed on the phone. */
    var onLanded: (RouterEvents.Done) -> Unit = {}
    /** The phone node's callout lines. */
    var phoneCallout: () -> Pair<String, String> = { "This phone" to "" }
    /** The Settings switch for the haptic on each landed request (default on). */
    var landHaptic: () -> Boolean = { true }

    private val density = resources.displayMetrics.density
    private val fontScale = resources.displayMetrics.scaledDensity / density
    /** Pixels per dp. Changes only while the share card is drawn. */
    private var k = density
    private fun dp(v: Float) = v * k
    private fun sp(v: Float) = v * k * fontScale

    private val travel = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val easeOut = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)

    // ---------------- model ----------------

    private inner class Node(var spec: Spec) {
        var x = 0f; var y = 0f; var cx = 0f; var cy = 0f; var inner = false
        var logo: Drawable? = null
        var arcFrom = 0f; var arcTo = -1f; var arcAt = 0L; var arcDur = 500L
        var flashColor = 0; var flashAt = 0L; var shakeAt = 0L
        var scale = 1f
        val tap = Spring(1f, Motion.SNAPPY) { scale = it; invalidate() }
        var igniteAt = 0L
        var active = 0; var releasedAt = 0L
        var pulseAt = 0L; var pulseColor = 0
        val phase = (abs(spec.id.hashCode()) % 1000) / 1000f * 2f * PI.toFloat()
        val locked get() = spec.state == State.LOCKED
        fun arc(now: Long): Float {
            if (arcTo < 0) return 0f
            val t = ((now - arcAt).toFloat() / arcDur).coerceIn(0f, 1f)
            return arcFrom + (arcTo - arcFrom) * easeOut.getInterpolation(t)
        }
    }

    private class Motion2 { var x0 = 0f; var y0 = 0f; var cx = 0f; var cy = 0f; var x1 = 0f; var y1 = 0f; var start = 0L; var dur = 1L }

    private inner class Flight(val id: Long) {
        var prompt = 0; var stream = false; var lite = false
        var node: Node? = null; var local = false
        val path = ArrayList<String>(); val failed = HashSet<String>()
        var failedNode: Node? = null
        var pkt = false; var pktSize = 6f; var pktFadeAt = 0L
        val m = Motion2()
        var waitFrom = 0L
        var lastTokens = 0L; var pending = 0f; var unit = 16; var lastChunkAt = 0L; var chunks = false
        var lastLand = 0L; var landAt = 0L; var done: RouterEvents.Done? = null; var finishedAt = 0L
    }

    private class Pkt {
        var x0 = 0f; var y0 = 0f; var cx = 0f; var cy = 0f; var x1 = 0f; var y1 = 0f
        var start = 0L; var dur = 360L; var size = 4f; var color = 0; var core = true
        var orbit = false; var a0 = 0f; var r0 = 0f
    }

    private class Trail(val x0: Float, val y0: Float, val cx: Float, val cy: Float, val x1: Float, val y1: Float, val start: Long, val dur: Long, val color: Int)
    private class Floater(val text: String, val x: Float, val y: Float, val start: Long, val color: Int)
    private class Burst(val x: Float, val y: Float, val color: Int, val start: Long)

    private val nodes = ArrayList<Node>()
    private val flights = LinkedHashMap<Long, Flight>()
    private val pkts = ArrayList<Pkt>(); private val pool = ArrayList<Pkt>()
    private val trails = ArrayList<Trail>(); private val floaters = ArrayList<Floater>(); private val bursts = ArrayList<Burst>()

    private var offline = false
    private var selected: Node? = null
    private var phoneSelected = false
    private var phonePulseAt = 0L; private var phoneFlashAt = 0L; private var phoneRedUntil = 0L
    private var effectsUntil = 0L
    private var ticker = ""; private var tickerColor = Ui.SUB2; private var tickerPrev = ""; private var tickerPrevColor = Ui.SUB2; private var tickerAt = 0L
    private var lastUnit = 16; private var lastUnitAt = 0L
    /** The last finished flight, frozen for the share card: provider ids in order, and which of them failed. */
    private var lastPath: List<String> = emptyList(); private var lastFailed: Set<String> = emptySet()
    private var subscribed = false

    // ---------------- geometry ----------------

    private var W = 0f; private var H = 0f
    private var twoRings = false
    private var px = 0f; private var py = 0f
    private val well = Path()
    private var grid = FloatArray(0)
    private var boost = FloatArray(0)
    private val mark = Path()
    private val hex = Path()
    private var glow: RadialGradient? = null

    // ---------------- paints ----------------

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; color = Color.WHITE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND }
    private val dash = DashPathEffect(floatArrayOf(4 * density, 6 * density), 0f)
    private val ringDash = DashPathEffect(floatArrayOf(3 * density, 3 * density), 0f)
    private val edgePath = Path()
    private val plate = PlateDrawable(ctx)

    init { Fonts.init(ctx); isClickable = true }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        setMeasuredDimension(w, min(w, (380 * density).toInt()))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { plate.setBounds(0, 0, w, h); layout(w.toFloat(), h.toFloat()) }

    private fun layout(w: Float, h: Float) {
        W = w; H = h
        if (w <= 0 || h <= 0) return
        // room for the HUD above the top node, and for the lowest node's label above the ticker
        // With an inner ring, the upper half's labels go above their nodes (outward), so the top node needs more room.
        twoRings = nodes.size > max(10, nodes.count { !it.locked })
        val top = if (twoRings) dp(78f) else dp(54f); val bottom = h - dp(34f) - dp(53f)
        px = w / 2f; py = (top + bottom) / 2f
        val rx = 0.36f * w
        val ry = min(0.34f * h, (bottom - top) / 2f)
        // Up to 10 on the outer ring (live ones first); more than that, the rest of the locked ones go on an inner
        // ring at 0.6 scale, turned half a step so they sit between the outer nodes and clear their labels.
        val live = nodes.count { !it.locked }
        val outer = nodes.take(max(10, live))
        val innerRing = nodes.drop(outer.size)
        fun place(list: List<Node>, sx: Float, sy: Float, inner: Boolean) {
            list.forEachIndexed { i, n ->
                val turn = if (inner) 180.0 / max(outer.size, 1) else 0.0
                val a = (-90.0 + turn + 360.0 * i / list.size) * PI / 180
                n.x = px + (sx * cos(a)).toFloat(); n.y = py + (sy * sin(a)).toFloat(); n.inner = inner
                val mx = (px + n.x) / 2; val my = (py + n.y) / 2
                val dx = n.x - px; val dy = n.y - py; val len = hypot(dx, dy).coerceAtLeast(1f)
                val side = if (i % 2 == 0) 1f else -1f
                n.cx = mx - dy / len * len * 0.1f * side; n.cy = my + dx / len * len * 0.1f * side
            }
        }
        place(outer, rx, ry, false); place(innerRing, rx * 0.6f, ry * 0.6f, true)

        // dot grid, 24dp pitch
        val pitch = dp(24f); val pts = ArrayList<Float>()
        var gy = pitch / 2
        while (gy < h) { var gx = pitch / 2; while (gx < w) { pts += gx; pts += gy; gx += pitch }; gy += pitch }
        grid = pts.toFloatArray(); boost = FloatArray(grid.size / 2)

        // phone hexagon (flat top, 64dp across)
        hex.reset(); val r = dp(32f)
        for (i in 0 until 6) { val a = PI / 3 * i; val x = px + (r * cos(a)).toFloat(); val y = py + (r * sin(a)).toFloat(); if (i == 0) hex.moveTo(x, y) else hex.lineTo(x, y) }
        hex.close()
        glow = RadialGradient(px, py, dp(90f), Ui.EMERALD, Color.TRANSPARENT, Shader.TileMode.CLAMP)

        // the TokenCast mark (spec section 11), 28dp wide
        mark.reset()
        val s = dp(28f) / 404f; val ox = px - 256f * s; val oy = py - 255f * s
        fun poly(vararg v: Float) { mark.moveTo(ox + v[0] * s, oy + v[1] * s); var i = 2; while (i < v.size) { mark.lineTo(ox + v[i] * s, oy + v[i + 1] * s); i += 2 }; mark.close() }
        poly(146f, 100f, 448f, 100f, 394f, 186f, 92f, 186f)
        poly(176f, 230f, 272f, 230f, 160f, 410f, 64f, 410f)
        poly(320f, 230f, 404f, 230f, 360f, 300f, 276f, 300f)
        markPaint.strokeWidth = 20f * s
    }

    // ---------------- data in ----------------

    /** Providers in router order (first tried at the top), then the rest. */
    fun setNodes(list: List<Spec>, offline: Boolean) {
        val now = System.currentTimeMillis()
        val old = nodes.associateBy { it.spec.id }
        val changedSet = old.keys != list.map { it.id }.toSet() || list.map { it.id } != nodes.map { it.spec.id } || list.map { it.state == State.LOCKED } != nodes.map { it.locked }
        val next = list.map { s ->
            val n = old[s.id] ?: Node(s)
            val wasLocked = n.locked && old.containsKey(s.id)
            n.spec = s
            n.logo = if (s.logo != 0) context.getDrawable(s.logo)?.mutate()?.apply { setTint(s.color) } else null
            val frac = if (s.limit > 0) (s.remaining.toFloat() / s.limit).coerceIn(0f, 1f) else if (s.state == State.LOCKED) 0f else 1f
            if (n.arcTo < 0) { n.arcFrom = frac; n.arcTo = frac; n.arcAt = 0 }
            else if (abs(frac - n.arcTo) > 0.0005f) { n.arcFrom = n.arc(now); n.arcTo = frac; n.arcAt = now; n.arcDur = 500 }
            if (wasLocked && s.state != State.LOCKED) ignite(n)
            n
        }
        nodes.clear(); nodes.addAll(next)
        if (selected != null && selected !in nodes) selected = null
        this.offline = offline
        if (changedSet) layout(W, H)
        invalidate()
    }

    /** The success moment: the node lights up, its arc draws in and a spark runs down the edge to the phone. */
    private fun ignite(n: Node) {
        val now = System.currentTimeMillis()
        n.igniteAt = now; n.arcFrom = 0f; n.arcAt = now + 200; n.arcDur = 600
        Spring(0.8f, Motion.BOUNCY) { n.scale = it; invalidate() }.to(1f)
        val pk = obtain(); pk.x0 = n.x; pk.y0 = n.y; pk.cx = n.cx; pk.cy = n.cy; pk.x1 = px; pk.y1 = py
        pk.start = now + 150; pk.dur = 500; pk.size = 6f; pk.color = n.spec.color; pk.core = true; pkts += pk
        bump(1500)
    }

    // ---------------- events ----------------

    override fun on(e: RouterEvents.Ev) { apply(e, System.currentTimeMillis(), live = true); invalidate() }

    private fun node(id: String) = nodes.firstOrNull { it.spec.id == id }

    private fun apply(e: RouterEvents.Ev, now: Long, live: Boolean) {
        val reduced = Motion.reduced
        when (e) {
            is RouterEvents.Start -> {
                val f = Flight(e.id); f.prompt = e.promptTokens; f.stream = e.stream
                f.lite = !live || reduced || flights.values.count { !it.lite && it.finishedAt == 0L } >= 8
                flights[e.id] = f
                if (!f.lite) {
                    phonePulseAt = now
                    f.pkt = true; f.pktSize = 6f + 2f * log10(max(1, e.promptTokens).toFloat())
                    f.m.apply { x0 = px; y0 = py; cx = px; cy = py; x1 = px; y1 = py; start = now; dur = 120 }
                }
                bump(400)
            }
            is RouterEvents.Attempt -> {
                val f = flights[e.id] ?: return
                f.path += e.provider
                if (e.provider == RouterEvents.PHONE) {
                    f.local = true; f.node = null
                    val from = f.failedNode
                    if (!f.lite && f.pkt) {
                        if (from != null) {
                            val (x, y) = pktPos(f, now)
                            moveTo(f, now, x, y, from.cx, from.cy, px, py, 320)
                            trails += Trail(x, y, from.cx, from.cy, px, py, now, 320, Ui.ORANGE)
                        } else f.pktFadeAt = now
                    }
                    f.waitFrom = 0L
                    if (live) setTicker("${f.path.joinToString(" → ")}  answering on this phone", if (f.failed.isEmpty()) Ui.SUB2 else Ui.ORANGE)
                } else {
                    val n = node(e.provider) ?: return
                    f.node = n; n.active++
                    var arrive = now
                    if (!f.lite && f.pkt) {
                        val (x, y) = pktPos(f, now)
                        val from = f.failedNode
                        if (from != null) {
                            // ricochet: a chord from the failed node, bowing outward, leaving an orange trail
                            val mx = (x + n.x) / 2; val my = (y + n.y) / 2
                            val ox = mx - px; val oy = my - py; val ol = hypot(ox, oy).coerceAtLeast(1f)
                            val cx = mx + ox / ol * dp(24f); val cy = my + oy / ol * dp(24f)
                            moveTo(f, now, x, y, cx, cy, n.x, n.y, 320)
                            trails += Trail(x, y, cx, cy, n.x, n.y, now, 320, Ui.ORANGE)
                            arrive = now + 320
                        } else { moveTo(f, now, x, y, n.cx, n.cy, n.x, n.y, 280); arrive = now + 280 }
                    }
                    f.waitFrom = arrive
                }
                bump(600)
            }
            is RouterEvents.Fail -> {
                val f = flights[e.id]
                val n = node(e.provider)
                f?.failed?.add(e.provider)
                if (n != null) {
                    if (f?.node === n) { n.active = (n.active - 1).coerceAtLeast(0); n.releasedAt = 0 }
                    n.flashColor = if (e.code == 401 || e.code == 403) Ui.RED else Ui.ORANGE
                    n.flashAt = now; n.shakeAt = now
                    f?.failedNode = n
                } else if (e.provider == RouterEvents.PHONE) { phoneRedUntil = now + 600 }
                f?.node = null; f?.waitFrom = 0L
                if (live) setTicker("${e.provider} ${if (e.code > 0) "${e.code} " else ""}${short(e.reason)}", if (e.code == 401 || e.code == 403) Ui.RED else Ui.ORANGE)
                bump(1000)
            }
            is RouterEvents.First -> {
                val f = flights[e.id] ?: return
                val n = f.node
                f.waitFrom = 0L; f.lastChunkAt = now
                if (!f.lite) {
                    if (n != null) bursts += Burst(n.x, n.y, n.spec.color, now)
                    if (f.pkt && f.pktFadeAt == 0L) f.pktFadeAt = now
                }
                bump(400)
            }
            is RouterEvents.Chunk -> {
                val f = flights[e.id] ?: return
                f.chunks = true
                val delta = e.tokens - f.lastTokens; if (delta <= 0) return
                f.lastTokens = e.tokens
                val dt = ((now - f.lastChunkAt).coerceIn(50, 2000)) / 1000f; f.lastChunkAt = now
                while (delta / dt / f.unit > 24 && f.unit < 256) f.unit *= 4
                if (f.lite) return
                f.pending += delta
                val count = (f.pending / f.unit).toInt(); f.pending -= count * f.unit
                val gap = (dt * 1000 / max(count, 1)).toLong().coerceAtMost(100)
                for (i in 0 until count) launch(f, now + i * gap)
                if (count > 0) { lastUnit = f.unit; lastUnitAt = now }
            }
            is RouterEvents.Done -> {
                val f = flights[e.id] ?: Flight(e.id).also { it.lite = true; flights[e.id] = it }
                f.done = e
                if (f.pkt && f.pktFadeAt == 0L) f.pktFadeAt = now
                if (!live) { f.finishedAt = now; return }
                if (!f.lite) {
                    if (f.chunks) { if (f.pending >= f.unit / 2f) launch(f, now) }
                    else {
                        // non-streaming: the tokens come back as one burst
                        val n = (e.tokens / 16).toInt().coerceIn(1, 12)
                        for (i in 0 until n) launch(f, now + i * 30L)
                        lastUnit = 16; lastUnitAt = now
                    }
                } else {
                    val n = f.node ?: node(e.provider)
                    if (n != null) { n.pulseAt = now; n.pulseColor = n.spec.color }
                }
                f.landAt = max(now, f.lastLand)
                bump(f.landAt - now + 1200)
            }
            is RouterEvents.Dead -> {
                val f = flights[e.id]
                f?.path?.forEach { id -> node(id)?.let { it.pulseAt = now; it.pulseColor = Ui.RED } }
                f?.node?.let { it.active = (it.active - 1).coerceAtLeast(0) }
                phoneRedUntil = now + 2000
                if (f != null) { f.finishedAt = now; f.pktFadeAt = if (f.pkt) now else 0; lastPath = f.path.toList(); lastFailed = f.failed.toSet() }
                if (live) setTicker("no provider could answer (${e.code})", Ui.RED)
                bump(2100)
            }
        }
    }

    private fun short(reason: String): String {
        val r = reason.lowercase()
        return when {
            "minute limit" in r -> "minute limit"
            "daily limit" in r -> "daily limit"
            "key rejected" in r -> "key rejected"
            "could not reach" in r -> "unreachable"
            "having problems" in r -> "having problems"
            "not available" in r -> "model gone"
            else -> r.take(32)
        }
    }

    private fun setTicker(s: String, color: Int) {
        if (s == ticker && color == tickerColor) return
        tickerPrev = ticker; tickerPrevColor = tickerColor; ticker = s; tickerColor = color; tickerAt = System.currentTimeMillis()
        bump(200)
    }

    private fun moveTo(f: Flight, now: Long, x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float, dur: Long) {
        f.m.x0 = x0; f.m.y0 = y0; f.m.cx = cx; f.m.cy = cy; f.m.x1 = x1; f.m.y1 = y1; f.m.start = now; f.m.dur = dur
    }

    private fun pktPos(f: Flight, now: Long): Pair<Float, Float> {
        val t = travel.getInterpolation(((now - f.m.start).toFloat() / f.m.dur).coerceIn(0f, 1f))
        return quad(f.m.x0, f.m.cx, f.m.x1, t) to quad(f.m.y0, f.m.cy, f.m.y1, t)
    }

    private fun quad(a: Float, c: Float, b: Float, t: Float) = (1 - t) * (1 - t) * a + 2 * (1 - t) * t * c + t * t * b

    private fun obtain(): Pkt = if (pool.isEmpty()) Pkt() else pool.removeAt(pool.size - 1)

    /** One token packet: provider -> phone along the edge, or for this phone, from an orbit falling in. */
    private fun launch(f: Flight, at: Long) {
        val pk = obtain()
        pk.start = at; pk.size = when (f.unit) { 16 -> 4f; 64 -> 6f; else -> 8f }
        val n = f.node
        if (f.local || n == null) {
            pk.orbit = true; pk.dur = 300; pk.color = Ui.EMERALD; pk.core = false
            pk.a0 = ((f.id * 37 + at / 7) % 628) / 100f; pk.r0 = dp(46f)
        } else {
            pk.orbit = false; pk.dur = 360; pk.color = n.spec.color; pk.core = true
            pk.x0 = n.x; pk.y0 = n.y; pk.cx = n.cx; pk.cy = n.cy; pk.x1 = px; pk.y1 = py
        }
        pkts += pk
        f.lastLand = max(f.lastLand, at + pk.dur)
    }

    private fun bump(ms: Long) { effectsUntil = max(effectsUntil, System.currentTimeMillis() + ms) }

    // ---------------- per-frame update ----------------

    private fun update(now: Long) {
        val it = flights.values.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val d = f.done
            if (d != null && f.finishedAt == 0L && now >= f.landAt) {
                f.finishedAt = now
                f.node?.let { n -> n.active = (n.active - 1).coerceAtLeast(0); n.releasedAt = now }
                phoneFlashAt = now
                if (d.tokens > 0) floaters += Floater("+" + "%,d".format(d.tokens), px + dp(58f), py + dp(6f), now, Ui.EMERALD)
                val path = f.path.map { if (it == RouterEvents.PHONE) "phone" else it }.distinct()
                setTicker(tickerLine(d, path), if (d.fellBack) Ui.ORANGE else Ui.SUB2)
                lastPath = f.path.toList(); lastFailed = f.failed.toSet()
                if (landHaptic()) Motion.land(this)
                onLanded(d)
                bump(1000)
            }
            if (f.finishedAt > 0 && now - f.finishedAt > 1500) it.remove()
            else if (f.done == null && now - (f.m.start.takeIf { it > 0 } ?: now) > 10 * 60_000L) it.remove() // a request that never reported back
        }
        pkts.removeAll { pk -> (now >= pk.start + pk.dur).also { if (it) pool += pk } }
        trails.removeAll { now > it.start + it.dur + 900 }
        floaters.removeAll { now > it.start + 900 }
        bursts.removeAll { now > it.start + 200 }
    }

    private fun hms(t: Long) = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(t))
    private fun modelShort(m: String) = m.substringAfterLast('/').let { if (it.length > 14) it.take(13) + "…" else it }
    private fun tickerLine(d: RouterEvents.Done, path: List<String>) =
        "${hms(d.at)}  ${path.joinToString(" → ")}  ${modelShort(d.model)}  ${"%,d".format(d.tokens)} tok  ${"%.1f".format(d.ms / 1000.0)}s"

    // ---------------- drawing ----------------

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        update(now)
        plate.draw(c)
        c.save(); c.clipPath(platePath())
        if (offline) c.saveLayerAlpha(0f, 0f, W, H, 102)
        drawGrid(c, now)
        drawEdges(c, now, card = false)
        drawTrails(c, now)
        drawPhone(c, now)
        nodes.forEach { drawNode(c, it, now, card = false) }
        drawFlights(c, now)
        drawPackets(c, now)
        drawFloaters(c, now)
        if (offline) c.restore()
        drawHud(c, now)
        drawCallout(c)
        c.restore()
        removeCallbacks(breath)
        if (subscribed) {
            val busy = flights.isNotEmpty() || pkts.isNotEmpty() || trails.isNotEmpty() || floaters.isNotEmpty() || now < effectsUntil ||
                nodes.any { now - it.arcAt < it.arcDur + 50 }
            if (busy) postInvalidateOnAnimation()
            // Idle breathing (grid shimmer, nodes swelling) is slow, so 8 frames a second carry it; none at all when
            // the screen is dimmed in desk mode, with animations off, or with the server off.
            else if (!Motion.still && !offline) postDelayed(breath, 125)
        }
    }
    private val breath = Runnable { invalidate() }
    private val wake: () -> Unit = { invalidate() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); Motion.onDimmed(wake) }

    private val clip = Path()
    private val arcBox = RectF()
    private var clipFor = ""
    private fun platePath(): Path {
        val key = "$W,$H,$k"; if (key == clipFor) return clip
        clipFor = key
        clip.reset(); val r = dp(24f); val ch = dp(14f)
        clip.moveTo(r, 0f); clip.lineTo(W - ch, 0f); clip.lineTo(W, ch)
        clip.lineTo(W, H - r); arcBox.set(W - 2 * r, H - 2 * r, W, H); clip.arcTo(arcBox, 0f, 90f)
        clip.lineTo(r, H); arcBox.set(0f, H - 2 * r, 2 * r, H); clip.arcTo(arcBox, 90f, 90f)
        clip.lineTo(0f, r); arcBox.set(0f, 0f, 2 * r, 2 * r); clip.arcTo(arcBox, 180f, 90f); clip.close()
        return clip
    }

    /** Ellipsized text for the ticker and callout, kept until the text or width changes (no new strings per frame). */
    private val fitCache = HashMap<String, String>()
    private fun fit(s: String, maxW: Float): String {
        val key = "${text.textSize}|$maxW|$s"
        fitCache[key]?.let { return it }
        if (fitCache.size > 16) fitCache.clear()
        return TextUtils.ellipsize(s, text, maxW, TextUtils.TruncateAt.END).toString().also { fitCache[key] = it }
    }

    /** Positions computed per frame land here instead of in a new Pair. */
    private var qx = 0f; private var qy = 0f
    private fun pktXY(f: Flight, now: Long) {
        val t = travel.getInterpolation(((now - f.m.start).toFloat() / f.m.dur).coerceIn(0f, 1f))
        qx = quad(f.m.x0, f.m.cx, f.m.x1, t); qy = quad(f.m.y0, f.m.cy, f.m.y1, t)
    }
    private fun posXY(pk: Pkt, now: Long) {
        val t = ((now - pk.start).toFloat() / pk.dur).coerceIn(0f, 1f)
        if (pk.orbit) {
            val e = easeOut.getInterpolation(t)
            val a = pk.a0 + (PI.toFloat() / 2) * e; val r = pk.r0 * (1 - e)
            qx = px + r * cos(a); qy = py + r * sin(a); return
        }
        val e = travel.getInterpolation(t)
        qx = quad(pk.x0, pk.cx, pk.x1, e); qy = quad(pk.y0, pk.cy, pk.y1, e)
    }

    private fun drawGrid(c: Canvas, now: Long) {
        java.util.Arrays.fill(boost, 0f)
        val reach = dp(60f)
        fun near(x: Float, y: Float) {
            for (i in boost.indices) {
                val dx = grid[2 * i] - x; if (dx > reach || dx < -reach) continue
                val dy = grid[2 * i + 1] - y; if (dy > reach || dy < -reach) continue
                val dd = sqrt(dx * dx + dy * dy); if (dd < reach) boost[i] = max(boost[i], 1f - dd / reach)
            }
        }
        var counted = 0
        for (pk in pkts) { if (now < pk.start || counted > 40) continue; posXY(pk, now); near(qx, qy); counted++ }
        for (f in flights.values) if (f.pkt && f.pktFadeAt == 0L && now - f.m.start < f.m.dur + 50) { pktXY(f, now); near(qx, qy) }
        dots.strokeWidth = dp(1.6f)
        val t = if (Motion.reduced) 0f else (now % 600_000L) / 1000f
        for (i in boost.indices) {
            val x = grid[2 * i]; val y = grid[2 * i + 1]
            val shimmer = 0.012f * sin(t * 0.6f + x * 0.004f + y * 0.006f)
            dots.alpha = ((0.05f + shimmer + 0.07f * boost[i]) * 255).toInt().coerceIn(0, 255)
            c.drawPoint(x, y, dots)
        }
    }

    private fun edge(n: Node) { edgePath.reset(); edgePath.moveTo(px, py); edgePath.quadTo(n.cx, n.cy, n.x, n.y) }

    private fun drawEdges(c: Canvas, now: Long, card: Boolean) {
        stroke.strokeWidth = dp(1f)
        for (n in nodes) {
            edge(n)
            var color = Color.WHITE; var a = 0.10f
            if (card) {
                if (n.spec.id in lastPath && n.spec.id !in lastFailed && lastPath.lastOrNull() == n.spec.id) { color = n.spec.color; a = 0.6f }
            } else if (n.active > 0) { color = n.spec.color; a = 0.6f }
            else if (n.releasedAt > 0 && now - n.releasedAt < 600) { color = n.spec.color; a = 0.6f - 0.5f * ((now - n.releasedAt) / 600f) }
            if (!card && n.pulseAt > 0 && now - n.pulseAt < 600) { val q = 1f - (now - n.pulseAt) / 600f; color = n.pulseColor; a = max(a, 0.8f * q) }
            if (!card && (n === selected)) a = max(a, 0.35f)
            if (n.locked) { stroke.pathEffect = dash; a *= 0.6f } else stroke.pathEffect = null
            stroke.color = Ui.alpha(color, a)
            stroke.strokeWidth = if (a > 0.3f) dp(1.5f) else dp(1f)
            c.drawPath(edgePath, stroke)
        }
        stroke.pathEffect = null
    }

    private fun drawTrails(c: Canvas, now: Long) {
        stroke.strokeWidth = dp(1.5f)
        for (t in trails) {
            val prog = ((now - t.start).toFloat() / t.dur).coerceIn(0f, 1f)
            val fade = if (now > t.start + t.dur) 1f - (now - t.start - t.dur) / 900f else 1f
            stroke.color = Ui.alpha(t.color, 0.9f * fade.coerceIn(0f, 1f))
            edgePath.reset(); edgePath.moveTo(t.x0, t.y0)
            val e = travel.getInterpolation(prog)
            for (i in 1..16) { val u = e * i / 16f; edgePath.lineTo(quad(t.x0, t.cx, t.x1, u), quad(t.y0, t.cy, t.y1, u)) }
            c.drawPath(edgePath, stroke)
        }
    }

    private fun drawPhone(c: Canvas, now: Long) {
        val localBusy = flights.values.any { it.local && it.finishedAt == 0L }
        glowPaint.shader = glow; glowPaint.alpha = ((if (localBusy) 0.40f else 0.22f) * 255).toInt()
        c.drawCircle(px, py, dp(90f), glowPaint)
        var s = 1f
        if (now - phonePulseAt < 240) s = 1f + 0.08f * sin(PI.toFloat() * (now - phonePulseAt) / 240f)
        c.save(); c.scale(s, s, px, py)
        p.color = Ui.GUNMETAL; p.style = Paint.Style.FILL; c.drawPath(hex, p)
        val flash = if (now - phoneFlashAt < 500) 1f - (now - phoneFlashAt) / 500f else 0f
        if (flash > 0) { p.color = Ui.alpha(Ui.EMERALD, 0.35f * flash); c.drawPath(hex, p) }
        stroke.strokeWidth = dp(2f)
        stroke.color = when { now < phoneRedUntil -> Ui.RED; flash > 0 -> blend(Ui.STEEL, Ui.EMERALD, flash); phoneSelected -> Ui.STEEL_HI; else -> Ui.STEEL }
        c.drawPath(hex, stroke)
        markPaint.color = Ui.BLUE; c.drawPath(mark, markPaint)
        drawToken(c)
        c.restore()
    }

    private val tokenPath = Path()
    private fun drawToken(c: Canvas) {
        tokenPath.reset()
        val s = dp(28f) / 404f; val ox = px - 256f * s; val oy = py - 255f * s
        tokenPath.moveTo(ox + 249 * s, oy + 344 * s); tokenPath.lineTo(ox + 317 * s, oy + 344 * s); tokenPath.lineTo(ox + 276 * s, oy + 410 * s); tokenPath.lineTo(ox + 208 * s, oy + 410 * s); tokenPath.close()
        markPaint.color = Ui.EMERALD; c.drawPath(tokenPath, markPaint)
    }

    private fun drawNode(c: Canvas, n: Node, now: Long, card: Boolean) {
        val r = if (n.inner) dp(14f) else dp(22f)
        var x = n.x; val y = n.y
        if (!card && n.shakeAt > 0 && now - n.shakeAt < 400) { val t = (now - n.shakeAt) / 400f; x += dp(3f) * sin(t * 4 * PI.toFloat()) * (1 - t) }
        var s = n.scale
        if (!card && !Motion.reduced && !offline) s *= 1f + 0.015f * (1 - cos(2 * PI.toFloat() * (now % 4000) / 4000f + n.phase))
        val alpha = if (n.locked || n.spec.state == State.PAUSED) 0.5f else 1f
        c.save(); c.translate(x, y); c.scale(s, s)
        if (alpha < 1f) c.saveLayerAlpha(-r * 2, -r * 2, r * 2, r * 2, (alpha * 255).toInt())
        p.style = Paint.Style.FILL; p.color = Ui.GUNMETAL; c.drawCircle(0f, 0f, r, p)
        if (!card && n.flashAt > 0 && now - n.flashAt < 400) { p.color = Ui.alpha(n.flashColor, 0.8f * (1 - (now - n.flashAt) / 400f)); c.drawCircle(0f, 0f, r, p) }
        if (!card && n.pulseAt > 0 && now - n.pulseAt < 400) { p.color = Ui.alpha(n.pulseColor, 0.5f * (1 - (now - n.pulseAt) / 400f)); c.drawCircle(0f, 0f, r, p) }
        // logo, or the letter mark in the catalog colour
        val lg = n.logo
        val half = r / 2f
        if (lg != null) { val h = half.toInt(); lg.setBounds(-h, -h, h, h); lg.draw(c) }
        else {
            p.color = n.spec.color; c.drawCircle(0f, 0f, half, p)
            text.typeface = Fonts.inter(700); text.textSize = sp(if (n.inner) 9f else 12f); text.color = Color.WHITE; text.textAlign = Paint.Align.CENTER; text.letterSpacing = 0f
            c.drawText(n.spec.name.take(1).uppercase(), 0f, half * 0.39f, text)
        }
        // quota ring: track, then value arc (300deg from 120deg)
        val rr = r + if (n.inner) dp(2.5f) else dp(3.5f); val box = arcBox.apply { set(-rr, -rr, rr, rr) }
        stroke.strokeWidth = dp(2.5f); stroke.pathEffect = null
        if (n.locked) {
            stroke.strokeWidth = dp(1f); stroke.pathEffect = ringDash; stroke.color = Ui.STEEL_LO; c.drawCircle(0f, 0f, rr, stroke); stroke.pathEffect = null
        } else {
            stroke.color = Ui.alpha(Ui.STEEL_LO, 0.4f); c.drawArc(box, 120f, 300f, false, stroke)
            val broken = n.spec.state == State.BROKEN
            stroke.color = when { broken -> Ui.RED; n.spec.state == State.COOLING -> Ui.ORANGE; else -> n.spec.color }
            val frac = if (broken) 1f else if (card) n.arcTo.coerceAtLeast(0f) else n.arc(now)
            if (frac > 0.002f) c.drawArc(box, 120f, 300f * frac, false, stroke)
        }
        if (alpha < 1f) c.restore()
        c.restore()
        // label: name, then remaining
        val la = if (n.locked || n.spec.state == State.PAUSED) 0.6f else 1f
        text.textAlign = Paint.Align.CENTER; text.letterSpacing = 0f
        if (n.inner) return // the inner ring is too tight for labels: tap a node to see it
        val above = twoRings && n.y < py - dp(12f)
        text.typeface = Fonts.inter(600); text.textSize = sp(12f); text.color = Ui.alpha(Color.WHITE, la)
        c.drawText(n.spec.name, x, if (above) y - r - dp(19f) else y + r + dp(15f), text)
        text.typeface = Fonts.mono(); text.textSize = sp(11f)
        text.color = Ui.alpha(when (n.spec.state) { State.BROKEN -> Ui.RED; State.COOLING -> Ui.ORANGE; else -> Ui.SUB }, la)
        c.drawText(n.spec.label, x, if (above) y - r - dp(7f) else y + r + dp(28f), text)
    }

    private fun drawFlights(c: Canvas, now: Long) {
        for (f in flights.values) {
            if (f.lite) continue
            val n = f.node
            // waiting: a thin ring circles the node at one turn a second, for exactly as long as the provider takes
            if (n != null && f.waitFrom > 0 && now >= f.waitFrom) {
                stroke.strokeWidth = dp(1.5f); stroke.color = n.spec.color
                val rr = dp(30f); val start = ((now - f.waitFrom) % 1000) * 0.36f - 90f
                arcBox.set(n.x - rr, n.y - rr, n.x + rr, n.y + rr); c.drawArc(arcBox, start, 70f, false, stroke)
            }
            if (!f.pkt) continue
            var a = 1f; var size = f.pktSize
            if (f.pktFadeAt > 0) { val t = (now - f.pktFadeAt) / 160f; if (t >= 1f) continue; a = 1f - t; if (f.local && f.failedNode == null) size *= (1 - t) }
            pktXY(f, now); val x = qx; val y = qy
            val moving = now - f.m.start < f.m.dur
            if (moving) { // 18dp fading tail
                for (i in 1..5) {
                    val tt = travel.getInterpolation(((now - 14L * i - f.m.start).toFloat() / f.m.dur).coerceIn(0f, 1f))
                    p.color = Ui.alpha(Ui.BLUE, 0.35f * a * (1 - i / 6f))
                    c.drawCircle(quad(f.m.x0, f.m.cx, f.m.x1, tt), quad(f.m.y0, f.m.cy, f.m.y1, tt), dp(size / 2f) * (1 - i / 7f), p)
                }
            }
            p.color = Ui.alpha(Ui.BLUE, 0.35f * a); c.drawCircle(x, y, dp((size + 8f) / 2f), p)
            p.color = Ui.alpha(Color.WHITE, a); c.drawCircle(x, y, dp(size / 2f), p)
        }
        for (b in bursts) {
            val t = ((now - b.start) / 200f).coerceIn(0f, 1f)
            stroke.strokeWidth = dp(2f); stroke.color = Ui.alpha(b.color, 0.8f * (1 - t))
            c.drawCircle(b.x, b.y, dp(22f + 12f * t), stroke)
        }
    }

    private fun pos(pk: Pkt, now: Long): Pair<Float, Float> {
        val t = ((now - pk.start).toFloat() / pk.dur).coerceIn(0f, 1f)
        if (pk.orbit) {
            val e = easeOut.getInterpolation(t)
            val a = pk.a0 + (PI.toFloat() / 2) * e; val r = pk.r0 * (1 - e)
            return px + r * cos(a) to py + r * sin(a)
        }
        val e = travel.getInterpolation(t)
        return quad(pk.x0, pk.cx, pk.x1, e) to quad(pk.y0, pk.cy, pk.y1, e)
    }

    private fun drawPackets(c: Canvas, now: Long) {
        for (pk in pkts) {
            if (now < pk.start) continue
            posXY(pk, now); val x = qx; val y = qy
            val r = dp(pk.size / 2f)
            p.color = pk.color; c.drawCircle(x, y, r + if (pk.core) dp(0.8f) else 0f, p)
            if (pk.core) { p.color = Color.WHITE; c.drawCircle(x, y, r * 0.45f, p) }
        }
    }

    private fun drawFloaters(c: Canvas, now: Long) {
        text.typeface = Fonts.mono(); text.textSize = sp(13f); text.textAlign = Paint.Align.CENTER; text.letterSpacing = 0f
        for (f in floaters) {
            val t = ((now - f.start) / 900f).coerceIn(0f, 1f)
            text.color = Ui.alpha(f.color, 1f - t * t)
            c.drawText(f.text, f.x, f.y - dp(28f) * easeOut.getInterpolation(t), text)
        }
    }

    private fun engraved(color: Int = Ui.STEEL) {
        text.typeface = Fonts.inter(600); text.textSize = sp(11f); text.letterSpacing = 0.08f; text.color = color
    }

    private fun drawHud(c: Canvas, now: Long) {
        val inAir = flights.values.any { it.finishedAt == 0L }
        // top-left: MESH · LIVE, the dot blinks at 1 Hz while a request is in the air
        val dotOn = !inAir || Motion.reduced || (now / 500) % 2 == 0L
        p.color = if (offline) Ui.STEEL_LO else Ui.alpha(Ui.EMERALD, if (dotOn) 1f else 0.25f)
        c.drawCircle(dp(19f), dp(21f), dp(3f), p)
        engraved(); text.textAlign = Paint.Align.LEFT
        c.drawText(if (offline) "MESH · OFFLINE" else "MESH · LIVE", dp(28f), dp(25f), text)
        // top-right: requests answered in the last minute
        text.textAlign = Paint.Align.RIGHT
        val rpm = RouterEvents.perMinute(now)
        engraved(); val lbl = " REQ / MIN"; val lw = text.measureText(lbl)
        c.drawText(lbl, W - dp(16f), dp(25f), text)
        text.typeface = Fonts.mono(); text.letterSpacing = 0f; text.color = Ui.STEEL_HI; text.fontFeatureSettings = "tnum"
        c.drawText(rpm.toString(), W - dp(16f) - lw, dp(25f), text)
        text.fontFeatureSettings = null
        if (now - lastUnitAt < 5000) {
            engraved(Ui.STEEL); text.textAlign = Paint.Align.RIGHT
            val s = "= $lastUnit TOK"; c.drawText(s, W - dp(16f), dp(40f), text)
            p.color = Ui.EMERALD; c.drawCircle(W - dp(16f) - text.measureText(s) - dp(6f), dp(36f), dp(2.5f), p)
        }
        // centre, server off
        if (offline) {
            text.typeface = Fonts.inter(600); text.textSize = sp(15f); text.letterSpacing = -0.016f; text.color = Ui.BLUE; text.textAlign = Paint.Align.CENTER
            c.drawText("Start the core", px, py + dp(58f), text)
        }
        // bottom: ticker of the latest event (cross-fades 150 ms), and share
        val tx = dp(14f); val ty = H - dp(17f); val maxW = W - dp(14f) - dp(46f)
        text.typeface = Fonts.mono(); text.textSize = sp(11f); text.letterSpacing = -0.02f; text.textAlign = Paint.Align.LEFT
        val ft = ((now - tickerAt) / 150f).coerceIn(0f, 1f)
        if (ft < 0.5f && tickerPrev.isNotEmpty()) { text.color = Ui.alpha(tickerPrevColor, 1f - ft * 2); c.drawText(fit(tickerPrev, maxW), tx, ty, text) }
        val shown = ticker.ifEmpty { if (offline) "server off" else "waiting for a request" }
        text.color = Ui.alpha(if (ticker.isEmpty()) Ui.TERTIARY else tickerColor, if (ticker.isEmpty() || tickerPrev.isEmpty()) ft.coerceAtLeast(if (tickerPrev.isEmpty()) 1f else 0f) else ((ft - 0.5f) * 2).coerceIn(0f, 1f))
        c.drawText(fit(shown, maxW), tx, ty, text)
        drawShareGlyph(c, W - dp(26f), H - dp(22f))
    }

    private fun drawShareGlyph(c: Canvas, x: Float, y: Float) {
        stroke.color = Ui.BLUE; stroke.strokeWidth = dp(1.6f); stroke.pathEffect = null
        edgePath.reset()
        edgePath.moveTo(x - dp(5f), y - dp(3f)); edgePath.lineTo(x - dp(7f), y - dp(3f)); edgePath.lineTo(x - dp(7f), y + dp(8f))
        edgePath.lineTo(x + dp(7f), y + dp(8f)); edgePath.lineTo(x + dp(7f), y - dp(3f)); edgePath.lineTo(x + dp(5f), y - dp(3f))
        c.drawPath(edgePath, stroke)
        c.drawLine(x, y - dp(9f), x, y + dp(3f), stroke)
        c.drawLine(x - dp(3.5f), y - dp(5.5f), x, y - dp(9f), stroke); c.drawLine(x + dp(3.5f), y - dp(5.5f), x, y - dp(9f), stroke)
    }

    private fun drawCallout(c: Canvas) {
        val (l1, l2) = when {
            phoneSelected -> phoneCallout()
            selected != null -> selected!!.spec.callout1 to selected!!.spec.callout2
            else -> return
        }
        val ax = if (phoneSelected) px else selected!!.x
        val ay = if (phoneSelected) py else selected!!.y
        text.letterSpacing = 0f; text.textAlign = Paint.Align.LEFT
        text.typeface = Fonts.inter(600); text.textSize = sp(13f); val w1 = text.measureText(l1)
        text.typeface = Fonts.inter(400); text.textSize = sp(12f); val w2 = if (l2.isEmpty()) 0f else text.measureText(l2)
        val bw = min(W - dp(24f), max(w1, w2) + dp(24f)); val bh = if (l2.isEmpty()) dp(30f) else dp(46f)
        val above = ay - dp(40f) - bh > dp(30f)
        val top = if (above) ay - dp(38f) - bh else ay + dp(58f)
        val left = (ax - bw / 2).coerceIn(dp(12f), W - dp(12f) - bw)
        val rect = arcBox.apply { set(left, top, left + bw, top + bh) }
        p.color = Ui.alpha(Ui.GUNMETAL, 0.96f); c.drawRoundRect(rect, dp(10f), dp(10f), p)
        stroke.color = Ui.STEEL_LO; stroke.strokeWidth = dp(1f); c.drawRoundRect(rect, dp(10f), dp(10f), stroke)
        text.typeface = Fonts.inter(600); text.textSize = sp(13f); text.color = Color.WHITE
        c.drawText(fit(l1, bw - dp(24f)), left + dp(12f), top + dp(19f), text)
        if (l2.isNotEmpty()) {
            text.typeface = Fonts.inter(400); text.textSize = sp(12f); text.color = Ui.SUB2
            c.drawText(fit(l2, bw - dp(24f)), left + dp(12f), top + dp(36f), text)
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        return Color.rgb((Color.red(a) + (Color.red(b) - Color.red(a)) * u).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * u).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u).toInt())
    }

    // ---------------- touch ----------------

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val x = e.x; val y = e.y
            if (x > W - dp(52f) && y > H - dp(48f)) { Motion.tick(this@MeshView); onShare(); return true }
            val hit = hitNode(x, y)
            when {
                hit != null && hit.locked -> { Motion.tick(this@MeshView); select(null, false); onUnlock(hit.spec.id) }
                hit != null -> { Motion.tick(this@MeshView); select(if (selected === hit) null else hit, false) }
                hypot(x - px, y - py) < dp(40f) || (offline && abs(x - px) < dp(80f) && abs(y - py - dp(52f)) < dp(18f)) -> {
                    if (offline) onStartCore() else { Motion.tick(this@MeshView); select(null, !phoneSelected) }
                }
                else -> select(null, false)
            }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val hit = hitNode(e.x, e.y) ?: return
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            select(null, false)
            if (hit.locked) onUnlock(hit.spec.id) else onLongPress(hit.spec.id)
        }
    })

    private fun hitNode(x: Float, y: Float) = nodes.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) < if (it.inner) dp(22f) else dp(32f) }

    private fun select(n: Node?, phone: Boolean) {
        if (selected !== n) { selected?.tap?.to(1f); n?.tap?.to(1.12f) }
        selected = n; phoneSelected = phone
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent) = gestures.onTouchEvent(e) || super.onTouchEvent(e)

    // ---------------- visibility ----------------

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && !subscribed) {
            subscribed = true
            rebuild()
            RouterEvents.add(this)
            onShown()
            invalidate()
        } else if (!isVisible && subscribed) {
            subscribed = false
            RouterEvents.remove(this)
            flights.clear(); pool.addAll(pkts); pkts.clear(); trails.clear(); floaters.clear(); bursts.clear()
            nodes.forEach { it.active = 0; it.releasedAt = 0 }
            selected?.tap?.snap(1f); selected = null; phoneSelected = false
        }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); Motion.offDimmed(wake); removeCallbacks(breath); if (subscribed) { subscribed = false; RouterEvents.remove(this) } }

    /** Catch up from the event log without animating: requests still in the air, the ticker and the last path. */
    private fun rebuild() {
        flights.clear(); nodes.forEach { it.active = 0 }
        val now = System.currentTimeMillis()
        val log = RouterEvents.recent()
        for (e in log) apply(e, now, live = false)
        flights.values.removeAll { it.finishedAt > 0 || now - (it.done?.at ?: now) > 0 && it.done != null }
        // in-flight requests: the packet sits on the provider it is waiting for
        for (f in flights.values) {
            f.lite = false
            val n = f.node
            if (n != null) { f.pkt = f.waitFrom > 0; f.pktSize = 6f + 2f * log10(max(1, f.prompt).toFloat()); moveTo(f, now, n.x, n.y, n.x, n.y, n.x, n.y, 1); if (f.waitFrom > 0) f.waitFrom = now }
        }
        val last = log.lastOrNull { it is RouterEvents.Done || it is RouterEvents.Dead || it is RouterEvents.Fail }
        when (last) {
            is RouterEvents.Done -> {
                val path = log.filter { it.id == last.id && it is RouterEvents.Attempt }.map { (it as RouterEvents.Attempt).provider }
                val shown = path.map { if (it == RouterEvents.PHONE) "phone" else it }.distinct().ifEmpty { listOf(last.provider) }
                ticker = tickerLine(last, shown)
                tickerColor = if (last.fellBack) Ui.ORANGE else Ui.SUB2
                lastPath = path; lastFailed = log.filter { it.id == last.id && it is RouterEvents.Fail }.map { (it as RouterEvents.Fail).provider }.toSet()
            }
            is RouterEvents.Dead -> { ticker = "no provider could answer (${last.code})"; tickerColor = Ui.RED }
            is RouterEvents.Fail -> { ticker = "${last.provider} ${if (last.code > 0) "${last.code} " else ""}${short(last.reason)}"; tickerColor = Ui.ORANGE }
            else -> {}
        }
        tickerPrev = ""; tickerAt = 0
    }

    /** True when nothing has moved for [ms]: no request in the air and none landed lately. */
    fun idleFor(ms: Long): Boolean {
        val now = System.currentTimeMillis()
        if (flights.values.any { it.finishedAt == 0L }) return false
        val last = RouterEvents.recent().lastOrNull()?.at ?: 0L
        return now - last > ms
    }

    // ---------------- share card ----------------

    /** The mesh as it stands, all nodes lit and the last request's path frozen, on a forged plate (1080 x 1350). */
    fun card(hero: String, caption: String, line: String): Bitmap {
        val cw = 1080; val chh = 1350
        val bmp = Bitmap.createBitmap(cw, chh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        PlateDrawable(context, rivets = intArrayOf(0, 2, 3)).apply { setBounds(0, 0, cw, chh); draw(c) }
        val oldK = k; val ow = W; val oh = H
        val meshH = 860f
        k = cw / 380f
        layout(cw.toFloat(), meshH)
        c.save(); c.translate(0f, 40f)
        val now = System.currentTimeMillis()
        drawGrid(c, now)
        drawEdges(c, now, card = true)
        // the fallback chords of the last request, in orange
        val chain = lastPath.mapNotNull { id -> if (id == RouterEvents.PHONE) null else node(id) }
        stroke.strokeWidth = dp(1.5f); stroke.color = Ui.alpha(Ui.ORANGE, 0.85f)
        for (i in 0 until chain.size - 1) {
            val a = chain[i]; val b = chain[i + 1]
            val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2; val ox = mx - px; val oy = my - py; val ol = hypot(ox, oy).coerceAtLeast(1f)
            edgePath.reset(); edgePath.moveTo(a.x, a.y); edgePath.quadTo(mx + ox / ol * dp(24f), my + oy / ol * dp(24f), b.x, b.y); c.drawPath(edgePath, stroke)
        }
        drawPhone(c, now)
        nodes.forEach { drawNode(c, it, now, card = true) }
        engraved(); text.textAlign = Paint.Align.LEFT
        p.color = Ui.EMERALD; c.drawCircle(dp(19f), dp(21f), dp(3f), p)
        c.drawText("MESH · LIVE", dp(28f), dp(25f), text)
        c.restore()
        k = oldK; layout(ow, oh)
        // text block
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        tp.typeface = Fonts.inter(300); tp.textSize = 200f; tp.color = Color.WHITE; tp.letterSpacing = -0.022f; tp.fontFeatureSettings = "tnum"
        c.drawText(hero, cw / 2f, 1080f, tp)
        tp.fontFeatureSettings = null
        tp.typeface = Fonts.inter(400); tp.textSize = 46f; tp.color = Ui.SUB2; tp.letterSpacing = -0.01f
        c.drawText(caption, cw / 2f, 1150f, tp)
        tp.typeface = Fonts.inter(600); tp.textSize = 32f; tp.color = Ui.STEEL; tp.letterSpacing = 0.08f
        c.drawText(line.uppercase(), cw / 2f, 1210f, tp)
        // footer: the mark and the address of the project
        val ms = 44f / 404f; val mx = 380f; val my = 1268f
        val m = Path()
        fun poly(vararg v: Float) { m.moveTo(mx + v[0] * ms, my + v[1] * ms); var i = 2; while (i < v.size) { m.lineTo(mx + v[i] * ms, my + v[i + 1] * ms); i += 2 }; m.close() }
        poly(146f, 100f, 448f, 100f, 394f, 186f, 92f, 186f); poly(176f, 230f, 272f, 230f, 160f, 410f, 64f, 410f); poly(320f, 230f, 404f, 230f, 360f, 300f, 276f, 300f)
        val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = 20f * ms; color = Ui.BLUE }
        c.drawPath(m, mp)
        val tk = Path(); tk.moveTo(mx + 249 * ms, my + 344 * ms); tk.lineTo(mx + 317 * ms, my + 344 * ms); tk.lineTo(mx + 276 * ms, my + 410 * ms); tk.lineTo(mx + 208 * ms, my + 410 * ms); tk.close()
        mp.color = Ui.EMERALD; c.drawPath(tk, mp)
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Fonts.mono(); tp.textSize = 30f; tp.color = Ui.SUB2; tp.letterSpacing = 0f
        c.drawText("github.com/izevo/tokencast", mx + 60f, my + 37f, tp)
        return bmp
    }
}
