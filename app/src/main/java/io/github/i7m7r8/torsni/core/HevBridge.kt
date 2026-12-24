package io.github.i7m7r8.torsni.core

import android.content.Context
import java.io.File

/**
 * heiher/hev-socks5-tunnel: TUN fd -> Tor SOCKS5.
 * mapdns gives fake IPs and passes the domain to Tor SOCKS, so DNS is
 * resolved by Tor exit relays — no DNS leak, .onion names work.
 * Tor is TCP-only: non-DNS UDP/QUIC is dropped, never leaked direct.
 */
object HevBridge {
    // hev docs: mapdns address should be a real/public DNS address the
    // system would use; queries to it inside TUN are intercepted and
    // answered with fake IPs, hostname later passed to Tor SOCKS5 in
    // domain form. 198.18.0.2 inside the TUN /30 was not reliably
    // intercepted on Android (apps fell back to real-IP connects ->
    // Tor "giving only an IP" warn flood, device log 2026-12-24).
    const val FAKE_DNS = "8.8.8.8"
    fun isAvailable(): Boolean = try { Class.forName("hev.htproxy.TProxyService"); true }
        catch (_: Exception) { false } catch (_: LinkageError) { false }

    fun writeConfig(context: Context): File {
        val yaml = """
            tunnel:
              name: tun0
              mtu: 1500
              ipv4: 198.18.0.1
              ipv6: fc00::1
            socks5:
              port: ${TorManager.SOCKS_PORT}
              address: 127.0.0.1
              udp: 'udp'
              domain-address-type: unspec
            mapdns:
              address: $FAKE_DNS
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              task-stack-size: 81920
              tcp-buffer-size: 65536
              log-level: warn
        """.trimIndent() + "\n"
        return File(context.cacheDir, "hev.yaml").apply { writeText(yaml) }
    }

    fun start(configPath: String, tunFd: Int): Result<Unit> = try {
        val ok = Class.forName("hev.htproxy.TProxyService")
            .getMethod("TProxyStartService", String::class.java, Int::class.javaPrimitiveType)
            .invoke(null, configPath, tunFd) as? Boolean ?: true
        if (ok) Result.success(Unit) else Result.failure(IllegalStateException("TProxyStartService false"))
    } catch (e: Exception) { Result.failure(e.cause ?: e) }

    fun stop() {
        try { Class.forName("hev.htproxy.TProxyService").getMethod("TProxyStopService").invoke(null) }
        catch (_: Exception) { }
    }

    fun stats(): Pair<Long, Long>? = try {
        val arr = Class.forName("hev.htproxy.TProxyService").getMethod("TProxyGetStats")
            .invoke(null) as? LongArray
        if (arr != null && arr.size >= 4) arr[1] to arr[3] else null
    } catch (_: Exception) { null }
}
