package io.github.i7m7r8.torsni.core

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

/** One concrete connect attempt: bridge lines + honest path label. */
data class BridgePlan(
    val lines: List<String>,
    val pathLabel: String,
    val source: String,
    val captchaRequired: Boolean = false,
)

data class FetchedBridges(
    val lines: List<String>,
    val source: String,
    val fetchedAtMs: Long,
    val error: String = "",
)

/**
 * Auto bridge fetch from the Tor Project Moat circumvention API
 * (https://bridges.torproject.org/moat/circumvention/{settings,defaults}),
 * the same no-CAPTCHA settings API Tor Browser / Orbot use. Request:
 * POST {"transports":[...],"country":"bd"} (then country auto = omitted),
 * Content-Type application/vnd.api+json. Response carries
 * settings[].bridges.{type,source,bridge_strings[]} (parsed recursively so
 * schema nesting drift does not silently drop bridges).
 *
 * Honest limits: direct HTTPS to bridges.torproject.org can itself be
 * blocked on a censored network (Orbot tunnels this via meek). When fetch
 * fails or returns no bridge for the requested transport we NEVER dead-end:
 * cached last-good bridges, then built-in snowflake with fronts=<custom SNI>
 * keep connect working, and the UI/log label the actual path. Getting fresh
 * webtunnel/obfs4 lines beyond Moat settings needs the CAPTCHA flow at
 * bridges.torproject.org or Telegram @GetBridgesBot — surfaced in UI,
 * never faked or auto-solved.
 *
 * Cache: bridge lines are sensitive (they reveal circumvention endpoints),
 * so the cache is AES-256-GCM encrypted with an AndroidKeyStore key.
 */
object BridgeFetcher {
    private const val BASE = "https://bridges.torproject.org/moat/circumvention/"
    private const val PREFS = "torsni_bridge_cache"
    private const val KEY_ALIAS = "torsni_bridge_cache_key"
    private const val STALE_MS = 6L * 60 * 60 * 1000 // refresh after 6h
    private const val MAX_LINES = 6

    // ---------- Moat fetch ----------

    private fun post(endpoint: String, transports: List<String>, country: String?): String? {
        val body = JSONObject().apply {
            put("transports", JSONArray(transports))
            if (country != null) put("country", country)
        }.toString()
        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL(BASE + endpoint).openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/vnd.api+json")
                setRequestProperty("Accept", "application/vnd.api+json")
                setRequestProperty("User-Agent", "TorSNI/1.0 (Android; pure Tor)")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (code !in 200..299) {
                AppLog.error("Bridges", "Moat $endpoint HTTP $code ${text.take(160)}")
                null
            } else text
        } catch (e: Exception) {
            AppLog.error("Bridges", "Moat $endpoint failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** Recursively collect bridge_strings + builtin types from Moat JSON. */
    private fun collect(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                val strings = node.optJSONArray("bridge_strings")
                if (strings != null) {
                    for (i in 0 until strings.length()) {
                        strings.optString(i).takeIf { it.isNotBlank() }?.let { out += it.trim() }
                    }
                }
                // Built-in settings carry type/source without strings; the
                // client is expected to use its own built-in lines.
                if (node.optString("source") == "builtin" &&
                    node.optString("type") == "snowflake") {
                    out += BridgeBuilder.BUILTIN_SNOWFLAKE
                }
                node.keys().forEach { collect(node.opt(it), out) }
            }
            is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), out)
        }
    }

    private fun parseMoat(json: String): List<String> {
        val out = mutableListOf<String>()
        runCatching { collect(JSONObject(json), out) }
            .onFailure { AppLog.error("Bridges", "Moat parse failed: ${it.message}") }
        return out.map { it.removePrefix("Bridge ").trim() }
            .filter { BridgeBuilder.isValidBridgeLine(it) }
            .distinct()
    }

    /**
     * Fetch bridges for [transports] (preference order). Tries country BD,
     * then auto (server geolocates), then circumvention defaults.
     * Returns empty lines + error when nothing usable came back.
     */
    fun fetchMoat(transports: List<String>, cc: String = "bd"): FetchedBridges {
        // CN mode: country=cn first (GFW-tuned snowflake/webtunnel/obfs4
        // settings), then auto, then defaults. Manual paste is only an
        // optional fallback in CN, never required.
        val attempts = listOf(
            Triple("settings", cc, "Moat settings (${cc.uppercase()})"),
            Triple("settings", null, "Moat settings (auto country)"),
            Triple("defaults", null, "Moat defaults"),
        )
        var lastError = "no response"
        for ((endpoint, country, label) in attempts) {
            val json = post(endpoint, transports, country)
            if (json == null) { lastError = "$label unreachable"; continue }
            val lines = parseMoat(json)
            AppLog.info("Bridges", "$label -> ${lines.size} bridge line(s) " +
                lines.mapNotNull { BridgeBuilder.transportOf(it) }.distinct().joinToString())
            if (lines.isNotEmpty()) {
                return FetchedBridges(lines.take(MAX_LINES * 2), label, System.currentTimeMillis())
            }
            lastError = "$label returned no bridges"
        }
        return FetchedBridges(emptyList(), "Moat", System.currentTimeMillis(), lastError)
    }

    // ---------- Encrypted cache (AES-GCM, AndroidKeyStore) ----------

    private fun cacheKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, cacheKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String? = runCatching {
        val (ivB64, ctB64) = blob.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, cacheKey(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    fun saveCache(ctx: Context, fetched: FetchedBridges) {
        if (fetched.lines.isEmpty()) return
        runCatching {
            val json = JSONObject().apply {
                put("lines", JSONArray(fetched.lines))
                put("source", fetched.source)
                put("at", fetched.fetchedAtMs)
            }.toString()
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("cache", encrypt(json)).apply()
            AppLog.info("Bridges", "Cached ${fetched.lines.size} bridge(s) encrypted (${fetched.source})")
        }.onFailure { AppLog.error("Bridges", "Cache save failed: ${it.message}") }
    }

    fun loadCache(ctx: Context): FetchedBridges? {
        val blob = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("cache", null) ?: return null
        val json = decrypt(blob) ?: run {
            AppLog.error("Bridges", "Bridge cache decrypt failed; ignoring cache")
            return null
        }
        return runCatching {
            val o = JSONObject(json)
            val arr = o.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until arr.length()).map { arr.optString(it) }
                .filter { BridgeBuilder.isValidBridgeLine(it) }
            if (lines.isEmpty()) null
            else FetchedBridges(lines, o.optString("source", "cache"), o.optLong("at", 0L))
        }.getOrNull()
    }

    fun cacheAgeMs(ctx: Context): Long? =
        loadCache(ctx)?.let { System.currentTimeMillis() - it.fetchedAtMs }

    // ---------- Reachability ordering ----------

    /** TCP probe target for a bridge line, or null when not probeable
     *  (snowflake uses a placeholder 192.0.2.x address + WebRTC). */
    private fun probeTarget(line: String): Pair<String, Int>? {
        val url = Regex("""url=https://([^/\s]+)""").find(line)?.groupValues?.get(1)
        if (url != null) {
            val host = url.substringBefore(":")
            val port = url.substringAfter(":", "443").toIntOrNull() ?: 443
            return host to port
        }
        val parts = line.trim().split(Regex("\\s+"))
        val hostPort = parts.firstOrNull { it.contains(":") && !it.contains("=") } ?: return null
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toIntOrNull() ?: return null
        if (host.startsWith("192.0.2.")) return null // snowflake placeholder
        return host to port
    }

    /** Reachable bridges first; unreachable kept (PT may still work via
     *  fronting) but deprioritised. Probe is a plain TCP connect, 4s. */
    fun orderByReachability(lines: List<String>): List<String> {
        if (lines.size < 2) return lines
        val scored = lines.map { line ->
            val target = probeTarget(line)
            val ok = if (target == null) null else runCatching {
                Socket().use { s ->
                    s.connect(InetSocketAddress(target.first, target.second), 4_000)
                    true
                }
            }.getOrDefault(false)
            AppLog.info("Bridges", "Probe ${BridgeBuilder.transportOf(line) ?: "vanilla"} " +
                "${target?.let { "${it.first}:${it.second}" } ?: "n/a"} -> " +
                when (ok) { true -> "reachable"; false -> "unreachable"; null -> "not probeable" })
            line to ok
        }
        return scored.sortedByDescending { when (it.second) { true -> 2; null -> 1; false -> 0 } }
            .map { it.first }
    }

    // ---------- Plan resolution (never dead-end) ----------

    private fun transportName(t: FrontTransport): String = when (t) {
        FrontTransport.SNOWFLAKE -> "snowflake"
        FrontTransport.WEBTUNNEL -> "webtunnel"
        FrontTransport.MEEK -> "meek_lite"
        FrontTransport.OBFS4 -> "obfs4"
        FrontTransport.VANILLA -> "vanilla"
    }

    private fun applySniTo(line: String, transport: FrontTransport, sni: String): String =
        BridgeBuilder.applyCustomSni(
            FrontProfile(transport = transport, customSni = sni, bridgeLine = line))

    /**
     * Ordered connect attempts for the current settings. First plan is the
     * preferred path; later plans are bootstrap-failure rotation fallbacks.
     * Always returns at least the built-in snowflake plan in bridge/SNI
     * modes, so a missing webtunnel bridge can never block connect.
     */
    fun resolvePlans(ctx: Context, settings: AppSettings, profile: FrontProfile?): List<BridgePlan> {
        if (settings.mode == TorMode.DIRECT) {
            return listOf(BridgePlan(emptyList(), "Tor direct (no bridge)", "direct"))
        }
        val sni = Sni.clean(settings.customSni)
        val manual = (settings.bridgeLines.lines() +
            listOfNotNull(profile?.bridgeLine?.takeIf { it.isNotBlank() }))
            .map { it.trim().removePrefix("Bridge ").trim() }
            .filter { BridgeBuilder.isValidBridgeLine(it) }
            .distinct()
        val plans = mutableListOf<BridgePlan>()

        if (settings.mode == TorMode.BRIDGE && manual.isNotEmpty()) {
            plans += BridgePlan(orderByReachability(manual).take(MAX_LINES),
                "Manual bridges (${manual.size})", "manual")
        }

        if (settings.mode == TorMode.SNI_FRONT) {
            val transport = settings.sniTransport
            val manualMatch = manual.filter {
                BridgeBuilder.transportOf(it) == transportName(transport) }
            if (manualMatch.isNotEmpty()) {
                plans += BridgePlan(
                    orderByReachability(manualMatch).take(MAX_LINES)
                        .map { applySniTo(it, transport, sni) },
                    "${transport.label} manual bridge + SNI=$sni", "manual")
            }
        }

        // Auto-fetch (unless user disabled): fresh when cache is stale or
        // has nothing for the wanted transport; otherwise reuse cache.
        var fetched: FetchedBridges? = null
        var captcha = false
        if (settings.autoBridge) {
            val wanted = when (settings.mode) {
                TorMode.SNI_FRONT -> listOf(transportName(settings.sniTransport),
                    "webtunnel", "snowflake", "obfs4")
                else -> if (settings.bridgeCountry == "cn") listOf("snowflake", "webtunnel", "obfs4") else listOf("webtunnel", "obfs4", "snowflake")
            }.distinct()
            val cache = loadCache(ctx)
            val cacheFresh = cache != null &&
                System.currentTimeMillis() - cache.fetchedAtMs < STALE_MS
            fetched = if (cacheFresh) {
                AppLog.info("Bridges", "Using fresh encrypted bridge cache (${cache!!.source})")
                cache
            } else {
                val fresh = fetchMoat(wanted, settings.bridgeCountry.takeIf { it != "auto" } ?: "bd")
                if (fresh.lines.isNotEmpty()) {
                    saveCache(ctx, fresh); fresh
                } else {
                    captcha = true
                    AppLog.error("Bridges",
                        "Auto-fetch got no bridges (${fresh.error}); " +
                        "falling back to cache/built-in. Fresh lines: " +
                        "bridges.torproject.org (CAPTCHA) or @GetBridgesBot")
                    cache
                }
            }
        } else {
            fetched = loadCache(ctx)
        }

        val fetchedLines = fetched?.lines.orEmpty()
        if (settings.mode == TorMode.SNI_FRONT) {
            val transport = settings.sniTransport
            val match = fetchedLines.filter {
                BridgeBuilder.transportOf(it) == transportName(transport) }
            if (match.isNotEmpty() && plans.none { it.source == "manual" }) {
                plans += BridgePlan(
                    orderByReachability(match).take(MAX_LINES)
                        .map { applySniTo(it, transport, sni) },
                    "${transport.label} auto bridge + SNI=$sni",
                    fetched?.source ?: "Moat", captcha)
            } else if (transport == FrontTransport.WEBTUNNEL && match.isEmpty()) {
                // The exact user concern: custom SNI + WebTunnel selected but
                // no webtunnel bridge available -> do not dead-end.
                captcha = true
                AppLog.info("Bridges",
                    "No WebTunnel bridge available; falling back to Snowflake fronts=$sni")
            }
            // Other fetched transports as rotation fallback (honest label).
            val other = fetchedLines.filter {
                BridgeBuilder.transportOf(it) != transportName(transport) }
            if (other.isNotEmpty()) {
                // WebTunnel lines here still get true custom SNI via
                // sni-imitation=; snowflake keeps valid CDN fronts.
                val mapped = orderByReachability(other).take(MAX_LINES).map { line ->
                    when (BridgeBuilder.transportOf(line)) {
                        "webtunnel" -> applySniTo(line, FrontTransport.WEBTUNNEL, sni)
                        "snowflake" -> applySniTo(line, FrontTransport.SNOWFLAKE, sni)
                        else -> line
                    }
                }
                plans += BridgePlan(mapped,
                    "Auto bridges fallback (${other.mapNotNull {
                        BridgeBuilder.transportOf(it) }.distinct().joinToString()}) + SNI=$sni",
                    fetched?.source ?: "Moat", captcha)
            }
        } else if (fetchedLines.isNotEmpty() && plans.isEmpty()) {
            // One plan per transport: bootstrap failure rotates
            // snowflake -> webtunnel -> obfs4 in CN (GFW-blocked
            // transport must not poison others in one torrc).
            val order = if (settings.bridgeCountry == "cn")
                listOf("snowflake", "webtunnel", "obfs4")
            else listOf("webtunnel", "obfs4", "snowflake", "meek_lite")
            var added = false
            for (t in order) {
                val lines = fetchedLines.filter { BridgeBuilder.transportOf(it) == t }
                if (lines.isNotEmpty()) {
                    plans += BridgePlan(orderByReachability(lines).take(MAX_LINES),
                        "Auto $t bridges (${settings.bridgeCountry.uppercase()})",
                        fetched?.source ?: "Moat", captcha)
                    added = true
                }
            }
            if (!added) plans += BridgePlan(orderByReachability(fetchedLines).take(MAX_LINES),
                "Auto bridges", fetched?.source ?: "Moat", captcha)
        }

        // Guaranteed last resort: built-in snowflake, custom SNI as front.
        val snowflakeLine = applySniTo(
            BridgeBuilder.BUILTIN_SNOWFLAKE, FrontTransport.SNOWFLAKE, sni)
        val fallbackLabel = when {
            settings.mode == TorMode.SNI_FRONT && !Sni.isSnowflakeFront(sni) ->
                "Built-in Snowflake (valid CDN front; custom SNI=$sni via WebTunnel only)"
            settings.mode == TorMode.SNI_FRONT &&
                settings.sniTransport == FrontTransport.WEBTUNNEL ->
                "WebTunnel bridge unavailable \u2192 Snowflake front SNI=$sni (fallback)"
            else -> "Built-in Snowflake front SNI=$sni"
        }
        if (plans.none { it.lines.contains(snowflakeLine) }) {
            plans += BridgePlan(listOf(snowflakeLine), fallbackLabel, "built-in", captcha)
        }
        // Final fallback: direct Tor, so connect can still succeed when
        // every bridge/front is rejected (labelled, never silent).
        plans += BridgePlan(emptyList(), "Tor direct (fallback, no bridge/SNI)", "direct-fallback", captcha)
        plans.forEachIndexed { i, p ->
            AppLog.info("Bridges", "Plan ${i + 1}: ${p.pathLabel} [${p.source}] " +
                "${p.lines.size} line(s)")
        }
        return plans
    }

    /** SNI-save / manual refresh: fetch now, cache, report summary. */
    fun refresh(ctx: Context, transports: List<String>, country: String = "bd"): FetchedBridges {
        val fresh = fetchMoat(transports, country)
        if (fresh.lines.isNotEmpty()) saveCache(ctx, fresh)
        return fresh
    }
}
