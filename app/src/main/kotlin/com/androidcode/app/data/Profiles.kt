package com.androidcode.app.data

import android.content.Context
import org.json.JSONObject
import java.io.File

class Profile(val name: String, val content: String, val source: String)

class Profiles(private val context: Context, private val kind: String, private val target: File) {
    private val store get() = File(context.filesDir, "$kind.json")
    val customDir get() = File(context.filesDir, "$kind/custom")

    var on: Boolean = false
        private set
    var active: String = DEFAULT
        private set
    private var saved = linkedMapOf<String, String>()

    init {
        runCatching {
            val o = JSONObject(store.readText())
            on = o.optBoolean("on")
            active = o.optString("active", DEFAULT)
            o.optJSONObject("presets")?.let { p -> for (k in p.keys()) saved[k] = p.getString(k) }
        }
        write()
    }

    private fun bundled(): List<Profile> {
        val dir = if (kind == "autojb") "agents" else "presets"
        val names = runCatching { context.assets.list(dir)?.toList() }.getOrNull().orEmpty().filter { it.endsWith(".md") }
        return names.map { n ->
            Profile(n.removeSuffix(".md"), context.assets.open("$dir/$n").use { it.readBytes().toString(Charsets.UTF_8) }, "bundled")
        }
    }

    private fun dropped(): List<Profile> = customDir.listFiles { f -> f.isFile && f.name.endsWith(".md") }.orEmpty()
        .sortedBy { it.name.lowercase() }.map { Profile(it.name.removeSuffix(".md"), it.readText(), "file") }

    fun all(): List<Profile> {
        val list = mutableListOf<Profile>()
        val defaultBundled = bundled().firstOrNull { it.name == "default" }
        list += Profile(DEFAULT, defaultBundled?.content.orEmpty(), "default")
        list += saved.map { Profile(it.key, it.value, "saved") }
        list += dropped()
        return list
    }

    fun content(): String = all().firstOrNull { it.name == active }?.content.orEmpty()

    fun setOn(value: Boolean) {
        on = value
        persist()
    }

    fun pick(name: String) {
        active = name
        persist()
    }

    fun save(name: String, content: String) {
        val n = name.trim().ifEmpty { "preset" }.let { if (it.equals(DEFAULT, true)) "My preset" else it }
        saved[n] = content
        active = n
        persist()
    }

    fun remove(name: String) {
        val removed = saved.remove(name) != null ||
            File(customDir, "$name.md").let { it.exists() && it.delete() }
        if (removed) {
            if (active == name) active = DEFAULT
            persist()
        }
    }

    fun removable(p: Profile) = p.source == "saved" || p.source == "file"

    private fun persist() {
        val o = JSONObject().put("on", on).put("active", active).put("presets", JSONObject(saved as Map<*, *>))
        store.writeText(o.toString(1))
        write()
    }

    fun write() {
        target.parentFile?.mkdirs()
        customDir.mkdirs()
        target.writeText(if (on) content() else "")
    }

    companion object {
        const val DEFAULT = "Default"
    }
}
