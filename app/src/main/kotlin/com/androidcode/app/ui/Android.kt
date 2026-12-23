package com.androidcode.app.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidcode.app.Brain
import com.androidcode.app.data.Profile
import com.androidcode.app.engine.Installer
import com.androidcode.app.net.Infinite
import com.androidcode.app.shell.Termux
import kotlinx.coroutines.launch

@Composable
fun VpnAsk(brain: Brain) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        brain.vpnAnswered(it.resultCode == Activity.RESULT_OK)
    }
    val req = brain.vpnRequest
    LaunchedEffect(req) { if (req != null) runCatching { launcher.launch(req) }.onFailure { brain.vpnAnswered(false) } }
}

@Composable
private fun Chip(text: String, on: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Surface(
        color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp).padding(end = 2.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
fun NetworkBar(brain: Brain) {
    val inf = brain.infinite
    var modes by remember { mutableStateOf(false) }
    val showIp = brain.showIp
    val ip = inf.ip
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box2 {
                Chip(Infinite.label(inf.mode), true, Icons.Outlined.Public) { modes = true }
                DropdownMenu(modes, { modes = false }) {
                    for (m in Infinite.modes) DropdownMenuItem(
                        text = {
                            Column {
                                Text(Infinite.label(m), fontWeight = if (m == inf.mode) FontWeight.Bold else FontWeight.Normal)
                                Text(Infinite.describe(m), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                        },
                        onClick = { modes = false; brain.setMode(m) },
                    )
                }
            }
            if (inf.working) Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { brain.stopNetwork() },
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text("Working… Stop", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(start = 6.dp))
                }
            } else Chip("Change IP", false, Icons.Outlined.Sync) { brain.changeIp() }
            Chip("Auto-rotate", brain.prefs.autoRotate, Icons.Outlined.Autorenew) {
                brain.setAutoRotate(!brain.prefs.autoRotate)
            }
            val v = brain.profilesVersion
            Chip("Auto JB", remember(v) { brain.autoJb.on }, Icons.Outlined.Description) { brain.setAutoJb(!brain.autoJb.on) }
            Chip("Status", false) { brain.screens.add("network") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, top = 2.dp)) {
            if (inf.working) CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp)
            val raw = inf.status + (ip?.takeIf { !inf.status.contains(it) }?.let { " · $it" } ?: "")
            Text(com.androidcode.app.data.Privacy.mask(raw, showIp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp).weight(1f, fill = false))
            if (com.androidcode.app.data.Privacy.has(raw)) Text(if (showIp) "Hide" else "Show",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).clickable { brain.showIp = !showIp }
                    .padding(horizontal = 4.dp, vertical = 1.dp))
        }
    }
}


@Composable
private fun Box2(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Box { content() }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
}

@Composable
private fun SwitchRow(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun ListEditor(title: String, hint: String, values: List<String>, onSave: (List<String>) -> Unit) {
    var text by remember(values) { mutableStateOf(values.joinToString("\n")) }
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
    OutlinedTextField(text, { text = it }, minLines = 2, maxLines = 8, placeholder = { Text(hint) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    TextButton({ onSave(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()) }, Modifier.padding(start = 12.dp)) {
        Text("Save")
    }
}

@Composable
fun NetworkScreen(brain: Brain, back: () -> Unit) {
    val inf = brain.infinite
    val clipboard = LocalClipboardManager.current
    Page("Network and IP changer", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Section("Now")
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Mode: ${Infinite.label(inf.mode)} · route: ${Infinite.label(inf.active)}", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Exit IP: ${inf.ip?.let { com.androidcode.app.data.Privacy.mask(it, brain.showIp) } ?: "unknown"}")
                    if (inf.ip != null) Text(if (brain.showIp) "Hide" else "Show", color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(6.dp)).clickable { brain.showIp = !brain.showIp }
                            .padding(horizontal = 4.dp, vertical = 2.dp))
                }
                Text(com.androidcode.app.data.Privacy.mask(inf.status, brain.showIp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ brain.changeIp() }, enabled = !inf.working) { Text("Change IP") }
                    OutlinedButton({ brain.setMode(inf.mode) }, enabled = !inf.working) { Text("Reconnect") }
                    if (inf.working) androidx.compose.material3.FilledTonalButton({ brain.stopNetwork() },
                        colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                    ) { Text("Stop") }
                }
            }

            Section("Mode")
            for (m in Infinite.modes) Row(Modifier.fillMaxWidth().clickable { brain.setMode(m) }.padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                RadioButton(inf.mode == m, { brain.setMode(m) })
                Column {
                    Text(Infinite.label(m))
                    Text(Infinite.describe(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Section("Free limit")
            SwitchRow("Auto-rotate", "After a free-model limit, try new IPs on a hidden test chat until one answers, then resume the chat",
                brain.prefs.autoRotate) { v -> brain.update { it.copy(autoRotate = v) } }
            Text("Attempts: ${brain.prefs.attempts}", modifier = Modifier.padding(horizontal = 24.dp))
            Slider(brain.prefs.attempts.toFloat(), { v -> brain.update { it.copy(attempts = v.toInt()) } }, valueRange = 15f..50f,
                modifier = Modifier.padding(horizontal = 20.dp))

            Section("Routes")
            ListEditor("Your HTTP proxies", "host:port or user:pass@host:port, one per line", brain.prefs.proxies) { l ->
                brain.update { it.copy(proxies = l) }
            }
            ListEditor("SOCKS5 servers", "socks5://user:pass@host:port, one per line", brain.prefs.socks) { l ->
                brain.update { it.copy(socks = l) }
            }
            var listUrl by remember { mutableStateOf(brain.prefs.proxyListUrl) }
            OutlinedTextField(listUrl, { listUrl = it.trim() }, singleLine = true, label = { Text("Free proxy list URL") },
                placeholder = { Text(Infinite.DEFAULT_LIST, maxLines = 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
            var torHost by remember { mutableStateOf(brain.prefs.torHost) }
            var torPort by remember { mutableStateOf(brain.prefs.torPort.toString()) }
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(torHost, { torHost = it.trim() }, singleLine = true, label = { Text("Tor host") }, modifier = Modifier.weight(2f))
                OutlinedTextField(torPort, { torPort = it.filter(Char::isDigit) }, singleLine = true, label = { Text("Port") }, modifier = Modifier.weight(1f))
            }
            TextButton({
                brain.update { it.copy(proxyListUrl = if (listUrl.startsWith("http")) listUrl else "", torHost = torHost.ifBlank { "127.0.0.1" },
                    torPort = torPort.toIntOrNull() ?: 9050) }
            }, Modifier.padding(start = 12.dp)) { Text("Save") }
            Note("Tor works with Orbot (SOCKS 9050) or with Termux, where AndroidCode installs and starts tor by itself. WARP asks for Android's VPN permission once and only tunnels AndroidCode.")

            Section("Used IPs")
            val used = remember(inf.ip) { inf.usedIps().take(30) }
            if (used.isEmpty()) Note("None yet")
            for (u in used) Text(com.androidcode.app.data.Privacy.mask(u, brain.showIp), fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 24.dp))
            TextButton({ inf.clearHistory() }, Modifier.padding(start = 12.dp)) { Text("Forget used IPs") }

            Section("Recent status")
            SelectionContainer {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    for (n in inf.notes) Text(com.androidcode.app.data.Privacy.mask(n, brain.showIp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
            TextButton({ clipboard.setText(AnnotatedString(com.androidcode.app.data.Privacy.mask(inf.notes.joinToString("\n"), brain.showIp))) }, Modifier.padding(start = 12.dp)) {
                Text("Copy diagnostics")
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AndroidScreen(brain: Brain, back: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var output by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("uname -a; id") }
    var pairCode by remember { mutableStateOf("") }
    var pairHost by remember { mutableStateOf("") }
    var pairPort by remember { mutableStateOf("") }
    var adbHost by remember { mutableStateOf(brain.prefs.adbHost) }
    var adbPort by remember { mutableStateOf(brain.prefs.adbPort.toString()) }
    var pairing by remember { mutableStateOf(false) }
    val adbPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    val adbPermissions = buildList {
        if (android.os.Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        if (android.os.Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")
    }
    val missingAdbPermissions = adbPermissions.filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
    Page("Termux, root and ADB", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Section("Termux")
            val t = brain.termux
            Note(when {
                !t.installed -> "Termux is not installed. Install it from F-Droid or GitHub (not Google Play)."
                !t.permitted -> "Termux is installed. Grant AndroidCode the \"Run commands in Termux environment\" permission."
                else -> "Connected. The model can run commands in Termux with the termux_run tool."
            })
            var permitted by remember { mutableStateOf(t.permitted) }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                permitted = granted
                if (!granted) runCatching {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
                }
            }
            if (t.installed && !permitted) TextButton({ ask.launch(Termux.PERMISSION) }, Modifier.padding(start = 12.dp)) {
                Text("Allow AndroidCode to run commands in Termux")
            }
            if (t.installed) {
                Note("Once, in Termux, allow other apps to run commands. Copy this line, paste it into Termux and press enter:")
                SelectionContainer {
                    Text(Termux.SETUP, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                }
                Row(Modifier.padding(horizontal = 12.dp)) {
                    TextButton({ clipboard.setText(AnnotatedString(Termux.SETUP)) }) { Text("Copy") }
                    TextButton({ t.open() }) { Text("Open Termux") }
                }
            }
            SwitchRow("Termux tools for the model", "termux_run and termux_open", brain.prefs.termuxTools) { v ->
                brain.update { it.copy(termuxTools = v) }
            }

            Section("Root")
            Note(when (brain.rootGranted) {
                true -> "Root is granted. The model can use root_run, and Airplane and Mobile data IP modes work."
                false -> "No root access. On a rooted phone, allow AndroidCode in Magisk, KernelSU or APatch."
                null -> "Checking…"
            })
            TextButton({ brain.recheckRoot() }, Modifier.padding(start = 12.dp)) { Text("Ask for root again") }
            SwitchRow("Root tools for the model", "root_run", brain.prefs.rootTools) { v -> brain.update { it.copy(rootTools = v) } }
            SwitchRow("Run every agent command as root",
                "opencode's shell becomes su. Powerful and dangerous. Takes effect after restarting opencode", brain.prefs.rootShell) { v ->
                brain.update { it.copy(rootShell = v) }
            }
            if (brain.prefs.rootShell) TextButton({ brain.restart() }, Modifier.padding(start = 12.dp)) { Text("Restart opencode now") }

            Section("ADB")
            Note("Choose how AndroidCode gets ADB permission.")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                val sources = listOf("shizuku" to "Shizuku", "manual" to "Manual")
                sources.forEachIndexed { i, (v, label) ->
                    SegmentedButton(selected = brain.prefs.adbSource == v, onClick = {
                        brain.update { it.copy(adbSource = v, adbSourceChosen = true) }
                        if (v == "shizuku") com.androidcode.app.shell.ShizukuShell.refresh(context)
                    }, shape = SegmentedButtonDefaults.itemShape(i, sources.size)) { Text(label) }
                }
            }
            SwitchRow("ADB tools for the model", "adb_run. Root is preferred when root is available", brain.prefs.adbTools) { v ->
                brain.update { it.copy(adbTools = v) }
            }
            if (brain.prefs.adbSource == "shizuku") ShizukuPanel()
            else {
                val adb = brain.adb
                Note(when {
                    adb.connecting -> adb.status
                    adb.connected -> "Connected through ${if (adb.mode == "wireless") "wireless debugging" else "USB or TCP"} at ${adb.host}:${adb.port}."
                    else -> adb.status
                })
                Row(Modifier.padding(horizontal = 12.dp)) {
                    OutlinedButton({ brain.adbConnect() }, enabled = !adb.connecting) {
                        Text(if (adb.connected) "Reconnect" else "Connect")
                    }
                    if (adb.connected) TextButton({ brain.adbDisconnect() }) { Text("Disconnect") }
                    TextButton({ brain.startAdbAutoPair() }, enabled = !pairing && !adb.connecting) { Text("Auto pair") }
                }
                SwitchRow("Auto-connect ADB", "On app start and when you return, connect through wireless debugging or 127.0.0.1:5555",
                    brain.prefs.adbAutoConnect) { v -> brain.update { it.copy(adbAutoConnect = v) } }
                if (missingAdbPermissions.isNotEmpty()) TextButton({
                    adbPermissionLauncher.launch(missingAdbPermissions.toTypedArray())
                }, Modifier.padding(start = 12.dp)) { Text("Allow local network and nearby devices for ADB discovery") }
                Note("Wireless debugging: turn on Developer options > Wireless debugging, tap Pair device with pairing code, enter the 6-digit code below and tap Pair. Keep the phone on Wi-Fi. AndroidCode finds the ports with mDNS and connects automatically.")
                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pairCode, { pairCode = it.filter(Char::isDigit).take(6) }, singleLine = true,
                        label = { Text("6-digit pairing code") }, modifier = Modifier.weight(1f))
                    OutlinedButton({
                        pairing = true
                        scope.launch {
                            val host = pairHost.trim().ifBlank { null }
                            val p = pairPort.filter(Char::isDigit).toIntOrNull()
                            val ok = brain.adb.pairWithCode(pairCode, host, p)
                            pairing = false
                            if (ok) pairCode = ""
                        }
                    }, enabled = !pairing && pairCode.length == 6) { Text(if (pairing) "Pairing…" else "Pair") }
                }
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pairHost, { pairHost = it.trim() }, singleLine = true,
                        label = { Text("Pairing host (optional)") }, modifier = Modifier.weight(2f))
                    OutlinedTextField(pairPort, { pairPort = it.filter(Char::isDigit) }, singleLine = true,
                        label = { Text("Port") }, modifier = Modifier.weight(1f))
                }
                Note("Auto pair opens Developer options, taps Wireless debugging and Pair device with pairing code, reads the code and connects. It uses the AndroidCode ADB pairing accessibility service, which only reads Settings while pairing. If it is off, turn it on in Accessibility settings and tap Auto pair again.")
                Note("USB debugging: connect the phone by USB with USB debugging on, then run this command on the computer once:")
                SelectionContainer {
                    Text("adb tcpip 5555", fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                }
                Row(Modifier.padding(horizontal = 12.dp)) {
                    TextButton({ clipboard.setText(AnnotatedString("adb tcpip 5555")) }) { Text("Copy command") }
                    TextButton({ com.androidcode.app.adb.AdbPairingService.openDeveloperSettings(context) }) { Text("Developer options") }
                }
                Note("Then tap Connect. 127.0.0.1:5555 stays open until reboot. If the phone shows Allow USB debugging, accept it.")
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(adbHost, { adbHost = it.trim() }, singleLine = true,
                        label = { Text("Host") }, modifier = Modifier.weight(2f))
                    OutlinedTextField(adbPort, { adbPort = it.filter(Char::isDigit) }, singleLine = true,
                        label = { Text("Port") }, modifier = Modifier.weight(1f))
                }
                TextButton({
                    val h = adbHost.ifBlank { "127.0.0.1" }
                    val p = adbPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 5555
                    brain.update { it.copy(adbHost = h, adbPort = p) }
                    brain.adbConnect(h, p)
                }, Modifier.padding(start = 12.dp)) { Text("Connect to this address") }
            }

            Section("Console")
            OutlinedTextField(command, { command = it }, minLines = 1, maxLines = 4, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            Row(Modifier.padding(horizontal = 12.dp)) {
                TextButton({
                    running = true
                    scope.launch { output = t.run(command, brain.folder().absolutePath).text(); running = false }
                }, enabled = !running && t.installed) { Text("Run in Termux") }
                TextButton({
                    running = true
                    scope.launch { output = com.androidcode.app.shell.Root.run(command, brain.folder().absolutePath).text(); running = false }
                }, enabled = !running && brain.rootGranted == true) { Text("Run as root") }
                TextButton({
                    running = true
                    scope.launch { output = brain.adbRun(command, brain.folder().absolutePath).text(); running = false }
                }, enabled = !running) { Text("Run with ADB") }
            }
            if (running) CircularProgressIndicator(Modifier.padding(horizontal = 24.dp).size(20.dp), strokeWidth = 2.dp)
            output?.let {
                SelectionContainer {
                    Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
fun ProfilesScreen(brain: Brain, back: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    Page("Auto JB and presets", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(tab == 0, { tab = 0 }, label = { Text("Auto JB") })
                FilterChip(tab == 1, { tab = 1 }, label = { Text("Prompt presets") })
            }
            val v = brain.profilesVersion
            if (tab == 0) {
                Note("Auto JB adds an extra set of project instructions (a custom AGENTS.md profile) to every chat, apart from your own AGENTS.md. Turning it off sends nothing. Drop .md files into ${brain.autoJb.customDir.absolutePath} to add your own.")
                ProfileEditor(
                    on = remember(v) { brain.autoJb.on }, onToggle = brain::setAutoJb,
                    list = remember(v) { brain.autoJb.all() }, active = remember(v) { brain.autoJb.active },
                    pick = brain::pickAutoJb, save = brain::saveAutoJb, remove = brain::removeAutoJb,
                    removable = brain.autoJb::removable,
                )
            } else {
                Note("The active preset is sent ahead of every message as a system instruction and stays out of the chat, on any provider.")
                ProfileEditor(
                    on = remember(v) { brain.presets.on }, onToggle = brain::setPreset,
                    list = remember(v) { brain.presets.all() }, active = remember(v) { brain.presets.active },
                    pick = brain::pickPreset, save = brain::savePreset, remove = brain::removePreset,
                    removable = brain.presets::removable,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ProfileEditor(
    on: Boolean,
    onToggle: (Boolean) -> Unit,
    list: List<Profile>,
    active: String,
    pick: (String) -> Unit,
    save: (String, String) -> Unit,
    remove: (String) -> Unit,
    removable: (Profile) -> Boolean,
) {
    SwitchRow("Enabled", null, on, onToggle)
    for (p in list) Row(Modifier.fillMaxWidth().clickable { pick(p.name) }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(p.name == active, { pick(p.name) })
        Column(Modifier.weight(1f)) {
            Text(p.name)
            Text(when (p.source) { "default" -> "Default"; "bundled" -> "Bundled"; "file" -> "Your file"; else -> "Saved" } +
                " · " + p.content.lines().firstOrNull { it.isNotBlank() }.orEmpty().take(60),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (removable(p)) TextButton({ remove(p.name) }) { Text("Remove") }
    }
    val current = list.firstOrNull { it.name == active }
    var name by remember(active) { mutableStateOf(if (current?.source == "saved") active else "") }
    var text by remember(active) { mutableStateOf(current?.content.orEmpty()) }
    Section("Edit")
    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Preset name") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    OutlinedTextField(text, { text = it }, minLines = 5, maxLines = 16, label = { Text("Instructions") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
    TextButton({ save(name.ifBlank { "My preset" }, text) }, Modifier.padding(start = 12.dp)) { Text("Save preset") }
}

@Composable
fun EngineScreen(brain: Brain, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var versions by remember { mutableStateOf<List<String>>(emptyList()) }
    var version by remember { mutableStateOf(brain.prefs.engineVersion.ifBlank { Installer.DEFAULT_VERSION }) }
    var url by remember { mutableStateOf(brain.prefs.externalUrl) }
    var pass by remember { mutableStateOf(brain.prefs.externalPassword) }
    LaunchedEffect(Unit) { versions = runCatching { Installer.available() }.getOrDefault(emptyList()) }
    Page("opencode engine", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Section("Built-in")
            Note("AndroidCode runs the official opencode build for linux-arm64-musl from npm through a bundled musl loader. Installed: ${brain.engineVersion ?: "none"}.")
            OutlinedTextField(version, { version = it.trim() }, singleLine = true, label = { Text("Version") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            if (versions.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (v in versions.take(10)) FilterChip(v == version, { version = v }, label = { Text(v) })
            }
            Note("AndroidCode talks to opencode's 2.x HTTP API. ${Installer.DEFAULT_VERSION} is the tested version.")
            TextButton({ brain.reinstallEngine(version) }, enabled = !brain.installing, modifier = Modifier.padding(start = 12.dp)) {
                Text("Download and use this version")
            }

            Section("External server")
            Note("Connect to an opencode server that runs elsewhere, for example inside Termux (opencode serve --port 4096) or on a computer. Leave empty to use the built-in engine.")
            OutlinedTextField(url, { url = it.trim() }, singleLine = true, label = { Text("URL") },
                placeholder = { Text("http://127.0.0.1:4096") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            OutlinedTextField(pass, { pass = it }, singleLine = true, label = { Text("Password (OPENCODE_PASSWORD)") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
            Row(Modifier.padding(horizontal = 12.dp)) {
                TextButton({ brain.update { it.copy(externalUrl = url, externalPassword = pass) }; brain.restart() }) { Text("Save and connect") }
                if (brain.termux.installed) TextButton({
                    val port = url.substringAfterLast(':', "4096").filter(Char::isDigit).ifEmpty { "4096" }
                    brain.termux.openInTerminal("OPENCODE_PASSWORD='${pass.replace("'", "")}' opencode serve --hostname 127.0.0.1 --port $port")
                }) { Text("Start in Termux") }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ShizukuPanel() {
    val context = LocalContext.current
    val S = com.androidcode.app.shell.ShizukuShell
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) S.refresh(context) }
        owner.lifecycle.addObserver(o)
        S.refresh(context)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val state = S.state
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.size(10.dp),
                    color = when (state) { "granted" -> MaterialTheme.colorScheme.primary; "missing", "old", "denied" -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.outline }) {}
                Text(when (state) {
                    "granted" -> "Shizuku is ready"
                    "ask" -> "Shizuku is running"
                    "denied" -> "Shizuku permission was denied"
                    "stopped" -> "Shizuku is not running"
                    "missing" -> "Shizuku is not installed"
                    "old" -> "This Shizuku is too old"
                    else -> "Checking Shizuku…"
                }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 10.dp))
            }
            Text(when (state) {
                "granted" -> "The model's adb_run and the console below run with ADB permission through Shizuku. Nothing else to set up."
                "ask" -> "Tap Allow and accept the Shizuku prompt to let AndroidCode use it."
                "denied" -> "Tap Allow again, or open Shizuku > Authorized apps and turn AndroidCode on."
                "stopped" -> "Open Shizuku and start it (with wireless debugging, or with root). Then come back here."
                "missing" -> "Shizuku gives apps ADB permission without a computer. Install it, start it, then come back here."
                "old" -> "Update Shizuku to version 11 or newer."
                else -> ""
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state == "ask" || state == "denied") androidx.compose.material3.FilledTonalButton({ S.request() }) { Text("Allow") }
                if (state != "granted") OutlinedButton({ S.open(context) }) { Text(if (state == "missing") "Get Shizuku" else "Open Shizuku") }
                if (state == "granted") TextButton({ S.refresh(context) }) { Text("Check again") }
            }
        }
    }
}
