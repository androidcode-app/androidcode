package com.androidcode.app.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.androidcode.app.data.Prefs
import com.androidcode.app.shell.ShellResult
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class InvalidPairingCodeException(message: String) : Exception(message)

class AdbPairingClient(private val host: String, private val port: Int, private val pairCode: String, private val key: AdbKey) {
    fun start() {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), 10_000)
            plain.soTimeout = 30_000
            plain.tcpNoDelay = true
            val tls = key.sslContext.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            tls.soTimeout = 30_000
            tls.startHandshake()
            val input = DataInputStream(tls.inputStream)
            val output = DataOutputStream(tls.outputStream)
            val keyMaterial = key.exportKeyingMaterial(tls)
            val code = pairCode.toByteArray(Charsets.UTF_8)
            val password = ByteArray(code.size + keyMaterial.size)
            code.copyInto(password, 0)
            keyMaterial.copyInto(password, code.size)
            val spake = Spake2Client(password)
            writePacket(output, 0, spake.msg)
            val theirHeader = readHeader(input)
            if (theirHeader.first != 0) throw IOException("Pairing protocol error")
            val theirMessage = ByteArray(theirHeader.second)
            input.readFully(theirMessage)
            val shared = spake.process(theirMessage)
            val cipher = PairingCipher(shared)
            val peer = ByteArray(8192)
            peer[0] = 0
            val publicKey = key.adbPublicKey
            publicKey.copyInto(peer, 1, 0, minOf(publicKey.size, 8191))
            val encrypted = cipher.encrypt(peer)
            writePacket(output, 1, encrypted)
            val replyHeader = readHeader(input)
            if (replyHeader.first != 1) throw IOException("Pairing protocol error")
            val reply = ByteArray(replyHeader.second)
            input.readFully(reply)
            val decrypted = cipher.decrypt(reply) ?: throw InvalidPairingCodeException("Wrong pairing code")
            if (decrypted.size != 8192) throw IOException("Pairing failed")
        } finally {
            runCatching { plain.close() }
        }
    }

    private fun writePacket(out: DataOutputStream, type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
        header.put(1.toByte())
        header.put(type.toByte())
        header.putInt(payload.size)
        out.write(header.array())
        out.write(payload)
        out.flush()
    }

    private fun readHeader(input: DataInputStream): Pair<Int, Int> {
        val bytes = ByteArray(6)
        input.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val version = buffer.get().toInt() and 0xff
        val type = buffer.get().toInt() and 0xff
        val size = buffer.int
        if (version != 1 || (type != 0 && type != 1) || size <= 0 || size > 16384) throw IOException("Pairing protocol error")
        return type to size
    }
}

class AdbClient(private val host: String, private val port: Int, private val key: AdbKey) : Closeable {
    private lateinit var socket: Socket
    private lateinit var plainInput: DataInputStream
    private lateinit var plainOutput: DataOutputStream
    private var tlsSocket: SSLSocket? = null
    private var tlsInput: DataInputStream? = null
    private var tlsOutput: DataOutputStream? = null
    private var useTls = false
    private val input get() = if (useTls) tlsInput!! else plainInput
    private val output get() = if (useTls) tlsOutput!! else plainOutput
    val usesTls get() = useTls

    fun connect(timeoutMs: Int = 10_000) {
        useTls = false
        tlsSocket = null
        tlsInput = null
        tlsOutput = null
        socket = Socket()
        try {
            doConnect(timeoutMs)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun doConnect(timeoutMs: Int) {
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = 30_000
        socket.tcpNoDelay = true
        plainInput = DataInputStream(socket.getInputStream())
        plainOutput = DataOutputStream(socket.getOutputStream())
        write(A_CNXN, A_VERSION, A_MAXDATA, "host::features=shell_v2,cmd,stat_v2")
        var message = read()
        if (message.command == A_STLS) {
            write(A_STLS, A_STLS_VERSION, 0)
            val tls = key.sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
            tlsSocket = tls
            tls.soTimeout = 30_000
            tls.startHandshake()
            tlsInput = DataInputStream(tls.inputStream)
            tlsOutput = DataOutputStream(tls.outputStream)
            useTls = true
            message = read()
        }
        if (message.command == A_AUTH) {
            if (message.arg0 != ADB_AUTH_TOKEN) throw IOException("Unexpected ADB authentication request")
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.signToken(message.data ?: throw IOException("Missing ADB token")))
            message = read()
            if (message.command != A_CNXN) {
                if (message.command != A_AUTH) throw IOException("ADB authentication failed")
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                message = read()
            }
        }
        if (message.command != A_CNXN) throw IOException("ADB handshake failed")
    }

    fun shell(command: String, timeoutMs: Long): ShellResult {
        val service = "shell,v2,TERM=dumb,raw:$command"
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        var exit = -1
        val parser = ShellParser()
        val opened = openService(service, timeoutMs) { data ->
            parser.feed(data)
            parser.drain(stdout, stderr)
            if (parser.exit >= 0) exit = parser.exit
        }
        if (!opened) {
            val plainOut = ByteArrayOutputStream()
            val fallback = "shell:$command; printf '\\n__AC_EXIT__%s\\n' \$?"
            val closed = openService(fallback, timeoutMs) { plainOut.write(it) }
            if (!closed) return ShellResult("", "", -1, "ADB shell failed: service closed")
            val text = plainOut.toString(Charsets.UTF_8.name())
            val marker = text.lastIndexOf("__AC_EXIT__")
            if (marker >= 0) {
                val code = text.substring(marker + 11).trim().toIntOrNull() ?: -1
                val body = text.substring(0, marker).trimEnd('\n')
                return ShellResult(body.take(MAX_OUTPUT), "", code)
            }
            return ShellResult(text.take(MAX_OUTPUT), "", -1)
        }
        parser.finish(stdout, stderr)
        return ShellResult(stdout.toString(Charsets.UTF_8.name()).take(MAX_OUTPUT),
            stderr.toString(Charsets.UTF_8.name()).take(MAX_OUTPUT), exit)
    }

    private fun openService(service: String, timeoutMs: Long, onData: (ByteArray) -> Unit): Boolean {
        socket.soTimeout = timeoutMs.coerceIn(1000, Int.MAX_VALUE.toLong()).toInt()
        val localId = 1
        write(A_OPEN, localId, 0, service)
        var message = read()
        if (message.command == A_CLSE) {
            val remoteId = message.arg0
            write(A_CLSE, localId, remoteId)
            return false
        }
        if (message.command != A_OKAY) throw IOException("ADB service did not open")
        val remoteId = message.arg0
        while (true) {
            message = read()
            when (message.command) {
                A_WRTE -> {
                    message.data?.let(onData)
                    write(A_OKAY, localId, remoteId)
                }
                A_CLSE -> {
                    write(A_CLSE, localId, remoteId)
                    return true
                }
                A_OKAY -> {}
                else -> throw IOException("Unexpected ADB message")
            }
        }
    }

    fun command(cmd: String, timeoutMs: Long = 30_000): String {
        val out = ByteArrayOutputStream()
        val result = openService("shell:$cmd", timeoutMs) { out.write(it) }
        if (!result) throw IOException("ADB command failed")
        return out.toString(Charsets.UTF_8.name())
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) {
        write(AdbMessage(command, arg0, arg1, data))
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) {
        write(AdbMessage(command, arg0, arg1, data.toByteArray(Charsets.UTF_8) + 0))
    }

    private fun write(message: AdbMessage) {
        output.write(message.bytes())
        output.flush()
    }

    private fun read(): AdbMessage {
        val header = ByteArray(24)
        input.readFully(header)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val length = buffer.int
        val checksum = buffer.int
        val magic = buffer.int
        if (length < 0 || length > MAX_DATA) throw IOException("Bad ADB message")
        val data = if (length > 0) ByteArray(length).also { input.readFully(it) } else ByteArray(0)
        if (magic != (command.toLong() xor 0xffffffffL).toInt()) throw IOException("Bad ADB message magic")
        return AdbMessage(command, arg0, arg1, length, checksum, magic, data)
    }

    override fun close() {
        runCatching { plainInput.close() }
        runCatching { plainOutput.close() }
        runCatching { socket.close() }
        runCatching { tlsInput?.close() }
        runCatching { tlsOutput?.close() }
        runCatching { tlsSocket?.close() }
    }

    private class ShellParser {
        private val pending = ByteArrayOutputStream()
        var exit = -1
        private var stdoutDone = false
        private var stderrDone = false

        fun feed(data: ByteArray) {
            pending.write(data)
            parse()
        }

        private fun parse() {
            val bytes = pending.toByteArray()
            var at = 0
            while (at + 5 <= bytes.size) {
                val id = bytes[at].toInt() and 0xff
                val length = ByteBuffer.wrap(bytes, at + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (length < 0 || length > MAX_DATA * 2) break
                if (at + 5 + length > bytes.size) break
                val payload = bytes.copyOfRange(at + 5, at + 5 + length)
                when (id) {
                    1 -> appendStdout(payload)
                    2 -> appendStderr(payload)
                    3 -> if (payload.isNotEmpty()) exit = payload[0].toInt() and 0xff
                }
                at += 5 + length
            }
            pending.reset()
            if (at < bytes.size) pending.write(bytes, at, bytes.size - at)
        }

        private val out = ByteArrayOutputStream()
        private val err = ByteArrayOutputStream()

        private fun appendStdout(data: ByteArray) {
            if (stdoutDone) return
            val room = MAX_OUTPUT - out.size()
            if (room <= 0) { stdoutDone = true; return }
            out.write(data, 0, minOf(room, data.size))
            if (data.size > room) stdoutDone = true
        }

        private fun appendStderr(data: ByteArray) {
            if (stderrDone) return
            val room = MAX_OUTPUT - err.size()
            if (room <= 0) { stderrDone = true; return }
            err.write(data, 0, minOf(room, data.size))
            if (data.size > room) stderrDone = true
        }

        fun drain(stdout: ByteArrayOutputStream, stderr: ByteArrayOutputStream) {
            stdout.write(out.toByteArray())
            stderr.write(err.toByteArray())
            out.reset()
            err.reset()
        }

        fun finish(stdout: ByteArrayOutputStream, stderr: ByteArrayOutputStream) {
            drain(stdout, stderr)
        }
    }

    private class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val dataLength: Int,
        val checksum: Int,
        val magic: Int,
        val data: ByteArray?,
    ) {
        constructor(command: Int, arg0: Int, arg1: Int, data: ByteArray?) : this(
            command, arg0, arg1, data?.size ?: 0, checksum(data), (command.toLong() xor 0xffffffffL).toInt(), data
        )

        fun bytes(): ByteArray {
            val length = 24 + (data?.size ?: 0)
            val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(command)
            buffer.putInt(arg0)
            buffer.putInt(arg1)
            buffer.putInt(dataLength)
            buffer.putInt(checksum)
            buffer.putInt(magic)
            if (data != null) buffer.put(data)
            return buffer.array()
        }

        companion object {
            private fun checksum(data: ByteArray?): Int {
                if (data == null) return 0
                var sum = 0
                for (b in data) sum += b.toInt() and 0xff
                return sum
            }
        }
    }

    companion object {
        const val A_SYNC = 0x434e5953
        const val A_CNXN = 0x4e584e43
        const val A_AUTH = 0x48545541
        const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43
        const val A_WRTE = 0x45545257
        const val A_STLS = 0x534c5453
        const val A_VERSION = 0x01000000
        const val A_MAXDATA = 4096
        const val A_STLS_VERSION = 0x01000000
        const val ADB_AUTH_TOKEN = 1
        const val ADB_AUTH_SIGNATURE = 2
        const val ADB_AUTH_RSAPUBLICKEY = 3
        const val MAX_OUTPUT = 200_000
        private const val MAX_DATA = 1024 * 1024
    }
}

class AdbMdns(private val context: Context, private val type: String, private val onFound: (String, Int) -> Unit) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val queue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val lock = Any()
    private var pending = false
    @Volatile private var running = false
    private var listener: NsdManager.DiscoveryListener? = null
    private var multicast: WifiManager.MulticastLock? = null

    fun start() {
        if (running) return
        running = true
        runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            multicast = wifi?.createMulticastLock("androidcode-adb-mdns")?.apply { setReferenceCounted(false) }
            multicast?.acquire()
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { running = false }
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    if (pending) queue.add(serviceInfo) else resolve(serviceInfo)
                }
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }
        listener = l
        runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { running = false }
    }

    private fun resolve(info: NsdServiceInfo) {
        pending = true
        runCatching {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, errorCode: Int) {
                    next()
                }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val address = resolvedAddress(resolved)
                    if (address != null && running && isLocalHost(address) && portInUse(address, resolved.port)) {
                        onFound(address, resolved.port)
                    }
                    next()
                }
            })
        }.onFailure { next() }
    }

    private fun next() {
        synchronized(lock) {
            pending = false
            if (!running) {
                queue.clear()
                return
            }
            val info = queue.poll() ?: return
            resolve(info)
        }
    }

    private fun resolvedAddress(info: NsdServiceInfo): String? {
        val list = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else emptyList()
        val best = list.firstOrNull { !it.isLinkLocalAddress && !it.isLoopbackAddress && !it.isAnyLocalAddress }
            ?: list.firstOrNull { !it.isAnyLocalAddress }
        if (best != null) return best.hostAddress
        @Suppress("DEPRECATION")
        return info.host?.hostAddress
    }

    fun stop() {
        if (!running) return
        running = false
        synchronized(lock) {
            queue.clear()
            pending = false
        }
        runCatching { listener?.let { manager.stopServiceDiscovery(it) } }
        listener = null
        runCatching { multicast?.release() }
        multicast = null
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"

        private fun isLocalHost(host: String): Boolean {
            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList().any { ni ->
                    ni.inetAddresses.toList().any { it.hostAddress == host }
                }
            }.getOrDefault(false)
        }

        private fun portInUse(host: String, port: Int): Boolean {
            return try {
                ServerSocket().use {
                    it.bind(InetSocketAddress(host, port), 1)
                }
                false
            } catch (e: IOException) {
                true
            }
        }
    }
}

class AdbService(
    private val context: Context,
    private val prefs: () -> Prefs,
    private val onConnected: (String, Int, String) -> Unit,
) {
    private val mutex = Mutex()
    private var client: AdbClient? = null
    @Volatile private var hintedConnectPort: Int = 0
    val key: AdbKey by lazy { AdbKey(context) }

    var status by mutableStateOf("Not connected")
        private set
    var connected by mutableStateOf(false)
        private set
    var connecting by mutableStateOf(false)
        private set
    var mode by mutableStateOf("")
        private set
    var host by mutableStateOf("")
        private set
    var port by mutableStateOf(0)
        private set

    init {
        current = this
    }

    private fun setDisconnected(message: String) {
        connected = false
        client?.let { runCatching { it.close() } }
        client = null
        status = message
    }

    private suspend fun connectLocked(targetHost: String, targetPort: Int, timeoutMs: Int, updateStatus: Boolean): Boolean {
        return try {
            val candidate = AdbClient(targetHost, targetPort, key)
            candidate.connect(timeoutMs)
            client?.let { runCatching { it.close() } }
            client = candidate
            connected = true
            host = targetHost
            port = targetPort
            mode = if (candidate.usesTls) "wireless" else "usb"
            status = if (mode == "wireless") "Connected wirelessly at $targetHost:$targetPort" else "Connected through ADB at $targetHost:$targetPort"
            onConnected(targetHost, targetPort, mode)
            true
        } catch (e: Exception) {
            if (updateStatus) status = "Could not connect to $targetHost:$targetPort: ${e.message ?: e.javaClass.simpleName}"
            false
        }
    }

    private suspend fun discover(type: String, timeoutMs: Long, attempts: Int = 1): Pair<String, Int>? {
        if (Build.VERSION.SDK_INT < 30) return null
        repeat(attempts) {
            val found = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Pair<String, Int>?>() { cont ->
                    var mdns: AdbMdns? = null
                    mdns = AdbMdns(context, type) { address, p ->
                        if (cont.isActive) {
                            runCatching { mdns?.stop() }
                            cont.resume(address to p)
                        }
                    }
                    cont.invokeOnCancellation { runCatching { mdns?.stop() } }
                    mdns.start()
                }
            }
            if (found != null) return found
        }
        return null
    }

    private suspend fun autoLocked(): Boolean {
        if (client != null && connected) return true
        val p = prefs()
        val tried = HashSet<String>()
        if (p.adbHost.isNotBlank() && p.adbPort in 1..65535) {
            val key = "${p.adbHost}:${p.adbPort}"
            tried += key
            if (connectLocked(p.adbHost, p.adbPort, 4000, updateStatus = false)) return true
        }
        val wireless = discover(AdbMdns.TLS_CONNECT, 4500)
        if (wireless != null) {
            val key = "${wireless.first}:${wireless.second}"
            if (key !in tried && connectLocked(wireless.first, wireless.second, 6000, updateStatus = false)) return true
            tried += key
        }
        val usbHost = if (p.adbHost.isNotBlank() && p.adbHost == "127.0.0.1") p.adbHost else "127.0.0.1"
        val usbPort = if (p.adbPort in 1..65535) p.adbPort else 5555
        val key = "$usbHost:$usbPort"
        if (key !in tried && connectLocked(usbHost, usbPort, 2500, updateStatus = false)) return true
        if ("127.0.0.1:5555" !in tried) {
            if (connectLocked("127.0.0.1", 5555, 2500, updateStatus = false)) return true
        }
        status = "Not connected. Pair with wireless debugging, or run 'adb tcpip 5555' on the computer first."
        connected = false
        return false
    }

    suspend fun autoConnect(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (client != null && connected) {
                runCatching { client?.command("echo ok", 3000) }.onFailure {
                    client?.let { c -> runCatching { c.close() } }
                    client = null
                    connected = false
                }
            }
            if (client != null && connected) return@withLock true
            connecting = true
            status = "Connecting to ADB…"
            try {
                autoLocked()
            } finally {
                connecting = false
            }
        }
    }

    suspend fun connectTo(targetHost: String, targetPort: Int): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            connecting = true
            status = "Connecting to $targetHost:$targetPort…"
            try {
                connectLocked(targetHost, targetPort, 8000, updateStatus = true)
            } finally {
                connecting = false
            }
        }
    }

    suspend fun pairWithCode(code: String, pairHost: String? = null, pairPort: Int? = null): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleaned = code.filter(Char::isDigit)
            if (cleaned.length != 6) {
                status = "Enter the 6-digit pairing code"
                return@withLock false
            }
            connecting = true
            status = "Looking for the pairing port…"
            try {
                val endpoint = if (!pairHost.isNullOrBlank() && pairPort != null && pairPort in 1..65535) {
                    pairHost.trim() to pairPort
                } else {
                    discover(AdbMdns.TLS_PAIRING, 8000)
                }
                if (endpoint == null) {
                    status = "Pairing port not found. Open Wireless debugging > Pair device with pairing code and try again, or enter the host and port shown in the dialog."
                    return@withLock false
                }
                status = "Pairing with ${endpoint.first}:${endpoint.second}…"
                try {
                    AdbPairingClient(endpoint.first, endpoint.second, cleaned, key).start()
                } catch (e: InvalidPairingCodeException) {
                    status = "Pairing failed: wrong pairing code"
                    return@withLock false
                } catch (e: ConnectException) {
                    status = "Pairing failed: could not reach ${endpoint.first}:${endpoint.second}"
                    return@withLock false
                } catch (e: SSLException) {
                    status = "Pairing failed: ${e.message ?: "TLS error"}"
                    return@withLock false
                } catch (e: Exception) {
                    status = "Pairing failed: ${e.message ?: e.javaClass.simpleName}"
                    return@withLock false
                }
                status = "Paired. Connecting…"
                if (client != null) {
                    runCatching { client?.close() }
                    client = null
                    connected = false
                }
                val connectPort = discover(AdbMdns.TLS_CONNECT, 3500, 2)
                if (connectPort != null) {
                    if (connectLocked(connectPort.first, connectPort.second, 8000, updateStatus = true)) return@withLock true
                }
                val hinted = hintedConnectPort
                if (hinted in 1..65535) {
                    if (connectLocked(endpoint.first, hinted, 5000, updateStatus = false)) return@withLock true
                    if (connectLocked("127.0.0.1", hinted, 4000, updateStatus = false)) return@withLock true
                }
                if (connectLocked(endpoint.first, endpoint.second + 1, 3000, updateStatus = false)) return@withLock true
                status = "Paired, but the wireless ADB connect port was not found yet. Tap Connect."
                false
            } finally {
                connecting = false
            }
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            setDisconnected("Disconnected")
        }
    }

    fun rememberConnectPort(port: Int) {
        if (port in 1..65535) hintedConnectPort = port
    }

    fun close() {
        runCatching { client?.close() }
        client = null
        connected = false
        if (current === this) current = null
    }

    suspend fun shell(command: String, workdir: String? = null, timeoutMs: Long = 120_000): ShellResult = withContext(Dispatchers.IO) {
        try {
            mutex.withLock {
                if (client == null || !connected) {
                    connecting = true
                    try {
                        autoLocked()
                    } finally {
                        connecting = false
                    }
                }
                val active = client ?: return@withLock ShellResult("", "", -1, status)
                val full = if (workdir.isNullOrBlank()) command else "cd '${workdir.replace("'", "'\\''")}' 2>/dev/null; $command"
                try {
                    active.shell(full, timeoutMs)
                } catch (e: SocketTimeoutException) {
                    setDisconnected("ADB command timed out")
                    ShellResult("", "", -1, "Timed out after ${timeoutMs / 1000}s")
                } catch (e: Exception) {
                    setDisconnected("ADB connection lost: ${e.message ?: e.javaClass.simpleName}")
                    val reconnect = autoLocked()
                    if (!reconnect) return@withLock ShellResult("", "", -1, "ADB connection lost: ${e.message ?: e.javaClass.simpleName}")
                    val next = client ?: return@withLock ShellResult("", "", -1, "ADB connection lost")
                    try {
                        next.shell(full, timeoutMs)
                    } catch (second: Exception) {
                        setDisconnected("ADB connection lost: ${second.message ?: second.javaClass.simpleName}")
                        ShellResult("", "", -1, second.message ?: second.javaClass.simpleName)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ShellResult("", "", -1, e.message ?: e.toString())
        }
    }

    companion object {
        @Volatile
        var current: AdbService? = null
    }
}
