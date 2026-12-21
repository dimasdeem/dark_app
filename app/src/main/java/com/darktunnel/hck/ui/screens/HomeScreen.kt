package com.darktunnel.hck.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.R
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.state.ConnectionStatus
import com.darktunnel.hck.state.LogLevel
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.theme.AccentAmber
import com.darktunnel.hck.ui.theme.AccentBlue
import com.darktunnel.hck.ui.theme.AccentGreen
import com.darktunnel.hck.ui.theme.AccentRed
import com.darktunnel.hck.ui.theme.SurfaceDark
import com.darktunnel.hck.ui.theme.SurfaceVariantDark
import com.darktunnel.hck.ui.theme.TextPrimary
import com.darktunnel.hck.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    viewModel: TunnelViewModel,
    isConnected: Boolean,
    onConnectClick: (TunnelProfile) -> Unit,
    onOpenProfiles: () -> Unit,
    onEditProfile: (TunnelProfile) -> Unit
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    var selectedId by remember { mutableStateOf<String?>(null) }

    val selectedProfile = profiles.firstOrNull { it.id == selectedId }
        ?: profiles.firstOrNull { it.id == settings.selectedTunnelConfigId }
        ?: profiles.firstOrNull { it.id == connection.profileId }
        ?: profiles.firstOrNull()

    val statusColor = when (connection.status) {
        ConnectionStatus.DISCONNECTED -> TextSecondary
        ConnectionStatus.CONNECTING,
        ConnectionStatus.RECONNECTING,
        ConnectionStatus.DISCONNECTING -> AccentAmber
        ConnectionStatus.CONNECTED -> AccentGreen
        ConnectionStatus.ERROR -> AccentRed
    }
    val statusLabel = when (connection.status) {
        ConnectionStatus.DISCONNECTED -> stringResource(R.string.state_disconnected)
        ConnectionStatus.CONNECTING -> stringResource(R.string.state_connecting)
        ConnectionStatus.CONNECTED -> stringResource(R.string.state_connected)
        ConnectionStatus.RECONNECTING -> stringResource(R.string.state_reconnecting)
        ConnectionStatus.DISCONNECTING -> stringResource(R.string.state_disconnecting)
        ConnectionStatus.ERROR -> stringResource(R.string.state_error)
    }
    val configBanner = if (connection.status == ConnectionStatus.CONNECTED &&
        settings.configConnectedMessage.isNotBlank()
    ) {
        settings.configConnectedMessage
    } else if (settings.showConfigMessage) {
        settings.configMessage
    } else {
        ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
        )
        Text(
            text = stringResource(R.string.app_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )

        Spacer(Modifier.height(24.dp))

        // Status dial / ring
        Box(
            modifier = Modifier
                .size(190.dp)
                .clip(CircleShape)
                .background(SurfaceDark)
                .border(3.dp, statusColor.copy(alpha = 0.7f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = statusLabel,
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (connection.status == ConnectionStatus.CONNECTED && connection.connectedAt > 0L) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "since " + formatTime(connection.connectedAt),
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        // Active profile selector
        if (profiles.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenProfiles() }
            ) {
                Text(
                    text = stringResource(R.string.empty_profiles),
                    color = TextSecondary,
                    modifier = Modifier.padding(16.dp),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "TUNNEL CONFIG",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedProfile?.name?.ifBlank { "(unnamed)" } ?: "",
                                color = TextPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = selectedProfile?.let {
                                    "${it.protocol.label} · ${it.serverAddress}:${it.serverPort}"
                                } ?: "",
                                color = TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                        if (settings.showEditor) {
                            IconButton(onClick = {
                                selectedProfile?.let { onEditProfile(it) }
                            }) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = stringResource(R.string.action_edit),
                                    tint = AccentBlue
                                )
                            }
                        }
                    }

                    if (profiles.size > 1) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            profiles.forEach { p ->
                                val selected = p.id == selectedProfile?.id
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (selected) AccentBlue.copy(alpha = 0.18f) else SurfaceVariantDark
                                        )
                                        .border(
                                            1.dp,
                                            if (selected) AccentBlue else Color.Transparent,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            selectedId = p.id
                                            viewModel.selectProfile(p.id)
                                        }
                                        .padding(vertical = 8.dp, horizontal = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = p.name.ifBlank { p.protocol.label },
                                        color = if (selected) AccentBlue else TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))

        // Connect / Disconnect button
        val canConnect = selectedProfile != null || isConnected
        Button(
            onClick = { selectedProfile?.let { onConnectClick(it) } },
            enabled = canConnect,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isConnected) AccentRed else AccentBlue,
                contentColor = Color(0xFF04101F),
                disabledContainerColor = SurfaceVariantDark,
                disabledContentColor = TextSecondary
            ),
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(
                text = stringResource(
                    if (isConnected) R.string.action_disconnect else R.string.action_connect
                ),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (configBanner.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = configBanner,
                color = TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }

        if (connection.message.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = connection.message,
                color = if (connection.status == ConnectionStatus.ERROR) AccentRed else TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }

        if (isConnected) {
            Spacer(Modifier.height(16.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StatColumn("MODE", selectedProfile?.mode?.label ?: "—")
                    StatColumn("SERVER", selectedProfile?.serverAddress?.ifBlank { "—" } ?: "—")
                    StatColumn("PORT", selectedProfile?.serverPort?.toString() ?: "—")
                }
            }
        }

        if (logs.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "LOG",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    logs.take(6).forEach { entry ->
                        Text(
                            text = "[${entry.tag}] ${entry.message}",
                            color = if (entry.level == LogLevel.ERROR) AccentRed else TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = TextSecondary, fontSize = 10.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(4.dp))
        Text(text = value, color = TextPrimary, fontSize = 12.sp, maxLines = 1)
    }
}

private fun formatTime(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
