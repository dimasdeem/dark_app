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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.R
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
    var protocol by remember(existing) { mutableStateOf(existing?.protocol ?: TunnelProtocol.VMESS) }
    var mode by remember(existing) { mutableStateOf(existing?.mode ?: TunnelMode.VPN) }
    var serverAddress by remember(existing) { mutableStateOf(existing?.serverAddress ?: "") }
    var serverPort by remember(existing) {
        mutableStateOf((existing?.serverPort ?: protocol.defaultPort).toString())
    }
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
                TunnelProtocol.VMESS, TunnelProtocol.VLESS, TunnelProtocol.TROJAN,
                TunnelProtocol.SHADOWSOCKS -> {
                    EditorTextField("UUID", uuid) { uuid = it }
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
                    val validationError = validateInput(
                        protocol = protocol,
                        name = name,
                        host = host,
                        port = port,
                        uuid = uuid,
                        transportNetwork = transportNetwork,
                        wsPath = wsPath,
                        grpcServiceName = grpcServiceName,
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
                            uuid = uuid.trim(),
                            transportNetwork = transportNetwork,
                            tls = tls,
                            sni = sni.trim(),
                            mux = mux,
                            wsPath = wsPath.trim().ifBlank { "/" },
                            wsHeaderHost = wsHeaderHost.trim(),
                            grpcServiceName = grpcServiceName.trim(),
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
    uuid: String,
    transportNetwork: V2RayTransportNetwork,
    wsPath: String,
    grpcServiceName: String,
    customConfig: String
): String? {
    if (name.isBlank()) return "Config Name is required"
    if (protocol == TunnelProtocol.V2RAY_CUSTOM_CONFIG) {
        val trimmed = customConfig.trim()
        if (trimmed.isEmpty()) return "V2Ray JSON config is required"
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return "V2Ray JSON config syntax error: expected a valid JSON object"
        if (parsed.length() == 0) return "V2Ray JSON config must not be empty"
        val outbounds = parsed.optJSONArray("outbounds")
        if (outbounds == null || outbounds.length() == 0) {
            return "V2Ray JSON config must contain an outbounds array"
        }
        return null
    }
    if (host.isBlank()) return "Target Server is required"
    if (host.any { it.isWhitespace() }) return "Target Server must not contain spaces"
    if (port == null || port !in 1..65535) return "Port must be between 1 and 65535"

    when (protocol) {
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

    if (transportNetwork == V2RayTransportNetwork.WEBSOCKET &&
        wsPath.isNotBlank() && !wsPath.startsWith("/")
    ) {
        return "Path must start with '/', for example /ws"
    }
    if (transportNetwork == V2RayTransportNetwork.GRPC && grpcServiceName.isBlank()) {
        return "Service Name is required for gRPC transport"
    }
    return null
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
