package dev.tokencast

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * One-tap OpenRouter sign-in, OAuth PKCE as in https://openrouter.ai/docs/use-cases/oauth-pkce.
 *
 * 1. A fresh code_verifier (64 random bytes, base64url) is kept in prefs with the time it was made.
 * 2. The browser opens openrouter.ai/auth with the S256 challenge and the hub's https callback.
 * 3. The hub redirects to tokencast://oauth/openrouter?code=…, which MainActivity hands to [take].
 * 4. [exchange] trades code + verifier for a key at /api/v1/auth/keys.
 * A link that arrives with no verifier, or one older than 10 minutes, is ignored. The code is useless without the
 * verifier, which never leaves this phone except in the exchange, so another app catching the link gains nothing.
 */
object OpenRouterAuth {
    const val PROVIDER = "openrouter"
    val CALLBACK = "$HUB_URL/oauth/openrouter"
    private const val TTL = 10 * 60_000L

    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun challenge(verifier: String): String = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** Makes and stores a new verifier; returns the URL to open. */
    fun begin(ctx: Context): String {
        val raw = ByteArray(64).also { SecureRandom().nextBytes(it) }
        val verifier = b64url(raw)
        val p = Prefs(ctx)
        p.orVerifier = verifier; p.orVerifierAt = System.currentTimeMillis()
        return "https://openrouter.ai/auth?callback_url=" + URLEncoder.encode(CALLBACK, "UTF-8") +
            "&code_challenge=" + challenge(verifier) + "&code_challenge_method=S256"
    }

    fun cancel(ctx: Context) { Prefs(ctx).clearOrVerifier() }

    /** tokencast://oauth/openrouter… (any query). */
    fun isCallback(u: Uri) = u.scheme == "tokencast" && u.host == "oauth" && u.path?.trimEnd('/') == "/openrouter"

    /** What came back: [code] is null when the user cancelled or OpenRouter sent an error. */
    class Callback(val code: String?, val verifier: String)

    /**
     * Accepts the callback only while a sign-in is pending and less than 10 minutes old. Either way the verifier is
     * used up: one link per sign-in, so a replayed or second link is ignored.
     */
    fun take(ctx: Context, u: Uri): Callback? {
        if (!isCallback(u)) return null
        val p = Prefs(ctx)
        val verifier = p.orVerifier
        val age = System.currentTimeMillis() - p.orVerifierAt
        if (verifier.isEmpty()) return null
        p.clearOrVerifier()
        if (age !in 0..TTL) return null
        val code = runCatching { u.getQueryParameter("code") }.getOrNull()?.trim()
            ?.takeIf { it.length in 1..1024 && it.none { c -> c.isWhitespace() || c.isISOControl() } }
        return Callback(code, verifier)
    }

    /** Blocking. The key on success, else a sentence for the user. */
    fun exchange(code: String, verifier: String): Result<String> = runCatching {
        val c = URL("https://openrouter.ai/api/v1/auth/keys").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject().put("code", code).put("code_verifier", verifier).put("code_challenge_method", "S256")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = c.responseCode
            val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(4096) }.orEmpty()
            if (status in 200..299) {
                val key = runCatching { JSONObject(text).optString("key") }.getOrDefault("").trim()
                if (key.length !in 16..512 || key.any { it.isWhitespace() || it.isISOControl() }) throw Problem("OpenRouter did not send a key. Try again.")
                return@runCatching key
            }
            throw Problem(when {
                text.contains("expired", true) -> "That sign-in expired. Try again."
                status == 400 || status == 401 || status == 403 || status == 404 -> "OpenRouter did not accept the sign-in. Try again."
                status == 429 -> "OpenRouter is busy. Try again in a minute."
                else -> "OpenRouter said $status. Try again."
            })
        } finally { c.disconnect() }
    }.recoverCatching { e -> throw if (e is Problem) e else Problem("Could not reach OpenRouter. Check the connection and try again.") }

    class Problem(msg: String) : Exception(msg)
}
