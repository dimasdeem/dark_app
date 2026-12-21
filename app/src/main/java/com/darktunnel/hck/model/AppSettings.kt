package com.darktunnel.hck.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-wide settings. Field names are matched to the original Settings data
 * class recovered from static DEX evidence; values/defaults that are not
 * evidenced are marked as rebuild choices in README.md.
 */
data class AppSettings(
    val autoConnect: Boolean = false,
    val selectedTunnelConfigId: String = "",
    val tunnelConfigIdOrderList: List<String> = emptyList(),
    val showConfigMessage: Boolean = true,
    val configMessage: String = "",
    val configConnectedMessage: String = "",
    val isDarkMode: Boolean = true,
    val showEditor: Boolean = true,
    val wakeLock: Boolean = true,
    val debug: Boolean = false,
    val checkUdpConnection: Boolean = false,
    val alwaysReconnect: Boolean = false,
    val mtu: Int = 1500,
    val udpgwPort: Int = 7300,
    val preferConfigNameInNotification: Boolean = false,
    val allowAccessFromLan: Boolean = false,
    val httpPort: Int = 8080,
    val socks5Port: Int = 1080,
    val packageNamesBypassVpnMode: Boolean = false,
    val packageNames: List<String> = emptyList(),
    val sshPerformanceMode: Boolean = false,
    val sshCompression: Boolean = false,
    val injectPort: Int = 8080,
    val injectBufferSizeSend: Int = 16384,
    val injectBufferSizeRecv: Int = 16384,
    val dnsttPort: Int = 53,
    val customDnsEnabled: Boolean = false,
    val dnsPrimary: String = "1.1.1.1",
    val dnsSecondary: String = "1.0.0.1",
    val httpPingEnabled: Boolean = false,
    val httpPingURL: String = "https://www.google.com",
    val httpPingInterval: Long = 60000L,
    val httpPingTimeout: Int = 10000,
    val httpPingTimeoutReconnect: Int = 30000,
    val rootAutoTether: Boolean = false,
    val rootReconnectCommand: String = "",
    val tunnelConfigListScrollPosition: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("autoConnect", autoConnect)
        put("selectedTunnelConfigId", selectedTunnelConfigId)
        put("tunnelConfigIdOrderList", JSONArray(tunnelConfigIdOrderList))
        put("showConfigMessage", showConfigMessage)
        put("configMessage", configMessage)
        put("configConnectedMessage", configConnectedMessage)
        put("isDarkMode", isDarkMode)
        put("showEditor", showEditor)
        put("wakeLock", wakeLock)
        put("debug", debug)
        put("checkUdpConnection", checkUdpConnection)
        put("alwaysReconnect", alwaysReconnect)
        put("mtu", mtu)
        put("udpgwPort", udpgwPort)
        put("preferConfigNameInNotification", preferConfigNameInNotification)
        put("allowAccessFromLan", allowAccessFromLan)
        put("httpPort", httpPort)
        put("socks5Port", socks5Port)
        put("packageNamesBypassVpnMode", packageNamesBypassVpnMode)
        put("packageNames", JSONArray(packageNames))
        put("sshPerformanceMode", sshPerformanceMode)
        put("sshCompression", sshCompression)
        put("injectPort", injectPort)
        put("injectBufferSizeSend", injectBufferSizeSend)
        put("injectBufferSizeRecv", injectBufferSizeRecv)
        put("dnsttPort", dnsttPort)
        put("customDnsEnabled", customDnsEnabled)
        put("dnsPrimary", dnsPrimary)
        put("dnsSecondary", dnsSecondary)
        put("httpPingEnabled", httpPingEnabled)
        put("httpPingURL", httpPingURL)
        put("httpPingInterval", httpPingInterval)
        put("httpPingTimeout", httpPingTimeout)
        put("httpPingTimeoutReconnect", httpPingTimeoutReconnect)
        put("rootAutoTether", rootAutoTether)
        put("rootReconnectCommand", rootReconnectCommand)
        put("tunnelConfigListScrollPosition", tunnelConfigListScrollPosition)
    }

    companion object {
        fun fromJson(json: JSONObject): AppSettings {
            val d = AppSettings()
            val order = mutableListOf<String>()
            json.optJSONArray("tunnelConfigIdOrderList")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "")
                    if (value.isNotBlank()) order.add(value)
                }
            }
            val packages = mutableListOf<String>()
            json.optJSONArray("packageNames")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "")
                    if (value.isNotBlank()) packages.add(value)
                }
            }
            return AppSettings(
                autoConnect = json.optBoolean("autoConnect", d.autoConnect),
                selectedTunnelConfigId = json.optString("selectedTunnelConfigId", d.selectedTunnelConfigId),
                tunnelConfigIdOrderList = order,
                showConfigMessage = json.optBoolean("showConfigMessage", d.showConfigMessage),
                configMessage = json.optString("configMessage", d.configMessage),
                configConnectedMessage = json.optString("configConnectedMessage", d.configConnectedMessage),
                isDarkMode = json.optBoolean("isDarkMode", d.isDarkMode),
                showEditor = json.optBoolean("showEditor", d.showEditor),
                wakeLock = json.optBoolean("wakeLock", d.wakeLock),
                debug = json.optBoolean("debug", d.debug),
                checkUdpConnection = json.optBoolean("checkUdpConnection", d.checkUdpConnection),
                alwaysReconnect = json.optBoolean("alwaysReconnect", d.alwaysReconnect),
                mtu = json.optInt("mtu", d.mtu).coerceIn(576, 9000),
                udpgwPort = json.optInt("udpgwPort", d.udpgwPort).coerceIn(1, 65535),
                preferConfigNameInNotification = json.optBoolean("preferConfigNameInNotification", d.preferConfigNameInNotification),
                allowAccessFromLan = json.optBoolean("allowAccessFromLan", d.allowAccessFromLan),
                httpPort = json.optInt("httpPort", d.httpPort).coerceIn(1, 65535),
                socks5Port = json.optInt("socks5Port", d.socks5Port).coerceIn(1, 65535),
                packageNamesBypassVpnMode = json.optBoolean("packageNamesBypassVpnMode", d.packageNamesBypassVpnMode),
                packageNames = packages,
                sshPerformanceMode = json.optBoolean("sshPerformanceMode", d.sshPerformanceMode),
                sshCompression = json.optBoolean("sshCompression", d.sshCompression),
                injectPort = json.optInt("injectPort", d.injectPort).coerceIn(1, 65535),
                injectBufferSizeSend = json.optInt("injectBufferSizeSend", d.injectBufferSizeSend).coerceIn(1024, 1_048_576),
                injectBufferSizeRecv = json.optInt("injectBufferSizeRecv", d.injectBufferSizeRecv).coerceIn(1024, 1_048_576),
                dnsttPort = json.optInt("dnsttPort", d.dnsttPort).coerceIn(1, 65535),
                customDnsEnabled = json.optBoolean("customDnsEnabled", d.customDnsEnabled),
                dnsPrimary = json.optString("dnsPrimary", d.dnsPrimary),
                dnsSecondary = json.optString("dnsSecondary", d.dnsSecondary),
                httpPingEnabled = json.optBoolean("httpPingEnabled", d.httpPingEnabled),
                httpPingURL = json.optString("httpPingURL", d.httpPingURL),
                httpPingInterval = json.optLong("httpPingInterval", d.httpPingInterval).coerceAtLeast(1000L),
                httpPingTimeout = json.optInt("httpPingTimeout", d.httpPingTimeout).coerceIn(1000, 120000),
                httpPingTimeoutReconnect = json.optInt("httpPingTimeoutReconnect", d.httpPingTimeoutReconnect).coerceIn(1000, 600000),
                rootAutoTether = json.optBoolean("rootAutoTether", d.rootAutoTether),
                rootReconnectCommand = json.optString("rootReconnectCommand", d.rootReconnectCommand),
                tunnelConfigListScrollPosition = json.optInt("tunnelConfigListScrollPosition", d.tunnelConfigListScrollPosition).coerceAtLeast(0)
            )
        }
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val raw = prefs.getString(KEY_APP_SETTINGS_JSON, null)
        if (raw != null) {
            val parsed = runCatching { AppSettings.fromJson(JSONObject(raw)) }.getOrNull()
            if (parsed != null) return parsed
        }
        return loadLegacy()
    }

    private fun loadLegacy(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            autoConnect = prefs.getBoolean("autoConnect", d.autoConnect),
            selectedTunnelConfigId = prefs.getString("selectedTunnelConfigId", d.selectedTunnelConfigId) ?: d.selectedTunnelConfigId,
            showConfigMessage = prefs.getBoolean("showConfigMessage", d.showConfigMessage),
            configMessage = prefs.getString("configMessage", d.configMessage) ?: d.configMessage,
            configConnectedMessage = prefs.getString("configConnectedMessage", d.configConnectedMessage) ?: d.configConnectedMessage,
            wakeLock = prefs.getBoolean("keepScreenOn", prefs.getBoolean("wakeLock", d.wakeLock)),
            debug = prefs.getBoolean("verboseLogs", prefs.getBoolean("debug", d.debug)),
            alwaysReconnect = prefs.getBoolean("alwaysReconnect", d.alwaysReconnect),
            mtu = prefs.getInt("mtu", d.mtu).coerceIn(576, 9000),
            socks5Port = prefs.getInt("localSocksPort", prefs.getInt("socks5Port", d.socks5Port)).coerceIn(1, 65535),
            customDnsEnabled = prefs.getBoolean("customDnsEnabled", d.customDnsEnabled),
            dnsPrimary = prefs.getString("dnsPrimary", d.dnsPrimary) ?: d.dnsPrimary,
            dnsSecondary = prefs.getString("dnsSecondary", d.dnsSecondary) ?: d.dnsSecondary
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_APP_SETTINGS_JSON, settings.toJson().toString())
            .apply()
    }

    companion object {
        private const val KEY_APP_SETTINGS_JSON = "app_settings_json"
    }
}
