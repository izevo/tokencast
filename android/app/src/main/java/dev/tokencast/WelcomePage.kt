package dev.tokencast

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * First start only (new installs and anyone updating from 0.7.0): one optional email field, then into Home.
 * A full-screen layer over MainActivity's content, so Home is built underneath and simply revealed when it lifts.
 * Screen A asks; screen B ("You're in." / "Welcome.") hands over to Home and its own first-run flow.
 */
@SuppressLint("ViewConstructor")
class WelcomePage(private val a: MainActivity, private val done: () -> Unit) : FrameLayout(a) {
    private val u = a.u
    private val skip: TextView
    private val groupA: LinearLayout
    private val groupB: LinearLayout
    private val field: EditText
    private val cont: View
    private val bTitle: TextView
    private var valid = false
    private var leaving = false

    init {
        setBackgroundColor(Color.BLACK)
        // Above the floating tab bar, which sits at 12dp.
        elevation = u.dpf(32f)
        isClickable = true; isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { hideKeyboard() }

        val scroll = ScrollView(a).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val col = u.vbox().apply { setPadding(u.dp(28), u.dp(56), u.dp(28), u.dp(28)) }
        scroll.addView(col, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, -1))

        // Content sits a little above the middle: more black below than above.
        col.addView(View(a), LinearLayout.LayoutParams(-1, 0, 1f))
        val stack = FrameLayout(a)
        col.addView(stack, LinearLayout.LayoutParams(-1, -2))
        col.addView(View(a), LinearLayout.LayoutParams(-1, 0, 1.35f))

        // ---------- A: ask ----------
        groupA = u.vbox()
        groupA.addView(display("Be first."))
        groupA.addView(u.t("New models, new features and limited-time free drops. Before anyone else.", Type.BODY, Ui.SUB2),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(14) })

        field = EditText(a).apply {
            hint = "you@email.com"
            setHintTextColor(Ui.TERTIARY); setTextColor(Color.WHITE)
            textSize = 17f; typeface = Fonts.inter(400); letterSpacing = -0.024f; includeFontPadding = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSingleLine = true; maxLines = 1
            setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            gravity = Gravity.CENTER_VERTICAL
            setPadding(u.dp(18), 0, u.dp(18), 0)
            background = fieldBg(false)
            if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = GradientDrawable().apply { setColor(Ui.EMERALD); setSize(u.dp(2), u.dp(22)) }
            setOnFocusChangeListener { _, has -> background = fieldBg(has) }
            // IME_ACTION_DONE from the keyboard's Done key; IME_NULL from a hardware Enter (handled on key down, both consumed).
            setOnEditorActionListener { _, id, ev ->
                val done = id == EditorInfo.IME_ACTION_DONE || (id == EditorInfo.IME_NULL && ev?.keyCode == android.view.KeyEvent.KEYCODE_ENTER)
                if (done && (ev == null || ev.action == android.view.KeyEvent.ACTION_DOWN)) { if (valid) submit() else Motion.reject(this) }
                done
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { setValid(Hub.looksLikeEmail(s?.toString().orEmpty())) }
            })
            contentDescription = "Email"
        }
        groupA.addView(field, LinearLayout.LayoutParams(-1, u.dp(54)).apply { topMargin = u.dp(36) })

        // Wrapped, so the rise-in (on the wrapper) and the dimmed state (on the button) never fight over alpha.
        cont = u.bigButton("Continue", Ui.EMERALD) { if (valid) submit() }.apply { isEnabled = false; alpha = 0.32f; defaultFocusHighlightEnabled = false }
        groupA.addView(FrameLayout(a).apply { addView(cont, LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(-1, u.dp(54)).apply { topMargin = u.dp(12) })

        groupA.addView(finePrint(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(16) })
        stack.addView(groupA, LayoutParams(-1, -2))

        // ---------- B: in ----------
        groupB = u.vbox().apply { visibility = View.GONE }
        bTitle = display("You're in.")
        groupB.addView(bTitle)
        groupB.addView(u.t("Free. Always. No code, no card.", Type.BODY, Ui.SUB2), LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(14) })
        groupB.addView(u.bigButton("Start using TokenCast", Ui.EMERALD) { finish() }, LinearLayout.LayoutParams(-1, u.dp(54)).apply { topMargin = u.dp(40) })
        stack.addView(groupB, LayoutParams(-1, -2))

        // Skip, top right, small and quiet.
        skip = u.t("Skip", Type.BODY, Ui.SUB2).apply {
            setPadding(u.dp(16), u.dp(12), u.dp(20), u.dp(12))
            setOnClickListener { Motion.tick(this); toB(subscribed = false) }
        }
        addView(skip, LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = u.dp(4) })

        // One rise-in, once: title, line, field, button.
        for (i in 0 until groupA.childCount) Motion.reveal(groupA.getChildAt(i), 120L + i * 70L)
        Motion.reveal(skip, 420L)
    }

    /** The one big title: Inter at display weight, tight tracking. */
    private fun display(s: String) = TextView(a).apply {
        text = s; setTextColor(Color.WHITE); includeFontPadding = false
        textSize = 44f; typeface = Fonts.inter(700); letterSpacing = -0.03f
        setLineHeight(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 50f, resources.displayMetrics).roundToInt())
    }

    private fun fieldBg(focused: Boolean) = GradientDrawable().apply {
        setColor(Ui.CARD); cornerRadius = u.dp(14).toFloat()
        if (focused) setStroke(u.dp(1), Ui.alpha(Ui.EMERALD, 0.55f)) else setStroke(u.hair(), Ui.alpha(Color.WHITE, 0.08f))
    }

    private fun finePrint(): TextView {
        val lead = "Updates only. Unsubscribe anytime. "
        val s = SpannableString(lead + "Privacy")
        s.setSpan(object : ClickableSpan() {
            override fun onClick(w: View) { Motion.tick(w); a.openUrl("$HUB_URL/privacy") }
            override fun updateDrawState(ds: TextPaint) { ds.color = Ui.SUB2; ds.isUnderlineText = true }
        }, lead.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return u.t("", Type.FOOTNOTE, Ui.SUB).apply {
            text = s; gravity = Gravity.CENTER
            movementMethod = LinkMovementMethod.getInstance(); highlightColor = Color.TRANSPARENT
            setPadding(0, u.dp(4), 0, u.dp(4))
        }
    }

    private fun setValid(ok: Boolean) {
        if (ok == valid) return
        valid = ok
        cont.isEnabled = ok
        Motion.fade(cont, if (ok) 1f else 0.32f)
        if (ok) Motion.tick(field)
    }

    private fun submit() {
        if (leaving) return
        val email = field.text.toString().trim()
        if (!Hub.looksLikeEmail(email)) return
        Motion.confirm(cont)
        Hub.subscribe(a, email)
        toB(subscribed = true)
    }

    /** A sinks away, B rises in. The page never shows again from here on. */
    private fun toB(subscribed: Boolean) {
        if (leaving) return
        leaving = true
        a.prefs.welcomeDone = true
        hideKeyboard()
        bTitle.text = if (subscribed) "You're in." else "Welcome."
        if (!subscribed) field.setText("")
        skip.isClickable = false; Motion.fade(skip, 0f)
        val lift = -u.dpf(16f)
        Spring(0f, Motion.SNAPPY) { p -> groupA.alpha = (1f - p).coerceIn(0f, 1f); groupA.translationY = lift * p }.to(1f)
        postDelayed({
            groupA.visibility = View.GONE
            groupB.visibility = View.VISIBLE
            for (i in 0 until groupB.childCount) Motion.reveal(groupB.getChildAt(i), i * 70L)
        }, if (Motion.reduced) 0 else 200)
    }

    private var finished = false
    private fun finish() {
        if (finished) return
        finished = true
        Motion.tick(this)
        done()
        animate().alpha(0f).setDuration(if (Motion.reduced) 0 else 280).setInterpolator(Motion.FADE_CURVE)
            .withEndAction { (parent as? android.view.ViewGroup)?.removeView(this) }.start()
    }

    private fun hideKeyboard() {
        field.clearFocus()
        (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
    }
}
