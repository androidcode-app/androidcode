package com.androidcode.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material.icons.outlined.Close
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidcode.app.Brain
import com.androidcode.app.BuildConfig
import com.androidcode.app.net.Infinite
import com.androidcode.app.control.Control
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Entry(val screen: String, val title: String, val sub: String, val icon: ImageVector)

@Composable
private fun Group(title: String, entries: List<Entry>, brain: Brain) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 28.dp, top = 18.dp, bottom = 8.dp))
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column {
            entries.forEachIndexed { i, e ->
                Row(Modifier.fillMaxWidth().clickable { brain.screens.add(e.screen) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(42.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(e.icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(e.title, style = MaterialTheme.typography.titleMedium)
                        Text(e.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline)
                }
                if (i < entries.lastIndex) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 72.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
fun SettingsScreen(brain: Brain, back: () -> Unit) {
    val p = brain.prefs
    Page("Settings", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Group("Chat", listOf(
                Entry("providers", "Models and providers", "OpenCode Zen, Go, API keys, sign-in", Icons.Outlined.Hub),
                Entry("settings:look", "Appearance", if (p.dynamic) "Material You from the wallpaper" else "Custom color and style", Icons.Outlined.Palette),
                Entry("settings:background", "Chat background", if (p.wallpaper) "Picture, blur ${p.wallBlur.toInt()}" else "None", Icons.Outlined.Description),
                Entry("settings:voice", "Voice typing", brain.voiceSummary(), Icons.Outlined.Mic),
                Entry("settings:files", "Working folder", brain.folderLabel(brain.folder().absolutePath), Icons.Outlined.Folder),
            ), brain)
            Group("Network", listOf(
                Entry("network", "IP changer", "${Infinite.label(brain.infinite.mode)} · auto-rotate ${if (p.autoRotate) "on" else "off"}", Icons.Outlined.Public),
                Entry("limits", "Usage limits", "Claude plan and OpenCode Go allowance", Icons.Outlined.DataUsage),
            ), brain)
            Group("Phone", listOf(
                Entry("settings:control", "Control my device", if (p.deviceControl && Control.running) "On" else "Off", Icons.Outlined.AccessibilityNew),
                Entry("android", "Termux, root and ADB",
                    "Termux ${if (brain.termux.installed) "installed" else "missing"} · root ${if (brain.rootGranted == true) "granted" else "off"} · ADB ${if (brain.adb.connected) "connected" else "off"}", Icons.Outlined.Terminal),
            ), brain)
            Group("AI", listOf(
                Entry("autojb", "Auto JB and presets", "Extra instructions for every chat", Icons.Outlined.Psychology),
                Entry("settings:rules", "Rules (AGENTS.md)", "What the model keeps in mind everywhere", Icons.Outlined.Rule),
                Entry("prompts", "System instructions", "The app's .md files the model reads", Icons.Outlined.Description),
                Entry("tools", "Skills and MCP", "Add skills and MCP servers", Icons.Outlined.Extension),
            ), brain)
            Group("App", listOf(
                Entry("engine", "opencode engine", "Version ${brain.engineVersion ?: "none"}, or an external server", Icons.Outlined.Memory),
                Entry("settings:storage", "Storage and cache", "See what takes space and free it", Icons.Outlined.Storage),
                Entry("settings:data", "Data", "opencode.json, restart, delete chats", Icons.Outlined.Storage),
                Entry("settings:about", "About", "AndroidCode ${BuildConfig.VERSION_NAME} · made by Ahmed", Icons.Outlined.Info),
            ), brain)
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
fun SettingsPage(brain: Brain, page: String, back: () -> Unit) {
    val title = when (page) {
        "look" -> "Appearance"
        "background" -> "Chat background"
        "files" -> "Working folder"
        "control" -> "Control my device"
        "rules" -> "Rules (AGENTS.md)"
        "data" -> "Data"
        "storage" -> "Storage and cache"
        "voice" -> "Voice typing"
        else -> "About"
    }
    Page(title, back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(top = 8.dp)) {
            when (page) {
                "look" -> LookSettings(brain)
                "background" -> {
                    Hint("A picture behind your chats. Blur and brightness keep the text readable.")
                    WallpaperSettings(brain)
                }
                "files" -> FilesPage(brain)
                "control" -> ControlSettings(brain)
                "rules" -> RulesPage(brain)
                "data" -> DataPage(brain)
                "storage" -> StoragePage(brain)
                "voice" -> VoicePage(brain)
                else -> AboutPage(brain)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
}

@Composable
private fun FilesPage(brain: Brain) {
    var folders by remember { mutableStateOf(false) }
    Hint("New chats work in this folder: the model reads, creates and changes files there and runs commands in it.")
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(20.dp)).clickable { folders = true }) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Text(brain.folderLabel(brain.folder().absolutePath), style = MaterialTheme.typography.titleMedium)
                Text(brain.folder().absolutePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Change", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
    if (folders) FolderDialog(brain) { folders = false }
}

@Composable
private fun RulesPage(brain: Brain) {
    var rules by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { rules = withContext(Dispatchers.IO) { brain.rulesFile.takeIf { it.exists() }?.readText().orEmpty() } }
    Hint("opencode's global AGENTS.md: what the model keeps in mind in every chat, on any model.")
    rules?.let { r ->
        OutlinedTextField(r, { rules = it; saved = false }, minLines = 8, maxLines = 24,
            placeholder = { Text("For example: answer briefly") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ scope.launch { runCatching { brain.saveRules(r); saved = true } } }) { Text("Save") }
            if (saved) Text("Saved", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun DataPage(brain: Brain) {
    var wipe by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton({ brain.screens.add("config") }, Modifier.fillMaxWidth()) { Text("Edit opencode.json") }
        OutlinedButton({ brain.restart() }, Modifier.fillMaxWidth()) { Text("Restart opencode") }
        OutlinedButton({ wipe = true }, Modifier.fillMaxWidth(), enabled = brain.sessions.isNotEmpty()) { Text("Delete every chat") }
    }
    if (wipe) AlertDialog(
        onDismissRequest = { wipe = false },
        title = { Text("Delete every chat?") },
        text = { Text("They can't be brought back.") },
        confirmButton = { TextButton({ brain.sessions.toList().forEach { brain.delete(it) }; wipe = false }) { Text("Delete") } },
        dismissButton = { TextButton({ wipe = false }) { Text("Cancel") } },
    )
}

@Composable
private fun AboutPage(brain: Brain) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Logo(88)
        Text("AndroidCode", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
        Text("Version ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("The real opencode agent on your phone, free and open source.", textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(50), modifier = Modifier.padding(top = 14.dp)) {
            Text("Made by Ahmed :3", color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
    }
    AboutGroup("Contact", listOf(
        Link(null, "TikTok", "@a.0.ae", "https://www.tiktok.com/@a.0.ae", com.androidcode.app.R.drawable.ic_brand_tiktok),
    )) { uri.openUri(it) }
    AboutGroup("Credits", listOf(
        Link(Icons.Outlined.PhoneAndroid, "MargyCode", "Narezany · the Android client this app grew from", "https://git.narez.xyz/narezany/MargyCode"),
        Link(Icons.Outlined.Public, "OpenCode Infinite", "IP changer, auto-rotate and Auto JB", "https://gitlab.com/jekooo/opencode-infinite"),
        Link(Icons.Outlined.Terminal, "opencode", "The AI agent engine · ${brain.engineVersion ?: ""}", "https://opencode.ai"),
    )) { uri.openUri(it) }
    Text("MIT licence. Keys and chats stay on your phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
}

private class Link(val icon: ImageVector?, val title: String, val sub: String, val url: String, val brand: Int = 0)

@Composable
private fun AboutGroup(title: String, links: List<Link>, open: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 8.dp))
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column {
            links.forEachIndexed { i, l ->
                Row(Modifier.fillMaxWidth().clickable { open(l.url) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            if (l.brand != 0) Icon(androidx.compose.ui.res.painterResource(l.brand), null, Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            else if (l.icon != null) Icon(l.icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(l.title, style = MaterialTheme.typography.titleSmall)
                        Text(l.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                }
                if (i < links.lastIndex) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 70.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun StoragePage(brain: Brain) {
    val scope = rememberCoroutineScope()
    val v = brain.storageVersion
    var items by remember { mutableStateOf<List<com.androidcode.app.data.StorageItem>?>(null) }
    var total by remember { mutableStateOf(0L) }
    var busy by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<com.androidcode.app.data.StorageItem?>(null) }
    LaunchedEffect(v) {
        items = brain.storage()
        total = brain.storageTotal()
    }
    fun clear(key: String) {
        busy = key
        scope.launch {
            runCatching { brain.clearStorage(key) }.onFailure { brain.notice = it.message }
            busy = null
        }
    }
    val list = items
    val freeable = list?.filter { it.clearable && it.key in setOf("screens", "attachments", "temp") }?.sumOf { it.bytes } ?: 0L
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text("AndroidCode uses", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(if (list == null) "…" else com.androidcode.app.data.Storage.label(total), style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text("Cache: ${com.androidcode.app.data.Storage.label(freeable)}. Android may clear it by itself when space runs low, and screenshots older than 14 days are removed automatically.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(top = 4.dp))
            androidx.compose.material3.FilledTonalButton({ clear("cache") }, enabled = busy == null && freeable > 0,
                modifier = Modifier.padding(top = 12.dp)) { Text(if (busy == "cache") "Clearing…" else "Clear cache") }
        }
    }
    if (list == null) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp))
        return
    }
    val max = (list.maxOfOrNull { it.bytes } ?: 1L).coerceAtLeast(1L)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(vertical = 6.dp)) {
            list.forEachIndexed { i, item ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.titleSmall)
                            Text(item.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(com.androidcode.app.data.Storage.label(item.bytes), style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(start = 8.dp))
                    }
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (item.bytes.toFloat() / max).coerceIn(0.01f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        drawStopIndicator = {},
                    )
                    if (item.clearable && item.bytes > 0) TextButton(
                        { if (item.warning != null) confirm = item else clear(item.key) }, enabled = busy == null,
                        modifier = Modifier.padding(top = 2.dp),
                    ) { Text(if (busy == item.key) "Deleting…" else "Delete") }
                }
                if (i < list.lastIndex) androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 18.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
    confirm?.let { item ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete ${item.title.lowercase()}?") },
            text = { Text("${com.androidcode.app.data.Storage.label(item.bytes)} will be freed. ${item.warning}") },
            confirmButton = { TextButton({ confirm = null; clear(item.key) }) { Text("Delete") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun VoicePage(brain: Brain) {
    val p = brain.prefs
    val uri = LocalUriHandler.current
    Text("Voice mode", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val modes = listOf("standard" to "Standard", "rambler" to "Rambler")
        modes.forEachIndexed { i, (v, label) ->
            SegmentedButton(selected = p.voiceMode == v, onClick = { brain.update { it.copy(voiceMode = v) } },
                shape = SegmentedButtonDefaults.itemShape(i, modes.size)) { Text(label) }
        }
    }
    if (p.voiceMode == "standard") {
        Hint("Words appear as you speak, in one language at a time. Tap the mic to start and stop. Long-press the mic and slide to a language to talk in it.")
        Text("Languages (${p.voiceLangs.size} of 5)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(vertical = 4.dp)) {
                p.voiceLangs.forEachIndexed { i, tag ->
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(VoiceLanguages.short(tag), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.size(width = 36.dp, height = 20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(VoiceLanguages.name(tag))
                            if (i == 0) Text("Main language", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (i > 0) TextButton({ brain.update { it.copy(voiceLangs = listOf(tag) + (it.voiceLangs - tag)) } }) { Text("Make main") }
                        if (p.voiceLangs.size > 1) androidx.compose.material3.IconButton({
                            brain.update { it.copy(voiceLangs = it.voiceLangs - tag, voiceLanguage = if (it.voiceLanguage == tag) (it.voiceLangs - tag).first() else it.voiceLanguage) }
                        }) { androidx.compose.material3.Icon(Icons.Outlined.Close, "Remove") }
                    }
                }
            }
        }
        var adding by remember { mutableStateOf(false) }
        Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            TextButton({ adding = true }, enabled = p.voiceLangs.size < 5) { Text(if (p.voiceLangs.size < 5) "Add a language" else "5 languages is the limit") }
            androidx.compose.material3.DropdownMenu(adding, { adding = false }, modifier = Modifier.heightIn(max = 420.dp)) {
                for (tag in VoiceLanguages.all.filter { it !in p.voiceLangs }) androidx.compose.material3.DropdownMenuItem(
                    text = { Text(VoiceLanguages.name(tag)) },
                    onClick = { adding = false; brain.update { it.copy(voiceLangs = (it.voiceLangs + tag).take(5)) } },
                )
            }
        }
        Hint("Each language works best when it is downloaded for offline use on the phone. AndroidCode asks Android to download it the first time you use it.")
    } else {
        Hint("Rambler records everything you say. When you tap the mic again, the recording goes to the AI and comes back as clean text in any language, even several mixed together, with filler words removed. Text appears at the end, not word by word.")
        Text("Service", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val list = listOf("gemini" to "Google (Gemini)", "groq" to "Groq (Whisper)")
            list.forEachIndexed { i, (v, label) ->
                SegmentedButton(selected = p.ramblerProvider == v, onClick = { brain.update { it.copy(ramblerProvider = v) } },
                    shape = SegmentedButtonDefaults.itemShape(i, list.size)) { Text(label) }
            }
        }
        val google = p.ramblerProvider != "groq"
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Get your free API key", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val steps = if (google) listOf(
                    "Tap the button below. Google AI Studio opens.",
                    "Sign in with your Google account.",
                    "Tap \u201cCreate API key\u201d. If it asks for a project, pick one or let it create one.",
                    "Copy the key. It starts with AIza.",
                    "Come back here, paste it in the box below and tap Save.",
                ) else listOf(
                    "Tap the button below. The Groq console opens.",
                    "Sign in or make a free account.",
                    "Tap \u201cCreate API Key\u201d, give it any name and tap Submit.",
                    "Copy the key right away. It starts with gsk_ and is shown only once.",
                    "Come back here, paste it in the box below and tap Save.",
                )
                steps.forEachIndexed { i, step ->
                    Row {
                        Text("${i + 1}.", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(width = 22.dp, height = 20.dp))
                        Text(step, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                androidx.compose.material3.FilledTonalButton({
                    uri.openUri(if (google) "https://aistudio.google.com/app/apikey" else "https://console.groq.com/keys")
                }, modifier = Modifier.padding(top = 4.dp)) { Text(if (google) "Open Google AI Studio" else "Open Groq console") }
                Text("The key is free. Each service has a daily limit that is far more than voice typing needs.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        var key by remember(google) { mutableStateOf(if (google) p.geminiKey else p.groqKey) }
        var show by remember { mutableStateOf(false) }
        var saved by remember(google) { mutableStateOf(false) }
        OutlinedTextField(key, { key = it.trim(); saved = false }, singleLine = true,
            label = { Text(if (google) "Google AI Studio API key" else "Groq API key") },
            placeholder = { Text(if (google) "AIza…" else "gsk_…") },
            visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = { TextButton({ show = !show }) { Text(if (show) "Hide" else "Show") } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({
                brain.update { if (google) it.copy(geminiKey = key) else it.copy(groqKey = key) }
                saved = true
            }, enabled = key.isNotBlank()) { Text("Save") }
            TextButton({
                key = ""
                brain.update { if (google) it.copy(geminiKey = "") else it.copy(groqKey = "") }
                saved = true
            }) { Text("Remove") }
            if (saved) Text("Saved on this phone", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
        }
        Hint("The key is stored only inside AndroidCode's private files on this phone and is sent only to ${if (google) "Google" else "Groq"} with your recordings.")
        var model by remember(google) { mutableStateOf(if (google) p.geminiModel else p.groqModel) }
        OutlinedTextField(model, { model = it.trim() }, singleLine = true, label = { Text("Model (optional)") },
            placeholder = { Text(if (google) Voice.DEFAULT_GEMINI else Voice.DEFAULT_GROQ) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        TextButton({ brain.update { if (google) it.copy(geminiModel = model) else it.copy(groqModel = model) } }, Modifier.padding(start = 12.dp)) { Text("Save model") }
    }
}
