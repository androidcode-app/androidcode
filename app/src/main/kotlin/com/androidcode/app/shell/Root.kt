package com.androidcode.app.shell

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

object Root {
    private val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su")

    val su: String
        get() = candidates.firstOrNull { File(it).exists() } ?: "su"

    @Volatile
    var granted: Boolean? = null
        private set

    fun present(): Boolean = candidates.any { File(it).exists() } ||
        (System.getenv("PATH") ?: "").split(':').any { File(it, "su").exists() }

    suspend fun check(): Boolean {
        val r = run("id -u", timeoutMs = 20_000)
        granted = r.exitCode == 0 && r.stdout.trim() == "0"
        return granted == true
    }

    suspend fun run(command: String, workdir: String? = null, timeoutMs: Long = 120_000): ShellResult = withContext(Dispatchers.IO) {
        val process = runCatching {
            val pb = ProcessBuilder(su, "-c", if (workdir != null) "cd '${workdir.replace("'", "'\\''")}' 2>/dev/null; $command" else command)
            pb.start()
        }.getOrElse { return@withContext ShellResult("", "", -1, "su is not available: ${it.message}") }
        process.outputStream.close()
        coroutineScope {
            val out = async(Dispatchers.IO) { process.inputStream.bufferedReader().readText() }
            val err = async(Dispatchers.IO) { process.errorStream.bufferedReader().readText() }
            val finished = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.IO) { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
            } ?: false
            if (!finished) {
                process.destroy()
                return@coroutineScope ShellResult(out.await().take(MAX), err.await().take(MAX), -1, "Timed out after ${timeoutMs / 1000}s")
            }
            ShellResult(out.await().take(MAX), err.await().take(MAX), process.exitValue())
        }
    }

    private const val MAX = 200_000
}
