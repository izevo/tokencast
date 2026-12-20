package dev.tokencast

import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/**
 * Pairing with CastCode. `castcode pair` on the computer shows a QR code holding
 * tokencast://pair?u=<computer pairing URL>&t=<one-time token>&n=<computer name>.
 * The phone sends its base URL, API key and model to that URL; the computer answers
 * with the address and password of its CastCode server so the phone can drive it.
 *
 * Besides the single `baseURL` (kept for CastCode 0.3.0), the phone sends `baseURLs`: every address it can be reached
 * at, best first (USB cable, USB tethering, Wi-Fi/LAN, internet tunnel). CastCode probes them, adds its own paths
 * (adb forward, mDNS, the bridge) and uses the first that answers.
 *
 * Because pairing hands over the API key, only CastCode's own addresses are accepted: the pairing listener on the
 * computer's local address (private IPv4/IPv6, loopback for a USB cable, or a .local name) over http, and CastCode's
 * OpenTunnel routes (https://<route>.<id>.opentunnel.xyz) for the internet fallback and the bridge. The app still asks
 * the user before sending anything (MainActivity.pairWith).
 */
object Pairing {
    class Offer(val url: String, val token: String, val name: String, val remote: String? = null)
    class Result(val name: String, val web: String, val connect: String, val user: String, val pass: String,
                 val bridge: String = "", val secret: String = "")

    fun parse(text: String): Offer? {
        val u = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
        if (u.scheme != "tokencast" || u.host != "pair") return null
        val url = u.getQueryParameter("u")?.trimEnd('/') ?: return null
        val token = u.getQueryParameter("t")?.takeIf { it.length in 8..256 } ?: return null
        if (!localPairUrl(url) && !tunnelUrl(url)) return null
        val remote = u.getQueryParameter("r")?.trimEnd('/')?.takeIf { tunnelUrl(it) }
        val name = (u.getQueryParameter("n") ?: "your computer").filter { !it.isISOControl() }.take(64).ifBlank { "your computer" }
        return Offer(url, token, name, remote)
    }

    /** CastCode's internet routes live on OpenTunnel. */
    private const val TUNNEL_DOMAIN = ".opentunnel.xyz"

    private fun parts(url: String): java.net.URL? = runCatching { java.net.URL(url) }.getOrNull()?.takeIf {
        it.userInfo == null && it.host.isNotEmpty() && it.query == null && it.ref == null
    }

    /** https on a CastCode OpenTunnel route, default port. Used for the pairing fallback and the bridge. */
    fun tunnelUrl(url: String): Boolean {
        val p = parts(url) ?: return false
        val h = p.host.lowercase()
        return p.protocol == "https" && (p.port == -1 || p.port == 443) && h.endsWith(TUNNEL_DOMAIN) &&
            h.length > TUNNEL_DOMAIN.length && h.all { it.isLetterOrDigit() || it == '.' || it == '-' }
    }

    /** The pairing listener on the computer's own network address: a private, link-local or loopback IP, or a .local name. */
    fun localPairUrl(url: String): Boolean {
        val p = parts(url) ?: return false
        if (p.protocol != "http" && p.protocol != "https") return false
        if (p.path.isNotEmpty() && p.path != "/") return false
        val h = p.host.removePrefix("[").removeSuffix("]").lowercase()
        if (h.endsWith(".local") && h.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return true
        return privateIp(h)
    }

    /** A literal IP address in a private, CGNAT (Tailscale), link-local or loopback range. Never resolves names. */
    fun privateIp(h: String): Boolean {
        val v4 = h.split('.').takeIf { it.size == 4 }?.map { it.toIntOrNull() ?: return false }
        if (v4 != null) {
            if (v4.any { it !in 0..255 }) return false
            val (a, b) = v4[0] to v4[1]
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
                (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        val lit = h.substringBefore('%')
        // Only hex digits, ':' and '.': a literal, so getByName parses it and never goes to DNS.
        if (':' !in lit || !lit.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' }) return false
        val addr = runCatching { java.net.InetAddress.getByName(lit) }.getOrNull() ?: return false
        if (addr !is java.net.Inet6Address) return false
        val first = addr.address[0].toInt() and 0xff
        return addr.isLoopbackAddress || addr.isLinkLocalAddress || (first and 0xfe) == 0xfc
    }

    /** The host to show the user in the consent dialog. */
    fun hostOf(url: String): String = parts(url)?.let { if (it.port > 0) "${it.host}:${it.port}" else it.host } ?: url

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
            .put("baseURLs", candidates())
            .put("port", Prefs.PORT)
            .put("bridge", true) // this phone can dial out to CastCode's bridge when nothing else reaches it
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
            // The bridge is only ever a CastCode OpenTunnel route; anything else is dropped (no bridge).
            val bridge = j.optString("bridge", "").trimEnd('/').takeIf { tunnelUrl(it.removeSuffix("/bridge")) && it.endsWith("/bridge") } ?: ""
            return Result(j.optString("name", o.name).take(64), j.getString("web"), j.optString("connect", ""), j.optString("user", "opencode"), j.getString("password"),
                bridge, if (bridge.isEmpty()) "" else j.optString("secret", ""))
        } finally { c.disconnect() }
    }

    /**
     * Every base URL this phone's server can be reached at, best first, as {kind, url}:
     * usb (127.0.0.1, reached through `adb forward`), usb-tether (rndis/ncm address while USB tethering is on),
     * wifi / lan (only when the server listens on the network), tunnel (the public https address, when on).
     */
    fun candidates(): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        fun add(kind: String, url: String) { if (seen.add(url)) out.put(JSONObject().put("kind", kind).put("url", url)) }
        add("usb", "http://127.0.0.1:${Prefs.PORT}/v1")
        val lan = ServerService.appCtx?.let { Prefs(it).lan } ?: true
        if (lan) {
            val found = runCatching {
                NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
                    .mapNotNull { nif ->
                        val ip = nif.inetAddresses.toList().firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                            ?.hostAddress ?: return@mapNotNull null
                        val n = nif.name
                        val kind = when {
                            n.startsWith("rndis") || n.startsWith("ncm") || n.startsWith("usb") -> "usb-tether"
                            n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") -> "wifi"
                            n.startsWith("eth") -> "lan"
                            else -> return@mapNotNull null // cellular (rmnet, ccmni), VPN (tun), Wi-Fi Direct: not useful here
                        }
                        kind to ip
                    }
            }.getOrDefault(emptyList())
            for (k in listOf("usb-tether", "wifi", "lan")) found.filter { it.first == k }.forEach { add(k, "http://${it.second}:${Prefs.PORT}/v1") }
        }
        Tunnel.url?.trimEnd('/')?.takeIf { it.startsWith("https://") }?.let { add("tunnel", if (it.endsWith("/v1")) it else "$it/v1") }
        return out
    }
}
