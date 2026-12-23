package com.androidcode.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.androidcode.app.Brain
import com.androidcode.app.control.Control
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun Toggle(title: String, sub: String?, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!value) }.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange, enabled = enabled)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LookSettings(brain: Brain) {
    val p = brain.prefs
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        val modes = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
        modes.forEachIndexed { i, (v, label) ->
            SegmentedButton(
                selected = p.theme == v,
                onClick = { brain.update { it.copy(theme = v) } },
                shape = SegmentedButtonDefaults.itemShape(i, modes.size),
            ) { Text(label) }
        }
    }
    Toggle("Material You from the wallpaper", if (Build.VERSION.SDK_INT >= 31) "Colors follow your phone's wallpaper and system theme"
        else "Needs Android 12", p.dynamic && Build.VERSION.SDK_INT >= 31, Build.VERSION.SDK_INT >= 31) { v -> brain.update { it.copy(dynamic = v) } }
    if (!p.dynamic || Build.VERSION.SDK_INT < 31) {
        Text("Color", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((seed, name) in seeds) {
                val on = p.seed == seed
                val scheme = remember(seed, p.style) { runCatching { schemeOf(seed, p.style, false) }.getOrNull() }
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (on) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.size(56.dp).clip(CircleShape).clickable { brain.update { it.copy(seed = seed, dynamic = false) } }) {
                    Box(contentAlignment = Alignment.Center) {
                        if (scheme != null) Column(Modifier.size(42.dp).clip(CircleShape)) {
                            Surface(color = scheme.primary, modifier = Modifier.fillMaxWidth().weight(1f)) {}
                            Row(Modifier.fillMaxWidth().weight(1f)) {
                                Surface(color = scheme.secondaryContainer, modifier = Modifier.fillMaxSize().weight(1f)) {}
                                Surface(color = scheme.tertiaryContainer, modifier = Modifier.fillMaxSize().weight(1f)) {}
                            }
                        }
                        if (on) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(22.dp)) {
                            Icon(Icons.Outlined.Check, name, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(3.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Style", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, label) in styles) FilterChip(p.style == v, { brain.update { it.copy(style = v, dynamic = false) } }, label = { Text(label) })
        }
    }
    Toggle("Pure black", "Black background in dark mode, for OLED screens", p.amoled) { v -> brain.update { it.copy(amoled = v) } }
}

@Composable
fun WallpaperSettings(brain: Brain) {
    val scope = rememberCoroutineScope()
    val p = brain.prefs
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { runCatching { brain.setWallpaper(uri) }.onFailure { brain.notice = it.message } }
    }
    val has = p.wallpaper && brain.wallpaperFile.exists()
    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
            Text(if (has) "Change picture" else "Pick a picture")
        }
        if (has) TextButton({ brain.removeWallpaper() }) { Text("Remove") }
    }
    if (has) {
        Text("Blur: ${p.wallBlur.toInt()}", modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        Slider(p.wallBlur, { v -> brain.update { it.copy(wallBlur = v) } }, valueRange = 0f..40f, modifier = Modifier.padding(horizontal = 20.dp))
        if (Build.VERSION.SDK_INT < 31) Text("Blur needs Android 12", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp))
        val pct = (p.wallLight * 100).toInt()
        Text("Brightness: ${if (pct > 0) "+$pct" else "$pct"}%", modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        Slider(p.wallLight, { v -> brain.update { it.copy(wallLight = v) } }, valueRange = -0.85f..0.6f, modifier = Modifier.padding(horizontal = 20.dp))
    }
}

@Composable
fun ControlSettings(brain: Brain) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(Control.running) }
    val owner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) running = Control.running }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    LaunchedEffect(Unit) { while (true) { delay(1500); running = Control.running } }
    val on = brain.prefs.deviceControl
    Toggle("Control my device",
        "Lets the AI see the screen, take screenshots, tap, swipe, type and open apps through Android accessibility. Turn it off any time.",
        on && running) { v ->
        if (v) {
            brain.setDeviceControl(true)
            if (!Control.running) scope.launch {
                val viaRoot = brain.rootGranted == true && Control.enableWithRoot(context)
                if (!viaRoot) Control.openSettings(context)
            }
        } else {
            brain.setDeviceControl(false)
            scope.launch { Control.disable(context) }
        }
    }
    Text(when {
        on && running -> "On. The model has screen_read, screen_shot, screen_tap, screen_swipe, screen_type, screen_press, open_app and list_apps."
        on -> "Waiting for Android: in Accessibility, open Installed apps, pick \"AndroidCode: Control my device\" and turn it on. If it is greyed out, open AndroidCode's App info, tap the ⋮ menu and choose \"Allow restricted settings\" first."
        else -> "Off. The AI cannot see or touch the screen."
    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
    if (on && !running) Row(Modifier.padding(horizontal = 12.dp)) {
        TextButton({ Control.openSettings(context) }) { Text("Open Accessibility") }
        TextButton({
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))) }
        }) { Text("App info") }
    }
}

private val promptFiles = listOf(
    "androidcode.md" to "About the app and the phone",
    "privileged.md" to "Root and ADB permission",
    "tools.md" to "AndroidCode tools",
    "device-control.md" to "Control my device",
    "android.md" to "Shell without root",
    "root-shell.md" to "Shell as root",
)

@Composable
fun PromptsScreen(brain: Brain, back: () -> Unit) {
    var name by remember { mutableStateOf(promptFiles.first().first) }
    var text by remember(name) { mutableStateOf(brain.promptText(name)) }
    var edited by remember(name) { mutableStateOf(brain.promptEdited(name)) }
    var saved by remember { mutableStateOf(false) }
    Page("AI instructions", back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Text("These Markdown files are joined into the system instructions the model gets in every chat. Changes apply to the next message.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((f, label) in promptFiles) FilterChip(f == name, { name = f; saved = false }, label = { Text(label) })
            }
            Text(name + if (edited) " · edited" else " · default", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 24.dp))
            OutlinedTextField(text, { text = it; saved = false }, minLines = 12,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ brain.savePromptText(name, text); edited = true; saved = true }) { Text("Save") }
                TextButton({ brain.resetPromptText(name); text = brain.defaultPrompt(name); edited = false; saved = true }, enabled = edited) {
                    Text("Reset to default")
                }
                if (saved) Text("Saved", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
