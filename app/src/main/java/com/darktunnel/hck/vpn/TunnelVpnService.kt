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
import com.darktunnel.hck.state.ConnectionManager
import com.darktunnel.hck.state.ConnectionState
import com.darktunnel.hck.state.ConnectionStatus
import com.darktunnel.hck.state.LogLevel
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
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

private sealed class ConnectOutcome {
    data class Ready(val client: ProtocolClient) : ConnectOutcome()
    data class Failed(val message: String, val retryable: Boolean) : ConnectOutcome()
}

/**
 * Foreground VPN service.
 *
 * Flow:
 *  - A [ProtocolClient] connects to the remote server and opens its local
 *    SOCKS5 listener (real SSH is implemented; other protocols are honest stubs).
 *  - In VPN mode VpnService.Builder creates a TUN device (26.26.26.1/32) and
 *    Tun2SocksBridge launches the bundled target arm64 libpdnsd.so +
 *    libtun2socks(.so/-udp.so) executables to relay TUN packets to the local
 *    SOCKS listener; startup failure or process death is reported honestly.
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
        private const val TUN_IPV4 = "26.26.26.1"
        private const val TUN_PREFIX = 32
        private const val TUN2SOCKS_DNS_GATEWAY = "26.26.26.1:3053"
        private const val ADVERTISED_DNS = "1.0.0.0"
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

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        Tun2SocksBridge.initialize(applicationContext)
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
        ConnectionManager.update(
            ConnectionState(status = ConnectionStatus.ERROR, message = message)
        )
        val settings = SettingsStore(applicationContext).load()
        runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(getString(R.string.state_error), null, settings)
            )
        }
        stopForegroundCompat()
        stopSelf()
    }

    private fun startConnection(profile: TunnelProfile) {
        val settings = SettingsStore(applicationContext).load()
        val gen = synchronized(stateLock) {
            val newGen = generation.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
            activeClient?.disconnect()
            activeClient = null
            Tun2SocksBridge.stop()
            closeTun()
            newGen
        }
        if (settings.wakeLock) acquireWakeLock() else releaseWakeLock()

        runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(getString(R.string.state_connecting), profile, settings)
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
                updateNotification(getString(R.string.state_reconnecting), profile, settings)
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
                    updateNotification(getString(R.string.state_connected), profile, settings)
                    if (settings.showConfigMessage && settings.configConnectedMessage.isNotBlank()) {
                        AppLog.add(LogLevel.INFO, TAG, settings.configConnectedMessage)
                    }

                    val dropReason = monitorConnection(
                        outcome.client,
                        settings,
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
        if (profile.protocol == TunnelProtocol.OPENVPN &&
            profile.serverPort !in 1..65535
        ) {
            return ConnectOutcome.Failed("OpenVPN server port is invalid", false)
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
                ?: "${profile.protocol.label} connection failed (protocol core unavailable in this rebuild)"
            client.disconnect()
            clearActiveClient(client)
            val retryable = profile.protocol == TunnelProtocol.SSH ||
                profile.protocol == TunnelProtocol.VMESS ||
                profile.protocol == TunnelProtocol.VLESS ||
                profile.protocol == TunnelProtocol.TROJAN ||
                profile.protocol == TunnelProtocol.SHADOWSOCKS ||
                profile.protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG
            return ConnectOutcome.Failed(error, retryable)
        }

        if (generation.get() != gen || !currentCoroutineContext().isActive) {
            client.disconnect()
            clearActiveClient(client)
            return ConnectOutcome.Failed("Connection cancelled", false)
        }

        if (profile.mode == TunnelMode.VPN) {
            val fd = try {
                establishTun(settings)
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
            val bridgeOk = Tun2SocksBridge.start(
                tunFd = fd.fd,
                socksPort = settings.socks5Port,
                dnsIp = effectiveDnsPrimary(settings),
                mtu = settings.mtu,
                httpPort = settings.httpPort,
                udpgwPort = settings.udpgwPort,
                dnsttPort = settings.dnsttPort,
                dnsSecondary = effectiveDnsSecondary(settings),
                checkUdpConnection = settings.checkUdpConnection
            )
            if (!bridgeOk) {
                AppLog.add(
                    LogLevel.ERROR,
                    TAG,
                    "Native pdnsd/tun2socks bridge failed to start; stopping."
                )
                cleanupIfCurrent(gen)
                return ConnectOutcome.Failed(
                    "Native pdnsd/tun2socks bridge failed to start (see Logs)",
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
        settings: AppSettings,
        requireNativeBridge: Boolean
    ): String {
        var lastPingAttempt = 0L
        var lastPingSuccess = System.currentTimeMillis()
        while (currentCoroutineContext().isActive) {
            delay(MONITOR_INTERVAL_MS)
            if (!client.isConnected()) {
                return "Remote transport closed"
            }
            if (requireNativeBridge && !Tun2SocksBridge.isRunning()) {
                return "Native pdnsd/tun2socks process stopped"
            }
            if (settings.httpPingEnabled) {
                val now = System.currentTimeMillis()
                if (now - lastPingAttempt >= settings.httpPingInterval) {
                    lastPingAttempt = now
                    if (pingUrl(settings.httpPingURL, settings.httpPingTimeout)) {
                        lastPingSuccess = now
                    } else if (now - lastPingSuccess >= settings.httpPingTimeoutReconnect) {
                        return "HTTP ping timeout"
                    }
                }
            }
        }
        return "Cancelled"
    }

    private fun pingUrl(url: String, timeoutMs: Int): Boolean {
        if (url.isBlank()) return false
        val connection = try {
            URL(url).openConnection() as? HttpURLConnection
        } catch (t: Throwable) {
            AppLog.add(LogLevel.DEBUG, TAG, "HTTP ping URL error: ${t.message}")
            null
        } ?: return false
        return try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.responseCode in 200..399
        } catch (t: Throwable) {
            AppLog.add(LogLevel.DEBUG, TAG, "HTTP ping failed: ${t.message}")
            false
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun effectiveDnsPrimary(settings: AppSettings): String {
        val primary = if (settings.customDnsEnabled) {
            settings.dnsPrimary.trim()
        } else {
            DEFAULT_DNS_PRIMARY
        }
        return primary.ifBlank { DEFAULT_DNS_PRIMARY }
    }

    private fun effectiveDnsSecondary(settings: AppSettings): String {
        val secondary = if (settings.customDnsEnabled) {
            settings.dnsSecondary.trim()
        } else {
            DEFAULT_DNS_SECONDARY
        }
        return secondary.ifBlank { DEFAULT_DNS_SECONDARY }
    }

    private fun establishTun(settings: AppSettings): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(settings.mtu)
            .addAddress(TUN_IPV4, TUN_PREFIX)
            .addDnsServer(ADVERTISED_DNS)

        // Target scheme: route public IPv4 through TUN while keeping common LAN
        // ranges off the tunnel; tun2socks uses 26.26.26.2/24 and dnsgw 26.26.26.1:3053.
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
        if (settings.packageNamesBypassVpnMode) {
            settings.packageNames.forEach { pkg ->
                val name = pkg.trim()
                if (name.isNotEmpty() && name != packageName) {
                    runCatching { builder.addDisallowedApplication(name) }
                        .onFailure {
                            AppLog.add(
                                LogLevel.WARN,
                                TAG,
                                "Could not bypass package '$name': ${it.message}"
                            )
                        }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        AppLog.add(
            LogLevel.INFO,
            TAG,
            "Establishing TUN: $TUN_IPV4/$TUN_PREFIX mtu=${settings.mtu} " +
                "advertisedDns=$ADVERTISED_DNS pdnsdUpstream=${effectiveDnsPrimary(settings)},${effectiveDnsSecondary(settings)} " +
                "dnsgw=$TUN2SOCKS_DNS_GATEWAY"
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
        ConnectionManager.update(ConnectionState(status = ConnectionStatus.DISCONNECTING))
        cleanupConnection()
        releaseWakeLock()
        ConnectionManager.update(ConnectionState(status = ConnectionStatus.DISCONNECTED))
        stopForegroundCompat()
        stopSelf()
    }

    private fun cleanupIfCurrent(gen: Long) {
        val isCurrent = synchronized(stateLock) { generation.get() == gen }
        if (!isCurrent) return
        cleanupConnection()
    }

    private fun cleanupConnection() {
        val client = synchronized(stateLock) {
            val current = activeClient
            activeClient = null
            current
        }
        client?.disconnect()
        Tun2SocksBridge.stop()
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
        ConnectionManager.update(
            ConnectionState(
                status = status,
                profileId = profileId,
                message = message,
                connectedAt = connectedAt
            )
        )
        return true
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
        val current = ConnectionManager.state.value.status
        if (current != ConnectionStatus.DISCONNECTED && current != ConnectionStatus.ERROR) {
            ConnectionManager.update(ConnectionState(status = ConnectionStatus.DISCONNECTED))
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
        profile: TunnelProfile?,
        settings: AppSettings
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
        val title = if (settings.preferConfigNameInNotification && profileName.isNotEmpty()) {
            profileName
        } else {
            getString(R.string.vpn_notification_title)
        }
        val content = if (!settings.preferConfigNameInNotification && profileName.isNotEmpty()) {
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
        profile: TunnelProfile?,
        settings: AppSettings
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(statusText, profile, settings))
    }
}
