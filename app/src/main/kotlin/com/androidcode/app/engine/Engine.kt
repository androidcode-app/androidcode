package com.androidcode.app.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.Base64

class Engine(private val context: Context) {
    private var process: Process? = null
    var port = 0
        private set
    val password: String = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    var externalUrl: String? = null
    var externalPassword: String? = null

    val external get() = !externalUrl.isNullOrBlank()
    val base: String get() = externalUrl?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: "http://127.0.0.1:$port"

    val home get() = File(context.filesDir, "home")
    val workspace get() = File(context.filesDir, "workspace")
    val config get() = File(home, ".config/opencode")
    val log get() = File(context.filesDir, "opencode.log")
    val resolv get() = File(home, "resolv.conf")

    val running get() = if (external) true else process?.isAlive == true
    private val tmp get() = File(context.cacheDir, "tmp")
    val libs: String get() = context.applicationInfo.nativeLibraryDir

    var extraEnv: () -> Map<String, String> = { emptyMap() }
    var beforeStart: () -> Unit = {}

    fun baseEnv(): Map<String, String> = mapOf(
        "HOME" to home.absolutePath,
        "XDG_CONFIG_HOME" to File(home, ".config").absolutePath,
        "XDG_DATA_HOME" to File(home, ".local/share").absolutePath,
        "XDG_STATE_HOME" to File(home, ".local/state").absolutePath,
        "XDG_CACHE_HOME" to File(home, ".cache").absolutePath,
        "TMPDIR" to tmp.absolutePath,
        "SHELL" to "/system/bin/sh",
        "PATH" to (System.getenv("PATH") ?: "/system/bin"),
        "AC_LDMUSL" to "$libs/libldmusl.so",
        "AC_LIBPATH" to Installer.libDir(context).absolutePath,
        "AC_RESOLV" to resolv.absolutePath,
    )

    suspend fun start(): Unit = withContext(Dispatchers.IO) {
        if (external) {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                if (ping()) return@withContext
                delay(500)
            }
            error("The external opencode server at $base does not answer")
        }
        if (process?.isAlive == true) return@withContext
        val bin = Installer.binary(context)
        if (!bin.exists()) error("The opencode engine is not installed yet")
        Installer.linkLibs(context)
        port = ServerSocket(0).use { it.localPort }
        for (d in listOf(home, workspace, tmp, config)) d.mkdirs()
        beforeStart()
        val pb = ProcessBuilder("$libs/libopencode.so", "serve", "--hostname", "127.0.0.1", "--port", port.toString())
            .directory(workspace)
            .redirectErrorStream(true)
            .redirectOutput(log)
        pb.environment().putAll(baseEnv() + extraEnv() + mapOf("OPENCODE_PASSWORD" to password, "AC_OPENCODE_BIN" to bin.absolutePath))
        process = pb.start()
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            if (process?.isAlive != true) error("opencode stopped: " + log.readText().takeLast(1500))
            if (ping()) return@withContext
            delay(250)
        }
        error("opencode did not start in time: " + log.readText().takeLast(1500))
    }

    private fun ping(): Boolean = runCatching {
        val c = URL("$base/api/info").openConnection() as HttpURLConnection
        c.connectTimeout = 1000
        c.readTimeout = 3000
        c.setRequestProperty("Authorization", auth())
        try { c.responseCode == 200 } finally { c.disconnect() }
    }.getOrDefault(false)

    fun auth(): String {
        val pass = if (external) externalPassword.orEmpty() else password
        return "Basic " + Base64.getEncoder().encodeToString("opencode:$pass".toByteArray())
    }

    fun stop() {
        process?.destroy()
        process = null
    }
}
