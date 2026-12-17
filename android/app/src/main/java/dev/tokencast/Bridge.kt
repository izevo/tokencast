package dev.tokencast

import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Internet bridge to CastCode, for Wi-Fi routers that keep devices apart.
 * The phone dials out to the computer's https address (an OpenTunnel route), long-polls for model requests,
 * runs each against the local llama-server and streams the answer back in pieces. Nothing listens on the phone.
 */
object Bridge {
    @Volatile private var running = false
    @Volatile var connected = false; private set
    private val workers = mutableListOf<Thread>()

    fun start(prefs: Prefs) {
        if (running || prefs.castBridge.isEmpty()) return
        running = true
        repeat(2) { n -> workers += Thread({ loop(prefs) }, "tc-bridge-$n").apply { isDaemon = true; start() } }
        ServerService.addLog("tokencast: CastCode bridge on (${prefs.castName})")
    }

    fun stop() { running = false; connected = false; workers.forEach { it.interrupt() }; workers.clear() }

    private fun loop(prefs: Prefs) {
        var backoff = 1000L
        while (running) {
            val base = prefs.castBridge; val secret = prefs.castSecret
            if (base.isEmpty()) { running = false; break }
            try {
                val c = open("$base/poll", secret).apply { readTimeout = 35_000 }
                val code = c.responseCode
                if (code == 403) { ServerService.addLog("tokencast: CastCode refused the bridge; pair again"); Thread.sleep(30_000); continue }
                connected = true; backoff = 1000L
                if (code == 204) { c.disconnect(); continue }
                val job = JSONObject(c.inputStream.bufferedReader().use { it.readText() }); c.disconnect()
                serve(base, secret, job)
            } catch (_: InterruptedException) { break
            } catch (e: Exception) {
                connected = false
                runCatching { Thread.sleep(backoff) }; backoff = minOf(backoff * 2, 15_000L)
            }
        }
    }

    private fun open(url: String, secret: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 30_000; setRequestProperty("x-bridge-secret", secret)
    }

    private fun post(url: String, secret: String, bytes: ByteArray, type: String = "application/octet-stream") {
        val c = open(url, secret)
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", type)
            c.setFixedLengthStreamingMode(bytes.size); c.outputStream.use { it.write(bytes) }; c.responseCode
        } finally { c.disconnect() }
    }

    private fun serve(base: String, secret: String, job: JSONObject) {
        val id = job.getString("id")
        var error: String? = null
        try {
            val local = URL("http://127.0.0.1:${Prefs.PORT}${job.getString("path")}").openConnection() as HttpURLConnection
            local.requestMethod = job.optString("method", "GET"); local.connectTimeout = 5000; local.readTimeout = 600_000
            val h = job.optJSONObject("headers")
            h?.keys()?.forEach { k -> if (k != "authorization") local.setRequestProperty(k, h.getString(k)) }
            local.setRequestProperty("Authorization", "Bearer ${Prefs(ServerService.appCtx ?: return).apiKey}")
            val body = Base64.decode(job.optString("body", ""), Base64.DEFAULT)
            if (body.isNotEmpty()) { local.doOutput = true; local.outputStream.use { it.write(body) } }
            val code = local.responseCode
            val headers = JSONObject()
            local.contentType?.let { headers.put("content-type", it) }
            post("$base/head/$id", secret, JSONObject().put("status", code).put("headers", headers).toString().toByteArray(), "application/json")
            val input = (if (code < 400) local.inputStream else local.errorStream) ?: return
            val buf = ByteArray(8192); val out = java.io.ByteArrayOutputStream()
            var last = System.currentTimeMillis()
            input.use {
                while (true) {
                    val n = it.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    // Batch small stream pieces so each round trip carries a few tokens.
                    if (out.size() > 16_384 || System.currentTimeMillis() - last > 120) {
                        post("$base/data/$id", secret, out.toByteArray()); out.reset(); last = System.currentTimeMillis()
                    }
                }
            }
            if (out.size() > 0) post("$base/data/$id", secret, out.toByteArray())
            local.disconnect()
        } catch (e: Exception) { error = e.message ?: "phone error" }
        runCatching { post("$base/end/$id" + (error?.let { "?error=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""), secret, ByteArray(0)) }
    }
}
