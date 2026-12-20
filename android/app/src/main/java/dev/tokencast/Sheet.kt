package dev.tokencast

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * iOS-style sheet in its own window: glass fill (#1C1C1E at 78% over a blurred background on API 31+,
 * solid with a 50% dim below), 28dp top corners, a 36x5dp grabber, a title with "Done", slides up on the
 * `heavy` spring and drags down to dismiss with velocity.
 *
 * Usage: `Sheet(act, u, "Connect").apply { body.addView(...) }.show()`
 */
class Sheet(
    private val act: Activity, private val u: Ui, title: String?,
    private val done: String? = "Done",
    /** Fraction of the screen height the sheet may take at most. */
    private val maxFrac: Float = 0.92f,
) {
    val dialog = Dialog(act)
    /** Add content here. 16dp side padding is already applied. */
    val body: LinearLayout = u.vbox().apply { setPadding(u.dp(16), 0, u.dp(16), u.dp(24)) }
    val titleView: TextView
    private val panel: LinearLayout = u.vbox()
    private var onDismiss: (() -> Unit)? = null
    private var closing = false
    private val slide by lazy { Spring(0f, Motion.HEAVY) { panel.translationY = it } }

    init {
        // Cross-window blur can be off (battery saver, some devices): then a solid panel over a 50% dim.
        val blur = Build.VERSION.SDK_INT >= 31 && runCatching { act.windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)
        panel.apply {
            background = GradientDrawable().apply {
                setColor(if (blur) Ui.alpha(Ui.CARD, 0.78f) else Ui.CARD)
                val r = u.dp(Ui.R_SHEET).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            isClickable = true
        }
        val grab = FrameLayout(act)
        grab.addView(View(act).apply { background = u.round(Color.parseColor("#5A5A5E"), u.dp(3)) },
            FrameLayout.LayoutParams(u.dp(36), u.dp(5), Gravity.CENTER))
        panel.addView(grab, LinearLayout.LayoutParams(-1, u.dp(20)))
        val head = FrameLayout(act).apply { setPadding(u.dp(16), 0, u.dp(16), u.dp(8)) }
        titleView = u.t(title ?: "", Type.HEADLINE).apply { gravity = Gravity.CENTER; visibility = if (title == null) View.GONE else View.VISIBLE }
        head.addView(titleView, FrameLayout.LayoutParams(-1, u.dp(36), Gravity.CENTER))
        if (done != null) head.addView(u.t(done, Type.HEADLINE, Ui.BLUE).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(u.dp(8), 0, 0, 0)
            setOnClickListener { Motion.tick(this); dismiss() }
        }, FrameLayout.LayoutParams(-2, u.dp(36), Gravity.END or Gravity.CENTER_VERTICAL))
        if (title != null || done != null) panel.addView(head)
        val scroll = object : ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) {
                val max = (act.resources.displayMetrics.heightPixels * maxFrac).toInt() - u.dp(80)
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST))
            }
        }.apply { isVerticalScrollBarEnabled = false; addView(body); overScrollMode = View.OVER_SCROLL_NEVER }
        panel.addView(scroll)
        dragToDismiss(grab); dragToDismiss(head)

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = FrameLayout(act).apply {
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            setOnClickListener { dismiss() }
        }
        dialog.setContentView(root)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            w.setGravity(Gravity.BOTTOM)
            w.setWindowAnimations(0)
            w.navigationBarColor = Ui.CARD
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (blur) {
                w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                w.attributes = w.attributes.apply { blurBehindRadius = u.dp(30); dimAmount = 0.35f }
            } else w.setDimAmount(0.5f)
        }
        dialog.setOnShowListener {
            panel.post {
                slide.snap(panel.height.toFloat().coerceAtLeast(u.dp(400).toFloat()))
                slide.to(0f)
            }
        }
        dialog.setOnDismissListener { onDismiss?.invoke() }
        @Suppress("DEPRECATION")
        dialog.setOnKeyListener { _, code, e -> if (code == android.view.KeyEvent.KEYCODE_BACK && e.action == android.view.KeyEvent.ACTION_UP) { dismiss(); true } else false }
    }

    fun onDismiss(f: () -> Unit): Sheet { onDismiss = f; return this }

    fun show(): Sheet { panel.translationY = act.resources.displayMetrics.heightPixels.toFloat(); dialog.show(); return this }

    fun dismiss() {
        if (closing || !dialog.isShowing) return
        closing = true
        // The same spring that slid it in, retargeted: two springs never fight over translationY.
        if (!slide.isRunning) slide.snap(panel.translationY)
        slide.to(panel.height.toFloat() + u.dp(40))
        panel.postDelayed({ runCatching { dialog.dismiss() } }, if (Motion.reduced) 0 else 260)
    }

    /** Swap the body for new content (cross-fade), e.g. after a step completes. */
    fun replace(build: (LinearLayout) -> Unit) {
        body.animate().alpha(0f).setDuration(120).withEndAction {
            body.removeAllViews(); build(body); body.animate().alpha(1f).setDuration(180).start()
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragToDismiss(v: View) {
        var y0 = 0f; var vt: VelocityTracker? = null
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; vt = VelocityTracker.obtain(); vt?.addMovement(e) }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dy = e.rawY - y0
                    slide.snap(if (dy > 0) dy else dy / 6f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vel = vt?.yVelocity ?: 0f; vt?.recycle(); vt = null
                    if (panel.translationY > panel.height * 0.25f || vel > u.dp(900)) dismiss() else slide.to(0f)
                }
            }
            true
        }
    }
}
