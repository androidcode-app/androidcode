package com.androidcode.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidcode.app.Brain

@Composable
fun FolderChip(brain: Brain) {
    var dialog by remember { mutableStateOf(false) }
    val session = brain.session()
    val label = if (session != null) brain.folderLabel(session.directory) else brain.folderLabel(brain.folder().absolutePath)
    Surface(color = Color.Transparent, shape = RoundedCornerShape(18.dp),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable { dialog = true }) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp).widthIn(max = 130.dp))
        }
    }
    if (dialog) FolderDialog(brain) { dialog = false }
}

@Composable
fun FolderDialog(brain: Brain, close: () -> Unit) {
    val context = LocalContext.current
    val phone = brain.phone.absolutePath
    var choice by remember {
        mutableStateOf(when (brain.prefs.folder) { "" -> "app"; phone -> "phone"; else -> "own" })
    }
    var path by remember { mutableStateOf(brain.prefs.folder.takeIf { it.isNotEmpty() && it != phone } ?: "$phone/AndroidCode") }
    val tree = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val got = brain.treeToPath(uri)
            if (got != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                path = got
                choice = "own"
            } else brain.notice = "This location has no real folder path. Pick a folder on the phone storage or SD card"
        }
    }
    fun askFiles() {
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)))
        }.onFailure { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Outlined.Folder, null) },
        title = { Text("Where the agent works") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (brain.open != null) "In this folder the model reads, creates and changes files and runs commands. This chat moves to the folder you pick, and new chats use it too."
                    else "In this folder the model reads, creates and changes files and runs commands. For new chats.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for ((v, label) in listOf(
                    "app" to "App folder (reachable only through adb)",
                    "phone" to "The whole phone storage",
                    "own" to "A folder of your own",
                )) Row(Modifier.fillMaxWidth().clickable { choice = v }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(choice == v, { choice = v })
                    Text(label)
                }
                TextButton({ tree.launch(null) }) {
                    Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp))
                    Text("Pick a folder in Files", modifier = Modifier.padding(start = 8.dp))
                }
                if (choice == "own") OutlinedTextField(path, { path = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (choice != "app" && !brain.filesGranted && !brain.rootShellActive) {
                    Text("This needs the “Access all files” permission.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp))
                    TextButton(::askFiles) { Text("Allow") }
                }
            }
        },
        confirmButton = {
            TextButton({
                val folder = when (choice) { "phone" -> phone; "own" -> path; else -> "" }
                brain.update { it.copy(folder = folder) }
                if (folder.isNotEmpty() && !brain.filesGranted) askFiles()
                brain.open?.let { brain.moveSession(it, brain.folder().absolutePath) }
                close()
            }) { Text("Done") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
