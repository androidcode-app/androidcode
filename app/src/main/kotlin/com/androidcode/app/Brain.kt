package com.androidcode.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidcode.app.data.Ask
import com.androidcode.app.data.Integration
import com.androidcode.app.data.Message
import com.androidcode.app.data.Model
import com.androidcode.app.data.Part
import com.androidcode.app.data.Prefs
import com.androidcode.app.data.Session
import com.androidcode.app.data.jsonOf
import com.androidcode.app.data.objects
import com.androidcode.app.data.str
import com.androidcode.app.engine.Api
import com.androidcode.app.engine.ApiError
import com.androidcode.app.engine.ClaudeCode
import com.androidcode.app.engine.Engine
import com.androidcode.app.data.Profiles
import com.androidcode.app.engine.Installer
import com.androidcode.app.mcp.Tool
import com.androidcode.app.mcp.ToolServer
import com.androidcode.app.net.Infinite
import com.androidcode.app.adb.AdbPairingService
import com.androidcode.app.adb.AdbService
import com.androidcode.app.control.Control
import com.androidcode.app.shell.Root
import com.androidcode.app.shell.Termux
import com.androidcode.app.engine.EngineService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking

class Brain(app: Application) : AndroidViewModel(app) {
    private val ctx: Application get() = getApplication()
    val engine = Engine(app)
    val api = Api(engine)
    val claude = ClaudeCode(app, engine)
    val termux = Termux(app)
    val infinite = Infinite(app, termux) { prefs }
    val tools = ToolServer()
    private val ownDir get() = File(engine.home, ".config/androidcode")
    val autoJb = Profiles(app, "autojb", File(File(app.filesDir, "home"), ".config/androidcode/autojb.md"))
    val presets = Profiles(app, "presets", File(File(app.filesDir, "home"), ".config/androidcode/preset.md"))
    var profilesVersion by mutableStateOf(0)
        private set

    var installing by mutableStateOf(false)
        private set
    var installProgress by mutableStateOf(0f)
        private set
    var engineVersion by mutableStateOf<String?>(null)
        private set
    var rootGranted by mutableStateOf<Boolean?>(null)
        private set
    private val probes = java.util.Collections.synchronizedSet(HashSet<String>())
    private val recovering = java.util.Collections.synchronizedSet(HashSet<String>())
    private val recoveries = HashMap<String, MutableList<Long>>()
    private val recoveryJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val recoveryStarted = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val probeErrors = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val blockedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val chatTests = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<com.androidcode.app.net.ProbeResult>>()

    init {
        engine.extraEnv = {
            claude.env() + infinite.proxyEnv() + rootEnv() + mapOf("OPENCODE_CONFIG_CONTENT" to builtIn())
        }
        engine.beforeStart = {
            claude.writeResolv()
            writePrompt()
            autoJb.write()
            presets.write()
        }
    }

    var engineError by mutableStateOf<String?>(null)
        private set
    val ready get() = engineError == ""

    var prefs by mutableStateOf(Prefs.load(app))
        private set
    val adb = AdbService(app, { prefs }) { host, port, mode ->
        viewModelScope.launch { update { it.copy(adbHost = host, adbPort = port, adbMode = mode) } }
    }
    var integrations by mutableStateOf<List<Integration>>(emptyList())
        private set
    var models by mutableStateOf<List<Model>>(emptyList())
        private set
    var defaultModel by mutableStateOf<String?>(null)
        private set
    val sessions = mutableStateListOf<Session>()
    var open by mutableStateOf<String?>(null)
        private set
    var messages by mutableStateOf<List<Message>>(emptyList())
        private set
    val busy = mutableStateMapOf<String, Boolean>()
    private val stopped = java.util.Collections.synchronizedSet(HashSet<String>())
    var asks by mutableStateOf<List<Ask>>(emptyList())
        private set
    var forms by mutableStateOf<List<JSONObject>>(emptyList())
        private set

    var notice by mutableStateOf<String?>(null)

    val screens = mutableStateListOf<String>()
    var shared by mutableStateOf<Pair<String, List<String>>?>(null)

    private class Live(val message: String, val reasoning: Boolean, val ordinal: Int, val text: String)
    private val live = mutableStateListOf<Live>()
    private var refetchMessages: Job? = null
    private var refetchSessions: Job? = null

    init {
        infinite.start()
        tools.start()
        registerTools()
        registerControlTools()
        viewModelScope.launch(Dispatchers.IO) { runCatching { com.androidcode.app.data.Storage.tidy(ctx) } }
        viewModelScope.launch { boot() }
        viewModelScope.launch(Dispatchers.IO) { if (Root.present()) rootGranted = Root.check() else rootGranted = false }
        viewModelScope.launch(Dispatchers.IO) {
            delay(600)
            if (prefs.adbAutoConnect && prefs.adbSource != "shizuku") adb.autoConnect()
        }
        runCatching { com.androidcode.app.shell.ShizukuShell.listen() }
    }

    fun adbAutoConnect() {
        if (prefs.adbSource == "shizuku") { runCatching { com.androidcode.app.shell.ShizukuShell.refresh(ctx) }; return }
        if (!prefs.adbAutoConnect || adb.connected || adb.connecting) return
        viewModelScope.launch(Dispatchers.IO) { adb.autoConnect() }
    }

    fun adbConnect(host: String? = null, port: Int? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!host.isNullOrBlank() && port != null && port in 1..65535) adb.connectTo(host.trim(), port)
            else adb.autoConnect()
        }
    }

    fun adbDisconnect() {
        viewModelScope.launch(Dispatchers.IO) { adb.disconnect() }
    }

    fun startAdbAutoPair() {
        viewModelScope.launch {
            val ok = AdbPairingService.startAutoPair(ctx, rootGranted == true)
            if (!ok) notice = "Turn on AndroidCode ADB pairing in Accessibility, come back to AndroidCode and tap Auto pair again."
        }
    }

    private suspend fun boot() {
        engineError = null
        engine.externalUrl = prefs.externalUrl.takeIf { it.isNotBlank() }
        engine.externalPassword = prefs.externalPassword
        if (!engine.external && !Installer.installed(ctx)) {
            if (!installEngine(prefs.engineVersion.ifBlank { Installer.DEFAULT_VERSION })) return
        }
        engineVersion = if (engine.external) "external" else Installer.version(ctx)
        try {
            engine.start()
        } catch (e: Exception) {
            engineError = e.message ?: e.toString()
            return
        }
        engineError = ""
        viewModelScope.launch { listen() }
        refreshAll()
        if (prefs.netMode != "direct") viewModelScope.launch { applyMode(prefs.netMode) }
    }

    suspend fun installEngine(version: String): Boolean {
        installing = true
        installProgress = 0f
        engineError = null
        return try {
            Installer.install(ctx, version) { done, total ->
                if (total > 0) installProgress = done.toFloat() / total
            }
            engineVersion = version
            update { it.copy(engineVersion = version) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            engineError = "Could not download the opencode engine $version: ${e.message ?: e}"
            false
        } finally {
            installing = false
        }
    }

    fun reinstallEngine(version: String) {
        engine.stop()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Installer.remove(ctx) }
            update { it.copy(engineVersion = version) }
            boot()
        }
    }

    fun restart() {
        engine.stop()
        viewModelScope.launch { boot() }
    }

    override fun onCleared() {
        engine.stop()
        tools.stop()
        EngineService.stop(ctx)
        adb.close()
        kotlinx.coroutines.runBlocking { runCatching { infinite.shutdown() } }
    }

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice = e.message ?: e.toString()
        }
    }

    suspend fun refreshAll() {
        guard { loadProviders() }
        guard { loadSessions() }
        guard { loadAsks() }
    }

    suspend fun loadProviders() {
        integrations = api.get("/api/integration").optJSONArray("data").objects().map { Integration.from(it) }
            .sortedBy { it.name.lowercase() }
        models = api.get("/api/model").optJSONArray("data").objects().map { Model.from(it) }
            .sortedWith(compareBy<Model> { it.provider }.thenByDescending { it.released })
        defaultModel = runCatching { api.get("/api/model/default").optJSONObject("data") }.getOrNull()
            ?.let { "${it.str("providerID")}/${it.str("id")}" }
    }

    private suspend fun loadSessions() {
        val list = api.get("/api/session?limit=1000").optJSONArray("data").objects()
            .filter { it.str("parentID") == null && it.str("id") !in probes }
            .map { Session.from(it) }
        sessions.clear()
        sessions.addAll(list.sortedByDescending { it.updated })
        for (s in list) {
            if (!s.busy) stopped.remove(s.id)
            busy[s.id] = s.busy && s.id !in stopped
        }
        updateService()
    }

    private suspend fun loadMessages(id: String) {
        val raw = api.get("/api/session/$id/message?limit=200").optJSONArray("data").objects()
        val list = withContext(Dispatchers.IO) { raw.mapNotNull { Message.from(it, ::attachment) }.reversed() }
        if (open == id) messages = list
    }

    private fun attachment(message: String, index: Int, f: JSONObject): String? {
        f.optJSONObject("source")?.str("uri")?.takeIf { it.startsWith("file://") }?.removePrefix("file://")
            ?.let { if (File(it).exists()) return it }
        val data = f.str("data") ?: f.str("uri")?.takeIf { it.startsWith("data:") && it.contains(";base64,") }
            ?.substringAfter(";base64,")?.takeIf { it.isNotEmpty() } ?: return null
        val name = (f.str("name") ?: f.str("filename"))?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: ("file_$index" + when (f.str("mime")) { "image/png" -> ".png"; "image/jpeg" -> ".jpg"; "image/webp" -> ".webp"; else -> "" })
        val out = File(ctx.cacheDir, "attachments/${message}_$index/$name")
        if (!out.exists()) runCatching {
            out.parentFile?.mkdirs()
            out.writeBytes(android.util.Base64.decode(data, android.util.Base64.DEFAULT))
        }
        return out.absolutePath.takeIf { out.exists() }
    }

    private suspend fun loadAsks() {
        asks = api.get("/api/permission/request").optJSONArray("data").objects().map { Ask.from(it) }
        val id = open
        forms = if (id == null) emptyList() else runCatching {
            api.get("/api/session/$id/form").optJSONArray("data").objects()
        }.getOrDefault(emptyList())
    }

    private fun soonMessages(settled: Boolean = false) {
        val id = open ?: return
        refetchMessages?.cancel()
        refetchMessages = viewModelScope.launch {
            delay(120)
            guard { loadMessages(id) }

            if (settled && busy[id] != true) live.clear()
        }
    }

    private fun soonSessions() {
        refetchSessions?.cancel()
        refetchSessions = viewModelScope.launch {
            delay(300)
            guard { loadSessions() }
        }
    }

    private suspend fun listen() {
        while (true) {
            try {
                api.events { e -> viewModelScope.launch { onEvent(e) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(1000)
            if (!engine.running) {
                engineError = "opencode stopped" + "\n" + engine.log.readText().takeLast(1200)
                return
            }
            guard { loadSessions() }
            soonMessages()
        }
    }

    private fun onEvent(e: JSONObject) {
        val type = e.str("type") ?: return
        val data = e.optJSONObject("data") ?: e.optJSONObject("properties") ?: JSONObject()
        val sid = data.str("sessionID")
        if (sid != null) chatTests[sid]?.let { wait ->
            val err = data.optJSONObject("error")
            when {
                (type == "session.step.failed" || type == "session.error" || type == "session.retry.scheduled" ||
                    type == "session.execution.failed") && isLimit(err?.str("type"), err?.str("message")) ->
                    wait.complete(com.androidcode.app.net.ProbeResult(false, true))
                type == "session.text.delta" || type == "session.reasoning.delta" || type.startsWith("session.tool") ||
                    type == "session.step.finished" || type == "session.step.completed" ->
                    wait.complete(com.androidcode.app.net.ProbeResult(true, false))
                type == "session.step.failed" || type == "session.error" || type == "session.execution.failed" ->
                    wait.complete(com.androidcode.app.net.ProbeResult(false, false, err?.str("message") ?: err?.str("type") ?: type))
                type.startsWith("session.execution.") && type != "session.execution.started" ->
                    wait.complete(com.androidcode.app.net.ProbeResult(true, false))
            }
            if (type == "session.step.failed" || type == "session.error" || type == "session.retry.scheduled" || type == "session.execution.failed") return
        }
        if (sid != null && sid in probes) {
            if (type == "session.step.failed" || type == "session.error" || type == "session.retry.scheduled") {
                val err = data.optJSONObject("error")
                probeErrors[sid] = if (isLimit(err?.str("type"), err?.str("message"))) LIMIT_ERROR else (err?.str("message") ?: err?.str("type") ?: type)
            }
            return
        }
        if (sid != null && sid in stopped && (type.startsWith("session.execution.") || type == "session.step.failed" || type == "session.error" || type == "session.retry.scheduled")) {
            return
        }
        if (sid != null && (type == "session.step.failed" || type == "session.error" || type == "session.retry.scheduled")) {
            val err = data.optJSONObject("error")
            if (isLimit(err?.str("type"), err?.str("message"))) onLimit(sid, retrying = type == "session.retry.scheduled")
        }
        when {
            type == "session.text.delta" || type == "session.reasoning.delta" -> {
                if (sid != open) return
                val message = data.str("assistantMessageID") ?: return
                val reasoning = type == "session.reasoning.delta"
                val ordinal = data.optInt("ordinal")
                val delta = data.str("delta") ?: ""
                val at = live.indexOfFirst { it.message == message && it.reasoning == reasoning && it.ordinal == ordinal }
                if (at < 0) live += Live(message, reasoning, ordinal, delta)
                else live[at] = Live(message, reasoning, ordinal, live[at].text + delta)
                return
            }
            type == "session.execution.started" && sid != null -> {
                stopped.remove(sid)
                busy[sid] = true
                updateService()
            }
            type.startsWith("session.execution.") && sid != null -> {
                stopped.remove(sid)
                busy[sid] = false
                updateService()
                soonSessions()
                if (sid == open) { soonMessages(settled = true); return }
            }
            type == "session.created" || type == "session.renamed" || type == "session.deleted" ||
                type == "session.model.selected" -> soonSessions()
            type.startsWith("session.inbox.") && sid != null && sid == open -> viewModelScope.launch { loadQueued(sid) }
            type == "session.tool.progress" && sid != null -> {
                val shell = data.optJSONObject("metadata")?.str("shellID")
                val call = data.str("id")
                if (shell != null && call != null && shellPolls[call] == null) shellPolls[call] = viewModelScope.launch { pollShell(sid, call, shell) }
            }
            (type == "session.tool.success" || type == "session.tool.failed") && sid != null -> {
                data.str("id")?.let { call -> shellPolls.remove(call)?.cancel() }
            }
            type.startsWith("permission.") || type.startsWith("form.") || type.startsWith("session.form") -> {
                viewModelScope.launch { guard { loadAsks() } }
            }
            type.startsWith("integration.") || type.startsWith("credential.") || type.startsWith("config.") ||
                type.startsWith("provider.") || type.startsWith("model.") || type.startsWith("catalog.") -> {
                viewModelScope.launch { guard { loadProviders() } }
            }
        }
        if (sid != null && sid == open && type.startsWith("session.")) soonMessages()
    }

    private fun updateService() {
        if (busy.values.any { it }) EngineService.start(ctx) else EngineService.stop(ctx)
    }

    fun shown(): List<Message> {
        if (live.isEmpty()) return messages
        val byMessage = live.toList().groupBy { it.message }
        fun part(l: Live): Part = if (l.reasoning) Part.Reasoning(l.text, 0) else Part.Text(l.text)
        val out = messages.map { m ->
            val pieces = byMessage[m.id] ?: return@map m
            val parts = m.parts.toMutableList()
            for (l in pieces) {

                val same = parts.withIndex().filter { (_, p) -> if (l.reasoning) p is Part.Reasoning else p is Part.Text }
                val stored = same.getOrNull(l.ordinal)
                if (stored == null) parts += part(l)
                else {
                    val old = when (val p = stored.value) { is Part.Text -> p.text; is Part.Reasoning -> p.text; else -> "" }
                    if (old.length < l.text.length) parts[stored.index] = part(l)
                }
            }
            Message(m.id, m.role, parts = parts, model = m.model, error = m.error, errorType = m.errorType, tokensIn = m.tokensIn,
                tokensOut = m.tokensOut, done = m.done, contextTokens = m.contextTokens)
        }.toMutableList()
        for ((id, pieces) in byMessage) if (out.none { it.id == id }) {
            out += Message(id, "assistant", parts = pieces.map { part(it) }, done = false)
        }
        return out
    }

    fun model(ref: String?) = models.firstOrNull { it.ref == ref }

    fun providerName(id: String) = integrations.firstOrNull { it.id == id }?.name ?: id

    fun session(id: String? = open) = sessions.firstOrNull { it.id == id }

    fun currentModel(): Model? = model(session()?.model) ?: model(prefs.model) ?: model(defaultModel) ?: models.firstOrNull()

    fun variantOf(m: Model) = prefs.variants[m.ref]?.takeIf { it in m.variants } ?: ""

    fun update(change: (Prefs) -> Prefs) {
        prefs = change(prefs)
        val now = prefs
        viewModelScope.launch(Dispatchers.IO) { Prefs.save(ctx, now) }
    }

    private fun ref(m: Model) = jsonOf("id" to m.id, "providerID" to m.provider, "variant" to variantOf(m).ifEmpty { null })

    fun pick(m: Model) {
        update { it.copy(model = m.ref, recent = (listOf(m.ref) + it.recent.filter { r -> r != m.ref }).take(8)) }
        val id = open ?: return
        viewModelScope.launch { guard { api.post("/api/session/$id/model", jsonOf("model" to ref(m))); loadSessions() } }
    }

    fun setVariant(m: Model, v: String) {
        update { it.copy(variants = if (v.isEmpty()) it.variants - m.ref else it.variants + (m.ref to v)) }
        val id = open ?: return
        if (session()?.model == m.ref) viewModelScope.launch { guard { api.post("/api/session/$id/model", jsonOf("model" to ref(m))) } }
    }

    fun agentFor(m: Model) = "build"

    fun favourite(m: Model) = update {
        it.copy(favourites = if (m.ref in it.favourites) it.favourites - m.ref else it.favourites + m.ref)
    }

    var fresh by mutableStateOf(0)
        private set

    fun openSession(id: String?) {
        if (id == null) fresh++
        open = id
        messages = emptyList()
        queued = emptyList()
        live.clear()
        if (id != null) viewModelScope.launch { guard { loadMessages(id); loadAsks(); loadQueued(id) } }
    }

    fun rename(s: Session, title: String) = viewModelScope.launch {
        guard { api.call("PATCH", "/api/session/${s.id}", jsonOf("title" to title.trim())); loadSessions() }
    }

    fun delete(s: Session) = viewModelScope.launch {
        guard {
            api.delete("/api/session/${s.id}")
            if (open == s.id) openSession(null)
            loadSessions()
        }
    }

    fun send(text: String, pictures: List<String>, now: Boolean = false) {
        val m = currentModel() ?: return
        open?.let { clearRecovery(it) }
        val local = Message(
            id = "local-" + UUID.randomUUID().toString(),
            role = "user",
            text = text.trim(),
            files = pictures.filter { File(it).exists() },
            parts = listOf(Part.Text(text.trim())),
            model = m.ref,
            done = true,
        )
        val target = open
        val queuing = target != null && busy[target] == true && !now
        if (!queuing) messages = messages + local
        viewModelScope.launch {
            guard {
                var id = target
                if (id == null) {
                    val dir = folder()
                    id = api.post("/api/session", jsonOf("model" to ref(m), "agent" to agentFor(m),
                        "location" to jsonOf("directory" to dir.absolutePath))).getJSONObject("data").getString("id")
                    open = id
                    live.clear()
                    messages = listOf(local)
                } else {
                    if (busy[id] != true && (session(id)?.model != m.ref || session(id)?.variant.orEmpty() != variantOf(m))) {
                        api.post("/api/session/$id/model", jsonOf("model" to ref(m)))
                    }
                    if (busy[id] != true && session(id)?.agent != null && session(id)?.agent != agentFor(m)) {
                        runCatching { api.post("/api/session/$id/agent", jsonOf("agent" to agentFor(m))) }
                    }
                }
                prompt(id, text, pictures, forceNow = now)
                loadSessions()
                loadMessages(id)
                loadQueued(id)
            }
        }
    }

    fun clearRecovery(id: String) {
        blockedUntil.remove(id)
        stopped.remove(id)
        recovering.remove(id)
        recoveryJobs.remove(id)?.cancel()
        recoveryStarted.remove(id)
        synchronized(recoveries) { recoveries.remove(id) }
        probeErrors.clear()
    }

    fun setAutoRotate(on: Boolean) {
        update { it.copy(autoRotate = on) }
        blockedUntil.clear()
        recovering.clear()
        for ((_, job) in recoveryJobs) job.cancel()
        recoveryJobs.clear()
        recoveryStarted.clear()
        synchronized(recoveries) { recoveries.clear() }
        probeErrors.clear()
        infinite.clearCooldown()
    }

    private suspend fun prompt(id: String, text: String, pictures: List<String>, forceNow: Boolean = false) {
        val files = JSONArray()
        for (p in pictures) files.put(jsonOf("uri" to "file://$p", "name" to File(p).name))
        val delivery = if (busy[id] != true) null else if (forceNow) "steer" else "queue"
        stopped.remove(id)
        busy[id] = true
        updateService()
        try {
            api.post("/api/session/$id/prompt", jsonOf("text" to text.trim(), "files" to files.takeIf { it.length() > 0 },
                "delivery" to delivery))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            busy[id] = false
            updateService()
            throw e
        }
    }

    fun stop() {
        val id = open ?: return
        clearRecovery(id)
        stopped += id
        busy[id] = false
        live.clear()
        updateService()
        soonMessages(settled = true)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { api.interrupt(id) }
            guard { loadSessions() }
            guard { if (id == open) loadMessages(id) }
        }
    }

    fun resend(user: Message, text: String = user.text, session: String? = open) {
        val id = session ?: return
        clearRecovery(id)
        viewModelScope.launch {
            guard {
                api.post("/api/session/$id/revert/stage", jsonOf("messageID" to user.id))
                api.post("/api/session/$id/revert/commit")
                if (id == open) live.clear()
                prompt(id, text, user.files.filter { File(it).exists() })
                if (id == open) loadMessages(id)
            }
        }
    }

    fun again() {
        val last = messages.lastOrNull { it.user } ?: return
        resend(last)
    }

    fun sendNow() {
        val id = open ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { api.interrupt(id) }
        }
    }

    fun rewind(user: Message, session: String? = open) {
        val id = session ?: return
        viewModelScope.launch {
            guard {
                api.post("/api/session/$id/revert/stage", jsonOf("messageID" to user.id))
                api.post("/api/session/$id/revert/commit")
                if (id == open) {
                    live.clear()
                    loadMessages(id)
                }
                loadSessions()
            }
        }
    }

    fun reply(ask: Ask, decision: String) = viewModelScope.launch {
        guard {
            api.post("/api/session/${ask.session}/permission/${ask.id}/reply", jsonOf("decision" to decision))
            loadAsks()
        }
    }

    fun answer(form: JSONObject, answer: JSONObject) = viewModelScope.launch {
        guard {
            api.post("/api/session/${form.str("sessionID")}/form/${form.str("id")}/reply", jsonOf("answer" to answer))
            loadAsks()
        }
    }

    fun dismiss(form: JSONObject) = viewModelScope.launch {
        guard {
            api.delete("/api/session/${form.str("sessionID")}/form/${form.str("id")}")
            loadAsks()
        }
    }

    suspend fun exportSession(id: String, to: Uri) {
        val data = api.get("/api/experimental/session/$id/export").getJSONObject("data")
        withContext(Dispatchers.IO) {
            ctx.contentResolver.openOutputStream(to, "wt")!!.use { it.write(data.toString(1).toByteArray()) }
        }
    }

    fun importSession(from: Uri) = viewModelScope.launch {
        guard {
            val text = withContext(Dispatchers.IO) {
                ctx.contentResolver.openInputStream(from)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            }
            val o = JSONObject(text).let { it.optJSONObject("data") ?: it }
            if (!o.has("info") || !o.has("messages")) error("This isn't an opencode chat export")
            val body = jsonOf("info" to o.getJSONObject("info"), "messages" to o.getJSONArray("messages"),
                "location" to jsonOf("directory" to folder().absolutePath))
            val made = try {
                api.post("/api/experimental/session/import", body)
            } catch (e: com.androidcode.app.engine.ApiError) {
                if (e.code == 409) error("This chat is already in the app") else throw e
            }
            loadSessions()
            made.optJSONObject("data")?.str("id")?.let { openSession(it) }
        }
    }

    suspend fun connectKey(integration: String, key: String) {
        api.post("/api/integration/${Api.enc(integration)}/connect/key", jsonOf("key" to key.trim()))
        loadProviders()
    }

    suspend fun disconnect(integration: String) {
        val creds = api.get("/api/credential").optJSONArray("data").objects().filter { it.str("integrationID") == integration }
        for (c in creds) api.delete("/api/credential/${Api.enc(c.str("id") ?: continue)}")
        loadProviders()
    }

    suspend fun oauth(integration: String, method: String?): JSONObject =
        api.post("/api/integration/${Api.enc(integration)}/connect/oauth", jsonOf("methodID" to method)).getJSONObject("data")

    suspend fun oauthStatus(integration: String, attempt: String): String =
        api.get("/api/integration/${Api.enc(integration)}/connect/oauth/${Api.enc(attempt)}").optJSONObject("data")?.str("status") ?: "pending"

    suspend fun oauthComplete(integration: String, attempt: String, code: String) {
        api.post("/api/integration/${Api.enc(integration)}/connect/oauth/${Api.enc(attempt)}/complete", jsonOf("code" to code.trim()))
    }

    suspend fun connectClaude() {
        api.post("/api/integration/${ClaudeCode.ID}/connect/external", jsonOf("methodID" to ClaudeCode.METHOD))

        repeat(20) {
            loadProviders()
            if (models.any { it.provider == ClaudeCode.ID }) return
            delay(1500)
        }
    }

    suspend fun opencodeLimits(): JSONObject? = api.get("/api/experimental/usage/limits").optJSONObject("data")

    val skillsDir get() = File(engine.config, "skills")

    suspend fun skills(): List<JSONObject> = api.get("/api/skill").optJSONArray("data").objects()

    suspend fun mcpServers(): List<JSONObject> = api.get("/api/mcp").optJSONArray("data").objects()

    suspend fun installSkill(uri: Uri, name: String) {
        withContext(Dispatchers.IO) {
            val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (name.endsWith(".zip", true) || (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())) {
                val entries = mutableListOf<Pair<String, ByteArray>>()
                java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        if (!e.isDirectory && !e.name.contains("..")) entries += e.name to z.readBytes()
                    }
                }
                val skill = entries.map { it.first }.filter { it.substringAfterLast('/') == "SKILL.md" }.minByOrNull { it.count { c -> c == '/' } }
                    ?: error("There's no SKILL.md in the archive")
                val root = skill.substringBeforeLast('/', "")
                val folder = File(skillsDir, root.substringAfterLast('/').ifEmpty { name.substringBeforeLast('.') })
                folder.deleteRecursively()
                for ((path, data) in entries) {
                    if (root.isNotEmpty() && !path.startsWith("$root/")) continue
                    val out = File(folder, path.removePrefix(if (root.isEmpty()) "" else "$root/"))
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                }
            } else {
                val text = bytes.toString(Charsets.UTF_8)
                val title = Regex("(?m)^name:\\s*[\"']?([^\"'\\n]+)").find(text)?.groupValues?.get(1)?.trim()
                    ?: name.substringBeforeLast('.').takeIf { it != "SKILL" } ?: "skill"
                val folder = File(skillsDir, title.lowercase().replace(Regex("[^a-z0-9._-]+"), "-"))
                folder.mkdirs()
                File(folder, "SKILL.md").writeText(text)
            }
        }
        reload()
    }

    fun removable(skillPath: String) = File(skillPath).absolutePath.startsWith(skillsDir.absolutePath + "/")

    suspend fun removeSkill(skillPath: String) {
        if (!removable(skillPath)) return
        withContext(Dispatchers.IO) { File(skillPath).parentFile?.deleteRecursively() }
        reload()
    }

    private suspend fun readConfig(): JSONObject = withContext(Dispatchers.IO) {
        val text = configFile.takeIf { it.exists() }?.readText().orEmpty()
        if (text.isBlank()) JSONObject().put("\$schema", "https://opencode.ai/config.json")
        else JSONObject(text.lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n"))
    }

    suspend fun addMcp(name: String, server: JSONObject) {
        val c = readConfig()
        val mcp = c.optJSONObject("mcp") ?: JSONObject().also { c.put("mcp", it) }
        mcp.put(name, server)
        saveConfig(c.toString(2))
    }

    suspend fun removeMcp(name: String) {
        val c = readConfig()
        c.optJSONObject("mcp")?.remove(name)
        saveConfig(c.toString(2))
    }

    private val promptFile get() = File(ownDir, "androidcode.md")

    private val promptDir get() = File(ctx.filesDir, "prompts")

    fun defaultPrompt(name: String) = ctx.assets.open(name).use { it.readBytes().toString(Charsets.UTF_8) }

    fun promptEdited(name: String) = File(promptDir, name).exists()

    private fun asset(name: String) = File(promptDir, name).takeIf { it.exists() }?.readText() ?: defaultPrompt(name)

    fun promptText(name: String) = asset(name)

    fun savePromptText(name: String, text: String) {
        promptDir.mkdirs()
        File(promptDir, name).writeText(text)
        runCatching { writePrompt() }
    }

    fun resetPromptText(name: String) {
        File(promptDir, name).delete()
        runCatching { writePrompt() }
    }

    var wallpaperVersion by mutableStateOf(0)
        private set
    val wallpaperFile get() = File(ctx.filesDir, "wallpaper.jpg")

    suspend fun setWallpaper(uri: Uri) {
        withContext(Dispatchers.IO) {
            val bmp = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                val side = maxOf(info.size.width, info.size.height)
                if (side > 2400) { val k = 2400f / side; d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt()) }
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            } else ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            wallpaperFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        update { it.copy(wallpaper = true) }
        wallpaperVersion++
    }

    fun removeWallpaper() {
        wallpaperFile.delete()
        update { it.copy(wallpaper = false) }
        wallpaperVersion++
    }

    suspend fun importFile(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val type = ctx.contentResolver.getType(uri).orEmpty()
            if (type.startsWith("image/") && !type.contains("gif")) return@runCatching importPicture(uri)
            var name = "file"
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
            name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val dir = File(ctx.filesDir, "media/" + UUID.randomUUID().toString().take(8)).apply { mkdirs() }
            val out = File(dir, name)
            ctx.contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
            out.absolutePath
        }.getOrNull()
    }

    fun shareUri(path: String): Uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(path))

    suspend fun saveToDownloads(path: String): String = withContext(Dispatchers.IO) {
        val src = File(path)
        if (!src.exists()) error("The file is gone")
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(src.extension.lowercase()) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, src.name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/AndroidCode")
            }
            val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not save")
            ctx.contentResolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
        } else {
            val dir = File(phone, "Download/AndroidCode").apply { mkdirs() }
            src.copyTo(File(dir, src.name), overwrite = true)
        }
        "Download/AndroidCode/${src.name}"
    }

    fun setDeviceControl(on: Boolean) {
        update { it.copy(deviceControl = on) }
        runCatching { writePrompt() }
    }

    private fun writePrompt() {
        ownDir.mkdirs()
        val parts = mutableListOf(asset("androidcode.md"))
        parts += asset("privileged.md")
        parts += if (rootShellActive) asset("root-shell.md") else asset("android.md")
        parts += asset("tools.md")
        if (prefs.deviceControl) parts += asset("device-control.md")
        promptFile.writeText(parts.joinToString("\n\n"))
    }

    val rootShellActive get() = prefs.rootShell && rootGranted == true

    private fun rootEnv(): Map<String, String> =
        if (rootShellActive) mapOf("SHELL" to "${engine.libs}/libroot.so", "AC_SU" to Root.su) else emptyMap()

    private fun builtIn(): String {
        val o = jsonOf("instructions" to JSONArray().put(promptFile.absolutePath).put(File(ownDir, "autojb.md").absolutePath)
            .put(File(ownDir, "preset.md").absolutePath))
        o.put("agents", jsonOf("chat" to jsonOf(
            "description" to "Conversation without tools",
            "mode" to "primary",
            "permissions" to JSONArray().put(jsonOf("action" to "*", "resource" to "*", "effect" to "deny")),
        )))
        if (tools.port > 0) o.put("mcp", jsonOf("androidcode" to jsonOf(
            "type" to "remote",
            "url" to tools.url,
            "headers" to jsonOf("Authorization" to "Bearer ${tools.token}"),
        )))
        return o.toString()
    }

    val phone: File get() = android.os.Environment.getExternalStorageDirectory()

    var filesGranted by mutableStateOf(allFiles())
        private set

    fun checkFiles() { filesGranted = allFiles() }

    private fun allFiles() = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()

    fun folder(): File {
        val f = prefs.folder.takeIf { it.isNotBlank() }?.let { File(it) }
        return if (f != null && (filesGranted || rootShellActive) && (f.isDirectory || f.mkdirs())) f else engine.workspace
    }

    fun folderLabel(path: String?): String = when {
        path == null || path == engine.workspace.absolutePath -> "App folder"
        path.startsWith("/storage/") && !path.startsWith(phone.absolutePath) -> path.removePrefix("/storage/")
        path == phone.absolutePath -> "Phone storage"
        path.startsWith(phone.absolutePath + "/") -> path.removePrefix(phone.absolutePath + "/")
        else -> path
    }

    val configFile get() = File(engine.config, "opencode.json")
    val rulesFile get() = File(engine.config, "AGENTS.md")

    suspend fun saveConfig(text: String) {
        if (text.isNotBlank()) JSONObject(text.lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n"))
        withContext(Dispatchers.IO) { engine.config.mkdirs(); configFile.writeText(text) }
        reload()
    }

    suspend fun saveRules(text: String) {
        withContext(Dispatchers.IO) { engine.config.mkdirs(); rulesFile.writeText(text) }
        reload()
    }

    suspend fun reload() {
        runCatching { api.post("/api/location/reload") }
        loadProviders()
    }

    suspend fun importPicture(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                    val side = maxOf(info.size.width, info.size.height)
                    if (side > 1568) {
                        val k = 1568f / side
                        d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
                    }
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val raw = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                val side = maxOf(raw.width, raw.height)
                if (side > 1568) Bitmap.createScaledBitmap(raw, raw.width * 1568 / side, raw.height * 1568 / side, true) else raw
            }
            val dir = File(ctx.filesDir, "media").apply { mkdirs() }
            val out = File(dir, UUID.randomUUID().toString() + ".jpg")
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            out.absolutePath
        }.getOrNull()
    }

    var vpnRequest by mutableStateOf<android.content.Intent?>(null)

    fun setMode(mode: String) {
        update { it.copy(netMode = mode) }
        viewModelScope.launch { applyMode(mode) }
    }

    private suspend fun applyMode(mode: String) {
        if ((mode == "warp" || mode == "auto") && infinite.warp.needsPermission() != null) {
            vpnRequest = infinite.warp.needsPermission()
            if (mode == "warp") return
        }
        guard { infinite.select(mode) }
    }

    fun vpnAnswered(granted: Boolean) {
        vpnRequest = null
        if (granted) viewModelScope.launch { guard { infinite.select(prefs.netMode) } }
        else notice = "WARP needs the VPN permission"
    }

    fun changeIp() = viewModelScope.launch { guard { infinite.changeIp() } }

    fun stopNetwork() {
        infinite.stop()
        if (vpnRequest != null) vpnRequest = null
    }

    private fun isLimit(type: String?, message: String?): Boolean {
        if (type == LIMIT_ERROR) return true
        val m = message?.lowercase() ?: return false
        return m.contains("free limit") || m.contains("free usage limit") || m.contains("free tier limit") || m.contains("free-limit")
    }

    private fun onLimit(sid: String, retrying: Boolean) {
        if (!prefs.autoRotate || infinite.mode == "direct") {
            if (infinite.mode == "direct") notice = "Free limit reached. Pick Auto or another route in the network bar to change the IP"
            return
        }
        if ((blockedUntil[sid] ?: 0) > System.currentTimeMillis()) return
        val active = recoveryJobs[sid]
        if (active?.isActive == true) {
            val started = recoveryStarted[sid] ?: 0L
            if (System.currentTimeMillis() - started < 120_000) return
            active.cancel()
            recoveryJobs.remove(sid)
            recoveryStarted.remove(sid)
            recovering.remove(sid)
        } else if (sid in recovering) {
            recovering.remove(sid)
            recoveryStarted.remove(sid)
        }
        if (!recovering.add(sid)) return
        val now = System.currentTimeMillis()
        val times = synchronized(recoveries) { recoveries.getOrPut(sid) { mutableListOf() }.apply { removeAll { now - it > 300_000 }; add(now) } }
        if (times.size > 2) {
            recovering.remove(sid)
            blockedUntil[sid] = now + 600_000
            stopped += sid
            busy[sid] = false
            updateService()
            runCatching { viewModelScope.launch(Dispatchers.IO) { runCatching { api.interrupt(sid) } } }
            notice = "The free limit keeps coming back. Auto-rotate paused for this chat; send a new message to try again."
            return
        }
        val modelRef = session(sid)?.model
        val job = viewModelScope.launch {
            try {
                val ok = infinite.rotateUntil(prefs.attempts, testFirst = false) { testChat(sid) }
                if (!prefs.autoRotate || (blockedUntil[sid] ?: 0) > System.currentTimeMillis() || sid in stopped) return@launch
                if (!ok) {
                    blockedUntil[sid] = System.currentTimeMillis() + 600_000
                    stopped += sid
                    busy[sid] = false
                    updateService()
                    runCatching { api.interrupt(sid) }
                    notice = infinite.status + "\nAuto-rotate paused for this chat; send a new message to try again."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = e.message ?: e.toString()
            } finally {
                if (recoveryJobs[sid] === coroutineContext[Job]) {
                    recoveryJobs.remove(sid)
                    recoveryStarted.remove(sid)
                    recovering.remove(sid)
                }
            }
        }
        recoveryStarted[sid] = System.currentTimeMillis()
        val oldJob = recoveryJobs.put(sid, job)
        if (oldJob !== job) oldJob?.cancel()
    }

    private suspend fun probe(modelRef: String?): com.androidcode.app.net.ProbeResult {
        val m = model(modelRef) ?: currentModel() ?: return com.androidcode.app.net.ProbeResult(false, false, "No model picked")
        val id = runCatching {
            api.post("/api/session", jsonOf("model" to ref(m), "agent" to "build",
                "location" to jsonOf("directory" to engine.workspace.absolutePath))).getJSONObject("data").getString("id")
        }.getOrElse { return com.androidcode.app.net.ProbeResult(false, false, "Could not open a test chat: ${it.message}") }
        probes += id
        try {
            api.post("/api/session/$id/prompt", jsonOf("text" to "Reply with exactly the word: pong"))
            val deadline = System.currentTimeMillis() + 75_000
            while (System.currentTimeMillis() < deadline) {
                delay(1000)
                probeErrors[id]?.let { e ->
                    runCatching { api.post("/api/session/$id/interrupt") }
                    return com.androidcode.app.net.ProbeResult(false, e == LIMIT_ERROR, e.takeIf { it != LIMIT_ERROR })
                }
                val list = api.get("/api/session/$id/message?limit=20").optJSONArray("data").objects().mapNotNull { Message.from(it) }
                val failed = list.firstOrNull { it.error != null }
                if (failed != null) {
                    val limit = isLimit(failed.errorType, failed.error)
                    return com.androidcode.app.net.ProbeResult(false, limit, if (limit) null else failed.error)
                }
                val answered = list.any { msg -> msg.role == "assistant" && msg.parts.any { it is Part.Text && it.text.isNotBlank() } }
                if (answered) return com.androidcode.app.net.ProbeResult(true, false)
            }
            runCatching { api.post("/api/session/$id/interrupt") }
            return com.androidcode.app.net.ProbeResult(false, false, "The free model did not answer in 75 s")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return com.androidcode.app.net.ProbeResult(false, false, e.message ?: e.toString())
        } finally {
            runCatching { api.delete("/api/session/$id") }
            probes -= id
            probeErrors.remove(id)
        }
    }

    private fun assistantHasOutput(raw: JSONObject, msg: JSONObject): Boolean {
        val parts = raw.optJSONArray("parts")?.objects() ?: msg.optJSONArray("content")?.objects() ?: emptyList()
        val tokens = msg.optJSONObject("tokens")
        val tokOut = (tokens?.optLong("output") ?: 0) + (tokens?.optLong("reasoning") ?: 0)
        val hasContent = parts.any { p ->
            val t = p.str("type")
            t == "tool" || ((t == "text" || t == "reasoning") && !p.str("text").isNullOrBlank())
        }
        val hasText = !msg.str("text").isNullOrBlank()
        return tokOut > 0 || hasContent || hasText
    }

    private fun trailingBarrenResumeId(rawMsgs: List<JSONObject>): String? {
        var earliest: String? = null
        for (raw in rawMsgs.asReversed()) {
            val m = raw.optJSONObject("info")?.takeIf { it.length() > 0 } ?: raw
            val type = m.str("type") ?: m.str("role") ?: ""
            val rawText = m.str("text")?.trim().orEmpty()
            val mText = rawText.lowercase()
            when (type) {
                "user" -> {
                    val hasExtras = (m.optJSONArray("files")?.length() ?: 0) > 0 ||
                        (m.optJSONArray("agents")?.length() ?: 0) > 0 ||
                        (m.optJSONArray("skills")?.length() ?: 0) > 0
                    if (mText == "continue" && !hasExtras) continue
                    break
                }
                "synthetic" -> {
                    val auto = m.optJSONObject("metadata")?.optBoolean("autoResume") == true || rawText == AUTO_RESUME_TEXT
                    if (auto) {
                        val id = m.str("id")
                        if (!id.isNullOrBlank()) earliest = id
                        continue
                    }
                    break
                }
                "assistant" -> {
                    if (assistantHasOutput(raw, m)) break
                    val failed = (m.opt("error") != null && m.opt("error") != JSONObject.NULL && m.opt("error") != false) ||
                        (m.opt("retry") != null && m.opt("retry") != JSONObject.NULL && m.opt("retry") != false) ||
                        m.str("finish") == "error"
                    if (failed) continue
                    break
                }
                "idle" -> {
                    val failed = m.str("outcome") == "failed" || (m.opt("error") != null && m.opt("error") != JSONObject.NULL && m.opt("error") != false)
                    if (failed) continue
                    break
                }
                else -> break
            }
        }
        return earliest
    }

    private suspend fun cleanTrailingRetries(sid: String): Boolean {
        val raw = api.get("/api/session/$sid/message?limit=100&order=desc").optJSONArray("data").objects().toMutableList()
        if (raw.isEmpty()) return false
        raw.reverse()
        val target = trailingBarrenResumeId(raw) ?: return false
        return runCatching {
            api.post("/api/session/$sid/revert/stage", jsonOf("messageID" to target, "files" to false))
            api.post("/api/session/$sid/revert/commit")
            true
        }.getOrDefault(false)
    }

    private suspend fun resumeSession(sid: String) {
        cleanTrailingRetries(sid)
        stopped.remove(sid)
        busy[sid] = true
        updateService()
        val sent = runCatching {
            api.post("/api/session/$sid/synthetic", jsonOf("text" to AUTO_RESUME_TEXT, "metadata" to jsonOf("autoResume" to true)))
            true
        }.getOrElse {
            runCatching {
                api.post("/api/session/$sid/prompt", jsonOf("text" to AUTO_RESUME_TEXT))
                true
            }.getOrDefault(false)
        }
        if (!sent) {
            busy[sid] = false
            updateService()
            notice = "Could not resume the chat after changing the IP"
        }
    }

    private suspend fun resume(sid: String) {
        resumeSession(sid)
    }

    private suspend fun testChat(sid: String): com.androidcode.app.net.ProbeResult {
        if (sid in stopped || !prefs.autoRotate) return com.androidcode.app.net.ProbeResult(false, false, "Stopped")
        val wait = kotlinx.coroutines.CompletableDeferred<com.androidcode.app.net.ProbeResult>()
        chatTests[sid] = wait
        try {
            resumeSession(sid)
            return kotlinx.coroutines.withTimeoutOrNull(120_000) { wait.await() }
                ?: com.androidcode.app.net.ProbeResult(false, false, "The chat did not answer in 2 minutes")
        } finally {
            chatTests.remove(sid, wait)
        }
    }

    fun setAutoJb(on: Boolean) { autoJb.setOn(on); profilesVersion++ }
    fun pickAutoJb(name: String) { autoJb.pick(name); profilesVersion++ }
    fun saveAutoJb(name: String, content: String) { autoJb.save(name, content); profilesVersion++ }
    fun removeAutoJb(name: String) { autoJb.remove(name); profilesVersion++ }
    fun setPreset(on: Boolean) { presets.setOn(on); profilesVersion++ }
    fun pickPreset(name: String) { presets.pick(name); profilesVersion++ }
    fun savePreset(name: String, content: String) { presets.save(name, content); profilesVersion++ }
    fun removePreset(name: String) { presets.remove(name); profilesVersion++ }

    fun setFolderFromTree(uri: Uri): String? {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        val path = treeToPath(uri) ?: return null
        update { it.copy(folder = path, folderUri = uri.toString()) }
        return path
    }

    fun treeToPath(uri: Uri): String? {
        val doc = runCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        if (uri.authority == "com.android.externalstorage.documents") {
            val volume = doc.substringBefore(':')
            val rel = doc.substringAfter(':', "")
            val root = if (volume.equals("primary", true)) phone.absolutePath else "/storage/$volume"
            return if (rel.isEmpty()) root else "$root/$rel"
        }
        if (uri.authority == "com.termux.documents") return doc
        if (doc.startsWith("raw:")) return doc.removePrefix("raw:")
        if (doc.startsWith("/")) return doc
        return null
    }

    fun recheckRoot() = viewModelScope.launch(Dispatchers.IO) { rootGranted = Root.check() }

    private fun installed(pkg: String): Boolean = runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun rootManagers(): String = buildList {
        if (installed("me.weishu.kernelsu")) add("KernelSU")
        if (installed("com.resukisu.resukisu")) add("SukiSU")
        if (installed("com.topjohnwu.magisk")) add("Magisk")
        if (installed("me.bmax.apatch")) add("APatch")
        if (installed("df.root")) add("df.root")
    }.joinToString(", ").ifEmpty { "none detected" }

    private fun registerTools() {
        val S = ToolServer.Companion
        tools.register(Tool("device_info",
            "Facts about this exact phone and what AndroidCode can do on it: device model and codename, Android version, app version, root, ADB, accessibility device control, Termux, storage access, network and working folder. Call it before a task that depends on the device, not during ordinary chat.",
            S.schema()) {
            buildString {
                append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
                append("brand: ").append(Build.BRAND).append('\n')
                append("android: ").append(Build.VERSION.RELEASE).append(" (sdk ").append(Build.VERSION.SDK_INT).append(", security patch ").append(if (Build.VERSION.SDK_INT >= 23) Build.VERSION.SECURITY_PATCH else "unknown").append(")\n")
                append("abi: ").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
                append("app: AndroidCode ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                append("root: ").append(when (rootGranted) { true -> "granted"; false -> "not available"; null -> "unknown" }).append('\n')
                append("root managers installed: ").append(rootManagers()).append('\n')
                append("root shell for agent commands: ").append(rootShellActive).append('\n')
                if (prefs.adbSource == "shizuku") append("adb: through Shizuku (").append(runCatching { com.androidcode.app.shell.ShizukuShell.refresh(ctx) }.getOrDefault("unknown")).append(")\n")
                else append("adb: ").append(when { adb.connected -> "connected (${adb.mode}) at ${adb.host}:${adb.port}"; adb.connecting -> "connecting"; else -> adb.status }).append('\n')
                append("adb tools: ").append(prefs.adbTools).append(", auto-connect: ").append(prefs.adbAutoConnect).append('\n')
                append("device control: setting ").append(if (prefs.deviceControl) "on" else "off").append(", accessibility service ").append(if (Control.running) "running" else if (Control.enabledInSettings(ctx)) "enabled but not connected" else "not enabled").append('\n')
                append("termux: ").append(if (!termux.installed) "not installed" else if (termux.permitted) "installed, RUN_COMMAND granted" else "installed, RUN_COMMAND permission missing").append('\n')
                append("network mode: ").append(Infinite.label(infinite.mode)).append(" (active: ").append(Infinite.label(infinite.active)).append(")\n")
                append("exit ip: ").append(infinite.ip ?: "unknown").append('\n')
                append("working folder for new chats: ").append(folder().absolutePath).append('\n')
                append("shared storage: ").append(phone.absolutePath).append(" (all-files access: ").append(filesGranted).append(")\n")
                append("app home: ").append(engine.home.absolutePath)
            }
        })
        tools.register(Tool("termux_run",
            "Run a bash command inside Termux (full Linux userland with pkg/apt, python, node, git, clang...) and return stdout, stderr and exit code. Termux has its own HOME (/data/data/com.termux/files/home); shared storage is at /storage/emulated/0 once termux-setup-storage was run. Install packages with 'pkg install -y NAME'.",
            S.schema(Triple("command", "string", "bash command line"), Triple("workdir", "string", "optional working directory"),
                Triple("timeout_seconds", "integer", "optional, default 120, max 1800"), required = listOf("command"))) { a ->
            if (!prefs.termuxTools) error("Termux tools are turned off in AndroidCode settings")
            termux.run(a.getString("command"), a.optString("workdir").ifBlank { null },
                a.optLong("timeout_seconds", 120).coerceIn(5, 1800) * 1000).text()
        })
        tools.register(Tool("termux_open",
            "Open a visible Termux terminal session that runs a command, for interactive programs or long-running servers the person should watch.",
            S.schema(Triple("command", "string", "bash command line"), Triple("workdir", "string", "optional working directory"), required = listOf("command"))) { a ->
            if (!prefs.termuxTools) error("Termux tools are turned off in AndroidCode settings")
            if (!termux.installed) error("Termux is not installed")
            termux.openInTerminal(a.getString("command"), a.optString("workdir").ifBlank { null })
            "Opened in Termux"
        })
        tools.register(Tool("root_run",
            "Run a shell command as root (su) on the phone and return stdout, stderr and exit code. Only works on rooted phones where AndroidCode was granted superuser. Be careful: root can break the system.",
            S.schema(Triple("command", "string", "shell command line"), Triple("workdir", "string", "optional working directory"),
                Triple("timeout_seconds", "integer", "optional, default 120, max 1800"), required = listOf("command"))) { a ->
            if (!prefs.rootTools) error("Root tools are turned off in AndroidCode settings")
            if (rootGranted != true && !Root.check()) error("Root is not available or was not granted to AndroidCode")
            Root.run(a.getString("command"), a.optString("workdir").ifBlank { null },
                a.optLong("timeout_seconds", 120).coerceIn(5, 1800) * 1000).text()
        })
        tools.register(Tool("adb_run",
            "Run a shell command on the phone through ADB (like adb shell) and return stdout, stderr and exit code. Use only when the person asked for ADB or agreed to it, and prefer root_run when root is available. Works through Shizuku or a manual ADB connection, whichever the person chose in AndroidCode settings.",
            S.schema(Triple("command", "string", "shell command line"), Triple("workdir", "string", "optional working directory"),
                Triple("timeout_seconds", "integer", "optional, default 120, max 1800"), required = listOf("command"))) { a ->
            if (!prefs.adbTools) error("ADB tools are turned off in AndroidCode settings")
            val result = adbRun(a.getString("command"), a.optString("workdir").ifBlank { null },
                a.optLong("timeout_seconds", 120).coerceIn(5, 1800) * 1000)
            if (prefs.adbSource == "shizuku" && result.exitCode == -1 && result.error != null) error(result.error!!)
            if (prefs.adbSource != "shizuku" && !adb.connected && result.exitCode == -1 && result.error != null) {
                error(result.error ?: "ADB is not connected. Ask the person to connect it in AndroidCode > Settings > Termux, root and ADB")
            }
            result.text()
        })
        tools.register(Tool("network_status", "The IP changer state: mode, active route, exit IP, auto-rotate and recent status lines.", S.schema()) {
            buildString {
                append("mode: ").append(infinite.mode).append('\n')
                append("active route: ").append(infinite.active).append('\n')
                append("exit ip: ").append(infinite.ip ?: "unknown").append('\n')
                append("auto-rotate on free limit: ").append(prefs.autoRotate).append('\n')
                append("recent:\n")
                for (n in infinite.notes.take(10)) append("  ").append(n).append('\n')
            }
        })
        tools.register(Tool("change_ip", "Change the exit IP on the current network route (same as the Change IP button). Returns the new IP.", S.schema()) {
            val ok = infinite.changeIp()
            if (ok) "New exit IP: ${infinite.ip ?: "unknown"} via ${Infinite.label(infinite.active)}" else "Could not change the IP: ${infinite.status}"
        })
        tools.register(Tool("set_network_mode",
            "Switch the IP changer mode. Modes: auto, warp, tor, proxy, socks, airplane (root), data (root), direct.",
            S.schema(Triple("mode", "string", "one of auto, warp, tor, proxy, socks, airplane, data, direct"), required = listOf("mode"))) { a ->
            val mode = a.getString("mode").lowercase()
            if (mode !in Infinite.modes) error("Unknown mode $mode")
            if ((mode == "warp") && infinite.warp.needsPermission() != null) error("WARP needs the VPN permission: ask the person to pick WARP in the network bar once")
            update { it.copy(netMode = mode) }
            val ok = infinite.select(mode)
            if (ok) "Mode ${Infinite.label(mode)}: ${infinite.status}" else "Mode ${Infinite.label(mode)} did not connect: ${infinite.status}"
        })
    }

    private fun registerControlTools() {
        val S = ToolServer.Companion
        val C = com.androidcode.app.control.Control
        val O = com.androidcode.app.control.Overlay
        O.onStop = { viewModelScope.launch { for ((sid, on) in busy.toMap()) if (on) runCatching { api.interrupt(sid) } } }
        fun allowed(action: String? = null) {
            if (!prefs.deviceControl) error("Control my device is turned off. Ask the person to turn it on in AndroidCode > Settings > Control my device")
            if (!C.running) error("The accessibility service is not running. Ask the person to open AndroidCode > Settings > Control my device and turn it on")
            if (action != null) O.show(action)
        }
        fun shotReply(shot: com.androidcode.app.control.Shot): com.androidcode.app.mcp.ToolReply {
            val region = shot.left != 0 || shot.top != 0 || shot.regionWidth != shot.width || shot.regionHeight != shot.height
            val map = if (shot.scale < 1f || region)
                "To tap a point you see at image pixel (ix, iy), use screen x = ${shot.left} + ix / ${"%.3f".format(shot.scale)}, y = ${shot.top} + iy / ${"%.3f".format(shot.scale)}."
                else "Image pixels equal screen pixels."
            val area = if (region) "region left=${shot.left} top=${shot.top} width=${shot.regionWidth} height=${shot.regionHeight} of the ${shot.width}x${shot.height} screen"
                else "full screen ${shot.width}x${shot.height}"
            val warn = if (shot.dark) "\nThe image is almost all black: the app on screen probably blocks screenshots (secure window). Use screen_read instead." else ""
            return com.androidcode.app.mcp.ToolReply("Screenshot of the $area. $map\nSaved at ${shot.path}$warn", shot.jpegBase64)
        }
        suspend fun look(note: String): Any {
            C.settle()
            return note + "\n\nScreen now:\n" + runCatching { C.dump(250) }.getOrElse { "(could not read the screen: ${it.message})" }
        }
        tools.register(Tool("screen_read", "Read what is on the phone screen now: every visible element with its text, id, flags and center coordinates in screen pixels. Cheap; use it before tapping.",
            S.schema()) { allowed("Reading the screen"); val (w, h) = C.screenSize(ctx); "screen ${w}x$h\n" + C.dump() })
        tools.register(Tool("screen_shot",
            "Take a screenshot and return it as an image. Without arguments it captures the whole screen. Give x, y, width and height (screen pixels) to capture only that region at higher detail, for small text or icons. grid=true draws labelled screen coordinates on the image to help you aim taps.",
            S.schema(Triple("x", "integer", "left edge of the region in screen pixels"), Triple("y", "integer", "top edge of the region in screen pixels"),
                Triple("width", "integer", "region width in screen pixels"), Triple("height", "integer", "region height in screen pixels"),
                Triple("grid", "boolean", "draw a labelled coordinate grid"), Triple("max_side", "integer", "longest side of the returned image, 512 to 2048, default 1280 for the full screen and 1600 for a region"))) { a ->
            val region = if (a.has("x") && a.has("y") && a.has("width") && a.has("height")) {
                val x = a.getInt("x"); val y = a.getInt("y")
                android.graphics.Rect(x, y, x + a.getInt("width"), y + a.getInt("height"))
            } else null
            allowed(if (region != null) "Looking closely at part of the screen" else "Taking a screenshot")
            val side = a.optInt("max_side", if (region != null) 1600 else 1280).coerceIn(512, 2048)
            shotReply(C.screenshot(com.androidcode.app.data.Storage.screens(ctx), side, region, a.optBoolean("grid")))
        })
        tools.register(Tool("screen_tap", "Tap the screen. Give either text (tap the element whose text, description or id matches) or x and y in screen pixels. Set long=true for a long press. Returns what is on the screen afterwards.",
            S.schema(Triple("text", "string", "visible text, content description or view id to tap"), Triple("x", "number", "x in screen pixels"),
                Triple("y", "number", "y in screen pixels"), Triple("long", "boolean", "long press instead of tap"))) { a ->
            allowed(if (a.optString("text").isNotBlank()) "Tapping \u201c${a.getString("text").take(40)}\u201d" else if (a.optBoolean("long")) "Long pressing" else "Tapping")
            val long = a.optBoolean("long")
            val note = if (a.optString("text").isNotBlank()) C.clickText(a.getString("text"), long)
            else if (a.has("x") && a.has("y")) {
                val x = a.getDouble("x").toFloat(); val y = a.getDouble("y").toFloat()
                val ok = if (long) C.longPress(x, y) else C.tap(x, y)
                if (ok) "${if (long) "Long pressed" else "Tapped"} ($x, $y)" else "The tap was cancelled"
            } else error("Give text or x and y")
            look(note)
        })
        tools.register(Tool("screen_swipe", "Swipe from (x1,y1) to (x2,y2) in screen pixels over duration_ms, or scroll with direction up/down/left/right. Returns what is on the screen afterwards.",
            S.schema(Triple("direction", "string", "up, down, left or right"), Triple("x1", "number", ""), Triple("y1", "number", ""),
                Triple("x2", "number", ""), Triple("y2", "number", ""), Triple("duration_ms", "integer", "default 350"))) { a ->
            allowed(if (a.optString("direction").isNotBlank()) "Scrolling ${a.getString("direction")}" else "Swiping")
            val note = if (a.optString("direction").isNotBlank()) C.scroll(a.getString("direction"))
            else {
                val ok = C.swipe(a.getDouble("x1").toFloat(), a.getDouble("y1").toFloat(), a.getDouble("x2").toFloat(), a.getDouble("y2").toFloat(), a.optLong("duration_ms", 350))
                if (ok) "Swiped" else "The swipe was cancelled"
            }
            look(note)
        })
        tools.register(Tool("screen_type", "Type text into the focused text field (tap the field first). append=true keeps the existing text. Set enter=true to press enter afterwards.",
            S.schema(Triple("text", "string", "text to type"), Triple("append", "boolean", "add to the existing text"),
                Triple("enter", "boolean", "press enter afterwards"), required = listOf("text"))) { a ->
            allowed("Typing")
            var note = C.type(a.getString("text"), a.optBoolean("append"))
            if (a.optBoolean("enter")) note += "; " + runCatching { C.press("enter") }.getOrElse { it.message ?: "enter failed" }
            look(note)
        })
        tools.register(Tool("screen_press", "Press a system button: back, home, recents, notifications, quick_settings, power_dialog, lock_screen, split_screen or enter. Returns what is on the screen afterwards.",
            S.schema(Triple("key", "string", "the button"), required = listOf("key"))) { a ->
            allowed("Pressing ${a.getString("key").replace('_', ' ')}")
            look(C.press(a.getString("key")))
        })
        tools.register(Tool("open_app", "Open an app by package name or by its visible name. Returns what is on the screen afterwards.",
            S.schema(Triple("app", "string", "package name like com.whatsapp or a name like WhatsApp"), required = listOf("app"))) { a ->
            allowed("Opening ${a.getString("app").take(30)}")
            val note = C.openApp(ctx, a.getString("app"))
            delay(900)
            look(note)
        })
        tools.register(Tool("list_apps", "List the launchable apps on the phone as name = package.", S.schema()) {
            allowed()
            C.apps(ctx)
        })
    }

    var storageVersion by mutableStateOf(0)
        private set

    suspend fun storage(): List<com.androidcode.app.data.StorageItem> = withContext(Dispatchers.IO) { com.androidcode.app.data.Storage.items(ctx) }

    suspend fun storageTotal(): Long = withContext(Dispatchers.IO) { com.androidcode.app.data.Storage.total(ctx) }

    suspend fun clearStorage(key: String) {
        withContext(Dispatchers.IO) { com.androidcode.app.data.Storage.clear(ctx, key, keepTmp = engine.running) }
        if (key == "wallpaper") removeWallpaper()
        storageVersion++
    }

    fun togglePin(id: String) = update { it.copy(pinned = if (id in it.pinned) it.pinned - id else listOf(id) + it.pinned) }

    fun toggleFolder(path: String) = update { it.copy(collapsed = if (path in it.collapsed) it.collapsed - path else it.collapsed + path) }

    fun newChatIn(path: String) {
        if (path != engine.workspace.absolutePath) update { it.copy(folder = path) } else update { it.copy(folder = "") }
        openSession(null)
    }

    fun contextUsed(): Pair<Long, Long>? {
        val m = currentModel() ?: return null
        val used = messages.lastOrNull { it.role == "assistant" && it.contextTokens > 0 }?.contextTokens ?: return null
        return used to m.context
    }

    private val searchCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    suspend fun searchChats(query: String): List<Pair<Session, String>> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val out = mutableListOf<Pair<Session, String>>()
        for (s in sessions.toList().sortedByDescending { it.updated }) {
            val cached = searchCache[s.id]
            val text = if (cached != null && cached.first == s.updated) cached.second else {
                val t = runCatching {
                    api.get("/api/session/${s.id}/message?limit=300").optJSONArray("data").objects().mapNotNull { Message.from(it) }
                        .joinToString("\n") { m -> m.text.ifEmpty { m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } } }
                }.getOrDefault("")
                searchCache[s.id] = s.updated to t
                t
            }
            val at = text.indexOf(q, ignoreCase = true)
            if (at >= 0) {
                val start = maxOf(0, at - 40)
                val snippet = (if (start > 0) "…" else "") + text.substring(start, minOf(text.length, at + q.length + 60)).replace('\n', ' ')
                out += s to snippet
            } else if (s.title.contains(q, ignoreCase = true)) out += s to ""
        }
        out
    }

    fun voiceSummary(): String = if (prefs.voiceMode == "rambler")
        "Rambler · ${if (prefs.ramblerProvider == "groq") "Groq" else "Google"}"
        else "Standard · " + prefs.voiceLangs.joinToString(", ") { com.androidcode.app.ui.VoiceLanguages.short(it) }

    class Queued(val id: String, val text: String, val steer: Boolean)

    var queued by mutableStateOf<List<Queued>>(emptyList())
        private set

    private suspend fun loadQueued(id: String) {
        val list = runCatching { api.get("/api/session/$id/inbox").optJSONArray("data").objects() }.getOrDefault(emptyList())
            .mapNotNull { o ->
                val qid = o.str("id") ?: o.str("inboxID") ?: return@mapNotNull null
                val item = o.optJSONObject("item")
                if (item != null && item.str("type") != null && item.str("type") != "user") return@mapNotNull null
                val text = item?.optJSONObject("payload")?.str("text") ?: o.optJSONObject("payload")?.str("text") ?: o.str("text") ?: return@mapNotNull null
                Queued(qid, text, o.str("delivery") == "steer")
            }
        if (open == id) queued = list
    }

    fun sendQueuedNow(q: Queued) {
        val id = open ?: return
        queued = queued.map { if (it.id == q.id) Queued(it.id, it.text, true) else it }
        viewModelScope.launch {
            guard {
                val ok = runCatching { api.call("PATCH", "/api/session/$id/inbox/${Api.enc(q.id)}", jsonOf("delivery" to "steer")) }.isSuccess
                if (!ok) {
                    runCatching { api.delete("/api/session/$id/inbox/${Api.enc(q.id)}") }
                    api.post("/api/session/$id/prompt", jsonOf("text" to q.text, "delivery" to "steer"))
                }
                loadQueued(id)
            }
        }
    }

    fun cancelQueued(q: Queued) {
        val id = open ?: return
        queued = queued.filter { it.id != q.id }
        viewModelScope.launch { guard { runCatching { api.delete("/api/session/$id/inbox/${Api.enc(q.id)}") }; loadQueued(id) } }
    }

    val liveOutput = mutableStateMapOf<String, String>()
    private val shellPolls = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private suspend fun pollShell(sid: String, call: String, shell: String) {
        var cursor = 0L
        val dir = session(sid)?.directory
        val where = dir?.let { "&location%5Bdirectory%5D=" + Api.enc(it) } ?: ""
        val started = System.currentTimeMillis()
        var misses = 0
        try {
            while (System.currentTimeMillis() - started < 3_600_000) {
                val page = runCatching { api.get("/api/shell/${Api.enc(shell)}/output?cursor=$cursor&limit=65536$where") }.getOrNull()
                val o = page?.optJSONObject("data") ?: page
                if (o == null || !o.has("cursor")) {
                    if (++misses > 5) return
                } else {
                    misses = 0
                    val chunk = o.optString("output")
                    val next = o.optLong("cursor", cursor)
                    if (chunk.isNotEmpty()) {
                        val now = (liveOutput[call].orEmpty() + chunk)
                        liveOutput[call] = if (now.length > 40_000) now.takeLast(40_000) else now
                    }
                    if (next > cursor) { cursor = next; continue }
                }
                delay(600)
            }
        } finally {
            shellPolls.remove(call)
        }
    }

    var showIp by mutableStateOf(false)

    fun moveSession(id: String, directory: String) {
        if (session(id)?.directory == directory) return
        viewModelScope.launch {
            try {
                File(directory).mkdirs()
                api.post("/api/session/$id/move", jsonOf("directory" to directory, "delivery" to if (busy[id] == true) "queue" else null))
                loadSessions()
                if (id == open) loadMessages(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                notice = if (e.code == 404 || e.code == 405) "This opencode engine can't move a chat to another folder. Start a new chat in that folder instead."
                    else "Could not move the chat: ${e.message}"
            } catch (e: Exception) {
                notice = "Could not move the chat: ${e.message ?: e}"
            }
        }
    }

    suspend fun adbRun(command: String, workdir: String? = null, timeoutMs: Long = 120_000): com.androidcode.app.shell.ShellResult =
        if (prefs.adbSource == "shizuku") com.androidcode.app.shell.ShizukuShell.run(command, workdir, timeoutMs)
        else adb.shell(command, workdir, timeoutMs)

    companion object {
        const val LIMIT_ERROR = "provider.free-limit"
        const val AUTO_RESUME_TEXT = "The free usage limit was hit. The IP has been changed and the limit is gone. Continue the previous request from where it stopped, without repeating completed work."
    }
}
