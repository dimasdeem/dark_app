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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.R
import com.darktunnel.hck.model.DNSTT_RECORD_TYPES
import com.darktunnel.hck.model.normalizeDnsttRecordType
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
    var sshUsername by remember(existing) { mutableStateOf(existing?.sshUsername ?: "") }
    var sshPassword by remember(existing) { mutableStateOf(existing?.password ?: "") }
    var dnsttDomain by remember(existing) { mutableStateOf(existing?.dnsttDomain ?: "") }
    var dnsttResolver by remember(existing) { mutableStateOf(existing?.dnsttResolver ?: "") }
    var dnsttPubkey by remember(existing) { mutableStateOf(existing?.dnsttPubkey ?: "") }
    var dnsttRecordType by remember(existing) {
        mutableStateOf(existing?.dnsttRecordType ?: "TXT")
    }
    var dnsttEngine2 by remember(existing) {
        mutableStateOf(existing?.dnsttEngine2 ?: false)
    }
    var udpgwHost by remember(existing) {
        mutableStateOf(existing?.udpgwHost ?: "127.0.0.1")
    }
    var udpgwPort by remember(existing) {
        mutableStateOf((existing?.udpgwPort ?: 7300).toString())
    }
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
                    label = {
                        Text(
                            if (protocol == TunnelProtocol.SSH_DNSTT) "SSH Host"
                            else "Target Server"
                        )
                    },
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
                TunnelProtocol.SSH_DNSTT -> {
                    EditorTextField("SSH Username", sshUsername) { sshUsername = it }
                    EditorTextField(
                        "SSH Password",
                        sshPassword,
                        isPassword = true
                    ) { sshPassword = it }
                    EditorTextField("NS Domain", dnsttDomain) { dnsttDomain = it }
                    EditorTextField(
                        "DNS Resolver (8.8.8.8, 1.1.1.1,8.8.8.8, https:// DoH, tls:// DoT, tcp:// TCP)",
                        dnsttResolver
                    ) {
                        dnsttResolver = it
                    }
                    EditorTextField("DNSTT Pubkey (64 hex)", dnsttPubkey) { dnsttPubkey = it }
                    EditorTextField(
                        "Custom Type (AUTO, TXT, AAAA, 1FT5, TYPE28, 28)",
                        dnsttRecordType
                    ) {
                        dnsttRecordType = it
                    }
                    FieldLabel("Record Type")
                    DNSTT_RECORD_TYPES.chunked(4).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { type ->
                                FilterChip(
                                    selected = dnsttRecordType.trim()
                                        .equals(type, ignoreCase = true),
                                    onClick = { dnsttRecordType = type },
                                    label = { Text(type, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AccentBlue.copy(alpha = 0.22f),
                                        selectedLabelColor = AccentBlue,
                                        labelColor = TextSecondary
                                    )
                                )
                            }
                        }
                    }
                    RowLabeledSwitch(
                        "Engine 2 / XQ (-e2, UDP resolver only)",
                        dnsttEngine2
                    ) { dnsttEngine2 = it }
                    EditorTextField(
                        "UDPGW Host (from SSH server)",
                        udpgwHost
                    ) { udpgwHost = it }
                    OutlinedTextField(
                        value = udpgwPort,
                        onValueChange = { udpgwPort = it.filter { c -> c.isDigit() } },
                        label = { Text("UDPGW Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "SlowDNS: SSH login goes through the DNSTT tunnel " +
                            "to the SSH server the DNSTT server forwards to, so SSH " +
                            "Host/Port above are the account details from your " +
                            "provider. The DNS resolver must reach the NS domain. " +
                            "Custom Type accepts AUTO, any qtype name, a 1F label " +
                            "(1FT5, 1FT12, 1F), TYPE28, or a number 1-65535. " +
                            "Engine 2 needs a UDP resolver and an explicit type " +
                            "(not AUTO); leave it off for classic KCP servers. " +
                            "UDP and native DNS go through BadVPN UDPGW " +
                            "over an SSH channel; UDPGW Host/Port are as " +
                            "seen from the SSH server (default 127.0.0.1:7300).",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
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
                        customConfig = customConfig,
                        sshUsername = sshUsername,
                        sshPassword = sshPassword,
                        dnsttDomain = dnsttDomain,
                        dnsttResolver = dnsttResolver,
                        dnsttPubkey = dnsttPubkey,
                        dnsttRecordType = dnsttRecordType,
                        dnsttEngine2 = dnsttEngine2,
                        udpgwHost = udpgwHost,
                        udpgwPort = udpgwPort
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
                            password = if (protocol == TunnelProtocol.SSH_DNSTT) {
                                sshPassword
                            } else {
                                existing?.password ?: ""
                            },
                            sshUsername = sshUsername.trim(),
                            dnsttDomain = dnsttDomain.trim().trimEnd('.'),
                            dnsttResolver = dnsttResolver.trim(),
                            dnsttPubkey = dnsttPubkey.trim().lowercase(),
                            dnsttRecordType = normalizeDnsttRecordType(dnsttRecordType)
                                ?: dnsttRecordType.trim().uppercase(),
                            dnsttEngine2 = dnsttEngine2,
                            udpgwHost = udpgwHost.trim().ifBlank { "127.0.0.1" },
                            udpgwPort = udpgwPort.toIntOrNull() ?: 7300,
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

private fun resolverPortError(authority: String): String? {
    val port = when {
        authority.startsWith("[") -> {
            val close = authority.indexOf(']')
            if (close <= 1) return "DNS Resolver is invalid"
            val rest = authority.substring(close + 1)
            if (rest.isEmpty()) null
            else if (rest.startsWith(":")) rest.substring(1).toIntOrNull()
                ?: return "DNS Resolver port is invalid"
            else return "DNS Resolver is invalid"
        }
        authority.count { it == ':' } == 1 -> {
            if (authority.substringBefore(':').isEmpty()) {
                return "DNS Resolver is invalid"
            }
            authority.substringAfter(':').toIntOrNull()
                ?: return "DNS Resolver port is invalid"
        }
        else -> null
    }
    if (port != null && port !in 1..65535) {
        return "DNS Resolver port must be between 1 and 65535"
    }
    return null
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
    customConfig: String,
    sshUsername: String,
    sshPassword: String,
    dnsttDomain: String,
    dnsttResolver: String,
    dnsttPubkey: String,
    dnsttRecordType: String,
    dnsttEngine2: Boolean,
    udpgwHost: String = "127.0.0.1",
    udpgwPort: String = "7300"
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
    val hostLabel = if (protocol == TunnelProtocol.SSH_DNSTT) "SSH Host" else "Target Server"
    if (host.isBlank()) return "$hostLabel is required"
    if (host.any { it.isWhitespace() }) return "$hostLabel must not contain spaces"
    if (port == null || port !in 1..65535) return "Port must be between 1 and 65535"

    if (protocol == TunnelProtocol.SSH_DNSTT) {
        if (sshUsername.isBlank()) return "SSH Username is required"
        if (sshUsername.any { it.isWhitespace() }) {
            return "SSH Username must not contain spaces"
        }
        if (sshPassword.isEmpty()) return "SSH Password is required"
        val domain = dnsttDomain.trim().trimEnd('.')
        val domainRegex = Regex(
            "^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?" +
                "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$"
        )
        if (!domainRegex.matches(domain)) {
            return "NS Domain must be a valid domain, e.g. ns.example.com"
        }
        val resolver = dnsttResolver.trim()
        if (resolver.isEmpty()) return "DNS Resolver is required"
        val lowerResolver = resolver.lowercase()
        val resolverKind = when {
            lowerResolver.startsWith("https://") -> "doh"
            lowerResolver.startsWith("tls://") -> "dot"
            lowerResolver.startsWith("tcp://") -> "tcp"
            lowerResolver.startsWith("udp://") -> "udp"
            lowerResolver.contains("://") ->
                return "DNS Resolver must be an IP/host, https:// (DoH), " +
                    "tls:// (DoT), tcp:// (TCP) or udp:// (UDP)"
            else -> "udp"
        }
        if (resolverKind == "udp") {
            val udpValue = if (lowerResolver.startsWith("udp://")) {
                resolver.substring(6)
            } else {
                resolver
            }
            val parts = udpValue.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return "DNS Resolver is invalid"
            for (part in parts) {
                if (part.any { it.isWhitespace() } || part.contains('/')) {
                    return "DNS Resolver is invalid"
                }
                val portError = resolverPortError(part)
                if (portError != null) return portError
            }
        } else {
            if (resolver.any { it.isWhitespace() }) {
                return "DNS Resolver must not contain spaces"
            }
            val authority = when (resolverKind) {
                "doh" -> resolver.substring(8).substringBefore('/')
                "dot" -> resolver.substring(6)
                else -> resolver.substring(6)
            }
            if (authority.isEmpty() || authority.contains(',')) {
                return "DNS Resolver is invalid"
            }
            if (resolverKind != "doh" && authority.contains('/')) {
                return "DNS Resolver is invalid"
            }
            val portError = resolverPortError(authority)
            if (portError != null) return portError
        }
        val normalizedType = normalizeDnsttRecordType(dnsttRecordType)
            ?: return "Custom Type is invalid: use AUTO, a qtype name like " +
                "TXT/AAAA/HTTPS, a 1F label like 1FT5, TYPE28, or a number 1-65535"
        if (dnsttEngine2 && normalizedType == "AUTO") {
            return "Engine 2 / XQ needs an explicit Custom Type, not AUTO"
        }
        if (dnsttEngine2 && resolverKind != "udp") {
            return "Engine 2 / XQ needs a UDP DNS Resolver"
        }
        if (!Regex("^[0-9a-fA-F]{64}$").matches(dnsttPubkey.trim())) {
            return "DNSTT Pubkey must be 64 hex characters"
        }
        if (udpgwHost.isBlank() || udpgwHost.any { it.isWhitespace() }) {
            return "UDPGW Host is invalid"
        }
        val parsedUdpgwPort = udpgwPort.toIntOrNull()
        if (parsedUdpgwPort == null || parsedUdpgwPort !in 1..65535) {
            return "UDPGW Port must be between 1 and 65535"
        }
        return null
    }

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
        TunnelProtocol.V2RAY_CUSTOM_CONFIG, TunnelProtocol.SSH_DNSTT -> Unit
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
    isPassword: Boolean = false,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        visualTransformation = if (isPassword) {
            PasswordVisualTransformation()
        } else {
            androidx.compose.ui.text.input.VisualTransformation.None
        },
        keyboardOptions = if (isPassword) {
            KeyboardOptions(keyboardType = KeyboardType.Password)
        } else {
            KeyboardOptions.Default
        },
        modifier = Modifier.fillMaxWidth()
    )
}
