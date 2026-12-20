package dev.tokencast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import kotlin.math.hypot
import kotlin.math.min

/**
 * The Core: the one control on Home. The OrbView plasma sits in a Canvas-drawn steel bezel
 * (280dp, 22dp ring, 60 etched ticks, four clamp plates). Tap when off starts everything;
 * press and hold 600 ms when on stops it. A 3dp arc on the bezel's inner edge shows real progress.
 */
class CoreView(ctx: Context) : FrameLayout(ctx) {

    enum class State { OFF, STARTING, READY, WRITING, PROBLEM }

    val orb = OrbView(ctx)
    private val d = resources.displayMetrics.density
    var state = State.OFF; private set
    private var tps = 0.0
    /** Real progress 0..1 (model load, download, update), or null for none. */
    private var progress: Float? = null
    /** One slow emerald glint across the bezel every 4 s while off (first run). */
    var glint = false
        set(v) { field = v; invalidate() }

    var onStart: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    /** Temporary text for the state line ("Keep holding to stop", "Hold to stop"); null restores it. */
    var onHint: ((String?) -> Unit)? = null
    /** TalkBack: stop is a double-tap followed by a confirm dialog the host shows. */
    var onA11yStop: (() -> Unit)? = null

    // geometry
    private val outerR get() = 140 * d
    private val ring = 22 * d
    private val innerR get() = outerR - ring
    private var cx = 0f; private var cy = 0f

    // paints
    private val bezel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ring }
    private val edgeHi = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = Color.argb(30, 255, 255, 255) }
    private val lip = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Color.argb(178, 0, 0, 0) }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = d; strokeCap = Paint.Cap.BUTT }
    private val clamp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clampEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = Ui.alpha(Ui.STEEL, 0.6f) }
    private val rivet = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shock = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val oval = RectF()

    // animated values
    private var glowA = 0f
    private val sGlow = Spring(0f, Motion.STANDARD) { glowA = it; invalidate() }
    private var shown = 0f   // displayed progress (springs toward the real value)
    private val sProg = Spring(0f, Motion.STANDARD) { shown = it; invalidate() }
    private var hold = 0f
    private val sHold = Spring(0f, Motion.SNAPPY) { hold = it; invalidate() }
    private val sScale = Spring(1f, Motion.BOUNCY) { scaleX = it; scaleY = it }
    private var shockAt = 0L
    private var flashAt = 0L; private var flashColor = Ui.ORANGE
    private var lapAt = 0L; private var lapColor = Ui.BLUE
    private val t0 = System.currentTimeMillis()

    init {
        setWillNotDraw(false)
        clipChildren = false; clipToPadding = false
        addView(orb, LayoutParams(-1, -1))
        isClickable = true; isFocusable = true
        contentDescription = "Start server"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = (330 * d).toInt()
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        cx = w / 2f; cy = h / 2f
        // The plasma fills the well at its largest; its corona spills past the bezel as the underglow.
        orb.radiusFrac = innerR / (min(w, h) * 0.9f)
        val colors = intArrayOf(Ui.STEEL_LO, Ui.STEEL_HI, Ui.STEEL_LO, Color.parseColor("#2A2D31"), Ui.STEEL_LO)
        bezel.shader = SweepGradient(cx, cy, colors, floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)).apply {
            setLocalMatrix(Matrix().apply { setRotate(135f, cx, cy) })   // highlight at the top-left
        }
        clamp.shader = LinearGradient(0f, -7 * d, 0f, 7 * d, Ui.STEEL_LO, Color.parseColor("#2A2D31"), Shader.TileMode.CLAMP)
        // Built once per size: the underglow in both colours (its strength comes from the paint's alpha), and the
        // rivet, which is the same in each clamp's own coordinates.
        val gr = minOf(outerR * 1.4f, cy, cx)
        fun under(col: Int) = RadialGradient(cx, cy, gr, intArrayOf(col, Ui.alpha(col, 0.35f), Color.TRANSPARENT),
            floatArrayOf(outerR / gr * 0.8f, (outerR / gr + 1f) / 2f, 1f), Shader.TileMode.CLAMP)
        glowGreen = under(Ui.EMERALD); glowRed = under(Ui.RED); glowR = gr
        val rm = outerR - ring / 2; val r = 2.5f * d
        rivet.shader = RadialGradient(rm - r * 0.4f, -r * 0.4f, r * 1.6f, Ui.STEEL_HI, Ui.STEEL_LO, Shader.TileMode.CLAMP)
    }
    private var glowGreen: Shader? = null
    private var glowRed: Shader? = null
    private var glowR = 0f

    /** Update from the host's 1 s tick. [p] is real progress (0..1) or null. */
    fun set(s: State, tpsNow: Double = 0.0, p: Float? = null) {
        val was = state
        state = s; tps = tpsNow
        orb.set(when (s) {
            State.OFF -> OrbView.Mode.OFF; State.STARTING -> OrbView.Mode.LOADING; State.READY -> OrbView.Mode.READY
            State.WRITING -> OrbView.Mode.WRITING; State.PROBLEM -> OrbView.Mode.PROBLEM
        }, if (s == State.WRITING) tpsNow else null)
        val speed = (tpsNow / 60.0).toFloat().coerceIn(0f, 1f)
        sGlow.to(when (s) { State.OFF -> 0f; State.STARTING -> 0.14f; State.READY -> 0.22f; State.WRITING -> 0.22f + 0.18f * speed; State.PROBLEM -> 0.14f })
        if (p != progress) { progress = p; if (p == null) sProg.snap(0f) else sProg.to(p.coerceIn(0f, 1f)) }
        contentDescription = if (s == State.OFF) "Start server" else "Stop server, double-tap and hold"
        if (was != State.OFF && s == State.OFF) { sHold.snap(0f) }
        invalidate()
    }

    /** Fell back or failed: the arc flashes once in [c]. */
    fun flash(c: Int) { flashColor = c; flashAt = System.currentTimeMillis(); invalidate() }

    /** A cloud provider answered: a 40deg arc in its colour circles the bezel once. */
    fun lap(c: Int) { lapColor = c; lapAt = System.currentTimeMillis(); invalidate() }

    /** A cloud provider is streaming right now: blue streaks in the plasma, its colour circling the bezel once a second. */
    var cloudColor: Int? = null
        set(v) {
            field = v; orb.cloud = v != null
            if (v != null) { if (System.currentTimeMillis() - lapAt > 1000) lap(v) else lapColor = v }
            invalidate()
        }

    /** Start feedback: thud, bounce, a shock ring leaving the bezel. */
    fun ignite() {
        Motion.thud(this)
        sScale.snap(0.94f); sScale.to(1f)
        shockAt = System.currentTimeMillis(); invalidate()
    }

    // ---------------- touch ----------------

    private var downAt = 0L
    private var holding = false
    private val holdTick = object : Runnable {
        override fun run() {
            if (!holding) return
            val h = ((System.currentTimeMillis() - downAt) / 600f).coerceIn(0f, 1f)
            sHold.snap(h)
            if (h >= 1f) {
                holding = false
                Motion.thud(this@CoreView); onHint?.invoke(null)
                onStop?.invoke()
                postDelayed({ sHold.to(0f) }, 300)
            } else postOnAnimation(this)
        }
    }

    private fun inCore(x: Float, y: Float) = hypot(x - cx, y - cy) <= outerR + 8 * d

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val on = state != State.OFF
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!inCore(e.x, e.y)) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                downAt = System.currentTimeMillis()
                if (on) { holding = true; onHint?.invoke("Keep holding to stop"); Motion.ramp(this); postOnAnimation(holdTick) }
                else sScale.to(0.96f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val inside = e.actionMasked == MotionEvent.ACTION_UP && inCore(e.x, e.y)
                if (on) {
                    if (holding) {
                        holding = false; removeCallbacks(holdTick); sHold.to(0f)
                        val quick = System.currentTimeMillis() - downAt < 250
                        if (quick) {
                            // A single tap while on never stops: pulse and explain.
                            sScale.snap(0.97f); sScale.to(1f); Motion.tick(this)
                            onHint?.invoke("Hold to stop")
                            postDelayed({ onHint?.invoke(null) }, 2000)
                        } else { Motion.reject(this); onHint?.invoke(null) }
                    }
                } else {
                    sScale.to(1f)
                    if (inside) { ignite(); onStart?.invoke(); performClick() }
                }
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        val a11y = context.getSystemService(AccessibilityManager::class.java)
        if (a11y?.isTouchExplorationEnabled == true) {
            if (state == State.OFF) { ignite(); onStart?.invoke() } else onA11yStop?.invoke()
        }
        return true
    }

    // ---------------- drawing ----------------

    override fun dispatchDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        var animating = false
        // underglow behind the core, 1.4x its radius
        if (glowA > 0.005f && glowR > 0f) {
            // never wider than the view, so the glow is never boxed in by its edges
            glow.shader = if (state == State.PROBLEM) glowRed else glowGreen
            glow.color = Color.BLACK; glow.alpha = (glowA.coerceIn(0f, 1f) * 255).toInt()
            c.drawCircle(cx, cy, glowR, glow)
        }
        // the well
        glow.shader = null; glow.color = Ui.IRON
        c.drawCircle(cx, cy, innerR, glow)
        super.dispatchDraw(c)

        // bezel ring
        val rm = outerR - ring / 2
        c.drawCircle(cx, cy, rm, bezel)
        c.drawCircle(cx, cy, outerR - d / 2, edgeHi)
        c.drawCircle(cx, cy, innerR + d, lip)

        // 60 etched ticks
        val p = shown
        for (i in 0 until 60) {
            val major = i % 6 == 0
            val len = (if (major) 8 else 5) * d
            val ang = Math.toRadians(i * 6.0 - 90.0)
            val col = when (state) {
                State.OFF -> Ui.alpha(Ui.STEEL_LO, 0.55f)
                State.STARTING -> if (progress != null && i / 60f < p) Ui.EMERALD else Ui.STEEL_LO
                State.PROBLEM -> if (nearClamp(i)) Ui.RED else Ui.STEEL_LO
                else -> if (major) Ui.STEEL else Ui.alpha(Ui.STEEL, 0.75f)
            }
            tick.color = col
            val r0 = outerR - 4 * d; val r1 = r0 - len
            val cs = Math.cos(ang).toFloat(); val sn = Math.sin(ang).toFloat()
            c.drawLine(cx + cs * r0, cy + sn * r0, cx + cs * r1, cy + sn * r1, tick)
        }

        // glint (first run): a soft emerald highlight crossing the bezel every 4 s
        if (glint && state == State.OFF && !Motion.still) {
            val inCycle = (now - t0) % 4000
            val ph = inCycle / 1200f
            if (ph < 1f) {
                val center = -135f + ph * 180f
                oval.set(cx - rm, cy - rm, cx + rm, cy + rm)
                arc.strokeCap = Paint.Cap.BUTT; arc.strokeWidth = ring * 0.8f
                for (k in -6..6) {
                    arc.color = Ui.alpha(Ui.EMERALD, 0.22f * (1f - kotlin.math.abs(k) / 7f) * kotlin.math.sin(ph * Math.PI).toFloat())
                    c.drawArc(oval, center + k * 3f, 3.2f, false, arc)
                }
                arc.strokeCap = Paint.Cap.ROUND; arc.strokeWidth = 3 * d
                animating = true
            } else {
                // between glints nothing moves: sleep until the next one starts
                removeCallbacks(nextGlint); postDelayed(nextGlint, 4000 - inCycle)
            }
        }

        // four clamp plates straddling the ring
        for (a in floatArrayOf(45f, 135f, 225f, 315f)) {
            c.save(); c.translate(cx, cy); c.rotate(a)
            oval.set(rm - 13 * d, -7 * d, rm + 13 * d, 7 * d)
            c.drawRoundRect(oval, 2 * d, 2 * d, clamp); c.drawRoundRect(oval, 2 * d, 2 * d, clampEdge)
            c.drawCircle(rm, 0f, 2.5f * d, rivet)
            c.restore()
        }

        // progress arc on the inner edge: real progress, or hold-to-stop draining in orange
        val ar = innerR + 3.5f * d
        oval.set(cx - ar, cy - ar, cx + ar, cy + ar)
        if (hold > 0.001f) {
            arc.color = Ui.ORANGE
            c.drawArc(oval, -90f, -360f * (1f - hold), false, arc)
            animating = true
        } else if (progress != null && p > 0.001f) {
            arc.color = Ui.EMERALD
            c.drawArc(oval, -90f, 360f * p, false, arc)
        }
        // flash (fell back)
        val fa = 1f - (now - flashAt) / 600f
        if (fa in 0f..1f) { arc.color = Ui.alpha(flashColor, fa); c.drawCircle(cx, cy, ar, arc); animating = true }
        // cloud lap: 40deg arc in the provider's colour, once round in a second
        val la = (now - lapAt) / 1000f
        if (la > 1f && cloudColor != null) { lapAt = now; animating = true }
        if (la in 0f..1f) {
            oval.set(cx - rm, cy - rm, cx + rm, cy + rm)
            arc.color = Ui.alpha(lapColor, 0.9f * (1f - la * 0.5f)); arc.strokeWidth = 4 * d
            c.drawArc(oval, -90f + la * 360f - 40f, 40f, false, arc)
            arc.strokeWidth = 3 * d; animating = true
        }
        // shock ring leaving the bezel on start
        val sa = (now - shockAt) / 600f
        if (sa in 0f..1f) {
            val e = 1f - (1f - sa) * (1f - sa)
            shock.color = Ui.alpha(Ui.EMERALD, 0.6f * (1f - sa))
            c.drawCircle(cx, cy, (140 + 120 * e) * d, shock); animating = true
        }
        if (animating) postInvalidateOnAnimation()
    }

    private val nextGlint = Runnable { invalidate() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(nextGlint) }

    private fun nearClamp(i: Int) = NEAR_CLAMP[i]
    private companion object {
        val NEAR_CLAMP = BooleanArray(60).also { a -> intArrayOf(7, 8, 22, 23, 37, 38, 52, 53).forEach { a[it] = true } }
    }
}
