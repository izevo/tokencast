package dev.tokencast

import android.annotation.SuppressLint
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Apple-style spring, described the way SwiftUI does: [response] is roughly the time (s) to settle
 * one oscillation, [damping] 1 = no bounce, lower = more bounce. Steps a real mass-spring each frame,
 * so retargeting mid-flight keeps velocity (motion never jumps).
 */
class Spring(
    var value: Float,
    private val response: Float = 0.5f,
    private val damping: Float = 0.82f,
    private val onUpdate: (Float) -> Unit,
) : Choreographer.FrameCallback {
    var target = value; private set
    private var velocity = 0f
    private var last = 0L
    private var running = false

    fun to(t: Float) {
        target = t
        if (!running) { running = true; last = 0L; Choreographer.getInstance().postFrameCallback(this) }
    }

    fun snap(t: Float) { target = t; value = t; velocity = 0f; onUpdate(t) }

    override fun doFrame(now: Long) {
        val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 1f / 20f)
        last = now
        val k = (2f * Math.PI.toFloat() / response).let { it * it }      // stiffness for unit mass
        val c = 4f * Math.PI.toFloat() * damping / response                 // damping coefficient
        // two half-steps for stability at low frame rates
        repeat(2) {
            val h = dt / 2f
            val a = -k * (value - target) - c * velocity
            velocity += a * h; value += velocity * h
        }
        onUpdate(value)
        if (abs(value - target) < 0.0005f && abs(velocity) < 0.002f) {
            value = target; velocity = 0f; onUpdate(value); running = false
        } else Choreographer.getInstance().postFrameCallback(this)
    }
}

object Motion {
    /** Buttons and cards shrink slightly under the finger and spring back, like iOS. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scale: Float = 0.96f) {
        val s = Spring(1f, 0.3f, 0.7f) { v.scaleX = it; v.scaleY = it }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> s.to(scale)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> s.to(1f)
            }
            false
        }
    }

    fun tick(v: View) = v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    fun confirm(v: View) = v.performHapticFeedback(
        if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)

    /** SF Symbols-style bounce: quick squash then spring back. */
    fun bounce(v: View) {
        val s = Spring(0.82f, 0.35f, 0.5f) { v.scaleX = it; v.scaleY = it }
        v.scaleX = 0.82f; v.scaleY = 0.82f; s.to(1f)
    }

    /** Fade + rise in, used for one deliberate reveal per screen. */
    fun reveal(v: View, delayMs: Long = 0) {
        v.alpha = 0f; v.translationY = v.resources.displayMetrics.density * 14
        v.postDelayed({
            val s = Spring(0f, 0.55f, 0.85f) { p -> v.alpha = p.coerceIn(0f, 1f); v.translationY = (1 - p) * v.resources.displayMetrics.density * 14 }
            s.to(1f)
        }, delayMs)
    }

    fun ease(x: Float) = 1f - exp(-5f * x)
    fun clamp01(x: Float) = x.coerceIn(0f, 1f)
    fun dist(a: Float, b: Float) = sqrt(a * a + b * b)
}
