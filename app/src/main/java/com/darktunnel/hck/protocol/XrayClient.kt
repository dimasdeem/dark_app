package com.darktunnel.hck.protocol

import com.darktunnel.hck.DarkTunnelApplication
import com.darktunnel.hck.model.AppSettings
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
 * Custom DeemXray arm64-v8a core (nativeLibraryDir/libxray.so).
 *
 * DeemXray invocation is deliberately different from standard Xray:
 *  - ProcessBuilder contains ONLY the libxray.so path, with no arguments.
 *  - Config JSON is written to the process stdin, flushed, and stdin closed.
 *  - XRAY_LOCATION_ASSET points to filesDir where geoip.dat/geosite.dat are
 *    extracted from assets before the core starts.
 *
 * Serves VMess, VLess, Trojan, Shadowsocks and raw V2Ray Custom Config. The
 * resolved local SOCKS port (settings or an existing custom-config SOCKS
 * inbound) is exposed via localSocksPort for hev-socks5-tunnel and readiness checks.
 */
class XrayClient(
    override val protocol: TunnelProtocol
) : ProtocolClient {

    private data class PreparedConfig(
        val json: String,
        val socksPort: Int,
        val env: Map<String, String> = emptyMap()
    )

    private class OutputCapture {
        private val lock = Any()
        private val buffer = StringBuilder()

        fun append(line: String) {
            synchronized(lock) {
                buffer.append(line).append('\n')
                if (buffer.length > MAX_CAPTURE_CHARS) {
                    buffer.delete(0, buffer.length - MAX_CAPTURE_CHARS)
                }
            }
        }

        fun text(): String = synchronized(lock) { buffer.toString().trim() }

        private companion object {
            const val MAX_CAPTURE_CHARS = 3000
        }
    }

    private companion object {
        const val SOCKS_WAIT_TIMEOUT_MS = 15_000L
        const val MAX_LOG_LINES = 80
        const val GEO_MARKER_VERSION = "deemxray-arm64-v8a-geo-20261221"
        const val GEOIP_EXPECTED_SIZE = 2_950_563L
        const val GEOSITE_EXPECTED_SIZE = 7_760_982L
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var active = false

    @Volatile
    private var failure: String? = null

    @Volatile
    private var resolvedSocksPort = 0

    @Volatile
    private var currentCapture: OutputCapture? = null

    override val lastError: String?
        get() = failure

    override val localSocksPort: Int
        get() = resolvedSocksPort

    override fun isConnected(): Boolean {
        val proc = process ?: return false
        if (!active) return false
        if (isAlive(proc)) return true
        if (failure == null) {
            failure = processExitMessage(proc, currentCapture)
        }
        return false
    }

    override suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean =
        withContext(Dispatchers.IO) {
            disconnect()
            failure = null
            resolvedSocksPort = 0
            currentCapture = null

            val ctx = DarkTunnelApplication.appContext
                ?: run {
                    failure = "Application context is unavailable"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "no context")
                    return@withContext false
                }

            val prepared = try {
                buildConfig(profile, settings)
            } catch (t: Throwable) {
                failure = "${protocol.label} config invalid: " +
                    (t.message?.take(240) ?: t.javaClass.simpleName)
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "config invalid")
                return@withContext false
            }

            var proc: Process? = null
            try {
                val nativeDir = ctx.applicationInfo?.nativeLibraryDir.orEmpty()
                val xrayBin = File(nativeDir, "libxray.so")
                if (!ensureExecutable(xrayBin)) {
                    failure = "libxray.so is missing or not executable in nativeLibraryDir"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "libxray missing")
                    return@withContext false
                }
                val filesDir = ctx.filesDir
                if (!filesDir.exists() && !filesDir.mkdirs()) {
                    failure = "Cannot create filesDir for DeemXray assets"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "filesDir unavailable")
                    return@withContext false
                }
                if (!ensureGeoAssets(ctx, filesDir)) {
                    failure = "Required geoip.dat/geosite.dat could not be extracted from assets"
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "geo assets missing")
                    return@withContext false
                }

                // DeemXray: executable path only, no arguments; JSON config goes to stdin.
                val builder = ProcessBuilder(xrayBin.absolutePath)
                builder.directory(filesDir)
                builder.environment().putAll(prepared.env)
                builder.environment()["XRAY_LOCATION_ASSET"] = filesDir.absolutePath
                builder.redirectErrorStream(true)
                if (prepared.env.isNotEmpty()) {
                    AppLog.add(
                        LogLevel.INFO,
                        protocol.name,
                        "DNSTT env: " + prepared.env.entries.joinToString(" ") { "${it.key}=${it.value}" }
                    )
                }
                val started = builder.start()
                proc = started
                val capture = OutputCapture()
                process = started
                currentCapture = capture
                drainOutput(started, capture)

                val stdin = started.outputStream
                try {
                    stdin.write(prepared.json.toByteArray(Charsets.UTF_8))
                    stdin.flush()
                } catch (t: Throwable) {
                    val detail = capture.text()
                    failure = "Could not write config to DeemXray stdin: " +
                        (t.message?.take(160) ?: t.javaClass.simpleName) +
                        if (detail.isNotBlank()) " | output: ${detail.take(500)}" else ""
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "stdin write failed")
                    disconnect()
                    return@withContext false
                } finally {
                    runCatching { stdin.close() }
                }

                val ready = waitForSocks(started, prepared.socksPort)
                if (!ready) {
                    val output = capture.text()
                    failure = if (!isAlive(started)) {
                        "DeemXray exited during startup (exit ${exitCodeOrNull(started) ?: -1})" +
                            if (output.isNotBlank()) ": ${output.take(700)}" else ""
                    } else {
                        "DeemXray SOCKS inbound did not become ready on port ${prepared.socksPort}" +
                            if (output.isNotBlank()) ": ${output.take(700)}" else ""
                    }
                    AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "deemxray startup failed")
                    disconnect()
                    return@withContext false
                }
                if (!currentCoroutineContext().isActive) {
                    disconnect()
                    throw CancellationException("Cancelled")
                }
                active = true
                resolvedSocksPort = prepared.socksPort
                AppLog.add(
                    LogLevel.INFO,
                    protocol.name,
                    "DeemXray custom arm64-v8a core running for ${protocol.label}; " +
                        "local SOCKS5 listening on 127.0.0.1:${prepared.socksPort}"
                )
                true
            } catch (t: Throwable) {
                val output = currentCapture?.text().orEmpty()
                val startedProc = proc
                if (startedProc != null && !isAlive(startedProc)) {
                    AppLog.add(
                        LogLevel.ERROR,
                        protocol.name,
                        "DeemXray output: ${output.take(500)}"
                    )
                }
                disconnect()
                if (t is CancellationException) throw t
                failure = "${protocol.label} DeemXray connection failed: " +
                    (t.message?.take(160) ?: t.javaClass.simpleName) +
                    if (output.isNotBlank()) " | ${output.take(400)}" else ""
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "deemxray failed")
                false
            }
        }

    @Synchronized
    override fun disconnect() {
        val wasActive = active
        active = false
        resolvedSocksPort = 0
        val proc = process
        process = null
        if (proc != null && isAlive(proc)) {
            runCatching { proc.destroy() }
            val deadline = System.currentTimeMillis() + 2_000
            while (isAlive(proc) && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(50) }
            }
        }
        currentCapture = null
        if (wasActive) {
            AppLog.add(LogLevel.INFO, protocol.name, "DeemXray stopped")
        }
    }

    private fun isAlive(proc: Process): Boolean = exitCodeOrNull(proc) == null

    private fun exitCodeOrNull(proc: Process): Int? = try {
        proc.exitValue()
    } catch (e: IllegalThreadStateException) {
        null
    }

    private fun processExitMessage(proc: Process, capture: OutputCapture?): String {
        val exit = exitCodeOrNull(proc)
        val detail = capture?.text().orEmpty()
        return "DeemXray process exited" +
            (if (exit != null) " (exit $exit)" else "") +
            if (detail.isNotBlank()) ": ${detail.take(500)}" else ""
    }

    private fun drainOutput(proc: Process, capture: OutputCapture) {
        thread(isDaemon = true, name = "deemxray-output") {
            var lines = 0
            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        capture.append(line)
                        if (lines < MAX_LOG_LINES) {
                            lines++
                            AppLog.add(LogLevel.INFO, "DEEMXRAY", line.take(200))
                        }
                    }
                }
            }.onFailure { t ->
                capture.append("output read error: ${t.message ?: t.javaClass.simpleName}")
            }
            if (active && failure == null) {
                failure = processExitMessage(proc, capture)
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "DeemXray process exited")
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

    private fun ensureExecutable(file: File): Boolean {
        if (!file.isFile) return false
        if (file.canExecute()) return true
        val changed = runCatching { file.setExecutable(true, false) }.getOrDefault(false)
        return changed && file.canExecute()
    }

    private fun ensureGeoAssets(ctx: android.content.Context, filesDir: File): Boolean {
        val marker = File(filesDir, "xray-asset-version.txt")
        val markerOk = runCatching { marker.readText().trim() == GEO_MARKER_VERSION }
            .getOrDefault(false)
        val expected = listOf(
            "geoip.dat" to GEOIP_EXPECTED_SIZE,
            "geosite.dat" to GEOSITE_EXPECTED_SIZE
        )
        for ((name, expectedSize) in expected) {
            val dest = File(filesDir, name)
            val currentOk = dest.exists() && dest.length() == expectedSize
            if (markerOk && currentOk) continue
            val copied = runCatching {
                val tmp = File(filesDir, "$name.tmp.${android.os.Process.myPid()}")
                ctx.assets.open(name).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (tmp.length() != expectedSize) {
                    val actualSize = tmp.length()
                    tmp.delete()
                    error("$name size mismatch: $actualSize != $expectedSize")
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                if (!dest.exists() || dest.length() != expectedSize) {
                    error("$name extraction failed")
                }
            }
            if (copied.isFailure) {
                AppLog.add(
                    LogLevel.ERROR,
                    protocol.name,
                    "Could not copy $name from assets: ${copied.exceptionOrNull()?.message}"
                )
                return false
            }
        }
        runCatching { marker.writeText(GEO_MARKER_VERSION, Charsets.UTF_8) }
        return true
    }

    private fun socksInbound(settings: AppSettings): JSONObject = JSONObject().apply {
        put("tag", "socks-in")
        put("listen", "127.0.0.1")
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
                        put("method", "2022-blake3-aes-128-gcm")
                        put("password", credential)
                    }))
                })
            }
            TunnelProtocol.V2RAY_CUSTOM_CONFIG ->
                throw IllegalArgumentException("custom config does not use generated outbound")
            TunnelProtocol.SSH_DNSTT ->
                throw IllegalArgumentException("SSH DNSTT does not use the Xray core")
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

    private fun buildConfig(profile: TunnelProfile, settings: AppSettings): PreparedConfig {
        if (protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
            return buildCustomConfig(profile, settings)
        }
        val config = JSONObject().apply {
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
        validateConfigStructure(config, settings.socks5Port)
        return PreparedConfig(config.toString(), settings.socks5Port)
    }

    private fun buildCustomConfig(profile: TunnelProfile, settings: AppSettings): PreparedConfig {
        val raw = profile.customConfig.trim()
        require(raw.isNotBlank()) { "V2Ray JSON config is empty" }
        val parsed = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            throw IllegalArgumentException("V2Ray JSON config syntax error: ${t.message?.take(200)}")
        }
        val outbounds = parsed.optJSONArray("outbounds")
        require(outbounds != null && outbounds.length() > 0) {
            "custom config has no outbounds"
        }
        require((0 until outbounds.length()).any { outbounds.optJSONObject(it) != null }) {
            "custom config outbounds are invalid"
        }

        val inbounds = parsed.optJSONArray("inbounds")
        val existingSocks = findUsableSocksInbound(inbounds)
        if (existingSocks != null) {
            val listen = existingSocks.optString("listen", "").trim()
            require(
                listen.isBlank() ||
                    listen == "127.0.0.1" ||
                    listen == "0.0.0.0" ||
                    listen == "localhost" ||
                    listen == "::"
            ) {
                "existing SOCKS inbound must listen on 127.0.0.1 or 0.0.0.0 for hev-socks5-tunnel"
            }
            val port = existingSocks.optInt("port", 0)
            validateConfigStructure(parsed, port)
            val socksSettings = existingSocks.optJSONObject("settings")
                ?: JSONObject().also { existingSocks.put("settings", it) }
            val udpWasEnabled = socksSettings.optBoolean("udp", false)
            if (!udpWasEnabled) {
                socksSettings.put("udp", true)
                if (socksSettings.optString("ip", "").isBlank()) {
                    socksSettings.put("ip", "127.0.0.1")
                }
            }
            AppLog.add(
                LogLevel.INFO,
                protocol.name,
                "Custom config loaded; using existing SOCKS inbound 127.0.0.1:$port" +
                    if (udpWasEnabled) "" else " (UDP enabled for hev-socks5-tunnel DNS)"
            )
            return PreparedConfig(
                if (udpWasEnabled) raw else parsed.toString(),
                port,
                extractDnsttEnv(parsed)
            )
        }
        if (hasAnySocksInbound(inbounds)) {
            throw IllegalArgumentException(
                "existing SOCKS inbound has no usable port (must be 1..65535)"
            )
        }
        // No SOCKS inbound: add the app SOCKS inbound, leave all other fields untouched.
        val existingInbounds = inbounds ?: JSONArray()
        existingInbounds.put(socksInbound(settings))
        parsed.put("inbounds", existingInbounds)
        validateConfigStructure(parsed, settings.socks5Port)
        AppLog.add(
            LogLevel.INFO,
            protocol.name,
            "Custom config loaded; added SOCKS inbound 127.0.0.1:${settings.socks5Port}"
        )
        return PreparedConfig(parsed.toString(), settings.socks5Port, extractDnsttEnv(parsed))
    }

    private fun extractDnsttEnv(config: JSONObject): Map<String, String> {
        val outbounds = config.optJSONArray("outbounds") ?: return emptyMap()
        var dnsttOutbound: JSONObject? = null
        for (i in 0 until outbounds.length()) {
            val outbound = outbounds.optJSONObject(i) ?: continue
            val streamSettings = outbound.optJSONObject("streamSettings") ?: continue
            if (streamSettings.optString("network", "").equals("dnstt", ignoreCase = true)) {
                dnsttOutbound = outbound
                break
            }
        }
        val outbound = dnsttOutbound ?: return emptyMap()
        val streamSettings = outbound.optJSONObject("streamSettings")
        val settings = streamSettings?.optJSONObject("dnsttSettings")
            ?: outbound.optJSONObject("dnsttSettings")
            ?: outbound.optJSONObject("settings")?.optJSONObject("dnsttSettings")
            ?: config.optJSONObject("dnsttSettings")
            ?: JSONObject()
        val env = linkedMapOf<String, String>()
        env["SLOWDNS_KCP_WINDOW"] = (rangedInt(settings, "kcpWindow", 128, 512) ?: 512).toString()
        putEnvInt(env, settings, "maxSessions", "SLOWDNS_MAX_SESSIONS", 1, 8)
        putEnvInt(env, settings, "smuxReceiveBuffer", "SLOWDNS_SMUX_RECEIVE_BUFFER", 65536, 8388608)
        putEnvInt(env, settings, "smuxStreamBuffer", "SLOWDNS_SMUX_STREAM_BUFFER", 32768, 4194304)
        putEnvInt(env, settings, "smuxFrameSize", "SLOWDNS_SMUX_FRAME_SIZE", 1024, 32768)
        putEnvInt(env, settings, "udpBuffer", "SLOWDNS_UDP_BUFFER", 65536, 16777216)
        putEnvInt(env, settings, "pollInitMs", "SLOWDNS_POLL_INIT_MS", 1, 1000)
        putEnvInt(env, settings, "pollMaxMs", "SLOWDNS_POLL_MAX_MS", 1, 5000)
        putEnvInt(env, settings, "pollLimit", "SLOWDNS_POLL_LIMIT", 1, 1024)
        return env
    }

    private fun putEnvInt(
        env: MutableMap<String, String>,
        settings: JSONObject,
        key: String,
        envName: String,
        min: Int,
        max: Int
    ) {
        rangedInt(settings, key, min, max)?.let { env[envName] = it.toString() }
    }

    private fun rangedInt(settings: JSONObject, key: String, min: Int, max: Int): Int? {
        if (!settings.has(key) || settings.isNull(key)) return null
        val raw = settings.opt(key) ?: return null
        val value: Double? = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        if (value == null || !value.isFinite()) return null
        val longValue = value.toLong()
        if (value != longValue.toDouble()) return null
        if (longValue < min.toLong() || longValue > max.toLong()) return null
        return longValue.toInt()
    }

    private fun hasAnySocksInbound(inbounds: JSONArray?): Boolean {
        if (inbounds == null) return false
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.optJSONObject(i) ?: continue
            if (inbound.optString("protocol", "").equals("socks", ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun findUsableSocksInbound(inbounds: JSONArray?): JSONObject? {
        if (inbounds == null) return null
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.optJSONObject(i) ?: continue
            if (!inbound.optString("protocol", "").equals("socks", ignoreCase = true)) continue
            val port = inbound.optInt("port", 0)
            if (port in 1..65535) return inbound
        }
        return null
    }

    private fun validateConfigStructure(config: JSONObject, expectedSocksPort: Int) {
        val outbounds = config.optJSONArray("outbounds")
        require(outbounds != null && outbounds.length() > 0) {
            "config has no outbounds"
        }
        require((0 until outbounds.length()).any { outbounds.optJSONObject(it) != null }) {
            "config outbounds are invalid"
        }
        val inbounds = config.optJSONArray("inbounds")
        val socks = findUsableSocksInbound(inbounds)
        require(socks != null) {
            "config has no usable SOCKS inbound"
        }
        require(expectedSocksPort in 1..65535) {
            "SOCKS inbound port must be between 1 and 65535"
        }
        val foundPort = socks?.optInt("port", 0) ?: 0
        require(foundPort == expectedSocksPort) {
            "SOCKS inbound port mismatch ($foundPort != $expectedSocksPort)"
        }
    }
}
