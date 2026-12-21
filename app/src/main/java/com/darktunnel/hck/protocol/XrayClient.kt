package com.darktunnel.hck.protocol

import com.darktunnel.hck.DarkTunnelApplication
import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.InjectMode
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.model.V2RayTransportNetwork
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Standard Xray-core client (official XTLS release, android arm64-v8a),
 * bundled as `jniLibs/arm64-v8a/libxray.so` and launched as a PIE executable
 * from nativeLibraryDir, the same pattern as libpdnsd/libtun2socks.
 *
 * Serves VMess, VLess, Trojan, Shadowsocks and V2Ray Custom Config. The
 * generated config exposes a local SOCKS5 inbound on settings.socks5Port,
 * which tun2socks (VPN mode) or local apps (proxy mode) connect to.
 * geoip.dat/geosite.dat ship in assets and are copied to filesDir so custom
 * configs using geo routing rules work.
 */
class XrayClient(
    override val protocol: TunnelProtocol
) : ProtocolClient {

    private companion object {
        const val XRAY_VERSION = "26.11.9"
        const val SOCKS_WAIT_TIMEOUT_MS = 15_000L
        const val CONFIG_TEST_TIMEOUT_MS = 10_000L
        const val MAX_LOG_LINES = 80
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var active = false

    @Volatile
    private var failure: String? = null

    override val lastError: String?
        get() = failure

    override fun isConnected(): Boolean {
        val proc = process ?: return false
        return active && isAlive(proc)
    }

    override suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean =
        withContext(Dispatchers.IO) {
            disconnect()
            failure = null

            if (profile.injectEnabled && profile.injectMode != InjectMode.DISABLE) {
                failure = "${protocol.label} inject mode '${profile.injectMode.label}' " +
                    "is not implemented in this rebuild"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "inject not implemented")
                return@withContext false
            }

            val ctx = DarkTunnelApplication.appContext
            if (ctx == null) {
                failure = "Application context is unavailable"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "no context")
                return@withContext false
            }

            val config = try {
                buildConfig(profile, settings)
            } catch (t: Throwable) {
                failure = "${protocol.label} config invalid: ${t.message?.take(160)}"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "config invalid")
                return@withContext false
            }

            try {
                val nativeDir = ctx.applicationInfo?.nativeLibraryDir.orEmpty()
                val xrayBin = File(nativeDir, "libxray.so")
                if (!xrayBin.exists()) {
                    failure = "libxray.so is missing from nativeLibraryDir"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "libxray missing")
                    return@withContext false
                }
                val filesDir = ctx.filesDir
                if (!filesDir.exists()) filesDir.mkdirs()
                ensureGeoAssets(ctx, filesDir)
                val configFile = File(filesDir, "xray-config.json")
                configFile.writeText(config.toString(), Charsets.UTF_8)

                val testError = runConfigTest(xrayBin, configFile, filesDir)
                if (testError != null) {
                    failure = "Xray config test failed: ${testError.take(200)}"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "config test failed")
                    return@withContext false
                }
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Cancelled")
                }

                val builder = ProcessBuilder(
                    xrayBin.absolutePath, "run", "-c", configFile.absolutePath
                )
                builder.directory(filesDir)
                builder.environment()["XRAY_LOCATION_ASSET"] = filesDir.absolutePath
                builder.redirectErrorStream(true)
                val proc = builder.start()
                process = proc
                drainOutput(proc)

                val ready = waitForSocks(proc, settings.socks5Port)
                if (!ready) {
                    val exit = exitCodeOrNull(proc)
                    failure = if (exit != null) {
                        "Xray exited during startup (exit $exit); see Logs"
                    } else {
                        "Xray SOCKS inbound did not become ready on port ${settings.socks5Port}"
                    }
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "xray startup failed")
                    disconnect()
                    return@withContext false
                }
                if (!currentCoroutineContext().isActive) {
                    disconnect()
                    throw CancellationException("Cancelled")
                }
                active = true
                AppLog.add(
                    LogLevel.INFO,
                    protocol.name,
                    "Xray $XRAY_VERSION running for ${protocol.label}; " +
                        "local SOCKS5 listening on 127.0.0.1:${settings.socks5Port}"
                )
                true
            } catch (t: Throwable) {
                disconnect()
                if (t is CancellationException) throw t
                failure = "${protocol.label} connection failed: " +
                    (t.message?.take(160) ?: t.javaClass.simpleName)
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "xray failed")
                false
            }
        }

    @Synchronized
    override fun disconnect() {
        val wasActive = active
        active = false
        val proc = process
        process = null
        if (proc != null && isAlive(proc)) {
            runCatching { proc.destroy() }
            // Give it a moment, then force via destroy again is not available
            // pre-API 26; destroy() sends SIGTERM which Xray handles.
            val deadline = System.currentTimeMillis() + 2_000
            while (isAlive(proc) && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(50) }
            }
        }
        if (wasActive) {
            AppLog.add(LogLevel.INFO, protocol.name, "Xray stopped")
        }
    }

    private fun isAlive(proc: Process): Boolean = exitCodeOrNull(proc) == null

    private fun exitCodeOrNull(proc: Process): Int? = try {
        proc.exitValue()
    } catch (e: IllegalThreadStateException) {
        null
    }

    private fun drainOutput(proc: Process) {
        thread(isDaemon = true, name = "xray-output") {
            var lines = 0
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    if (lines < MAX_LOG_LINES && line.isNotBlank()) {
                        lines++
                        AppLog.add(LogLevel.INFO, "XRAY", line.take(200))
                    }
                }
            }
        }
    }

    private suspend fun waitForSocks(proc: Process, port: Int): Boolean {
        val deadline = System.currentTimeMillis() + SOCKS_WAIT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive(proc)) return false
            val open = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                    true
                }
            }.getOrDefault(false)
            if (open) return true
            delay(200)
        }
        return false
    }

    /** Runs `xray run -test`; returns null on success, error text otherwise. */
    private fun runConfigTest(xrayBin: File, configFile: File, filesDir: File): String? {
        val builder = ProcessBuilder(
            xrayBin.absolutePath, "run", "-test", "-c", configFile.absolutePath
        )
        builder.directory(filesDir)
        builder.environment()["XRAY_LOCATION_ASSET"] = filesDir.absolutePath
        builder.redirectErrorStream(true)
        val proc = builder.start()
        val output = StringBuilder()
        val reader = thread(isDaemon = true, name = "xray-test-output") {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(output) {
                        if (output.length < 2_000) output.append(line).append('\n')
                    }
                }
            }
        }
        val deadline = System.currentTimeMillis() + CONFIG_TEST_TIMEOUT_MS
        while (isAlive(proc) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        if (isAlive(proc)) {
            runCatching { proc.destroy() }
            return "config test timed out"
        }
        reader.join(1_000)
        val exit = exitCodeOrNull(proc) ?: -1
        if (exit == 0) return null
        val text = synchronized(output) { output.toString() }.trim()
        return text.ifBlank { "exit $exit" }
    }

    private fun ensureGeoAssets(ctx: android.content.Context, filesDir: File) {
        val marker = File(filesDir, "xray-asset-version.txt")
        val current = runCatching { marker.readText().trim() }.getOrDefault("")
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val dest = File(filesDir, name)
            if (current == XRAY_VERSION && dest.exists() && dest.length() > 0) continue
            runCatching {
                ctx.assets.open(name).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }.onFailure {
                AppLog.add(LogLevel.WARN, protocol.name, "Could not copy $name: ${it.message}")
            }
        }
        runCatching { marker.writeText(XRAY_VERSION) }
    }

    private fun socksInbound(settings: AppSettings): JSONObject = JSONObject().apply {
        put("tag", "socks-in")
        put("listen", if (settings.allowAccessFromLan) "0.0.0.0" else "127.0.0.1")
        put("port", settings.socks5Port)
        put("protocol", "socks")
        put("settings", JSONObject().apply {
            put("auth", "noauth")
            put("udp", true)
            put("ip", "127.0.0.1")
        })
        put("sniffing", JSONObject().apply {
            put("enabled", true)
            put("destOverride", JSONArray(listOf("http", "tls")))
        })
    }

    private fun streamSettings(profile: TunnelProfile): JSONObject {
        val network = when (profile.transportNetwork) {
            V2RayTransportNetwork.TCP -> "tcp"
            V2RayTransportNetwork.WEBSOCKET -> "ws"
            V2RayTransportNetwork.GRPC -> "grpc"
        }
        // Trojan always runs over TLS; others follow the profile toggle.
        val useTls = profile.tls || protocol == TunnelProtocol.TROJAN
        return JSONObject().apply {
            put("network", network)
            put("security", if (useTls) "tls" else "none")
            if (useTls) {
                put("tlsSettings", JSONObject().apply {
                    val sni = profile.sni.trim().ifBlank { profile.serverAddress.trim() }
                    if (sni.isNotBlank()) put("serverName", sni)
                    put("allowInsecure", false)
                    when (profile.transportNetwork) {
                        V2RayTransportNetwork.GRPC ->
                            put("alpn", JSONArray(listOf("h2")))
                        V2RayTransportNetwork.WEBSOCKET ->
                            put("alpn", JSONArray(listOf("http/1.1")))
                        V2RayTransportNetwork.TCP -> Unit
                    }
                })
            }
            when (profile.transportNetwork) {
                V2RayTransportNetwork.WEBSOCKET -> put("wsSettings", JSONObject().apply {
                    put("path", profile.wsPath.trim().ifBlank { "/" })
                    val host = profile.wsHeaderHost.trim()
                    if (host.isNotBlank()) {
                        put("headers", JSONObject().apply { put("Host", host) })
                    }
                })
                V2RayTransportNetwork.GRPC -> put("grpcSettings", JSONObject().apply {
                    put("serviceName", profile.grpcServiceName.trim())
                    put("multiMode", false)
                })
                V2RayTransportNetwork.TCP -> Unit
            }
        }
    }

    private fun outbound(profile: TunnelProfile): JSONObject {
        val host = profile.serverAddress.trim()
        val port = profile.serverPort
        require(host.isNotBlank()) { "server address is empty" }
        require(port in 1..65535) { "server port is invalid" }
        val credential = profile.password.ifBlank { profile.uuid.trim() }
        val out = JSONObject().apply {
            put("tag", "proxy")
            put("streamSettings", streamSettings(profile))
        }
        when (protocol) {
            TunnelProtocol.VMESS -> {
                val uuid = profile.uuid.trim().ifBlank { credential }
                require(uuid.isNotBlank()) { "VMess UUID is required" }
                out.put("protocol", "vmess")
                out.put("settings", JSONObject().apply {
                    put("vnext", JSONArray().put(JSONObject().apply {
                        put("address", host)
                        put("port", port)
                        put("users", JSONArray().put(JSONObject().apply {
                            put("id", uuid)
                            put("alterId", 0)
                            put("security", "auto")
                        }))
                    }))
                })
            }
            TunnelProtocol.VLESS -> {
                val uuid = profile.uuid.trim().ifBlank { credential }
                require(uuid.isNotBlank()) { "VLess UUID is required" }
                out.put("protocol", "vless")
                out.put("settings", JSONObject().apply {
                    put("vnext", JSONArray().put(JSONObject().apply {
                        put("address", host)
                        put("port", port)
                        put("users", JSONArray().put(JSONObject().apply {
                            put("id", uuid)
                            put("encryption", "none")
                        }))
                    }))
                })
            }
            TunnelProtocol.TROJAN -> {
                require(credential.isNotBlank()) { "Trojan password is required" }
                out.put("protocol", "trojan")
                out.put("settings", JSONObject().apply {
                    put("servers", JSONArray().put(JSONObject().apply {
                        put("address", host)
                        put("port", port)
                        put("password", credential)
                    }))
                })
            }
            TunnelProtocol.SHADOWSOCKS -> {
                require(credential.isNotBlank()) { "Shadowsocks password is required" }
                out.put("protocol", "shadowsocks")
                out.put("settings", JSONObject().apply {
                    put("servers", JSONArray().put(JSONObject().apply {
                        put("address", host)
                        put("port", port)
                        // Method from the original config template evidence;
                        // the profile has no editable method field.
                        put("method", "2022-blake3-aes-128-gcm")
                        put("password", credential)
                    }))
                })
            }
            else -> throw IllegalArgumentException("not an Xray protocol: $protocol")
        }
        if (profile.mux &&
            (protocol == TunnelProtocol.VMESS || protocol == TunnelProtocol.VLESS)
        ) {
            out.put("mux", JSONObject().apply {
                put("enabled", true)
                put("concurrency", 8)
            })
        }
        return out
    }

    private fun buildConfig(profile: TunnelProfile, settings: AppSettings): JSONObject {
        if (protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
            val raw = profile.customConfig.trim()
            require(raw.isNotBlank()) { "V2Ray JSON config is empty" }
            val custom = JSONObject(raw)
            val outbounds = custom.optJSONArray("outbounds")
            require(outbounds != null && outbounds.length() > 0) {
                "custom config has no outbounds"
            }
            // The app/tun2socks need a known local SOCKS port, so the custom
            // inbounds are replaced with the standard socks-in inbound.
            custom.put("inbounds", JSONArray().put(socksInbound(settings)))
            if (!custom.has("log")) {
                custom.put("log", JSONObject().apply { put("loglevel", "warning") })
            }
            AppLog.add(
                LogLevel.INFO,
                protocol.name,
                "Custom config loaded; inbounds replaced with SOCKS " +
                    "127.0.0.1:${settings.socks5Port}"
            )
            return custom
        }
        return JSONObject().apply {
            put("log", JSONObject().apply { put("loglevel", "warning") })
            put("inbounds", JSONArray().put(socksInbound(settings)))
            put("outbounds", JSONArray().apply {
                put(outbound(profile))
                put(JSONObject().apply {
                    put("tag", "direct")
                    put("protocol", "freedom")
                })
                put(JSONObject().apply {
                    put("tag", "block")
                    put("protocol", "blackhole")
                })
            })
        }
    }
}
