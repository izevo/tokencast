package dev.tokencast

import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pairing with CastCode. `castcode pair` on the computer shows a QR code holding
 * tokencast://pair?u=<computer pairing URL>&t=<one-time token>&n=<computer name>.
 * The phone sends its base URL, API key and model to that URL; the computer answers
 * with the address and password of its CastCode server so the phone can drive it.
 */
object Pairing {
    class Offer(val url: String, val token: String, val name: String, val remote: String? = null)
    class Result(val name: String, val web: String, val connect: String, val user: String, val pass: String,
                 val bridge: String = "", val secret: String = "")

    fun parse(text: String): Offer? {
        val u = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
        if (u.scheme != "tokencast" || u.host != "pair") return null
        val url = u.getQueryParameter("u") ?: return null
        val token = u.getQueryParameter("t") ?: return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val remote = u.getQueryParameter("r")?.takeIf { it.startsWith("https://") }?.trimEnd('/')
        return Offer(url.trimEnd('/'), token, u.getQueryParameter("n") ?: "your computer", remote)
    }

    /** Blocking: call off the main thread. */
    fun pair(o: Offer, baseUrl: String, apiKey: String, model: Model?, context: Int, router: Boolean = false): Result {
        // Same Wi-Fi first; if the router keeps devices apart, go through the computer's internet address.
        return try { pairAt(o.url, 3000, o, baseUrl, apiKey, model, context, router) }
        catch (e: java.io.IOException) { pairAt(o.remote ?: throw e, 15000, o, baseUrl, apiKey, model, context, router) }
    }

    private fun pairAt(url: String, connect: Int, o: Offer, baseUrl: String, apiKey: String, model: Model?, context: Int, router: Boolean): Result {
        // With free cloud providers added, CastCode gets the router: big cloud models first, this phone as backup.
        val m = if (router) JSONObject().put("id", Router.AUTO).put("name", "TokenCast router").put("context", 65536).put("output", 8192).put("router", true)
                else JSONObject().put("id", model?.id ?: "model").put("name", model?.name ?: "Phone model").put("context", context).put("output", minOf(4096, context / 4))
        val body = JSONObject()
            .put("token", o.token)
            .put("baseURL", baseUrl)
            .put("apiKey", apiKey)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("model", m)
        val c = URL("$url/pair").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = connect; c.readTimeout = 40000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val j = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299) throw IllegalStateException(j?.optString("error")?.takeIf { it.isNotEmpty() } ?: "The computer said $code")
            j ?: throw IllegalStateException("The computer sent an empty answer")
            return Result(j.optString("name", o.name), j.getString("web"), j.optString("connect", ""), j.optString("user", "opencode"), j.getString("password"),
                j.optString("bridge", ""), j.optString("secret", ""))
        } finally { c.disconnect() }
    }
}
