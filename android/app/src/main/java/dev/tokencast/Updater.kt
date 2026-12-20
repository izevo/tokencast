package dev.tokencast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Self-update from GitHub releases (izevo/tokencast). Checks at most every 12 hours; when a newer version is out,
 * the app offers it. Installing downloads TokenCast.apk into the cache, checks its SHA-256 against the checksum the
 * release publishes (GitHub's asset digest, a SHA256SUMS / .sha256 asset, or a line in the release notes; skipped
 * only when the release publishes none) and that it is TokenCast signed with the same key, then hands it to
 * Android's package installer. Android verifies the signature again.
 *
 * Installing replaces the running app, which ends the server. So the commit waits until no request is in flight
 * ([ServerService.busy], [RouterServer.inflight]) and holds new requests off for the moment Android needs. After the
 * first update Android may install later ones without asking (API 31+), which is why this wait matters.
 * Automatic updates also wait for an unmetered network and a few quiet minutes.
 */
object Updater {
    private const val API = "https://api.github.com/repos/izevo/tokencast/releases/latest"
    private const val APK = "TokenCast.apk"
    private const val CHECK_EVERY = 12 * 3600_000L
    private const val RETRY_AFTER_FAIL = 3600_000L

    data class Release(val version: String, val notes: String, val apkUrl: String, val size: Long,
                       /** SHA-256 the release publishes for TokenCast.apk, lowercase hex; null when none is published. */
                       val sha256: String? = null,
                       /** A SHA256SUMS-style asset to read the checksum from when [sha256] is not known yet. */
                       val sumsUrl: String? = null)

    @Volatile var available: Release? = null; private set
    @Volatile var progress = -1; private set   // 0..100 while downloading; 100 while waiting to install
    @Volatile var error: String? = null; private set
    /** Downloaded and verified; waiting for the server to finish its requests before installing. */
    @Volatile var waiting = false; private set

    private val installing = AtomicBoolean(false)
    /** Android's confirm screen when it could not be opened (TokenCast was in the background). Opened on [resume]. */
    @Volatile private var pendingConfirm: Intent? = null

    fun current(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    private fun newer(a: String, b: String): Boolean {
        val x = a.trimStart('v').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v').split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    private val hex64 = Regex("^[0-9a-f]{64}$")
    private val sumLine = Regex("(?im)^\\s*([0-9a-f]{64})\\s+\\*?" + Regex.escape(APK) + "\\s*$")
    private val notesSum = Regex("(?i)" + Regex.escape(APK) + "[^\\n]{0,80}?\\b([0-9a-f]{64})\\b")

    /** Returns a newer release if there is one. Network call: run off the UI thread. */
    fun check(ctx: Context, force: Boolean = false): Release? {
        val sp = ctx.getSharedPreferences("tokencast", Context.MODE_PRIVATE)
        if (!force && System.currentTimeMillis() - sp.getLong("upd_checked", 0) < CHECK_EVERY) return available
        return runCatching {
            val c = URL(API).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "tokencast-android")
            val j = try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
            sp.edit().putLong("upd_checked", System.currentTimeMillis()).apply()
            val tag = j.getString("tag_name")
            val assets = (0 until j.getJSONArray("assets").length()).map { j.getJSONArray("assets").getJSONObject(it) }
            val apk = assets.firstOrNull { it.optString("name") == APK }
            val url = apk?.optString("browser_download_url").orEmpty()
            if (apk == null || !url.startsWith("https://") || !newer(tag, current(ctx))) { available = null; null }
            else {
                val digest = apk.optString("digest").lowercase().removePrefix("sha256:").takeIf { hex64.matches(it) }
                val sums = assets.firstOrNull { it.optString("name").lowercase() in setOf("sha256sums", "sha256sums.txt", "$APK.sha256".lowercase(), "checksums.txt") }
                    ?.optString("browser_download_url")?.takeIf { it.startsWith("https://") }
                val inNotes = notesSum.find(j.optString("body"))?.groupValues?.get(1)?.lowercase()
                Release(tag.trimStart('v'), j.optString("name", tag), url, apk.optLong("size"), digest ?: inNotes, sums).also { available = it }
            }
        }.getOrElse {
            // Try again in an hour, not on every call.
            sp.edit().putLong("upd_checked", System.currentTimeMillis() - CHECK_EVERY + RETRY_AFTER_FAIL).apply()
            available
        }
    }

    /** Wi-Fi or another network the user doesn't pay per byte for. Automatic updates only download on these. */
    fun unmetered(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }.getOrDefault(false)

    /** Something is being served (or tuned) right now, so replacing the app would cut it off. */
    private fun busyNow(auto: Boolean): Boolean =
        ServerService.busy || AutoTune.running || (auto && System.currentTimeMillis() - RouterServer.lastActivity < 2 * 60_000L)

    /**
     * Downloads, verifies and installs [r]. [auto] = started by "Update automatically" rather than a tap: only on an
     * unmetered network, and only after the server has been quiet for a while. Safe to call twice; the second call
     * reopens Android's confirm screen if that is what is outstanding.
     */
    fun install(ctx: Context, r: Release, auto: Boolean = false) {
        val app = ctx.applicationContext
        pendingConfirm?.let { if (!auto) { resume(ctx); return } }
        if (auto && !unmetered(app)) return
        if (!installing.compareAndSet(false, true)) return
        error = null; progress = 0
        Thread({
            var committed = false
            try { committed = run(app, r, auto) }
            catch (e: Exception) { error = "Update failed: ${e.message ?: e.javaClass.simpleName}" }
            finally {
                waiting = false
                if (!committed) { progress = -1; installing.set(false); RouterServer.release() }
            }
        }, "tc-update").apply { isDaemon = true; start() }
    }

    /** Returns true once the session was committed (the receiver takes it from there). */
    private fun run(app: Context, r: Release, auto: Boolean): Boolean {
        val dir = File(app.cacheDir, "update").apply { mkdirs() }
        val file = File(dir, APK)
        try {
            val expected = r.sha256 ?: r.sumsUrl?.let { fetchSum(it) }
            val actual = download(r, file)
            if (expected != null && !MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())) {
                error = "The update did not pass verification"; return false
            }
            if (!sameApp(app, file)) { error = "The update did not pass verification"; return false }
            progress = 100

            val pi = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(app.packageName)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            try {
                pi.openSession(id).use { s ->
                    s.openWrite(APK, 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out, 1 shl 16) }
                        s.fsync(out)
                    }
                    // Never replace the app under a request: wait until nothing is in flight, then hold new requests
                    // off (RouterServer answers 503 + Retry-After) for the moment Android needs to swap the app.
                    waiting = true
                    val deadline = System.currentTimeMillis() + if (auto) 6 * 3600_000L else 30 * 60_000L
                    while (true) {
                        if (System.currentTimeMillis() > deadline) {
                            pi.abandonSession(id)
                            if (!auto) error = "Update postponed: the server stayed busy. Try again later."
                            return false
                        }
                        if (busyNow(auto)) { Thread.sleep(2000); continue }
                        RouterServer.hold(90_000)
                        if (RouterServer.inflight.get() == 0 && !ServerService.busy) break
                        RouterServer.release(); Thread.sleep(2000)
                    }
                    waiting = false
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    // Explicit, non-exported receiver: only Android's installer (through this PendingIntent) can report here.
                    val cb = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).setAction(ACTION), flags)
                    s.commit(cb.intentSender)
                }
                return true
            } catch (e: Exception) {
                runCatching { pi.abandonSession(id) }
                throw e
            }
        } finally { file.delete() }
    }

    /** Streams the APK to [file] and returns its SHA-256 (lowercase hex). */
    private fun download(r: Release, file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val c = URL(r.apkUrl).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = true; c.connectTimeout = 10000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "tokencast-android")
            if (c.responseCode !in 200..299) throw IllegalStateException("download answered ${c.responseCode}")
            if (c.url.protocol != "https") throw IllegalStateException("download left https")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: r.size
            file.outputStream().use { out ->
                c.inputStream.use { inp ->
                    val buf = ByteArray(1 shl 16); var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (done > 200L shl 20) throw IllegalStateException("download too large")
                        if (total > 0) progress = (done * 99 / total).toInt().coerceIn(0, 99)
                    }
                }
            }
        } finally { c.disconnect() }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Reads TokenCast.apk's line from a SHA256SUMS-style asset. Null when it has none. */
    private fun fetchSum(url: String): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000; c.setRequestProperty("User-Agent", "tokencast-android")
            val text = c.inputStream.bufferedReader().use { it.readText().take(64 * 1024) }
            sumLine.find(text)?.groupValues?.get(1)?.lowercase()
                ?: text.trim().lowercase().takeIf { hex64.matches(it) } // a bare TokenCast.apk.sha256
        } finally { c.disconnect() }
    }.getOrNull()

    /** The downloaded file is TokenCast, newer, and signed by the key the installed app is signed with. */
    @Suppress("DEPRECATION")
    private fun sameApp(ctx: Context, file: File): Boolean {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return false
        if (archive.packageName != ctx.packageName) return false
        val mine = pm.getPackageInfo(ctx.packageName, flags)
        if (archive.longVersionCode < mine.longVersionCode) return false
        val theirs = archive.signingInfo?.apkContentsSigners
        val ours = mine.signingInfo?.apkContentsSigners
        // Some Android versions don't report an archive's signers; then Android's own check at install time decides.
        if (theirs.isNullOrEmpty() || ours.isNullOrEmpty()) return true
        return ours.any { o -> theirs.any { t -> t == o } }
    }

    const val ACTION = "dev.tokencast.UPDATE_STATUS"
    private const val CHANNEL = "updates"
    private const val NOTE_ID = 2
    private const val CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL"

    /** Called from [MainActivity.onResume]: opens Android's confirm screen if it was waiting for TokenCast to come forward. */
    fun resume(ctx: Context) {
        val i = pendingConfirm ?: return
        if (runCatching { ctx.startActivity(Intent(i)) }.isSuccess) {
            pendingConfirm = null
            runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTE_ID) }
        }
    }

    /**
     * Only accepts the system package installer's confirm screen, as an explicit component with no URI grants,
     * so a stray Intent can never be launched under TokenCast's identity.
     */
    private fun safeConfirm(ctx: Context, i: Intent?): Intent? {
        i ?: return null
        if (i.action != CONFIRM_INSTALL) return null
        val ri = ctx.packageManager.resolveActivity(i, 0) ?: return null
        val ai = ri.activityInfo?.applicationInfo ?: return null
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM == 0) return null
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        return Intent(i).apply {
            component = android.content.ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
            flags = (flags and grants.inv()) or Intent.FLAG_ACTIVITY_NEW_TASK
            clipData = null
        }
    }

    internal fun onStatus(c: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = safeConfirm(c, i.getParcelableExtra(Intent.EXTRA_INTENT))
                if (confirm == null) { finish("The update did not pass verification"); return }
                // From the background Android blocks the confirm screen: keep it for when the app comes forward,
                // and post a notification that opens it.
                if (MainActivity.visible && runCatching { c.startActivity(confirm) }.isSuccess) return
                pendingConfirm = confirm
                notifyConfirm(c, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> finish(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> finish("Update cancelled")
            PackageInstaller.STATUS_FAILURE_INVALID, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            PackageInstaller.STATUS_FAILURE_CONFLICT -> finish("The update did not pass verification")
            PackageInstaller.STATUS_FAILURE_STORAGE -> finish("Not enough free space for the update")
            else -> finish("Update failed ($st)")
        }
    }

    private fun finish(err: String?) {
        progress = -1; error = err; waiting = false; pendingConfirm = null
        installing.set(false); RouterServer.release()
    }

    private fun notifyConfirm(c: Context, confirm: Intent) = runCatching {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(c, 3, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTE_ID, Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("TokenCast ${available?.version ?: ""} is ready to install".replace("  ", " "))
            .setContentText("Tap to finish the update").setContentIntent(pi).setAutoCancel(true).build())
    }
}

/** Declared in the manifest with exported="false": Android's installer reports here through our own PendingIntent. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { if (i.action == Updater.ACTION) Updater.onStatus(c, i) }
}
