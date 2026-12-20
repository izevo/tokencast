package dev.tokencast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * The Core's plasma: a living orb drawn by a GPU shader (AGSL, Android 13+), inside CoreView's bezel.
 *  Off      – small, dim, grey, almost still.
 *  Loading  – emerald gathering from the rim (EMBER).
 *  Ready    – slow emerald breathing (REIGN).
 *  Writing  – emerald surge; speed and brightness follow tokens/sec (SURGE, blue streaks for cloud).
 * Every parameter moves on a spring, so state changes morph instead of switching.
 */
class OrbView(ctx: Context) : View(ctx) {

    enum class Mode { OFF, LOADING, READY, WRITING, PROBLEM }

    private val d = resources.displayMetrics.density
    private val t0 = System.nanoTime()
    private var phase = 0f          // integrated time, so changing speed never jumps
    private var lastFrame = 0L
    var mode = Mode.OFF; private set
    var radiusFrac = 0.30f

    // animated parameters
    private var energy = 0.05f; private var size = 0.72f; private var bright = 0.35f
    private var mix = 0f   // 0 = grey, 1 = colour
    private var waveStart = -10f
    private val cols = FloatArray(12) // 4 colours x rgb, current
    private val target = FloatArray(12)
    private val sEnergy = Spring(energy, 0.9f, 1f) { energy = it }
    private val sSize = Spring(size, 0.6f, 0.62f) { size = it }
    private val sBright = Spring(bright, 0.7f, 1f) { bright = it }
    private val sMix = Spring(mix, 0.8f, 1f) { mix = it }

    private val shader: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) runCatching { RuntimeShader(SRC) }.getOrNull() else null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG)

    init { setPalette(GREY); System.arraycopy(target, 0, cols, 0, 12) }

    /** Writing for a cloud provider: emerald base with blue streaks. */
    var cloud = false

    fun set(m: Mode, tps: Double?) {
        val speed = ((tps ?: 0.0) / 40.0).toFloat().coerceIn(0f, 1.2f)
        when (m) {
            Mode.OFF -> { sEnergy.to(0.04f); sSize.to(0.62f); sBright.to(0.28f); sMix.to(0f); setPalette(GREY) }
            Mode.LOADING -> { sEnergy.to(0.55f); sSize.to(0.8f); sBright.to(0.8f); sMix.to(1f); setPalette(EMBER) }
            Mode.READY -> { sEnergy.to(0.14f); sSize.to(0.86f); sBright.to(0.72f); sMix.to(1f); setPalette(REIGN) }
            Mode.WRITING -> { sEnergy.to(0.35f + 0.65f * speed); sSize.to(0.9f + 0.08f * speed.coerceAtMost(1f)); sBright.to(1.0f); sMix.to(1f); setPalette(if (cloud) SURGE_CLOUD else SURGE) }
            Mode.PROBLEM -> { sEnergy.to(0.2f); sSize.to(0.78f); sBright.to(0.7f); sMix.to(1f); setPalette(RED) }
        }
        if (m != mode && !(mode == Mode.READY && m == Mode.WRITING) && !(mode == Mode.WRITING && m == Mode.READY)) waveStart = (System.nanoTime() - t0) / 1e9f
        mode = m
        invalidate()
    }

    private fun setPalette(p: IntArray) = p.forEachIndexed { i, c ->
        target[i * 3] = Color.red(c) / 255f; target[i * 3 + 1] = Color.green(c) / 255f; target[i * 3 + 2] = Color.blue(c) / 255f
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) setMeasuredDimension(width, MeasureSpec.getSize(h))
        else setMeasuredDimension(width, (width * 0.92f).toInt().coerceAtMost((360 * d).toInt()))
    }

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1e9f).coerceAtMost(0.1f)
        lastFrame = now
        phase += dt * (0.25f + energy * 2.2f)
        // colours drift toward their targets (about 0.6 s)
        val k = (dt * 3.5f).coerceAtMost(1f)
        drift = 0f
        for (i in 0 until 12) { cols[i] += (target[i] - cols[i]) * k; drift = maxOf(drift, kotlin.math.abs(target[i] - cols[i])) }

        val w = width.toFloat(); val h = height.toFloat()
        val r = minOf(w, h) * radiusFrac * size
        val sh = shader
        if (sh != null) {
            sh.setFloatUniform("res", w, h)
            sh.setFloatUniform("t", phase)
            sh.setFloatUniform("wall", (now - t0) / 1e9f)
            sh.setFloatUniform("radius", r)
            sh.setFloatUniform("energy", energy)
            sh.setFloatUniform("bright", bright)
            sh.setFloatUniform("wave", ((now - t0) / 1e9f - waveStart))
            sh.setFloatUniform("c1", cols[0], cols[1], cols[2])
            sh.setFloatUniform("c2", cols[3], cols[4], cols[5])
            sh.setFloatUniform("c3", cols[6], cols[7], cols[8])
            sh.setFloatUniform("c4", cols[9], cols[10], cols[11])
            paint.shader = sh
            c.drawRect(0f, 0f, w, h, paint)
        } else {
            // Android 12 and older: a soft radial glow. One gradient of unit size, rebuilt only when the colour
            // changes; size and position come from its matrix.
            val col = Color.rgb((cols[0] * 255).toInt(), (cols[1] * 255).toInt(), (cols[2] * 255).toInt())
            val pr = r * (1f + 0.04f * kotlin.math.sin(phase * 3f)) * 1.8f
            val g = fbShader?.takeIf { fbColor == col } ?: RadialGradient(0f, 0f, 100f, intArrayOf(col, Color.argb(60, Color.red(col), Color.green(col), Color.blue(col)), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP).also { fbShader = it; fbColor = col; fallback.shader = it }
            fbMatrix.setScale(pr / 100f, pr / 100f); fbMatrix.postTranslate(w / 2, h / 2); g.setLocalMatrix(fbMatrix)
            c.drawCircle(w / 2, h / 2, pr, fallback)
        }
        scheduleNext()
    }

    // ---------------- frame pacing ----------------
    // Full frame rate only while something changes (a state morph, colours drifting, the ripple, loading or writing).
    // At rest: READY breathes at about 24 fps, OFF and PROBLEM at about 12. Nothing while hidden, dimmed (desk mode)
    // or with animations off.

    private var drift = 0f
    private var fbShader: RadialGradient? = null
    private var fbColor = 0
    private val fbMatrix = android.graphics.Matrix()
    private val nextFrame = Runnable { invalidate() }
    private val wake: () -> Unit = { lastFrame = 0L; invalidate() }

    private fun scheduleNext() {
        removeCallbacks(nextFrame)
        if (!isShown || windowVisibility != VISIBLE || Motion.still) { lastFrame = 0L; return }
        val wave = (System.nanoTime() - t0) / 1e9f - waveStart
        val changing = sEnergy.isRunning || sSize.isRunning || sBright.isRunning || sMix.isRunning || drift > 0.004f || wave < 1.3f ||
            mode == Mode.WRITING || mode == Mode.LOADING
        when {
            changing -> postInvalidateOnAnimation()
            mode == Mode.READY -> postDelayed(nextFrame, 41)
            else -> postDelayed(nextFrame, 83)
        }
    }

    override fun onVisibilityChanged(v: View, visibility: Int) { super.onVisibilityChanged(v, visibility); lastFrame = 0L; invalidate() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); lastFrame = 0L; if (visibility == VISIBLE) invalidate() else removeCallbacks(nextFrame) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); Motion.onDimmed(wake) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); Motion.offDimmed(wake); removeCallbacks(nextFrame) }

    companion object {
        private fun pal(vararg hex: String) = hex.map { Color.parseColor(it) }.toIntArray()
        // Apple Intelligence glow stops, as used by public SwiftUI recreations
        // Sovereign palettes: starting, ready, writing (phone), writing (cloud)
        val EMBER = pal("#0B6B45", "#19E28C", "#B8FFE0", "#0A84FF")
        val REIGN = pal("#062A1C", "#0B6B45", "#19E28C", "#0E3B2A")
        val SURGE = pal("#19E28C", "#7CFFCB", "#0A84FF", "#0B6B45")
        val SURGE_CLOUD = pal("#19E28C", "#0A84FF", "#64D2FF", "#0B6B45")
        val INTELLIGENCE = pal("#BC82F3", "#F5B9EA", "#8D9FFF", "#FF6778")
        val COOL = pal("#0A84FF", "#64D2FF", "#5E5CE6", "#30D5C8")
        val WARM = pal("#FF9F0A", "#FFD60A", "#FF6B3D", "#FFF1C1")
        val GREY = pal("#48484A", "#636366", "#3A3A3C", "#8E8E93")
        val RED = pal("#FF453A", "#FF6778", "#FF9F0A", "#FF2D55")

        private const val SRC = """
uniform float2 res;
uniform float t;
uniform float wall;
uniform float radius;
uniform float energy;
uniform float bright;
uniform float wave;
uniform float3 c1;
uniform float3 c2;
uniform float3 c3;
uniform float3 c4;

float blob(float2 p, float2 c, float s) { float2 q = p - c; return exp(-dot(q, q) * s); }

half4 main(float2 fc) {
    float2 uv = (fc - res * 0.5) / radius;      // 1.0 = orb edge
    float d = length(uv);
    float breathe = 1.0 + 0.025 * sin(wall * 1.6) * (1.0 - energy);
    d /= breathe;
    // Most of the view is empty corners: skip them before any of the expensive maths.
    float wr = 1.05 + wave * 1.6;
    // The glow falls off as exp(-k * distance); stop where it is below 1/255, so no edge ever shows.
    float k = 5.0 - 2.0 * energy;
    float cut = 1.0 + log(max((0.16 + 0.40 * energy) * bright * 255.0, 1.0)) / k;
    if (d > max(cut, 1.5) && (wave >= 1.2 || d > wr + 0.35)) return half4(0.0);
    float3 orb = float3(0.0);
    if (d < 1.0) {

    // liquid interior: domain-warped colour blobs orbiting on different paths
    float2 w = uv;
    float amp = 0.10 + 0.22 * energy;
    w += amp * float2(sin(uv.y * 2.7 + t * 1.3), cos(uv.x * 2.3 - t * 1.1));
    w += amp * 0.5 * float2(sin(uv.x * 4.1 - t * 1.7), cos(uv.y * 3.7 + t * 1.5));
    float3 col = c1 * blob(w, 0.55 * float2(cos(t * 0.9), sin(t * 1.1)), 2.2)
               + c2 * blob(w, 0.55 * float2(cos(t * 1.3 + 2.1), sin(t * 0.8 + 1.0)), 2.6)
               + c3 * blob(w, 0.60 * float2(cos(t * 0.7 + 4.2), sin(t * 1.2 + 3.0)), 2.0)
               + c4 * blob(w, 0.45 * float2(cos(t * 1.6 + 1.3), sin(t * 1.4 + 5.0)), 3.0);
    // additive light: overlaps brighten toward white softly, never muddy
    col = 1.0 - exp(-col * 0.9);
    float3 avg = (c1 + c2 + c3 + c4) * 0.25;
    col = max(col, avg * 0.55);                    // luminance floor: no dead patches
    // cap brightness by the brightest channel (keeps hue) instead of clamping each channel to grey
    float mx = max(col.r, max(col.g, col.b));
    col *= min(1.0, 0.85 / max(mx, 0.001));
    // keep at least 0.35 saturation even at peak brightness, so overlaps never flatten to white/grey
    mx = max(col.r, max(col.g, col.b));
    float mn = min(col.r, min(col.g, col.b));
    float sat = (mx - mn) / max(mx, 0.001);
    float lum = dot(col, float3(0.299, 0.587, 0.114));
    col = clamp(mix(float3(lum), col, max(1.2, 0.35 / max(sat, 0.08))), 0.0, 1.0);

    // light inside a soft sphere: gentle edge falloff, faint drifting sheen, no hard outline
    float edge = smoothstep(0.55, 1.0, d);
    float2 hl = uv - 0.35 * float2(-0.9 + 0.2 * sin(t * 0.4), -1.0 + 0.2 * cos(t * 0.3));
    float spec = exp(-dot(hl, hl) * 6.0) * 0.14;
    orb = (col * (0.92 + 0.25 * edge) + spec) * bright;
    }
    float inside = smoothstep(1.0, 0.94, d);

    // corona: a soft halo that opens away from the orb as it wakes and brightens with load
    float outside = max(d - 1.0, 0.0);
    float ang = atan(uv.y, uv.x);
    float3 haloCol = mix(c1, c3, 0.5 + 0.5 * sin(ang * 2.0 + t));
    float glow = exp(-outside * (5.0 - 2.0 * energy)) * (0.16 + 0.40 * energy) * bright * smoothstep(0.93, 1.0, d);
    // starts at the orb edge, peaks at 1.06R, gone by about 1.45R: no dark gap between orb and corona
    // (x * x, not pow(x, 2.0): pow is undefined for a negative base and turns into NaN on some GPUs)
    float cx = (d - 1.06) * 5.5;
    float corona = exp(-cx * cx) * smoothstep(0.93, 1.0, d) * (0.12 + 0.30 * energy) * bright * (0.7 + 0.3 * sin(ang + t * 1.3));

    // ripple: one soft wave that rolls outward when the state changes
    float rx = (d - wr) * 9.0;
    float rip = (wave < 1.2) ? exp(-rx * rx) * (1.0 - wave / 1.2) * 0.45 : 0.0;

    // everything outside the orb fades to zero before the view edge, so the glow is never boxed in
    float2 m = min(fc, res - fc);
    float fade = smoothstep(0.0, radius * 0.55, min(m.x, m.y));
    float outer = (glow + corona + rip) * fade;
    float3 rgb = orb * inside + haloCol * outer;
    float a = clamp(inside + outer, 0.0, 1.0);
    return half4(half3(rgb), half(a));
}
"""
    }
}
