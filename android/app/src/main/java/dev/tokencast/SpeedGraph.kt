package dev.tokencast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

/**
 * The last minute of writing speed, scrolling smoothly to the left like the Stocks app.
 * One sample per second; the newest point eases into place and pulses while the model writes.
 */
class SpeedGraph(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val samples = ArrayDeque<Float>()
    private val window = 60
    private var lastAt = 0L
    private var top = 10f
    private val topSpring = Spring(10f, 0.8f, 1f) { top = it; invalidate() }
    var accent = Color.parseColor("#64D2FF")
        set(v) { field = v; shaderFor = -1; invalidate() }
    private var shaderFor = -1

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2A2E"); strokeWidth = 1f * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#6E6E73"); textSize = 11f * d }
    private val path = Path(); private val area = Path()

    fun push(v: Float) {
        samples.addLast(v.coerceAtLeast(0f)); while (samples.size > window + 2) samples.removeFirst()
        lastAt = System.currentTimeMillis()
        val peak = (samples.maxOrNull() ?: 0f).coerceAtLeast(10f)
        topSpring.to(niceTop(peak))
        invalidate()
    }

    private fun niceTop(v: Float) = listOf(10f, 20f, 30f, 40f, 60f, 80f, 120f, 160f, 240f).firstOrNull { it >= v * 1.1f } ?: v * 1.2f

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (120 * d).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val padB = 16 * d; val gh = h - padB
        // two quiet guide lines with their values
        for (f in listOf(0.5f, 1f)) {
            val y = gh - gh * f * 0.9f
            c.drawLine(0f, y, w - 28 * d, y, grid)
            val v = "${(topSpring.target * f).toInt()}"
            c.drawText(v, w - label.measureText(v), y + 4 * d, label)
        }
        c.drawText("last minute", 0f, h - 2 * d, label)
        if (samples.size < 2) return
        if (shaderFor != accent) {
            shaderFor = accent
            fill.shader = LinearGradient(0f, 0f, 0f, gh, Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP)
            line.color = accent
            glow.color = Color.argb(50, Color.red(accent), Color.green(accent), Color.blue(accent))
            dot.color = accent
        }
        val frac = ((System.currentTimeMillis() - lastAt) / 1000f).coerceIn(0f, 1f)
        val step = (w - 28 * d) / (window - 1)
        val pts = samples.toList()
        val padR = 28 * d
        fun x(i: Int) = w - padR - (pts.size - 1 - i + frac) * step
        fun y(v: Float) = gh - gh * 0.9f * (v / top).coerceIn(0f, 1.05f)
        path.reset(); area.reset()
        for (i in pts.indices) {
            val px = x(i); val py = y(pts[i])
            if (i == 0) { path.moveTo(px, py) } else {
                val cx = (x(i - 1) + px) / 2
                path.cubicTo(cx, y(pts[i - 1]), cx, py, px, py)
            }
        }
        area.set(path); area.lineTo(x(pts.size - 1), gh); area.lineTo(x(0), gh); area.close()
        c.drawPath(area, fill); c.drawPath(path, glow); c.drawPath(path, line)
        val lx = x(pts.size - 1); val ly = y(pts.last())
        val live = pts.last() > 0.5f
        if (live) {
            val pulse = ((System.currentTimeMillis() % 1400) / 1400f)
            dot.alpha = ((1 - pulse) * 90).toInt(); c.drawCircle(lx, ly, (4 + 10 * pulse) * d, dot)
        }
        dot.alpha = 255; c.drawCircle(lx, ly, 3.6f * d, dot)
        if (live || frac < 1f) postInvalidateOnAnimation()
    }
}
