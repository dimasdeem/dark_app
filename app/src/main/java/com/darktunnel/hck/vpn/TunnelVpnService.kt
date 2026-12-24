package com.darktunnel.hck.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.darktunnel.hck.MainActivity
import com.darktunnel.hck.R
import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.SettingsStore
import com.darktunnel.hck.model.TunnelMode
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.protocol.ProtocolClient
import com.darktunnel.hck.protocol.ProtocolClientFactory
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.ConnectionState
import com.darktunnel.hck.state.ConnectionStatus
import com.darktunnel.hck.state.LogLevel
import com.darktunnel.hck.state.ProcessIpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

private sealed class ConnectOutcome {
    data class Ready(val client: ProtocolClient) : ConnectOutcome()
    data class Failed(val message: String, val retryable: Boolean) : ConnectOutcome()
}

/**
 * Foreground VPN service.
 *
 * Flow:
 *  - The protocol client runs separately from the TUN bridge: XrayClient
 *    starts the bundled custom DeemXray arm64-v8a core process, and the SSH
 *    SlowDNS client runs its own DNSTT process plus SSH session. Both expose
 *    a local SOCKS5 listener.
 *  - In VPN mode VpnService.Builder creates a TUN device (198.18.0.1/32) and
 *    HevTunnelBridge runs the bundled DeemXray arm64-v8a
 *    libhev-socks5-tunnel.so in-process to relay TUN packets to that SOCKS5
 *    listener. Xray profiles advertise the custom/default DNS servers and
 *    DNS goes through SOCKS5 UDP; SSH SlowDNS is TCP-only, so it uses hev
 *    mapped DNS and domains are resolved by the SSH server.
 *  - Proxy mode becomes CONNECTED only while the real protocol client and its
 *    local listener are alive.
 */
class TunnelVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.darktunnel.hck.action.CONNECT"
        const val ACTION_DISCONNECT = "com.darktunnel.hck.action.DISCONNECT"
        const val EXTRA_PROFILE = "profile_json"
        private const val TAG = "TunnelVpnService"
        private const val CHANNEL_ID = "tunnel_status"
        private const val NOTIFICATION_ID = 1001
        private const val RECONNECT_DELAY_MS = 3000L
        private const val MONITOR_INTERVAL_MS = 1500L
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_PREFIX = 32
        private const val DEFAULT_DNS_PRIMARY = "1.1.1.1"
        private const val DEFAULT_DNS_SECONDARY = "1.0.0.1"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val generation = AtomicLong(0)
    private var connectionJob: Job? = null
    private var activeClient: ProtocolClient? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var probeJob: Job? = null

    @Volatile
    private var probeSocket: Socket? = null

    @Volatile
    private var probeSocksPort: Int = 0

    @Volatile
    private var probeDnsPrimary: String = DEFAULT_DNS_PRIMARY

    @Volatile
    private var currentStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        HevTunnelBridge.initialize(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                AppLog.add(LogLevel.INFO, TAG, "Disconnect requested")
                disconnect()
            }
            ACTION_CONNECT -> {
                val json = intent.getStringExtra(EXTRA_PROFILE)
                if (json.isNullOrBlank()) {
                    reportStartupError("Connect requested without a profile")
                    return START_NOT_STICKY
                }
                val profile = try {
                    TunnelProfile.fromJson(JSONObject(json))
                } catch (t: Throwable) {
                    reportStartupError("Invalid profile data: ${t.message}")
                    return START_NOT_STICKY
                }
                if (profile == null) {
                    reportStartupError("Profile is not a supported protocol")
                    return START_NOT_STICKY
                }
                startConnection(profile)
            }
            else -> {
                AppLog.add(LogLevel.DEBUG, TAG, "Service restarted without an action; stopping")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun reportStartupError(message: String) {
        AppLog.add(LogLevel.ERROR, TAG, message)
        publishState(ConnectionState(status = ConnectionStatus.ERROR, message = message))
        runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(getString(R.string.state_error), null)
            )
        }
        stopForegroundCompat()
        stopSelf()
    }

    private fun startConnection(profile: TunnelProfile) {
        val gen = synchronized(stateLock) {
            val newGen = generation.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
            stopProbe()
            activeClient?.disconnect()
            activeClient = null
            HevTunnelBridge.stop()
            closeTun()
            newGen
        }
        acquireWakeLock()

        runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(getString(R.string.state_connecting), profile)
            )
        }
        updateState(
            gen,
            ConnectionStatus.CONNECTING,
            profile.id,
            "Connecting to ${profile.serverAddress}:${profile.serverPort}"
        )
        AppLog.add(
            LogLevel.INFO,
            TAG,
            "Connecting profile '${profile.name.ifBlank { profile.protocol.label }}' " +
                "(${profile.protocol.label}, ${profile.mode.label})"
        )

        connectionJob = scope.launch { runConnection(profile, gen) }
    }

    private suspend fun runConnection(profile: TunnelProfile, gen: Long) {
        var attempt = 0
        while (currentCoroutineContext().isActive && generation.get() == gen) {
            val settings = SettingsStore(applicationContext).load()
            if (attempt > 0) {
                if (!updateState(
                        gen,
                        ConnectionStatus.RECONNECTING,
                        profile.id,
                        "Reconnecting to ${profile.serverAddress}:${profile.serverPort}"
                    )
                ) return
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "Reconnecting profile '${profile.name.ifBlank { profile.protocol.label }}' (attempt $attempt)"
                )
                updateNotification(getString(R.string.state_reconnecting), profile)
            }

            when (val outcome = connectOnce(profile, settings, gen)) {
                is ConnectOutcome.Failed -> {
                    if (!currentCoroutineContext().isActive || generation.get() != gen) {
                        cleanupIfCurrent(gen)
                        return
                    }
                    AppLog.add(LogLevel.ERROR, TAG, outcome.message)
                    if (!outcome.retryable || !settings.alwaysReconnect) {
                        fail(profile, outcome.message, gen)
                        return
                    }
                    AppLog.add(
                        LogLevel.WARN,
                        TAG,
                        "Connection failed; Always Reconnect will retry in ${RECONNECT_DELAY_MS / 1000}s"
                    )
                    delay(RECONNECT_DELAY_MS)
                    attempt++
                }
                is ConnectOutcome.Ready -> {
                    if (!currentCoroutineContext().isActive || generation.get() != gen) {
                        cleanupIfCurrent(gen)
                        return
                    }
                    if (!updateState(
                            gen,
                            ConnectionStatus.CONNECTED,
                            profile.id,
                            "Connected via ${profile.protocol.label}",
                            System.currentTimeMillis()
                        )
                    ) {
                        cleanupIfCurrent(gen)
                        return
                    }
                    AppLog.add(
                        LogLevel.INFO,
                        TAG,
                        "Connected using profile '${profile.name.ifBlank { profile.protocol.label }}'"
                    )
                    updateNotification(getString(R.string.state_connected), profile)
                    if (profile.mode == TunnelMode.VPN) {
                        stopProbe()
                        probeJob = scope.launch { probeDnsThroughTunnel(gen) }
                    }

                    val dropReason = monitorConnection(
                        outcome.client,
                        requireNativeBridge = profile.mode == TunnelMode.VPN
                    )
                    if (!currentCoroutineContext().isActive || generation.get() != gen) {
                        cleanupIfCurrent(gen)
                        return
                    }
                    AppLog.add(LogLevel.WARN, TAG, "Tunnel dropped: $dropReason")
                    cleanupIfCurrent(gen)
                    if (!settings.alwaysReconnect) {
                        fail(profile, dropReason, gen)
                        return
                    }
                    AppLog.add(LogLevel.INFO, TAG, "Always Reconnect is enabled; reconnecting")
                    delay(RECONNECT_DELAY_MS)
                    attempt++
                }
            }
        }
        cleanupIfCurrent(gen)
    }

    private suspend fun connectOnce(
        profile: TunnelProfile,
        settings: AppSettings,
        gen: Long
    ): ConnectOutcome {
        if (generation.get() != gen || !currentCoroutineContext().isActive) {
            return ConnectOutcome.Failed("Connection cancelled", false)
        }
        if (profile.protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
            if (profile.customConfig.isBlank()) {
                return ConnectOutcome.Failed("V2Ray JSON config is empty", false)
            }
        } else if (profile.serverAddress.isBlank()) {
            return ConnectOutcome.Failed("Server address is empty", false)
        }
        val client = ProtocolClientFactory.create(profile.protocol)
        if (!setActiveClientIfCurrent(gen, client)) {
            client.disconnect()
            return ConnectOutcome.Failed("Connection cancelled", false)
        }

        val ok = try {
            client.connect(profile, settings)
        } catch (t: CancellationException) {
            client.disconnect()
            clearActiveClient(client)
            throw t
        } catch (t: Throwable) {
            AppLog.add(LogLevel.ERROR, TAG, "Protocol client crashed: ${t.message}")
            false
        }

        if (!ok) {
            val error = client.lastError
                ?: "${profile.protocol.label} failed to start"
            client.disconnect()
            clearActiveClient(client)
            return ConnectOutcome.Failed(error, retryable = true)
        }

        if (generation.get() != gen || !currentCoroutineContext().isActive) {
            client.disconnect()
            clearActiveClient(client)
            return ConnectOutcome.Failed("Connection cancelled", false)
        }

        if (profile.mode == TunnelMode.VPN) {
            val mapDns = profile.protocol == TunnelProtocol.SSH_DNSTT
            val fd = try {
                establishTun(settings, mapDns)
            } catch (t: Throwable) {
                AppLog.add(LogLevel.ERROR, TAG, "Could not establish VPN interface: ${t.message}")
                null
            }
            if (fd == null) {
                client.disconnect()
                clearActiveClient(client)
                return ConnectOutcome.Failed(
                    "VPN interface could not be established (permission or config problem)",
                    false
                )
            }
            tunInterface = fd
            val effectiveSocksPort = client.localSocksPort.takeIf { it in 1..65535 }
                ?: settings.socks5Port
            probeSocksPort = effectiveSocksPort
            probeDnsPrimary = effectiveDnsPrimary(settings)
            val bridgeOk = HevTunnelBridge.start(
                tunFd = fd.fd,
                socksPort = effectiveSocksPort,
                mtu = settings.mtu,
                mapDns = mapDns
            )
            if (!bridgeOk) {
                AppLog.add(
                    LogLevel.ERROR,
                    TAG,
                    "hev-socks5-tunnel failed to start; stopping."
                )
                cleanupIfCurrent(gen)
                return ConnectOutcome.Failed(
                    "hev-socks5-tunnel failed to start (see Logs)",
                    false
                )
            }
        }

        if (generation.get() != gen || !currentCoroutineContext().isActive) {
            cleanupIfCurrent(gen)
            return ConnectOutcome.Failed("Connection cancelled", false)
        }
        return ConnectOutcome.Ready(client)
    }

    private suspend fun monitorConnection(
        client: ProtocolClient,
        requireNativeBridge: Boolean
    ): String {
        while (currentCoroutineContext().isActive) {
            delay(MONITOR_INTERVAL_MS)
            if (!client.isConnected()) {
                return client.lastError ?: "Protocol client stopped"
            }
            if (requireNativeBridge && !HevTunnelBridge.isRunning()) {
                return "hev-socks5-tunnel stopped"
            }
        }
        return "Cancelled"
    }

    private fun effectiveDnsPrimary(settings: AppSettings): String {
        val primary = if (settings.customDnsEnabled) {
            settings.dnsPrimary.trim()
        } else {
            DEFAULT_DNS_PRIMARY
        }
        return primary.takeIf { isValidIpv4(it) } ?: DEFAULT_DNS_PRIMARY
    }

    private fun effectiveDnsSecondary(settings: AppSettings): String {
        val secondary = if (settings.customDnsEnabled) {
            settings.dnsSecondary.trim()
        } else {
            DEFAULT_DNS_SECONDARY
        }
        return secondary.takeIf { isValidIpv4(it) } ?: DEFAULT_DNS_SECONDARY
    }

    private fun isValidIpv4(value: String): Boolean {
        val parts = value.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun establishTun(
        settings: AppSettings,
        mapDns: Boolean
    ): ParcelFileDescriptor? {
        val advertisedDns = if (mapDns) {
            listOf(HevTunnelBridge.MAP_DNS_ADDRESS)
        } else {
            listOf(effectiveDnsPrimary(settings), effectiveDnsSecondary(settings))
                .distinct()
        }
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(settings.mtu)
            .setBlocking(false)
            .addAddress(TUN_IPV4, TUN_PREFIX)
        advertisedDns.forEach { dns ->
            builder.addDnsServer(dns)
            builder.addRoute(dns, 32)
        }

        addRoutesExcluding(
            builder,
            listOf(
                "10.0.0.0" to 8,
                "172.16.0.0" to 12,
                "192.168.0.0" to 16
            )
        )

        // Exclude this app from the tunnel so the tunnel socket itself does not loop.
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
            // Older APIs or unusual states: ignore.
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        AppLog.add(
            LogLevel.INFO,
            TAG,
            "Establishing TUN: $TUN_IPV4/$TUN_PREFIX mtu=${settings.mtu} " +
                "advertisedDns=${advertisedDns.joinToString(",")} " +
                if (mapDns) {
                    "dnsMode=hev-mapdns (SSH SlowDNS TCP-only)"
                } else {
                    "dnsMode=custom-via-socks5-udp"
                }
        )
        return builder.establish()
    }

    private fun addRoutesExcluding(
        builder: VpnService.Builder,
        excluded: List<Pair<String, Int>>
    ) {
        val maxAddress = 0xFFFFFFFFL
        val ranges = excluded.map { (ip, prefix) ->
            val count = 1L shl (32 - prefix)
            val start = ipv4ToLong(ip) and (maxAddress xor (count - 1L))
            start to (start + count - 1L)
        }.sortedBy { it.first }
        var current = 0L
        ranges.forEach { (start, end) ->
            if (start > current) {
                addRangeAsCidr(builder, current, start - 1L)
            }
            if (end + 1L > current) current = end + 1L
        }
        if (current <= maxAddress) {
            addRangeAsCidr(builder, current, maxAddress)
        }
    }

    private fun addRangeAsCidr(builder: VpnService.Builder, rangeStart: Long, rangeEnd: Long) {
        var start = rangeStart
        while (start <= rangeEnd) {
            var bits = if (start == 0L) 32 else java.lang.Long.numberOfTrailingZeros(start).coerceAtMost(32)
            val remaining = rangeEnd - start + 1L
            while (bits > 0 && (1L shl bits) > remaining) {
                bits--
            }
            builder.addRoute(longToIpv4(start), 32 - bits)
            start += (1L shl bits)
        }
    }

    private fun ipv4ToLong(ip: String): Long {
        val parts = ip.split('.')
        var value = 0L
        for (i in 0 until 4) {
            val octet = parts.getOrNull(i)?.toLongOrNull() ?: 0L
            value = (value shl 8) or (octet and 0xFFL)
        }
        return value and 0xFFFFFFFFL
    }

    private fun longToIpv4(value: Long): String {
        val v = value and 0xFFFFFFFFL
        return "${(v shr 24) and 0xFFL}.${(v shr 16) and 0xFFL}.${(v shr 8) and 0xFFL}.${v and 0xFFL}"
    }

    private fun stopProbe() {
        probeJob?.cancel()
        probeJob = null
        val socket = probeSocket
        probeSocket = null
        runCatching { socket?.close() }
    }

    private suspend fun probeDnsThroughTunnel(gen: Long) {
        if (generation.get() != gen || !currentCoroutineContext().isActive) return
        val socksPort = probeSocksPort
        val dnsPrimary = probeDnsPrimary
        if (socksPort !in 1..65535) return
        val startedAt = System.currentTimeMillis()
        val socket = Socket()
        probeSocket = socket
        try {
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), 5_000)
            socket.soTimeout = 10_000
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            output.write(byteArrayOf(0x05, 0x01, 0x00))
            output.flush()
            val greeting = readExactly(input, 2)
            if (greeting[0].toInt() != 0x05 || greeting[1].toInt() != 0x00) {
                throw IllegalStateException("SOCKS5 greeting rejected")
            }
            val dnsBytes = InetAddress.getByName(dnsPrimary).address
            if (dnsBytes.size != 4) {
                throw IllegalStateException("DNS probe target is not IPv4: $dnsPrimary")
            }
            output.write(
                byteArrayOf(0x05, 0x01, 0x00, 0x01) + dnsBytes +
                    byteArrayOf(0x00, 0x35)
            )
            output.flush()
            val reply = readExactly(input, 4)
            if (reply[0].toInt() != 0x05 || reply[1].toInt() != 0x00) {
                throw IllegalStateException(
                    "SOCKS5 connect to $dnsPrimary:53 rejected (code ${reply[1].toInt() and 0xFF})"
                )
            }
            val boundLength = when (reply[3].toInt() and 0xFF) {
                0x01 -> 4
                0x04 -> 16
                0x03 -> readExactly(input, 1)[0].toInt() and 0xFF
                else -> throw IllegalStateException("SOCKS5 reply has invalid address type")
            }
            readExactly(input, boundLength + 2)
            if (generation.get() != gen || !currentCoroutineContext().isActive) return
            val id = (startedAt and 0xFFFF).toInt()
            val query = buildDnsQuery(id, "example.com")
            output.write(byteArrayOf((query.size shr 8).toByte(), query.size.toByte()))
            output.write(query)
            output.flush()
            val lengthBytes = readExactly(input, 2)
            val responseLength =
                ((lengthBytes[0].toInt() and 0xFF) shl 8) or (lengthBytes[1].toInt() and 0xFF)
            if (responseLength < 12 || responseLength > 4096) {
                throw IllegalStateException("DNS probe response length invalid: $responseLength")
            }
            val data = readExactly(input, responseLength)
            if (generation.get() != gen) return
            val responseId = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            val rcode = data[3].toInt() and 0x0F
            val answers = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
            val elapsed = System.currentTimeMillis() - startedAt
            if (responseId == id) {
                AppLog.add(
                    LogLevel.INFO,
                    TAG,
                    "DNS probe via SOCKS5 to $dnsPrimary:53 OK " +
                        "(${elapsed}ms, rcode=$rcode, answers=$answers)"
                )
            } else {
                AppLog.add(LogLevel.WARN, TAG, "DNS probe via SOCKS5: mismatched response id")
            }
        } catch (t: Throwable) {
            if (generation.get() != gen || !currentCoroutineContext().isActive) return
            val elapsed = System.currentTimeMillis() - startedAt
            AppLog.add(
                LogLevel.WARN,
                TAG,
                "DNS probe via SOCKS5 to $dnsPrimary:53 failed after ${elapsed}ms: " +
                    (t.message ?: t.javaClass.simpleName)
            )
        } finally {
            if (probeSocket === socket) probeSocket = null
            runCatching { socket.close() }
        }
    }

    private fun readExactly(input: java.io.InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw IllegalStateException("SOCKS5 connection closed early")
            offset += read
        }
        return buffer
    }

    private fun buildDnsQuery(id: Int, name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write((id shr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0x01)
        out.write(0x00)
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        name.split(".").forEach { part ->
            out.write(part.length)
            out.write(part.toByteArray(Charsets.US_ASCII))
        }
        out.write(0x00)
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(0x01)
        return out.toByteArray()
    }
    private fun fail(profile: TunnelProfile, message: String, gen: Long) {
        val isCurrent = synchronized(stateLock) { generation.get() == gen }
        if (!isCurrent) return
        cleanupIfCurrent(gen)
        updateState(gen, ConnectionStatus.ERROR, profile.id, message)
        AppLog.add(LogLevel.ERROR, TAG, message)
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
    }

    private fun disconnect() {
        synchronized(stateLock) {
            generation.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
        }
        publishState(ConnectionState(status = ConnectionStatus.DISCONNECTING))
        cleanupConnection()
        releaseWakeLock()
        publishState(ConnectionState(status = ConnectionStatus.DISCONNECTED))
        stopForegroundCompat()
        stopSelf()
    }

    private fun cleanupIfCurrent(gen: Long) {
        val isCurrent = synchronized(stateLock) { generation.get() == gen }
        if (!isCurrent) return
        cleanupConnection()
    }

    private fun cleanupConnection() {
        stopProbe()
        val client = synchronized(stateLock) {
            val current = activeClient
            activeClient = null
            current
        }
        client?.disconnect()
        HevTunnelBridge.stop()
        closeTun()
    }

    private fun setActiveClientIfCurrent(gen: Long, client: ProtocolClient): Boolean {
        synchronized(stateLock) {
            if (generation.get() != gen) return false
            activeClient = client
        }
        return true
    }

    private fun clearActiveClient(client: ProtocolClient) {
        synchronized(stateLock) {
            if (activeClient === client) activeClient = null
        }
    }

    private fun updateState(
        gen: Long,
        status: ConnectionStatus,
        profileId: String?,
        message: String,
        connectedAt: Long = 0L
    ): Boolean {
        val isCurrent = synchronized(stateLock) { generation.get() == gen }
        if (!isCurrent) return false
        publishState(
            ConnectionState(
                status = status,
                profileId = profileId,
                message = message,
                connectedAt = connectedAt
            )
        )
        return true
    }

    private fun publishState(state: ConnectionState) {
        currentStatus = state.status
        ProcessIpc.publishState(applicationContext, state)
    }

    private fun closeTun() {
        try {
            tunInterface?.close()
        } catch (_: Throwable) {
        }
        tunInterface = null
    }

    private fun acquireWakeLock() {
        runCatching {
            val existing = wakeLock
            if (existing?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DarkTunnel:Vpn")
            lock.setReferenceCounted(false)
            lock.acquire()
            wakeLock = lock
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            val lock = wakeLock
            wakeLock = null
            if (lock?.isHeld == true) lock.release()
        }
    }

    override fun onRevoke() {
        AppLog.add(LogLevel.WARN, TAG, "VPN permission revoked by the system")
        disconnect()
        super.onRevoke()
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            generation.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
        }
        cleanupConnection()
        releaseWakeLock()
        scope.cancel()
        if (currentStatus != ConnectionStatus.DISCONNECTED && currentStatus != ConnectionStatus.ERROR) {
            publishState(ConnectionState(status = ConnectionStatus.DISCONNECTED))
        }
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    // ---------------- Notifications ----------------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows the tunnel connection status"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        statusText: String,
        profile: TunnelProfile?
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, VpnNotificationReceiver::class.java).apply {
            action = VpnNotificationReceiver.ACTION_DISCONNECT_FROM_NOTIFICATION
        }
        val disconnectPending = PendingIntent.getBroadcast(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val profileName = profile?.name?.trim().orEmpty()
        val title = getString(R.string.vpn_notification_title)
        val content = if (profileName.isNotEmpty()) {
            "$statusText · $profileName"
        } else {
            statusText
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(contentPending)
            .addAction(
                0,
                getString(R.string.vpn_notification_disconnect),
                disconnectPending
            )
            .build()
    }

    private fun updateNotification(
        statusText: String,
        profile: TunnelProfile?
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(statusText, profile))
    }
}
