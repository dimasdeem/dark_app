package com.darktunnel.hck.protocol

import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class UdpGwClient(
    private val ssh: Session
) {
    private class UdpSession(
        val key: String,
        var socket: DatagramSocket,
        var clientAddress: InetSocketAddress,
        @Volatile var lastActiveMs: Long
    )

    private class Frame(
        val flags: Int,
        val conid: Int,
        val address: ByteArray?,
        val port: Int,
        val payload: ByteArray
    )

    private val lock = Any()
    private val writeLock = Any()
    private val sessions = ConcurrentHashMap<Int, UdpSession>()
    private val byKey = ConcurrentHashMap<String, Int>()
    private val logCount = AtomicInteger(0)
    private val errorLogCount = AtomicInteger(0)

    @Volatile
    private var channel: ChannelDirectTCPIP? = null

    @Volatile
    private var channelOutput: OutputStream? = null

    @Volatile
    private var closed = false

    private var nextConid = 1

    @Volatile
    private var preferredPort = DEFAULT_PORT

    fun send(
        socket: DatagramSocket,
        clientAddress: InetSocketAddress,
        destination: ByteArray,
        destinationPort: Int,
        payload: ByteArray
    ): Boolean {
        if (closed) return false
        if (destination.size != 4 && destination.size != 16) return false
        if (destinationPort !in 1..65535) return false
        val output = ensureChannel() ?: return false
        val key = (clientAddress.address?.hostAddress ?: "?") + ":" + clientAddress.port + "|" +
            InetAddress.getByAddress(destination).hostAddress + ":" + destinationPort
        var isNew = false
        val conid: Int
        synchronized(lock) {
            val existing = byKey[key]
            if (existing != null && sessions.containsKey(existing)) {
                conid = existing
                val session = sessions[existing]
                if (session != null) {
                    session.socket = socket
                    session.clientAddress = clientAddress
                    session.lastActiveMs = System.currentTimeMillis()
                }
            } else {
                var candidate = nextConid
                while (candidate == 0 || sessions.containsKey(candidate)) {
                    candidate = (candidate + 1) and 0xFFFF
                }
                conid = candidate
                nextConid = (candidate + 1) and 0xFFFF
                if (nextConid == 0) nextConid = 1
                byKey[key] = conid
                sessions[conid] = UdpSession(
                    key,
                    socket,
                    clientAddress,
                    System.currentTimeMillis()
                )
                isNew = true
            }
        }
        var flags = 0
        if (isNew) flags = flags or FLAG_REBIND
        if (destination.size == 16) flags = flags or FLAG_IPV6
        return try {
            writeFrame(output, flags, conid, destination, destinationPort, payload)
            if (logCount.incrementAndGet() <= 20) {
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "UDP via UDPGW " +
                        InetAddress.getByAddress(destination).hostAddress +
                        ":" + destinationPort + " (" + payload.size + " bytes)"
                )
            }
            true
        } catch (t: Throwable) {
            dropChannel(output, t)
            false
        }
    }

    fun removeSocket(socket: DatagramSocket) {
        val removed = sessions.entries.filter { it.value.socket === socket }
        removed.forEach { entry ->
            sessions.remove(entry.key)
            byKey.remove(entry.value.key, entry.key)
        }
    }

    fun close() {
        closed = true
        val current = channel
        channel = null
        channelOutput = null
        sessions.clear()
        byKey.clear()
        runCatching { current?.disconnect() }
    }

    private fun ensureChannel(): OutputStream? {
        channelOutput?.let { output ->
            val current = channel
            if (current != null && current.isConnected && ssh.isConnected) {
                return output
            }
        }
        synchronized(lock) {
            channelOutput?.let { output ->
                val current = channel
                if (current != null && current.isConnected && ssh.isConnected) {
                    return output
                }
            }
            if (closed || !ssh.isConnected) return null
            val stale = channel
            channel = null
            channelOutput = null
            runCatching { stale?.disconnect() }
            val candidates = listOf(preferredPort, DEFAULT_PORT, FALLBACK_PORT).distinct()
            var lastFailure: Throwable? = null
            for (candidatePort in candidates) {
                try {
                    val opened = ssh.openChannel("direct-tcpip") as ChannelDirectTCPIP
                    opened.setHost(DEFAULT_HOST)
                    opened.setPort(candidatePort)
                    opened.setOrgIPAddress("127.0.0.1")
                    opened.setOrgPort(0)
                    val input = opened.inputStream
                    val output = opened.outputStream
                    opened.connect(CHANNEL_CONNECT_TIMEOUT_MS)
                    if (closed) {
                        runCatching { opened.disconnect() }
                        return null
                    }
                    channel = opened
                    channelOutput = output
                    preferredPort = candidatePort
                    AppLog.add(
                        LogLevel.INFO,
                        TAG,
                        "UDPGW channel open via SSH to $DEFAULT_HOST:$candidatePort"
                    )
                    thread(isDaemon = true, name = "udpgw-read") {
                        readLoop(opened, input, output)
                    }
                    thread(isDaemon = true, name = "udpgw-keepalive") {
                        keepaliveLoop(opened, output)
                    }
                    return output
                } catch (t: Throwable) {
                    lastFailure = t
                    if (errorLogCount.incrementAndGet() <= 10) {
                        AppLog.add(
                            LogLevel.WARN,
                            TAG,
                            "UDPGW channel to $DEFAULT_HOST:$candidatePort failed: " +
                                (t.message?.take(160) ?: t.javaClass.simpleName)
                        )
                    }
                    if (closed || !ssh.isConnected) return null
                }
            }
            if (lastFailure != null && errorLogCount.incrementAndGet() <= 10) {
                AppLog.add(
                    LogLevel.WARN,
                    TAG,
                    "UDPGW unavailable on $DEFAULT_HOST:$DEFAULT_PORT and " +
                        "$DEFAULT_HOST:$FALLBACK_PORT"
                )
            }
            return null
        }
    }

    private fun dropChannel(output: OutputStream, cause: Throwable?) {
        synchronized(lock) {
            if (channelOutput !== output) return
            val current = channel
            channel = null
            channelOutput = null
            sessions.clear()
            byKey.clear()
            runCatching { current?.disconnect() }
        }
        if (!closed && errorLogCount.incrementAndGet() <= 10) {
            AppLog.add(
                LogLevel.WARN,
                TAG,
                "UDPGW channel closed" +
                    if (cause?.message.isNullOrBlank()) {
                        ""
                    } else {
                        ": " + cause?.message?.take(160)
                    }
            )
        }
    }

    private fun readLoop(
        opened: ChannelDirectTCPIP,
        input: InputStream,
        output: OutputStream
    ) {
        try {
            while (!closed && channel === opened) {
                val frame = readFrame(input) ?: break
                if (frame.flags and FLAG_KEEPALIVE != 0) continue
                val address = frame.address ?: continue
                val session = sessions[frame.conid] ?: continue
                session.lastActiveMs = System.currentTimeMillis()
                val reply = buildSocksUdpReply(address, frame.port, frame.payload)
                runCatching {
                    session.socket.send(
                        DatagramPacket(reply, reply.size, session.clientAddress)
                    )
                }
            }
        } catch (t: Throwable) {
            if (!closed && channel === opened) {
                dropChannel(output, t)
                return
            }
        }
        if (!closed && channel === opened) {
            dropChannel(output, null)
        }
    }

    private fun keepaliveLoop(opened: ChannelDirectTCPIP, output: OutputStream) {
        while (!closed && channel === opened) {
            try {
                Thread.sleep(KEEPALIVE_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (closed || channel !== opened) return
            sweepIdleSessions()
            try {
                writeFrame(output, FLAG_KEEPALIVE, 0, null, 0, ByteArray(0))
            } catch (t: Throwable) {
                dropChannel(output, t)
                return
            }
        }
    }

    private fun sweepIdleSessions() {
        val cutoff = System.currentTimeMillis() - SESSION_IDLE_TIMEOUT_MS
        sessions.entries
            .filter { it.value.lastActiveMs < cutoff }
            .forEach { entry ->
                sessions.remove(entry.key)
                byKey.remove(entry.value.key, entry.key)
            }
    }

    private fun writeFrame(
        output: OutputStream,
        flags: Int,
        conid: Int,
        address: ByteArray?,
        destinationPort: Int,
        payload: ByteArray
    ) {
        val bodyLength = if (flags and FLAG_KEEPALIVE != 0) {
            3
        } else {
            3 + (address?.size ?: 0) + 2 + payload.size
        }
        require(bodyLength in 3..0xFFFF) { "UDPGW frame too large" }
        val frame = ByteArray(2 + bodyLength)
        frame[0] = (bodyLength and 0xFF).toByte()
        frame[1] = ((bodyLength shr 8) and 0xFF).toByte()
        frame[2] = flags.toByte()
        frame[3] = (conid and 0xFF).toByte()
        frame[4] = ((conid shr 8) and 0xFF).toByte()
        if (flags and FLAG_KEEPALIVE == 0) {
            val destination = requireNotNull(address)
            destination.copyInto(frame, 5)
            val portOffset = 5 + destination.size
            frame[portOffset] = ((destinationPort shr 8) and 0xFF).toByte()
            frame[portOffset + 1] = (destinationPort and 0xFF).toByte()
            payload.copyInto(frame, portOffset + 2)
        }
        synchronized(writeLock) {
            output.write(frame)
            output.flush()
        }
    }

    private fun readFrame(input: InputStream): Frame? {
        val lengthBytes = readExactlyOrNull(input, 2) ?: return null
        val bodyLength = (lengthBytes[0].toInt() and 0xFF) or
            ((lengthBytes[1].toInt() and 0xFF) shl 8)
        if (bodyLength < 3) throw IllegalStateException("UDPGW frame too short")
        val body = readExactlyOrNull(input, bodyLength)
            ?: throw IllegalStateException("UDPGW channel closed mid-frame")
        val flags = body[0].toInt() and 0xFF
        val conid = (body[1].toInt() and 0xFF) or
            ((body[2].toInt() and 0xFF) shl 8)
        if (flags and FLAG_KEEPALIVE != 0) {
            return Frame(flags, conid, null, 0, ByteArray(0))
        }
        val addressLength = if (flags and FLAG_IPV6 != 0) 16 else 4
        if (bodyLength < 3 + addressLength + 2) {
            throw IllegalStateException("UDPGW frame missing address")
        }
        val address = body.copyOfRange(3, 3 + addressLength)
        val portOffset = 3 + addressLength
        val replyPort = ((body[portOffset].toInt() and 0xFF) shl 8) or
            (body[portOffset + 1].toInt() and 0xFF)
        val payload = body.copyOfRange(portOffset + 2, bodyLength)
        return Frame(flags, conid, address, replyPort, payload)
    }

    private fun readExactlyOrNull(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) {
                if (offset == 0) return null
                throw IllegalStateException("UDPGW channel closed mid-frame")
            }
            offset += read
        }
        return buffer
    }

    private fun buildSocksUdpReply(
        address: ByteArray,
        replyPort: Int,
        payload: ByteArray
    ): ByteArray {
        val headerLength = 4 + address.size + 2
        val reply = ByteArray(headerLength + payload.size)
        reply[3] = if (address.size == 16) 0x04 else 0x01
        address.copyInto(reply, 4)
        val portOffset = 4 + address.size
        reply[portOffset] = ((replyPort shr 8) and 0xFF).toByte()
        reply[portOffset + 1] = (replyPort and 0xFF).toByte()
        payload.copyInto(reply, headerLength)
        return reply
    }

    private companion object {
        const val TAG = "UDPGW"
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 7300
        const val FALLBACK_PORT = 7200
        const val FLAG_KEEPALIVE = 1
        const val FLAG_REBIND = 2
        const val FLAG_IPV6 = 8
        const val CHANNEL_CONNECT_TIMEOUT_MS = 30_000
        const val KEEPALIVE_INTERVAL_MS = 15_000L
        const val SESSION_IDLE_TIMEOUT_MS = 180_000L
    }
}
