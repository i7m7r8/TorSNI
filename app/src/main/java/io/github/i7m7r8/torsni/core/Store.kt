package io.github.i7m7r8.torsni.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Store {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("torsni", Context.MODE_PRIVATE)

    fun loadProfiles(ctx: Context): List<FrontProfile> {
        val arr = JSONArray(prefs(ctx).getString("fronts", "[]") ?: "[]")
        val out = mutableListOf<FrontProfile>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out += FrontProfile(
                id = o.optString("id"), name = o.optString("name", "Front"),
                transport = runCatching { FrontTransport.valueOf(o.optString("transport")) }
                    .getOrDefault(FrontTransport.SNOWFLAKE),
                customSni = o.optString("sni"), bridgeLine = o.optString("bridge"),
            )
        }
        return out
    }

    fun saveProfiles(ctx: Context, list: List<FrontProfile>) {
        val arr = JSONArray()
        list.forEach { p -> arr.put(JSONObject().apply {
            put("id", p.id); put("name", p.name); put("transport", p.transport.name)
            put("sni", p.customSni); put("bridge", p.bridgeLine)
        }) }
        prefs(ctx).edit().putString("fronts", arr.toString()).apply()
    }

    fun selectedId(ctx: Context): String = prefs(ctx).getString("selected", "") ?: ""
    fun setSelectedId(ctx: Context, id: String) = prefs(ctx).edit().putString("selected", id).apply()

    fun loadSettings(ctx: Context): AppSettings {
        val p = prefs(ctx)
        return AppSettings(
            mode = runCatching { TorMode.valueOf(p.getString("mode", "SNI_FRONT")!!) }
                .getOrDefault(TorMode.SNI_FRONT),
            bridgeLines = p.getString("bridgeLines", "") ?: "",
            ipv6Block = p.getBoolean("ipv6Block", true),
            killSwitch = p.getBoolean("killSwitch", true),
            splitMode = p.getString("splitMode", "all") ?: "all",
            splitApps = p.getString("splitApps", "") ?: "",
            language = p.getString("language", "system") ?: "system",
            autoStart = p.getBoolean("autoStart", false),
            customSni = p.getString("customSni", "www.microsoft.com") ?: "www.microsoft.com",
            sniTransport = runCatching { FrontTransport.valueOf(p.getString("sniTransport","SNOWFLAKE")!!) }.getOrDefault(FrontTransport.SNOWFLAKE),
            autoBridge = p.getBoolean("autoBridge", true),
            bridgeCountry = p.getString("bridgeCountry", "auto") ?: "auto",
        )
    }

    fun saveSettings(ctx: Context, s: AppSettings) {
        prefs(ctx).edit()
            .putString("mode", s.mode.name).putString("bridgeLines", s.bridgeLines)
            .putBoolean("ipv6Block", s.ipv6Block).putBoolean("killSwitch", s.killSwitch)
            .putString("splitMode", s.splitMode).putString("splitApps", s.splitApps)
            .putString("language", s.language).putBoolean("autoStart", s.autoStart)
            .putString("customSni", s.customSni).putString("sniTransport", s.sniTransport.name)
            .putBoolean("autoBridge", s.autoBridge).putString("bridgeCountry", s.bridgeCountry).apply()
    }
}
