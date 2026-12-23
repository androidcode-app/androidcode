package com.androidcode.app.engine

import android.content.Context
import android.net.ConnectivityManager
import com.androidcode.app.data.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.zip.GZIPInputStream

class ClaudeCode(private val context: Context, private val engine: Engine) {
    private val dir get() = File(context.filesDir, "claude")
    val bin get() = File(dir, "claude")
    private val versionFile get() = File(dir, "version")
    val resolv get() = engine.resolv
    private val libs get() = context.applicationInfo.nativeLibraryDir

    val installed get() = bin.exists() && versionFile.exists()
    val version get() = versionFile.takeIf { it.exists() }?.readText()?.trim()

    fun env(): Map<String, String> = mapOf(
        "OPENCODE_CLAUDE_PATH" to "$libs/libclaude.so",
                "AC_CLAUDE_BIN" to bin.absolutePath,
        
        "BROWSER" to "/system/bin/true",
        "DISABLE_AUTOUPDATER" to "1",
    )

    fun writeResolv() {
        engine.home.mkdirs()
        resolv.writeText(dns())
    }

    fun dns(): String {
        val servers = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty()
                .sortedBy { if (it is Inet4Address) 0 else 1 }
                .mapNotNull { it.hostAddress?.substringBefore('%') }
        }.getOrDefault(emptyList())
        return (servers + listOf("1.1.1.1", "8.8.8.8")).distinct().take(3).joinToString("") { "nameserver $it\n" }
    }

    suspend fun latest(): Pair<String, String> = withContext(Dispatchers.IO) {
        val o = JSONObject(fetch("$REGISTRY/latest").use { it.bufferedReader().readText() })
        o.getString("version") to (o.optJSONObject("dist")?.str("tarball") ?: error("npm: no tarball"))
    }

    suspend fun install(progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val (version, tarball) = latest()
        dir.mkdirs()
        val part = File(dir, "claude.part")
        val c = URL(tarball).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "AndroidCode")
        try {
            if (c.responseCode != 200) error("npm: HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            var done = 0L
            val counted = object : InputStream() {
                val inner = c.inputStream
                override fun read(): Int = inner.read().also { if (it >= 0) progress(++done, total) }
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    inner.read(b, off, len).also { if (it > 0) { done += it; progress(done, total) } }
            }
            if (!Tar.extract(GZIPInputStream(counted.buffered(1 shl 16)), "package/claude", part)) error("npm: no claude in the package")
        } finally {
            c.disconnect()
        }
        part.setExecutable(true)
        if (!part.renameTo(bin)) error("can't place $bin")
        versionFile.writeText(version)
    }

    fun remove() {
        dir.deleteRecursively()
    }

    fun login(): Process {
        writeResolv()
        val pb = ProcessBuilder("$libs/libclaude.so", "auth", "login", "--claudeai")
            .directory(engine.workspace)
            .redirectErrorStream(true)
        pb.environment().putAll(engine.baseEnv() + env())
        return pb.start()
    }

    suspend fun run(vararg args: String): String = withContext(Dispatchers.IO) {
        writeResolv()
        val pb = ProcessBuilder(listOf("$libs/libclaude.so") + args).directory(engine.workspace).redirectErrorStream(true)
        pb.environment().putAll(engine.baseEnv() + env())
        val p = pb.start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.trim()
    }

    suspend fun usage(): JSONObject? = withContext(Dispatchers.IO) {
        if (!installed) return@withContext null
        writeResolv()
        val pb = ProcessBuilder("$libs/libclaude.so", "--output-format", "stream-json", "--verbose", "--input-format", "stream-json")
            .directory(engine.workspace)
            .redirectError(File(engine.home, "claude-usage.log"))
        pb.environment().putAll(engine.baseEnv() + env())
        val p = pb.start()
        try {
            p.outputStream.bufferedWriter().apply {
                write("""{"type":"control_request","request_id":"init","request":{"subtype":"initialize"}}""" + "\n")
                write("""{"type":"control_request","request_id":"usage","request":{"subtype":"get_usage","skip_behaviors":true}}""" + "\n")
                flush()
            }
            val deadline = System.currentTimeMillis() + 40_000
            val reader = p.inputStream.bufferedReader()
            while (System.currentTimeMillis() < deadline) {
                val line = reader.readLine() ?: break
                if (!line.contains("\"usage\"")) continue
                val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val r = o.optJSONObject("response") ?: continue
                if (r.str("request_id") != "usage") continue
                if (r.str("subtype") != "success") error(r.str("error") ?: "get_usage failed")
                return@withContext r.optJSONObject("response")
            }
            null
        } finally {
            p.destroy()
        }
    }

    private fun fetch(url: String): InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "AndroidCode")
        if (c.responseCode != 200) error("npm: HTTP ${c.responseCode}")
        return c.inputStream
    }

    companion object {
        const val ID = "claude-agent"
        const val METHOD = "claude-login"
        private const val REGISTRY = "https://registry.npmjs.org/@anthropic-ai/claude-code-linux-arm64-musl"
    }
}
