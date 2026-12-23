package com.androidcode.app.adb

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.androidcode.app.shell.Root
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdbPairingService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pairing = false
    private var paired = false
    private var lastSignature: String? = null
    private var readsLeft = 0
    private var driveAttempts = 0
    private var driveDone = false
    private var wirelessOpened = false
    private var lastTarget: String? = null
    private var lastAt = 0L
    private var scrollTick = 0

    private data class PairingDialog(val code: String, val host: String?, val port: Int?)

    override fun onServiceConnected() {
        super.onServiceConnected()
        paired = false
        driveDone = false
        wirelessOpened = false
        driveAttempts = 0
        lastTarget = null
        instance = this
        handler.postDelayed(driveAgain, 800)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (pairing || paired || event == null) return
        if (!hosts(event.packageName?.toString())) return
        if (!driveDone) {
            driveAttempts = 0
            handler.removeCallbacks(driveAgain)
            handler.postDelayed(driveAgain, 350)
        }
        handler.removeCallbacks(readAgain)
        readsLeft = 15
        readAgain.run()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        stopDriving()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopDriving()
        scope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun stopDriving() {
        handler.removeCallbacksAndMessages(null)
        readsLeft = 0
    }

    fun startDrive() {
        if (!driveRequested) return
        handler.removeCallbacksAndMessages(null)
        pairing = false
        paired = false
        lastSignature = null
        driveDone = false
        wirelessOpened = false
        driveAttempts = 0
        scrollTick = 0
        handler.postDelayed(driveAgain, 800)
        handler.postDelayed(timeout, 90_000)
    }

    private val timeout = object : Runnable {
        override fun run() {
            finish("ADB pairing timed out")
        }
    }

    private val readAgain = object : Runnable {
        override fun run() {
            if (pairing || paired) return
            val dialog = readPairingDialog()
            if (dialog != null) {
                val signature = listOfNotNull(dialog.code, dialog.host, dialog.port?.toString()).joinToString(":")
                if (signature != lastSignature) {
                    lastSignature = signature
                    pair(dialog)
                }
                return
            }
            if (readsLeft-- > 0) handler.postDelayed(this, 400)
        }
    }

    private val driveAgain = object : Runnable {
        override fun run() {
            if (pairing || paired || driveDone) return
            if (readPairingDialog() != null) {
                driveDone = true
                return
            }
            val root = settingsRoot()
            if (root != null) {
                val pairRow = findText(root, PAIR_CODE_TEXTS)
                if (pairRow != null) {
                    rememberWirelessPort(root)
                    if (clickRow(pairRow, "pair")) {
                        driveDone = true
                        return
                    }
                } else {
                    val wireless = findText(root, WIRELESS_TEXTS)
                    if (wireless != null && !wirelessOpened) {
                        if (clickRow(wireless, "wireless")) wirelessOpened = true
                    } else if (wireless == null && ++scrollTick % 2 == 0) {
                        scrollForward(root)
                    }
                }
            }
            if (++driveAttempts < 20) {
                handler.postDelayed(this, 700)
            } else {
                finish("Could not open the pairing dialog. Open Wireless debugging and try again")
            }
        }
    }

    private fun rememberWirelessPort(root: AccessibilityNodeInfo) {
        val texts = mutableListOf<String>()
        collectText(root, texts)
        val port = texts.asSequence()
            .mapNotNull { HOST_PORT.find(it) }
            .mapNotNull { it.groupValues[2].toIntOrNull() }
            .firstOrNull { it in 1..65535 } ?: return
        AdbService.current?.rememberConnectPort(port)
    }

    private fun settingsRoot(): AccessibilityNodeInfo? {
        val active = runCatching { rootInActiveWindow }.getOrNull()
        if (active != null && hosts(active.packageName?.toString())) return active
        val windows = runCatching { windows }.getOrNull().orEmpty()
        for (window in windows.sortedByDescending { it?.isActive == true }) {
            val root = window?.root ?: continue
            if (hosts(root.packageName?.toString())) return root
        }
        return null
    }

    private fun readPairingDialog(): PairingDialog? {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { rootInActiveWindow }.getOrNull()
            ?.takeIf { hosts(it.packageName?.toString()) }
            ?.let { roots.add(it) }
        val windows = runCatching { windows }.getOrNull().orEmpty()
        roots += windows.mapNotNull { window ->
            val root = window?.root ?: return@mapNotNull null
            root.takeIf { hosts(it.packageName?.toString()) }
        }
        for (root in roots) {
            val texts = mutableListOf<String>()
            collectText(root, texts)
            parsePairingDialog(texts)?.let { return it }
        }
        if (roots.size > 1) {
            val texts = mutableListOf<String>()
            roots.forEach { collectText(it, texts) }
            parsePairingDialog(texts)?.let { return it }
        }
        return null
    }

    private fun parsePairingDialog(texts: List<String>): PairingDialog? {
        if (texts.none { it.contains("pairing code", true) || it.contains("pair with device", true) }) return null
        val code = texts.firstNotNullOfOrNull { pairingCode(it) } ?: return null
        val hostPort = texts.asSequence().mapNotNull { HOST_PORT.find(it) }.firstOrNull()
        return PairingDialog(code, hostPort?.groupValues?.get(1), hostPort?.groupValues?.get(2)?.toIntOrNull())
    }

    private fun pairingCode(text: String): String? {
        CODE.find(text)?.let { return it.value }
        SPACED_CODE.find(text)?.let { return it.groupValues[1] + it.groupValues[2] }
        return null
    }

    private fun collectText(node: AccessibilityNodeInfo, out: MutableList<String>) {
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectText(it, out) }
    }

    private fun findText(node: AccessibilityNodeInfo, texts: Set<String>): AccessibilityNodeInfo? {
        if (node.text?.toString() in texts && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findText(child, texts)?.let { return it }
        }
        return null
    }

    private fun clickRow(node: AccessibilityNodeInfo, target: String): Boolean {
        val now = System.currentTimeMillis()
        if (target == lastTarget && now - lastAt < 1500) return false
        if (!tapNode(node)) {
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) return false
        }
        lastTarget = target
        lastAt = now
        return true
    }

    private fun tapNode(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val tap = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tap, 0, 50))
            .build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun scrollForward(root: AccessibilityNodeInfo): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.5f
        val from = metrics.heightPixels * 0.72f
        val to = metrics.heightPixels * 0.32f
        val path = Path().apply { moveTo(x, from); lineTo(x, to) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260))
            .build()
        val swiped = runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
        if (swiped) return true
        val scrollable = findScrollable(root) ?: return false
        return runCatching { scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }.getOrDefault(false)
    }

    private fun findScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable && node.className?.toString()?.contains("RecyclerView") == true) return node
        for (i in 0 until node.childCount) {
            findScrollable(node.getChild(i) ?: continue)?.let { return it }
        }
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            findScrollable(node.getChild(i) ?: continue)?.let { return it }
        }
        return null
    }

    private fun pair(dialog: PairingDialog) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            finish("Wireless ADB pairing needs Android 11 or newer")
            return
        }
        pairing = true
        handler.removeCallbacksAndMessages(null)
        toast("Pairing ADB…")
        scope.launch {
            val service = AdbService.current
            val ok = if (service == null) {
                false
            } else {
                service.pairWithCode(dialog.code, dialog.host, dialog.port)
            }
            val message = when {
                ok -> "ADB paired and connected"
                service == null -> "Open AndroidCode and try automatic pairing again"
                else -> service.status
            }
            withContext(Dispatchers.Main) {
                if (ok) paired = true
                finish(message, ok)
            }
        }
    }

    private fun finish(message: String, success: Boolean = false) {
        driveRequested = false
        stopDriving()
        pairing = false
        driveDone = true
        toast(message)
        if (success) runCatching { disableSelf() }
    }

    private fun toast(message: String) {
        runCatching { Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show() }
    }

    private fun hosts(packageName: String?): Boolean =
        packageName?.contains("settings", true) == true

    companion object {
        @Volatile
        var instance: AdbPairingService? = null

        @Volatile
        var driveRequested = false

        private val WIRELESS_TEXTS = setOf("Wireless debugging")
        private val PAIR_CODE_TEXTS = setOf("Pair device with pairing code", "Pair new device")
        private val CODE = Regex("""(?<!\d)\d{6}(?!\d)""")
        private val SPACED_CODE = Regex("""(?<!\d)(\d{3})[ -]?(\d{3})(?!\d)""")
        private val HOST_PORT = Regex("""(\d{1,3}(?:\.\d{1,3}){3})\s*:\s*(\d{2,5})""")

        fun component(context: Context) = ComponentName(context, AdbPairingService::class.java).flattenToString()

        fun enabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.split(':').any { it.equals(component(context), true) }
        }

        fun openAccessibility(context: Context) {
            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        fun openDeveloperSettings(context: Context) {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            runCatching { context.startActivity(intent) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }

        fun drive() {
            val service = instance ?: return
            service.driveDone = false
            service.wirelessOpened = false
            service.driveAttempts = 0
            service.handler.removeCallbacks(service.driveAgain)
            service.handler.postDelayed(service.driveAgain, 800)
        }

        suspend fun enableWithRoot(context: Context): Boolean {
            val me = component(context)
            val now = Root.run("settings get secure enabled_accessibility_services").stdout.trim().takeIf { it != "null" }.orEmpty()
            val list = (now.split(':').filter { it.isNotBlank() && !it.equals(me, true) } + me).joinToString(":")
            val r = Root.run("settings put secure enabled_accessibility_services '$list'; settings put secure accessibility_enabled 1")
            return r.exitCode == 0
        }

        suspend fun startAutoPair(context: Context, rootAvailable: Boolean): Boolean {
            if (!enabled(context)) {
                if (!rootAvailable || !enableWithRoot(context)) {
                    openAccessibility(context)
                    return false
                }
                for (i in 0 until 25) {
                    if (instance != null) break
                    delay(200)
                }
            }
            driveRequested = true
            if (instance != null) {
                instance?.startDrive()
            }
            openDeveloperSettings(context)
            drive()
            return true
        }
    }
}
