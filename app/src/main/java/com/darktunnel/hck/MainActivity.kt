package com.darktunnel.hck

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.ConnectionStatus
import com.darktunnel.hck.state.LogLevel
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.navigation.AppNavHost
import com.darktunnel.hck.ui.theme.TunnelKitTheme
import com.darktunnel.hck.vpn.TunnelVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: TunnelViewModel by viewModels()

    // Result of the system VPN consent dialog.
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pending = pendingProfile
        pendingProfile = null
        if (result.resultCode == RESULT_OK && pending != null) {
            AppLog.add(LogLevel.INFO, "Main", "VPN permission granted")
            startVpnService(pending)
        } else {
            AppLog.add(LogLevel.WARN, "Main", getString(R.string.vpn_permission_required))
        }
    }

    // Notification permission on Android 13+ (optional for the foreground service).
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        AppLog.add(LogLevel.DEBUG, "Main", "Notification permission granted=$granted")
    }

    private var pendingProfile: TunnelProfile? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handleViewIntent(intent)

        setContent {
            TunnelKitTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val status by viewModel.connection.collectAsStateWithLifecycle()
                    AppNavHost(
                        viewModel = viewModel,
                        onToggleConnection = { profile -> toggleConnection(profile) },
                        isConnected = status.status == ConnectionStatus.CONNECTED ||
                            status.status == ConnectionStatus.CONNECTING ||
                            status.status == ConnectionStatus.RECONNECTING
                    )
                }
            }
        }

        if (savedInstanceState == null) {
            window.decorView.post { maybeAutoConnect() }
        }

        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    viewModel.refreshConnectionState()
                    delay(1500L)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshFromStorage()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun maybeAutoConnect() {
        val settings = viewModel.settings.value
        if (!settings.autoConnect) return
        if (viewModel.connection.value.status != ConnectionStatus.DISCONNECTED) return
        val profiles = viewModel.profiles.value
        if (profiles.isEmpty()) return
        val selected = profiles.firstOrNull { it.id == settings.selectedTunnelConfigId }
            ?: profiles.first()
        toggleConnection(selected)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        lifecycleScope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: error("Unable to read file")
                }
            }
            val text = read.getOrNull()
            if (text == null) {
                val message = "Config import from file failed: ${read.exceptionOrNull()?.message ?: "unable to read"}"
                AppLog.add(LogLevel.ERROR, "Import", message)
                return@launch
            }
            val error = viewModel.importProfiles(text)
            if (error == null) {
                AppLog.add(LogLevel.INFO, "Import", "Imported profiles from ${uri.lastPathSegment ?: "file"}")
            } else {
                AppLog.add(LogLevel.ERROR, "Import", "Import failed: $error")
            }
        }
    }

    private fun toggleConnection(profile: TunnelProfile) {
        val status = viewModel.connection.value.status
        if (status == ConnectionStatus.CONNECTED ||
            status == ConnectionStatus.CONNECTING ||
            status == ConnectionStatus.RECONNECTING ||
            status == ConnectionStatus.DISCONNECTING
        ) {
            stopVpnService()
            return
        }
        if (profile.protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
            if (profile.customConfig.isBlank()) {
                AppLog.add(LogLevel.ERROR, "Main", "Cannot connect: V2Ray custom config is empty")
                return
            }
        } else if (profile.serverAddress.isBlank()) {
            AppLog.add(LogLevel.ERROR, "Main", "Cannot connect: server address is empty")
            return
        }
        viewModel.selectProfile(profile.id)
        val consent = VpnService.prepare(this)
        if (consent != null) {
            pendingProfile = profile
            vpnPermissionLauncher.launch(consent)
        } else {
            startVpnService(profile)
        }
    }

    private fun startVpnService(profile: TunnelProfile) {
        val intent = Intent(this, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_CONNECT
            putExtra(TunnelVpnService.EXTRA_PROFILE, profile.toJson().toString())
        }
        try {
            startForegroundService(intent)
        } catch (t: Throwable) {
            AppLog.add(LogLevel.ERROR, "Main", "Could not start VPN service: ${t.message}")
        }
    }

    private fun stopVpnService() {
        val intent = Intent(this, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_DISCONNECT
        }
        try {
            startService(intent)
        } catch (t: Throwable) {
            AppLog.add(LogLevel.ERROR, "Main", "Could not stop VPN service: ${t.message}")
        }
    }
}
