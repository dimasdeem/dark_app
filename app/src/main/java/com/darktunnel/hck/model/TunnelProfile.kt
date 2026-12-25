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

val DNSTT_RECORD_TYPES = listOf(
    "AUTO", "TXT", "NULL", "NS", "CNAME", "MX", "SRV", "A", "AAAA",
    "SPF", "URI", "DHCID", "SVCB", "HTTPS", "TLSA", "SSHFP", "CERT",
    "OPENPGPKEY"
)

val DNSTT_TYPE_CODES: Map<String, Int> = mapOf(
    "1FT5" to 16, "1FT6" to 10, "1FT7" to 2, "1FT8" to 5, "1FT9" to 15,
    "1FT10" to 33, "1FT11" to 1, "1FT12" to 28, "1F" to 64, "1FT2" to 65,
    "1FT3" to 52, "FORCR" to 44, "AMY" to 37, "1FT4" to 61,
    "A" to 1, "NS" to 2, "MD" to 3, "MF" to 4, "CNAME" to 5, "SOA" to 6,
    "MB" to 7, "MG" to 8, "MR" to 9, "NULL" to 10, "WKS" to 11, "PTR" to 12,
    "HINFO" to 13, "MINFO" to 14, "MX" to 15, "TXT" to 16, "RP" to 17,
    "AFSDB" to 18, "SIG" to 24, "KEY" to 25, "AAAA" to 28, "LOC" to 29,
    "SRV" to 33, "NAPTR" to 35, "KX" to 36, "CERT" to 37, "DNAME" to 39,
    "OPT" to 41, "APL" to 42, "DS" to 43, "SSHFP" to 44, "IPSECKEY" to 45,
    "RRSIG" to 46, "NSEC" to 47, "DNSKEY" to 48, "DHCID" to 49, "NSEC3" to 50,
    "NSEC3PARAM" to 51, "TLSA" to 52, "SMIMEA" to 53, "HIP" to 55, "CDS" to 59,
    "CDNSKEY" to 60, "OPENPGPKEY" to 61, "CSYNC" to 62, "SVCB" to 64,
    "HTTPS" to 65, "SPF" to 99, "EUI48" to 108, "EUI64" to 109, "TKEY" to 249,
    "TSIG" to 250, "IXFR" to 251, "AXFR" to 252, "ANY" to 255, "URI" to 256,
    "CAA" to 257, "TA" to 32768, "DLV" to 32769
)

fun normalizeDnsttRecordType(raw: String): String? {
    val value = raw.trim().uppercase()
    if (value == "AUTO" || value in DNSTT_TYPE_CODES) return value
    val numeric = value.removePrefix("TYPE")
    if (numeric.isEmpty() || numeric.any { !it.isDigit() }) return null
    val code = numeric.toIntOrNull() ?: return null
    if (code !in 1..65535) return null
    return if (value.startsWith("TYPE")) "TYPE$code" else code.toString()
}

fun dnsttRecordTypeCode(raw: String): Int? {
    val normalized = normalizeDnsttRecordType(raw) ?: return null
    if (normalized == "AUTO") return 16
    DNSTT_TYPE_CODES[normalized]?.let { return it }
    return normalized.removePrefix("TYPE").toIntOrNull()
}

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
    val dnsttEngine2: Boolean = false,
    val udpgwHost: String = "127.0.0.1",
    val udpgwPort: Int = 7300,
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
        put("dnsttEngine2", dnsttEngine2)
        put("udpgwHost", udpgwHost)
        put("udpgwPort", udpgwPort)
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
                dnsttRecordType = normalizeDnsttRecordType(
                    json.firstString(
                        "dnsttRecordType", "recordType", "qtype", "dnsttType", "customType"
                    )
                ) ?: "TXT",
                dnsttEngine2 = json.optBoolean(
                    "dnsttEngine2",
                    json.optBoolean("dnsttE2", json.optBoolean("engine2", false))
                ),
                udpgwHost = json.firstString(
                    "udpgwHost", "udpGwHost", "udpgwAddress", "udpGwAddress"
                ).ifBlank { "127.0.0.1" },
                udpgwPort = json.optInt(
                    "udpgwPort",
                    json.optInt(
                        "udpGwPort",
                        json.optString("udpfw", "").toIntOrNull() ?: 7300
                    )
                ).let { if (it in 1..65535) it else 7300 },
                encryptedLockedConfig = json.stringOr("encryptedLockedConfig")
            )
        }
    }
}
