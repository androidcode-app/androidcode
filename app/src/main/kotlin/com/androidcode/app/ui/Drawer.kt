package com.androidcode.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.height
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidcode.app.Brain
import com.androidcode.app.R
import com.androidcode.app.data.Session
import java.util.Calendar

@Composable
fun Logo(size: Int) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape((size * 0.3f).dp),
        modifier = Modifier.size(size.dp)) {
        Icon(painterResource(R.drawable.ic_launcher_monochrome), null, tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.wrapContentSize(unbounded = true).requiredSize((size * 1.45f).dp))
    }
}

private fun fileName(s: Session): String {
    val title = s.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60).ifEmpty { "chat" }
    return "$title.opencode.json"
}

private fun section(updated: Long): String {
    val day = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return when {
        updated >= day -> "Today"
        updated >= day - 86_400_000L -> "Yesterday"
        updated >= day - 7 * 86_400_000L -> "This week"
        else -> "Earlier"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Drawer(brain: Brain, close: () -> Unit) {
    var renaming by remember { mutableStateOf<Session?>(null) }
    var deleting by remember { mutableStateOf<Session?>(null) }
    var exporting by remember { mutableStateOf<Session?>(null) }
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val chat = exporting ?: return@rememberLauncherForActivityResult
        exporting = null
        if (uri != null) scope.launch { runCatching { brain.exportSession(chat.id, uri) }.onFailure { brain.notice = it.message } }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { brain.importSession(uri); close() }
    }
    var query by remember { mutableStateOf("") }
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.width(320.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(40)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text("AndroidCode", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val inf = brain.infinite
                Text("${com.androidcode.app.net.Infinite.label(inf.active)} · ${if (inf.working) "Connecting…" else "Connected"}",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            IconButton({ brain.screens.add("settings"); close() }) { Icon(Icons.Outlined.Settings, "Settings") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.FilledTonalButton({ brain.openSession(null); close() }, Modifier.weight(1f).height(48.dp)) {
                Icon(Icons.Outlined.Add, null, Modifier.size(20.dp))
                Text("New chat", modifier = Modifier.padding(start = 8.dp))
            }
            androidx.compose.material3.FilledTonalIconButton({ load.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                Modifier.size(48.dp)) { Icon(Icons.Outlined.FileUpload, "Import a chat") }
        }
        OutlinedTextField(query, { query = it }, singleLine = true, shape = RoundedCornerShape(28.dp),
            placeholder = { Text("Search") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))
        var found by remember { mutableStateOf<List<Pair<Session, String>>?>(null) }
        LaunchedEffect(query, brain.sessions.size) {
            found = null
            if (query.trim().length >= 2) {
                kotlinx.coroutines.delay(300)
                found = runCatching { brain.searchChats(query) }.getOrDefault(emptyList())
            }
        }
        val row: @Composable (Session, String?) -> Unit = { chat, snippet ->
            ChatRow(brain, chat, snippet, onOpen = { brain.openSession(chat.id); close() },
                onRename = { renaming = chat }, onExport = { exporting = chat; save.launch(fileName(chat)) }, onDelete = { deleting = chat })
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            if (query.trim().length >= 2) {
                val hits = found
                if (hits == null) item(key = "searching") {
                    Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                } else {
                    item(key = "found") {
                        Text("${hits.size} found in titles and messages", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp))
                    }
                    items(hits, key = { "q:" + it.first.id }) { (chat, snippet) -> row(chat, snippet.ifEmpty { null }) }
                }
            } else {
                val all = brain.sessions.sortedByDescending { it.updated }
                val pinned = brain.prefs.pinned.mapNotNull { id -> all.firstOrNull { it.id == id } }
                if (pinned.isNotEmpty()) {
                    item(key = "h:pinned") {
                        Row(Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.PushPin, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("Pinned", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    items(pinned, key = { "p:" + it.id }) { row(it, null) }
                }
                val groups = all.filter { it.id !in brain.prefs.pinned }
                    .groupBy { it.directory ?: brain.engine.workspace.absolutePath }
                    .entries.sortedByDescending { e -> e.value.maxOf { it.updated } }
                for ((dir, chats) in groups) {
                    val folded = dir in brain.prefs.collapsed
                    item(key = "f:$dir") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(14.dp)).clickable { brain.toggleFolder(dir) }
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (folded) Icons.Outlined.Folder else Icons.Outlined.FolderOpen, null, Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary)
                            Text(folderName(brain, dir), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false))
                            Text(" ${chats.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                            Icon(if (folded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null, Modifier.padding(start = 2.dp).size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            IconButton({ brain.newChatIn(dir); close() }, Modifier.size(34.dp)) {
                                Icon(Icons.Outlined.Add, "New chat in this folder", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (!folded) items(chats, key = { it.id }) { row(it, null) }
                }
                if (all.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.ChatBubbleOutline, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.outline)
                        Text("Your chats will be here", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((screen, label, icon) in listOf(
                Triple("providers", "Models", Icons.Outlined.Hub),
                Triple("network", "Network", Icons.Outlined.Public),
                Triple("tools", "Skills", Icons.Outlined.Extension),
                Triple("limits", "Limits", Icons.Outlined.DataUsage),
            )) Column(
                Modifier.clip(RoundedCornerShape(16.dp)).clickable { brain.screens.add(screen); close() }.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(44.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                }
                Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }

    renaming?.let { chat ->
        var title by remember(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Chat name") },
            text = { OutlinedTextField(title, { title = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ brain.rename(chat, title); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete the chat?") },
            text = { Text(chat.title) },
            confirmButton = { TextButton({ brain.delete(chat); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

private fun folderName(brain: Brain, dir: String): String {
    if (dir == brain.engine.workspace.absolutePath) return "App folder"
    val phone = brain.phone.absolutePath
    if (dir == phone) return "Phone storage"
    return dir.trimEnd('/').substringAfterLast('/').ifEmpty { dir }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    brain: Brain,
    chat: Session,
    snippet: String?,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val selected = chat.id == brain.open
    val pinned = chat.id in brain.prefs.pinned
    Box {
        Surface(
            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).combinedClickable(onClick = onOpen, onLongClick = { menu = true }),
        ) {
            Row(Modifier.padding(start = 34.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(chat.title.ifEmpty { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    if (snippet != null) Text(snippet, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (brain.busy[chat.id] == true) Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape, modifier = Modifier.size(8.dp)) {}
                Box {
                    IconButton({ menu = true }, Modifier.size(34.dp)) {
                        Icon(Icons.Outlined.MoreVert, "More", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(if (pinned) "Unpin" else "Pin") },
                            leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                            onClick = { menu = false; brain.togglePin(chat.id) })
                        DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                            onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("Export to a file") }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
                            onClick = { menu = false; onExport() })
                        DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}
