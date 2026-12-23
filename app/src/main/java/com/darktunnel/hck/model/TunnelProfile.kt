package com.darktunnel.hck.model

import org.json.JSONObject
import java.util.UUID

/** Supported tunnel types. Unknown legacy profiles are ignored on load/import. */
enum class TunnelProtocol(val label: String, val defaultPort: Int) {
    SSH_DNSTT("SSH DNSTT (SlowDNS)", 22),
    VMESS("VMess", 443),
    VLESS("VLess", 443),
    TROJAN("Trojan", 443),
    SHADOWSOCKS("Shadowsocks", 8388),
    V2RAY_CUSTOM_CONFIG("V2Ray Custom Config", 443);

    companion object {
        fun fromName(name: String?): TunnelProtocol? {
            val raw = name?.trim().orEmpty()
            if (raw.isEmpty()) return null
            when (raw.uppercase().replace(' ', '_').replace('-', '_')) {
                "SSH_DNSTT", "SSH+DNSTT", "SSH_SLOWDNS", "SLOWDNS", "DNSTT" -> return SSH_DNSTT
            }
            return entries.firstOrNull {
                it.name.equals(raw, ignoreCase = true) || it.label.equals(raw, ignoreCase = true)
            }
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
                it.name.equals(raw, ignoreCase = true) || it.label.equals(raw, ignoreCase = true)
            } ?: when (raw.uppercase()) {
                "WS", "WEBSOCKET" -> WEBSOCKET
                "GRPC" -> GRPC
                else -> TCP
            }
        }
    }
}

val DNSTT_RECORD_TYPES = listOf("TXT", "NULL", "NS", "CNAME", "MX", "SRV", "A", "SPF")

/** A saved tunnel configuration, serialised as one JSON object. */
data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val protocol: TunnelProtocol = TunnelProtocol.VMESS,
    val mode: TunnelMode = TunnelMode.VPN,
    val serverAddress: String = "",
    val serverPort: Int = 443,
    val password: String = "",
    val uuid: String = "",
    val transportNetwork: V2RayTransportNetwork = V2RayTransportNetwork.TCP,
    val tls: Boolean = false,
    val sni: String = "",
    val mux: Boolean = false,
    val wsPath: String = "/",
    val wsHeaderHost: String = "",
    val grpcServiceName: String = "",
    val customConfig: String = "",
    val sshUsername: String = "",
    val dnsttDomain: String = "",
    val dnsttResolver: String = "",
    val dnsttPubkey: String = "",
    val dnsttRecordType: String = "TXT",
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
        put("customConfig", customConfig)
        put("v2rayCustomConfig", customConfig)
        put("sshUsername", sshUsername)
        put("dnsttDomain", dnsttDomain)
        put("dnsttResolver", dnsttResolver)
        put("dnsttPubkey", dnsttPubkey)
        put("dnsttRecordType", dnsttRecordType)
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

        /** Returns null for legacy profiles whose protocol is not supported. */
        fun fromJson(json: JSONObject): TunnelProfile? {
            val protocol = TunnelProtocol.fromName(
                json.firstString("protocol", "type")
            ) ?: return null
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
            return TunnelProfile(
                id = json.stringOr("id").ifBlank { UUID.randomUUID().toString() },
                name = json.stringOr("name"),
                protocol = protocol,
                mode = mode,
                serverAddress = json.firstString("serverAddress", "host"),
                serverPort = port,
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
                customConfig = json.firstString("v2rayCustomConfig", "customConfig"),
                sshUsername = json.firstString("sshUsername", "username"),
                dnsttDomain = json.firstString("dnsttDomain", "nsDomain", "nameserverDomain"),
                dnsttResolver = json.firstString("dnsttResolver", "dnsResolver", "resolver"),
                dnsttPubkey = json.firstString("dnsttPubkey", "pubkey", "publicKey"),
                dnsttRecordType = json.firstString("dnsttRecordType", "recordType", "qtype")
                    .trim().uppercase()
                    .takeIf { it in DNSTT_RECORD_TYPES } ?: "TXT",
                encryptedLockedConfig = json.stringOr("encryptedLockedConfig")
            )
        }
    }
}
