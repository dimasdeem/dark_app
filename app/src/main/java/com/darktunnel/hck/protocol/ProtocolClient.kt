package com.darktunnel.hck.protocol

import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol

/**
 * Common interface for a protocol client. A working client exposes a local
 * SOCKS inbound used by hev-socks5-tunnel (VPN mode) or local apps (proxy mode).
 */
interface ProtocolClient {
    val protocol: TunnelProtocol

    /** Connects and returns true only when the tunnel and its SOCKS inbound are ready. */
    suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean

    /** Releases tunnel resources. Must be safe to call in any state. */
    fun disconnect()

    /** True only while the tunnel is alive. */
    fun isConnected(): Boolean = false

    /** Last human-readable failure reason, if any. */
    val lastError: String? get() = null

    /** Effective local SOCKS port chosen from settings or custom config. */
    val localSocksPort: Int get() = 0
}

object ProtocolClientFactory {
    fun create(protocol: TunnelProtocol): ProtocolClient = when (protocol) {
        TunnelProtocol.SSH_DNSTT -> SshDnsttClient(protocol)
        else -> XrayClient(protocol)
    }
}
