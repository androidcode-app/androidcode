package com.androidcode.app.net

import android.content.Context
import android.net.VpnService
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class Warp(private val context: Context) {
    private val backend by lazy { GoBackend(context) }
    private val tunnel = object : Tunnel {
        override fun getName() = "androidcode-warp"
        override fun onStateChange(newState: Tunnel.State) {}
    }
    private val profileFile get() = File(context.filesDir, "warp.json")

    @Volatile
    var up = false
        private set

    fun needsPermission() = VpnService.prepare(context)

    suspend fun register(): JSONObject = withContext(Dispatchers.IO) {
        val keys = KeyPair()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val payload = JSONObject()
            .put("key", keys.publicKey.toBase64())
            .put("install_id", "")
            .put("fcm_token", "")
            .put("tos", fmt.format(Date()))
            .put("model", "PC")
            .put("serial_number", "")
            .put("locale", "en_US")
            .put("type", "Android")
            .put("warp_enabled", true)
        val c = URL("https://api.cloudflareclient.com/v0a2158/reg").openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("CF-Client-Version", "a-6.10-2158")
        c.setRequestProperty("User-Agent", "okhttp/3.12.1")
        c.setRequestProperty("Accept", "application/json")
        try {
            c.outputStream.use { it.write(payload.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) error("Cloudflare refused the WARP registration (HTTP $code)")
            val body = JSONObject(text)
            val conf = body.getJSONObject("config")
            val addr = conf.getJSONObject("interface").getJSONObject("addresses")
            val peer = conf.getJSONArray("peers").getJSONObject(0)
            val profile = JSONObject()
                .put("privateKey", keys.privateKey.toBase64())
                .put("address", addr.optString("v4"))
                .put("address6", addr.optString("v6"))
                .put("peerKey", peer.getString("public_key"))
                .put("endpoint", peer.getJSONObject("endpoint").optString("host"))
            profileFile.writeText(profile.toString())
            profile
        } finally {
            c.disconnect()
        }
    }

    private fun conf(p: JSONObject, endpoint: String): String {
        val addresses = listOfNotNull(p.optString("address").takeIf { it.isNotEmpty() }?.let { "$it/32" },
            p.optString("address6").takeIf { it.isNotEmpty() }?.let { "$it/128" }).joinToString(", ")
        return """
            [Interface]
            PrivateKey = ${p.getString("privateKey")}
            Address = $addresses
            DNS = 1.1.1.1, 1.0.0.1
            MTU = 1280
            IncludedApplications = ${context.packageName}

            [Peer]
            PublicKey = ${p.getString("peerKey")}
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = $endpoint
            PersistentKeepalive = 25
        """.trimIndent()
    }

    suspend fun start(fresh: Boolean, endpoint: String) = withContext(Dispatchers.IO) {
        if (VpnService.prepare(context) != null) error("WARP needs the VPN permission: tap WARP once more and allow it")
        val profile = if (fresh || !profileFile.exists()) register() else JSONObject(profileFile.readText())
        val config = Config.parse(conf(profile, endpoint).byteInputStream())
        backend.setState(tunnel, Tunnel.State.UP, config)
        up = true
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        if (up) runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
        up = false
    }

    fun forget() {
        profileFile.delete()
    }

    companion object {
        val endpoints = listOf("162.159.192.1:2408", "162.159.193.1:2408", "162.159.195.1:2408", "162.159.192.1:500", "162.159.192.1:1701", "162.159.192.1:4500")
    }
}
