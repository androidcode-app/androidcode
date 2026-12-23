package com.androidcode.app.shell

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ShellResult(val stdout: String, val stderr: String, val exitCode: Int, val error: String? = null) {
    fun text(): String = buildString {
        if (error != null) append("error: ").append(error).append('\n')
        if (stdout.isNotEmpty()) append(stdout.trimEnd()).append('\n')
        if (stderr.isNotEmpty()) append("[stderr]\n").append(stderr.trimEnd()).append('\n')
        append("[exit ").append(exitCode).append(']')
    }
}

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, -1)
        val bundle = if (Build.VERSION.SDK_INT >= 33) intent.getBundleExtra("result")
            else @Suppress("DEPRECATION") intent.getBundleExtra("result")
        Termux.deliver(id, bundle)
    }

    companion object {
        const val EXTRA_ID = "com.androidcode.app.TERMUX_ID"
    }
}

class Termux(private val context: Context) {
    val installed: Boolean
        get() = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    val permitted: Boolean
        get() = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    val home = "/data/data/com.termux/files/home"
    val prefix = "/data/data/com.termux/files/usr"

    fun open() {
        context.packageManager.getLaunchIntentForPackage(PACKAGE)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    suspend fun run(command: String, workdir: String? = null, timeoutMs: Long = 120_000): ShellResult {
        if (!installed) return ShellResult("", "", -1, "Termux is not installed")
        if (!permitted) return ShellResult("", "", -1, "AndroidCode has no RUN_COMMAND permission for Termux. Grant it in Android settings > Apps > AndroidCode > Permissions > Additional permissions")
        val id = counter.incrementAndGet()
        val wait = CompletableDeferred<Bundle?>()
        pending[id] = wait
        val result = Intent(context, TermuxResultReceiver::class.java).putExtra(TermuxResultReceiver.EXTRA_ID, id)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(context, id, result, flags)
        val intent = Intent("com.termux.RUN_COMMAND")
            .setComponent(ComponentName(PACKAGE, "com.termux.app.RunCommandService"))
            .putExtra("com.termux.RUN_COMMAND_PATH", "$prefix/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir ?: home)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        return try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            val bundle = withTimeoutOrNull(timeoutMs) { wait.await() }
                ?: return ShellResult("", "", -1, "Timed out after ${timeoutMs / 1000}s. Is allow-external-apps = true set in ~/.termux/termux.properties?")
            val err = bundle.getInt("err", -1)
            val errmsg = bundle.getString("errmsg")
            ShellResult(
                stdout = bundle.getString("stdout").orEmpty(),
                stderr = bundle.getString("stderr").orEmpty(),
                exitCode = bundle.getInt("exitCode", if (err > 0 && err != -1) err else 0),
                error = errmsg?.takeIf { it.isNotBlank() && err != -1 },
            )
        } catch (e: Exception) {
            ShellResult("", "", -1, e.message ?: e.toString())
        } finally {
            pending.remove(id)
        }
    }

    fun openInTerminal(command: String, workdir: String? = null) {
        val intent = Intent("com.termux.RUN_COMMAND")
            .setComponent(ComponentName(PACKAGE, "com.termux.app.RunCommandService"))
            .putExtra("com.termux.RUN_COMMAND_PATH", "$prefix/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir ?: home)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        runCatching { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent) }
    }

    companion object {
        const val PACKAGE = "com.termux"
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val SETUP = "mkdir -p ~/.termux && grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null && sed -i 's/^allow-external-apps.*/allow-external-apps = true/' ~/.termux/termux.properties || echo 'allow-external-apps = true' >> ~/.termux/termux.properties; termux-reload-settings"
        private val counter = AtomicInteger(1000)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<Bundle?>>()

        fun deliver(id: Int, bundle: Bundle?) {
            pending[id]?.complete(bundle ?: Bundle())
        }
    }
}
