package dev.tokencast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** iOS switch geometry: 51x31dp track, 27dp thumb inset 2dp, #34C759 when on; thumb travels on a spring. */
class IosSwitch(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var pos = 0f      // 0 = off, 1 = on
    private var stretch = 0f  // thumb widens while pressed, like iOS
    private val sPos = Spring(0f, 0.35f, 0.78f) { pos = it; invalidate() }
    private val sStretch = Spring(0f, 0.25f, 1f) { stretch = it; invalidate() }
    private var listener: ((Boolean) -> Unit)? = null
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(3 * d, 0f, 1.5f * d, Color.argb(60, 0, 0, 0)) }
    private val r = RectF()
    private val on = Color.parseColor("#34C759"); private val off = Color.parseColor("#39393D")

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); isClickable = true; contentDescription = "switch" }

    var isChecked: Boolean = false
        set(v) { if (field != v) { field = v; sPos.to(if (v) 1f else 0f) } }

    /** Set without animation (first render). */
    fun setInitial(v: Boolean) { isChecked = v; sPos.snap(if (v) 1f else 0f) }

    fun onChange(l: (Boolean) -> Unit) { listener = l }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((55 * d).toInt(), (35 * d).toInt())

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { sStretch.to(1f); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_UP -> {
                sStretch.to(0f); isChecked = !isChecked
                Motion.tick(this); listener?.invoke(isChecked); performClick()
            }
            MotionEvent.ACTION_CANCEL -> sStretch.to(0f)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDraw(c: Canvas) {
        val ox = 2 * d; val oy = 2 * d
        val tw = 51 * d; val th = 31 * d
        track.color = blend(off, on, pos.coerceIn(0f, 1f))
        r.set(ox, oy, ox + tw, oy + th); c.drawRoundRect(r, th / 2, th / 2, track)
        val ts = 27 * d; val extra = 7 * d * stretch
        val travel = tw - 4 * d - ts - extra
        val x = ox + 2 * d + travel * pos
        r.set(x, oy + 2 * d, x + ts + extra, oy + 2 * d + ts)
        c.drawRoundRect(r, ts / 2, ts / 2, thumb)
    }

    private fun blend(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
}
