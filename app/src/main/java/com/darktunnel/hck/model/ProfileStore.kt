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
 * Stores profiles as one JSON array in the app's private files directory
 * (files/profiles.json). The original app used a Room database and encrypted
 * `.dark` backups; this readable JSON format is a rebuild choice and keeps
 * legacy draft keys mapped by TunnelProfile.fromJson.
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
     * Accepts either a JSON array of profile objects, a single profile object,
     * or plain lines of "host:port" / "host port" (imported as SSH profiles).
     * Every imported profile receives a fresh id.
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
                    result.add(TunnelProfile.fromJson(obj).copy(id = UUID.randomUUID().toString()))
                }
            } catch (t: Throwable) {
                return ImportResult(emptyList(), "Invalid JSON array: ${t.message}")
            }
        } else if (trimmed.startsWith("{")) {
            try {
                val obj = JSONObject(trimmed)
                result.add(TunnelProfile.fromJson(obj).copy(id = UUID.randomUUID().toString()))
            } catch (t: Throwable) {
                return ImportResult(emptyList(), "Invalid JSON object: ${t.message}")
            }
        } else {
            // Simple line format: host:port or host port
            trimmed.lines().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val parts = line.split(Regex("\\s+|:"), limit = 2)
                val host = parts[0].trim()
                val parsedPort = parts.getOrNull(1)?.trim()?.toIntOrNull()
                val port = parsedPort?.takeIf { it in 1..65535 } ?: 22
                if (host.isNotEmpty()) {
                    result.add(
                        TunnelProfile(
                            name = host,
                            protocol = TunnelProtocol.SSH,
                            serverAddress = host,
                            serverPort = port
                        )
                    )
                }
            }
        }
        if (result.isEmpty()) return ImportResult(emptyList(), "No profiles found")
        return ImportResult(result, null)
    }
}
