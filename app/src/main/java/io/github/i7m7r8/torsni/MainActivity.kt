package io.github.i7m7r8.torsni

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.i7m7r8.torsni.core.*
import io.github.i7m7r8.torsni.service.*
import io.github.i7m7r8.torsni.ui.TorSniTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        val lang = Store.loadSettings(base).language
        if (lang == "system") { super.attachBaseContext(base); return }
        val locale = java.util.Locale.forLanguageTag(lang)
        java.util.Locale.setDefault(locale)
        val cfg = android.content.res.Configuration(base.resources.configuration)
        cfg.setLocale(locale)
        super.attachBaseContext(base.createConfigurationContext(cfg))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        setContent { TorSniTheme { App() } }
    }
}

private fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.2f MB".format(b / 1e6)
    b >= 1_000 -> "%.1f KB".format(b / 1e3)
    else -> "$b B"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf(R.string.home, R.string.profiles, R.string.bridges, R.string.logs, R.string.settings)
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_title)) }) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, res ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Text(listOf("⌂", "◉", "⛓", "≡", "⚙")[i]) },
                        label = { Text(stringResource(res)) })
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> HomeTab()
                1 -> ProfilesTab()
                2 -> BridgesTab()
                3 -> LogsTab()
                else -> SettingsTab()
            }
        }
    }
}


@Composable
fun CaptchaBridgeLinks() {
    val ctx = LocalContext.current
    Text(stringResource(R.string.captcha_note), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://bridges.torproject.org/bridges?transport=webtunnel"))) }
        }) { Text(stringResource(R.string.open_bridges_site)) }
        OutlinedButton(onClick = {
            val tg = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=GetBridgesBot"))
            runCatching { ctx.startActivity(tg) }.onFailure {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://t.me/GetBridgesBot"))) }
            }
        }) { Text(stringResource(R.string.open_getbridges_bot)) }
    }
}

@Composable
fun SniSettingCard(settings: AppSettings, compact: Boolean = false, onChange: (AppSettings) -> Unit) {
    val ctx = LocalContext.current
    var text by remember(settings.customSni) { mutableStateOf(settings.customSni) }
    var fetchStatus by remember { mutableStateOf("") }
    var captcha by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun autoFetch(ns: AppSettings) {
        if (!ns.autoBridge) return
        fetchStatus = "…"; captcha = false
        scope.launch {
            val wanted = listOf(when (ns.sniTransport) {
                FrontTransport.WEBTUNNEL -> "webtunnel"
                FrontTransport.MEEK -> "meek_lite"
                FrontTransport.OBFS4 -> "obfs4"
                else -> "snowflake"
            }, "webtunnel", "snowflake", "obfs4").distinct()
            val r = withContext(Dispatchers.IO) { BridgeFetcher.refresh(ctx, wanted, ns.bridgeCountry.takeIf { it != "auto" } ?: "bd") }
            val match = r.lines.count {
                BridgeBuilder.transportOf(it) == wanted.first() }
            captcha = match == 0
            fetchStatus = if (r.lines.isEmpty())
                "Auto bridge: none fetched (${r.error}) — Snowflake SNI fallback ready"
            else "Auto bridge: ${r.lines.size} line(s) via ${r.source}" +
                if (match == 0) " — no ${wanted.first()} yet, Snowflake SNI fallback ready" else ""
            AppLog.info("Bridges", fetchStatus)
        }
    }
    val clean = Sni.clean(text); val ok = Sni.valid(clean)
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(if (compact) 12.dp else 16.dp)) {
            Text(stringResource(R.string.sni_setting), style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.sni_hint)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true, isError = !ok,
                supportingText = { Text(if (ok) "${stringResource(R.string.sni_active)}: $clean · ${settings.sniTransport.label}"
                    else stringResource(R.string.sni_invalid)) })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()) {
                listOf(FrontTransport.SNOWFLAKE, FrontTransport.WEBTUNNEL, FrontTransport.MEEK).forEach { t ->
                    FilterChip(selected = settings.sniTransport == t,
                        onClick = { val ns = settings.copy(sniTransport = t, mode = TorMode.SNI_FRONT)
                            Store.saveSettings(ctx, ns); onChange(ns); autoFetch(ns) },
                        label = { Text(t.label) })
                }
            }
            if (settings.sniTransport == FrontTransport.SNOWFLAKE && ok && !Sni.isSnowflakeFront(clean)) {
                Text(stringResource(R.string.sni_snowflake_warn), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            if (!compact) {
            Spacer(Modifier.height(6.dp))
            Sni.presets.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { preset ->
                        FilterChip(selected = clean == preset, onClick = { text = preset },
                            label = { Text(preset.removePrefix("www.")) })
                    }
                }
            }
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val ns = settings.copy(customSni = clean, mode = TorMode.SNI_FRONT)
                Store.saveSettings(ctx, ns); onChange(ns); autoFetch(ns)
                AppLog.info("SNI", "Saved custom SNI=$clean transport=${ns.sniTransport.label}")
            }, enabled = ok, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.save)) }
            if (!compact) Text(stringResource(R.string.sni_note), style = MaterialTheme.typography.bodySmall)
            if (fetchStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(if (fetchStatus == "…") stringResource(R.string.fetching_bridges)
                    else fetchStatus, style = MaterialTheme.typography.bodySmall)
            }
            if (captcha) { Spacer(Modifier.height(6.dp)); CaptchaBridgeLinks() }
        }
    }
}

@Composable
fun HomeTab() {
    val ctx = LocalContext.current
    val status by StateBus.status.collectAsState()
    var settings by remember { mutableStateOf(Store.loadSettings(ctx)) }
    val vpnPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            ctx.startForegroundService(Intent(ctx, TorSniVpnService::class.java)
                .setAction(TorSniVpnService.ACTION_START))
        }
    }
    Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally) {
        SniSettingCard(settings, compact = true) { settings = it }
        Spacer(Modifier.height(16.dp))
        Text(when (status.state) {
            ConnState.CONNECTED -> stringResource(R.string.connected)
            ConnState.CONNECTING -> stringResource(R.string.connecting)
            ConnState.ERROR -> "Error"
            ConnState.DISCONNECTED -> stringResource(R.string.disconnected)
        }, style = MaterialTheme.typography.headlineMedium)
        if (status.modeLabel.isNotBlank()) Text(status.modeLabel)
        if (status.bridgePath.isNotBlank()) {
            Text("${stringResource(R.string.bridge_path)}: ${status.bridgePath}",
                style = MaterialTheme.typography.bodyMedium)
        }
        if (status.captchaRequired) {
            Spacer(Modifier.height(8.dp)); CaptchaBridgeLinks()
        }
        if (status.state == ConnState.CONNECTING || status.torBootstrap in 1..99) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { status.torBootstrap / 100f },
                modifier = Modifier.fillMaxWidth())
            Text("${stringResource(R.string.tor_bootstrap)}: ${status.torBootstrap}%")
        }
        if (status.message.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(status.message, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (status.state == ConnState.CONNECTED || status.state == ConnState.CONNECTING) {
                ctx.startService(Intent(ctx, TorSniVpnService::class.java)
                    .setAction(TorSniVpnService.ACTION_STOP))
            } else {
                val prep = VpnService.prepare(ctx)
                if (prep != null) vpnPerm.launch(prep)
                else ctx.startForegroundService(Intent(ctx, TorSniVpnService::class.java)
                    .setAction(TorSniVpnService.ACTION_START))
            }
        }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
            Text(if (status.state == ConnState.CONNECTED || status.state == ConnState.CONNECTING)
                stringResource(R.string.disconnect) else stringResource(R.string.connect),
                style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.mode), style = MaterialTheme.typography.titleMedium)
        TorMode.entries.forEach { m ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = settings.mode == m, onClick = {
                    settings = settings.copy(mode = m); Store.saveSettings(ctx, settings)
                })
                Text(stringResource(when (m) { TorMode.DIRECT -> R.string.mode_direct; TorMode.BRIDGE -> R.string.mode_bridge; TorMode.SNI_FRONT -> R.string.mode_sni }))
            }
        }
        Spacer(Modifier.height(16.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.traffic), style = MaterialTheme.typography.titleMedium)
                Text("${stringResource(R.string.up)}: ${fmtBytes(status.upBytes)}   " +
                     "${stringResource(R.string.down)}: ${fmtBytes(status.downBytes)}")
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.honest), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun ProfilesTab() {
    val ctx = LocalContext.current
    var profiles by remember { mutableStateOf(Store.loadProfiles(ctx)) }
    var selected by remember { mutableStateOf(Store.selectedId(ctx)) }
    var name by remember { mutableStateOf("") }
    var sni by remember { mutableStateOf("") }
    var bridge by remember { mutableStateOf("") }
    var transport by remember { mutableStateOf(FrontTransport.SNOWFLAKE) }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.profiles), style = MaterialTheme.typography.titleLarge)
        Text("Custom SNI = snowflake front domain / webtunnel HTTPS host. obfs4/vanilla have no TLS, so no SNI — labelled honestly.",
            style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        profiles.forEach { p ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == p.id, onClick = {
                        selected = p.id; Store.setSelectedId(ctx, p.id)
                    })
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text("${p.transport.label} · SNI: ${p.customSni.ifBlank { "-" }}" +
                            if (p.transport.hasTlsSni) "" else " (not applied)",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        profiles = profiles.filter { it.id != p.id }
                        Store.saveProfiles(ctx, profiles)
                    }) { Text(stringResource(R.string.delete)) }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(name, { name = it }, label = { Text("Name") },
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FrontTransport.entries.forEach { t ->
                FilterChip(selected = transport == t, onClick = { transport = t },
                    label = { Text(t.label) })
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(sni, { sni = it }, label = { Text(stringResource(R.string.custom_sni) + " (e.g. www.microsoft.com)") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(bridge, { bridge = it },
            label = { Text("Bridge line (blank = built-in snowflake)") },
            modifier = Modifier.fillMaxWidth(), minLines = 2)
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            val p = FrontProfile(name = name.ifBlank { "Front" }, transport = transport,
                customSni = sni.trim(), bridgeLine = bridge.trim())
            profiles = profiles + p; Store.saveProfiles(ctx, profiles)
            selected = p.id; Store.setSelectedId(ctx, p.id)
            name = ""; sni = ""; bridge = ""
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_profile)) }
    }
}

@Composable
fun BridgesTab() {
    val ctx = LocalContext.current
    var settings by remember { mutableStateOf(Store.loadSettings(ctx)) }
    val qrPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) QrDecode.decode(ctx, uri)?.let {
            settings = settings.copy(bridgeLines = it)
            AppLog.info("QR", "Bridge QR imported")
        }
    }
    var fetchStatus by remember { mutableStateOf("") }
    var captcha by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.bridges), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.auto_bridge_note), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            fetchStatus = "…"; captcha = false
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    BridgeFetcher.refresh(ctx, listOf("webtunnel", "obfs4", "snowflake")) }
                captcha = r.lines.none { BridgeBuilder.transportOf(it) == "webtunnel" }
                fetchStatus = if (r.lines.isEmpty())
                    "Auto bridge: none fetched (${r.error}) — built-in Snowflake fallback ready"
                else "Auto bridge: ${r.lines.size} line(s) via ${r.source}, cached encrypted"
                AppLog.info("Bridges", fetchStatus)
            }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fetch_bridges_now)) }
        if (fetchStatus.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(if (fetchStatus == "…") stringResource(R.string.fetching_bridges)
                else fetchStatus, style = MaterialTheme.typography.bodySmall)
        }
        BridgeFetcher.cacheAgeMs(ctx)?.let { age ->
            Text("Bridge cache age: ${age / 60000} min (encrypted)",
                style = MaterialTheme.typography.bodySmall)
        }
        if (captcha) { Spacer(Modifier.height(6.dp)); CaptchaBridgeLinks() }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.get_bridges), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(settings.bridgeLines,
            { settings = settings.copy(bridgeLines = it) },
            label = { Text(stringResource(R.string.bridge_lines)) },
            modifier = Modifier.fillMaxWidth(), minLines = 6)
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            val valid = settings.bridgeLines.lines().count { BridgeBuilder.isValidBridgeLine(it) }
            Store.saveSettings(ctx, settings)
            AppLog.info("Bridges", "Saved, $valid valid bridge line(s)")
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.save)) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { qrPicker.launch("image/*") },
            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_link)) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.text?.toString()?.let {
                settings = settings.copy(bridgeLines = it)
            }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.paste)) }
    }
}

@Composable
fun LogsTab() {
    val lines by AppLog.lines.collectAsState()
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row {
            Text(stringResource(R.string.logs), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("torsni-log", lines.joinToString("\n")))
            }) { Text("Copy") }
            TextButton(onClick = { AppLog.clear() }) { Text("Clear") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun SettingsTab() {
    val ctx = LocalContext.current
    var s by remember { mutableStateOf(Store.loadSettings(ctx)) }
    fun save(ns: AppSettings) { s = ns; Store.saveSettings(ctx, ns) }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        SniSettingCard(s) { s = it }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ipv6_block), Modifier.weight(1f))
            Switch(s.ipv6Block, { save(s.copy(ipv6Block = it)) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.kill_switch), Modifier.weight(1f))
            Switch(s.killSwitch, { save(s.copy(killSwitch = it)) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.auto_start), Modifier.weight(1f))
            Switch(s.autoStart, { save(s.copy(autoStart = it)) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.auto_bridge), Modifier.weight(1f))
            Switch(s.autoBridge, { save(s.copy(autoBridge = it)) })
        }
        Text(stringResource(R.string.auto_bridge_note),
            style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.bridge_country), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("auto" to "Auto", "bd" to "BD", "cn" to "CN 中国").forEach { (v, label) ->
                FilterChip(selected = s.bridgeCountry == v,
                    onClick = { save(s.copy(bridgeCountry = v, autoBridge = true,
                        mode = if (v == "cn" && s.mode == TorMode.DIRECT) TorMode.BRIDGE else s.mode)) },
                    label = { Text(label) })
            }
        }
        Text(stringResource(R.string.cn_mode_note), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.split), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all" to "All apps", "bypass" to "Bypass listed", "only" to "Only listed")
                .forEach { (v, label) ->
                    FilterChip(selected = s.splitMode == v,
                        onClick = { save(s.copy(splitMode = v)) }, label = { Text(label) })
                }
        }
        OutlinedTextField(s.splitApps, { save(s.copy(splitApps = it)) },
            label = { Text("Package names, comma separated") },
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("system" to "System", "en" to "English", "bn" to "বাংলা", "zh" to "简体中文").forEach { (v, label) ->
                FilterChip(selected = s.language == v,
                    onClick = { save(s.copy(language = v)); (ctx as? Activity)?.recreate() }, label = { Text(label) })
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("TorSNI 1.0.0 · Pure Tor (latest stable embedded) + custom SNI bridge fronting. " +
            "DNS resolved by Tor (mapdns fake-IP). Tor is TCP-only: UDP/QUIC dropped, not leaked. " +
            "Kill switch keeps TUN up if Tor dies; Android always-on VPN + block-without-VPN " +
            "in system settings is the strongest form.",
            style = MaterialTheme.typography.bodySmall)
    }
}
