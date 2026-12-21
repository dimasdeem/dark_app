package com.darktunnel.hck.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Minimal Xray-only settings. Selected profile/order stay internal and are not
 * exposed in the Settings UI. Unknown fields in old stored JSON are ignored.
 */
data class AppSettings(
    val autoConnect: Boolean = false,
    val selectedTunnelConfigId: String = "",
    val tunnelConfigIdOrderList: List<String> = emptyList(),
    val alwaysReconnect: Boolean = false,
    val mtu: Int = 1500,
    val socks5Port: Int = 1080,
    val customDnsEnabled: Boolean = false,
    val dnsPrimary: String = "1.1.1.1",
    val dnsSecondary: String = "1.0.0.1"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("autoConnect", autoConnect)
        put("selectedTunnelConfigId", selectedTunnelConfigId)
        put("tunnelConfigIdOrderList", JSONArray(tunnelConfigIdOrderList))
        put("alwaysReconnect", alwaysReconnect)
        put("mtu", mtu)
        put("socks5Port", socks5Port)
        put("customDnsEnabled", customDnsEnabled)
        put("dnsPrimary", dnsPrimary)
        put("dnsSecondary", dnsSecondary)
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
            return AppSettings(
                autoConnect = json.optBoolean("autoConnect", d.autoConnect),
                selectedTunnelConfigId = json.optString(
                    "selectedTunnelConfigId",
                    d.selectedTunnelConfigId
                ),
                tunnelConfigIdOrderList = order,
                alwaysReconnect = json.optBoolean("alwaysReconnect", d.alwaysReconnect),
                mtu = json.optInt("mtu", d.mtu).coerceIn(576, 9000),
                socks5Port = json.optInt("socks5Port", d.socks5Port).coerceIn(1, 65535),
                customDnsEnabled = json.optBoolean("customDnsEnabled", d.customDnsEnabled),
                dnsPrimary = json.optString("dnsPrimary", d.dnsPrimary),
                dnsSecondary = json.optString("dnsSecondary", d.dnsSecondary)
            )
        }
    }
}

/**
 * Settings are stored in a direct JSON file (not per-process SharedPreferences
 * cache) so the :native service and the UI process always read the same values.
 * Old SharedPreferences JSON/keys are migrated once; unknown/discarded fields
 * are ignored and retained values are preserved.
 */
class SettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "settings.json")
    private val legacyPrefs = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val lock = Any()

    fun load(): AppSettings {
        if (file.exists()) {
            val parsed = runCatching {
                AppSettings.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val legacy = loadLegacyPrefs()
        if (legacy != null) {
            save(legacy)
            runCatching { legacyPrefs.edit().clear().apply() }
            return legacy
        }
        return AppSettings()
    }

    private fun loadLegacyPrefs(): AppSettings? {
        val raw = legacyPrefs.getString(KEY_APP_SETTINGS_JSON, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { AppSettings.fromJson(JSONObject(raw)) }.getOrNull()
            if (parsed != null) return parsed
        }
        val d = AppSettings()
        val hasLegacy = legacyPrefs.contains("autoConnect") ||
            legacyPrefs.contains("alwaysReconnect") ||
            legacyPrefs.contains("mtu") ||
            legacyPrefs.contains("socks5Port") ||
            legacyPrefs.contains("localSocksPort") ||
            legacyPrefs.contains("customDnsEnabled") ||
            legacyPrefs.contains("dnsPrimary") ||
            legacyPrefs.contains("dnsSecondary") ||
            legacyPrefs.contains("selectedTunnelConfigId")
        if (!hasLegacy) return null
        return AppSettings(
            autoConnect = legacyPrefs.getBoolean("autoConnect", d.autoConnect),
            selectedTunnelConfigId = legacyPrefs.getString(
                "selectedTunnelConfigId",
                d.selectedTunnelConfigId
            ) ?: d.selectedTunnelConfigId,
            alwaysReconnect = legacyPrefs.getBoolean("alwaysReconnect", d.alwaysReconnect),
            mtu = legacyPrefs.getInt("mtu", d.mtu).coerceIn(576, 9000),
            socks5Port = legacyPrefs.getInt(
                "socks5Port",
                legacyPrefs.getInt("localSocksPort", d.socks5Port)
            ).coerceIn(1, 65535),
            customDnsEnabled = legacyPrefs.getBoolean("customDnsEnabled", d.customDnsEnabled),
            dnsPrimary = legacyPrefs.getString("dnsPrimary", d.dnsPrimary) ?: d.dnsPrimary,
            dnsSecondary = legacyPrefs.getString("dnsSecondary", d.dnsSecondary) ?: d.dnsSecondary
        )
    }

    fun save(settings: AppSettings) {
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(
                    file.parentFile,
                    "settings.json.tmp.${android.os.Process.myPid()}"
                )
                tmp.writeText(settings.toJson().toString(), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(settings.toJson().toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    companion object {
        private const val KEY_APP_SETTINGS_JSON = "app_settings_json"
    }
}
