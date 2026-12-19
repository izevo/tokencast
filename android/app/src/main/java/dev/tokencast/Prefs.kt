package dev.tokencast

import android.content.Context
import java.security.SecureRandom

/** All user settings and lifetime counters. Plain SharedPreferences. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("tokencast", Context.MODE_PRIVATE)

    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun setB(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun setI(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun long(k: String) = sp.getLong(k, 0L)
    private fun setL(k: String, v: Long) = sp.edit().putLong(k, v).apply()

    var apiKey: String
        get() = sp.getString("apiKey", null) ?: newKey().also { apiKey = it }
        set(v) = sp.edit().putString("apiKey", v).apply()

    var modelId: String
        get() = sp.getString("modelId", Models.catalog.first().id)!!
        set(v) = sp.edit().putString("modelId", v).apply()

    var lan: Boolean get() = bool("lan", true); set(v) = setB("lan", v)

    /** Threads that write the answer (decode): one per performance core. Measured on a Snapdragon 888 (4 fast cores):
     *  2 threads 30 tok/s, 4 threads 43 tok/s, 5 threads 28 tok/s. */
    var threads: Int get() = int("threads", Device.bigCoreCount()); set(v) = setI("threads", v)
    /** Threads that read the prompt (prefill): the performance cores, at least 4. */
    var batchThreads: Int get() = int("bthreads", maxOf(4, Device.bigCoreCount())); set(v) = setI("bthreads", v)
    /** Settings from before 0.6.1 used 2 writing threads on every phone; bump once on phones with more fast cores. */
    fun tuneForThisPhone() {
        if (bool("tuned061", false)) return
        val big = Device.bigCoreCount()
        if (big > 2 && threads == 2) { threads = big; batchThreads = maxOf(4, big) }
        setB("tuned061", true)
    }
    var ctx: Int get() = int("ctx", 8192); set(v) = setI("ctx", v)
    /** Requests served at the same time. They share one context window (--kv-unified). */
    var parallel: Int get() = int("parallel", 2); set(v) = setI("parallel", v)

    /** n-gram drafting: speeds up output that repeats text already in the conversation. */
    var spec: Boolean get() = bool("spec", false); set(v) = setB("spec", v)
    /** Pin answer-writing threads to the fastest CPU cores (the two Cortex-A78s on a Dimensity 920). */
    var pinBigCores: Boolean get() = bool("pin", true); set(v) = setB("pin", v)
    /** Store the context cache at 8 bits: half the memory, slightly slower prompt reading. */
    var kvQ8: Boolean get() = bool("kvq8", false); set(v) = setB("kvq8", v)

    /** The user wants the server on. The watchdog, boot receiver and keep-alive job all obey this. */
    var wantRunning: Boolean get() = bool("want", false); set(v) = setB("want", v)
    /** Start the server automatically after the phone reboots. */
    var startOnBoot: Boolean get() = bool("boot", true); set(v) = setB("boot", v)

    // Lifetime counters (survive restarts)
    var totalRequests: Long get() = long("tReq"); set(v) = setL("tReq", v)
    var totalTokensOut: Long get() = long("tOut"); set(v) = setL("tOut", v)
    var totalTokensIn: Long get() = long("tIn"); set(v) = setL("tIn", v)
    var totalRestarts: Long get() = long("tRestart"); set(v) = setL("tRestart", v)
    var servingMs: Long get() = long("tServe"); set(v) = setL("tServe", v)

    // The computer paired with CastCode (empty when none)
    var castName: String get() = sp.getString("castName", "")!!; set(v) = sp.edit().putString("castName", v).apply()
    var castWeb: String get() = sp.getString("castWeb", "")!!; set(v) = sp.edit().putString("castWeb", v).apply()
    var castUser: String get() = sp.getString("castUser", "")!!; set(v) = sp.edit().putString("castUser", v).apply()
    /** One-time sign-in link for CastCode's web interface; used on the next open, then cleared. */
    var castConnect: String get() = sp.getString("castConnect", "")!!; set(v) = sp.edit().putString("castConnect", v).apply()
    var castBridge: String get() = sp.getString("castBridge", "")!!; set(v) = sp.edit().putString("castBridge", v).apply()
    var castSecret: String get() = sp.getString("castSecret", "")!!; set(v) = sp.edit().putString("castSecret", v).apply()
    var castPass: String get() = sp.getString("castPass", "")!!; set(v) = sp.edit().putString("castPass", v).apply()

    /** Last time the provider list was checked on GitHub. */
    var catalogCheckedAt: Long get() = long("catChecked"); set(v) = setL("catChecked", v)
    /** The Chat tab answers through the router (cloud first) instead of only this phone. */
    var chatRouter: Boolean get() = bool("chatRouter", true); set(v) = setB("chatRouter", v)

    var customModels: String
        get() = sp.getString("custom", "[]")!!
        set(v) = sp.edit().putString("custom", v).apply()

    companion object {
        /** The public port: the router, in front of everything. */
        const val PORT = 8080
        /** llama-server, reachable only from this phone, behind the router. */
        const val LLAMA_PORT = 8081
        fun newKey(): String {
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            return "sk-tc-" + b.joinToString("") { "%02x".format(it) }
        }
    }
}
