package com.darktunnel.hck.model

import org.json.JSONObject
import java.util.UUID

/**
 * Tunnel types matched to the original TunnelType enum labels/serial names.
 * "SSL / TLS" in the original UI is a TLS option, not a tunnel type.
 */
enum class TunnelProtocol(val label: String, val defaultPort: Int) {
    SSH("SSH", 22),
    SSH_DNSTT("SSH Through DNSTT", 22),
    OPENVPN("OpenVPN", 1194),
    VMESS("VMess", 443),
    VLESS("VLess", 443),
    TROJAN("Trojan", 443),
    SHADOWSOCKS("Shadowsocks", 8388),
    V2RAY_CUSTOM_CONFIG("V2Ray Custom Config", 443);

    companion object {
        fun fromName(name: String?): TunnelProtocol {
            val raw = name?.trim().orEmpty()
            if (raw.isNotEmpty()) {
                entries.firstOrNull {
                    it.name.equals(raw, true) || it.label.equals(raw, true)
                }?.let { return it }
                when (raw.uppercase().replace(' ', '_')) {
                    "V2RAY" -> return VMESS
                    "V2RAY_CUSTOM" -> return V2RAY_CUSTOM_CONFIG
                    "SLOWDNS" -> return SSH_DNSTT
                    "SSH_THROUGH_DNSTT" -> return SSH_DNSTT
                    "SSH_+_DNSTT" -> return SSH_DNSTT
                    "SSL", "SSL/TLS", "SSL_/_TLS" -> return SSH
                }
            }
            return SSH
        }
    }
}

enum class TunnelMode(val label: String) {
    VPN("VPN (TUN)"),
    PROXY("Local SOCKS proxy")
}

/** Matches the original V2RayTransportNetwork values/labels. */
enum class V2RayTransportNetwork(val label: String) {
    TCP("Tcp"),
    WEBSOCKET("Websocket"),
    GRPC("gRPC");

    companion object {
        fun fromName(name: String?): V2RayTransportNetwork {
            val raw = name?.trim().orEmpty()
            return entries.firstOrNull {
                it.name.equals(raw, true) || it.label.equals(raw, true)
            } ?: when (raw.uppercase()) {
                "WS", "WEBSOCKET" -> WEBSOCKET
                "GRPC" -> GRPC
                else -> TCP
            }
        }
    }
}

/** Matches the original InjectMode labels (Disable, Direct, Proxy, ...). */
enum class InjectMode(val label: String) {
    DISABLE("Disable"),
    DIRECT("Direct"),
    PROXY("Proxy"),
    DIRECT_WITH_SNI("Direct with SNI"),
    PROXY_WITH_SNI("Proxy with SNI"),
    DNSTT("Dnstt"),
    CLOUDFLARE("Cloudflare");

    companion object {
        fun fromName(name: String?): InjectMode {
            val raw = name?.trim().orEmpty()
            entries.firstOrNull {
                it.name.equals(raw, true) || it.label.equals(raw, true)
            }?.let { return it }
            return when (raw.uppercase().replace(' ', '_')) {
                "DIRECT_SNI" -> DIRECT_WITH_SNI
                "PROXY_SNI" -> PROXY_WITH_SNI
                "NONE", "OFF" -> DISABLE
                "ENABLE", "ON" -> DIRECT
                else -> DISABLE
            }
        }
    }
}

/** A single saved tunnel configuration. Serialised as one JSON object. */
data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val protocol: TunnelProtocol = TunnelProtocol.SSH,
    val mode: TunnelMode = TunnelMode.VPN,
    val serverAddress: String = "",
    val serverPort: Int = 22,
    val username: String = "",
    val password: String = "",
    val uuid: String = "",
    val transportNetwork: V2RayTransportNetwork = V2RayTransportNetwork.TCP,
    val tls: Boolean = false,
    val sni: String = "",
    val mux: Boolean = false,
    val wsPath: String = "/",
    val wsHeaderHost: String = "",
    val grpcServiceName: String = "",
    val injectEnabled: Boolean = false,
    val injectMode: InjectMode = InjectMode.DISABLE,
    val injectSni: String = "",
    val payload: String = "",
    val payloadEnhanced: Boolean = false,
    val proxyHost: String = "",
    val proxyPort: Int = 8080,
    val dnsttServerName: String = "",
    val dnsttPublicKey: String = "",
    val dnsttUdpDnsHost: String = "",
    val dnsttUdpDnsPort: Int = 53,
    val customConfig: String = "",
    val encryptedLockedConfig: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("protocol", protocol.name)
        put("type", protocol.name)
        put("mode", mode.name)
        put("serverAddress", serverAddress)
        put("serverPort", serverPort)
        put("username", username)
        put("password", password)
        put("uuid", uuid)
        put("transportNetwork", transportNetwork.name)
        put("tls", tls)
        put("sni", sni)
        put("serverNameIndication", sni)
        put("mux", mux)
        put("wsPath", wsPath)
        put("wsHeaderHost", wsHeaderHost)
        put("grpcServiceName", grpcServiceName)
        put("injectEnabled", injectEnabled)
        put("injectMode", injectMode.name)
        put("injectServerNameIndication", injectSni)
        put("injectSni", injectSni)
        put("payload", payload)
        put("payloadEnhanced", payloadEnhanced)
        put("proxyHost", proxyHost)
        put("proxyPort", proxyPort)
        put("dnsttServerName", dnsttServerName)
        put("dnsttPublicKey", dnsttPublicKey)
        put("dnsttUdpDnsHost", dnsttUdpDnsHost)
        put("dnsttUdpDnsPort", dnsttUdpDnsPort)
        put("customConfig", customConfig)
        put("v2rayCustomConfig", customConfig)
        put("encryptedLockedConfig", encryptedLockedConfig)
    }

    companion object {
        private fun JSONObject.stringOr(key: String, fallback: String = ""): String {
            if (!has(key) || isNull(key)) return fallback
            return optString(key, fallback)
        }

        private fun JSONObject.firstString(vararg keys: String): String {
            keys.forEach { key ->
                if (has(key) && !isNull(key)) {
                    val value = optString(key, "")
                    if (value.isNotBlank()) return value
                }
            }
            return ""
        }

        fun fromJson(json: JSONObject): TunnelProfile {
            val protocol = TunnelProtocol.fromName(
                json.firstString("protocol", "type")
            )
            val mode = TunnelMode.entries.firstOrNull {
                it.name.equals(json.optString("mode", "VPN"), ignoreCase = true)
            } ?: TunnelMode.VPN
            val port = json.optInt(
                "serverPort",
                json.optInt("port", protocol.defaultPort)
            ).let { if (it in 1..65535) it else protocol.defaultPort }
            val tlsDefault = protocol in setOf(
                TunnelProtocol.VMESS,
                TunnelProtocol.VLESS,
                TunnelProtocol.TROJAN
            )
            val payloadEnhanced = when {
                json.has("payloadEnhanced") -> json.optBoolean("payloadEnhanced", false)
                json.has("encryptedPayload") -> json.optBoolean("encryptedPayload", false)
                else -> false
            }
            return TunnelProfile(
                id = json.stringOr("id").ifBlank { UUID.randomUUID().toString() },
                name = json.stringOr("name"),
                protocol = protocol,
                mode = mode,
                serverAddress = json.firstString("serverAddress", "host"),
                serverPort = port,
                username = json.stringOr("username"),
                password = json.stringOr("password"),
                uuid = json.stringOr("uuid"),
                transportNetwork = V2RayTransportNetwork.fromName(
                    json.firstString("transportNetwork", "network")
                ),
                tls = json.optBoolean("tls", tlsDefault),
                sni = json.firstString("serverNameIndication", "sni"),
                mux = json.optBoolean("mux", false),
                wsPath = json.stringOr("wsPath", "/").ifBlank { "/" },
                wsHeaderHost = json.firstString("wsHeaderHost", "headerHost"),
                grpcServiceName = json.stringOr("grpcServiceName"),
                injectEnabled = json.optBoolean("injectEnabled", false),
                injectMode = InjectMode.fromName(json.stringOr("injectMode")),
                injectSni = json.firstString("injectServerNameIndication", "injectSni"),
                payload = json.stringOr("payload"),
                payloadEnhanced = payloadEnhanced,
                proxyHost = json.stringOr("proxyHost"),
                proxyPort = json.optInt("proxyPort", 8080).let {
                    if (it in 1..65535) it else 8080
                },
                dnsttServerName = json.firstString("dnsttServerName", "serverName"),
                dnsttPublicKey = json.firstString("dnsttPublicKey", "publicKey"),
                dnsttUdpDnsHost = json.firstString("dnsttUdpDnsHost", "udpDnsHost"),
                dnsttUdpDnsPort = json.optInt("dnsttUdpDnsPort", json.optInt("udpDnsPort", 53)).let {
                    if (it in 1..65535) it else 53
                },
                customConfig = json.firstString("v2rayCustomConfig", "customConfig"),
                encryptedLockedConfig = json.stringOr("encryptedLockedConfig")
            )
        }
    }
}
