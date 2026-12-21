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
        get() = sp.getString("modelId", Models.DEFAULT_ID)!!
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
    /** Desk server: keep the screen on (dimmed after a minute) while plugged in, so the phone never locks. */
    var awakeWhenPlugged: Boolean get() = bool("awake", true); set(v) = setB("awake", v)
    var extraArgs: String get() = sp.getString("extra", "") ?: ""; set(v) { sp.edit().putString("extra", v).apply() }
    var chatRouter: Boolean get() = bool("chatRouter", true); set(v) = setB("chatRouter", v)

    /** Update automatically: check GitHub releases and install when idle. */
    var autoUpdate: Boolean get() = bool("autoUpdate", true); set(v) = setB("autoUpdate", v)
    /** A light haptic each time a request lands while the Router tab is open. */
    var landHaptic: Boolean get() = bool("landHaptic", true); set(v) = setB("landHaptic", v)
    /** versionName the app last ran as, to say "Updated to X" once after an update. */
    var lastVersion: String get() = sp.getString("lastVersion", "")!!; set(v) = sp.edit().putString("lastVersion", v).apply()
    /** First run (dark Core, "Tap the core") is over. Existing installs count as done. */
    var firstRunDone: Boolean get() = bool("firstRunDone", wantRunning || totalRequests > 0); set(v) = setB("firstRunDone", v)
    /** The one-time Internet explainer was accepted. */
    var internetExplained: Boolean get() = bool("netExplained", false); set(v) = setB("netExplained", v)
    /** Day the free quota was last seen, for the Home "Refilled" moment. */
    var refillDay: String get() = sp.getString("refillDay", "")!!; set(v) = sp.edit().putString("refillDay", v).apply()
    /** Best writing speed actually measured on this phone (server requests or the auto-tune bench), and on which model. */
    var bestTps: Float get() = sp.getFloat("best_tps", 0f); set(v) = sp.edit().putFloat("best_tps", v).apply()
    var bestTpsModel: String get() = sp.getString("best_tps_model", "")!!; set(v) = sp.edit().putString("best_tps_model", v).apply()
    /** Best measured writing speed per model id (0 = never measured). */
    fun bestTpsFor(id: String): Float = sp.getFloat("best_tps:$id", 0f)
    fun setBestTpsFor(id: String, v: Float) = sp.edit().putFloat("best_tps:$id", v).apply()

    // ---------- hub (Hub.kt) ----------

    /** The welcome email page was answered (Continue or Skip). Defaults to false for everyone, existing installs included. */
    var welcomeDone: Boolean get() = bool("welcome_done", false); set(v) = setB("welcome_done", v)
    /** The hub confirmed a subscription. The address itself is not kept after that. */
    var subscribed: Boolean get() = bool("subscribed", false); set(v) = setB("subscribed", v)
    /** An address waiting to be sent to the hub (empty when none), and when it was entered. Cleared once sent, or after 7 days. */
    var pendingEmail: String get() = sp.getString("pending_email", "")!!; set(v) = sp.edit().putString("pending_email", v).apply()
    var pendingEmailAt: Long get() = long("pending_email_at"); set(v) = setL("pending_email_at", v)
    fun clearPendingEmail() = sp.edit().remove("pending_email").remove("pending_email_at").apply()
    /** Last /v1/config body and when it was last asked for. */
    var hubConfig: String get() = sp.getString("hub_config", "")!!; set(v) = sp.edit().putString("hub_config", v).apply()
    var hubConfigAt: Long get() = long("hub_config_at"); set(v) = setL("hub_config_at", v)
    /** Announcement ids the user closed, newline separated, newest last. */
    var dismissedAnnouncements: String get() = sp.getString("ann_dismissed", "")!!; set(v) = sp.edit().putString("ann_dismissed", v).apply()
    /** OpenRouter sign-in in progress: the PKCE code_verifier and when it was made (empty when none). */
    var orVerifier: String get() = sp.getString("or_verifier", "")!!; set(v) = sp.edit().putString("or_verifier", v).apply()
    var orVerifierAt: Long get() = long("or_verifier_at"); set(v) = setL("or_verifier_at", v)
    fun clearOrVerifier() = sp.edit().remove("or_verifier").remove("or_verifier_at").commit()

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
