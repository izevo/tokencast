package dev.tokencast

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import java.net.Inet4Address

/**
 * Advertises the server on the local network with mDNS/DNS-SD as `_tokencast._tcp` on port 8080, so CastCode finds
 * the phone after its Wi-Fi address changes (`dns-sd -B _tokencast._tcp`). TXT: version and path only; never the
 * key, the phone's make or model, or the model it runs. Neutral instance name ("TokenCast-3f9a", stable per phone).
 * Routers with client isolation still pass mDNS, so CastCode treats what it finds as a hint and probes it.
 *
 * Only while the server listens on the network, and only on a private network: the phone's Wi-Fi/Ethernet address
 * is in a private range, the network is not behind a captive portal (hotels, cafés, airports) and is unmetered.
 * It re-checks whenever the network changes and stops advertising when the phone moves to one that doesn't qualify.
 */
object Discovery {
    const val TYPE = "_tokencast._tcp"
    private var nsd: NsdManager? = null
    private var listener: NsdManager.RegistrationListener? = null
    private var advertised: String? = null
    private var app: Context? = null
    private var watch: ConnectivityManager.NetworkCallback? = null

    @Synchronized fun start(ctx: Context) {
        val a = ctx.applicationContext
        app = a
        val prefs = Prefs(a)
        if (!prefs.lan) { stop(); return }
        watchNetwork(a)
        if (!privateNetwork(a)) { unregister(); return }
        val version = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() ?: "?"
        if (listener != null && advertised == version) return
        unregister()
        val id = runCatching { Settings.Secure.getString(a.contentResolver, Settings.Secure.ANDROID_ID) }.getOrNull() ?: "tokencast"
        val info = NsdServiceInfo().apply {
            serviceName = "TokenCast-%04x".format(id.hashCode() and 0xffff)
            serviceType = TYPE
            port = Prefs.PORT
            setAttribute("version", version)
            setAttribute("path", "/v1")
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) { ServerService.addLog("tokencast: advertised on this network as \"${s.serviceName}\"") }
            override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) {
                ServerService.addLog("tokencast: network advertising failed ($code)")
                synchronized(this@Discovery) { if (listener === this) { listener = null; advertised = null } }
            }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
        }
        val m = a.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        runCatching { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onSuccess { nsd = m; listener = l; advertised = version }
            .onFailure { ServerService.addLog("tokencast: network advertising unavailable: ${it.message}") }
    }

    @Synchronized fun stop() {
        unregister()
        watch?.let { cb -> runCatching { app?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        watch = null
    }

    @Synchronized private fun unregister() {
        val l = listener ?: return
        runCatching { nsd?.unregisterService(l) }
        listener = null; advertised = null
        ServerService.addLog("tokencast: stopped advertising on the network")
    }

    /** The active network is one we are willing to announce the server on. */
    fun privateNetwork(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        if (!(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return false
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
        val lp: LinkProperties = cm.getLinkProperties(n) ?: return false
        val v4 = lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().filter { !it.isLoopbackAddress }
        v4.isNotEmpty() && v4.all { it.isSiteLocalAddress }   // 10/8, 172.16/12, 192.168/16
    }.getOrDefault(false)

    /** Re-checks on every network change: moving to a café's Wi-Fi stops the announcement, coming home restarts it. */
    private fun watchNetwork(a: Context) {
        if (watch != null) return
        val cm = a.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = recheck()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = recheck()
            override fun onLost(network: Network) = recheck()
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) watch = cb
    }

    private fun recheck() {
        val a = app ?: return
        if (!ServerService.alive) return
        runCatching { start(a) }
    }
}
