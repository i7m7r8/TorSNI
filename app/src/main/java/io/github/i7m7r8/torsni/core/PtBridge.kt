package io.github.i7m7r8.torsni.core

import android.content.Context
import java.io.File
import java.lang.reflect.Proxy

/**
 * Pluggable transports via IPtProxy (lyrebird obfs4/webtunnel/meek +
 * snowflake), reflection bridge so API drift fails loudly in log, not
 * silently. Each transport runs as local SOCKS5; torrc points at it:
 *   ClientTransportPlugin snowflake socks5 127.0.0.1:<port>
 */
object PtBridge {
    private var controller: Any? = null
    private val started = mutableSetOf<String>()

    private fun constant(name: String): String? {
        // IPtProxy.IPtProxy.Snowflake / Obfs4 / MeekLite / WebTunnel
        val field = when (name) {
            "snowflake" -> "Snowflake"
            "obfs4" -> "Obfs4"
            "meek_lite" -> "MeekLite"
            "webtunnel" -> "WebTunnel"
            else -> return null
        }
        return try {
            val cls = Class.forName("IPtProxy.IPtProxy")
            cls.getField(field).get(null)?.toString() ?: name
        } catch (_: Exception) { name }
    }

    @Synchronized
    fun ensureController(context: Context): Any? {
        controller?.let { return it }
        val stateDir = File(context.filesDir, "iptproxy").apply { mkdirs() }
        val cls = try { Class.forName("IPtProxy.Controller") }
            catch (e: Exception) {
                AppLog.error("PT", "IPtProxy.Controller missing: ${e.message}"); return null
            }
        // Try constructor variants across IPtProxy 4.x.
        val eventsIface = try { Class.forName("IPtProxy.OnTransportEvents") } catch (_: Exception) { null }
        val events = eventsIface?.let { iface ->
            Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, m, args ->
                AppLog.info("PT", "${m.name}: ${args?.joinToString() ?: ""}")
                null
            }
        }
        val attempts: List<() -> Any?> = listOf(
            { cls.getConstructor(String::class.java, Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType, String::class.java, eventsIface)
                .newInstance(stateDir.absolutePath, false, false, "WARN", events) },
            { cls.getConstructor(String::class.java, Boolean::class.javaPrimitiveType, eventsIface)
                .newInstance(stateDir.absolutePath, false, events) },
            { cls.getConstructor(String::class.java, eventsIface)
                .newInstance(stateDir.absolutePath, events) },
            { cls.getConstructor(String::class.java).newInstance(stateDir.absolutePath) },
            { cls.getDeclaredConstructor().newInstance() },
        )
        for (a in attempts) {
            try {
                val c = a()
                if (c != null) { controller = c; return c }
            } catch (_: Exception) { }
        }
        AppLog.error("PT", "Could not construct IPtProxy.Controller")
        return null
    }

    /** Start transport, return local SOCKS port or null. */
    @Synchronized
    fun start(context: Context, transport: String, snowflakeFront: String = ""): Int? {
        val c = ensureController(context) ?: return null
        val name = constant(transport) ?: return null
        try {
            if (transport == "snowflake" && snowflakeFront.isNotBlank()) {
                runCatching {
                    c.javaClass.methods.firstOrNull { it.name == "setSnowflakeFrontDomains" }
                        ?.invoke(c, snowflakeFront)
                }
            }
            if (name !in started) {
                val start = c.javaClass.methods.firstOrNull {
                    it.name == "start" && it.parameterCount == 2
                } ?: c.javaClass.methods.firstOrNull { it.name == "start" && it.parameterCount == 1 }
                when (start?.parameterCount) {
                    2 -> start.invoke(c, name, "")
                    1 -> start.invoke(c, name)
                    else -> { AppLog.error("PT", "Controller.start not found"); return null }
                }
                started += name
            }
            val portMethod = c.javaClass.methods.firstOrNull {
                it.name == "port" && it.parameterCount == 1
            } ?: return null
            repeat(50) {
                val port = (portMethod.invoke(c, name) as? Number)?.toInt() ?: 0
                if (port > 0) {
                    AppLog.info("PT", "$transport SOCKS 127.0.0.1:$port")
                    return port
                }
                Thread.sleep(200)
            }
            AppLog.error("PT", "$transport port never assigned")
        } catch (e: Exception) {
            AppLog.error("PT", "$transport start failed: ${(e.cause ?: e).message}")
        }
        return null
    }

    @Synchronized fun stopAll() {
        val c = controller ?: return
        started.forEach { name ->
            try {
                c.javaClass.methods.firstOrNull { it.name == "stop" && it.parameterCount == 1 }
                    ?.invoke(c, name)
            } catch (_: Exception) { }
        }
        started.clear()
    }
}
