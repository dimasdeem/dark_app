package com.darktunnel.hck.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.BuildConfig
import com.darktunnel.hck.R
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.theme.AccentBlue
import com.darktunnel.hck.ui.theme.AccentGreen
import com.darktunnel.hck.ui.theme.Background
import com.darktunnel.hck.ui.theme.TextPrimary
import com.darktunnel.hck.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: TunnelViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var autoConnect by remember(settings) { mutableStateOf(settings.autoConnect) }
    var alwaysReconnect by remember(settings) { mutableStateOf(settings.alwaysReconnect) }
    var wakeLock by remember(settings) { mutableStateOf(settings.wakeLock) }
    var debug by remember(settings) { mutableStateOf(settings.debug) }
    var showConfigMessage by remember(settings) { mutableStateOf(settings.showConfigMessage) }
    var configMessage by remember(settings) { mutableStateOf(settings.configMessage) }
    var configConnectedMessage by remember(settings) { mutableStateOf(settings.configConnectedMessage) }
    var showEditor by remember(settings) { mutableStateOf(settings.showEditor) }
    var preferConfigNameInNotification by remember(settings) {
        mutableStateOf(settings.preferConfigNameInNotification)
    }
    var checkUdpConnection by remember(settings) { mutableStateOf(settings.checkUdpConnection) }
    var packageNamesBypassVpnMode by remember(settings) {
        mutableStateOf(settings.packageNamesBypassVpnMode)
    }
    var packageNamesText by remember(settings) {
        mutableStateOf(settings.packageNames.joinToString("\n"))
    }
    var sshPerformanceMode by remember(settings) { mutableStateOf(settings.sshPerformanceMode) }
    var sshCompression by remember(settings) { mutableStateOf(settings.sshCompression) }
    var mtu by remember(settings) { mutableStateOf(settings.mtu.toString()) }
    var socks5Port by remember(settings) { mutableStateOf(settings.socks5Port.toString()) }
    var httpPort by remember(settings) { mutableStateOf(settings.httpPort.toString()) }
    var udpgwPort by remember(settings) { mutableStateOf(settings.udpgwPort.toString()) }
    var injectPort by remember(settings) { mutableStateOf(settings.injectPort.toString()) }
    var bufferSend by remember(settings) { mutableStateOf(settings.injectBufferSizeSend.toString()) }
    var bufferRecv by remember(settings) { mutableStateOf(settings.injectBufferSizeRecv.toString()) }
    var allowAccessFromLan by remember(settings) { mutableStateOf(settings.allowAccessFromLan) }
    var dnsttPort by remember(settings) { mutableStateOf(settings.dnsttPort.toString()) }
    var customDnsEnabled by remember(settings) { mutableStateOf(settings.customDnsEnabled) }
    var dnsPrimary by remember(settings) { mutableStateOf(settings.dnsPrimary) }
    var dnsSecondary by remember(settings) { mutableStateOf(settings.dnsSecondary) }
    var httpPingEnabled by remember(settings) { mutableStateOf(settings.httpPingEnabled) }
    var httpPingURL by remember(settings) { mutableStateOf(settings.httpPingURL) }
    var httpPingInterval by remember(settings) { mutableStateOf(settings.httpPingInterval.toString()) }
    var httpPingTimeout by remember(settings) { mutableStateOf(settings.httpPingTimeout.toString()) }
    var httpPingTimeoutReconnect by remember(settings) {
        mutableStateOf(settings.httpPingTimeoutReconnect.toString())
    }
    var rootAutoTether by remember(settings) { mutableStateOf(settings.rootAutoTether) }
    var rootReconnectCommand by remember(settings) { mutableStateOf(settings.rootReconnectCommand) }
    var saved by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_settings),
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Background)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SectionTitle("General")

            SettingSwitch(
                label = "Auto-connect on launch",
                description = "Start the selected/last config when the app opens (rebuild convenience)",
                checked = autoConnect,
                onChange = { autoConnect = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Always Reconnect",
                description = "Even if there is no connectivity (can drain your battery)",
                checked = alwaysReconnect,
                onChange = { alwaysReconnect = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "WakeLock",
                description = "Keep cpu awake when vpn service is running",
                checked = wakeLock,
                onChange = { wakeLock = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Debug Mode",
                description = "Show log in debug mode",
                checked = debug,
                onChange = { debug = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Show Config Message",
                description = "Show locked tunnel config message",
                checked = showConfigMessage,
                onChange = { showConfigMessage = it; saved = false; saveError = null }
            )
            OutlinedTextField(
                value = configMessage,
                onValueChange = { configMessage = it; saved = false; saveError = null },
                label = { Text("Config Message") },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = configConnectedMessage,
                onValueChange = { configConnectedMessage = it; saved = false; saveError = null },
                label = { Text("Connected Message") },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )
            SettingSwitch(
                label = "Config Name In Notification",
                description = "Prefer using config name in notification title",
                checked = preferConfigNameInNotification,
                onChange = { preferConfigNameInNotification = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Show Editor",
                description = "Show tunnel config editor",
                checked = showEditor,
                onChange = { showEditor = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Check UDP Connection",
                description = "Check ssh udp connection after connected",
                checked = checkUdpConnection,
                onChange = { checkUdpConnection = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Bypass Mode",
                description = "Bypass VPN for the apps listed below",
                checked = packageNamesBypassVpnMode,
                onChange = { packageNamesBypassVpnMode = it; saved = false; saveError = null }
            )
            OutlinedTextField(
                value = packageNamesText,
                onValueChange = { packageNamesText = it; saved = false; saveError = null },
                label = { Text("Bypassed Apps (one package per line)") },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("SSH")

            SettingSwitch(
                label = "Performance Mode",
                description = "Target full traffic mode (download/speedtest); manually reconnect if traffic is not forwarded. Disabled = multi tasking mode.",
                checked = sshPerformanceMode,
                onChange = { sshPerformanceMode = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Enable Compression",
                description = "Compress ssh traffic using gzip",
                checked = sshCompression,
                onChange = { sshCompression = it; saved = false; saveError = null }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("Proxy Server")

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = socks5Port,
                    onValueChange = { socks5Port = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("SOCKS5 Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = httpPort,
                    onValueChange = { httpPort = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("HTTP Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = udpgwPort,
                    onValueChange = { udpgwPort = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("UDPGW Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = injectPort,
                    onValueChange = { injectPort = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("Inject Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = bufferSend,
                    onValueChange = { bufferSend = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("Buffer Size Send") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = bufferRecv,
                    onValueChange = { bufferRecv = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("Buffer Size Recv") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            SettingSwitch(
                label = "Allow Access From LAN",
                description = "Allow accessing http and socks5 port from lan",
                checked = allowAccessFromLan,
                onChange = { allowAccessFromLan = it; saved = false; saveError = null }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("DNSTT")

            OutlinedTextField(
                value = dnsttPort,
                onValueChange = { dnsttPort = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                label = { Text("DNSTT Local Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("DNS")

            SettingSwitch(
                label = "Custom DNS",
                description = "Enable custom dns",
                checked = customDnsEnabled,
                onChange = { customDnsEnabled = it; saved = false; saveError = null }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = dnsPrimary,
                    onValueChange = { dnsPrimary = it; saved = false; saveError = null },
                    label = { Text("DNS Primary") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = dnsSecondary,
                    onValueChange = { dnsSecondary = it; saved = false; saveError = null },
                    label = { Text("DNS Secondary") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("HTTP Ping")

            SettingSwitch(
                label = "HTTP Ping",
                description = "Enable http ping after connected",
                checked = httpPingEnabled,
                onChange = { httpPingEnabled = it; saved = false; saveError = null }
            )
            OutlinedTextField(
                value = httpPingURL,
                onValueChange = { httpPingURL = it; saved = false; saveError = null },
                label = { Text("URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = httpPingInterval,
                    onValueChange = { httpPingInterval = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("Interval (ms)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = httpPingTimeout,
                    onValueChange = { httpPingTimeout = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                    label = { Text("Timeout (ms)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = httpPingTimeoutReconnect,
                onValueChange = { httpPingTimeoutReconnect = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                label = { Text("HTTP Ping Auto Reconnect: timeout more than (ms)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("ROOT")

            SettingSwitch(
                label = "Auto Tether",
                description = "Hotspot always active, even if airplane mode enabled. DEPRECATED! Use vpn-gateway magisk module instead!",
                checked = rootAutoTether,
                onChange = { rootAutoTether = it; saved = false; saveError = null }
            )
            OutlinedTextField(
                value = rootReconnectCommand,
                onValueChange = { rootReconnectCommand = it; saved = false; saveError = null },
                label = { Text("Reconnect Command") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "ROOT options are stored for compatibility only; root/Shizuku execution is not implemented in this rebuild.",
                color = TextSecondary,
                fontSize = 11.sp
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("OTHER")

            OutlinedTextField(
                value = mtu,
                onValueChange = { mtu = it.filter { c -> c.isDigit() }; saved = false; saveError = null },
                label = { Text("MTU") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "arm64 native libpdnsd/tun2socks helpers are bundled for VPN mode; HTTP Port, UDPGW Port, DNSTT Local Port, " +
                    "Inject Port/Buffers, Performance Mode and ROOT options are persisted for compatibility (HTTP/DNSTT/root helpers are not wired yet). " +
                    "SOCKS5 Port, MTU, LAN bind, DNS, Check UDP, WakeLock, Debug, Always Reconnect and HTTP Ping are wired.",
                color = TextSecondary,
                fontSize = 11.sp
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("Community")

            Text(
                text = "Telegram Channel",
                color = AccentBlue,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/darktunnel_app"))
                            )
                        }
                    }
                    .padding(vertical = 6.dp)
            )
            Text(
                text = "Telegram Group",
                color = AccentBlue,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/darktunnel_app_group"))
                            )
                        }
                    }
                    .padding(vertical = 6.dp)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("About")

            Text(
                text = "DarkTunnel 1.0.26 clean-room rebuild. Static-evidence credits from the original app: " +
                    "DarkTunnel (Akbar Rifai Sulaeman), BadVPN (Ambroz Bizjak), Pdnsd (Thomas Moestl).",
                color = TextSecondary,
                fontSize = 11.sp
            )

            Spacer(Modifier.height(8.dp))

            if (saveError != null) {
                Text(saveError ?: "", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            Button(
                onClick = {
                    val newMtu = mtu.toIntOrNull()
                    val newSocks = socks5Port.toIntOrNull()
                    val newHttp = httpPort.toIntOrNull()
                    val newUdpgw = udpgwPort.toIntOrNull()
                    val newInjectPort = injectPort.toIntOrNull()
                    val newSend = bufferSend.toIntOrNull()
                    val newRecv = bufferRecv.toIntOrNull()
                    val newDnstt = dnsttPort.toIntOrNull()
                    val newInterval = httpPingInterval.toLongOrNull()
                    val newTimeout = httpPingTimeout.toIntOrNull()
                    val newReconnect = httpPingTimeoutReconnect.toIntOrNull()
                    val packages = packageNamesText.lines()
                        .flatMap { it.split(',', ';') }
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                    val error = when {
                        newMtu == null || newMtu !in 576..9000 ->
                            "MTU must be between 576 and 9000"
                        newSocks == null || newSocks !in 1..65535 ->
                            "SOCKS5 Port must be between 1 and 65535"
                        newHttp == null || newHttp !in 1..65535 ->
                            "HTTP Port must be between 1 and 65535"
                        newUdpgw == null || newUdpgw !in 1..65535 ->
                            "UDPGW Port must be between 1 and 65535"
                        newInjectPort == null || newInjectPort !in 1..65535 ->
                            "Inject Port must be between 1 and 65535"
                        newSend == null || newSend !in 1024..1048576 ->
                            "Buffer Size Send must be between 1024 and 1048576"
                        newRecv == null || newRecv !in 1024..1048576 ->
                            "Buffer Size Recv must be between 1024 and 1048576"
                        newDnstt == null || newDnstt !in 1..65535 ->
                            "DNSTT Local Port must be between 1 and 65535"
                        customDnsEnabled && dnsPrimary.isBlank() ->
                            "DNS Primary is required when Custom DNS is enabled"
                        customDnsEnabled && dnsSecondary.isBlank() ->
                            "DNS Secondary is required when Custom DNS is enabled"
                        httpPingEnabled && !httpPingURL.trim().startsWith("http://") &&
                            !httpPingURL.trim().startsWith("https://") ->
                            "HTTP Ping URL must start with http:// or https://"
                        httpPingEnabled && (newInterval == null || newInterval < 1000L) ->
                            "HTTP Ping Interval must be at least 1000 ms"
                        httpPingEnabled && (newTimeout == null || newTimeout !in 1000..120000) ->
                            "HTTP Ping Timeout must be between 1000 and 120000 ms"
                        httpPingEnabled && (newReconnect == null || newReconnect !in 1000..600000) ->
                            "HTTP Ping Auto Reconnect timeout must be between 1000 and 600000 ms"
                        packageNamesBypassVpnMode && packages.isEmpty() ->
                            "Bypassed Apps must contain at least one package when Bypass Mode is enabled"
                        else -> null
                    }
                    if (error != null) {
                        saveError = error
                        saved = false
                    } else {
                        val newSettings = settings.copy(
                            autoConnect = autoConnect,
                            alwaysReconnect = alwaysReconnect,
                            wakeLock = wakeLock,
                            debug = debug,
                            showConfigMessage = showConfigMessage,
                            configMessage = configMessage,
                            configConnectedMessage = configConnectedMessage,
                            showEditor = showEditor,
                            preferConfigNameInNotification = preferConfigNameInNotification,
                            checkUdpConnection = checkUdpConnection,
                            packageNamesBypassVpnMode = packageNamesBypassVpnMode,
                            packageNames = packages,
                            sshPerformanceMode = sshPerformanceMode,
                            sshCompression = sshCompression,
                            mtu = newMtu!!,
                            socks5Port = newSocks!!,
                            httpPort = newHttp!!,
                            udpgwPort = newUdpgw!!,
                            injectPort = newInjectPort!!,
                            injectBufferSizeSend = newSend!!,
                            injectBufferSizeRecv = newRecv!!,
                            dnsttPort = newDnstt!!,
                            customDnsEnabled = customDnsEnabled,
                            dnsPrimary = dnsPrimary.trim(),
                            dnsSecondary = dnsSecondary.trim(),
                            httpPingEnabled = httpPingEnabled,
                            httpPingURL = httpPingURL.trim(),
                            httpPingInterval = newInterval!!,
                            httpPingTimeout = newTimeout!!,
                            httpPingTimeoutReconnect = newReconnect!!,
                            rootAutoTether = rootAutoTether,
                            rootReconnectCommand = rootReconnectCommand.trim(),
                            allowAccessFromLan = allowAccessFromLan
                        )
                        viewModel.updateSettings(newSettings)
                        saveError = null
                        saved = true
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold)
            }

            if (saved) {
                Text(
                    text = "Settings saved",
                    color = AccentGreen,
                    fontSize = 12.sp
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "DarkTunnel ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                color = TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = "arm64 rebuild. SSH proxy mode is real; VPN mode uses bundled target libpdnsd/libtun2socks helpers (runtime unproven). Other protocol cores remain honest stubs. See README.",
                color = TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun SettingSwitch(
    label: String,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, color = TextPrimary, fontSize = 15.sp)
            Text(text = description, color = TextSecondary, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
