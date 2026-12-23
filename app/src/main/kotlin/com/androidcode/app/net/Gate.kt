package com.androidcode.app.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executors

sealed class Route(val label: String) {
    object Direct : Route("direct")
    class Http(val host: String, val port: Int, val user: String? = null, val pass: String? = null) : Route("http $host:$port")
    class Socks(val host: String, val port: Int, val user: String? = null, val pass: String? = null, tag: String = "socks5") : Route("$tag $host:$port")

    fun connect(host: String, port: Int, timeout: Int = 20_000): Socket = when (this) {
        is Direct -> Socket().apply { connect(InetSocketAddress(host, port), timeout); soTimeout = 0 }
        is Http -> httpConnect(this, host, port, timeout)
        is Socks -> socksConnect(this, host, port, timeout)
    }

    companion object {
        fun parse(text: String, socks: Boolean): Route? {
            var s = text.trim()
            if (s.isEmpty()) return null
            val scheme = s.substringBefore("://", "")
            if (scheme.isNotEmpty()) s = s.substringAfter("://")
            val isSocks = socks || scheme.startsWith("socks")
            val auth = if (s.contains('@')) s.substringBeforeLast('@') else null
            val hostPort = s.substringAfterLast('@').trimEnd('/')
            val host = hostPort.substringBeforeLast(':').trim('[', ']')
            val port = hostPort.substringAfterLast(':', "").toIntOrNull() ?: if (isSocks) 1080 else 8080
            if (host.isEmpty()) return null
            val user = auth?.substringBefore(':')
            val pass = auth?.substringAfter(':', "")
            return if (isSocks) Socks(host, port, user, pass) else Http(host, port, user, pass)
        }

        fun randomCredential(): String {
            val b = ByteArray(9).also { SecureRandom().nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        }

        private fun readHead(input: InputStream): String {
            val buf = ByteArrayOutputStream()
            var last4 = 0
            while (true) {
                val b = input.read()
                if (b < 0) break
                buf.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) break
                if (buf.size() > 65536) error("header too large")
            }
            return buf.toString("ISO-8859-1")
        }

        private fun httpConnect(r: Http, host: String, port: Int, timeout: Int): Socket {
            val s = Socket()
            s.connect(InetSocketAddress(r.host, r.port), timeout)
            s.soTimeout = timeout
            val req = StringBuilder("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n")
            if (r.user != null) {
                val token = Base64.getEncoder().encodeToString("${r.user}:${r.pass.orEmpty()}".toByteArray())
                req.append("Proxy-Authorization: Basic $token\r\n")
            }
            req.append("\r\n")
            s.getOutputStream().write(req.toString().toByteArray(Charsets.ISO_8859_1))
            s.getOutputStream().flush()
            val head = readHead(s.getInputStream())
            val code = head.lineSequence().firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull()
            if (code != 200) {
                s.close()
                error("proxy refused CONNECT ($code)")
            }
            s.soTimeout = 0
            return s
        }

        private fun socksConnect(r: Socks, host: String, port: Int, timeout: Int): Socket {
            val s = Socket()
            s.connect(InetSocketAddress(r.host, r.port), timeout)
            s.soTimeout = timeout
            val out = s.getOutputStream()
            val input = s.getInputStream()
            val auth = r.user != null
            out.write(if (auth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
            out.flush()
            val ver = input.read()
            val method = input.read()
            if (ver != 5) { s.close(); error("not a SOCKS5 server") }
            if (method == 2) {
                val u = r.user.orEmpty().toByteArray()
                val p = r.pass.orEmpty().toByteArray()
                out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                input.read()
                if (input.read() != 0) { s.close(); error("SOCKS5 authentication failed") }
            } else if (method != 0) {
                s.close(); error("SOCKS5 server wants an unsupported method")
            }
            val name = host.toByteArray()
            out.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
            out.flush()
            val head = ByteArray(4)
            readFully(input, head)
            if (head[1].toInt() != 0) { s.close(); error("SOCKS5 connect failed (${head[1]})") }
            val skip = when (head[3].toInt()) {
                1 -> 4
                4 -> 16
                3 -> input.read()
                else -> 0
            }
            readFully(input, ByteArray(skip + 2))
            s.soTimeout = 0
            return s
        }

        private fun readFully(input: InputStream, buf: ByteArray) {
            var at = 0
            while (at < buf.size) {
                val n = input.read(buf, at, buf.size - at)
                if (n < 0) error("connection closed")
                at += n
            }
        }
    }
}

class Gate {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "gate").apply { isDaemon = true } }
    private val live: MutableSet<Socket> = Collections.synchronizedSet(HashSet())
    private val lock = Object()

    @Volatile
    var route: Route = Route.Direct
        private set

    @Volatile
    private var holding = false

    val port: Int get() = server?.localPort ?: 0

    fun start(): Int {
        server?.let { return it.localPort }
        val s = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: continue
                pool.execute { handle(c) }
            }
        }
        return s.localPort
    }

    fun hold() {
        holding = true
    }

    fun use(r: Route) {
        route = r
        dropAll()
        synchronized(lock) {
            holding = false
            lock.notifyAll()
        }
    }

    fun release() {
        synchronized(lock) {
            holding = false
            lock.notifyAll()
        }
    }

    fun dropAll() {
        val all = synchronized(live) { live.toList() }
        for (s in all) runCatching { s.close() }
        live.clear()
    }

    private fun waitOpen() {
        val deadline = System.currentTimeMillis() + 120_000
        synchronized(lock) {
            while (holding && System.currentTimeMillis() < deadline) lock.wait(500)
        }
    }

    private fun handle(client: Socket) {
        live += client
        var upstream: Socket? = null
        try {
            client.soTimeout = 60_000
            val input = BufferedInputStream(client.getInputStream())
            val head = readHead(input) ?: return
            val first = head.substringBefore("\r\n")
            val parts = first.split(' ')
            if (parts.size < 3) return
            val method = parts[0]
            val target = parts[1]
            waitOpen()
            val r = route
            if (method.equals("CONNECT", true)) {
                val host = target.substringBeforeLast(':').trim('[', ']')
                val port = target.substringAfterLast(':').toIntOrNull() ?: 443
                upstream = try {
                    r.connect(host, port)
                } catch (e: Exception) {
                    client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    return
                }
                live += upstream
                client.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                client.getOutputStream().flush()
                client.soTimeout = 0
                pipe(input, client.getOutputStream(), upstream)
            } else {
                val url = java.net.URI(target)
                val host = url.host ?: return
                val port = if (url.port > 0) url.port else 80
                val path = (url.rawPath?.ifEmpty { "/" } ?: "/") + (url.rawQuery?.let { "?$it" } ?: "")
                val rest = head.substringAfter("\r\n")
                val cleaned = rest.lineSequence().filterNot { it.startsWith("Proxy-", true) }.joinToString("\r\n")
                upstream = if (r is Route.Http) {
                    Socket().apply { connect(InetSocketAddress(r.host, r.port), 20_000) }
                } else {
                    r.connect(host, port)
                }
                live += upstream
                val line = if (r is Route.Http) "$method $target ${parts[2]}" else "$method $path ${parts[2]}"
                var auth = ""
                if (r is Route.Http && r.user != null) {
                    auth = "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("${r.user}:${r.pass.orEmpty()}".toByteArray()) + "\r\n"
                }
                val rebuilt = "$line\r\n" + auth + cleaned
                upstream.getOutputStream().write(rebuilt.toByteArray(Charsets.ISO_8859_1))
                upstream.getOutputStream().flush()
                client.soTimeout = 0
                pipe(input, client.getOutputStream(), upstream)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { client.close() }
            upstream?.let { runCatching { it.close() }; live -= it }
            live -= client
        }
    }

    private fun pipe(clientIn: InputStream, clientOut: OutputStream, upstream: Socket) {
        val upIn = upstream.getInputStream()
        val upOut = upstream.getOutputStream()
        val t = Thread {
            copy(clientIn, upOut)
            runCatching { upstream.shutdownOutput() }
        }
        t.isDaemon = true
        t.start()
        copy(upIn, clientOut)
        runCatching { t.join(1000) }
    }

    private fun copy(input: InputStream, out: OutputStream) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (buf.size() > 65536) return null
        }
        return buf.toString("ISO-8859-1")
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        dropAll()
    }
}
