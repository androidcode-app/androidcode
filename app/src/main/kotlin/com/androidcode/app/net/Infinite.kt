package com.androidcode.app.net

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.androidcode.app.data.Prefs
import com.androidcode.app.shell.Root
import com.androidcode.app.shell.Termux
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL

class ProbeResult(val ok: Boolean, val limit: Boolean, val message: String? = null)

class Infinite(private val context: Context, private val termux: Termux, private val prefs: () -> Prefs) {
    val gate = Gate()
    val warp = Warp(context)
    private var current: Job? = null
    private val lock = Any()

    private suspend fun <T> exclusive(block: suspend () -> T): T = coroutineScope {
        val me = coroutineContext[Job]!!
        val previous = synchronized(lock) { current.also { current = me } }
        if (previous != null) {
            previous.cancel()
            gate.release()
        }
        working = true
        try {
            block()
        } finally {
            synchronized(lock) {
                if (current === me) {
                    current = null
                    working = false
                }
            }
        }
    }

    fun stop() {
        val job = synchronized(lock) { current.also { current = null } }
        job?.cancel()
        gate.release()
        working = false
        note("Stopped. Still on ${label(active)}${ip?.let { " · $it" } ?: ""}. Pick a route to try again.")
    }

    fun clearCooldown() {
        failuresOnRoute = 0
        autoIndex = 0
    }
    private val historyFile get() = File(context.filesDir, "infinite-history.json")
    private var freeList: List<String> = emptyList()
    private var proxyIndex = 0
    private var socksIndex = 0
    private var autoIndex = 0
    private var failuresOnRoute = 0

    var mode by mutableStateOf("direct")
        private set
    var active by mutableStateOf("direct")
        private set
    var ip by mutableStateOf<String?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    var status by mutableStateOf("Direct connection")
        private set
    val notes = mutableStateListOf<String>()

    fun start(): Int = gate.start()

    private fun note(s: String) {
        status = s
        notes.add(0, s)
        while (notes.size > 40) notes.removeAt(notes.lastIndex)
    }

    fun proxyEnv(): Map<String, String> {
        val p = gate.port
        if (p == 0) return emptyMap()
        val url = "http://127.0.0.1:$p"
        return mapOf(
            "HTTP_PROXY" to url, "HTTPS_PROXY" to url, "http_proxy" to url, "https_proxy" to url,
            "NO_PROXY" to "127.0.0.1,localhost,::1", "no_proxy" to "127.0.0.1,localhost,::1",
        )
    }

    suspend fun exitIp(timeoutMs: Int = 10_000): String? = withContext(Dispatchers.IO) {
        if (gate.port == 0) return@withContext null
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", gate.port))
        for (u in listOf("https://api64.ipify.org", "https://www.cloudflare.com/cdn-cgi/trace", "https://api.ipify.org")) {
            val got = runCatching {
                val c = URL(u).openConnection(proxy) as HttpURLConnection
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.setRequestProperty("User-Agent", "curl/8.5.0")
                try {
                    if (c.responseCode != 200) null
                    else {
                        val text = c.inputStream.bufferedReader().readText().trim()
                        if (text.contains("ip=")) text.lineSequence().firstOrNull { it.startsWith("ip=") }?.substringAfter("ip=")
                        else text.takeIf { it.length in 3..45 && !it.contains(' ') }
                    }
                } finally {
                    c.disconnect()
                }
            }.getOrNull()
            if (got != null) return@withContext got
        }
        null
    }

    private fun history(): MutableMap<String, Long> = runCatching {
        val o = JSONObject(historyFile.readText())
        o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun remember(ip: String) {
        val h = history()
        h[ip] = System.currentTimeMillis()
        val keep = h.entries.sortedByDescending { it.value }.take(200)
        historyFile.writeText(JSONObject(keep.associate { it.key to it.value }).toString())
    }

    private fun recentlyUsed(ip: String): Boolean {
        val t = history()[ip] ?: return false
        return System.currentTimeMillis() - t < 30 * 60_000
    }

    fun usedIps(): List<String> = history().entries.sortedByDescending { it.value }.map { it.key }

    fun clearHistory() {
        historyFile.delete()
    }

    fun rootAvailable() = Root.granted == true

    suspend fun select(newMode: String): Boolean = exclusive {
        mode = newMode
        autoIndex = 0
        failuresOnRoute = 0
        if (newMode == "auto") connectAuto(false) else connect(newMode, fresh = false)
    }

    suspend fun changeIp(): Boolean = exclusive {
        rotateOnce()
    }

    suspend fun rotateUntil(attempts: Int, testFirst: Boolean = true, test: suspend () -> ProbeResult): Boolean = exclusive {
        run {
            ip?.let { remember(it) }
            if (mode == "direct") {
                note("Direct mode has no IP to change. Pick Auto or a route in the network bar.")
                return@exclusive false
            }
            if (testFirst) {
            note("Resending the chat on ${ip ?: "the current IP"}…")
            val first = test()
            when {
                first.ok -> {
                    note("Usage available on ${ip ?: "the current IP"} (${label(active)})")
                    return@exclusive true
                }
                first.limit -> note("${ip ?: "This IP"} has no usage left, changing it…")
                else -> {
                    note("The chat failed without a limit: ${first.message ?: "unknown error"}. Stopped changing IPs.")
                    return@exclusive false
                }
            }
            } else note("${ip ?: "This IP"} has no usage left for this chat, changing it…")
            var stale = 0
            repeat(attempts) { n ->
                note("Changing IP, try ${n + 1} of $attempts…")
                if (!rotateOnce()) {
                    stale++
                    if (mode != "auto" && stale >= 2) {
                        note("${label(mode)} keeps giving the same IP (${ip ?: "unknown"}). Pick Auto or another route.")
                        return@exclusive false
                    }
                    return@repeat
                }
                stale = 0
                note("Resending the chat on ${ip ?: "the new IP"}…")
                val r = test()
                when {
                    r.ok -> {
                        note("Usage available on ${ip ?: "the new IP"} (${label(active)})")
                        return@exclusive true
                    }
                    r.limit -> note("${ip ?: "This IP"} has no usage left for this chat, next one")
                    else -> {
                        note("The chat failed without a limit: ${r.message ?: "unknown error"}. Stopped changing IPs.")
                        return@exclusive false
                    }
                }
            }
            note("No IP with usage after $attempts tries. Stopped.")
            false
        }
    }

    private suspend fun rotateOnce(): Boolean {
        if (mode == "direct") {
            note("Direct mode has no IP to change. Pick a route or Auto.")
            return false
        }
        val before = ip
        val connected = connect(if (mode == "auto") active else mode, fresh = true, before = before)
        val now = ip
        val fresh = connected && now != null && now != before && !recentlyUsed(now)
        now?.let { remember(it) }
        if (fresh) {
            failuresOnRoute = 0
            return true
        }
        if (connected && now != null) note("${label(active)} gave ${if (now == before) "the same IP" else "an IP used recently"} ($now)")
        if (mode == "auto") {
            failuresOnRoute++
            if (failuresOnRoute >= 2 || !connected) {
                failuresOnRoute = 0
                autoIndex++
                if (autoIndex >= autoChain().size) autoIndex = 0
                if (connectAuto(true)) {
                    val got = ip
                    if (got != null && got != before && !recentlyUsed(got)) { remember(got); return true }
                }
            }
        }
        return false
    }

    private fun autoChain(): List<String> = buildList {
        add("warp")
        if (rootAvailable()) add("airplane")
        add("tor")
        add("proxy")
    }

    private suspend fun connectAuto(fresh: Boolean): Boolean {
        val chain = autoChain()
        while (autoIndex < chain.size) {
            val m = chain[autoIndex]
            note("Auto: trying ${label(m)}…")
            if (connect(m, fresh)) return true
            autoIndex++
        }
        autoIndex = 0
        connect("direct", false)
        note("Auto: no route connected, using Direct")
        return false
    }

    private suspend fun connect(m: String, fresh: Boolean, before: String? = null): Boolean {
        if (m != "warp" && warp.up) warp.stop()
        val ok = try {
            when (m) {
                "direct" -> { gate.use(Route.Direct); true }
                "warp" -> connectWarp(fresh, before)
                "tor" -> connectTor(fresh)
                "proxy" -> connectProxy(fresh)
                "socks" -> connectSocks(fresh)
                "airplane" -> toggleRadio("airplane", fresh)
                "data" -> toggleRadio("data", fresh)
                else -> false
            }
        } catch (e: Exception) {
            note("${label(m)}: ${e.message ?: e}")
            false
        }
        if (ok) {
            active = m
            ip = exitIp()
            if (m == "direct") note("Direct connection${ip?.let { " · $it" } ?: ""}")
            else note("${label(m)} connected${ip?.let { " · $it" } ?: ""}")
        }
        return ok
    }

    private suspend fun connectWarp(fresh: Boolean, before: String? = null): Boolean {
        gate.hold()
        try {
            val tries = if (fresh) 4 else Warp.endpoints.size
            var working: String? = null
            for (i in 0 until tries) {
                val ep = Warp.endpoints[i % Warp.endpoints.size]
                note(if (fresh) "WARP: new registration ${i + 1} of $tries via $ep…" else "WARP: connecting via $ep…")
                warp.stop()
                warp.start(fresh, ep)
                gate.use(Route.Direct)
                var got: String? = null
                repeat(6) {
                    if (got == null) {
                        delay(1500)
                        got = exitIp(6000)
                    }
                }
                val g = got
                if (g == null) {
                    gate.hold()
                    continue
                }
                ip = g
                working = g
                if (!fresh || (g != before && !recentlyUsed(g))) return true
                note("WARP gave ${if (g == before) "the same IP" else "a used IP"} ($g), registering again…")
                gate.hold()
            }
            if (working != null) {
                gate.use(Route.Direct)
                return true
            }
            warp.stop()
            return false
        } finally {
            gate.release()
        }
    }

    private fun reachable(host: String, port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
        true
    }.getOrDefault(false)

    private suspend fun connectTor(fresh: Boolean): Boolean {
        val p = prefs()
        val host = p.torHost.ifBlank { "127.0.0.1" }
        val port = p.torPort
        if (!withContext(Dispatchers.IO) { reachable(host, port) }) {
            if (termux.installed && termux.permitted) {
                note("Tor: starting it in Termux…")
                termux.run("command -v tor >/dev/null || pkg install -y tor >/dev/null 2>&1; pgrep -x tor >/dev/null || tor --RunAsDaemon 1 --SocksPort $port >/dev/null 2>&1; echo started", timeoutMs = 300_000)
            } else {
                error("No Tor on $host:$port. Start Orbot or connect Termux")
            }
            var waited = 0
            while (!withContext(Dispatchers.IO) { reachable(host, port) }) {
                if (waited > 60_000) error("Tor did not open $host:$port")
                delay(2000)
                waited += 2000
            }
        }
        gate.use(Route.Socks(host, port, Route.randomCredential(), Route.randomCredential(), "tor"))
        repeat(15) {
            if (exitIp(15_000) != null) return true
            delay(3000)
        }
        return false
    }

    private suspend fun loadFreeList(): List<String> = withContext(Dispatchers.IO) {
        val url = prefs().proxyListUrl.ifBlank { DEFAULT_LIST }
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            try { c.inputStream.bufferedReader().readLines() } finally { c.disconnect() }
        }.getOrDefault(emptyList()).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.shuffled().take(300)
    }

    private suspend fun connectProxy(fresh: Boolean): Boolean {
        val own = prefs().proxies
        if (freeList.isEmpty() || (fresh && proxyIndex >= own.size + freeList.size)) {
            note("Proxy: loading the free list…")
            freeList = loadFreeList()
            proxyIndex = 0
        }
        val all = own + freeList
        if (all.isEmpty()) error("No proxies: add your own or check the list URL")
        if (fresh) proxyIndex++
        var tried = 0
        while (tried < 25 && tried < all.size) {
            val entry = all[(proxyIndex + tried) % all.size]
            val route = Route.parse(entry, socks = false)
            if (route == null) {
                tried++
                continue
            }
            note("Proxy: testing ${route.label}…")
            gate.use(route)
            val got = exitIp(8000)
            if (got != null && (!fresh || !recentlyUsed(got))) {
                proxyIndex = (proxyIndex + tried) % all.size
                return true
            }
            tried++
        }
        proxyIndex = (proxyIndex + tried) % maxOf(all.size, 1)
        gate.use(Route.Direct)
        return false
    }

    private suspend fun connectSocks(fresh: Boolean): Boolean {
        val list = prefs().socks
        if (list.isEmpty()) error("Add at least one SOCKS5 server in Network settings")
        if (fresh) socksIndex++
        for (i in list.indices) {
            val entry = list[(socksIndex + i) % list.size]
            val route = Route.parse(entry, socks = true) ?: continue
            note("SOCKS5: testing ${route.label}…")
            gate.use(route)
            if (exitIp(10_000) != null) {
                socksIndex = (socksIndex + i) % list.size
                return true
            }
        }
        gate.use(Route.Direct)
        return false
    }

    private suspend fun toggleRadio(kind: String, fresh: Boolean): Boolean {
        if (Root.granted != true && !Root.check()) error("Needs root access")
        gate.use(Route.Direct)
        if (!fresh) return true
        gate.hold()
        val cmd = if (kind == "airplane") {
            if (Build.VERSION.SDK_INT >= 30) "cmd connectivity airplane-mode enable; sleep 4; cmd connectivity airplane-mode disable"
            else "settings put global airplane_mode_on 1; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true; sleep 4; settings put global airplane_mode_on 0; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false"
        } else "svc data disable; sleep 3; svc data enable"
        note(if (kind == "airplane") "Airplane mode on and off…" else "Mobile data off and on…")
        val r = try { Root.run(cmd, timeoutMs = 30_000) } finally { gate.release() }
        if (r.exitCode != 0 && r.error != null) error(r.error)
        repeat(20) {
            delay(1500)
            val got = exitIp(5000)
            if (got != null) return true
        }
        return false
    }

    suspend fun shutdown() {
        runCatching { warp.stop() }
        gate.stop()
    }

    companion object {
        const val DEFAULT_LIST = "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt"
        val modes = listOf("auto", "warp", "tor", "proxy", "socks", "airplane", "data", "direct")

        fun label(m: String) = when (m) {
            "auto" -> "Auto"
            "warp" -> "WARP"
            "tor" -> "Tor"
            "proxy" -> "Proxy"
            "socks" -> "SOCKS5"
            "airplane" -> "Airplane"
            "data" -> "Mobile data"
            "direct" -> "Direct"
            else -> m
        }

        fun describe(m: String) = when (m) {
            "auto" -> "Tries WARP, then Airplane (root), Tor and free proxies, and moves on when a route runs out of clean IPs"
            "warp" -> "Cloudflare WARP inside the app (per-app VPN). Every change is a new registration and a new exit IP"
            "tor" -> "Tor from Orbot or Termux on a local SOCKS port. Every change asks Tor for a new circuit"
            "proxy" -> "Your HTTP proxies first, then a free public list. Dead entries are skipped"
            "socks" -> "Your SOCKS5 servers, in turn"
            "airplane" -> "Root: switches airplane mode on and off so the carrier hands out a new IP"
            "data" -> "Root: switches mobile data off and on for a new carrier IP"
            "direct" -> "No tunnel, the phone's own connection"
            else -> ""
        }
    }
}
