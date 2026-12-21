package com.darktunnel.hck.protocol

import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.InjectMode
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/**
 * Real SSH transport using JSch.
 *
 * Supported path: password-authenticated SSH-2 to the profile host/port, with
 * a local SOCKS5 listener. Each SOCKS5 CONNECT opens an SSH direct-tcpip
 * channel to the requested target and relays bytes over it. This is enough for
 * proxy mode and for a future tun2socks bridge; HTTPS/intercepting "inject"
 * modes and DNSTT wrapping are not implemented here and are rejected honestly.
 */
class SshClient : ProtocolClient {

    override val protocol: TunnelProtocol = TunnelProtocol.SSH

    private companion object {
        const val SSH_CONNECT_TIMEOUT_MS = 15_000
        const val SOCKS_HANDSHAKE_TIMEOUT_MS = 15_000
        const val KEEPALIVE_INTERVAL_MS = 15_000
        const val KEEPALIVE_COUNT_MAX = 3
    }

    @Volatile
    private var session: Session? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var clientScope: CoroutineScope? = null

    @Volatile
    private var active = false

    @Volatile
    private var failure: String? = null

    override val lastError: String?
        get() = failure

    private val channels: MutableSet<ChannelDirectTCPIP> =
        Collections.synchronizedSet(mutableSetOf())

    override suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean =
        withContext(Dispatchers.IO) {
            disconnect()
            failure = null
            val host = profile.serverAddress.trim()
            val port = profile.serverPort
            val username = profile.username.trim()
            if (host.isEmpty() || port !in 1..65535) {
                failure = "SSH server host/port is invalid"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "SSH server host/port is invalid")
                return@withContext false
            }
            if (username.isEmpty()) {
                failure = "SSH username is required"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "SSH username is required")
                return@withContext false
            }
            if (profile.password.isEmpty()) {
                failure = "SSH password is required"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "SSH password is required")
                return@withContext false
            }
            if (profile.injectEnabled && profile.injectMode != InjectMode.DISABLE) {
                failure = "SSH inject mode '${profile.injectMode.label}' is not implemented in this rebuild"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "SSH inject mode is not implemented")
                return@withContext false
            }
            if (settings.sshPerformanceMode) {
                AppLog.add(
                    LogLevel.INFO,
                    protocol.name,
                    "SSH performance mode requested; using standard JSch transport settings (semantics unproven)"
                )
            }
            if (settings.checkUdpConnection) {
                AppLog.add(
                    LogLevel.INFO,
                    protocol.name,
                    "Check UDP Connection is enabled but UDP-over-SSH probing is not implemented; TCP SSH remains active"
                )
            }

            var openedSession: Session? = null
            var openedServerSocket: ServerSocket? = null
            try {
                val jsch = JSch()
                val sshSession = jsch.getSession(username, host, port)
                openedSession = sshSession
                sshSession.setPassword(profile.password)
                sshSession.setConfig("StrictHostKeyChecking", "no")
                sshSession.setConfig("PreferredAuthentications", "password,keyboard-interactive")
                if (settings.sshCompression) {
                    sshSession.setConfig("compression.s2c", "zlib")
                    sshSession.setConfig("compression.c2s", "zlib")
                }
                runCatching { sshSession.setServerAliveInterval(KEEPALIVE_INTERVAL_MS) }
                runCatching { sshSession.setServerAliveCountMax(KEEPALIVE_COUNT_MAX) }
                sshSession.connect(SSH_CONNECT_TIMEOUT_MS)
                if (!currentCoroutineContext().isActive) throw CancellationException("Cancelled")

                val ss = ServerSocket()
                openedServerSocket = ss
                ss.reuseAddress = true
                val bindHost = if (settings.allowAccessFromLan) "0.0.0.0" else "127.0.0.1"
                ss.bind(InetSocketAddress(InetAddress.getByName(bindHost), settings.socks5Port))

                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                synchronized(this@SshClient) {
                    session = sshSession
                    serverSocket = ss
                    clientScope = scope
                    active = true
                }
                scope.launch { acceptLoop(ss, sshSession) }

                AppLog.add(
                    LogLevel.INFO,
                    protocol.name,
                    "SSH connected to $host:$port; local SOCKS5 listening on $bindHost:${settings.socks5Port}"
                )
                true
            } catch (t: Throwable) {
                runCatching { openedServerSocket?.close() }
                runCatching { openedSession?.disconnect() }
                if (t is CancellationException) throw t
                val detail = t.message?.take(160) ?: t.javaClass.simpleName
                failure = "SSH connection failed: $detail"
                AppLog.add(LogLevel.ERROR, protocol.name, failure ?: "SSH connection failed")
                false
            }
        }

    @Synchronized
    override fun disconnect() {
        val wasActive = active
        active = false
        val scope = clientScope
        clientScope = null
        scope?.cancel()
        val sockets = synchronized(channels) { channels.toList() }
        channels.clear()
        sockets.forEach { channel -> runCatching { channel.disconnect() } }
        val ss = serverSocket
        serverSocket = null
        runCatching { ss?.close() }
        val current = session
        session = null
        runCatching { current?.disconnect() }
        if (wasActive) {
            AppLog.add(LogLevel.INFO, protocol.name, "Disconnected")
        }
    }

    override fun isConnected(): Boolean {
        val current = session ?: return false
        val ss = serverSocket ?: return false
        return active && current.isConnected && !ss.isClosed
    }

    private suspend fun acceptLoop(ss: ServerSocket, sshSession: Session) {
        while (currentCoroutineContext().isActive && !ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (t: Throwable) {
                if (!ss.isClosed && active) {
                    AppLog.add(
                        LogLevel.WARN,
                        protocol.name,
                        "SOCKS5 accept stopped: ${t.message ?: t.javaClass.simpleName}"
                    )
                }
                break
            }
            val scope = clientScope
            if (scope == null) {
                runCatching { socket.close() }
                break
            }
            scope.launch { handleClient(socket, sshSession) }
        }
    }

    private suspend fun handleClient(socket: Socket, sshSession: Session) =
        withContext(Dispatchers.IO) {
            var channel: ChannelDirectTCPIP? = null
            var output: OutputStream? = null
            var replySent = false
            try {
                socket.soTimeout = SOCKS_HANDSHAKE_TIMEOUT_MS
                val input = socket.getInputStream()
                val rawOutput = socket.getOutputStream()
                output = rawOutput

                if (!socksGreeting(input, rawOutput)) return@withContext
                val target = readSocksConnectRequest(input)
                if (target == null) {
                    writeSocksReply(rawOutput, 0x07)
                    replySent = true
                    return@withContext
                }

                val ch = sshSession.openChannel("direct-tcpip") as? ChannelDirectTCPIP
                if (ch == null) {
                    writeSocksReply(rawOutput, 0x01)
                    replySent = true
                    return@withContext
                }
                channel = ch
                val gatedOutput = GatedOutputStream(rawOutput)
                ch.setHost(target.first)
                ch.setPort(target.second)
                ch.setInputStream(input)
                ch.setOutputStream(gatedOutput)
                ch.connect(SSH_CONNECT_TIMEOUT_MS)
                if (!currentCoroutineContext().isActive) throw CancellationException("Cancelled")

                channels.add(ch)
                writeSocksReply(rawOutput, 0x00)
                replySent = true
                gatedOutput.openAndFlush()
                socket.soTimeout = 0

                while (currentCoroutineContext().isActive && ch.isConnected && !socket.isClosed) {
                    delay(250)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val out = output
                if (!replySent && out != null) {
                    runCatching { writeSocksReply(out, 0x01) }
                }
                if (active) {
                    AppLog.add(
                        LogLevel.DEBUG,
                        protocol.name,
                        "SOCKS5 client channel ended: ${t.message ?: t.javaClass.simpleName}"
                    )
                }
            } finally {
                channel?.let {
                    channels.remove(it)
                    runCatching { it.disconnect() }
                }
                runCatching { socket.close() }
            }
        }

    private fun socksGreeting(input: InputStream, output: OutputStream): Boolean {
        val version = input.read()
        if (version != 5) return false
        val methodCount = input.read()
        if (methodCount <= 0) return false
        val methods = ByteArray(methodCount)
        if (!readFully(input, methods)) return false
        val supportsNoAuth = methods.any { (it.toInt() and 0xff) == 0 }
        if (!supportsNoAuth) {
            runCatching {
                output.write(byteArrayOf(5, 0xff.toByte()))
                output.flush()
            }
            return false
        }
        output.write(byteArrayOf(5, 0))
        output.flush()
        return true
    }

    private fun readSocksConnectRequest(input: InputStream): Pair<String, Int>? {
        val header = ByteArray(4)
        if (!readFully(input, header)) return null
        if ((header[0].toInt() and 0xff) != 5) return null
        if ((header[1].toInt() and 0xff) != 1) return null
        val addressType = header[3].toInt() and 0xff
        val host = when (addressType) {
            1 -> {
                val bytes = ByteArray(4)
                if (!readFully(input, bytes)) return null
                InetAddress.getByAddress(bytes).hostAddress ?: return null
            }
            3 -> {
                val length = input.read()
                if (length <= 0) return null
                val bytes = ByteArray(length)
                if (!readFully(input, bytes)) return null
                String(bytes, Charsets.US_ASCII)
            }
            4 -> {
                val bytes = ByteArray(16)
                if (!readFully(input, bytes)) return null
                InetAddress.getByAddress(bytes).hostAddress ?: return null
            }
            else -> return null
        }
        val portBytes = ByteArray(2)
        if (!readFully(input, portBytes)) return null
        val port = ((portBytes[0].toInt() and 0xff) shl 8) or
            (portBytes[1].toInt() and 0xff)
        if (host.isBlank() || port !in 1..65535) return null
        return host to port
    }

    private fun writeSocksReply(output: OutputStream, code: Int) {
        output.write(
            byteArrayOf(
                5,
                code.toByte(),
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0
            )
        )
        output.flush()
    }

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private class GatedOutputStream(private val target: OutputStream) : OutputStream() {
        private val lock = Any()
        private var open = false
        private val pending = ByteArrayOutputStream()

        override fun write(b: Int) {
            synchronized(lock) {
                if (open) target.write(b) else pending.write(b)
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            synchronized(lock) {
                if (open) target.write(b, off, len) else pending.write(b, off, len)
            }
        }

        override fun flush() {
            synchronized(lock) {
                if (open) target.flush()
            }
        }

        override fun close() {
            synchronized(lock) {
                if (open) target.flush()
            }
        }

        fun openAndFlush() {
            synchronized(lock) {
                open = true
                if (pending.size() > 0) {
                    target.write(pending.toByteArray())
                    pending.reset()
                }
                target.flush()
            }
        }
    }
}
