package com.androidcode.app.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

class Tool(
    val name: String,
    val description: String,
    val schema: JSONObject,
    val run: suspend (JSONObject) -> Any,
)

class ToolReply(val text: String, val imageBase64: String? = null, val mime: String = "image/jpeg")

class ToolServer {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "mcp").apply { isDaemon = true } }
    private val tools = linkedMapOf<String, Tool>()
    val token: String = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    val port: Int get() = server?.localPort ?: 0
    val url: String get() = "http://127.0.0.1:$port/mcp"

    fun register(tool: Tool) {
        tools[tool.name] = tool
    }

    fun start(): Int {
        server?.let { return it.localPort }
        val s = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: continue
                pool.execute { handle(c) }
            }
        }
        return s.localPort
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                while (true) {
                    val head = readHead(input) ?: return
                    val lines = head.split("\r\n")
                    val first = lines.first().split(' ')
                    val method = first.getOrNull(0) ?: return
                    val path = first.getOrNull(1) ?: "/"
                    val headers = lines.drop(1).filter { it.contains(':') }
                        .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = ByteArray(length)
                    var at = 0
                    while (at < length) {
                        val n = input.read(body, at, length - at)
                        if (n < 0) return
                        at += n
                    }
                    val keep = !headers["connection"].equals("close", true)
                    if (headers["authorization"] != "Bearer $token") {
                        respond(s, 401, "application/json", """{"error":"unauthorized"}""", keep)
                    } else if (!path.startsWith("/mcp")) {
                        respond(s, 404, "application/json", """{"error":"not found"}""", keep)
                    } else if (method == "GET") {
                        respond(s, 405, "application/json", """{"error":"no stream"}""", keep)
                    } else if (method == "DELETE") {
                        respond(s, 200, "application/json", "{}", keep)
                    } else if (method == "POST") {
                        val text = String(body, Charsets.UTF_8)
                        val reply = runCatching {
                            if (text.trimStart().startsWith("[")) {
                                val arr = JSONArray(text)
                                val out = JSONArray()
                                for (i in 0 until arr.length()) dispatch(arr.getJSONObject(i))?.let { out.put(it) }
                                if (out.length() == 0) null else out.toString()
                            } else dispatch(JSONObject(text))?.toString()
                        }.getOrElse { e -> error(null, -32700, e.message ?: "parse error").toString() }
                        if (reply == null) respond(s, 202, "application/json", "", keep)
                        else respond(s, 200, "application/json", reply, keep)
                    } else {
                        respond(s, 405, "application/json", "{}", keep)
                    }
                    if (!keep) return
                }
            }
        }
    }

    private fun dispatch(req: JSONObject): JSONObject? {
        val id = if (req.has("id")) req.get("id") else null
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()
        if (id == null) return null
        return when (method) {
            "initialize" -> result(id, JSONObject()
                .put("protocolVersion", params.optString("protocolVersion").ifEmpty { "2025-03-26" })
                .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                .put("serverInfo", JSONObject().put("name", "androidcode").put("version", "1.0.0"))
                .put("instructions", "Android device tools from the AndroidCode app: Termux, root, ADB, network and IP changer, device info."))
            "ping" -> result(id, JSONObject())
            "tools/list" -> {
                val arr = JSONArray()
                for (t in tools.values) arr.put(JSONObject().put("name", t.name).put("description", t.description).put("inputSchema", t.schema))
                result(id, JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val tool = tools[name] ?: return error(id, -32602, "Unknown tool: $name")
                val (reply, failed) = try {
                    runBlocking { tool.run(args) } to false
                } catch (e: Exception) {
                    (e.message ?: e.toString()) to true
                }
                val content = JSONArray()
                when (reply) {
                    is ToolReply -> {
                        content.put(JSONObject().put("type", "text").put("text", reply.text.take(100_000)))
                        reply.imageBase64?.let { content.put(JSONObject().put("type", "image").put("data", it).put("mimeType", reply.mime)) }
                    }
                    else -> content.put(JSONObject().put("type", "text").put("text", reply.toString().take(100_000)))
                }
                result(id, JSONObject().put("content", content).put("isError", failed))
            }
            "resources/list" -> result(id, JSONObject().put("resources", JSONArray()))
            "prompts/list" -> result(id, JSONObject().put("prompts", JSONArray()))
            else -> error(id, -32601, "Method not found: $method")
        }
    }

    private fun result(id: Any, r: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", r)

    private fun error(id: Any?, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", message))

    private fun respond(s: Socket, code: Int, type: String, body: String, keep: Boolean) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) { 200 -> "OK"; 202 -> "Accepted"; 401 -> "Unauthorized"; 404 -> "Not Found"; else -> "Method Not Allowed" }
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: ${if (keep) "keep-alive" else "close"}\r\n\r\n"
        val out = s.getOutputStream()
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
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
        return buf.toString("ISO-8859-1").trimEnd()
    }

    companion object {
        fun schema(vararg props: Triple<String, String, String>, required: List<String> = emptyList()): JSONObject {
            val p = JSONObject()
            for ((name, type, desc) in props) p.put(name, JSONObject().put("type", type).put("description", desc))
            return JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(required))
        }
    }
}
