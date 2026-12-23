package io.github.i7m7r8.torsni.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.i7m7r8.torsni.core.AppLog

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val auto = context.getSharedPreferences("torsni", Context.MODE_PRIVATE)
            .getBoolean("autoStart", false)
        if (!auto) return
        if (VpnService.prepare(context) != null) {
            AppLog.error("Boot", "VPN permission not granted; open TorSNI once to auto-connect")
            return
        }
        context.startForegroundService(
            Intent(context, TorSniVpnService::class.java).setAction(TorSniVpnService.ACTION_START))
    }
}
