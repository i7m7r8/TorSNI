package io.github.i7m7r8.torsni.core

/** Pure Tor modes. Custom SNI lives in the bridge fronting transport
 *  (snowflake front domain / webtunnel HTTPS host), never faked on
 *  transports without TLS such as obfs4 or vanilla bridges. */
enum class TorMode(val label: String) {
    DIRECT("Tor direct"),
    BRIDGE("Tor + bridges"),
    SNI_FRONT("Tor + custom SNI front"),
}

enum class FrontTransport(val label: String, val hasTlsSni: Boolean) {
    SNOWFLAKE("Snowflake", true),
    WEBTUNNEL("WebTunnel", true),
    MEEK("Meek", true),
    OBFS4("obfs4 (no SNI)", false),
    VANILLA("Vanilla bridge (no SNI)", false),
}

/** A bridge/front profile. [customSni] is applied as snowflake front=
 *  domain or webtunnel/meek URL host (TLS SNI + Host) when the transport
 *  has TLS; for obfs4/vanilla it is stored but honestly not applied. */
data class FrontProfile(
    val id: String = System.currentTimeMillis().toString(),
    val name: String = "Front",
    val transport: FrontTransport = FrontTransport.SNOWFLAKE,
    val customSni: String = "",
    val bridgeLine: String = "",
)

data class AppSettings(
    val mode: TorMode = TorMode.SNI_FRONT,
    val bridgeLines: String = "",
    val ipv6Block: Boolean = true,
    val killSwitch: Boolean = true,
    val splitMode: String = "all", // all | bypass | only
    val splitApps: String = "",
    val language: String = "system",
    val autoStart: Boolean = false,
    val customSni: String = "www.microsoft.com",
    val sniTransport: FrontTransport = FrontTransport.SNOWFLAKE,
    val autoBridge: Boolean = true,
    val bridgeCountry: String = "auto", // auto | bd | cn (China auto mode)
)

object Sni {
    val presets = listOf("www.microsoft.com","www.google.com","www.cloudflare.com","www.amazon.com","www.wikipedia.org")
    // Snowflake fronts= must be a domain the snowflake broker's CDN
    // (CDN77) actually serves; an arbitrary custom SNI (e.g.
    // www.microsoft.com) is rejected by the CDN and bootstrap stalls
    // at 10%. Only these known Tor Browser fronts may be used as
    // snowflake fronts=; any other custom SNI is applied via
    // WebTunnel sni-imitation= instead, and snowflake keeps its
    // working built-in fronts (auto-corrected, labelled in UI/log).
    val snowflakeFronts = listOf("www.cdn77.com", "www.phpmyadmin.net")
    fun isSnowflakeFront(v: String) = clean(v) in snowflakeFronts
    fun valid(v: String) = v.trim().lowercase().matches(Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+"))
    fun clean(v: String) = v.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore("/").substringBefore(":")
}
