package com.androidcode.app.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.androidcode.app.shell.Root
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ControlService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        Overlay.hideNow()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: ControlService? = null
    }
}

class Shot(
    val jpegBase64: String,
    val width: Int,
    val height: Int,
    val scale: Float,
    val path: String,
    val left: Int = 0,
    val top: Int = 0,
    val regionWidth: Int = width,
    val regionHeight: Int = height,
    val dark: Boolean = false,
)

object Control {
    val running get() = ControlService.instance != null

    private fun service(): ControlService = ControlService.instance
        ?: error("Control my device is off. Ask the person to turn it on in AndroidCode > Settings > Control my device")

    fun component(context: Context) = ComponentName(context, ControlService::class.java).flattenToString()

    fun enabledInSettings(context: Context): Boolean {
        val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return list.split(':').any { it.equals(component(context), true) }
    }

    fun openSettings(context: Context) {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun enableWithRoot(context: Context): Boolean {
        val me = component(context)
        val now = Root.run("settings get secure enabled_accessibility_services").stdout.trim().takeIf { it != "null" }.orEmpty()
        val list = (now.split(':').filter { it.isNotBlank() && !it.equals(me, true) } + me).joinToString(":")
        val r = Root.run("settings put secure enabled_accessibility_services '$list'; settings put secure accessibility_enabled 1")
        return r.exitCode == 0
    }

    suspend fun disable(context: Context) {
        ControlService.instance?.disableSelf()
        if (Root.granted == true) {
            val me = component(context)
            val now = Root.run("settings get secure enabled_accessibility_services").stdout.trim().takeIf { it != "null" }.orEmpty()
            val list = now.split(':').filter { it.isNotBlank() && !it.equals(me, true) }.joinToString(":")
            Root.run("settings put secure enabled_accessibility_services '$list'")
        }
    }

    private suspend fun capture(s: ControlService): Bitmap {
        var last: Exception? = null
        repeat(4) { attempt ->
            val got = CompletableDeferred<Bitmap>()
            withContext(Dispatchers.Main) {
                s.takeScreenshot(Display.DEFAULT_DISPLAY, s.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            if (soft == null) got.completeExceptionally(IllegalStateException("empty screenshot"))
                            else got.complete(soft)
                        } catch (e: Exception) {
                            got.completeExceptionally(e)
                        } finally {
                            runCatching { result.hardwareBuffer.close() }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        got.completeExceptionally(IllegalStateException(when (errorCode) {
                            3 -> "screenshots were taken too fast"
                            2 -> "no accessibility access"
                            4 -> "invalid display"
                            else -> "screenshot failed ($errorCode)"
                        }))
                    }
                })
            }
            val bmp = runCatching { withTimeoutOrNull(8_000) { got.await() } ?: error("screenshot timed out") }
            bmp.getOrNull()?.let { return it }
            last = bmp.exceptionOrNull() as? Exception
            delay(450L * (attempt + 1))
        }
        throw last ?: IllegalStateException("screenshot failed")
    }

    private fun toSrgb(src: Bitmap): Bitmap {
        val srgb = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        if (src.colorSpace == null || src.colorSpace == srgb) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888, true, srgb)
        android.graphics.Canvas(out).drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun drawGrid(b: Bitmap, left: Int, top: Int, scale: Float) {
        val c = android.graphics.Canvas(b)
        val step = if (maxOf(b.width, b.height) / scale > 1600) 200 else 100
        val line = android.graphics.Paint().apply { color = 0x66FF3D00; strokeWidth = 1f }
        val text = android.graphics.Paint().apply {
            color = 0xFFFFFFFF.toInt(); textSize = 18f; isAntiAlias = true
            setShadowLayer(3f, 0f, 0f, 0xFF000000.toInt())
        }
        var x = ((left + step - 1) / step) * step
        while ((x - left) * scale < b.width) {
            val px = (x - left) * scale
            c.drawLine(px, 0f, px, b.height.toFloat(), line)
            c.drawText(x.toString(), px + 3, 20f, text)
            x += step
        }
        var y = ((top + step - 1) / step) * step
        while ((y - top) * scale < b.height) {
            val py = (y - top) * scale
            c.drawLine(0f, py, b.width.toFloat(), py, line)
            c.drawText(y.toString(), 3f, py - 3, text)
            y += step
        }
    }

    private fun mostlyBlack(b: Bitmap): Boolean {
        var dark = 0
        var total = 0
        val stepX = maxOf(1, b.width / 24)
        val stepY = maxOf(1, b.height / 48)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                if ((p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF) < 24) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && dark * 100 / total > 97
    }

    suspend fun screenshot(dir: File, maxSide: Int = 1280, region: Rect? = null, grid: Boolean = false): Shot {
        val s = service()
        if (Build.VERSION.SDK_INT < 30) error("Screenshots need Android 11 or newer")
        val raw = Overlay.hidden { capture(s) }
        return withContext(Dispatchers.Default) {
            val full = toSrgb(raw)
            val area = region?.let {
                Rect(it.left.coerceIn(0, full.width - 1), it.top.coerceIn(0, full.height - 1),
                    it.right.coerceIn(1, full.width), it.bottom.coerceIn(1, full.height))
            }?.takeIf { it.width() > 4 && it.height() > 4 } ?: Rect(0, 0, full.width, full.height)
            val cut = if (area.width() == full.width && area.height() == full.height) full
                else Bitmap.createBitmap(full, area.left, area.top, area.width(), area.height())
            val scale = minOf(1f, maxSide.toFloat() / maxOf(cut.width, cut.height))
            val sized = if (scale < 1f) Bitmap.createScaledBitmap(cut, maxOf(1, (cut.width * scale).toInt()), maxOf(1, (cut.height * scale).toInt()), true)
                else cut.copy(Bitmap.Config.ARGB_8888, true)
            val shown = if (sized.isMutable) sized else sized.copy(Bitmap.Config.ARGB_8888, true)
            val dark = mostlyBlack(shown)
            if (grid) drawGrid(shown, area.left, area.top, scale)
            val out = ByteArrayOutputStream()
            shown.compress(Bitmap.CompressFormat.JPEG, 88, out)
            val bytes = out.toByteArray()
            dir.mkdirs()
            val file = File(dir, "screen-${System.currentTimeMillis()}.jpg")
            val tmp = File(dir, file.name + ".part")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
            dir.listFiles()?.filter { it.name.startsWith("screen-") }?.sortedByDescending { it.lastModified() }?.drop(300)?.forEach { it.delete() }
            Shot(Base64.encodeToString(bytes, Base64.NO_WRAP), full.width, full.height, scale, file.absolutePath,
                area.left, area.top, area.width(), area.height(), dark)
        }
    }

    private fun roots(): List<AccessibilityNodeInfo> {
        val s = service()
        val list = s.windows.filter { it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.mapNotNull { it.root }
        return list.ifEmpty { listOfNotNull(s.rootInActiveWindow) }
    }

    fun dump(limit: Int = 400): String {
        val sb = StringBuilder()
        var n = 0
        val r = Rect()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (n >= limit) return
            val text = node.text?.toString()?.replace('\n', ' ')?.take(80)
            val desc = node.contentDescription?.toString()?.replace('\n', ' ')?.take(80)
            val id = node.viewIdResourceName?.substringAfter(":id/")
            val useful = !text.isNullOrBlank() || !desc.isNullOrBlank() || node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
            if (useful && node.isVisibleToUser) {
                node.getBoundsInScreen(r)
                n++
                sb.append("  ".repeat(minOf(depth, 8)))
                sb.append(node.className?.toString()?.substringAfterLast('.') ?: "View")
                if (!text.isNullOrBlank()) sb.append(" \"").append(text).append('"')
                if (!desc.isNullOrBlank() && desc != text) sb.append(" desc=\"").append(desc).append('"')
                if (id != null) sb.append(" id=").append(id)
                val flags = listOfNotNull(
                    "click".takeIf { node.isClickable }, "long".takeIf { node.isLongClickable },
                    "edit".takeIf { node.isEditable }, "scroll".takeIf { node.isScrollable },
                    (if (node.isChecked) "checked" else "unchecked").takeIf { node.isCheckable },
                    "focused".takeIf { node.isFocused }, "disabled".takeIf { !node.isEnabled },
                )
                if (flags.isNotEmpty()) sb.append(" [").append(flags.joinToString(",")).append(']')
                sb.append(" center=(").append(r.centerX()).append(',').append(r.centerY()).append(')')
                sb.append(" bounds=[").append(r.left).append(',').append(r.top).append(',').append(r.right).append(',').append(r.bottom).append("]\n")
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + if (useful) 1 else 0) }
        }
        for (root in roots()) {
            sb.append("window ").append(root.packageName ?: "?").append('\n')
            walk(root, 1)
        }
        if (n >= limit) sb.append("(cut at $limit elements)\n")
        return sb.toString()
    }

    private suspend fun gesture(path: Path, duration: Long): Boolean {
        val s = service()
        val done = CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration.coerceIn(1, 60_000))).build()
        withContext(Dispatchers.Main) {
            val ok = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
            }, null)
            if (!ok) done.complete(false)
        }
        return withTimeoutOrNull(duration + 5000) { done.await() } ?: false
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        Overlay.tap(x, y)
        return Overlay.passThrough { gesture(Path().apply { moveTo(x, y) }, 50) }
    }

    suspend fun longPress(x: Float, y: Float, ms: Long = 800): Boolean {
        Overlay.tap(x, y)
        return Overlay.passThrough { gesture(Path().apply { moveTo(x, y) }, ms) }
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 350): Boolean {
        Overlay.swipe(x1, y1, x2, y2)
        return Overlay.passThrough { gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, ms) }
    }

    private fun find(text: String): AccessibilityNodeInfo? {
        val want = text.lowercase()
        var best: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo) {
            if (best != null) return
            val t = node.text?.toString()?.lowercase()
            val d = node.contentDescription?.toString()?.lowercase()
            val id = node.viewIdResourceName?.substringAfter(":id/")?.lowercase()
            if (node.isVisibleToUser && (t == want || d == want || id == want)) { best = node; return }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it) }
        }
        for (root in roots()) walk(root)
        if (best == null) for (root in roots()) {
            val found = root.findAccessibilityNodeInfosByText(text).firstOrNull { it.isVisibleToUser }
            if (found != null) return found
        }
        return best
    }

    suspend fun clickText(text: String, long: Boolean = false): String {
        val node = find(text) ?: error("Nothing on screen matches \"$text\"")
        var target: AccessibilityNodeInfo? = node
        while (target != null && !(if (long) target.isLongClickable else target.isClickable)) target = target.parent
        Rect().also { node.getBoundsInScreen(it); Overlay.tap(it.exactCenterX(), it.exactCenterY()) }
        if (target != null && target.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)) {
            return "Clicked \"$text\""
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        val ok = if (long) longPress(r.exactCenterX(), r.exactCenterY()) else tap(r.exactCenterX(), r.exactCenterY())
        return if (ok) "Tapped \"$text\" at (${r.centerX()},${r.centerY()})" else "Could not tap \"$text\""
    }

    suspend fun type(text: String, append: Boolean): String {
        service()
        var field: AccessibilityNodeInfo? = null
        for (root in roots()) {
            field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (field != null) break
        }
        if (field == null || !field.isEditable) error("No text field is focused. Tap a text field first")
        val value = if (append) (field.text?.toString().orEmpty() + text) else text
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) error("The focused field did not accept text")
        return "Typed into the focused field"
    }

    fun press(key: String): String {
        val s = service()
        val action = when (key.lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN else error("needs Android 9")
            "split_screen" -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "enter" -> if (Build.VERSION.SDK_INT >= 30) {
                for (root in roots()) {
                    val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
                    if (f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return "Pressed enter"
                }
                error("No focused field to press enter in")
            } else error("needs Android 11")
            else -> error("Unknown key $key")
        }
        return if (s.performGlobalAction(action)) "Pressed $key" else "The system refused $key"
    }

    suspend fun scroll(direction: String): String {
        val s = service()
        val m = s.resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        val ok = when (direction.lowercase()) {
            "down" -> swipe(w / 2, h * 0.72f, w / 2, h * 0.28f, 400)
            "up" -> swipe(w / 2, h * 0.28f, w / 2, h * 0.72f, 400)
            "left" -> swipe(w * 0.8f, h / 2, w * 0.2f, h / 2, 300)
            "right" -> swipe(w * 0.2f, h / 2, w * 0.8f, h / 2, 300)
            else -> error("direction is up, down, left or right")
        }
        return if (ok) "Scrolled $direction" else "Scroll was cancelled"
    }

    fun openApp(context: Context, pkg: String): String {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(pkg) ?: run {
            val q = pkg.lowercase()
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val hit = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
                ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
                ?: error("No app named or packaged \"$pkg\"")
            pm.getLaunchIntentForPackage(hit.activityInfo.packageName)
        } ?: error("That app has no launcher screen")
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened ${intent.component?.packageName ?: pkg}"
    }

    fun apps(context: Context): String {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() + " = " + it.activityInfo.packageName }.distinct().sorted().joinToString("\n")
    }

    fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
    }

    suspend fun settle(ms: Long = 600) = delay(ms)
}
