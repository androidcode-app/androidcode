package com.androidcode.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Build
import android.util.Size
import android.webkit.MimeTypeMap
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.androidcode.app.Brain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

fun mimeOf(path: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(path).extension.lowercase()) ?: when {
        sniffImage(path) -> "image/*"
        else -> "application/octet-stream"
    }

private fun sniffImage(path: String): Boolean = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    o.outWidth > 0
}.getOrDefault(false)

fun kindOf(path: String): String {
    val m = mimeOf(path)
    return when {
        m.startsWith("image/") -> "image"
        m.startsWith("video/") -> "video"
        m.startsWith("audio/") -> "audio"
        else -> "file"
    }
}

fun sizeLabel(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

@Composable
private fun rememberPreview(path: String, side: Int): ImageBitmap? {
    val bmp by produceState<ImageBitmap?>(null, path, side) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (kindOf(path)) {
                    "video" -> (if (Build.VERSION.SDK_INT >= 29) ThumbnailUtils.createVideoThumbnail(File(path), Size(side * 3, side * 3), null)
                        else @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(path, android.provider.MediaStore.Images.Thumbnails.MINI_KIND))
                        ?.asImageBitmap()
                    "image" -> {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(path, bounds)
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side * 3) sample *= 2
                        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
    return bmp
}

@Composable
fun Attachment(brain: Brain, path: String, side: Int = 140, onOpen: (String) -> Unit) {
    val kind = remember(path) { kindOf(path) }
    if (kind == "image" || kind == "video") {
        val preview = rememberPreview(path, side)
        Box(Modifier.size(side.dp).clip(RoundedCornerShape(16.dp)).clickable { onOpen(path) }) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxSize()) {}
            preview?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            if (kind == "video") Surface(color = Color.Black.copy(alpha = 0.55f), shape = CircleShape,
                modifier = Modifier.align(Alignment.Center).size(40.dp)) {
                Icon(Icons.Outlined.PlayArrow, "Play", tint = Color.White, modifier = Modifier.padding(8.dp))
            }
            DownloadBadge(brain, path, Modifier.align(Alignment.TopEnd))
        }
    } else FileCard(brain, path, onOpen)
}

@Composable
private fun DownloadBadge(brain: Brain, path: String, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    Surface(color = Color.Black.copy(alpha = 0.5f), shape = CircleShape,
        modifier = modifier.padding(5.dp).size(30.dp).clip(CircleShape).clickable {
            scope.launch { brain.notice = runCatching { "Saved to " + brain.saveToDownloads(path) }.getOrElse { it.message } }
        }) {
        Icon(Icons.Outlined.Download, "Download", tint = Color.White, modifier = Modifier.padding(6.dp))
    }
}

@Composable
fun FileCard(brain: Brain, path: String, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val file = File(path)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).clickable { onOpen(path) }) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(file.extension.uppercase().take(4).ifEmpty { "FILE" }, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Column(Modifier.padding(horizontal = 10.dp).weight(1f, fill = false)) {
                Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (file.exists()) sizeLabel(file.length()) else "missing", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ scope.launch { brain.notice = runCatching { "Saved to " + brain.saveToDownloads(path) }.getOrElse { it.message } } }) {
                Icon(Icons.Outlined.Download, "Download")
            }
        }
    }
}

fun openExternally(brain: Brain, context: android.content.Context, path: String) {
    runCatching {
        val uri = brain.shareUri(path)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(path))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { brain.notice = "No app can open this file" }
}

fun share(brain: Brain, context: android.content.Context, path: String) {
    runCatching {
        val uri = brain.shareUri(path)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mimeOf(path)).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { brain.notice = it.message }
}

@Composable
fun MediaViewer(brain: Brain, path: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = remember(path) { kindOf(path) }
    if (kind != "image" && kind != "video") {
        openExternally(brain, context, path)
        close()
        return
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (kind == "image") ZoomImage(path) else AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        setVideoPath(path)
                        val mc = MediaController(c)
                        mc.setAnchorView(this)
                        setMediaController(mc)
                        setOnPreparedListener { it.isLooping = false; start() }
                    }
                },
                modifier = Modifier.fillMaxSize().align(Alignment.Center),
            )
            Row(Modifier.fillMaxWidth().statusBarsPadding().background(Color.Black.copy(alpha = 0.35f)).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
                Text(File(path).name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton({ share(brain, context, path) }) { Icon(Icons.Outlined.Share, "Share", tint = Color.White) }
                IconButton({ openExternally(brain, context, path) }) { Icon(Icons.Outlined.OpenInNew, "Open with", tint = Color.White) }
                IconButton({ scope.launch { brain.notice = runCatching { "Saved to " + brain.saveToDownloads(path) }.getOrElse { it.message } } }) {
                    Icon(Icons.Outlined.Download, "Download", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun ZoomImage(path: String) {
    val bmp by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) sample *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })?.asImageBitmap()
            }.getOrNull()
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (scale > 1.05f) { scale = 1f; offset = Offset.Zero }
                    else { scale = 2.5f; offset = (Offset(size.width / 2f, size.height / 2f) - tap) * 1.5f }
                })
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    offset = if (scale <= 1f) Offset.Zero else offset + pan
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().navigationBarsPadding()
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
        }
    }
}
