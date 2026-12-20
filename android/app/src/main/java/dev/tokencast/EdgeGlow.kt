package dev.tokencast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View

/**
 * Emerald glow around the screen edge while the model writes (tokens landing), with a blue thread for traffic;
 * the colours travel around the edge and the glow thickens with tokens/sec.
 * Drawn by one GPU shader; does nothing on Android 12 and older.
 */
class EdgeGlow(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var level = 0f
    private val spring = Spring(0f, 0.7f, 1f) { level = it; invalidate() }
    private var phase = 0f
    private var last = 0L
    private val shader: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) runCatching { RuntimeShader(SRC) }.getOrNull() else null
    private val paint = Paint()

    init { isClickable = false; isFocusable = false }

    /** 0 = hidden, 1 = full glow. */
    fun intensity(v: Float) { if (kotlin.math.abs(spring.target - v) > 0.01f) spring.to(v.coerceIn(0f, 1f)) }

    private fun cornerPx(): Float {
        if (Build.VERSION.SDK_INT >= 31) {
            val rc = rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)
            if (rc != null && rc.radius > 0) return rc.radius.toFloat()
        }
        return 34f * d
    }

    override fun onDraw(c: Canvas) {
        val sh = shader ?: return
        if (level < 0.005f) { last = 0L; return }
        val now = System.nanoTime()
        if (last != 0L) phase += ((now - last) / 1e9f).coerceAtMost(0.05f) * (0.35f + 0.5f * level)
        last = now
        sh.setFloatUniform("res", width.toFloat(), height.toFloat())
        sh.setFloatUniform("t", phase)
        sh.setFloatUniform("level", level)
        sh.setFloatUniform("corner", cornerPx())
        sh.setFloatUniform("dp", d)
        paint.shader = sh
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        // Moves only while the model writes (level > 0); holds still when dimmed (desk mode) or animations are off.
        if (Motion.still || windowVisibility != VISIBLE) last = 0L else postInvalidateOnAnimation()
    }

    private val wake: () -> Unit = { last = 0L; invalidate() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); Motion.onDimmed(wake) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); Motion.offDimmed(wake) }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); last = 0L; if (visibility == VISIBLE) invalidate() }

    companion object {
        private const val SRC = """
uniform float2 res;
uniform float t;
uniform float level;
uniform float corner;
uniform float dp;

float3 pal(float x) {
    // six stops around the edge, looping
    float3 c0 = float3(0.098, 0.886, 0.549);  // 19E28C emerald
    float3 c1 = float3(0.486, 1.000, 0.796);  // 7CFFCB
    float3 c2 = float3(0.043, 0.420, 0.271);  // 0B6B45 emerald deep
    float3 c3 = float3(0.039, 0.518, 1.000);  // 0A84FF blue
    float3 c4 = float3(0.098, 0.886, 0.549);  // 19E28C
    float3 c5 = float3(0.722, 1.000, 0.878);  // B8FFE0
    float f = fract(x) * 6.0;
    float i = floor(f); float k = smoothstep(0.0, 1.0, f - i);
    float3 a = i < 1.0 ? c0 : i < 2.0 ? c1 : i < 3.0 ? c2 : i < 4.0 ? c3 : i < 5.0 ? c4 : c5;
    float3 b = i < 1.0 ? c1 : i < 2.0 ? c2 : i < 3.0 ? c3 : i < 4.0 ? c4 : i < 5.0 ? c5 : c0;
    return mix(a, b, k);
}

half4 main(float2 p) {
    // distance to the rounded screen edge (inside is negative)
    float2 h = res * 0.5;
    float2 q = abs(p - h) - (h - corner);
    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - corner;
    float inset = -dist / dp;                         // dp from the edge
    float ang = atan(p.y - h.y, p.x - h.x) / 6.2831853;
    float wob = 0.06 * sin(ang * 18.0 + t * 3.0);
    float3 col = pal(ang + t * 0.12 + wob);
    // four stacked strokes: sharp line + three softer glows, like the reference
    float w = 0.6 + 0.4 * level;
    float g = exp(-inset / (1.6 * w)) * 0.85 + exp(-inset / (7.0 * w)) * 0.40 + exp(-inset / (16.0 * w)) * 0.18;
    float a = clamp(g * level, 0.0, 0.85);
    return half4(half3(col * a), half(a));
}
"""
    }
}
