package com.darktunnel.hck.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.darktunnel.hck.model.AppSettings
import com.darktunnel.hck.model.ProfileStore
import com.darktunnel.hck.model.SettingsStore
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.ConnectionManager
import com.darktunnel.hck.state.ConnectionState
import com.darktunnel.hck.state.LogEntry
import com.darktunnel.hck.state.LogLevel
import com.darktunnel.hck.state.ProcessIpc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class TunnelViewModel(private val appRef: Application) : AndroidViewModel(appRef) {
    private val profileStore = ProfileStore(appRef)
    private val settingsStore = SettingsStore(appRef)

    private val _profiles = MutableStateFlow(profileStore.load())
    val profiles: StateFlow<List<TunnelProfile>> = _profiles

    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<AppSettings> = _settings

    val connection: StateFlow<ConnectionState> = ConnectionManager.state
    val logs: StateFlow<List<LogEntry>> = AppLog.entries

    private val ipcReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || ProcessIpc.isFromCurrentProcess(intent)) return
            when (intent.action) {
                ProcessIpc.ACTION_CONNECTION_STATE -> {
                    refreshConnectionState()
                }
                ProcessIpc.ACTION_LOG_ENTRY -> {
                    ProcessIpc.logEntryFromIntent(intent)?.let { AppLog.addFromIpc(it) }
                }
            }
        }
    }

    init {
        // Fresh UI process reads the state/logs persisted by the :native service process.
        ConnectionManager.update(ProcessIpc.readState(appRef))
        AppLog.loadFromStorage(appRef)
        val filter = IntentFilter().apply {
            addAction(ProcessIpc.ACTION_CONNECTION_STATE)
            addAction(ProcessIpc.ACTION_LOG_ENTRY)
        }
        ContextCompat.registerReceiver(
            appRef,
            ipcReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onCleared() {
        runCatching { appRef.unregisterReceiver(ipcReceiver) }
        super.onCleared()
    }

    /** Re-read persistent IPC state/logs, e.g. when the Activity resumes. */
    fun refreshFromStorage() {
        refreshConnectionState()
        AppLog.loadFromStorage(appRef)
    }

    fun refreshConnectionState() {
        ConnectionManager.update(ProcessIpc.readState(appRef))
    }

    fun upsertProfile(profile: TunnelProfile) {
        val current = _profiles.value
        val index = current.indexOfFirst { it.id == profile.id }
        val updated = if (index >= 0) {
            current.toMutableList().also { it[index] = profile }
        } else {
            current + profile
        }
        _profiles.value = updated
        profileStore.save(updated)
        AppLog.add(LogLevel.INFO, "Profiles", "Saved profile '${profile.name.ifBlank { "(unnamed)" }}'")
    }

    fun deleteProfile(id: String) {
        val target = _profiles.value.firstOrNull { it.id == id }
        val updated = _profiles.value.filterNot { it.id == id }
        _profiles.value = updated
        profileStore.save(updated)
        if (_settings.value.selectedTunnelConfigId == id) {
            val cleared = _settings.value.copy(
                selectedTunnelConfigId = "",
                tunnelConfigIdOrderList = _settings.value.tunnelConfigIdOrderList.filterNot { it == id }
            )
            _settings.value = cleared
            settingsStore.save(cleared)
        }
        if (target != null) {
            AppLog.add(LogLevel.INFO, "Profiles", "Deleted profile '${target.name.ifBlank { "(unnamed)" }}'")
        }
    }

    fun selectProfile(id: String) {
        val current = _settings.value
        if (current.selectedTunnelConfigId == id) return
        val updated = current.copy(selectedTunnelConfigId = id)
        _settings.value = updated
        settingsStore.save(updated)
    }

    /** Returns null on success, or an error message. */
    fun importProfiles(text: String): String? {
        val result = profileStore.importJson(text)
        if (result.error != null) {
            AppLog.add(LogLevel.ERROR, "Profiles", "Import failed: ${result.error}")
            return result.error
        }
        val merged = _profiles.value + result.profiles
        _profiles.value = merged
        profileStore.save(merged)
        AppLog.add(LogLevel.INFO, "Profiles", "Imported ${result.profiles.size} profile(s)")
        return null
    }

    fun exportProfiles(): String = profileStore.exportJson(_profiles.value)

    fun updateSettings(settings: AppSettings) {
        _settings.value = settings
        settingsStore.save(settings)
        AppLog.add(LogLevel.INFO, "Settings", "Settings saved")
    }

    fun clearLogs() {
        AppLog.clear()
    }
}
