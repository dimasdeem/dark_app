package com.darktunnel.hck.ui.screens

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.R
import com.darktunnel.hck.model.InjectMode
import com.darktunnel.hck.model.TunnelMode
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.model.TunnelProtocol
import com.darktunnel.hck.model.V2RayTransportNetwork
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.theme.AccentBlue
import com.darktunnel.hck.ui.theme.Background
import com.darktunnel.hck.ui.theme.TextPrimary
import com.darktunnel.hck.ui.theme.TextSecondary
import org.json.JSONObject
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorScreen(
    viewModel: TunnelViewModel,
    profileId: String,
    onDone: () -> Unit
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val existing = remember(profileId, profiles) {
        profiles.firstOrNull { it.id == profileId }
    }
    val newId = remember { UUID.randomUUID().toString() }
    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var protocol by remember(existing) { mutableStateOf(existing?.protocol ?: TunnelProtocol.SSH) }
    var mode by remember(existing) { mutableStateOf(existing?.mode ?: TunnelMode.VPN) }
    var serverAddress by remember(existing) { mutableStateOf(existing?.serverAddress ?: "") }
    var serverPort by remember(existing) {
        mutableStateOf((existing?.serverPort ?: protocol.defaultPort).toString())
    }
    var username by remember(existing) { mutableStateOf(existing?.username ?: "") }
    var password by remember(existing) { mutableStateOf(existing?.password ?: "") }
    var showPassword by remember { mutableStateOf(false) }
    var uuid by remember(existing) { mutableStateOf(existing?.uuid ?: "") }
    var transportNetwork by remember(existing) {
        mutableStateOf(existing?.transportNetwork ?: V2RayTransportNetwork.TCP)
    }
    var tls by remember(existing) { mutableStateOf(existing?.tls ?: false) }
    var sni by remember(existing) { mutableStateOf(existing?.sni ?: "") }
    var mux by remember(existing) { mutableStateOf(existing?.mux ?: false) }
    var wsPath by remember(existing) { mutableStateOf(existing?.wsPath ?: "/") }
    var wsHeaderHost by remember(existing) { mutableStateOf(existing?.wsHeaderHost ?: "") }
    var grpcServiceName by remember(existing) { mutableStateOf(existing?.grpcServiceName ?: "") }
    var injectEnabled by remember(existing) { mutableStateOf(existing?.injectEnabled ?: false) }
    var injectMode by remember(existing) {
        mutableStateOf(existing?.injectMode ?: InjectMode.DISABLE)
    }
    var injectSni by remember(existing) { mutableStateOf(existing?.injectSni ?: "") }
    var payload by remember(existing) { mutableStateOf(existing?.payload ?: "") }
    var payloadEnhanced by remember(existing) {
        mutableStateOf(existing?.payloadEnhanced ?: false)
    }
    var proxyHost by remember(existing) { mutableStateOf(existing?.proxyHost ?: "") }
    var proxyPort by remember(existing) {
        mutableStateOf((existing?.proxyPort ?: 8080).toString())
    }
    var dnsttServerName by remember(existing) { mutableStateOf(existing?.dnsttServerName ?: "") }
    var dnsttPublicKey by remember(existing) { mutableStateOf(existing?.dnsttPublicKey ?: "") }
    var dnsttUdpDnsHost by remember(existing) { mutableStateOf(existing?.dnsttUdpDnsHost ?: "") }
    var dnsttUdpDnsPort by remember(existing) {
        mutableStateOf((existing?.dnsttUdpDnsPort ?: 53).toString())
    }
    var customConfig by remember(existing) { mutableStateOf(existing?.customConfig ?: "") }
    var error by remember { mutableStateOf<String?>(null) }

    val isCustomConfig = protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG

    Scaffold(
        containerColor = Background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (existing == null) stringResource(R.string.action_add_profile)
                        else stringResource(R.string.action_edit),
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FieldLabel("Tunnel Type")
            TunnelProtocol.entries.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { p ->
                        FilterChip(
                            selected = protocol == p,
                            onClick = {
                                val oldDefault = protocol.defaultPort.toString()
                                protocol = p
                                if (serverPort.isBlank() || serverPort == oldDefault) {
                                    serverPort = p.defaultPort.toString()
                                }
                            },
                            label = { Text(p.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentBlue.copy(alpha = 0.22f),
                                selectedLabelColor = AccentBlue,
                                labelColor = TextSecondary
                            )
                        )
                    }
                }
            }

            FieldLabel("Mode")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TunnelMode.entries.forEach { m ->
                    FilterChip(
                        selected = mode == m,
                        onClick = { mode = m },
                        label = { Text(m.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentBlue.copy(alpha = 0.22f),
                            selectedLabelColor = AccentBlue,
                            labelColor = TextSecondary
                        )
                    )
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Config Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (!isCustomConfig) {
                OutlinedTextField(
                    value = serverAddress,
                    onValueChange = { serverAddress = it },
                    label = { Text("Target Server") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = serverPort,
                    onValueChange = { serverPort = it.filter { c -> c.isDigit() } },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            when (protocol) {
                TunnelProtocol.SSH -> {
                    EditorTextField("Username", username) { username = it }
                    PasswordField(password, showPassword, { password = it }) { showPassword = it }
                    InjectSection(
                        injectEnabled = injectEnabled,
                        onInjectEnabledChange = { injectEnabled = it },
                        injectMode = injectMode,
                        onInjectModeChange = { injectMode = it },
                        injectSni = injectSni,
                        onInjectSniChange = { injectSni = it },
                        proxyHost = proxyHost,
                        onProxyHostChange = { proxyHost = it },
                        proxyPort = proxyPort,
                        onProxyPortChange = { proxyPort = it.filter { c -> c.isDigit() } },
                        payload = payload,
                        onPayloadChange = { payload = it },
                        payloadEnhanced = payloadEnhanced,
                        onPayloadEnhancedChange = { payloadEnhanced = it },
                        dnsttServerName = dnsttServerName,
                        onDnsttServerNameChange = { dnsttServerName = it },
                        dnsttPublicKey = dnsttPublicKey,
                        onDnsttPublicKeyChange = { dnsttPublicKey = it },
                        dnsttUdpDnsHost = dnsttUdpDnsHost,
                        onDnsttUdpDnsHostChange = { dnsttUdpDnsHost = it },
                        dnsttUdpDnsPort = dnsttUdpDnsPort,
                        onDnsttUdpDnsPortChange = { dnsttUdpDnsPort = it.filter { c -> c.isDigit() } }
                    )
                }
                TunnelProtocol.SSH_DNSTT -> {
                    EditorTextField("Account", username) { username = it }
                    PasswordField(password, showPassword, { password = it }) { showPassword = it }
                    EditorTextField("UDP DNS", dnsttUdpDnsHost) { dnsttUdpDnsHost = it }
                    EditorTextField("UDP DNS Port", dnsttUdpDnsPort) {
                        dnsttUdpDnsPort = it.filter { c -> c.isDigit() }
                    }
                    EditorTextField("Server Name", dnsttServerName) { dnsttServerName = it }
                    EditorTextField("Public Key", dnsttPublicKey) { dnsttPublicKey = it }
                }
                TunnelProtocol.OPENVPN -> {
                    EditorTextField("Username (optional)", username) { username = it }
                    PasswordField(password, showPassword, { password = it }) { showPassword = it }
                }
                TunnelProtocol.VMESS, TunnelProtocol.VLESS, TunnelProtocol.TROJAN,
                TunnelProtocol.SHADOWSOCKS -> {
                    val credentialLabel = "UUID"
                    EditorTextField(credentialLabel, uuid) { uuid = it }
                    FieldLabel("Transport Network")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        V2RayTransportNetwork.entries.forEach { network ->
                            FilterChip(
                                selected = transportNetwork == network,
                                onClick = { transportNetwork = network },
                                label = { Text(network.label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AccentBlue.copy(alpha = 0.22f),
                                    selectedLabelColor = AccentBlue,
                                    labelColor = TextSecondary
                                )
                            )
                        }
                    }
                    RowLabeledSwitch("TLS enabled", tls) { tls = it }
                    EditorTextField("Server Name Indication", sni) { sni = it }
                    RowLabeledSwitch("Mux", mux) { mux = it }
                    if (transportNetwork == V2RayTransportNetwork.WEBSOCKET) {
                        EditorTextField("Path", wsPath) { wsPath = it }
                        EditorTextField("Header Host", wsHeaderHost) { wsHeaderHost = it }
                    }
                    if (transportNetwork == V2RayTransportNetwork.GRPC) {
                        EditorTextField("Service Name", grpcServiceName) { grpcServiceName = it }
                    }
                    if (protocol == TunnelProtocol.SHADOWSOCKS) {
                        Text(
                            "Shadowsocks method: 2022-blake3-aes-128-gcm (fixed by the original config template; not editable)",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    InjectSection(
                        injectEnabled = injectEnabled,
                        onInjectEnabledChange = { injectEnabled = it },
                        injectMode = injectMode,
                        onInjectModeChange = { injectMode = it },
                        injectSni = injectSni,
                        onInjectSniChange = { injectSni = it },
                        proxyHost = proxyHost,
                        onProxyHostChange = { proxyHost = it },
                        proxyPort = proxyPort,
                        onProxyPortChange = { proxyPort = it.filter { c -> c.isDigit() } },
                        payload = payload,
                        onPayloadChange = { payload = it },
                        payloadEnhanced = payloadEnhanced,
                        onPayloadEnhancedChange = { payloadEnhanced = it },
                        dnsttServerName = dnsttServerName,
                        onDnsttServerNameChange = { dnsttServerName = it },
                        dnsttPublicKey = dnsttPublicKey,
                        onDnsttPublicKeyChange = { dnsttPublicKey = it },
                        dnsttUdpDnsHost = dnsttUdpDnsHost,
                        onDnsttUdpDnsHostChange = { dnsttUdpDnsHost = it },
                        dnsttUdpDnsPort = dnsttUdpDnsPort,
                        onDnsttUdpDnsPortChange = { dnsttUdpDnsPort = it.filter { c -> c.isDigit() } }
                    )
                }
                TunnelProtocol.V2RAY_CUSTOM_CONFIG -> {
                    EditorTextField(
                        "V2Ray JSON config",
                        customConfig,
                        singleLine = false
                    ) { customConfig = it }
                }
            }

            if (error != null) {
                Text(error ?: "", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    val host = serverAddress.trim()
                    val port = serverPort.toIntOrNull()
                    val pPort = proxyPort.toIntOrNull()
                    val dPort = dnsttUdpDnsPort.toIntOrNull()
                    val validationError = validateInput(
                        protocol = protocol,
                        name = name,
                        host = host,
                        port = port,
                        username = username,
                        password = password,
                        uuid = uuid,
                        transportNetwork = transportNetwork,
                        wsPath = wsPath,
                        grpcServiceName = grpcServiceName,
                        injectEnabled = injectEnabled,
                        injectMode = injectMode,
                        injectSni = injectSni,
                        proxyHost = proxyHost,
                        proxyPort = pPort,
                        dnsttServerName = dnsttServerName,
                        dnsttPublicKey = dnsttPublicKey,
                        dnsttUdpDnsHost = dnsttUdpDnsHost,
                        dnsttUdpDnsPort = dPort,
                        customConfig = customConfig
                    )
                    if (validationError != null) {
                        error = validationError
                    } else {
                        val updated = (existing ?: TunnelProfile(id = newId)).copy(
                            name = name.trim(),
                            protocol = protocol,
                            mode = mode,
                            serverAddress = host,
                            serverPort = port ?: protocol.defaultPort,
                            username = username.trim(),
                            password = password,
                            uuid = uuid.trim(),
                            transportNetwork = transportNetwork,
                            tls = tls,
                            sni = sni.trim(),
                            mux = mux,
                            wsPath = wsPath.trim().ifBlank { "/" },
                            wsHeaderHost = wsHeaderHost.trim(),
                            grpcServiceName = grpcServiceName.trim(),
                            injectEnabled = injectEnabled,
                            injectMode = if (injectEnabled) injectMode else InjectMode.DISABLE,
                            injectSni = injectSni.trim(),
                            payload = payload,
                            payloadEnhanced = payloadEnhanced,
                            proxyHost = proxyHost.trim(),
                            proxyPort = pPort ?: 8080,
                            dnsttServerName = dnsttServerName.trim(),
                            dnsttPublicKey = dnsttPublicKey.trim(),
                            dnsttUdpDnsHost = dnsttUdpDnsHost.trim(),
                            dnsttUdpDnsPort = dPort ?: 53,
                            customConfig = if (protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
                                customConfig.trim()
                            } else {
                                existing?.customConfig ?: customConfig.trim()
                            },
                            encryptedLockedConfig = existing?.encryptedLockedConfig ?: ""
                        )
                        viewModel.upsertProfile(updated)
                        onDone()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccentBlue,
                    contentColor = Color(0xFF04101F)
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text(stringResource(R.string.action_save), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun validateInput(
    protocol: TunnelProtocol,
    name: String,
    host: String,
    port: Int?,
    username: String,
    password: String,
    uuid: String,
    transportNetwork: V2RayTransportNetwork,
    wsPath: String,
    grpcServiceName: String,
    injectEnabled: Boolean,
    injectMode: InjectMode,
    injectSni: String,
    proxyHost: String,
    proxyPort: Int?,
    dnsttServerName: String,
    dnsttPublicKey: String,
    dnsttUdpDnsHost: String,
    dnsttUdpDnsPort: Int?,
    customConfig: String
): String? {
    if (name.isBlank()) return "Config Name is required"
    if (protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
        val trimmed = customConfig.trim()
        if (trimmed.isEmpty()) return "V2Ray JSON config is required"
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return "V2Ray JSON config must be a valid JSON object"
        if (parsed.length() == 0) return "V2Ray JSON config must not be empty"
        return null
    }
    if (host.isBlank()) return "Target Server is required"
    if (host.any { it.isWhitespace() }) return "Target Server must not contain spaces"
    if (port == null || port !in 1..65535) return "Port must be between 1 and 65535"

    when (protocol) {
        TunnelProtocol.SSH -> {
            if (username.isBlank()) return "SSH username is required"
            if (password.isEmpty()) return "SSH password is required"
        }
        TunnelProtocol.SSH_DNSTT -> {
            if (username.isBlank()) return "SSH account/username is required"
            if (password.isEmpty()) return "SSH password is required"
            if (dnsttUdpDnsHost.isBlank()) return "UDP DNS host is required for SSH Through DNSTT"
            if (dnsttUdpDnsPort == null || dnsttUdpDnsPort !in 1..65535) {
                return "UDP DNS port must be between 1 and 65535"
            }
            if (dnsttServerName.isBlank()) return "Server Name is required for SSH Through DNSTT"
            if (dnsttPublicKey.isBlank()) return "Public Key is required for SSH Through DNSTT"
        }
        TunnelProtocol.OPENVPN -> {
            // OpenVPN host/port validated above; username/password are optional.
        }
        TunnelProtocol.VMESS, TunnelProtocol.VLESS -> {
            val raw = uuid.trim()
            if (raw.isEmpty()) return "UUID is required for ${protocol.label}"
            if (runCatching { UUID.fromString(raw) }.isFailure) {
                return "UUID must be a valid UUID (xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx)"
            }
        }
        TunnelProtocol.TROJAN, TunnelProtocol.SHADOWSOCKS -> {
            if (uuid.isBlank()) return "UUID/credential is required for ${protocol.label}"
        }
        TunnelProtocol.V2RAY_CUSTOM_CONFIG -> Unit
    }

    if (protocol in setOf(
            TunnelProtocol.VMESS,
            TunnelProtocol.VLESS,
            TunnelProtocol.TROJAN,
            TunnelProtocol.SHADOWSOCKS
        )
    ) {
        if (transportNetwork == V2RayTransportNetwork.WEBSOCKET &&
            wsPath.isNotBlank() && !wsPath.startsWith("/")
        ) {
            return "Path must start with '/', for example /ws"
        }
        if (transportNetwork == V2RayTransportNetwork.GRPC && grpcServiceName.isBlank()) {
            return "Service Name is required for gRPC transport"
        }
    }

    if (injectEnabled) {
        val needsProxy = injectMode == InjectMode.PROXY ||
            injectMode == InjectMode.PROXY_WITH_SNI
        if (needsProxy) {
            if (proxyHost.isBlank()) return "Proxy Host is required for ${injectMode.label}"
            if (proxyPort == null || proxyPort !in 1..65535) {
                return "Proxy Port must be between 1 and 65535"
            }
        }
        if (injectMode == InjectMode.DIRECT_WITH_SNI && injectSni.isBlank()) {
            return "Server Name Indication is required for Direct with SNI"
        }
        if (injectMode == InjectMode.DNSTT) {
            if (dnsttUdpDnsHost.isBlank()) return "UDP DNS host is required for DNSTT inject mode"
            if (dnsttUdpDnsPort == null || dnsttUdpDnsPort !in 1..65535) {
                return "UDP DNS port must be between 1 and 65535"
            }
            if (dnsttServerName.isBlank()) return "Server Name is required for DNSTT inject mode"
            if (dnsttPublicKey.isBlank()) return "Public Key is required for DNSTT inject mode"
        }
    }
    return null
}

@Composable
private fun InjectSection(
    injectEnabled: Boolean,
    onInjectEnabledChange: (Boolean) -> Unit,
    injectMode: InjectMode,
    onInjectModeChange: (InjectMode) -> Unit,
    injectSni: String,
    onInjectSniChange: (String) -> Unit,
    proxyHost: String,
    onProxyHostChange: (String) -> Unit,
    proxyPort: String,
    onProxyPortChange: (String) -> Unit,
    payload: String,
    onPayloadChange: (String) -> Unit,
    payloadEnhanced: Boolean,
    onPayloadEnhancedChange: (Boolean) -> Unit,
    dnsttServerName: String,
    onDnsttServerNameChange: (String) -> Unit,
    dnsttPublicKey: String,
    onDnsttPublicKeyChange: (String) -> Unit,
    dnsttUdpDnsHost: String,
    onDnsttUdpDnsHostChange: (String) -> Unit,
    dnsttUdpDnsPort: String,
    onDnsttUdpDnsPortChange: (String) -> Unit
) {
    FieldLabel("Inject Config")
    RowLabeledSwitch("Enable", injectEnabled, onInjectEnabledChange)
    if (!injectEnabled) return
    InjectMode.entries.chunked(2).forEach { rowItems ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            rowItems.forEach { mode ->
                FilterChip(
                    selected = injectMode == mode,
                    onClick = { onInjectModeChange(mode) },
                    label = { Text(mode.label, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentBlue.copy(alpha = 0.22f),
                        selectedLabelColor = AccentBlue,
                        labelColor = TextSecondary
                    )
                )
            }
        }
    }
    if (injectMode == InjectMode.DIRECT_WITH_SNI ||
        injectMode == InjectMode.PROXY_WITH_SNI
    ) {
        EditorTextField("Server Name Indication", injectSni, onChange = onInjectSniChange)
    }
    if (injectMode == InjectMode.PROXY || injectMode == InjectMode.PROXY_WITH_SNI) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = proxyHost,
                onValueChange = onProxyHostChange,
                label = { Text("Proxy") },
                singleLine = true,
                modifier = Modifier.weight(2f)
            )
            OutlinedTextField(
                value = proxyPort,
                onValueChange = onProxyPortChange,
                label = { Text("Proxy Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }
    }
    if (injectMode == InjectMode.DNSTT) {
        EditorTextField("UDP DNS", dnsttUdpDnsHost, onChange = onDnsttUdpDnsHostChange)
        EditorTextField("UDP DNS Port", dnsttUdpDnsPort, onChange = onDnsttUdpDnsPortChange)
        EditorTextField("Server Name", dnsttServerName, onChange = onDnsttServerNameChange)
        EditorTextField("Public Key", dnsttPublicKey, onChange = onDnsttPublicKeyChange)
    }
    EditorTextField("Payload", payload, singleLine = false, onChange = onPayloadChange)
    RowLabeledSwitch("Enhanced", payloadEnhanced, onPayloadEnhancedChange)
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun RowLabeledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Text(text = label, color = TextPrimary, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun EditorTextField(
    label: String,
    value: String,
    singleLine: Boolean = true,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun PasswordField(
    value: String,
    show: Boolean,
    onChange: (String) -> Unit,
    onToggleShow: (Boolean) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("Password") },
        singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth()
    )
    RowLabeledSwitch("Show password", show, onToggleShow)
}
