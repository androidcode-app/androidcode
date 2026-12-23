package com.androidcode.app.data

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

class StorageItem(val key: String, val title: String, val note: String, val bytes: Long, val clearable: Boolean, val warning: String? = null)

object Storage {
    private const val MAX_AGE = 14L * 24 * 60 * 60 * 1000

    fun screens(context: Context) = File(context.cacheDir, "screens")
    private fun oldScreens(context: Context) = File(context.filesDir, "screens")
    private fun attachments(context: Context) = File(context.cacheDir, "attachments")

    fun size(f: File): Long {
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0
        if (Files.isSymbolicLink(f.toPath())) return 0
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { size(it) } ?: 0
    }

    private fun wipe(f: File) {
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(f.toPath()) || f.isFile) { f.delete(); return }
        f.listFiles()?.forEach { wipe(it) }
        f.delete()
    }

    private fun clearInside(f: File) {
        f.listFiles()?.forEach { wipe(it) }
    }

    fun items(context: Context): List<StorageItem> {
        val cache = context.cacheDir
        val screens = size(screens(context)) + size(oldScreens(context))
        val attach = size(attachments(context))
        val otherCache = (size(cache) - size(screens(context)) - attach).coerceAtLeast(0)
        val files = context.filesDir
        val logs = listOf(File(files, "opencode.log"), File(files, "home/claude-usage.log")).sumOf { size(it) }
        return listOf(
            StorageItem("screens", "Screenshots", "What the AI captured while controlling the phone", screens, true,
                "They disappear from old chats."),
            StorageItem("attachments", "Chat image cache", "Copies of images shown in chats, made again when needed", attach, true),
            StorageItem("temp", "Temporary files", "Downloads in progress and leftovers from commands", otherCache, true),
            StorageItem("media", "Files you sent", "Pictures, videos and files attached to your messages", size(File(files, "media")), true,
                "They disappear from old chats. The messages stay."),
            StorageItem("logs", "Logs", "opencode's own log", logs, true),
            StorageItem("wallpaper", "Chat background", "The picture behind your chats", size(File(files, "wallpaper.jpg")), true),
            StorageItem("engine", "opencode engine", "Needed to run the AI. Remove it in opencode engine settings", size(File(files, "engine")), false),
            StorageItem("claude", "Claude Code", "Only when you connected Claude", size(File(files, "claude")), false),
            StorageItem("data", "Chats and settings", "opencode's database, providers and keys", size(File(files, "home")) - logs.coerceAtMost(size(File(files, "home"))), false),
        )
    }

    fun total(context: Context): Long = size(context.filesDir) + size(context.cacheDir)

    fun clear(context: Context, key: String, keepTmp: Boolean = true) {
        when (key) {
            "screens" -> { clearInside(screens(context)); wipe(oldScreens(context)) }
            "attachments" -> clearInside(attachments(context))
            "temp" -> context.cacheDir.listFiles()?.filter { it.name != "screens" && it.name != "attachments" }?.forEach { f ->
                if (f.name == "tmp") { if (!keepTmp) clearInside(f) } else wipe(f)
            }
            "media" -> clearInside(File(context.filesDir, "media"))
            "logs" -> listOf(File(context.filesDir, "opencode.log"), File(context.filesDir, "home/claude-usage.log")).forEach { if (it.exists()) it.writeText("") }
            "wallpaper" -> File(context.filesDir, "wallpaper.jpg").delete()
            "cache" -> {
                clearInside(screens(context))
                wipe(oldScreens(context))
                clearInside(attachments(context))
                context.cacheDir.listFiles()?.filter { it.name != "screens" && it.name != "attachments" }?.forEach { f ->
                    if (f.name == "tmp") { if (!keepTmp) clearInside(f) } else wipe(f)
                }
            }
        }
    }

    fun tidy(context: Context) {
        val now = System.currentTimeMillis()
        for (dir in listOf(screens(context), attachments(context), oldScreens(context))) {
            dir.walkBottomUp().forEach { f ->
                if (f != dir && f.isFile && now - f.lastModified() > MAX_AGE) f.delete()
                if (f != dir && f.isDirectory && f.listFiles().isNullOrEmpty()) f.delete()
            }
        }
    }

    fun label(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}
