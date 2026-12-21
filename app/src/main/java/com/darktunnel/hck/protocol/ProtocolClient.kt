package com.darktunnel.hck.protocol

import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol

/**
 * Common interface for an Xray protocol client. A working client starts the
 * custom DeemXray core and exposes a local SOCKS inbound used by tun2socks
 * (VPN mode) or local apps (proxy mode).
 */
interface ProtocolClient {
    val protocol: TunnelProtocol

    /** Connects and returns true only when DeemXray and its SOCKS inbound are ready. */
    suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean

    /** Releases the core process. Must be safe to call in any state. */
    fun disconnect()

    /** True only while the core process is alive. */
    fun isConnected(): Boolean = false

    /** Last human-readable failure reason, if any. */
    val lastError: String? get() = null

    /** Effective local SOCKS port chosen from settings or custom config. */
    val localSocksPort: Int get() = 0
}

object ProtocolClientFactory {
    fun create(protocol: TunnelProtocol): ProtocolClient = XrayClient(protocol)
}
