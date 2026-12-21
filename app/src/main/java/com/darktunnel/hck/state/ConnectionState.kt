package com.darktunnel.hck.state

import android.content.Context
import com.darktunnel.hck.DarkTunnelApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTING,
    ERROR
}

data class ConnectionState(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val profileId: String? = null,
    val message: String = "",
    val connectedAt: Long = 0L
)

/** Process-wide connection state shared between the VPN service and the UI. */
object ConnectionManager {
    private val _state = MutableStateFlow(ConnectionState())
    val state: StateFlow<ConnectionState> = _state

    fun update(state: ConnectionState) {
        _state.value = state
    }
}

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

data class LogEntry(
    val id: Long,
    val timeMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
)

/**
 * Ring buffer of log lines shown on Logs/Home, shared across UI and :native
 * processes through ProcessIpc (file + explicit in-app broadcast).
 */
object AppLog {
    private const val MAX_ENTRIES = 500
    private val seq = AtomicLong(0)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries

    @Synchronized
    fun add(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            id = nextId(),
            timeMillis = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message
        )
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
        val ctx = DarkTunnelApplication.appContext
        if (ctx != null) {
            ProcessIpc.appendLog(ctx, entry)
            ProcessIpc.broadcastLog(ctx, entry)
        }
    }

    /** Adds a log received from the other process without re-broadcasting it. */
    @Synchronized
    fun addFromIpc(entry: LogEntry) {
        if (_entries.value.any { it.id == entry.id }) return
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
    }

    @Synchronized
    fun loadFromStorage(context: Context) {
        val persisted = ProcessIpc.readLogs(context, MAX_ENTRIES).reversed()
        _entries.value = persisted
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
        DarkTunnelApplication.appContext?.let { ProcessIpc.clearLogFile(it) }
    }

    private fun nextId(): Long {
        val pidPart = (android.os.Process.myPid().toLong() and 0x3FFL) shl 40
        val timePart = (System.currentTimeMillis() and 0xFFFFFFL) shl 12
        val seqPart = seq.incrementAndGet() and 0xFFFL
        return pidPart or timePart or seqPart
    }
}
