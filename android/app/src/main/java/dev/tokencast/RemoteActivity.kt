package dev.tokencast

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** CastCode's own web interface, served by the paired computer, full screen. */
class RemoteActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this); val u = Ui(this)
        window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); fitsSystemWindows = true }

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(u.dp(16), u.dp(8), u.dp(8), u.dp(8)) }
        bar.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_launcher_fg) }, LinearLayout.LayoutParams(u.dp(30), u.dp(30)))
        val titles = u.vbox().apply { setPadding(u.dp(10), 0, 0, 0) }
        titles.addView(u.text("CastCode", 16f, Color.WHITE, bold = true))
        status = u.text("on ${prefs.castName}", 12f, Ui.SUB); titles.addView(status)
        bar.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(u.pill("Reload", Ui.FILL, 14f) { web.reload() }, LinearLayout.LayoutParams(-2, u.dp(36)).apply { rightMargin = u.dp(6) })
        bar.addView(u.pill("Close", Ui.FILL, 14f) { finish() }, LinearLayout.LayoutParams(-2, u.dp(36)))
        root.addView(bar)

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                    handler.proceed(prefs.castUser, prefs.castPass)
                }
                override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                    if (req.isForMainFrame) status.text = "Can't reach ${prefs.castName}. Is CastCode running and on the same Wi-Fi?"
                }
                override fun onPageFinished(view: WebView, url: String) { status.text = "on ${prefs.castName}" }
            }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val auth = "Basic " + Base64.encodeToString("${prefs.castUser}:${prefs.castPass}".toByteArray(), Base64.NO_WRAP)
        // The sign-in link sets a long-lived session cookie and redirects to the app; after that the plain address works.
        val first = prefs.castConnect
        if (first.isNotEmpty()) { prefs.castConnect = ""; web.loadUrl(first) }
        else web.loadUrl(prefs.castWeb, mapOf("Authorization" to auth))
    }

    @Deprecated("Activity API") override fun onBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }
}
