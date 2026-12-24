package io.github.i7m7r8.torsni.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import io.github.i7m7r8.torsni.MainActivity
import io.github.i7m7r8.torsni.R
import io.github.i7m7r8.torsni.core.AppLog
import io.github.i7m7r8.torsni.core.BridgeFetcher
import io.github.i7m7r8.torsni.core.BridgePlan
import io.github.i7m7r8.torsni.core.FetchedBridges
import io.github.i7m7r8.torsni.core.FrontProfile
import io.github.i7m7r8.torsni.core.HevBridge
import io.github.i7m7r8.torsni.core.Store
import io.github.i7m7r8.torsni.core.TorManager
import io.github.i7m7r8.torsni.core.TorMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TorSniVpnService : VpnService() {
    companion object {
        const val ACTION_START = "io.github.i7m7r8.torsni.START"
        const val ACTION_STOP = "io.github.i7m7r8.torsni.STOP"
        private const val CHANNEL = "torsni"
        private const val NOTIF_ID = 1
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var tun: ParcelFileDescriptor? = null
    private var tor: TorManager? = null
    private var activePlan: BridgePlan? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopAll(); stopSelf() }
            else -> startAll()
        }
        return START_STICKY
    }

    override fun onRevoke() { stopAll(); super.onRevoke() }
    override fun onDestroy() { stopAll(); super.onDestroy() }

    private fun startAll() {
        if (job?.isActive == true) return
        startForeground(NOTIF_ID, notification(getString(R.string.connecting)))
        job = scope.launch {
            val settings = Store.loadSettings(this@TorSniVpnService)
            val profiles = Store.loadProfiles(this@TorSniVpnService)
            val selected = profiles.firstOrNull { it.id == Store.selectedId(this@TorSniVpnService) }
                ?: profiles.firstOrNull()
            // Home SNI setting is first-class: it overrides/creates the active front.
            val profile = if (settings.mode == TorMode.SNI_FRONT)
                (selected ?: FrontProfile(name = "Custom SNI")).copy(
                    transport = settings.sniTransport,
                    customSni = io.github.i7m7r8.torsni.core.Sni.clean(settings.customSni))
                else selected
            AppLog.info("SNI", "Active SNI=${profile?.customSni ?: "-"} transport=${profile?.transport?.label ?: "-"} mode=${settings.mode}")
            StateBus.update(ConnStatus(ConnState.CONNECTING, settings.mode.label))
            try {
                if (settings.mode == TorMode.SNI_FRONT && profile == null) {
                    AppLog.info("VPN", "No front profile; using built-in snowflake")
                }
                // 1) Auto-fetch bridges (Moat BD/auto -> defaults -> encrypted
                //    cache -> built-in snowflake). Custom SNI + WebTunnel with
                //    no webtunnel bridge falls back to Snowflake fronts=<SNI>;
                //    connect never dead-ends on a missing bridge.
                val plans = BridgeFetcher.resolvePlans(this@TorSniVpnService, settings, profile)
                // 2) Tor first, bootstrap to 100% before TUN captures traffic,
                //    so nothing leaks direct while Tor is starting. On
                //    bootstrap failure rotate to the next plan.
                val tm = TorManager(this@TorSniVpnService).also { tor = it }
                var bootstrapped = false
                for ((index, plan) in plans.withIndex()) {
                    activePlan = plan
                    StateBus.patch { it.copy(bridgePath = plan.pathLabel,
                        captchaRequired = plan.captchaRequired, torBootstrap = 0) }
                    AppLog.info("VPN", "Attempt ${index + 1}/${plans.size}: ${plan.pathLabel}")
                    val started = tm.start(settings, profile, plan.lines) { pct ->
                        StateBus.patch { it.copy(torBootstrap = pct) }
                    }
                    if (started.isFailure) {
                        AppLog.error("VPN", "Tor start failed: ${started.exceptionOrNull()?.message}")
                        continue
                    }
                    // Last plan gets the long wait; earlier plans rotate sooner.
                    val waitMs = if (index == plans.lastIndex) 240_000L else 90_000L // stall detector rotates at 30s no-progress
                    if (tm.waitBootstrap(waitMs)) { bootstrapped = true; break }
                    AppLog.error("VPN",
                        "Bootstrap stuck at ${tm.bootstrap}% on '${plan.pathLabel}'; rotating. " +
                        "Bridge error: ${tm.lastBridgeError.ifBlank { "none logged" }}")
                    tm.stop()
                }
                if (!bootstrapped) {
                    throw IllegalStateException(
                        "Tor bootstrap failed on all ${plans.size} bridge plan(s) — " +
                        "check Logs; fresh bridges: bridges.torproject.org / @GetBridgesBot")
                }
                // Last-good: cache the exact lines that bootstrapped.
                activePlan?.takeIf { it.lines.isNotEmpty() }?.let { plan ->
                    BridgeFetcher.saveCache(this@TorSniVpnService,
                        FetchedBridges(plan.lines, "last-good: ${plan.source}",
                            System.currentTimeMillis()))
                }
                // 3) TUN -> hev -> Tor SOCKS (mapdns: Tor resolves DNS).
                val builder = Builder()
                    .setSession("TorSNI")
                    .setMtu(1500)
                    .addAddress("198.18.0.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(HevBridge.FAKE_DNS)
                    .addRoute(HevBridge.FAKE_DNS, 32)
                    .setBlocking(false)
                if (settings.ipv6Block) {
                    // Capture IPv6 into TUN; Tor is IPv4/TCP, so v6 is
                    // blackholed instead of leaking around the tunnel.
                    builder.addAddress("fc00::1", 126).addRoute("::", 0)
                }
                applySplit(builder, settings.splitMode, settings.splitApps)
                val fd = builder.establish()
                    ?: throw IllegalStateException("TUN establish failed (VPN permission?)")
                tun = fd
                HevBridge.start(HevBridge.writeConfig(this@TorSniVpnService).absolutePath, fd.fd)
                    .getOrThrow()
                StateBus.update(ConnStatus(ConnState.CONNECTED, settings.mode.label, 100,
                    bridgePath = activePlan?.pathLabel ?: "",
                    captchaRequired = activePlan?.captchaRequired ?: false))
                notify(getString(R.string.connected) + " · " + settings.mode.label)
                AppLog.info("VPN", "Connected pure Tor mode=${settings.mode} DNS=mapdns fake-IP 100.64.0.0/10 via ${HevBridge.FAKE_DNS} hostname-to-Tor country=${settings.bridgeCountry}")
                // 4) Stats + kill-switch watch: if Tor dies, keep TUN up
                //    (traffic blackholed, no direct leak) and report.
                var lastUp = 0L; var lastDown = 0L
                while (isActive) {
                    delay(1000)
                    HevBridge.stats()?.let { (up, down) ->
                        lastUp = up; lastDown = down
                        StateBus.patch { it.copy(upBytes = up, downBytes = down) }
                    }
                    if (!tm.running) {
                        AppLog.error("VPN", "Tor process died; TUN kept up (kill switch), no direct leak")
                        StateBus.patch { it.copy(state = ConnState.ERROR,
                            message = "Tor died — traffic blocked, reconnect") }
                        if (!settings.killSwitch) break
                        // restart Tor once per loop iteration with backoff
                        delay(5000)
                        tm.start(settings, profile, activePlan?.lines) { pct ->
                            StateBus.patch { it.copy(torBootstrap = pct) }
                        }
                        if (tm.waitBootstrap(120_000)) {
                            StateBus.patch { it.copy(state = ConnState.CONNECTED, message = "") }
                        }
                    }
                }
            } catch (e: Exception) {
                AppLog.error("VPN", e.message ?: "failed")
                StateBus.update(ConnStatus(ConnState.ERROR, message = e.message ?: "failed"))
                stopAll()
            }
        }
    }

    private fun applySplit(builder: Builder, mode: String, appsCsv: String) {
        val apps = appsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
        try {
            when (mode) {
                "only" -> {
                    if (apps.isEmpty()) builder.addDisallowedApplication(packageName)
                    apps.forEach { runCatching { builder.addAllowedApplication(it) } }
                }
                "bypass" -> {
                    builder.addDisallowedApplication(packageName)
                    apps.forEach { runCatching { builder.addDisallowedApplication(it) } }
                }
                else -> builder.addDisallowedApplication(packageName)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            AppLog.error("VPN", "Split app not found: ${e.message}")
        }
    }

    @Synchronized
    private fun stopAll() {
        job?.cancel(); job = null
        HevBridge.stop()
        try { tun?.close() } catch (_: Exception) { }
        tun = null
        tor?.stop(); tor = null
        StateBus.update(ConnStatus())
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "TorSNI", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, TorSniVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("TorSNI").setContentText(text)
            .setContentIntent(open).setOngoing(true)
            .addAction(0, getString(R.string.disconnect), stop)
            .build()
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }
}
