package com.androidcode.app.engine

import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream

object Installer {
    const val DEFAULT_VERSION = "2.2.5"
    private const val REGISTRY = "https://registry.npmjs.org/@opencode/cli-linux-arm64-musl"

    private fun dir(context: Context) = File(context.filesDir, "engine")
    fun binary(context: Context) = File(dir(context), "opencode")
    fun libDir(context: Context) = File(dir(context), "lib")
    private fun versionFile(context: Context) = File(dir(context), "version")

    fun installed(context: Context) = binary(context).exists() && versionFile(context).exists()
    fun version(context: Context): String? = versionFile(context).takeIf { it.exists() }?.readText()?.trim()

    fun linkLibs(context: Context) {
        val libs = context.applicationInfo.nativeLibraryDir
        val dir = libDir(context).apply { mkdirs() }
        for ((name, target) in listOf("libstdc++.so.6" to "libacstdcxx.so", "libgcc_s.so.1" to "libacgcc.so")) {
            val link = File(dir, name)
            val want = "$libs/$target"
            val now = runCatching { Os.readlink(link.absolutePath) }.getOrNull()
            if (now == want) continue
            link.delete()
            Os.symlink(want, link.absolutePath)
        }
    }

    suspend fun available(): List<String> = withContext(Dispatchers.IO) {
        val o = JSONObject(fetch(REGISTRY).use { it.bufferedReader().readText() })
        o.optJSONObject("versions")?.keys()?.asSequence()?.filter { !it.contains("-") }?.toList()?.takeLast(15)?.reversed() ?: emptyList()
    }

    suspend fun install(context: Context, version: String, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val meta = JSONObject(fetch("$REGISTRY/$version").use { it.bufferedReader().readText() })
        val dist = meta.optJSONObject("dist") ?: error("npm: no dist for $version")
        val tarball = dist.optString("tarball").ifEmpty { error("npm: no tarball") }
        val integrity = dist.optString("integrity")
        val dir = dir(context).apply { mkdirs() }
        val archive = File(dir, "cli.tgz.part")
        val digest = MessageDigest.getInstance("SHA-512")
        val c = URL(tarball).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "AndroidCode")
        try {
            if (c.responseCode != 200) error("npm: HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { input ->
                archive.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (integrity.startsWith("sha512-")) {
            val got = "sha512-" + Base64.getEncoder().encodeToString(digest.digest())
            if (got != integrity) {
                archive.delete()
                error("The engine download is damaged (sha512 mismatch)")
            }
        }
        val part = File(dir, "opencode.part")
        val ok = GZIPInputStream(archive.inputStream().buffered(1 shl 16)).use { Tar.extract(it, "package/bin/opencode", part) }
        archive.delete()
        if (!ok) error("npm: no opencode binary in the package")
        part.setExecutable(true)
        val bin = binary(context)
        bin.delete()
        if (!part.renameTo(bin)) error("Cannot place $bin")
        versionFile(context).writeText(version)
        linkLibs(context)
    }

    fun remove(context: Context) {
        dir(context).deleteRecursively()
    }

    private fun fetch(url: String): InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "AndroidCode")
        c.setRequestProperty("Accept", "application/json")
        if (c.responseCode != 200) error("npm: HTTP ${c.responseCode}")
        return c.inputStream
    }
}
