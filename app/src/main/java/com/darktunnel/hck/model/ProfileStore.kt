package com.darktunnel.hck.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ImportResult(
    val profiles: List<TunnelProfile>,
    val error: String? = null
)

/**
 * Stores Xray profiles as one JSON array in the app's private files directory
 * (files/profiles.json). Legacy non-Xray profiles are ignored on load/import.
 */
class ProfileStore(context: Context) {
    private val file = File(context.filesDir, "profiles.json")

    fun load(): List<TunnelProfile> {
        return try {
            if (!file.exists()) return emptyList()
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { TunnelProfile.fromJson(it) }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    fun save(profiles: List<TunnelProfile>) {
        try {
            val arr = JSONArray()
            profiles.forEach { arr.put(it.toJson()) }
            file.parentFile?.mkdirs()
            file.writeText(arr.toString(2))
        } catch (_: Throwable) {
            // Storage failures are non-fatal for the UI.
        }
    }

    fun exportJson(profiles: List<TunnelProfile>): String {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        return arr.toString(2)
    }

    /**
     * Accepts a JSON array of profile objects or one profile object. Non-Xray
     * or unknown-protocol entries are skipped; every imported Xray profile gets
     * a fresh id.
     */
    fun importJson(text: String): ImportResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ImportResult(emptyList(), "Empty input")

        val result = mutableListOf<TunnelProfile>()
        if (trimmed.startsWith("[")) {
            try {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val profile = TunnelProfile.fromJson(obj) ?: continue
                    result.add(profile.copy(id = UUID.randomUUID().toString()))
                }
            } catch (t: Throwable) {
                return ImportResult(emptyList(), "Invalid JSON array: ${t.message}")
            }
        } else if (trimmed.startsWith("{")) {
            try {
                val obj = JSONObject(trimmed)
                val profile = TunnelProfile.fromJson(obj)
                if (profile != null) {
                    result.add(profile.copy(id = UUID.randomUUID().toString()))
                }
            } catch (t: Throwable) {
                return ImportResult(emptyList(), "Invalid JSON object: ${t.message}")
            }
        } else {
            return ImportResult(
                emptyList(),
                "Only Xray profile JSON (array or object) is supported"
            )
        }
        if (result.isEmpty()) return ImportResult(emptyList(), "No Xray profiles found")
        return ImportResult(result, null)
    }
}
