package com.androidcode.app.shell

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

object ShizukuShell {
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST = 4231
    private const val MAX = 200_000

    var state by mutableStateOf("unknown")
        private set

    private var listening = false

    private val received = Shizuku.OnBinderReceivedListener { refresh(null) }
    private val dead = Shizuku.OnBinderDeadListener { state = "stopped" }
    private val result = Shizuku.OnRequestPermissionResultListener { code, granted ->
        if (code == REQUEST) state = if (granted == PackageManager.PERMISSION_GRANTED) "granted" else "denied"
    }

    fun listen() {
        if (listening) return
        listening = true
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(result)
    }

    fun installed(context: Context) =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    fun refresh(context: Context?): String {
        state = when {
            context != null && !installed(context) && !Shizuku.pingBinder() -> "missing"
            !Shizuku.pingBinder() -> "stopped"
            Shizuku.isPreV11() -> "old"
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "granted"
            Shizuku.shouldShowRequestPermissionRationale() -> "denied"
            else -> "ask"
        }
        return state
    }

    val ready get() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun request() {
        runCatching { if (Shizuku.pingBinder()) Shizuku.requestPermission(REQUEST) }
    }

    fun open(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(PACKAGE)
        val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun uid(): Int = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    private fun spawn(command: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
    }

    suspend fun run(command: String, workdir: String? = null, timeoutMs: Long = 120_000): ShellResult = withContext(Dispatchers.IO) {
        if (!Shizuku.pingBinder()) return@withContext ShellResult("", "", -1, "Shizuku is not running. Open Shizuku and start it")
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
            return@withContext ShellResult("", "", -1, "AndroidCode has no Shizuku permission. Grant it in AndroidCode > Settings > Termux, root and ADB")
        val full = if (workdir.isNullOrBlank()) command else "cd '${workdir.replace("'", "'\\''")}' 2>/dev/null; $command"
        val process = runCatching { spawn(full) }.getOrElse {
            return@withContext ShellResult("", "", -1, "Shizuku could not start the command: ${it.cause?.message ?: it.message}")
        }
        runCatching { process.outputStream.close() }
        coroutineScope {
            val out = async(Dispatchers.IO) { process.inputStream.bufferedReader().readText() }
            val err = async(Dispatchers.IO) { process.errorStream.bufferedReader().readText() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroy()
                return@coroutineScope ShellResult(out.await().take(MAX), err.await().take(MAX), -1, "Timed out after ${timeoutMs / 1000}s")
            }
            ShellResult(out.await().take(MAX), err.await().take(MAX), process.exitValue())
        }
    }
}
