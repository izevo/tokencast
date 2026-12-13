package dev.tokencast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Text whose changed characters roll vertically, like iOS 17's numeric content transition:
 * digits going up roll up, going down roll down; unchanged characters stay still.
 */
class RollingText(ctx: Context, sizeSp: Float, color: Int = Color.WHITE, weight: String = "sans-serif-medium", bold: Boolean = true, w: Int = 0, tracking: Float = 0f) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizeSp * resources.displayMetrics.scaledDensity
        this.color = color
        typeface = if (w > 0) Typeface.create(Typeface.SANS_SERIF, w, false) else Typeface.create(weight, if (bold) Typeface.BOLD else Typeface.NORMAL)
        fontFeatureSettings = "tnum" // tabular digits so columns don't jitter
        letterSpacing = tracking / sizeSp
    }
    var gravityCenter = true
    private val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }
    private var cur = ""
    private var old = ""
    private var dirs = IntArray(0)
    private var start = 0L
    private val dur = 420L
    private val curve = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

    fun setColor(c: Int) { if (paint.color != c) { paint.color = c; invalidate() } }

    var text: String
        get() = cur
        set(v) {
            if (v == cur) return
            old = cur; cur = v
            val n = maxOf(old.length, cur.length)
            val a = old.padStart(n); val b = cur.padStart(n)
            val numOld = old.filter { it.isDigit() || it == '.' }.toDoubleOrNull()
            val numNew = cur.filter { it.isDigit() || it == '.' }.toDoubleOrNull()
            val up = if (numOld != null && numNew != null) numNew >= numOld else true
            dirs = IntArray(n) { i -> if (a[i] == b[i]) 0 else if (up) 1 else -1 }
            start = System.currentTimeMillis()
            if (paint.measureText(cur).toInt() + 2 > width) requestLayout()
            invalidate()
        }

    override fun onMeasure(w: Int, h: Int) {
        val fm = paint.fontMetrics
        val want = (paint.measureText(cur.ifEmpty { "0" }) + 2).toInt()
        setMeasuredDimension(resolveSize(want, w), (fm.descent - fm.ascent + 2).toInt())
    }

    override fun onDraw(c: Canvas) {
        val fm = paint.fontMetrics
        val base = -fm.ascent
        val lineH = fm.descent - fm.ascent
        val p = curve.getInterpolation(((System.currentTimeMillis() - start).toFloat() / dur).coerceIn(0f, 1f))
        val n = dirs.size
        val a = old.padStart(n); val b = cur.padStart(n)
        val total = paint.measureText(cur)
        var x = if (gravityCenter) (width - total) / 2f else 0f
        // draw right-aligned columns so width changes don't shuffle digits
        val skip = n - cur.length
        val rolling = p < 1f
        // While rolling, fade glyphs out over 6dp at the top and bottom instead of hard-clipping them.
        val layer = if (rolling) c.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null) else c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        val alpha0 = paint.alpha
        for (i in 0 until n) {
            val nc = b[i]; val oc = a[i]
            val cw = if (i < skip) 0f else paint.measureText(nc.toString())
            val d = dirs.getOrElse(i) { 0 }
            if (d == 0 || p >= 1f) {
                if (i >= skip) c.drawText(nc.toString(), x, base, paint)
            } else {
                val off = lineH * 0.7f
                paint.alpha = (alpha0 * (1 - p)).toInt()
                if (oc != ' ') c.drawText(oc.toString(), x, base - d * off * p, paint)
                paint.alpha = (alpha0 * p).toInt()
                if (i >= skip) c.drawText(nc.toString(), x, base + d * off * (1 - p), paint)
                paint.alpha = alpha0
            }
            x += cw
        }
        if (rolling) {
            val f = 6 * resources.displayMetrics.density / height
            mask.shader = android.graphics.LinearGradient(0f, 0f, 0f, height.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT), floatArrayOf(0f, f, 1 - f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), mask)
        }
        c.restoreToCount(layer)
        if (p < 1f) postInvalidateOnAnimation()
    }
}
