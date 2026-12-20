package dev.tokencast

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/** Bubble shape: 18dp corners, with the sender-side corners tightened to 6dp for runs and the tail. */
fun bubbleBg(u: Ui, color: Int, mine: Boolean, first: Boolean): GradientDrawable {
    val big = u.dp(Ui.R_BUBBLE).toFloat(); val small = u.dp(6).toFloat()
    // order: TL, TR, BR, BL (x,y pairs)
    val tl: Float; val tr: Float; val br: Float; val bl: Float
    if (mine) { tl = big; bl = big; tr = if (first) big else small; br = small }
    else { tr = big; br = big; tl = if (first) big else small; bl = small }
    return GradientDrawable().apply { setColor(color); cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl) }
}

/** Lets a child take at most [frac] of the parent's width, wrapping its content below that. */
class MaxWidth(ctx: Context, var frac: Float) : FrameLayout(ctx) {
    override fun onMeasure(w: Int, h: Int) {
        val avail = MeasureSpec.getSize(w)
        super.onMeasure(MeasureSpec.makeMeasureSpec((avail * frac).toInt(), MeasureSpec.AT_MOST), h)
    }
}

/** Three dots, one wave every 1.2 s: the model has the message and has not answered yet. */
class TypingDots(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.SUB2 }
    private val t0 = System.currentTimeMillis()
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val r = 3.5f * d; val gap = 11f * d
        val cx = width / 2f; val cy = height / 2f
        val t = ((System.currentTimeMillis() - t0) % 1200) / 1200f
        for (i in 0..2) {
            val ph = ((t - i * 0.16f) + 1f) % 1f
            val k = if (ph < 0.4f) sin(ph / 0.4f * PI).toFloat() else 0f
            p.alpha = (90 + 165 * k).toInt()
            c.drawCircle(cx + (i - 1) * gap, cy - k * 3f * d, r, p)
        }
        if (isAttachedToWindow && visibility == VISIBLE) postInvalidateOnAnimation()
    }
}

/** Small line glyphs for the reply actions, drawn so they stay crisp and tintable without new assets. */
class Glyph(ctx: Context, var kind: String, var tint: Int = Ui.SUB) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val s = 18f * d; val ox = (width - s) / 2f; val oy = (height - s) / 2f
        fun x(v: Float) = ox + v / 24f * s
        fun y(v: Float) = oy + v / 24f * s
        p.color = tint; p.strokeWidth = 1.9f * d
        path.reset()
        when (kind) {
            "copy" -> {
                c.drawRoundRect(RectF(x(8f), y(8f), x(20f), y(20f)), 2.5f * d, 2.5f * d, p)
                path.moveTo(x(16f), y(5.5f)); path.lineTo(x(16f), y(5f)); path.quadTo(x(16f), y(4f), x(15f), y(4f))
                path.lineTo(x(5f), y(4f)); path.quadTo(x(4f), y(4f), x(4f), y(5f)); path.lineTo(x(4f), y(15f))
                path.quadTo(x(4f), y(16f), x(5f), y(16f)); path.lineTo(x(5.5f), y(16f))
                c.drawPath(path, p)
            }
            "regen" -> {
                c.drawArc(RectF(x(4.5f), y(4.5f), x(19.5f), y(19.5f)), -60f, 300f, false, p)
                path.moveTo(x(15.5f), y(2.8f)); path.lineTo(x(16.3f), y(6.6f)); path.lineTo(x(12.5f), y(7.4f))
                c.drawPath(path, p)
            }
            "check" -> { path.moveTo(x(5f), y(12.5f)); path.lineTo(x(10f), y(17.5f)); path.lineTo(x(19f), y(6.5f)); c.drawPath(path, p) }
            "down" -> { path.moveTo(x(12f), y(5f)); path.lineTo(x(12f), y(19f)); path.moveTo(x(6f), y(13f)); path.lineTo(x(12f), y(19f)); path.lineTo(x(18f), y(13f)); c.drawPath(path, p) }
            "chev" -> { p.strokeWidth = 1.6f * d; path.moveTo(x(7f), y(9.5f)); path.lineTo(x(12f), y(14.5f)); path.lineTo(x(17f), y(9.5f)); c.drawPath(path, p) }
        }
    }
}

/**
 * The context meter: a 3dp bar and a right-aligned label, colour by fill
 * (EMERALD under 70%, ORANGE to 90%, RED above). Bar and colour move on springs / a 300 ms cross-fade.
 */
class MeterBar(ctx: Context) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.alpha(Color.WHITE, 0.12f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var frac = 0f
    private var color = Ui.EMERALD
    private val spring = Spring(0f, Motion.STANDARD) { frac = it; invalidate() }
    private var colorAnim: android.animation.ValueAnimator? = null

    fun set(f: Float, animate: Boolean = true) {
        val t = f.coerceIn(0f, 1f)
        if (animate) spring.to(t) else spring.snap(t)
        val want = when { t >= 0.9f -> Ui.RED; t >= 0.7f -> Ui.ORANGE; else -> Ui.EMERALD }
        if (want != color && colorAnim?.isRunning != true) {
            val from = color
            colorAnim = android.animation.ValueAnimator.ofArgb(from, want).apply {
                duration = if (animate && !Motion.reduced) 300 else 0
                addUpdateListener { color = it.animatedValue as Int; invalidate() }
                start()
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val r = h / 2
        c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, track)
        val w = width * frac
        if (w > 0.5f) { fill.color = color; c.drawRoundRect(0f, 0f, max(w, h), h, r, r, fill) }
    }
}

/** A context window: 8192 -> 8K, 131072 -> 128K (the way model cards say it); other sizes as [kTokens]. */
fun kWindow(n: Int): String = if (n >= 1024 && n % 1024 == 0) "${n / 1024}K" else kTokens(n)

/** 6.2K, 128K, 812. */
fun kTokens(n: Int): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    n >= 10_000 -> "${(n + 500) / 1000}K"
    n >= 1000 -> String.format(java.util.Locale.US, "%.1fK", n / 1000.0).replace(".0K", "K")
    else -> n.toString()
}

fun copyText(ctx: Context, s: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("TokenCast", s))
}

/**
 * Light Markdown for assistant replies: bold, italic, inline code, lists, headings, links, and fenced code blocks
 * (IRON plate, language label, Copy). Tables show as monospace text. Re-rendering while streaming reuses the
 * views already there, so earlier blocks never re-lay out.
 */
class MdView(private val ctx: Context, private val u: Ui) : LinearLayout(ctx) {
    init { orientation = VERTICAL }

    private data class Block(val kind: String, val text: String, val lang: String = "")
    /** A block view's kind and the source it shows now: an unchanged block is not re-parsed or re-laid out. */
    private class Shown(val kind: String) { var src: String? = null }
    var textColor = Color.WHITE
    var onLongPress: (() -> Unit)? = null

    fun set(src: String) {
        val blocks = parse(src)
        for (i in blocks.indices) {
            val b = blocks[i]
            val existing = getChildAt(i)
            if (existing != null && (existing.tag as? Shown)?.kind == b.kind) bind(existing, b)
            else {
                while (childCount > i) removeViewAt(i)
                val v = make(b); v.tag = Shown(b.kind); bind(v, b)
                addView(v, LayoutParams(if (b.kind == "code") -1 else -2, -2).apply { if (i > 0) topMargin = u.dp(8) })
            }
        }
        while (childCount > blocks.size) removeViewAt(childCount - 1)
    }

    fun recolor(c: Int) { textColor = c; for (i in 0 until childCount) (getChildAt(i) as? TextView)?.setTextColor(c) }

    private fun parse(src: String): List<Block> {
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        fun flush(kind: String = "text") { if (para.isNotBlank()) out += Block(kind, para.toString().trimEnd('\n')); para.setLength(0) }
        val lines = src.split('\n')
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            val fence = if ("```" in l) FENCE.find(l) else null
            if (fence != null) {
                flush()
                val lang = fence.groupValues[1]
                val code = StringBuilder(); i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) { if (code.isNotEmpty()) code.append('\n'); code.append(lines[i]); i++ }
                out += Block("code", code.toString(), lang); i++; continue
            }
            if (l.trimStart().startsWith("|")) {
                flush()
                val t = StringBuilder()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) { if (t.isNotEmpty()) t.append('\n'); t.append(lines[i].trim()); i++ }
                out += Block("table", t.toString()); continue
            }
            para.append(l).append('\n'); i++
        }
        flush()
        return out
    }

    private fun make(b: Block): View = when (b.kind) {
        "code" -> {
            val box = LinearLayout(ctx).apply { orientation = VERTICAL; background = u.round(Ui.IRON, u.dp(10)) }
            val head = u.hbox().apply { setPadding(u.dp(12), u.dp(6), u.dp(4), 0) }
            head.addView(u.t("", Type.ENGRAVED, Ui.STEEL), LayoutParams(0, -2, 1f))
            head.addView(u.t("Copy", Type.FOOTNOTE, Ui.BLUE).apply {
                setPadding(u.dp(10), u.dp(6), u.dp(10), u.dp(6))
                setOnClickListener { v ->
                    copyText(ctx, ((box.getChildAt(1) as HorizontalScrollView).getChildAt(0) as TextView).text.toString()); Motion.confirm(v)
                    (v as TextView).text = "Copied"; v.postDelayed({ v.text = "Copy" }, 1200)
                }
            })
            box.addView(head)
            val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            hs.addView(u.t("", Type.MONO, Color.parseColor("#E5E5EA")).apply { setPadding(u.dp(12), u.dp(2), u.dp(12), u.dp(10)) })
            box.addView(hs)
            box
        }
        "table" -> u.t("", Type.MONO, textColor)
        else -> u.t("", Type.BODY, textColor).apply { movementMethod = android.text.method.LinkMovementMethod.getInstance() }
    }

    private fun bind(v: View, b: Block) {
        val shown = v.tag as? Shown
        if (shown != null && shown.src == b.text && b.kind != "code") return
        shown?.src = b.text
        when (b.kind) {
            "code" -> {
                val box = v as LinearLayout
                val head = box.getChildAt(0) as LinearLayout
                (head.getChildAt(0) as TextView).text = b.lang.ifEmpty { "code" }
                val t = (box.getChildAt(1) as HorizontalScrollView).getChildAt(0) as TextView
                if (t.text.toString() != b.text) t.text = b.text
            }
            "table" -> (v as TextView).let { if (it.text.toString() != b.text) it.text = b.text }
            else -> (v as TextView).text = inline(b.text)
        }
        v.setOnLongClickListener { onLongPress?.invoke(); onLongPress != null }
    }

    /** **bold**, *italic*, _italic_, `code`, # headings, - / * / 1. lists, bare links. */
    private fun inline(src: String): CharSequence {
        val sb = SpannableStringBuilder()
        src.split('\n').forEachIndexed { li, raw ->
            if (li > 0) sb.append('\n')
            var line = raw
            val lineStart = sb.length
            val heading = HEADING.find(line)
            if (heading != null) line = line.substring(heading.range.last + 1)
            val bullet = BULLET.find(line)
            val number = if (bullet == null) NUMBER.find(line) else null
            var indent = 0
            if (bullet != null) { sb.append("•  "); indent = 1; line = line.substring(bullet.range.last + 1) }
            else if (number != null) { sb.append(number.groupValues[2]).append("  "); indent = 1; line = line.substring(number.range.last + 1) }
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                val bold = line.startsWith("**", i) || line.startsWith("__", i)
                val code = ch == '`'
                val ital = !bold && (ch == '*' || (ch == '_' && (i == 0 || !line[i - 1].isLetterOrDigit()))) && i + 1 < line.length && line[i + 1] != ' '
                val close = when {
                    bold -> line.indexOf(line.substring(i, i + 2), i + 2)
                    code -> line.indexOf('`', i + 1)
                    ital -> line.indexOf(ch, i + 1)
                    else -> -1
                }
                if ((bold || code || ital) && close > i + (if (bold) 2 else 1)) {
                    val inner = line.substring(i + if (bold) 2 else 1, close)
                    val s0 = sb.length; sb.append(inner)
                    when {
                        bold -> sb.setSpan(StyleSpan(Typeface.BOLD), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ital -> sb.setSpan(StyleSpan(Typeface.ITALIC), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        else -> {
                            sb.setSpan(android.text.style.TypefaceSpan(Fonts.mono()), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(BackgroundColorSpan(Ui.alpha(Color.WHITE, 0.08f)), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(android.text.style.RelativeSizeSpan(0.88f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                    i = close + if (bold) 2 else 1
                } else { sb.append(ch); i++ }
            }
            if (heading != null) sb.setSpan(StyleSpan(Typeface.BOLD), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (indent > 0) sb.setSpan(LeadingMarginSpan.Standard(0, u.dp(18)), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if ("http" in src) URL_RE.findAll(sb).forEach { m ->
            val url = m.value.trimEnd('.', ',', ';', ':')
            sb.setSpan(URLSpan(url), m.range.first, m.range.first + url.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Ui.BLUE), m.range.first, m.range.first + url.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private companion object {
        val FENCE = Regex("^\\s*```\\s*([\\w+#.-]*)\\s*$")
        val HEADING = Regex("^#{1,6}\\s+")
        val BULLET = Regex("^(\\s*)([-*+])\\s+")
        val NUMBER = Regex("^(\\s*)(\\d+[.)])\\s+")
        val URL_RE = Regex("https?://[^\\s)\\]>\"']+")
    }
}
