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
    )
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

    private fun parse(o: JSONObject): List<Provider> {
        val a = o.getJSONArray("providers")
        return (0 until a.length()).map { i ->
            val p = a.getJSONObject(i); val l = p.optJSONObject("limits") ?: JSONObject()
            val ms = p.getJSONArray("models"); val hs = p.optJSONObject("headers") ?: JSONObject()
            Provider(
                p.getString("id"), p.getString("name"), p.getString("base_url").trimEnd('/'), p.getString("signup_url"),
                (0 until ms.length()).map { j -> ms.getJSONObject(j).let { m -> PModel(m.getString("id"), m.optString("name", m.getString("id")), m.optInt("context", 32768), m.optBoolean("tools", true)) } },
                l.optInt("rpm", 0), l.optInt("rpd", 0), l.optLong("tpd", 0), p.optLong("tokens_per_day", 0),
                l.optString("notes", ""), p.optString("privacy", ""), p.optString("color", "#8E8E93"),
                hs.keys().asSequence().associateWith { hs.getString(it) },
                p.optString("blurb"), p.optString("steps"), p.optString("trains", "unknown"), p.optString("key_prefix"),
            )
        }
    }

    /** Fetches the latest catalog from GitHub at most every 12 hours. Blocking; call off the main thread. */
    fun refresh(ctx: Context, force: Boolean = false) {
        val prefs = Prefs(ctx)
        if (!force && System.currentTimeMillis() - prefs.catalogCheckedAt < 12 * 3_600_000L) return
        runCatching {
            val c = URL(CATALOG_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", "tokencast-android")
            val text = c.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            val list = parse(o) // throws on a malformed catalog, keeping the old one
            if (list.isNotEmpty() && o.optInt("version") > catalogVersion) {
                cacheFile(ctx).writeText(text); use(o)
            }
            prefs.catalogCheckedAt = System.currentTimeMillis()
        }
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

    /** A catalog update moved a provider that already has a key: don't send the key until the user agrees. */
    fun urlChanged(ctx: Context, id: String): Boolean {
        val saved = sp(ctx).getString("url_$id", null) ?: return false
        return byId(ctx, id)?.baseUrl?.let { it != saved } ?: false
    }
    fun acceptUrl(ctx: Context, id: String) { byId(ctx, id)?.let { sp(ctx).edit().putString("url_$id", it.baseUrl).apply() } }

    fun key(ctx: Context, id: String): String? = keyCache[id] ?: runCatching {
        val blob = Base64.decode(sp(ctx).getString("k_$id", null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, blob, 0, 12)) }
        String(c.doFinal(blob, 12, blob.size - 12)).also { keyCache[id] = it }
    }.getOrNull()

    fun hasKey(ctx: Context, id: String) = sp(ctx).contains("k_$id")
    fun isOn(ctx: Context, id: String) = cloudOn(ctx) && hasKey(ctx, id) && sp(ctx).getBoolean("on_$id", true) && !urlChanged(ctx, id)
    /** Master switch: off keeps every request on this phone. */
    fun cloudOn(ctx: Context) = sp(ctx).getBoolean("cloud", true)
    fun setCloudOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("cloud", on).apply()
    fun keyed(ctx: Context) = providers(ctx).filter { hasKey(ctx, it.id) }
    fun setOn(ctx: Context, id: String, on: Boolean) = sp(ctx).edit().putBoolean("on_$id", on).apply()

    /** Enabled providers in the user's order (catalog order for the rest). */
    fun active(ctx: Context): List<Provider> {
        val order = sp(ctx).getString("order", "")!!.split(',').filter { it.isNotEmpty() }
        return providers(ctx).filter { isOn(ctx, it.id) }.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) 1000 else i } }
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
    fun allTimeTokens(ctx: Context) = sp(ctx).getLong("all_tokens", 0)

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
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Authorization", "Bearer $key")
        p.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val body = JSONObject().put("model", p.models.first().id).put("max_tokens", 8)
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
        c.connectTimeout = 10_000; c.readTimeout = 20_000; c.setRequestProperty("Authorization", "Bearer $key")
        return when (val code = c.responseCode) { in 200..299 -> null; 401, 403 -> "Key rejected. Check that you copied the whole key."; else -> "${p.name} said $code" }
    }
}
