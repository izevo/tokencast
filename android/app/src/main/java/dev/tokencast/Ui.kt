package dev.tokencast

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Small view kit for the dark, Apple-style look. Plain Views, no libraries. */
class Ui(private val c: Context) {
    companion object {
        val BG = Color.BLACK
        val CARD = Color.parseColor("#1C1C1E")
        val FILL = Color.parseColor("#2C2C2E")
        val FILL2 = Color.parseColor("#3A3A3C")
        val SUB = Color.parseColor("#8E8E93")
        val BLUE = Color.parseColor("#0A84FF")
        val GREEN = Color.parseColor("#30D158")
        val RED = Color.parseColor("#FF453A")
        val ORANGE = Color.parseColor("#FF9F0A")
    }

    fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = r.toFloat() }

    fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false, mono: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color)
        typeface = when { mono -> Typeface.MONOSPACE; bold -> weight(600); else -> weight(400) }
    }

    /** Real font weights (100-900) instead of synthetic bold. */
    fun weight(w: Int): Typeface = Typeface.create(Typeface.SANS_SERIF, w, false)

    fun label(s: String) = text(s, 13f, SUB).apply { setPadding(0, 0, 0, dp(2)) }

    fun vbox(pad: Int = 0) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
    fun hbox() = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }

    fun pill(s: String, color: Int = FILL, size: Float = 16f, onClick: () -> Unit) = Button(c).apply {
        text = s; isAllCaps = false; textSize = size; setTextColor(Color.WHITE); minWidth = 0; minHeight = 0; minimumWidth = 0; minimumHeight = 0
        setPadding(dp(18), 0, dp(18), 0)
        background = round(color, dp(14)); stateListAnimator = null
        setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    /** A titled rounded card appended to [parent]; returns the card's content column. */
    fun section(parent: LinearLayout, title: String?): LinearLayout {
        if (title != null) parent.addView(text(title, 20f, bold = true).apply { setPadding(dp(4), dp(10), 0, dp(8)) })
        val box = vbox(dp(16)).apply { background = round(CARD, dp(20)) }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        return box
    }

    fun switchRow(title: String, hint: String, on: Boolean, change: (Boolean) -> Unit): Pair<View, IosSwitch> {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val t = vbox()
        t.addView(text(title, 16f)); if (hint.isNotEmpty()) t.addView(text(hint, 12f, SUB))
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = IosSwitch(c).apply { setInitial(on); onChange(change) }
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        return row to sw
    }

    fun stepRow(title: String, hint: String, value: TextView, minus: () -> Unit, plus: () -> Unit): View {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val t = vbox()
        t.addView(text(title, 16f)); if (hint.isNotEmpty()) t.addView(text(hint, 12f, SUB))
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(value.apply { gravity = Gravity.CENTER or Gravity.END; minWidth = dp(44); setPadding(0, 0, dp(10), 0) })
        val st = LinearLayout(c).apply { background = round(FILL, dp(9)); gravity = Gravity.CENTER_VERTICAL }
        fun half(sym: String, act: () -> Unit) = text(sym, 20f).apply { gravity = Gravity.CENTER; setOnClickListener { act() } }
        st.addView(half("−") { minus() }, LinearLayout.LayoutParams(dp(44), dp(34)))
        st.addView(View(c).apply { setBackgroundColor(FILL2) }, LinearLayout.LayoutParams(dp(1), dp(18)))
        st.addView(half("+") { plus() }, LinearLayout.LayoutParams(dp(44), dp(34)))
        row.addView(st, LinearLayout.LayoutParams(dp(89), dp(34)))
        return row
    }

    /** Grid of stat tiles. Returns key -> value TextView. */
    fun tiles(parent: LinearLayout, rows: List<List<Pair<String, String>>>): Map<String, TextView> {
        val out = mutableMapOf<String, TextView>()
        rows.forEachIndexed { ri, rowDef ->
            val row = LinearLayout(c)
            rowDef.forEachIndexed { i, (k, lbl) ->
                val tile = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(2), dp(6), dp(2), dp(6)) }
                val v = text("–", 22f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1; tag = tile }
                out[k] = v
                tile.addView(v); tile.addView(text(lbl, 11.5f, SUB).apply { gravity = Gravity.CENTER; maxLines = 1 })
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
            tile.addView(text(lbl, 11.5f, SUB).apply { gravity = Gravity.CENTER; maxLines = 1 })
            row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f))
        }
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        return out
    }

    /** One checklist line: dot, title, hint, optional fix button. */
    fun checkRow(title: String): Triple<View, TextView, Button> {
        val row = hbox().apply { setPadding(0, dp(12), 0, 0) }
        val mark = text("", 12f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        val t = vbox()
        val titleV = text(title, 15f); val hint = text("", 12f, SUB)
        t.addView(titleV); t.addView(hint)
        row.addView(mark, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(12) })
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val btn = pill("Fix", FILL, 14f) {}
        row.addView(btn, LinearLayout.LayoutParams(-2, dp(36)))
        row.tag = mark; titleV.tag = "title"; hint.tag = titleV
        return Triple(row, hint, btn)
    }

    fun setCheck(mark: TextView, ok: Boolean) {
        mark.text = ""
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (ok) setColor(GREEN) else { setColor(Color.TRANSPARENT); setStroke(dp(2) * 3 / 4, SUB) }
        }
        mark.background = if (ok) android.graphics.drawable.LayerDrawable(arrayOf(circle, c.getDrawable(R.drawable.ic_check)!!)) else circle
    }

    /** iOS-style segmented control. Returns name -> segment; call [selectSegment] to highlight. */
    fun segmented(parent: LinearLayout, names: List<String>, pick: (String) -> Unit): Map<String, TextView> {
        val track = LinearLayout(c).apply { background = round(FILL, dp(10)); setPadding(dp(2), dp(2), dp(2), dp(2)) }
        val out = linkedMapOf<String, TextView>()
        names.forEach { n ->
            val t = text(n, 15f).apply { gravity = Gravity.CENTER; setOnClickListener { pick(n) } }
            out[n] = t; track.addView(t, LinearLayout.LayoutParams(0, dp(34), 1f))
        }
        parent.addView(track, LinearLayout.LayoutParams(-1, -2))
        return out
    }

    fun selectSegment(segs: Map<String, TextView>, sel: String?) = segs.forEach { (n, t) ->
        val on = n == sel
        t.background = if (on) round(Color.WHITE, dp(8)) else null
        t.setTextColor(if (on) Color.BLACK else Color.WHITE)
        t.typeface = android.graphics.Typeface.create("sans-serif-medium", if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }
}
