package dev.tokencast

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Apple-style spring, described the way SwiftUI does: [response] is roughly the time (s) to settle
 * one oscillation, [damping] 1 = no bounce, lower = more bounce. Steps a real mass-spring each frame,
 * so retargeting mid-flight keeps velocity (motion never jumps). With "Remove animations" on, it snaps.
 */
class Spring(
    var value: Float,
    private val response: Float = 0.5f,
    private val damping: Float = 0.82f,
    private val onUpdate: (Float) -> Unit,
) : Choreographer.FrameCallback {
    /** Build from a token: `Spring(0f, Motion.SNAPPY) { ... }`. */
    constructor(value: Float, spec: Motion.Spec, onUpdate: (Float) -> Unit) : this(value, spec.response, spec.damping, onUpdate)

    var target = value; private set
    private var velocity = 0f
    private var last = 0L
    private var running = false
    val isRunning get() = running

    fun to(t: Float) {
        target = t
        if (Motion.reduced) { snap(t); return }
        if (!running) { running = true; last = 0L; Choreographer.getInstance().postFrameCallback(this) }
    }

    fun snap(t: Float) {
        target = t; value = t; velocity = 0f
        if (running) { Choreographer.getInstance().removeFrameCallback(this); running = false }
        onUpdate(t)
    }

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
    /** A spring token: response (s) and damping. */
    data class Spec(val response: Float, val damping: Float)

    val PRESS = Spec(0.30f, 0.70f)     // touch-down scale 0.96
    val SNAPPY = Spec(0.35f, 0.86f)    // toggles, tab pill, tile state
    val STANDARD = Spec(0.50f, 0.82f)  // reveals, counters settling
    val BOUNCY = Spec(0.55f, 0.62f)    // reward moments: node ignites, core start
    val HEAVY = Spec(0.70f, 0.92f)     // plates, the bezel, sheets. Metal does not bounce.

    /** iOS sheet curve (500 ms), fades (200 ms), packet travel. */
    val SHEET_CURVE get() = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    val FADE_CURVE get() = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    val TRAVEL_CURVE get() = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    /** True when the user turned off animations in system settings: springs snap, shaders freeze. */
    @Volatile var reduced = false; private set
    fun init(ctx: Context) {
        reduced = runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }

    /** Buttons and cards shrink slightly under the finger and spring back, like iOS. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scale: Float = 0.96f) {
        val s = Spring(1f, PRESS) { v.scaleX = it; v.scaleY = it }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> s.to(scale)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> s.to(1f)
            }
            false
        }
    }

    /**
     * Ambient loops (orb, mesh, edge glow, core glint) stop posting frames while [still]. MainActivity.calm (desk mode
     * dimmed, or the app not on screen) is read directly, and MainActivity invalidates the window once when it clears.
     * [setDimmed] is an extra hook for any other host; listeners run on the main thread.
     */
    @Volatile var dimmed = false; private set
    private val dimListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun setDimmed(on: Boolean) { if (on != dimmed) { dimmed = on; dimListeners.forEach { it() } } }
    fun onDimmed(f: () -> Unit) { dimListeners.addIfAbsent(f) }
    fun offDimmed(f: () -> Unit) { dimListeners.remove(f) }
    /** Ambient (decorative, nothing changing) animation should not run: animations off, or the screen dimmed. */
    val still get() = reduced || dimmed || MainActivity.calm || !android.animation.ValueAnimator.areAnimatorsEnabled()

    // ---------------- haptics ----------------

    /** Tab change, segment, tile tap. */
    fun tick(v: View) = v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    /** Key accepted, copy, pair success. */
    fun confirm(v: View) = v.performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    /** Bad key, hold released early. */
    fun reject(v: View) = v.performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)

    private fun vibrator(v: View): Vibrator? = v.context.getSystemService(Vibrator::class.java)

    private fun compose(v: View, build: (VibrationEffect.Composition) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val vib = vibrator(v) ?: return false
        return runCatching {
            if (!vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD, VibrationEffect.Composition.PRIMITIVE_LOW_TICK, VibrationEffect.Composition.PRIMITIVE_TICK)) return false
            val comp = VibrationEffect.startComposition(); build(comp); vib.vibrate(comp.compose()); true
        }.getOrDefault(false)
    }

    /** The Core starts (or stops). */
    fun thud(v: View) {
        if (!compose(v) { it.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.8f) })
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Hold-to-stop filling: six low ticks rising 0.2 -> 1.0 over 600 ms. */
    fun ramp(v: View) {
        if (!compose(v) { c -> for (i in 0 until 6) c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.2f + 0.16f * i, if (i == 0) 0 else 100) })
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private var lastLand = 0L
    /** A request landed while the Router tab is visible. At most one per 400 ms. Honour the Settings switch at the caller. */
    fun land(v: View) {
        val now = System.currentTimeMillis(); if (now - lastLand < 400) return; lastLand = now
        if (!compose(v) { it.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.3f) })
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    // ---------------- small animations ----------------

    /** SF Symbols-style bounce: quick squash then spring back. */
    fun bounce(v: View) {
        val s = Spring(0.82f, 0.35f, 0.5f) { v.scaleX = it; v.scaleY = it }
        v.scaleX = 0.82f; v.scaleY = 0.82f; s.to(1f)
    }

    /** Fade + rise in, used for one deliberate reveal per screen. */
    fun reveal(v: View, delayMs: Long = 0) {
        if (reduced) return
        v.alpha = 0f; v.translationY = v.resources.displayMetrics.density * 14
        v.postDelayed({
            val s = Spring(0f, 0.55f, 0.85f) { p -> v.alpha = p.coerceIn(0f, 1f); v.translationY = (1 - p) * v.resources.displayMetrics.density * 14 }
            s.to(1f)
        }, delayMs)
    }

    /** 200 ms cross-fade of a view's alpha. */
    fun fade(v: View, to: Float, ms: Long = 200) {
        v.animate().alpha(to).setDuration(if (reduced) 0 else ms).setInterpolator(FADE_CURVE).start()
    }

    fun ease(x: Float) = 1f - exp(-5f * x)
    fun clamp01(x: Float) = x.coerceIn(0f, 1f)
    fun dist(a: Float, b: Float) = sqrt(a * a + b * b)
}
