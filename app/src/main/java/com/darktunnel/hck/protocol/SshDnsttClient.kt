package com.darktunnel.hck.protocol

import com.darktunnel.hck.DarkTunnelApplication
import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.dnsttRecordTypeCode
import com.darktunnel.hck.model.normalizeDnsttRecordType
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SshDnsttClient(
    override val protocol: TunnelProtocol = TunnelProtocol.SSH_DNSTT
) : ProtocolClient {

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

    private class PasswordUserInfo(
        private val password: String
    ) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = true
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = true
        override fun showMessage(message: String?) = Unit

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?
        ): Array<String> = Array(prompt?.size ?: 0) { password }
    }

    private companion object {
        const val TAG = "SSH_DNSTT"
        const val DNSTT_LISTEN_TIMEOUT_MS = 15_000L
        const val SSH_CONNECT_TIMEOUT_MS = 60_000
        const val CHANNEL_CONNECT_TIMEOUT_MS = 30_000
        const val MAX_LOG_LINES = 80
        val PUBKEY_REGEX = Regex("^[0-9a-fA-F]{64}$")
        val DOMAIN_REGEX = Regex(
            "^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?" +
                "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$"
        )
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var session: Session? = null

    @Volatile
    private var socksServer: ServerSocket? = null

    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var udpGwClient: UdpGwClient? = null

    @Volatile
    private var active = false

    @Volatile
    private var failure: String? = null

    @Volatile
    private var resolvedSocksPort = 0

    @Volatile
    private var currentCapture: OutputCapture? = null

    private val socksLogCount = AtomicInteger(0)
    private val socksRejectLogCount = AtomicInteger(0)

    private val clientSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private val udpSockets: MutableSet<DatagramSocket> =
        Collections.newSetFromMap(ConcurrentHashMap<DatagramSocket, Boolean>())

    override val lastError: String?
        get() = failure

    override val localSocksPort: Int
        get() = resolvedSocksPort

    override fun isConnected(): Boolean {
        if (!active) return false
        val proc = process ?: return false
        if (!isAlive(proc)) {
            if (failure == null) {
                failure = processExitMessage(proc, currentCapture)
            }
            return false
        }
        val ssh = session ?: return false
        if (!ssh.isConnected) {
            if (failure == null) {
                failure = "SSH session over DNSTT disconnected"
            }
            return false
        }
        val server = socksServer ?: return false
        return !server.isClosed
    }

    override suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean =
        withContext(Dispatchers.IO) {
            disconnect()
            failure = null
            resolvedSocksPort = 0
            currentCapture = null

            val validationError = validate(profile)
            if (validationError != null) {
                failure = validationError
                AppLog.add(LogLevel.ERROR, TAG, validationError)
                return@withContext false
            }
            val resolver = parseResolver(profile.dnsttResolver)
            if (resolver == null) {
                failure = "DNSTT DNS resolver is invalid: '${profile.dnsttResolver.trim()}'"
                AppLog.add(LogLevel.ERROR, TAG, failure ?: "invalid resolver")
                return@withContext false
            }

            val ctx = DarkTunnelApplication.appContext
                ?: run {
                    failure = "Application context is unavailable"
                    AppLog.add(LogLevel.ERROR, TAG, failure ?: "no context")
                    return@withContext false
                }

            try {
                val nativeDir = ctx.applicationInfo?.nativeLibraryDir.orEmpty()
                val dnsttBin = File(nativeDir, "libdnstt.so")
                if (!ensureExecutable(dnsttBin)) {
                    failure = "libdnstt.so is missing or not executable in nativeLibraryDir"
                    AppLog.add(LogLevel.ERROR, TAG, failure ?: "libdnstt missing")
                    return@withContext false
                }

                val dnsttPort = pickFreePort()
                val domain = profile.dnsttDomain.trim().trimEnd('.')
                val pubkey = profile.dnsttPubkey.trim().lowercase()
                val recordType = normalizeDnsttRecordType(profile.dnsttRecordType)
                    ?: throw IllegalArgumentException(
                        "DNSTT custom type is invalid: '${profile.dnsttRecordType.trim()}'"
                    )
                val recordCode = dnsttRecordTypeCode(recordType)
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "Starting DNSTT: resolver=${resolver.first} ${resolver.second} " +
                        "domain=$domain type=$recordType (qtype $recordCode) " +
                        "engine=${if (profile.dnsttEngine2) "2/XQ" else "1/KCP"} " +
                        "pubkey=${pubkey.take(8)}... local=127.0.0.1:$dnsttPort"
                )
                val command = mutableListOf(
                    dnsttBin.absolutePath,
                    resolver.first,
                    resolver.second,
                    "-utls",
                    "none",
                    "-type",
                    recordType
                )
                if (profile.dnsttEngine2) command.add("-e2")
                command.addAll(
                    listOf("-pubkey", pubkey, domain, "127.0.0.1:$dnsttPort")
                )
                val builder = ProcessBuilder(command)
                builder.environment()["GOMAXPROCS"] = "2"
                builder.directory(ctx.filesDir)
                builder.redirectErrorStream(true)
                val started = builder.start()
                val capture = OutputCapture()
                process = started
                currentCapture = capture
                drainOutput(started, capture)

                if (!waitForReady(started, capture)) {
                    val output = capture.text()
                    failure = if (!isAlive(started)) {
                        processExitMessage(started, capture)
                    } else {
                        "DNSTT client did not report READY for 127.0.0.1:$dnsttPort" +
                            if (output.isNotBlank()) ": ${output.take(500)}" else ""
                    }
                    AppLog.add(LogLevel.ERROR, TAG, failure ?: "dnstt listen failed")
                    disconnect()
                    return@withContext false
                }
                if (!currentCoroutineContext().isActive) {
                    disconnect()
                    throw CancellationException("Cancelled")
                }

                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "DNSTT local listener ready; SSH login as '${profile.sshUsername.trim()}' " +
                        "for ${profile.serverAddress.trim()}:${profile.serverPort} via SlowDNS"
                )
                val ssh = connectSsh(profile, dnsttPort)
                session = ssh
                if (!currentCoroutineContext().isActive) {
                    disconnect()
                    throw CancellationException("Cancelled")
                }

                val socksPort = settings.socks5Port
                startSocksServer(ssh, profile, socksPort)
                if (!ssh.isConnected || !isAlive(started)) {
                    throw IllegalStateException("SSH or DNSTT client died during startup")
                }
                active = true
                resolvedSocksPort = socksPort
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "SSH over DNSTT connected; local SOCKS5 listening on " +
                        "127.0.0.1:$socksPort (TCP via SSH, UDP/DNS via " +
                        "BadVPN UDPGW ${profile.udpgwHost.trim()}:${profile.udpgwPort})"
                )
                true
            } catch (t: Throwable) {
                val output = currentCapture?.text().orEmpty()
                disconnect()
                if (t is CancellationException) throw t
                failure = "SSH DNSTT connection failed: " +
                    (t.message?.take(240) ?: t.javaClass.simpleName) +
                    if (output.isNotBlank()) " | dnstt: ${output.take(400)}" else ""
                AppLog.add(LogLevel.ERROR, TAG, failure ?: "ssh dnstt failed")
                false
            }
        }

    @Synchronized
    override fun disconnect() {
        val wasActive = active
        active = false
        resolvedSocksPort = 0
        val server = socksServer
        socksServer = null
        runCatching { server?.close() }
        val sockets = clientSockets.toList()
        clientSockets.clear()
        sockets.forEach { runCatching { it.close() } }
        val udpGw = udpGwClient
        udpGwClient = null
        runCatching { udpGw?.close() }
        val datagramSockets = udpSockets.toList()
        udpSockets.clear()
        datagramSockets.forEach { runCatching { it.close() } }
        val pool = executor
        executor = null
        runCatching { pool?.shutdownNow() }
        val ssh = session
        session = null
        runCatching { ssh?.disconnect() }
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
            AppLog.add(LogLevel.INFO, TAG, "SSH DNSTT stopped")
        }
    }

    private fun validate(profile: TunnelProfile): String? {
        if (profile.sshUsername.isBlank()) return "SSH username is empty"
        if (profile.password.isEmpty()) return "SSH password is empty"
        val domain = profile.dnsttDomain.trim().trimEnd('.')
        if (!DOMAIN_REGEX.matches(domain)) {
            return "DNSTT NS domain is invalid: '${profile.dnsttDomain.trim()}'"
        }
        if (profile.dnsttResolver.isBlank()) return "DNSTT DNS resolver is empty"
        val recordType = normalizeDnsttRecordType(profile.dnsttRecordType)
            ?: return "DNSTT custom type is invalid: '${profile.dnsttRecordType.trim()}' " +
                "(use AUTO, a qtype name like TXT/AAAA/HTTPS, a 1F label like 1FT5, " +
                "TYPE28, or a number 1-65535)"
        if (profile.dnsttEngine2) {
            if (recordType == "AUTO") {
                return "DNSTT engine 2 (XQ) needs an explicit custom type, not AUTO"
            }
            val resolver = parseResolver(profile.dnsttResolver)
            if (resolver == null || resolver.first != "-udp") {
                return "DNSTT engine 2 (XQ) needs a UDP DNS resolver"
            }
        }
        if (!PUBKEY_REGEX.matches(profile.dnsttPubkey.trim())) {
            return "DNSTT pubkey must be 64 hex characters"
        }
        if (profile.udpgwHost.isBlank() ||
            profile.udpgwHost.any { it.isWhitespace() }
        ) {
            return "UDPGW host is invalid"
        }
        if (profile.udpgwPort !in 1..65535) {
            return "UDPGW port must be between 1 and 65535"
        }
        return null
    }

    private fun parseResolver(raw: String): Pair<String, String>? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val lower = value.lowercase()
        return when {
            lower.startsWith("https://") -> {
                if (value.any { it.isWhitespace() }) return null
                val authority = value.substringAfter("://").substringBefore('/')
                if (authority.isEmpty() || authority.contains(',')) return null
                val portPart = if (authority.startsWith("[")) {
                    val close = authority.indexOf(']')
                    if (close <= 1) return null
                    val rest = authority.substring(close + 1)
                    if (rest.isEmpty()) ""
                    else if (rest.startsWith(":")) rest.substring(1)
                    else return null
                } else {
                    if (authority.substringBefore(':').isEmpty()) return null
                    authority.substringAfter(':', "")
                }
                if (portPart.isNotEmpty()) {
                    val port = portPart.toIntOrNull() ?: return null
                    if (port !in 1..65535) return null
                }
                "-doh" to value
            }
            lower.startsWith("tls://") -> {
                if (value.any { it.isWhitespace() }) return null
                val hostPort = normalizeHostPort(value.substring(6), 853) ?: return null
                "-dot" to hostPort
            }
            lower.startsWith("tcp://") -> {
                if (value.any { it.isWhitespace() }) return null
                val hostPort = normalizeHostPort(value.substring(6), 53) ?: return null
                "-tcp" to hostPort
            }
            lower.startsWith("udp://") -> parseUdpResolvers(value.substring(6))
            lower.contains("://") -> null
            else -> parseUdpResolvers(value)
        }
    }

    private fun parseUdpResolvers(value: String): Pair<String, String>? {
        val parts = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val normalized = parts.map { part ->
            if (part.any { it.isWhitespace() }) return null
            normalizeHostPort(part, 53) ?: return null
        }.distinct()
        return "-udp" to normalized.joinToString(",")
    }

    private fun normalizeHostPort(value: String, defaultPort: Int): String? {
        if (value.isEmpty() || value.any { it.isWhitespace() } || value.contains('/')) return null
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close <= 1) return null
            val host = value.substring(1, close)
            val rest = value.substring(close + 1)
            if (rest.isEmpty()) return "[$host]:$defaultPort"
            if (!rest.startsWith(":")) return null
            val port = rest.substring(1).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return "[$host]:$port"
        }
        val colons = value.count { it == ':' }
        return when {
            colons == 0 -> "$value:$defaultPort"
            colons == 1 -> {
                val host = value.substringBefore(':')
                val port = value.substringAfter(':').toIntOrNull() ?: return null
                if (host.isEmpty() || port !in 1..65535) null else "$host:$port"
            }
            else -> "[$value]:$defaultPort"
        }
    }

    private fun connectSsh(profile: TunnelProfile, dnsttPort: Int): Session {
        val jsch = JSch()
        val ssh = jsch.getSession(profile.sshUsername.trim(), "127.0.0.1", dnsttPort)
        ssh.setPassword(profile.password.toByteArray(Charsets.UTF_8))
        ssh.userInfo = PasswordUserInfo(profile.password)
        ssh.setConfig("StrictHostKeyChecking", "no")
        ssh.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        ssh.setServerAliveInterval(15_000)
        ssh.setServerAliveCountMax(4)
        ssh.connect(SSH_CONNECT_TIMEOUT_MS)
        return ssh
    }

    private fun startSocksServer(ssh: Session, profile: TunnelProfile, socksPort: Int) {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), socksPort), 128)
        socksServer = server
        val udpGw = UdpGwClient(
            ssh,
            profile.udpgwHost.trim().ifBlank { "127.0.0.1" },
            profile.udpgwPort
        )
        udpGwClient = udpGw
        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "ssh-dnstt-socks").apply { isDaemon = true }
        }
        executor = pool
        thread(isDaemon = true, name = "ssh-dnstt-socks-accept") {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                clientSockets.add(client)
                runCatching {
                    pool.execute { handleSocksClient(ssh, udpGw, client) }
                }.onFailure {
                    clientSockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }
    }

    private fun handleSocksClient(ssh: Session, udpGw: UdpGwClient, client: Socket) {
        var channel: ChannelDirectTCPIP? = null
        var repliedSuccess = false
        try {
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val greeting = readExactly(input, 2)
            if (greeting[0].toInt() != 0x05) return
            val methods = readExactly(input, greeting[1].toInt() and 0xFF)
            if (methods.none { it.toInt() == 0x00 }) {
                output.write(byteArrayOf(0x05, 0xFF.toByte()))
                output.flush()
                return
            }
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            val header = readExactly(input, 4)
            if (header[0].toInt() != 0x05) return
            val command = header[1].toInt() and 0xFF
            val addressType = header[3].toInt() and 0xFF
            val host = when (addressType) {
                0x01 -> {
                    val bytes = readExactly(input, 4)
                    bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }
                }
                0x03 -> {
                    val length = readExactly(input, 1)[0].toInt() and 0xFF
                    if (length == 0) return
                    String(readExactly(input, length), Charsets.UTF_8)
                }
                0x04 -> InetAddress.getByAddress(readExactly(input, 16)).hostAddress ?: return
                else -> {
                    writeSocksReply(output, 0x08)
                    return
                }
            }
            val portBytes = readExactly(input, 2)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            if (command == 0x03) {
                repliedSuccess = handleUdpAssociate(udpGw, client, input, output)
                return
            }
            if (command != 0x01) {
                if (socksRejectLogCount.incrementAndGet() <= 10) {
                    AppLog.add(
                        LogLevel.WARN,
                        TAG,
                        "SOCKS command $command to $host:$port rejected"
                    )
                }
                writeSocksReply(output, 0x07)
                return
            }
            if (port !in 1..65535 || host.isBlank()) {
                writeSocksReply(output, 0x04)
                return
            }
            if (!ssh.isConnected) {
                writeSocksReply(output, 0x04)
                return
            }

            val opened = ssh.openChannel("direct-tcpip") as ChannelDirectTCPIP
            channel = opened
            opened.setHost(host)
            opened.setPort(port)
            opened.setOrgIPAddress("127.0.0.1")
            opened.setOrgPort(client.port)
            val channelInput = opened.inputStream
            val channelOutput = opened.outputStream
            opened.connect(CHANNEL_CONNECT_TIMEOUT_MS)
            client.soTimeout = 0
            writeSocksReply(output, 0x00)
            repliedSuccess = true
            if (socksLogCount.incrementAndGet() <= 60) {
                AppLog.add(LogLevel.INFO, TAG, "SOCKS TCP $host:$port connected via SSH")
            }

            val pool = executor
            if (pool == null) return
            val upstream = pool.submit {
                pump(input, channelOutput) {
                    runCatching { channelOutput.close() }
                }
            }
            pump(channelInput, output) {
                runCatching { client.shutdownOutput() }
            }
            runCatching { client.close() }
            runCatching { upstream.get() }
        } catch (_: Throwable) {
            runCatching {
                if (!repliedSuccess && !client.isClosed) {
                    writeSocksReply(client.getOutputStream(), 0x05)
                }
            }
        } finally {
            runCatching { channel?.disconnect() }
            clientSockets.remove(client)
            runCatching { client.close() }
        }
    }

    private fun handleUdpAssociate(
        udpGw: UdpGwClient,
        client: Socket,
        input: InputStream,
        output: OutputStream
    ): Boolean {
        val udpSocket = DatagramSocket(
            InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)
        )
        udpSockets.add(udpSocket)
        try {
            client.soTimeout = 0
            writeSocksReply(output, 0x00, udpSocket.localPort)
            if (socksLogCount.incrementAndGet() <= 60) {
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "SOCKS UDP ASSOCIATE on 127.0.0.1:${udpSocket.localPort} " +
                        "via BadVPN UDPGW"
                )
            }
            val pool = executor
            if (pool != null) {
                runCatching {
                    pool.execute {
                        val buffer = ByteArray(1024)
                        runCatching {
                            while (input.read(buffer) >= 0) {
                            }
                        }
                        runCatching { udpSocket.close() }
                    }
                }
            }
            val buffer = ByteArray(65_535)
            while (!udpSocket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    udpSocket.receive(packet)
                } catch (_: Throwable) {
                    break
                }
                val source = packet.socketAddress as? InetSocketAddress ?: continue
                if (!source.address.isLoopbackAddress) continue
                val data = packet.data.copyOf(packet.length)
                if (data.size < 4) continue
                if (data[0].toInt() != 0 || data[1].toInt() != 0) continue
                if (data[2].toInt() != 0) continue
                val addressType = data[3].toInt() and 0xFF
                val addressLength = when (addressType) {
                    0x01 -> 4
                    0x04 -> 16
                    else -> {
                        if (socksRejectLogCount.incrementAndGet() <= 10) {
                            AppLog.add(
                                LogLevel.WARN,
                                TAG,
                                "SOCKS UDP address type $addressType rejected"
                            )
                        }
                        continue
                    }
                }
                if (data.size < 4 + addressLength + 2) continue
                val destination = data.copyOfRange(4, 4 + addressLength)
                val portOffset = 4 + addressLength
                val destinationPort =
                    ((data[portOffset].toInt() and 0xFF) shl 8) or
                        (data[portOffset + 1].toInt() and 0xFF)
                val payload = data.copyOfRange(portOffset + 2, data.size)
                val sent = udpGw.send(
                    udpSocket,
                    source,
                    destination,
                    destinationPort,
                    payload
                )
                if (!sent && socksRejectLogCount.incrementAndGet() <= 10) {
                    AppLog.add(
                        LogLevel.WARN,
                        TAG,
                        "SOCKS UDP to " +
                            InetAddress.getByAddress(destination).hostAddress +
                            ":$destinationPort dropped, UDPGW unavailable"
                    )
                }
            }
            return true
        } finally {
            udpGw.removeSocket(udpSocket)
            udpSockets.remove(udpSocket)
            runCatching { udpSocket.close() }
        }
    }

    private fun pump(input: InputStream, output: OutputStream, onEof: () -> Unit) {
        val buffer = ByteArray(16_384)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { onEof() }
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw IllegalStateException("SOCKS client closed the connection")
            offset += read
        }
        return buffer
    }

    private fun writeSocksReply(output: OutputStream, reply: Int, bindPort: Int = 0) {
        output.write(
            byteArrayOf(
                0x05,
                reply.toByte(),
                0x00,
                0x01,
                0x7F,
                0x00,
                0x00,
                0x01,
                ((bindPort shr 8) and 0xFF).toByte(),
                (bindPort and 0xFF).toByte()
            )
        )
        output.flush()
    }

    private fun pickFreePort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private suspend fun waitForReady(proc: Process, capture: OutputCapture): Boolean {
        val deadline = System.currentTimeMillis() + DNSTT_LISTEN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive(proc)) return false
            if (capture.text().lineSequence().any { it.contains("READY ") }) {
                return true
            }
            delay(100)
        }
        return false
    }

    private fun drainOutput(proc: Process, capture: OutputCapture) {
        thread(isDaemon = true, name = "dnstt-output") {
            var lines = 0
            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        capture.append(line)
                        if (lines < MAX_LOG_LINES) {
                            lines++
                            AppLog.add(LogLevel.INFO, "DNSTT", line.take(200))
                        }
                    }
                }
            }.onFailure { t ->
                capture.append("output read error: ${t.message ?: t.javaClass.simpleName}")
            }
            if (active && failure == null) {
                failure = processExitMessage(proc, capture)
                AppLog.add(LogLevel.ERROR, TAG, failure ?: "DNSTT client exited")
            }
        }
    }

    private fun ensureExecutable(file: File): Boolean {
        if (!file.isFile) return false
        if (file.canExecute()) return true
        val changed = runCatching { file.setExecutable(true, false) }.getOrDefault(false)
        return changed && file.canExecute()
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
        return "DNSTT client exited" +
            (if (exit != null) " (exit $exit)" else "") +
            if (detail.isNotBlank()) ": ${detail.take(500)}" else ""
    }
}
