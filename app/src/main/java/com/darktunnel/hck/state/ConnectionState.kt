package com.darktunnel.hck.state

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
 * In-memory ring buffer of log lines shown on the Logs screen.
 * TODO: persist logs to a file if the original did so (unknown).
 */
object AppLog {
    private const val MAX_ENTRIES = 500
    private val seq = AtomicLong(0)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries

    @Volatile
    var debugEnabled: Boolean = false

    fun add(level: LogLevel, tag: String, message: String) {
        if (level == LogLevel.DEBUG && !debugEnabled) return
        val entry = LogEntry(
            id = seq.incrementAndGet(),
            timeMillis = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message
        )
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
    }

    fun clear() {
        _entries.value = emptyList()
    }
}
