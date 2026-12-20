package dev.tokencast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Test harness for the internet tunnel, reachable only from adb (the manifest guards it with DUMP, which only the
 * shell and system hold), the same way ServerService is exported to adb:
 *   adb shell am broadcast -n dev.tokencast/.TunnelReceiver -a dev.tokencast.TUNNEL_ON
 *   adb shell am broadcast -n dev.tokencast/.TunnelReceiver -a dev.tokencast.TUNNEL_OFF
 *   adb shell am broadcast -n dev.tokencast/.TunnelReceiver -a dev.tokencast.TUNNEL_STATUS   (prints state + url)
 *   ... -a dev.tokencast.TUNNEL_RESUME (as ServerService does on start), -a dev.tokencast.TUNNEL_KILL (crash cloudflared), -a dev.tokencast.TUNNEL_LOG (state + last cloudflared lines)
 */
class TunnelReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Tunnel.wanted(ctx) // binds the app context, so stop() can save "off" in a fresh process
        when (intent.action) {
            ON -> Tunnel.start(ctx)
            OFF -> Tunnel.stop()
            RESUME -> Tunnel.resume(ctx)        // what ServerService does on start
            KILL -> Tunnel.killForTest()        // SIGKILL cloudflared, to exercise the watchdog
        }
        resultData = "state=${Tunnel.state()} url=${Tunnel.url ?: "-"} wanted=${Tunnel.wanted(ctx)}" +
            (if (intent.action == LOG) "\n" + Tunnel.logText().lines().takeLast(200).joinToString("\n") else "")
    }

    companion object {
        const val ON = "dev.tokencast.TUNNEL_ON"
        const val OFF = "dev.tokencast.TUNNEL_OFF"
        const val STATUS = "dev.tokencast.TUNNEL_STATUS"
        const val RESUME = "dev.tokencast.TUNNEL_RESUME"
        const val KILL = "dev.tokencast.TUNNEL_KILL"
        const val LOG = "dev.tokencast.TUNNEL_LOG"
    }
}
