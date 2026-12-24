package io.github.i7m7r8.torsni.core

import android.content.Context
import java.io.File

/**
 * Pure Tor. Embedded latest-stable Tor (Guardian Project tor-android,
 * pinned in gradle/libs.versions.toml); runs shipped libtor.so with a
 * generated torrc, Orbot-style. Custom SNI = bridge fronting transport
 * (snowflake fronts= / webtunnel url host). No other proxy core.
 */
class TorManager(private val context: Context) {
    companion object {
        const val SOCKS_PORT = 39050
        const val DNS_PORT = 39053
        const val CONTROL_PORT = 39051
    }
    private var process: Process? = null
    @Volatile var bootstrap: Int = 0; private set
    @Volatile var running: Boolean = false; private set
    @Volatile var lastBridgeError: String = ""; private set

    fun torBinary(): File? {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        return listOf("libtor.so", "libTor.so").map { File(dir, it) }.firstOrNull { it.exists() }
    }

    fun ptBinary(name: String): File? {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val candidates = when (name) {
            "obfs4" -> listOf("libobfs4proxy.so", "liblyrebird.so")
            "snowflake" -> listOf("libsnowflake.so", "libsnowflake-client.so")
            "webtunnel" -> listOf("libwebtunnel.so", "libwebtunnel-client.so")
            "meek_lite" -> listOf("libmeek.so")
            else -> listOf("lib$name.so")
        }
        return candidates.map { File(dir, it) }.firstOrNull { it.exists() }
    }

    fun buildTorrc(settings: AppSettings, profile: FrontProfile?,
                   bridgeLinesOverride: List<String>? = null): String {
        val dataDir = File(context.filesDir, "tor").apply { mkdirs() }
        val sb = StringBuilder()
        sb.appendLine("DataDirectory ${dataDir.absolutePath}")
        sb.appendLine("SocksPort 127.0.0.1:$SOCKS_PORT")
        sb.appendLine("DNSPort 127.0.0.1:$DNS_PORT")
        sb.appendLine("AutomapHostsOnResolve 1")
        sb.appendLine("AutomapHostsSuffixes .onion,.exit")
        sb.appendLine("ControlPort 127.0.0.1:$CONTROL_PORT")
        sb.appendLine("CookieAuthentication 1")
        sb.appendLine("Log notice stdout")
        sb.appendLine("SafeSocks 1")
        sb.appendLine("ClientOnly 1")
        sb.appendLine("AvoidDiskWrites 1")
        sb.appendLine("GeoIPFile ${File(context.filesDir, "geoip").absolutePath}")
        sb.appendLine("GeoIPv6File ${File(context.filesDir, "geoip6").absolutePath}")

        val lines = mutableListOf<String>()
        if (bridgeLinesOverride != null) {
            lines += bridgeLinesOverride
        } else when (settings.mode) {
            TorMode.DIRECT -> { }
            TorMode.BRIDGE -> lines += settings.bridgeLines.lines()
            TorMode.SNI_FRONT -> {
                if (profile != null) BridgeBuilder.applyCustomSni(profile)
                    .takeIf { it.isNotBlank() }?.let { lines += it }
                lines += settings.bridgeLines.lines()
            }
        }
        val clean = lines.map { it.trim() }.filter { it.isNotBlank() }
        if (clean.isNotEmpty()) {
            sb.appendLine("UseBridges 1")
            clean.mapNotNull { BridgeBuilder.transportOf(it) }.toSet().forEach { t ->
                val front = if (t == "snowflake") profile?.customSni ?: "" else ""
                val port = PtBridge.start(context, t, front)
                val bin = if (port == null) ptBinary(t) else null
                when {
                    port != null -> sb.appendLine("ClientTransportPlugin $t socks5 127.0.0.1:$port")
                    bin != null -> sb.appendLine("ClientTransportPlugin $t exec ${bin.absolutePath}")
                    else -> AppLog.error("Tor",
                        "Pluggable transport '$t' unavailable; $t bridges will fail. Vanilla bridges still work.")
                }
            }
            clean.forEach { sb.appendLine(if (it.startsWith("Bridge ")) it else "Bridge $it") }
        }
        return sb.toString()
    }

    /** tor-android ships geoip/geoip6 as assets; install once. */
    private fun installGeoIp() {
        listOf("geoip", "geoip6").forEach { name ->
            val dst = File(context.filesDir, name)
            if (!dst.exists() || dst.length() == 0L) {
                try {
                    context.assets.open(name).use { input -> dst.outputStream().use { input.copyTo(it) } }
                } catch (e: Exception) {
                    AppLog.error("Tor", "geoip asset $name missing: ${e.message}")
                }
            }
        }
    }

    @Synchronized
    fun start(settings: AppSettings, profile: FrontProfile?,
              bridgeLinesOverride: List<String>? = null,
              onBootstrap: (Int) -> Unit): Result<Unit> {
        stop()
        val bin = torBinary() ?: return Result.failure(IllegalStateException(
            "libtor.so not found for this ABI (tor-android has no x86 build by default; use arm64/universal)"))
        installGeoIp()
        val torrc = File(context.filesDir, "torrc").apply {
            writeText(buildTorrc(settings, profile, bridgeLinesOverride)) }
        bootstrap = 0
        return try {
            val pb = ProcessBuilder(bin.absolutePath, "-f", torrc.absolutePath).redirectErrorStream(true)
            pb.environment()["HOME"] = context.filesDir.absolutePath
            val proc = pb.start()
            process = proc; running = true
            Thread {
                try {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        AppLog.info("Tor", line.take(300))
                        if (line.contains("[warn]") || line.contains("[err]") ||
                            line.contains("bridge", true) && line.contains("fail", true))
                            lastBridgeError = line.take(300)
                        Regex("Bootstrapped (\\d+)%").find(line)?.let {
                            bootstrap = it.groupValues[1].toInt(); onBootstrap(bootstrap)
                        }
                    }
                } catch (_: Exception) { }
                running = false
            }.apply { isDaemon = true; name = "tor-log" }.start()
            AppLog.info("Tor", "Started mode=${settings.mode} sni=${profile?.customSni ?: "-"}")
            Result.success(Unit)
        } catch (e: Exception) {
            running = false; AppLog.error("Tor", "Start failed: ${e.message}"); Result.failure(e)
        }
    }

    /** Wait for bootstrap; rotate fast on stall: no progress for
     *  [stallMs] while below 50% (10% = bridge/front rejected) returns
     *  false early instead of burning the full timeout. */
    fun waitBootstrap(timeoutMs: Long = 240_000, stallMs: Long = 30_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastPct = bootstrap; var lastProgressAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            if (bootstrap >= 100) return true
            if (!running) return false
            if (bootstrap != lastPct) { lastPct = bootstrap; lastProgressAt = System.currentTimeMillis() }
            else if (bootstrap < 50 && System.currentTimeMillis() - lastProgressAt > stallMs) {
                AppLog.error("Tor", "Bootstrap stall at $bootstrap% for ${stallMs / 1000}s; " +
                    "last bridge error: ${lastBridgeError.ifBlank { "none logged" }}")
                return false
            }
            Thread.sleep(500)
        }
        return bootstrap >= 100
    }

    @Synchronized fun stop() {
        process?.let { p ->
            try { p.destroy() } catch (_: Exception) { }
            Thread { Thread.sleep(2000); try { p.destroyForcibly() } catch (_: Exception) { } }
                .apply { isDaemon = true }.start()
        }
        process = null; running = false; bootstrap = 0
        PtBridge.stopAll()
    }
}
