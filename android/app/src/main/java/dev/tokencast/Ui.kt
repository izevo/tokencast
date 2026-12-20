package dev.tokencast

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Inter (text) and JetBrains Mono (addresses, keys, HUD), both SIL OFL, bundled in res/font.
 * Static so views without a [Ui] (RollingText, custom Canvas views) can use them. Falls back to the
 * system sans if the fonts fail to load.
 */
object Fonts {
    private var family: Typeface? = null
    private var monoFace: Typeface? = null
    private val cache = HashMap<Int, Typeface>()

    fun init(ctx: Context) {
        if (family != null) return
        runCatching { family = ctx.applicationContext.resources.getFont(R.font.inter) }
        runCatching { monoFace = ctx.applicationContext.resources.getFont(R.font.jetbrains_mono) }
    }

    /** Inter at a real weight (300 / 400 / 500 / 600 / 700). */
    fun inter(w: Int): Typeface = cache.getOrPut(w) {
        val f = family
        if (f != null) Typeface.create(f, w, false) else Typeface.create(Typeface.SANS_SERIF, w, false)
    }

    fun mono(): Typeface = monoFace ?: Typeface.MONOSPACE
}

/** Type scale from the iOS table: size / line height in sp, weight, tracking in em. */
enum class Type(val size: Float, val line: Float, val weight: Int, val tracking: Float, val caps: Boolean = false, val mono: Boolean = false) {
    HERO(64f, 68f, 300, -0.022f),
    LARGE_TITLE(34f, 41f, 700, 0.011f),
    TITLE2(22f, 28f, 700, 0.016f),
    HEADLINE(17f, 22f, 600, -0.024f),
    BODY(17f, 22f, 400, -0.024f),
    CALLOUT(16f, 21f, 400, -0.020f),
    SUBHEAD(15f, 20f, 400, -0.016f),
    FOOTNOTE(13f, 18f, 400, -0.006f),
    CAPTION(12f, 16f, 400, 0f),
    ENGRAVED(11f, 13f, 600, 0.080f, caps = true),
    MONO(13f, 18f, 400, 0f, mono = true),
}

/** Small view kit for the dark, Apple-style look. Plain Views, no libraries. */
class Ui(private val c: Context) {
    companion object {
        // base
        val BG = Color.BLACK
        val CARD = Color.parseColor("#1C1C1E")        // grouped-list cell, sheets
        val FILL = Color.parseColor("#2C2C2E")        // controls, pressed cell
        val FILL2 = Color.parseColor("#3A3A3C")       // stepper divider, disabled send
        val SUB = Color.parseColor("#8E8E93")         // secondary label
        val SUB2 = Color.parseColor("#AEAEB2")        // secondary label on black body copy
        val TERTIARY = Color.parseColor("#636366")    // placeholder, disabled label
        val SEPARATOR = Color.parseColor("#38383A")   // hairline, 0.5dp
        val BLUE = Color.parseColor("#0A84FF")        // anything you tap; cloud traffic
        val RED = Color.parseColor("#FF453A")         // broken, needs the user
        val ORANGE = Color.parseColor("#FF9F0A")      // waiting or fell back
        val GREEN = Color.parseColor("#30D158")       // kept for old callers; same as SWITCH_ON
        val SWITCH_ON = GREEN                         // IosSwitch on-state only

        // sovereign
        val EMERALD = Color.parseColor("#19E28C")     // alive: power on, phone answering, tokens landing
        val EMERALD_DEEP = Color.parseColor("#0B6B45")
        val EMERALD_DIM = Color.parseColor("#0A2A1E")
        val STEEL_HI = Color.parseColor("#D7DBE0")
        val STEEL = Color.parseColor("#8A9199")
        val STEEL_LO = Color.parseColor("#4A4F57")
        val GUNMETAL = Color.parseColor("#1A1C1F")
        val IRON = Color.parseColor("#0E0F11")
        val BUBBLE_IN = Color.parseColor("#262629")
        val ON_EMERALD = Color.parseColor("#00140B")  // text on emerald fills (white fails contrast)
        val AERLESS = Color.parseColor("#D41F26")     // partner mark colour; never recolour the mark

        // spacing (dp)
        const val MARGIN = 16
        const val ROW_MIN = 44
        const val GROUP_GAP = 35
        // radii (dp)
        const val R_GROUP = 12
        const val R_TILE = 22
        const val R_BUTTON = 14
        const val R_BUBBLE = 18
        const val R_SHEET = 28
        const val R_PLATE = 24

        /** Colour with alpha 0..1. */
        fun alpha(color: Int, a: Float) = Color.argb((a * 255).roundToInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    init { Fonts.init(c) }

    fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()
    fun dpf(v: Float) = v * c.resources.displayMetrics.density
    /** 0.5dp hairline, never thinner than one pixel. */
    fun hair() = (0.5f * c.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = r.toFloat() }

    fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false, mono: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); includeFontPadding = false
        typeface = when { mono -> Fonts.mono(); bold -> weight(600); else -> weight(400) }
    }

    /** A label in one of the type-scale styles. [tnum] for numbers that change. */
    fun t(s: String, type: Type, color: Int = Color.WHITE, tnum: Boolean = false) = TextView(c).apply {
        text = s; setTextColor(color); style(this, type, tnum)
    }

    fun style(v: TextView, type: Type, tnum: Boolean = false) {
        v.textSize = type.size
        v.typeface = if (type.mono) Fonts.mono() else Fonts.inter(type.weight)
        v.letterSpacing = type.tracking
        v.includeFontPadding = false
        v.setLineHeight(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, type.line, c.resources.displayMetrics).roundToInt())
        v.isAllCaps = type.caps
        if (type == Type.ENGRAVED && v.currentTextColor == Color.WHITE) v.setTextColor(STEEL)
        if (tnum) v.fontFeatureSettings = "tnum"
    }

    /** Real font weights (100-900) instead of synthetic bold. Inter when bundled. */
    fun weight(w: Int): Typeface = Fonts.inter(w)
    fun mono(): Typeface = Fonts.mono()

    fun label(s: String) = text(s, 13f, SUB).apply { setPadding(0, 0, 0, dp(2)) }

    fun vbox(pad: Int = 0) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
    fun hbox() = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }

    fun pill(s: String, color: Int = FILL, size: Float = 16f, onClick: () -> Unit) = Button(c).apply {
        text = s; isAllCaps = false; textSize = size; setTextColor(if (color == EMERALD) ON_EMERALD else Color.WHITE); minWidth = 0; minHeight = 0; minimumWidth = 0; minimumHeight = 0
        typeface = Fonts.inter(600); letterSpacing = -0.02f
        setPadding(dp(18), 0, dp(18), 0)
        background = round(color, dp(R_BUTTON)); stateListAnimator = null
        setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    /** Full-width 50dp button (BLUE by default), Headline text. */
    fun bigButton(s: String, color: Int = BLUE, onClick: () -> Unit) = pill(s, color, 17f, onClick)

    /** BLUE capsule, 30dp tall (App Store "GET" style). */
    fun capsule(s: String, color: Int = BLUE, onClick: () -> Unit) = pill(s, color, 15f, onClick).apply {
        background = round(color, dp(15)); setPadding(dp(14), 0, dp(14), 0)
    }

    /** A titled rounded card appended to [parent]; returns the card's content column. (Old style: padded box.) */
    fun section(parent: LinearLayout, title: String?): LinearLayout {
        if (title != null) parent.addView(t(title, Type.TITLE2).apply { setPadding(dp(4), dp(10), 0, dp(8)) })
        val box = vbox(dp(16)).apply { background = round(CARD, dp(R_GROUP)) }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        return box
    }

    // ---------------- grouped inset lists (iOS Settings style) ----------------

    /**
     * iOS grouped list: optional ALL CAPS header, a CARD box with radius 12 whose rows own their padding
     * (so pressed rows highlight edge to edge), hairline separators between rows, optional footer.
     */
    inner class Group(val header: TextView?, val box: LinearLayout, val footer: TextView?) {
        private var count = 0
        private var lastInset = MARGIN
        /** Adds a row. [inset] is where the separator *under* this row starts (16, or 60 with an icon). */
        fun add(row: View, inset: Int = MARGIN): View {
            if (count > 0) box.addView(View(c).apply { setBackgroundColor(SEPARATOR) },
                LinearLayout.LayoutParams(-1, hair()).apply { leftMargin = dp(lastInset) })
            box.addView(row, LinearLayout.LayoutParams(-1, -2))
            count++; lastInset = inset
            return row
        }
        fun add(cell: Cell): Cell { add(cell.view, if (cell.icon != null) 60 else MARGIN); return cell }
        fun clear() { box.removeAllViews(); count = 0 }
        var visible: Boolean
            get() = box.visibility == View.VISIBLE
            set(v) { val vis = if (v) View.VISIBLE else View.GONE; box.visibility = vis; header?.visibility = vis; footer?.visibility = vis }
        fun setFooter(s: String?) { footer?.text = s ?: ""; footer?.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
    }

    /**
     * Append a grouped list to [parent] (a page column with 16dp side padding). [first] skips the 35dp gap above.
     * Header: Footnote ALL CAPS SUB, 16dp inside the group's edge, 6dp above. Footer: Footnote SUB, 8dp below.
     */
    fun group(parent: LinearLayout, header: String? = null, footer: String? = null, first: Boolean = false): Group {
        val gap = if (first) dp(8) else dp(GROUP_GAP)
        val h = header?.let { s ->
            t(s, Type.FOOTNOTE, SUB).apply { isAllCaps = true; setPadding(dp(16), 0, dp(16), dp(6)) }
                .also { parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap }) }
        }
        val box = vbox().apply { background = round(CARD, dp(R_GROUP)); clipToOutline = true }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { if (h == null) topMargin = gap })
        val f = t(footer ?: "", Type.FOOTNOTE, SUB).apply { setPadding(dp(16), dp(8), dp(16), 0); visibility = if (footer == null) View.GONE else View.VISIBLE }
        parent.addView(f, LinearLayout.LayoutParams(-1, -2))
        return Group(h, box, f)
    }

    enum class Acc { NONE, CHEVRON, EXTERNAL }

    /** One list row. [trailing] holds a switch, a button or anything custom. */
    class Cell(val view: LinearLayout, val title: TextView, val sub: TextView, val value: TextView, val trailing: FrameLayout, val icon: ImageView?)

    /** Pressed-row highlight: FILL while pressed, fading out over 120 ms. */
    fun rowBg(): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(FILL))
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        setExitFadeDuration(120)
    }

    fun cell(
        title: String, sub: String? = null, value: String? = null,
        icon: Drawable? = null, iconBg: Int = Color.TRANSPARENT,
        acc: Acc = Acc.NONE, titleColor: Int = Color.WHITE,
        minHeight: Int = ROW_MIN, onClick: (() -> Unit)? = null,
    ): Cell {
        val row = hbox().apply { minimumHeight = dp(minHeight); setPadding(dp(16), dp(11), dp(16), dp(11)) }
        var iv: ImageView? = null
        if (icon != null) {
            iv = ImageView(c).apply {
                setImageDrawable(icon); scaleType = ImageView.ScaleType.FIT_CENTER
                val pad = dp(4); setPadding(pad, pad, pad, pad)
                if (iconBg != Color.TRANSPARENT) background = round(iconBg, dp(7))
            }
            row.addView(iv, LinearLayout.LayoutParams(dp(29), dp(29)).apply { rightMargin = dp(15) })
        }
        val col = vbox()
        val tv = t(title, Type.BODY, titleColor)
        val sv = t(sub ?: "", Type.FOOTNOTE, SUB).apply { visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE; setPadding(0, dp(2), 0, 0) }
        col.addView(tv); col.addView(sv)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val vv = t(value ?: "", Type.BODY, SUB, tnum = true).apply {
            gravity = Gravity.END; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            visibility = if (value == null) View.GONE else View.VISIBLE
        }
        row.addView(vv, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        val tr = FrameLayout(c)
        row.addView(tr, LinearLayout.LayoutParams(-2, -2))
        when (acc) {
            Acc.CHEVRON -> tr.addView(ImageView(c).apply { setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(TERTIARY) },
                FrameLayout.LayoutParams(dp(9), dp(15), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = dp(10) })
            Acc.EXTERNAL -> tr.addView(ImageView(c).apply { setImageResource(R.drawable.ic_external); imageTintList = ColorStateList.valueOf(TERTIARY) },
                FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = dp(10) })
            Acc.NONE -> {}
        }
        if (onClick != null) { row.background = rowBg(); row.isClickable = true; row.setOnClickListener { Motion.tick(row); onClick() } }
        return Cell(row, tv, sv, vv, tr, iv)
    }

    /** Row with an iOS switch on the right. */
    fun switchCell(title: String, sub: String? = null, on: Boolean, change: (Boolean) -> Unit): Pair<Cell, IosSwitch> {
        val cell = cell(title, sub)
        cell.view.setPadding(dp(16), dp(6), dp(12), dp(6))
        val sw = IosSwitch(c).apply { setInitial(on); onChange(change) }
        cell.trailing.addView(sw, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        return cell to sw
    }

    /** A 29dp squircle holding [res] (for list icons). [tint] null keeps the drawable's own colours. */
    fun iconDrawable(res: Int, tint: Int? = null): Drawable = c.getDrawable(res)!!.mutate().apply { if (tint != null) setTint(tint) }

    // ---------------- old-style rows, still used by other screens ----------------

    fun switchRow(title: String, hint: String, on: Boolean, change: (Boolean) -> Unit): Pair<View, IosSwitch> {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val col = vbox()
        col.addView(t(title, Type.BODY)); if (hint.isNotEmpty()) col.addView(t(hint, Type.FOOTNOTE, SUB))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = IosSwitch(c).apply { setInitial(on); onChange(change) }
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        return row to sw
    }

    fun stepRow(title: String, hint: String, value: TextView, minus: () -> Unit, plus: () -> Unit): View {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val col = vbox()
        col.addView(t(title, Type.BODY)); if (hint.isNotEmpty()) col.addView(t(hint, Type.FOOTNOTE, SUB))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(value.apply { gravity = Gravity.CENTER or Gravity.END; minWidth = dp(44); setPadding(0, 0, dp(10), 0); fontFeatureSettings = "tnum" })
        row.addView(stepper(minus, plus), LinearLayout.LayoutParams(dp(89), dp(34)))
        return row
    }

    /** iOS stepper: two 44x34 halves with a hairline between. */
    fun stepper(minus: () -> Unit, plus: () -> Unit): View {
        val st = LinearLayout(c).apply { background = round(FILL, dp(9)); gravity = Gravity.CENTER_VERTICAL }
        fun half(sym: String, act: () -> Unit) = text(sym, 20f).apply { gravity = Gravity.CENTER; setOnClickListener { Motion.tick(this); act() } }
        st.addView(half("−") { minus() }, LinearLayout.LayoutParams(dp(44), dp(34)))
        st.addView(View(c).apply { setBackgroundColor(FILL2) }, LinearLayout.LayoutParams(dp(1), dp(18)))
        st.addView(half("+") { plus() }, LinearLayout.LayoutParams(dp(44), dp(34)))
        return st
    }

    /** Grid of stat tiles. Returns key -> value TextView. */
    fun tiles(parent: LinearLayout, rows: List<List<Pair<String, String>>>): Map<String, TextView> {
        val out = mutableMapOf<String, TextView>()
        rows.forEachIndexed { ri, rowDef ->
            val row = LinearLayout(c)
            rowDef.forEachIndexed { i, (k, lbl) ->
                val tile = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(2), dp(6), dp(2), dp(6)) }
                val v = text("–", 22f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1; tag = tile; fontFeatureSettings = "tnum" }
                out[k] = v
                tile.addView(v); tile.addView(t(lbl, Type.CAPTION, SUB).apply { gravity = Gravity.CENTER; maxLines = 1 })
                row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f))
            }
            parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (ri > 0) topMargin = dp(14) })
        }
        return out
    }

    /** One row of rolling numbers with small labels under them. */
    fun rollTiles(parent: LinearLayout, items: List<Pair<String, String>>): Map<String, RollingText> {
        val out = mutableMapOf<String, RollingText>()
        val row = LinearLayout(c)
        items.forEach { (k, lbl) ->
            val tile = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(2), dp(4), dp(2), dp(4)) }
            val v = RollingText(c, 20f, weight = "sans-serif", bold = false, w = 600).apply { text = "–"; tag = tile }
            out[k] = v
            tile.addView(v, LinearLayout.LayoutParams(-1, -2))
            tile.addView(t(lbl, Type.CAPTION, SUB).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, dp(2), 0, 0) })
            row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f))
        }
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        return out
    }

    /** One checklist line: dot, title, hint, optional fix button. */
    fun checkRow(title: String): Triple<View, TextView, Button> {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val mark = text("", 12f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        val col = vbox()
        val titleV = t(title, Type.SUBHEAD); val hint = t("", Type.FOOTNOTE, SUB)
        col.addView(titleV); col.addView(hint)
        row.addView(mark, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val btn = pill("Fix", FILL, 14f) {}
        row.addView(btn, LinearLayout.LayoutParams(-2, dp(36)))
        row.tag = mark; titleV.tag = "title"; hint.tag = titleV
        return Triple(row, hint, btn)
    }

    fun setCheck(mark: TextView, ok: Boolean) {
        mark.text = ""
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (ok) setColor(EMERALD) else { setColor(Color.TRANSPARENT); setStroke(dp(2) * 3 / 4, SUB) }
        }
        mark.background = if (ok) android.graphics.drawable.LayerDrawable(arrayOf(circle, c.getDrawable(R.drawable.ic_check)!!.mutate().apply { setTint(ON_EMERALD) })) else circle
    }

    /** iOS-style segmented control. Returns name -> segment; call [selectSegment] to highlight. */
    fun segmented(parent: LinearLayout, names: List<String>, pick: (String) -> Unit): Map<String, TextView> {
        val track = LinearLayout(c).apply { background = round(FILL, dp(9)); setPadding(dp(2), dp(2), dp(2), dp(2)) }
        val out = linkedMapOf<String, TextView>()
        names.forEach { n ->
            val seg = t(n, Type.SUBHEAD).apply { gravity = Gravity.CENTER; setOnClickListener { Motion.tick(this); pick(n) } }
            out[n] = seg; track.addView(seg, LinearLayout.LayoutParams(0, dp(32), 1f))
        }
        parent.addView(track, LinearLayout.LayoutParams(-1, -2))
        return out
    }

    fun selectSegment(segs: Map<String, TextView>, sel: String?) = segs.forEach { (n, t) ->
        val on = n == sel
        t.background = if (on) round(Color.parseColor("#636366"), dp(7)) else null
        t.setTextColor(Color.WHITE)
        t.typeface = Fonts.inter(if (on) 600 else 400)
    }

    /** A dot (status light), [size] dp. */
    fun dot(color: Int, size: Int = 8) = View(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** A forged plate (see [PlateDrawable]) as a padded column. */
    fun plate(chamfer: Boolean = true, pad: Int = 16) = vbox(dp(pad)).apply {
        val p = PlateDrawable(c, chamfer = chamfer); background = p; outlineProvider = p.outlineProvider(); clipToOutline = true
    }
}

/**
 * The forged plate, used in exactly three places (Core status plate, Router hero well, share cards).
 * Vertical GUNMETAL -> IRON fill, a 1dp inner light line on top and a dark one at the bottom,
 * the top-right corner cut at 45deg ([chamferDp]), the other three corners rounded ([radiusDp]).
 */
class PlateDrawable(
    ctx: Context,
    val chamfer: Boolean = true,
    val radiusDp: Float = Ui.R_PLATE.toFloat(),
    val chamferDp: Float = 14f,
    val top: Int = Ui.GUNMETAL,
    val bottom: Int = Ui.IRON,
    /** Corners with a rivet: 0 top-left, 1 top-right, 2 bottom-right, 3 bottom-left. */
    val rivets: IntArray = IntArray(0),
) : Drawable() {
    private val d = ctx.resources.displayMetrics.density
    private val path = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d * 1f }
    private val rivet = Paint(Paint.ANTI_ALIAS_FLAG)
    private var alphaV = 255

    override fun onBoundsChange(b: Rect) {
        path.reset()
        val l = b.left.toFloat(); val t = b.top.toFloat(); val r = b.right.toFloat(); val btm = b.bottom.toFloat()
        val rad = (radiusDp * d).coerceAtMost(minOf(b.width(), b.height()) / 2f)
        val ch = chamferDp * d
        path.moveTo(l + rad, t)
        if (chamfer) { path.lineTo(r - ch, t); path.lineTo(r, t + ch) }
        else { path.lineTo(r - rad, t); path.arcTo(RectF(r - 2 * rad, t, r, t + 2 * rad), -90f, 90f) }
        path.lineTo(r, btm - rad); path.arcTo(RectF(r - 2 * rad, btm - 2 * rad, r, btm), 0f, 90f)
        path.lineTo(l + rad, btm); path.arcTo(RectF(l, btm - 2 * rad, l + 2 * rad, btm), 90f, 90f)
        path.lineTo(l, t + rad); path.arcTo(RectF(l, t, l + 2 * rad, t + 2 * rad), 180f, 90f)
        path.close()
        fill.shader = LinearGradient(0f, t, 0f, btm, top, bottom, Shader.TileMode.CLAMP)
        val h = (btm - t).coerceAtLeast(1f)
        val f = (6 * d / h).coerceIn(0.01f, 0.45f)
        edge.shader = LinearGradient(0f, t, 0f, btm,
            intArrayOf(Color.argb(26, 255, 255, 255), Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(153, 0, 0, 0)),
            floatArrayOf(0f, f, 1 - f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        c.drawPath(path, fill)
        c.save(); c.clipPath(path); c.drawPath(path, edge); c.restore()
        val b = bounds; val inset = 12 * d; val rr = 2 * d
        rivets.forEach { k ->
            val x = if (k == 0 || k == 3) b.left + inset else b.right - inset
            val y = if (k == 0 || k == 1) b.top + inset else b.bottom - inset
            rivet.shader = RadialGradient(x - rr * 0.4f, y - rr * 0.4f, rr * 1.6f, Ui.STEEL_HI, Ui.STEEL_LO, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, rr, rivet)
        }
    }

    fun outlineProvider() = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, o: Outline) {
            if (path.isEmpty) onBoundsChange(Rect(0, 0, view.width, view.height))
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 30) o.setPath(path) else o.setConvexPath(path)
        }
    }

    override fun setAlpha(a: Int) { alphaV = a; fill.alpha = a; invalidateSelf() }
    override fun setColorFilter(cf: ColorFilter?) { fill.colorFilter = cf }
    @Deprecated("Drawable API") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
