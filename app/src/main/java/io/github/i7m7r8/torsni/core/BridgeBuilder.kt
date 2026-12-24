package io.github.i7m7r8.torsni.core

/**
 * Builds real Tor bridge lines with custom SNI fronting.
 * - Snowflake: front=<custom SNI domain> is a documented snowflake-client
 *   parameter; the TLS ClientHello SNI is that domain (CDN fronting).
 * - WebTunnel/Meek: bridge url=https://<custom SNI>/... sets TLS SNI+Host.
 * - obfs4/vanilla: no TLS, no SNI exists — line returned unchanged and
 *   the UI labels it "no SNI" instead of pretending.
 */
object BridgeBuilder {

    // Tor Browser built-in snowflake bridge (public, from Tor Project).
    const val BUILTIN_SNOWFLAKE =
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
        "fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
        "url=https://1098762253.rsc.cdn77.org/ fronts=www.cdn77.com,www.phpmyadmin.net " +
        "ice=stun:stun.antisip.com:3478,stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478," +
        "stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.nextcloud.com:3478," +
        "stun:stun.bethesda.net:3478,stun:stun.nextcloud.com:443 utls-imitate=hellorandomizedalpn"

    fun applyCustomSni(profile: FrontProfile): String {
        val sni = profile.customSni.trim().lowercase()
        var line = profile.bridgeLine.trim().removePrefix("Bridge ").trim()
        if (line.isBlank()) {
            line = if (profile.transport == FrontTransport.SNOWFLAKE) BUILTIN_SNOWFLAKE else return ""
        }
        if (sni.isBlank() || !profile.transport.hasTlsSni) return line
        return when (profile.transport) {
            FrontTransport.SNOWFLAKE -> {
                // fronts= must be a CDN77-served domain; arbitrary custom
                // SNI here is rejected and bootstrap stalls at 10%
                // (device-proven). Keep working built-in fronts unless
                // the custom SNI is a known snowflake front.
                if (!Sni.isSnowflakeFront(sni)) {
                    AppLog.error("SNI", "Custom SNI=$sni is not a valid Snowflake CDN front; " +
                        "keeping built-in fronts (auto-corrected). Custom SNI applies via WebTunnel sni-imitation.")
                    line
                } else {
                    var out = line.replace(Regex("fronts=[^ ]+"), "fronts=$sni")
                    if (!out.contains("fronts=")) out = out.replace(Regex("front=[^ ]+"), "front=$sni")
                    if (!out.contains("front")) out += " fronts=$sni"
                    out
                }
            }
            FrontTransport.WEBTUNNEL -> {
                // lyrebird >=0.7: sni-imitation= sets wire TLS SNI to the
                // custom domain while cert verifies against real url host.
                // Works only if bridge server accepts foreign SNI
                // (catch-all vhost); random BridgeDB lines may reject it.
                val out = line.replace(Regex(" ?(sni-imitation|servername|utls-authority)=[^ ]+"), "")
                "$out sni-imitation=$sni"
            }
            FrontTransport.MEEK -> {
                // front= must be same CDN as url=; arbitrary SNI breaks it.
                AppLog.error("SNI", "Meek front kept as bridge line value; custom SNI=$sni not applied (same-CDN only)")
                line
            }
            else -> line
        }
    }

    fun transportOf(line: String): String? {
        val first = line.trim().removePrefix("Bridge ").trim().split(" ").firstOrNull() ?: return null
        return first.takeIf { it in setOf("obfs4", "snowflake", "webtunnel", "meek_lite", "scramblesuit") }
    }

    fun isValidBridgeLine(line: String): Boolean {
        val l = line.trim().removePrefix("Bridge ").trim()
        if (l.isBlank()) return false
        val parts = l.split(" ")
        // transport host:port fingerprint... OR host:port fingerprint (vanilla)
        return parts.size >= 2 && parts.any { it.contains(":") && it.substringAfterLast(":").toIntOrNull() != null }
    }
}
