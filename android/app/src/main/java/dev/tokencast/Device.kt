package dev.tokencast

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/** Reads phone and server stats. Everything here is best-effort: a missing value shows as "–". */
object Device {

    private fun read(path: String) = runCatching { File(path).readText().trim() }.getOrNull()

    private val cpuCount by lazy { Runtime.getRuntime().availableProcessors() }

    private fun maxFreq(cpu: Int) = read("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")?.toLongOrNull()

    /** Hex mask of the cores with the highest max clock (cpu6+7 = "C0" on a Dimensity 920). */
    /** The performance cores: every core with at least 60% of the strongest core's capacity. A Snapdragon 888 gets its
     *  X1 and three A78s (cpu4-7), a Dimensity 920 its two A78s; the small A55s are left out, they slow llama.cpp down. */
    fun bigCoreMask(): String {
        val caps = (0 until cpuCount).map { it to (read("/sys/devices/system/cpu/cpu$it/cpu_capacity")?.toLongOrNull() ?: 0L) }
        val freqs = if (caps.any { it.second > 0 }) caps else (0 until cpuCount).map { it to (maxFreq(it) ?: 0L) }
        val top = freqs.maxOf { it.second }
        if (top == 0L) return ""
        val cut = if (freqs === caps) top * 0.6 else top * 0.82
        val big = freqs.filter { it.second >= cut }.map { it.first }
        if (big.size == cpuCount) return "" // all cores equal (emulator): nothing to pin
        val mask = big.fold(0L) { acc, c -> acc or (1L shl c) }
        return java.lang.Long.toHexString(mask).uppercase()
    }

    fun bigCoreCount(): Int {
        val m = bigCoreMask(); return if (m.isEmpty()) cpuCount else java.lang.Long.bitCount(m.toLong(16))
    }

    /** Current clock (MHz) of the fastest core, or null if the kernel hides it. */
    fun bigCoreMhz(): Long? {
        val cpu = (0 until cpuCount).maxByOrNull { maxFreq(it) ?: 0L } ?: return null
        return read("/sys/devices/system/cpu/cpu$cpu/cpufreq/scaling_cur_freq")?.toLongOrNull()?.div(1000)
    }

    fun rssMb(pid: Int): Long? {
        if (pid <= 0) return null
        val line = read("/proc/$pid/status")?.lineSequence()?.firstOrNull { it.startsWith("VmRSS:") } ?: return null
        return line.filter { it.isDigit() }.toLongOrNull()?.div(1024)
    }

    fun batteryTempC(ctx: Context): Double? {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10.0
    }

    fun thermal(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 29) return "–"
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Cool"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm"
            PowerManager.THERMAL_STATUS_MODERATE -> "Hot"
            PowerManager.THERMAL_STATUS_SEVERE -> "Throttling"
            else -> "Critical"
        }
    }

    /** MB of RAM the system could hand out right now, and total. */
    fun memMb(): Pair<Long, Long>? = runCatching {
        val m = File("/proc/meminfo").readLines().associate { l -> l.substringBefore(':') to (l.filter { it.isDigit() }.toLongOrNull() ?: 0L) }
        (m["MemAvailable"] ?: 0L) / 1024 to (m["MemTotal"] ?: 0L) / 1024
    }.getOrNull()

    data class Battery(val level: Int, val charging: Boolean, val plugged: Boolean)

    fun battery(ctx: Context): Battery? {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return Battery(if (lvl >= 0) lvl * 100 / scale else -1,
            st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL,
            i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }

    /** A USB cable is plugged in (power or data). Says nothing about whether a computer is using it. */
    fun usbPlugged(ctx: Context): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == BatteryManager.BATTERY_PLUGGED_USB
    }

    fun batteryUnrestricted(ctx: Context) =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

    fun backgroundRestricted(ctx: Context) =
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isBackgroundRestricted

    fun notificationsOn(ctx: Context) =
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).areNotificationsEnabled()

    fun cpuCount() = cpuCount

    fun wifiIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()

    /** Live progress from /slots: is anything generating, and total tokens decoded so far in active requests. */
    fun slots(key: String): Pair<Boolean, Long>? = runCatching {
        val c = URL("http://127.0.0.1:${Prefs.LLAMA_PORT}/slots").openConnection() as HttpURLConnection
        c.connectTimeout = 800; c.readTimeout = 800
        c.setRequestProperty("Authorization", "Bearer $key")
        val a = org.json.JSONArray(c.inputStream.bufferedReader().readText())
        var busy = false; var n = 0L
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (!o.optBoolean("is_processing")) continue
            busy = true
            val nt = o.opt("next_token")
            val t = when (nt) { is org.json.JSONArray -> nt.optJSONObject(0); is org.json.JSONObject -> nt; else -> null }
            n += t?.optLong("n_decoded") ?: 0L
        }
        busy to n
    }.getOrNull()

    data class Metrics(val genTps: Double?, val promptTps: Double?, val tokensOut: Long?, val busy: Boolean)

    /** Reads llama-server's Prometheus /metrics endpoint. */
    fun metrics(key: String): Metrics? = runCatching {
        val c = URL("http://127.0.0.1:${Prefs.LLAMA_PORT}/metrics").openConnection() as HttpURLConnection
        c.connectTimeout = 800; c.readTimeout = 800
        c.setRequestProperty("Authorization", "Bearer $key")
        val text = c.inputStream.bufferedReader().readText()
        fun v(name: String) = Regex("^llamacpp:$name\\s+([0-9.eE+-]+)", RegexOption.MULTILINE)
            .find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        Metrics(v("predicted_tokens_seconds"), v("prompt_tokens_seconds"),
            v("tokens_predicted_total")?.toLong(), (v("requests_processing") ?: 0.0) > 0)
    }.getOrNull()
}
