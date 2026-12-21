package com.darktunnel.hck.protocol

import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import kotlinx.coroutines.delay

/**
 * Common interface every tunnel protocol client implements.
 *
 * A working client connects to the remote server, authenticates/handshakes as
 * required, and exposes a local SOCKS5 listener used by the tun2socks layer
 * (VPN mode) or directly by local apps (proxy mode).
 */
interface ProtocolClient {
    val protocol: TunnelProtocol

    /** Connects and returns true only when the tunnel and local listener are ready. */
    suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean

    /** Releases sockets and listeners. Must be safe to call in any state. */
    fun disconnect()

    /** True only while the remote transport and local listener are both alive. */
    fun isConnected(): Boolean = false

    /** Last human-readable failure reason, if any. */
    val lastError: String? get() = null
}

/**
 * Shared base for honest TODO stubs. It logs the specific protocol work that
 * is missing and always reports failure, so the UI never pretends to connect.
 */
abstract class StubProtocolClient(
    override val protocol: TunnelProtocol,
    private val todoNote: String
) : ProtocolClient {

    @Volatile
    private var failure: String? = null

    override val lastError: String?
        get() = failure

    override suspend fun connect(profile: TunnelProfile, settings: AppSettings): Boolean {
        AppLog.add(
            LogLevel.INFO,
            protocol.name,
            "Attempting ${protocol.label} connection to ${profile.serverAddress}:${profile.serverPort}"
        )
        delay(300)
        AppLog.add(LogLevel.WARN, protocol.name, "TODO: $todoNote")
        AppLog.add(
            LogLevel.ERROR,
            protocol.name,
            "${protocol.label} protocol core is not implemented in this rebuild; connection aborted."
        )
        failure = "${protocol.label} protocol core is not implemented in this rebuild"
        return false
    }

    override fun disconnect() {
    }
}

/** SSH carried over a DNSTT DNS tunnel. TODO: real DNSTT client + SSH transport. */
class SshDnsttClient : StubProtocolClient(
    TunnelProtocol.SSH_DNSTT,
    "needs a DNSTT client (UDP DNS host/port, server name, public key from the " +
        "profile) carrying the SSH transport, matching the original libgojni role, " +
        "which is not bundled here."
)

/** V2Ray VMess client. TODO: real VMess/Xray protocol core. */
class VmessClient : StubProtocolClient(
    TunnelProtocol.VMESS,
    "needs a VMess/Xray core (UUID auth, TCP/WebSocket/gRPC transport, TLS/SNI, " +
        "mux and inject settings from the profile) plus a local SOCKS5 inbound."
)

/** V2Ray VLess client. TODO: real VLess/Xray protocol core. */
class VlessClient : StubProtocolClient(
    TunnelProtocol.VLESS,
    "needs a VLess/Xray core (UUID auth, TCP/WebSocket/gRPC transport, TLS/SNI, " +
        "mux and inject settings from the profile) plus a local SOCKS5 inbound."
)

/** V2Ray Trojan client. TODO: real Trojan protocol core. */
class TrojanClient : StubProtocolClient(
    TunnelProtocol.TROJAN,
    "needs a Trojan protocol core (credential/UUID auth over TLS, TCP/WebSocket/gRPC " +
        "transport, SNI, mux and inject settings) plus a local SOCKS5 inbound."
)

/** Shadowsocks client. TODO: real Shadowsocks AEAD core. */
class ShadowsocksClient : StubProtocolClient(
    TunnelProtocol.SHADOWSOCKS,
    "needs a Shadowsocks core matching the original V2Ray/Shadowsocks config " +
        "template (2022-blake3-aes-128-gcm method, credential/password field, " +
        "TCP/WebSocket/gRPC transport and inject settings) plus a local SOCKS inbound."
)

/** V2Ray with a raw user-supplied JSON config. TODO: real Xray core. */
class V2RayCustomClient : StubProtocolClient(
    TunnelProtocol.V2RAY_CUSTOM_CONFIG,
    "needs an Xray/V2Ray core that parses the raw JSON config stored in the " +
        "profile and exposes a local SOCKS inbound."
)

/** OpenVPN client. TODO: real OpenVPN protocol core + TUN integration. */
class OpenVpnClient : StubProtocolClient(
    TunnelProtocol.OPENVPN,
    "needs an OpenVPN protocol core (control/data channels with the profile's " +
        "host/port/credentials) and TUN packet handling; no proprietary OpenVPN " +
        "native binary is bundled."
)

object ProtocolClientFactory {
    fun create(protocol: TunnelProtocol): ProtocolClient = when (protocol) {
        TunnelProtocol.SSH -> SshClient()
        TunnelProtocol.SSH_DNSTT -> SshDnsttClient()
        TunnelProtocol.OPENVPN -> OpenVpnClient()
        TunnelProtocol.VMESS -> VmessClient()
        TunnelProtocol.VLESS -> VlessClient()
        TunnelProtocol.TROJAN -> TrojanClient()
        TunnelProtocol.SHADOWSOCKS -> ShadowsocksClient()
        TunnelProtocol.V2RAY_CUSTOM_CONFIG -> V2RayCustomClient()
    }
}
