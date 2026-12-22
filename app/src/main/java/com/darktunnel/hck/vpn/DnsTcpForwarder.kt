package com.darktunnel.hck.vpn

import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

class DnsTcpForwarder(
    private val socksPort: Int,
    private val upstreamIps: List<String>
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    private val pathCounts = mutableMapOf<String, Int>()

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
                    "-> SOCKS5 127.0.0.1:$socksPort -> ${upstreamIps.joinToString(",")} (TCP/53, DoH/443)"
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
        try {
            client.soTimeout = CLIENT_IDLE_TIMEOUT_MS
            while (running) {
                val query = readClientQuery(client.getInputStream()) ?: break
                if (!running) return
                val response = resolveQuery(query) ?: return
                writeFramed(client.getOutputStream(), response)
            }
        } catch (_: Throwable) {
        } finally {
            closeSocket(client)
        }
    }

    private fun readClientQuery(input: InputStream): ByteArray? {
        val first = input.read()
        if (first < 0) return null
        val second = input.read()
        if (second < 0) throw EOFException("truncated DNS length")
        val length = ((first and 0xFF) shl 8) or (second and 0xFF)
        if (length !in MIN_DNS_MESSAGE_BYTES..MAX_DNS_MESSAGE_BYTES) {
            throw IOException("invalid DNS TCP query length $length")
        }
        return readExactly(input, length)
    }

    private fun writeFramed(output: OutputStream, message: ByteArray) {
        output.write(byteArrayOf((message.size shr 8).toByte(), message.size.toByte()))
        output.write(message)
        output.flush()
    }

    private fun resolveQuery(query: ByteArray): ByteArray? {
        val started = System.currentTimeMillis()
        val deadline = started + QUERY_BUDGET_MS
        for (upstream in upstreamIps) {
            if (!running) return null
            if (remaining(deadline) <= 0) break
            attemptTcp(upstream, query, deadline)?.let { return it }
            if (!running) return null
            if (remaining(deadline) <= 0) break
            attemptDoh(upstream, query, deadline)?.let { return it }
        }
        if (running) {
            logThrottled(
                "query",
                false,
                "DNS query failed on all paths after ${System.currentTimeMillis() - started}ms"
            )
        }
        return null
    }

    private fun attemptTcp(upstream: String, query: ByteArray, deadline: Long): ByteArray? {
        val connectTimeout = minOf(TCP_CONNECT_TIMEOUT_MS, remaining(deadline))
        if (connectTimeout <= 0) return null
        val started = System.currentTimeMillis()
        var socket: Socket? = null
        try {
            val connected = socksConnect(upstream, DNS_PORT, connectTimeout)
            socket = connected
            val responseTimeout = minOf(TCP_RESPONSE_TIMEOUT_MS, remaining(deadline))
            if (responseTimeout <= 0) throw SocketTimeoutException("query budget exhausted")
            connected.soTimeout = responseTimeout
            val output = connected.getOutputStream()
            writeFramed(output, query)
            val response = readFramed(connected.getInputStream())
            validateResponse(query, response)
            logThrottled(
                "tcp:$upstream",
                true,
                "DNS TCP $upstream:$DNS_PORT ok in ${System.currentTimeMillis() - started}ms (${response.size}B)"
            )
            return response
        } catch (t: Throwable) {
            if (running) {
                logThrottled(
                    "tcp:$upstream",
                    false,
                    "DNS TCP $upstream:$DNS_PORT failed in ${System.currentTimeMillis() - started}ms: " +
                        (t.message ?: t.javaClass.simpleName)
                )
            }
            return null
        } finally {
            closeSocket(socket)
        }
    }

    private fun attemptDoh(upstream: String, query: ByteArray, deadline: Long): ByteArray? {
        val connectTimeout = minOf(DOH_CONNECT_TIMEOUT_MS, remaining(deadline))
        if (connectTimeout <= 0) return null
        val started = System.currentTimeMillis()
        var tcpSocket: Socket? = null
        var tlsSocket: SSLSocket? = null
        try {
            val connected = socksConnect(upstream, DOH_PORT, connectTimeout)
            tcpSocket = connected
            val handshakeTimeout = minOf(DOH_RESPONSE_TIMEOUT_MS, remaining(deadline))
            if (handshakeTimeout <= 0) throw SocketTimeoutException("query budget exhausted")
            connected.soTimeout = handshakeTimeout
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(connected, upstream, DOH_PORT, true) as SSLSocket
            tlsSocket = ssl
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = params
            ssl.soTimeout = handshakeTimeout
            ssl.startHandshake()
            val httpTimeout = minOf(DOH_RESPONSE_TIMEOUT_MS, remaining(deadline))
            if (httpTimeout <= 0) throw SocketTimeoutException("query budget exhausted")
            ssl.soTimeout = httpTimeout
            writeDohRequest(ssl.getOutputStream(), upstream, query)
            val response = readDohResponse(ssl.getInputStream())
            validateResponse(query, response)
            logThrottled(
                "doh:$upstream",
                true,
                "DNS DoH $upstream:$DOH_PORT ok in ${System.currentTimeMillis() - started}ms (${response.size}B)"
            )
            return response
        } catch (t: Throwable) {
            if (running) {
                logThrottled(
                    "doh:$upstream",
                    false,
                    "DNS DoH $upstream:$DOH_PORT failed in ${System.currentTimeMillis() - started}ms: " +
                        (t.message ?: t.javaClass.simpleName)
                )
            }
            return null
        } finally {
            runCatching { tlsSocket?.close() }
            closeSocket(tcpSocket)
        }
    }

    private fun writeDohRequest(output: OutputStream, host: String, query: ByteArray) {
        val hostHeader = if (host.contains(':')) "[$host]" else host
        val headers = "POST /dns-query HTTP/1.1\r\n" +
            "Host: $hostHeader\r\n" +
            "Accept: application/dns-message\r\n" +
            "Content-Type: application/dns-message\r\n" +
            "Content-Length: ${query.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(query)
        output.flush()
    }

    private fun readDohResponse(input: InputStream): ByteArray {
        val headerText = readHttpHeaders(input)
        val lines = headerText.split("\r\n")
        val statusLine = lines.firstOrNull() ?: throw IOException("empty HTTP response")
        val statusParts = statusLine.trim().split(Regex("\\s+"))
        if (statusParts.size < 2 || statusParts[1].toIntOrNull() != 200) {
            throw IOException("DoH HTTP status ${statusParts.getOrNull(1) ?: "?"}")
        }
        var contentLength: Int? = null
        var chunked = false
        for (line in lines.drop(1)) {
            val index = line.indexOf(':')
            if (index <= 0) continue
            val name = line.substring(0, index).trim().lowercase()
            val value = line.substring(index + 1).trim()
            when (name) {
                "content-length" -> contentLength = value.toIntOrNull()
                "transfer-encoding" -> if (value.contains("chunked", ignoreCase = true)) chunked = true
            }
        }
        val length = contentLength
        val body = when {
            chunked -> readChunkedBody(input)
            length != null -> {
                if (length !in MIN_DNS_MESSAGE_BYTES..MAX_DNS_MESSAGE_BYTES) {
                    throw IOException("invalid DoH content length $length")
                }
                readExactly(input, length)
            }
            else -> readBodyUntilEof(input)
        }
        if (body.size !in MIN_DNS_MESSAGE_BYTES..MAX_DNS_MESSAGE_BYTES) {
            throw IOException("invalid DoH response length ${body.size}")
        }
        return body
    }

    private fun readHttpHeaders(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < MAX_HTTP_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) throw EOFException("HTTP headers truncated")
            out.write(b)
            when {
                b == 13 && (matched == 0 || matched == 2) -> matched++
                b == 10 && (matched == 1 || matched == 3) -> matched++
                b == 13 -> matched = 1
                else -> matched = 0
            }
            if (matched == 4) return String(out.toByteArray(), Charsets.ISO_8859_1)
        }
        throw IOException("HTTP headers too large")
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(input)
            val size = line.substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("invalid chunk size")
            if (size < 0 || out.size() + size > MAX_DNS_MESSAGE_BYTES) {
                throw IOException("invalid chunk size $size")
            }
            if (size == 0) {
                while (readAsciiLine(input).isNotEmpty()) {
                }
                break
            }
            out.write(readExactly(input, size))
            val crlf = readExactly(input, 2)
            if (crlf[0] != 13.toByte() || crlf[1] != 10.toByte()) {
                throw IOException("invalid chunk terminator")
            }
        }
        return out.toByteArray()
    }

    private fun readAsciiLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (out.size() <= MAX_HTTP_LINE_BYTES) {
            val b = input.read()
            if (b < 0) throw EOFException("HTTP line truncated")
            if (b == 10) {
                val bytes = out.toByteArray()
                val length = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == 13.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, length, Charsets.ISO_8859_1)
            }
            out.write(b)
        }
        throw IOException("HTTP line too long")
    }

    private fun readBodyUntilEof(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                if (out.size() + read > MAX_DNS_MESSAGE_BYTES) {
                    throw IOException("DoH response too large")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun readFramed(input: InputStream): ByteArray {
        val prefix = readExactly(input, 2)
        val length = ((prefix[0].toInt() and 0xFF) shl 8) or (prefix[1].toInt() and 0xFF)
        if (length !in MIN_DNS_MESSAGE_BYTES..MAX_DNS_MESSAGE_BYTES) {
            throw IOException("invalid DNS TCP response length $length")
        }
        return readExactly(input, length)
    }

    private fun validateResponse(query: ByteArray, response: ByteArray) {
        if (query.size < MIN_DNS_MESSAGE_BYTES || response.size < MIN_DNS_MESSAGE_BYTES) {
            throw IOException("short DNS message")
        }
        if (response[0] != query[0] || response[1] != query[1]) {
            throw IOException("DNS response ID mismatch")
        }
        if ((response[2].toInt() and 0x80) == 0) {
            throw IOException("DNS response is not a response")
        }
    }

    private fun socksConnect(host: String, port: Int, timeoutMs: Int): Socket {
        val socket = Socket()
        activeSockets.add(socket)
        try {
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            socket.soTimeout = timeoutMs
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
            closeSocket(socket)
            throw t
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val data = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(data, offset, count - offset)
            require(read >= 0) { "unexpected EOF" }
            offset += read
        }
        return data
    }

    private fun closeSocket(socket: Socket?) {
        if (socket == null) return
        activeSockets.remove(socket)
        runCatching { socket.close() }
    }

    private fun remaining(deadline: Long): Int {
        val value = deadline - System.currentTimeMillis()
        if (value <= 0L) return 0
        return value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun logThrottled(key: String, success: Boolean, message: String) {
        val count = synchronized(pathCounts) {
            val next = (pathCounts[key] ?: 0) + 1
            pathCounts[key] = next
            next
        }
        if (count == 1 || count % 20 == 0) {
            AppLog.add(
                if (success) LogLevel.INFO else LogLevel.WARN,
                TAG,
                "$message (#$count)"
            )
        }
    }

    private companion object {
        const val TAG = "DnsTcpForwarder"
        const val DNS_PORT = 53
        const val DOH_PORT = 443
        const val MIN_DNS_MESSAGE_BYTES = 12
        const val MAX_DNS_MESSAGE_BYTES = 65535
        const val CLIENT_IDLE_TIMEOUT_MS = 30_000
        const val QUERY_BUDGET_MS = 15_000L
        const val TCP_CONNECT_TIMEOUT_MS = 2_500
        const val TCP_RESPONSE_TIMEOUT_MS = 3_000
        const val DOH_CONNECT_TIMEOUT_MS = 2_500
        const val DOH_RESPONSE_TIMEOUT_MS = 4_500
        const val MAX_HTTP_HEADER_BYTES = 8192
        const val MAX_HTTP_LINE_BYTES = 1024
    }
}
