package dev.tokencast

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The router: free cloud providers (the user's own free-tier keys) plus the phone's own model behind one API key.
 *
 * The provider catalog (signup links, base URLs, models, free limits) ships in assets/providers.json and refreshes
 * itself from the TokenCast repo, so new free providers appear without an app update. Keys never leave the phone
 * except to the provider they belong to, and are stored encrypted with a key from the Android Keystore.
 */
object Router {
    const val CATALOG_URL = "https://raw.githubusercontent.com/izevo/tokencast/main/router/providers.json"
    const val AUTO = "auto"

    data class PModel(val id: String, val name: String, val context: Int, val tools: Boolean)
    data class Provider(
        val id: String, val name: String, val baseUrl: String, val signupUrl: String,
        val models: List<PModel>, val rpm: Int, val rpd: Int, val tpd: Long, val tokensPerDay: Long,
        val limitsNote: String, val privacyNote: String, val color: String, val headers: Map<String, String>,
        val blurb: String, val steps: String, val trains: String, val keyPrefix: String,
        /** "key" (the user brings a free key) or "none" (no sign-up: live with no unlock, no Authorization header). */
        val auth: String = "key",
        /** Regex for the shape of this provider's keys; empty when unknown. Used only to recognise a copied key. */
        val keyPattern: String = "",
        /** The page where the user creates a key (falls back to signup_url). */
        val keyUrl: String = "",
        /** Short display name for tight spots (the mesh). */
        val short: String = "",
        /** Tried after every other cloud provider whatever the user's order (slow or volunteer-run). */
        val tryLast: Boolean = false,
    ) {
        val noKey get() = auth == "none"
        val label get() = short.ifEmpty { name.removePrefix("Google ").substringBefore(' ') }
        val keyPage get() = keyUrl.ifEmpty { signupUrl }
        val keyRegex: Regex? by lazy { keyPattern.takeIf { it.isNotEmpty() }?.let { runCatching { Regex(it) }.getOrNull() } }
    }
    data class Hit(val at: Long, val provider: String, val model: String, val code: Int, val ms: Long, val tokens: Long, val fellBack: Boolean)

    @Volatile private var catalog: List<Provider> = emptyList()
    @Volatile var catalogVersion = 0; private set
    @Volatile var catalogUpdated = ""; private set
    @Volatile var quickSetup: List<String> = emptyList(); private set
    val recent = java.util.concurrent.ConcurrentLinkedDeque<Hit>()
    /** Provider id -> epoch ms until which it is skipped (rate limited or failing). */
    val cooldown = ConcurrentHashMap<String, Long>()
    val lastError = ConcurrentHashMap<String, String>()

    // ---------- catalog ----------

    fun providers(ctx: Context): List<Provider> {
        if (catalog.isEmpty()) load(ctx)
        return catalog
    }
    fun byId(ctx: Context, id: String) = providers(ctx).firstOrNull { it.id == id }

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "providers.json")

    private fun load(ctx: Context) {
        val bundled = runCatching { ctx.assets.open("providers.json").bufferedReader().use { JSONObject(it.readText()) } }.getOrNull()
        val cached = runCatching { JSONObject(cacheFile(ctx).readText()) }.getOrNull()
        val best = listOfNotNull(bundled, cached).maxByOrNull { it.optInt("version") } ?: return
        use(best)
    }

    private fun use(o: JSONObject) {
        catalog = parse(o); catalogVersion = o.optInt("version"); catalogUpdated = o.optString("updated")
        quickSetup = o.optJSONArray("quick_setup")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    }

    /** Tolerant: a provider with a missing or odd field is skipped (or the field defaults); it never rejects the
     *  whole catalog. Providers without a usable model are skipped too, so callers can rely on models being non-empty. */
    private fun parse(o: JSONObject): List<Provider> {
        val a = o.optJSONArray("providers") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> runCatching { provider(a.getJSONObject(i)) }.getOrNull() }
    }

    private fun provider(p: JSONObject): Provider? {
        val id = p.optString("id").trim(); val name = p.optString("name").trim(); val base = p.optString("base_url").trim().trimEnd('/')
        if (id.isEmpty() || name.isEmpty() || !base.startsWith("https://")) return null
        val l = p.optJSONObject("limits") ?: JSONObject()
        val ms = p.optJSONArray("models") ?: JSONArray(); val hs = p.optJSONObject("headers") ?: JSONObject()
        val models = (0 until ms.length()).mapNotNull { j ->
            val m = ms.optJSONObject(j) ?: return@mapNotNull null
            val mid = m.optString("id").trim().ifEmpty { return@mapNotNull null }
            PModel(mid, m.optString("name").ifBlank { mid }, m.optInt("context", 32768).takeIf { it > 0 } ?: 32768, m.optBoolean("tools", true))
        }
        if (models.isEmpty()) return null
        val headers = hs.keys().asSequence().mapNotNull { k -> hs.opt(k)?.takeIf { it != JSONObject.NULL }?.let { k to it.toString() } }.toMap()
        return Provider(
            id, name, base, p.optString("signup_url").ifBlank { p.optString("key_url") },
            models,
            l.optInt("rpm", 0), l.optInt("rpd", 0), l.optLong("tpd", 0), p.optLong("tokens_per_day", 0),
            l.optString("notes", ""), p.optString("privacy", ""), p.optString("color", "#8E8E93"),
            headers,
            p.optString("blurb"), p.optString("steps"), p.optString("trains", "unknown"), p.optString("key_prefix"),
            if (p.optString("auth") == "none") "none" else "key", p.optString("key_pattern"), p.optString("key_url"), p.optString("short"),
            p.optBoolean("try_last", false),
        )
    }

    /** Fetches the latest catalog from GitHub at most every [maxAgeMs] (12 hours by default; the Router tab asks for
     *  1 hour when it opens). Blocking; call off the main thread. Returns true when a newer list was taken. */
    fun refresh(ctx: Context, force: Boolean = false, maxAgeMs: Long = 12 * 3_600_000L): Boolean {
        val prefs = Prefs(ctx)
        if (!force && System.currentTimeMillis() - prefs.catalogCheckedAt < maxAgeMs) return false
        var took = false
        runCatching {
            val c = URL(CATALOG_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", "tokencast-android")
            val text = c.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            val list = parse(o) // a malformed file throws here (or parses empty), keeping the old one
            if (list.isNotEmpty() && o.optInt("version") > catalogVersion) {
                cacheFile(ctx).writeText(text); use(o); took = true
            }
            prefs.catalogCheckedAt = System.currentTimeMillis()
        }
        return took
    }

    // ---------- keys (encrypted with the Android Keystore) ----------

    private const val KEY_ALIAS = "tokencast-router"
    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
    private fun sp(ctx: Context) = ctx.getSharedPreferences("router", Context.MODE_PRIVATE)
    private val keyCache = ConcurrentHashMap<String, String>()

    fun setKey(ctx: Context, id: String, key: String?) {
        keyCache.remove(id)
        if (key.isNullOrBlank()) { sp(ctx).edit().remove("k_$id").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val blob = c.iv + c.doFinal(key.trim().toByteArray())
        sp(ctx).edit().putString("k_$id", Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
        keyCache[id] = key.trim()
        byId(ctx, id)?.let { sp(ctx).edit().putString("url_$id", it.baseUrl).apply() }
    }

    /**
     * No-key providers' addresses, pinned in the app. Prompts go there with no account, so a catalog edit must never be
     * able to move them silently: a different address, or a no-key provider this app does not know, stays off until
     * the user confirms it (the same flow as a keyed provider whose address changed).
     */
    val NOKEY_PINS = mapOf(
        "kilo" to "https://ai-gateway.kilo.ai/api/v1",
        "aihorde" to "https://oai.aihorde.net/v1",
    )

    /** A catalog update moved a provider (or added an unknown no-key one): send nothing there until the user agrees. */
    fun urlChanged(ctx: Context, id: String): Boolean {
        val p = byId(ctx, id) ?: return false
        val saved = sp(ctx).getString("url_$id", null)
            ?: (if (p.noKey) NOKEY_PINS[id] else null)
            ?: return p.noKey // an unknown no-key provider waits for the user; a keyed one without a saved key never sends
        return p.baseUrl != saved
    }
    fun acceptUrl(ctx: Context, id: String) { byId(ctx, id)?.let { sp(ctx).edit().putString("url_$id", it.baseUrl).apply() } }

    /**
     * No-key providers get no traffic at all (Chat, API, CastCode) until the user taps OK on the one-time notice on
     * Home. Phone only (cloud off) still wins over this.
     */
    fun noKeyAcked(ctx: Context) = sp(ctx).getBoolean("nokey_ack", false)
    fun ackNoKey(ctx: Context) = sp(ctx).edit().putBoolean("nokey_ack", true).putBoolean("nokey_notice", true).apply()
    /** The notice was shown once (answered either way). */
    fun noKeyNoticeSeen(ctx: Context) = sp(ctx).getBoolean("nokey_notice", false)
    fun setNoKeyNoticeSeen(ctx: Context) = sp(ctx).edit().putBoolean("nokey_notice", true).apply()
    /** No-key providers the notice is about: in the catalog, at the pinned address, not paused by the user. */
    fun noKeyPending(ctx: Context) = providers(ctx).filter { it.noKey && !urlChanged(ctx, it.id) && sp(ctx).getBoolean("on_${it.id}", true) }

    fun key(ctx: Context, id: String): String? = keyCache[id] ?: runCatching {
        val blob = Base64.decode(sp(ctx).getString("k_$id", null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, blob, 0, 12)) }
        String(c.doFinal(blob, 12, blob.size - 12)).also { keyCache[id] = it }
    }.getOrNull()

    fun hasKey(ctx: Context, id: String) = sp(ctx).contains("k_$id")
    /** Usable without any action from the user: a no-key provider, or one the user added a key for. */
    fun unlocked(ctx: Context, id: String) = hasKey(ctx, id) || byId(ctx, id)?.noKey == true
    fun isOn(ctx: Context, id: String) = cloudOn(ctx) && unlocked(ctx, id) && sp(ctx).getBoolean("on_$id", true) && !urlChanged(ctx, id) &&
        (byId(ctx, id)?.noKey != true || noKeyAcked(ctx))
    /** Master switch: off keeps every request on this phone. */
    fun cloudOn(ctx: Context) = sp(ctx).getBoolean("cloud", true)
    fun setCloudOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("cloud", on).apply()
    /** Providers the router can use: keys the user added plus no-key providers. */
    fun keyed(ctx: Context) = providers(ctx).filter { unlocked(ctx, it.id) }
    /** Providers still waiting for a key. */
    fun locked(ctx: Context) = providers(ctx).filter { !unlocked(ctx, it.id) }
    fun setOn(ctx: Context, id: String, on: Boolean) = sp(ctx).edit().putBoolean("on_$id", on).apply()

    /** Enabled providers in the user's order (catalog order for the rest). */
    fun active(ctx: Context): List<Provider> {
        val order = sp(ctx).getString("order", "")!!.split(',').filter { it.isNotEmpty() }
        return providers(ctx).filter { isOn(ctx, it.id) }.sortedBy { (if (it.tryLast) 10_000 else 0) + order.indexOf(it.id).let { i -> if (i < 0) 1000 else i } }
    }
    fun setOrder(ctx: Context, ids: List<String>) = sp(ctx).edit().putString("order", ids.joinToString(",")).apply()
    /** Moves one provider to the front of the order. */
    fun tryFirst(ctx: Context, id: String) {
        val cur = sp(ctx).getString("order", "")!!.split(',').filter { it.isNotEmpty() && it != id }
        setOrder(ctx, listOf(id) + cur + providers(ctx).map { it.id }.filter { it != id && it !in cur })
    }

    /** "Fallback to the phone's model" when every cloud provider is out. */
    fun localFallback(ctx: Context) = sp(ctx).getBoolean("local_fallback", true)
    fun setLocalFallback(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("local_fallback", on).apply()

    // ---------- daily usage ----------

    private fun today(): String = Calendar.getInstance().let { "${it.get(Calendar.YEAR)}-${it.get(Calendar.DAY_OF_YEAR)}" }
    fun used(ctx: Context, id: String): Pair<Int, Long> {
        val s = sp(ctx); if (s.getString("day", "") != today()) return 0 to 0L
        return s.getInt("r_$id", 0) to s.getLong("t_$id", 0)
    }
    @Synchronized fun record(ctx: Context, id: String, tokens: Long) {
        val s = sp(ctx); val e = s.edit()
        if (s.getString("day", "") != today()) { s.all.keys.filter { it.startsWith("r_") || it.startsWith("t_") }.forEach { e.remove(it) }; e.putString("day", today()); e.apply() }
        val (r, t) = used(ctx, id)
        s.edit().putInt("r_$id", r + 1).putLong("t_$id", t + tokens).putLong("all_tokens", s.getLong("all_tokens", 0) + tokens).apply()
    }
    /** Every token the router has counted since install, cloud and this phone together (not cloud alone). */
    fun allTimeTokens(ctx: Context) = sp(ctx).getLong("all_tokens", 0)
    /** Tokens routed today: the sum of today's [record] totals, cloud and this phone. */
    fun routedToday(ctx: Context): Long {
        val s = sp(ctx); if (s.getString("day", "") != today()) return 0
        return s.all.entries.filter { it.key.startsWith("t_") }.sumOf { (it.value as? Long) ?: 0L }
    }
    /** Every provider in the catalog with its key added: the most the router could give a day. */
    fun capacityPerDay(ctx: Context): Long = providers(ctx).sumOf { it.tokensPerDay }

    /** Rough free tokens left today across active providers (catalog estimate minus what was used). */
    fun freeLeftToday(ctx: Context): Long = active(ctx).sumOf { p ->
        val (r, t) = used(ctx, p.id)
        val byTokens = if (p.tokensPerDay > 0) p.tokensPerDay - t else Long.MAX_VALUE
        val byReq = if (p.rpd > 0 && p.tokensPerDay > 0) p.tokensPerDay * (p.rpd - r).coerceAtLeast(0) / p.rpd else Long.MAX_VALUE
        minOf(byTokens, byReq).coerceAtLeast(0).let { if (it == Long.MAX_VALUE) 0 else it }
    }
    fun freePerDay(ctx: Context): Long = active(ctx).sumOf { it.tokensPerDay }

    fun midnight(): Long = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 5) }.timeInMillis

    /** Candidate (provider, model) pairs for an "auto" request, best first. Rate limits are per model (Gemini, Groq), so a
     *  benched model still leaves the provider's other models in the running. */
    fun candidates(ctx: Context, promptTokens: Int, needTools: Boolean): List<Pair<Provider, PModel>> {
        val now = System.currentTimeMillis()
        return active(ctx).filter { (cooldown[it.id] ?: 0) <= now && (it.rpd == 0 || used(ctx, it.id).first < it.rpd) }
            .flatMap { p -> p.models.filter { it.context >= promptTokens + 1024 && (!needTools || it.tools) && (cooldown["${p.id}/${it.id}"] ?: 0) <= now }.map { p to it } }
    }

    /** Base URL with the user's account id filled in (Cloudflare puts it in the path). */
    fun url(ctx: Context, p: Provider): String =
        if ("{account_id}" in p.baseUrl) p.baseUrl.replace("{account_id}", key(ctx, "${p.id}.account").orEmpty()) else p.baseUrl
    fun needsAccount(p: Provider) = "{account_id}" in p.baseUrl

    fun note(hit: Hit) { recent.addFirst(hit); while (recent.size > 40) recent.pollLast() }

    /** Sends a tiny request with a key to check it works. Blocking. Returns null when it works, else the problem. */
    fun test(p: Provider, key: String, base: String = p.baseUrl): String? = runCatching {
        val c = URL("$base/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 45_000
        c.setRequestProperty("Content-Type", "application/json")
        if (!p.noKey && key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
        p.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val body = JSONObject().put("model", p.models.firstOrNull()?.id ?: return@runCatching "${p.name} lists no models").put("max_tokens", 8)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Say OK")))
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        if (code in 200..299) return@runCatching null
        val err = (c.errorStream ?: c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        when (code) {
            401, 403 -> "Key rejected. Check that you copied the whole key."
            429 -> null // the key works; it is just busy right now
            400, 404, 422 -> modelsCheck(base, key, p) // the test model may have moved; ask for the model list instead
            else -> "${p.name} said $code: " + err.take(140)
        }
    }.getOrElse { "Could not reach ${p.name}: ${it.message}" }

    private fun modelsCheck(base: String, key: String, p: Provider): String? {
        val c = URL("$base/models").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000; if (!p.noKey && key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
        return when (val code = c.responseCode) { in 200..299 -> null; 401, 403 -> "Key rejected. Check that you copied the whole key."; else -> "${p.name} said $code" }
    }
}
