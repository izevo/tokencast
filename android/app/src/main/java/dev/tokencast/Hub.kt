package dev.tokencast

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

const val HUB_URL = "https://tokencast-hub.tokencast-hub.workers.dev"

/**
 * The TokenCast hub: the optional email list and a small remote config (one announcement, the latest version).
 * Everything here runs on its own background thread, every failure is ignored, and nothing the hub says is trusted
 * for anything security related: the announcement link must be https and opens in the browser, and the latest
 * version only prompts a normal (GitHub, checksummed) update check.
 */
object Hub {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "hub").apply { isDaemon = true } }
    private const val CONFIG_EVERY = 6 * 3600_000L
    private const val KEEP_QUEUED = 7 * 86_400_000L
    private const val TIMEOUT = 5_000

    // ---------------- email ----------------

    fun looksLikeEmail(s: String): Boolean {
        val e = s.trim()
        if (e.length !in 6..254 || e.any { it.isWhitespace() }) return false
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches()) return false
        val tld = e.substringAfterLast('.')
        return tld.length >= 2 && tld.all { it.isLetter() }
    }

    /** Queues [email] and tries to send it now. The address stays in prefs only until the hub accepts it. */
    fun subscribe(ctx: Context, email: String) {
        val p = Prefs(ctx)
        p.pendingEmail = email.trim(); p.pendingEmailAt = System.currentTimeMillis()
        val app = ctx.applicationContext
        exec.execute { send(app) }
    }

    /** On launch: retry a queued address, or drop it once it is 7 days old. */
    fun flush(ctx: Context) { val app = ctx.applicationContext; exec.execute { send(app) } }

    private fun send(ctx: Context) {
        val p = Prefs(ctx)
        val email = p.pendingEmail
        if (email.isEmpty()) return
        if (System.currentTimeMillis() - p.pendingEmailAt > KEEP_QUEUED) { p.clearPendingEmail(); return }
        val body = JSONObject().put("email", email).put("app_version", Updater.current(ctx))
            .put("locale", Locale.getDefault().toLanguageTag()).put("source", "app")
        val code = runCatching {
            val c = URL("$HUB_URL/v1/subscribe").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 10_000
                c.instanceFollowRedirects = false
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("User-Agent", "tokencast-android")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                c.responseCode
            } finally { c.disconnect() }
        }.getOrNull() ?: return // offline or the hub is down: keep it for the next launch
        when {
            code in 200..299 -> { p.clearPendingEmail(); p.subscribed = true }
            // The hub refused this address for good (bad shape, blocked): retrying would never help.
            code in 400..499 && code != 408 && code != 429 -> p.clearPendingEmail()
            else -> {} // 5xx, 408, 429: try again next launch
        }
    }

    // ---------------- remote config ----------------

    data class Announcement(val id: String, val title: String, val body: String, val url: String?, val expires: Long)

    /**
     * Fetches /v1/config at most once every 6 hours (attempts count, so an offline phone does not retry each launch).
     * [fresh] runs on the hub thread, only when a new config was stored.
     */
    fun refreshConfig(ctx: Context, fresh: () -> Unit) {
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        if (now - p.hubConfigAt in 0 until CONFIG_EVERY) return
        p.hubConfigAt = now
        val app = ctx.applicationContext
        exec.execute {
            val text = runCatching {
                val c = URL("$HUB_URL/v1/config").openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = TIMEOUT; c.readTimeout = TIMEOUT; c.instanceFollowRedirects = false
                    c.setRequestProperty("User-Agent", "tokencast-android"); c.setRequestProperty("Accept", "application/json")
                    if (c.responseCode !in 200..299) null
                    else c.inputStream.bufferedReader().use { r -> val cb = CharArray(65_537); val n = r.read(cb); if (n in 1..65_536) String(cb, 0, n) else null }
                } finally { c.disconnect() }
            }.getOrNull() ?: return@execute
            if (runCatching { JSONObject(text) }.isFailure) return@execute
            Prefs(app).hubConfig = text
            fresh()
        }
    }

    private fun config(ctx: Context): JSONObject? = Prefs(ctx).hubConfig.takeIf { it.isNotEmpty() }?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** The announcement to show now: present, not expired, not dismissed. */
    fun announcement(ctx: Context): Announcement? {
        val o = config(ctx)?.optJSONObject("announcement") ?: return null
        val id = o.optString("id").trim().take(80).ifEmpty { return null }
        val title = clean(o.optString("title"), 80)
        val body = clean(o.optString("body"), 240)
        if (title.isEmpty() && body.isEmpty()) return null
        val url = o.optString("url").trim().takeIf { safeLink(it) }
        val expires = expiry(o.opt("until") ?: o.opt("expires") ?: o.opt("expires_at"))
        if (expires > 0 && System.currentTimeMillis() > expires) return null
        if (id in dismissed(ctx)) return null
        return Announcement(id, title, body, url, expires)
    }

    fun dismiss(ctx: Context, id: String) {
        val p = Prefs(ctx)
        p.dismissedAnnouncements = (dismissed(ctx).filter { it != id } + id).takeLast(50).joinToString("\n")
    }

    private fun dismissed(ctx: Context) = Prefs(ctx).dismissedAnnouncements.split('\n').filter { it.isNotEmpty() }

    /** "0.8.0", or null when missing or not a plain version number. */
    fun latestVersion(ctx: Context): String? =
        config(ctx)?.optString("latest_version")?.trim()?.removePrefix("v")?.takeIf { Regex("^\\d{1,4}(\\.\\d{1,4}){0,3}$").matches(it) }

    /** Links from the hub: https with a host, nothing else (no intents, no other schemes). */
    fun safeLink(s: String): Boolean {
        if (s.isEmpty() || s.length > 2000) return false
        val u = runCatching { Uri.parse(s) }.getOrNull() ?: return false
        return u.scheme == "https" && !u.host.isNullOrEmpty() && u.userInfo == null
    }

    private fun clean(s: String, max: Int) = s.filter { !it.isISOControl() || it == '\n' }.trim().take(max)

    /** Epoch ms from epoch seconds, epoch ms, an ISO 8601 time or a yyyy-mm-dd date; 0 when there is none. */
    private fun expiry(v: Any?): Long = when (v) {
        null, JSONObject.NULL -> 0L
        is Number -> v.toLong().let { if (it in 1 until 100_000_000_000L) it * 1000 else it }
        is String -> v.trim().let { s ->
            runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.LocalDate.parse(s).plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
                ?: s.toLongOrNull()?.let { expiry(it) }
                ?: 0L
        }
        else -> 0L
    }
}
