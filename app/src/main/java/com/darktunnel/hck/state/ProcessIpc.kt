package com.darktunnel.hck.state

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Cross-process transport between the UI process and the :native VPN process.
 * State is persisted to filesDir (so a freshly opened UI sees the real state)
 * and broadcast explicitly inside the app (so a running UI updates live).
 * Logs are appended to filesDir/logs.jsonl and broadcast the same way.
 */
object ProcessIpc {
    const val ACTION_CONNECTION_STATE = "com.darktunnel.hck.action.CONNECTION_STATE"
    const val ACTION_LOG_ENTRY = "com.darktunnel.hck.action.LOG_ENTRY"

    private const val EXTRA_STATUS = "status"
    private const val EXTRA_PROFILE_ID = "profile_id"
    private const val EXTRA_MESSAGE = "message"
    private const val EXTRA_CONNECTED_AT = "connected_at"
    private const val EXTRA_ID = "id"
    private const val EXTRA_TIME = "time"
    private const val EXTRA_LEVEL = "level"
    private const val EXTRA_TAG = "tag"
    private const val EXTRA_LOG_MESSAGE = "log_message"
    private const val EXTRA_SOURCE_PID = "source_pid"
    private const val STATE_FILE = "connection_state.json"
    private const val OWNER_PID_KEY = "ownerPid"
    private const val LOG_FILE = "logs.jsonl"

    fun publishState(context: Context, state: ConnectionState) {
        val app = context.applicationContext
        val ownerPid = android.os.Process.myPid()
        val payload = state.toJson().apply {
            put(OWNER_PID_KEY, ownerPid)
        }.toString()
        runCatching {
            val file = File(app.filesDir, STATE_FILE)
            file.parentFile?.mkdirs()
            val tmp = File(
                app.filesDir,
                "$STATE_FILE.tmp.$ownerPid"
            )
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
        runCatching {
            val intent = Intent(ACTION_CONNECTION_STATE).apply {
                setPackage(app.packageName)
                putExtra(EXTRA_STATUS, state.status.name)
                putExtra(EXTRA_PROFILE_ID, state.profileId)
                putExtra(EXTRA_MESSAGE, state.message)
                putExtra(EXTRA_CONNECTED_AT, state.connectedAt)
                putExtra(EXTRA_SOURCE_PID, android.os.Process.myPid())
            }
            app.sendBroadcast(intent)
        }
    }

    fun readState(context: Context): ConnectionState {
        return runCatching {
            val app = context.applicationContext
            val file = File(app.filesDir, STATE_FILE)
            if (!file.exists()) return@runCatching ConnectionState()
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val state = stateFromJson(json)
            val ownerPid = json.optInt(OWNER_PID_KEY, -1)
            if (state.status != ConnectionStatus.DISCONNECTED &&
                !isOwnerProcessAlive(app, ownerPid)
            ) {
                return@runCatching ConnectionState()
            }
            state
        }.getOrDefault(ConnectionState())
    }

    private fun isOwnerProcessAlive(context: Context, pid: Int): Boolean {
        if (pid <= 0) return false
        val expected = context.packageName + ":native"
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val processes = runCatching { manager?.runningAppProcesses }.getOrNull()
        if (processes != null && processes.isNotEmpty()) {
            return processes.any { it.pid == pid && it.processName == expected }
        }
        if (!File("/proc/$pid").exists()) return false
        val cmdline = runCatching {
            File("/proc/$pid/cmdline").readText().replace('\u0000', ' ')
        }.getOrNull() ?: return true
        return cmdline.contains(expected)
    }

    fun isFromCurrentProcess(intent: Intent): Boolean =
        intent.getIntExtra(EXTRA_SOURCE_PID, -1) == android.os.Process.myPid()

    private fun ConnectionState.toJson(): JSONObject = JSONObject().apply {
        put("status", status.name)
        put("profileId", profileId ?: JSONObject.NULL)
        put("message", message)
        put("connectedAt", connectedAt)
    }

    private fun stateFromJson(json: JSONObject): ConnectionState {
        val status = runCatching {
            ConnectionStatus.valueOf(json.optString("status", ConnectionStatus.DISCONNECTED.name))
        }.getOrDefault(ConnectionStatus.DISCONNECTED)
        return ConnectionState(
            status = status,
            profileId = if (json.isNull("profileId")) null else json.optString("profileId"),
            message = json.optString("message", ""),
            connectedAt = json.optLong("connectedAt", 0L)
        )
    }

    fun appendLog(context: Context, entry: LogEntry) {
        runCatching {
            val file = File(context.applicationContext.filesDir, LOG_FILE)
            file.parentFile?.mkdirs()
            val line = logEntryToJson(entry).toString() + "\n"
            FileOutputStream(file, true).use { output ->
                output.write(line.toByteArray(Charsets.UTF_8))
                output.flush()
            }
        }
    }

    fun broadcastLog(context: Context, entry: LogEntry) {
        runCatching {
            val app = context.applicationContext
            val intent = Intent(ACTION_LOG_ENTRY).apply {
                setPackage(app.packageName)
                putExtra(EXTRA_ID, entry.id)
                putExtra(EXTRA_TIME, entry.timeMillis)
                putExtra(EXTRA_LEVEL, entry.level.name)
                putExtra(EXTRA_TAG, entry.tag)
                putExtra(EXTRA_LOG_MESSAGE, entry.message)
                putExtra(EXTRA_SOURCE_PID, android.os.Process.myPid())
            }
            app.sendBroadcast(intent)
        }
    }

    fun logEntryFromIntent(intent: Intent): LogEntry? {
        val levelName = intent.getStringExtra(EXTRA_LEVEL) ?: return null
        val level = runCatching { LogLevel.valueOf(levelName) }.getOrNull() ?: return null
        val tag = intent.getStringExtra(EXTRA_TAG) ?: return null
        val message = intent.getStringExtra(EXTRA_LOG_MESSAGE) ?: return null
        return LogEntry(
            id = intent.getLongExtra(EXTRA_ID, 0L),
            timeMillis = intent.getLongExtra(EXTRA_TIME, 0L),
            level = level,
            tag = tag,
            message = message
        )
    }

    /** Returns the last [maxEntries] persisted logs in chronological order. */
    fun readLogs(context: Context, maxEntries: Int = 500): List<LogEntry> {
        return runCatching {
            val file = File(context.applicationContext.filesDir, LOG_FILE)
            if (!file.exists()) return@runCatching emptyList()
            val list = mutableListOf<LogEntry>()
            file.forEachLine { line ->
                if (line.isNotBlank()) {
                    runCatching { logEntryFromJson(JSONObject(line)) }.getOrNull()?.let {
                        list.add(it)
                    }
                }
            }
            list.takeLast(maxEntries)
        }.getOrDefault(emptyList())
    }

    fun clearLogFile(context: Context) {
        runCatching {
            File(context.applicationContext.filesDir, LOG_FILE).delete()
        }
    }

    private fun logEntryToJson(entry: LogEntry): JSONObject = JSONObject().apply {
        put("id", entry.id)
        put("time", entry.timeMillis)
        put("level", entry.level.name)
        put("tag", entry.tag)
        put("message", entry.message)
    }

    private fun logEntryFromJson(json: JSONObject): LogEntry {
        val level = runCatching {
            LogLevel.valueOf(json.optString("level", LogLevel.INFO.name))
        }.getOrDefault(LogLevel.INFO)
        return LogEntry(
            id = json.optLong("id", 0L),
            timeMillis = json.optLong("time", 0L),
            level = level,
            tag = json.optString("tag", ""),
            message = json.optString("message", "")
        )
    }
}
