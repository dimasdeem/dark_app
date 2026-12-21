package com.darktunnel.hck.vpn

import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DnsTcpForwarder(
    private val socksPort: Int,
    private val upstreamIps: List<String>
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    private val failureCount = AtomicInteger(0)

    private val activeSockets: MutableSet<Socket> =
        Collections.synchronizedSet(mutableSetOf())

    val port: Int
        get() = serverSocket?.localPort ?: 0

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        val socket = ServerSocket()
        serverSocket = socket
        return try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            running = true
            thread(isDaemon = true, name = "dns-tcp-forwarder") { acceptLoop(socket) }
            AppLog.add(
                LogLevel.INFO,
                TAG,
                "DNS forwarder listening on 127.0.0.1:${socket.localPort} " +
                    "-> SOCKS5 127.0.0.1:$socksPort -> ${upstreamIps.joinToString(",")}:53"
            )
            true
        } catch (t: Throwable) {
            AppLog.add(LogLevel.ERROR, TAG, "DNS forwarder failed to start: ${t.message}")
            stop()
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        val server = serverSocket
        serverSocket = null
        runCatching { server?.close() }
        val sockets = synchronized(activeSockets) { activeSockets.toList() }
        activeSockets.clear()
        sockets.forEach { runCatching { it.close() } }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (_: Throwable) {
                break
            }
            if (!running) {
                runCatching { client.close() }
                break
            }
            activeSockets.add(client)
            thread(isDaemon = true, name = "dns-tcp-client") { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        var remote: Socket? = null
        try {
            client.soTimeout = RELAY_TIMEOUT_MS
            var lastError: String? = null
            for (upstream in upstreamIps) {
                if (!running) return
                try {
                    remote = socksConnect(upstream, 53)
                    break
                } catch (t: Throwable) {
                    lastError = "${upstream}: ${t.message ?: t.javaClass.simpleName}"
                }
            }
            val upstreamSocket = remote ?: run {
                val count = failureCount.incrementAndGet()
                if (count == 1 || count % 20 == 0) {
                    AppLog.add(
                        LogLevel.WARN,
                        TAG,
                        "DNS upstream via SOCKS failed ($count): $lastError"
                    )
                }
                return
            }
            if (!running) return
            upstreamSocket.soTimeout = RELAY_TIMEOUT_MS
            val up = thread(isDaemon = true, name = "dns-tcp-up") {
                relay(client.getInputStream(), upstreamSocket.getOutputStream())
                runCatching { upstreamSocket.shutdownOutput() }
            }
            relay(upstreamSocket.getInputStream(), client.getOutputStream())
            runCatching { client.shutdownOutput() }
            up.join(1000)
        } catch (_: Throwable) {
        } finally {
            remote?.let { activeSockets.remove(it); runCatching { it.close() } }
            activeSockets.remove(client)
            runCatching { client.close() }
        }
    }

    private fun relay(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(4096)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    output.write(buffer, 0, read)
                    output.flush()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun socksConnect(host: String, port: Int): Socket {
        val socket = Socket()
        activeSockets.add(socket)
        try {
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), CONNECT_TIMEOUT_MS)
            socket.soTimeout = CONNECT_TIMEOUT_MS
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greeting = readExactly(input, 2)
            require(greeting[0].toInt() == 0x05 && greeting[1].toInt() == 0x00) {
                "SOCKS greeting rejected"
            }
            val ipBytes = InetAddress.getByName(host).address
            val addressType = when (ipBytes.size) {
                4 -> 0x01
                16 -> 0x04
                else -> throw IllegalStateException("upstream DNS address family unsupported: $host")
            }
            val request = ByteArray(4 + ipBytes.size + 2)
            request[0] = 0x05
            request[1] = 0x01
            request[2] = 0x00
            request[3] = addressType.toByte()
            System.arraycopy(ipBytes, 0, request, 4, ipBytes.size)
            request[4 + ipBytes.size] = (port shr 8).toByte()
            request[5 + ipBytes.size] = port.toByte()
            out.write(request)
            out.flush()
            val header = readExactly(input, 4)
            require(header[0].toInt() == 0x05) { "SOCKS reply version invalid" }
            require(header[1].toInt() == 0x00) { "SOCKS connect reply ${header[1].toInt()}" }
            when (header[3].toInt()) {
                0x01 -> readExactly(input, 4 + 2)
                0x03 -> {
                    val len = readExactly(input, 1)[0].toInt() and 0xFF
                    readExactly(input, len + 2)
                }
                0x04 -> readExactly(input, 16 + 2)
                else -> throw IllegalStateException("SOCKS reply address type ${header[3].toInt()}")
            }
            return socket
        } catch (t: Throwable) {
            activeSockets.remove(socket)
            runCatching { socket.close() }
            throw t
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val data = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(data, offset, count - offset)
            require(read >= 0) { "unexpected EOF from SOCKS server" }
            offset += read
        }
        return data
    }

    private companion object {
        const val TAG = "DnsTcpForwarder"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val RELAY_TIMEOUT_MS = 30_000
    }
}
