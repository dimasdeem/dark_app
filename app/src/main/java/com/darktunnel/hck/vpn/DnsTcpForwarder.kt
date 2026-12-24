package com.darktunnel.hck.vpn

import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

class DnsTcpForwarder(
    private val socksPort: Int,
    private val upstreamIps: List<String>,
    private val udpPort: Int = DEFAULT_UDP_PORT,
    private val tunFileDescriptor: FileDescriptor? = null
) {
    private class CacheEntry(val response: ByteArray, val expiresAt: Long)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    @Volatile
    private var running = false

    private val pathCounts = mutableMapOf<String, Int>()

    private val activeSockets: MutableSet<Socket> =
        Collections.synchronizedSet(mutableSetOf())

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val inFlight = ConcurrentHashMap<String, CompletableFuture<ByteArray?>>()

    private val udpPermits = Semaphore(MAX_CONCURRENT_UDP_QUERIES)

    private val udpQueryLogCount = AtomicInteger(0)

    private val tunReplyLogCount = AtomicInteger(0)

    private val tunWriteLock = Any()

    @Volatile
    private var tunOutput: FileOutputStream? = null

    val port: Int
        get() = serverSocket?.localPort ?: 0

    fun isRunning(): Boolean {
        val udp = udpSocket
        return running && udp != null && !udp.isClosed
    }

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        val socket = ServerSocket()
        serverSocket = socket
        return try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            val udp = DatagramSocket(null)
            udp.reuseAddress = true
            udp.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), udpPort))
            udpSocket = udp
            running = true
            thread(isDaemon = true, name = "dns-tcp-forwarder") { acceptLoop(socket) }
            thread(isDaemon = true, name = "dns-udp-forwarder") { udpLoop(udp) }
            AppLog.add(
                LogLevel.INFO,
                TAG,
                "DNS forwarder listening UDP 0.0.0.0:$udpPort and TCP 127.0.0.1:${socket.localPort} " +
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
        val udp = udpSocket
        udpSocket = null
        runCatching { udp?.close() }
        cache.clear()
        inFlight.values.forEach { it.complete(null) }
        inFlight.clear()
        val sockets = synchronized(activeSockets) { activeSockets.toList() }
        activeSockets.clear()
        sockets.forEach { runCatching { it.close() } }
    }

    private fun udpLoop(socket: DatagramSocket) {
        val buffer = ByteArray(MAX_UDP_PACKET_BYTES)
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: Throwable) {
                break
            }
            if (!running) break
            val query = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
            val sender = packet.address
            val senderPort = packet.port
            if (!udpPermits.tryAcquire()) {
                sendUdp(socket, servfail(query), sender, senderPort)
                continue
            }
            thread(isDaemon = true, name = "dns-udp-client") {
                try {
                    handleUdp(socket, query, sender, senderPort)
                } finally {
                    udpPermits.release()
                }
            }
        }
    }

    private fun handleUdp(
        socket: DatagramSocket,
        query: ByteArray,
        sender: InetAddress,
        senderPort: Int
    ) {
        if (query.size < MIN_DNS_MESSAGE_BYTES || (query[2].toInt() and 0x80) != 0) return
        if (udpQueryLogCount.incrementAndGet() <= 30) {
            AppLog.add(
                LogLevel.INFO,
                TAG,
                "DNS UDP query from $sender:$senderPort (${query.size}B) qtype=${questionType(query)}"
            )
        }
        if (questionType(query) in IPV6_ONLY_QTYPES) {
            sendUdp(socket, nodata(query), sender, senderPort)
            return
        }
        val key = cacheKey(query)
        val cached = cache[key]
        if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
            sendUdp(socket, truncateForUdp(withQueryId(cached.response, query)), sender, senderPort)
            return
        }
        if (cached != null) cache.remove(key, cached)
        val future = CompletableFuture<ByteArray?>()
        val existing = inFlight.putIfAbsent(key, future)
        val response = if (existing != null) {
            try {
                existing.get(QUERY_BUDGET_MS + 2_000L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                null
            }
        } else {
            try {
                val resolved = if (running) resolveQuery(query) else null
                if (resolved != null && running) {
                    if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
                    cache[key] = CacheEntry(
                        resolved.copyOf(),
                        System.currentTimeMillis() + CACHE_TTL_MS
                    )
                }
                future.complete(resolved)
                resolved
            } catch (t: Throwable) {
                future.complete(null)
                null
            } finally {
                inFlight.remove(key, future)
            }
        }
        if (!running) return
        sendUdp(
            socket,
            if (response != null) truncateForUdp(withQueryId(response, query)) else servfail(query),
            sender,
            senderPort
        )
    }

    private fun sendUdp(
        socket: DatagramSocket,
        message: ByteArray,
        sender: InetAddress,
        senderPort: Int
    ) {
        if (message.isEmpty()) return
        if (sender.hostAddress == TUN2SOCKS_NETIF_IP && tunFileDescriptor != null) {
            if (sendViaTun(message, sender, senderPort)) return
        }
        runCatching {
            socket.send(DatagramPacket(message, message.size, sender, senderPort))
        }
    }

    private fun sendViaTun(message: ByteArray, sender: InetAddress, senderPort: Int): Boolean {
        val fd = tunFileDescriptor ?: return false
        val packet = buildUdpPacket(
            InetAddress.getByName(DNS_GATEWAY_IP),
            udpPort,
            sender,
            senderPort,
            message
        )
        return try {
            synchronized(tunWriteLock) {
                val out = tunOutput ?: FileOutputStream(fd).also { tunOutput = it }
                out.write(packet)
                out.flush()
            }
            val count = tunReplyLogCount.incrementAndGet()
            if (count == 1 || count % 20 == 0) {
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "DNS reply via TUN to $sender:$senderPort (${message.size}B) (#$count)"
                )
            }
            true
        } catch (t: Throwable) {
            AppLog.add(LogLevel.WARN, TAG, "DNS reply via TUN failed: ${t.message}")
            false
        }
    }

    private fun buildUdpPacket(
        source: InetAddress,
        sourcePort: Int,
        destination: InetAddress,
        destinationPort: Int,
        payload: ByteArray
    ): ByteArray {
        val udpLength = 8 + payload.size
        val packet = ByteArray(20 + udpLength)
        packet[0] = 0x45
        packet[2] = ((packet.size shr 8) and 0xFF).toByte()
        packet[3] = (packet.size and 0xFF).toByte()
        val id = tunReplyLogCount.get() and 0xFFFF
        packet[4] = ((id shr 8) and 0xFF).toByte()
        packet[5] = (id and 0xFF).toByte()
        packet[8] = 64
        packet[9] = 17
        System.arraycopy(source.address, 0, packet, 12, 4)
        System.arraycopy(destination.address, 0, packet, 16, 4)
        val ipChecksum = checksum(packet, 0, 20)
        packet[10] = ((ipChecksum shr 8) and 0xFF).toByte()
        packet[11] = (ipChecksum and 0xFF).toByte()
        packet[20] = ((sourcePort shr 8) and 0xFF).toByte()
        packet[21] = (sourcePort and 0xFF).toByte()
        packet[22] = ((destinationPort shr 8) and 0xFF).toByte()
        packet[23] = (destinationPort and 0xFF).toByte()
        packet[24] = ((udpLength shr 8) and 0xFF).toByte()
        packet[25] = (udpLength and 0xFF).toByte()
        System.arraycopy(payload, 0, packet, 28, payload.size)
        var sum = 0L
        sum += word(source.address, 0) + word(source.address, 2)
        sum += word(destination.address, 0) + word(destination.address, 2)
        sum += 17L + udpLength
        sum += checksumSum(packet, 20, udpLength)
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        var udpChecksum = (sum.inv() and 0xFFFF).toInt()
        if (udpChecksum == 0) udpChecksum = 0xFFFF
        packet[26] = ((udpChecksum shr 8) and 0xFF).toByte()
        packet[27] = (udpChecksum and 0xFF).toByte()
        return packet
    }

    private fun word(bytes: ByteArray, offset: Int): Long {
        return (((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)).toLong()
    }

    private fun checksumSum(bytes: ByteArray, offset: Int, length: Int): Long {
        var sum = 0L
        var index = offset
        val end = offset + length
        while (index + 1 < end) {
            sum += word(bytes, index)
            index += 2
        }
        if (index < end) {
            sum += ((bytes[index].toInt() and 0xFF) shl 8).toLong()
        }
        return sum
    }

    private fun checksum(bytes: ByteArray, offset: Int, length: Int): Int {
        var sum = checksumSum(bytes, offset, length)
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun withQueryId(response: ByteArray, query: ByteArray): ByteArray {
        val copy = response.copyOf()
        if (copy.size >= 2 && query.size >= 2) {
            copy[0] = query[0]
            copy[1] = query[1]
        }
        return copy
    }

    private fun truncateForUdp(response: ByteArray): ByteArray {
        if (response.size <= MAX_UDP_RESPONSE_BYTES) return response
        val end = questionEnd(response)
        if (end <= MIN_DNS_MESSAGE_BYTES) return response.copyOf(MAX_UDP_RESPONSE_BYTES)
        val truncated = response.copyOf(end)
        truncated[2] = (truncated[2].toInt() or 0x02).toByte()
        truncated[6] = 0
        truncated[7] = 0
        truncated[8] = 0
        truncated[9] = 0
        truncated[10] = 0
        truncated[11] = 0
        return truncated
    }

    private fun servfail(query: ByteArray): ByteArray {
        if (query.size < MIN_DNS_MESSAGE_BYTES) return ByteArray(0)
        val questionEnd = questionEnd(query)
        val size = if (questionEnd > MIN_DNS_MESSAGE_BYTES) questionEnd else MIN_DNS_MESSAGE_BYTES
        val response = ByteArray(size)
        System.arraycopy(query, 0, response, 0, size)
        response[2] = (0x81).toByte()
        response[3] = (0x82).toByte()
        response[6] = 0
        response[7] = 0
        response[8] = 0
        response[9] = 0
        response[10] = 0
        response[11] = 0
        return response
    }

    private fun questionType(query: ByteArray): Int {
        val end = questionEnd(query)
        if (end <= MIN_DNS_MESSAGE_BYTES) return -1
        return ((query[end - 4].toInt() and 0xFF) shl 8) or (query[end - 3].toInt() and 0xFF)
    }

    private fun nodata(query: ByteArray): ByteArray {
        if (query.size < MIN_DNS_MESSAGE_BYTES) return ByteArray(0)
        val questionEnd = questionEnd(query)
        val size = if (questionEnd > MIN_DNS_MESSAGE_BYTES) questionEnd else MIN_DNS_MESSAGE_BYTES
        val response = ByteArray(size)
        System.arraycopy(query, 0, response, 0, size)
        response[2] = (0x81).toByte()
        response[3] = (0x80).toByte()
        response[6] = 0
        response[7] = 0
        response[8] = 0
        response[9] = 0
        response[10] = 0
        response[11] = 0
        return response
    }

    private fun questionEnd(query: ByteArray): Int {
        var offset = MIN_DNS_MESSAGE_BYTES
        while (offset < query.size) {
            val length = query[offset].toInt() and 0xFF
            if (length == 0) {
                val end = offset + 1 + 4
                return if (end <= query.size) end else -1
            }
            if (length > 63) return -1
            offset += 1 + length
        }
        return -1
    }

    private fun cacheKey(query: ByteArray): String {
        val end = questionEnd(query)
        val start = if (end > MIN_DNS_MESSAGE_BYTES) MIN_DNS_MESSAGE_BYTES else 2
        val stop = if (end > MIN_DNS_MESSAGE_BYTES) end else query.size
        val builder = StringBuilder((stop - start) * 2 + 4)
        builder.append((query[2].toInt() and 0xFF).toString(16).padStart(2, '0'))
        builder.append((query[3].toInt() and 0xFF).toString(16).padStart(2, '0'))
        for (index in start until stop) {
            var value = query[index].toInt() and 0xFF
            if (value in 0x41..0x5A) value += 0x20
            builder.append(value.toString(16).padStart(2, '0'))
        }
        return builder.toString()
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
            val query = readClientQuery(client.getInputStream()) ?: return
            if (!running) return
            if (questionType(query) in IPV6_ONLY_QTYPES) {
                writeFramed(client.getOutputStream(), nodata(query))
                return
            }
            val response = resolveQuery(query) ?: return
            writeFramed(client.getOutputStream(), response)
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
        const val DEFAULT_UDP_PORT = 3053
        const val DNS_GATEWAY_IP = "26.26.26.1"
        const val TUN2SOCKS_NETIF_IP = "26.26.26.2"
        const val MAX_UDP_PACKET_BYTES = 4096
        const val MAX_UDP_RESPONSE_BYTES = 1232
        const val MAX_CONCURRENT_UDP_QUERIES = 64
        const val MAX_CACHE_ENTRIES = 512
        const val CACHE_TTL_MS = 30_000L
        val IPV6_ONLY_QTYPES = setOf(28, 64, 65)
    }
}
