package dev.tokencast

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Connect sheet (spec section 7): how this phone is reached (USB, Wi-Fi, Internet), its address and key,
 * and CastCode pairing. Opened from the Home path chip, the Pair and Internet tiles, and Settings > Connection.
 */
object ConnectSheet {

    fun show(a: MainActivity) {
        val u = a.u; val prefs = a.prefs
        val sh = Sheet(a, u, "Connect")
        val b = sh.body

        // QR with this phone's live addresses, key and model "auto"; the TokenCast mark in the centre.
        val addrs = listOfNotNull(
            if (prefs.lan) Device.wifiIp()?.let { "http://$it:${Prefs.PORT}/v1" } else null,
            Tunnel.url?.let { it.trimEnd('/') + "/v1" },
            "http://127.0.0.1:${Prefs.PORT}/v1",
        )
        val payload = "tokencast://connect?u=" + addrs.joinToString(",") { android.net.Uri.encode(it) } +
            "&k=" + android.net.Uri.encode(prefs.apiKey) + "&m=auto"
        val qr = FrameLayout(a)
        qr.addView(ImageView(a).apply { setImageBitmap(qrBitmap(payload, u.dp(220))); contentDescription = "Connection code with this phone's address and key" },
            FrameLayout.LayoutParams(u.dp(220), u.dp(220), Gravity.CENTER))
        qr.addView(FrameLayout(a).apply {
            background = u.round(Color.BLACK, u.dp(10))
            addView(ImageView(a).apply { setImageResource(R.drawable.ic_launcher_fg); scaleType = ImageView.ScaleType.CENTER_CROP },
                FrameLayout.LayoutParams(-1, -1))
        }, FrameLayout.LayoutParams(u.dp(46), u.dp(46), Gravity.CENTER))
        b.addView(qr, LinearLayout.LayoutParams(-1, u.dp(228)).apply { topMargin = u.dp(4) })
        b.addView(u.t("Holds this phone's address and key. Show it only to your own devices.", Type.FOOTNOTE, Ui.SUB).apply {
            gravity = Gravity.CENTER; setPadding(u.dp(16), u.dp(8), u.dp(16), 0)
        })

        // CastCode: the computer shows a code with `castcode pair`, the phone scans it.
        val cast = u.group(b, "CastCode")
        if (prefs.castName.isEmpty()) {
            cast.add(u.cell("Scan CastCode's code", "Run castcode pair on your computer", titleColor = Ui.BLUE) { sh.dismiss(); a.scanPairing() })
                .sub.typeface = Fonts.mono()
            cast.add(u.cell("Copy install command", titleColor = Ui.BLUE) { a.copy("Install command", INSTALL_CASTCODE) })
        } else {
            cast.add(u.cell("Paired with ${prefs.castName}", prefs.castWeb).apply { sub.typeface = Fonts.mono() })
            cast.add(u.cell("Open CastCode", titleColor = Ui.BLUE, acc = Ui.Acc.CHEVRON) { sh.dismiss(); a.startActivity(android.content.Intent(a, RemoteActivity::class.java)) })
            cast.add(u.cell("Pair again", titleColor = Ui.BLUE) { sh.dismiss(); a.scanPairing() })
            cast.add(u.cell("Unpair", titleColor = Ui.RED) { a.unpair(); sh.dismiss() })
        }

        // How this phone is reached
        val paths = u.group(b, "How this phone is reached")
        val usb = Device.usbPlugged(a)
        paths.add(u.cell("USB cable", "Fastest. Works with no network.", if (usb) "Cable connected" else "Plug in a cable",
            icon = u.iconDrawable(R.drawable.ic_usb, Color.WHITE), iconBg = Ui.FILL2).apply { value.textSize = 15f })
        val ip = Device.wifiIp()
        val (wifi, wsw) = u.switchCell("Wi-Fi", if (ip != null) "$ip:${Prefs.PORT} · same network only" else "Not connected to Wi-Fi", prefs.lan) {
            prefs.lan = it; a.applyNow()
        }
        wifi.sub.typeface = Fonts.mono(); wifi.sub.textSize = 12f
        addIcon(a, wifi, R.drawable.ic_wifi)
        paths.add(wifi)
        // Internet: the switch is the user's choice (Tunnel.wanted), so it stays on (and can be turned off) while the
        // tunnel connects or retries after an error. Live while the sheet is open.
        val (net, nsw) = u.switchCell("Internet", "", Tunnel.wanted(a)) { on ->
            if (!on) { Tunnel.stop(); return@switchCell }
            if (prefs.internetExplained) Tunnel.start(a)
            else { sh.dismiss(); internetExplainer(a) { Tunnel.start(a) } }
        }
        addIcon(a, net, R.drawable.ic_tile_internet)
        paths.add(net)
        val urlCell = copyCell(a, "Internet address", "", mono = true) { Tunnel.url?.let { a.copy("Internet address", it) } }
        urlCell.value.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; urlCell.value.maxLines = 1
        val urlBox = u.vbox().apply { addView(urlCell.view) }
        val warn = u.t("Anyone with this link and your key can use your phone's AI. The link changes each time.", Type.FOOTNOTE, Ui.ORANGE).apply {
            setPadding(u.dp(16), u.dp(8), u.dp(16), u.dp(10))
        }
        urlBox.addView(warn)
        paths.add(urlBox)
        val urlSep = paths.box.getChildAt(paths.box.indexOfChild(urlBox) - 1)
        fun renderNet() {
            val ts = Tunnel.state(); val want = Tunnel.wanted(a)
            net.sub.visibility = View.VISIBLE; net.sub.setTextColor(Ui.SUB); net.sub.typeface = Fonts.inter(400)
            net.sub.text = when {
                ts == "unavailable" -> "Coming in the next update"
                ts == "on" -> "On · reach this phone from anywhere"
                want && ts.startsWith("error") -> { net.sub.setTextColor(Ui.ORANGE); (Tunnel.error ?: ts.substringAfter(':').trim()).ifEmpty { "Could not connect" } + ". Retrying…" }
                want -> "Connecting…"
                else -> "Reach this phone from anywhere."
            }
            if (nsw.isChecked != want && ts != "unavailable") nsw.setInitial(want)
            if (ts == "unavailable") { nsw.isEnabled = false; nsw.alpha = 0.4f; net.title.setTextColor(Ui.SUB) }
            val url = Tunnel.url
            urlBox.visibility = if (url != null) View.VISIBLE else View.GONE
            urlSep?.visibility = urlBox.visibility
            urlCell.value.text = url.orEmpty()
        }
        renderNet()
        val watch: () -> Unit = { if (sh.dialog.isShowing) renderNet() }
        TunnelWatch.add(watch)
        sh.onDismiss { TunnelWatch.remove(watch) }
        paths.setFooter("Same network: use the Wi-Fi address. Anywhere: turn on Internet.")

        // Address and key
        val ak = u.group(b, "Address and key")
        val base = a.baseUrl()
        ak.add(copyCell(a, "Address", base, mono = true) { a.copy("Address", base) })
        val k = prefs.apiKey
        ak.add(copyCell(a, "API key", k.take(6) + "••••••" + k.takeLast(4), mono = true) { a.copy("API key", k) })
        ak.add(copyCell(a, "Model", Router.AUTO, mono = true) { a.copy("Model", Router.AUTO) })
        ak.add(u.cell("Copy OpenCode config", titleColor = Ui.BLUE) { a.copy("OpenCode config", a.openCodeConfig()) })
        ak.setFooter("Any app that speaks the OpenAI API can use this phone." +
            if (Tunnel.wanted(a)) " Free tiers are for your own use. Don't share this address or key." else "")
        // The QR holds the API key: keep it out of screenshots, screen recordings and the Recents thumbnail.
        sh.dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        sh.show()
    }

    private fun addIcon(a: MainActivity, c: Ui.Cell, res: Int) {
        val u = a.u
        c.view.addView(ImageView(a).apply {
            setImageResource(res); imageTintList = ColorStateList.valueOf(Color.WHITE)
            val p = u.dp(5); setPadding(p, p, p, p); background = u.round(Ui.FILL2, u.dp(7))
        }, 0, LinearLayout.LayoutParams(u.dp(29), u.dp(29)).apply { rightMargin = u.dp(15) })
    }

    private fun copyCell(a: MainActivity, title: String, value: String, mono: Boolean, onTap: () -> Unit): Ui.Cell {
        val u = a.u
        val c = u.cell(title, value = value) { onTap() }
        if (mono) { c.value.typeface = Fonts.mono(); c.value.textSize = 13f }
        c.title.isSingleLine = true
        c.value.maxWidth = (a.resources.displayMetrics.widthPixels * 0.5f).toInt()
        c.trailing.addView(ImageView(a).apply { setImageResource(R.drawable.ic_copy); imageTintList = ColorStateList.valueOf(Ui.BLUE) },
            FrameLayout.LayoutParams(u.dp(18), u.dp(18), Gravity.CENTER_VERTICAL or Gravity.END).apply { leftMargin = u.dp(10) })
        return c
    }

    /** One-time explainer before the Internet path turns on. */
    fun internetExplainer(a: MainActivity, onTurnOn: () -> Unit) {
        val u = a.u
        val sh = Sheet(a, u, null, done = null, maxFrac = 0.6f)
        sh.body.addView(u.t("Reach this phone from anywhere", Type.TITLE2).apply { setPadding(0, u.dp(4), 0, u.dp(8)) })
        listOf("TokenCast opens a private https address through Cloudflare.",
            "Anyone who has the address still needs your API key.",
            "The address changes each time you turn this on.").forEach {
            sh.body.addView(u.t(it, Type.BODY, Ui.SUB2).apply { setPadding(0, u.dp(4), 0, u.dp(4)) })
        }
        sh.body.addView(u.bigButton("Turn on") { a.prefs.internetExplained = true; sh.dismiss(); onTurnOn() },
            LinearLayout.LayoutParams(-1, u.dp(50)).apply { topMargin = u.dp(20) })
        sh.body.addView(u.t("Not now", Type.BODY, Ui.BLUE).apply { gravity = Gravity.CENTER; setPadding(0, u.dp(14), 0, u.dp(4)); setOnClickListener { sh.dismiss() } })
        sh.show()
    }

    private fun qrBitmap(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H, EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.WHITE else Color.BLACK }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}

/** Fans [Tunnel.onChange] (one slot, called on a background thread) out to every open view, on the main thread. */
object TunnelWatch {
    private val ls = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun add(f: () -> Unit) {
        ls.addIfAbsent(f)
        if (Tunnel.onChange == null) Tunnel.onChange = { main.post { ls.forEach { runCatching { it() } } } }
    }
    fun remove(f: () -> Unit) { ls.remove(f) }
}
