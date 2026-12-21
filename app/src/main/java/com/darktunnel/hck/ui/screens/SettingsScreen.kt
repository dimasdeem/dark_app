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
    var socks5Port by remember(settings) { mutableStateOf(settings.socks5Port.toString()) }
    var customDnsEnabled by remember(settings) { mutableStateOf(settings.customDnsEnabled) }
    var dnsPrimary by remember(settings) { mutableStateOf(settings.dnsPrimary) }
    var dnsSecondary by remember(settings) { mutableStateOf(settings.dnsSecondary) }
    var mtu by remember(settings) { mutableStateOf(settings.mtu.toString()) }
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
                label = "Auto Connect",
                description = "Start the selected config when the app opens",
                checked = autoConnect,
                onChange = { autoConnect = it; saved = false; saveError = null }
            )
            SettingSwitch(
                label = "Always Reconnect",
                description = "Even if there is no connectivity (can drain your battery)",
                checked = alwaysReconnect,
                onChange = { alwaysReconnect = it; saved = false; saveError = null }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("Local SOCKS5 Port")

            OutlinedTextField(
                value = socks5Port,
                onValueChange = {
                    socks5Port = it.filter { c -> c.isDigit() }
                    saved = false
                    saveError = null
                },
                label = { Text("Local SOCKS5 Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SectionTitle("DNS")

            SettingSwitch(
                label = "Custom DNS",
                description = "Enable custom dns for pdnsd upstream",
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
            SectionTitle("MTU")

            OutlinedTextField(
                value = mtu,
                onValueChange = {
                    mtu = it.filter { c -> c.isDigit() }
                    saved = false
                    saveError = null
                },
                label = { Text("MTU") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(8.dp))

            if (saveError != null) {
                Text(saveError ?: "", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            Button(
                onClick = {
                    val newSocks = socks5Port.toIntOrNull()
                    val newMtu = mtu.toIntOrNull()
                    val error = when {
                        newSocks == null || newSocks !in 1..65535 ->
                            "Local SOCKS5 Port must be between 1 and 65535"
                        newMtu == null || newMtu !in 576..9000 ->
                            "MTU must be between 576 and 9000"
                        customDnsEnabled && dnsPrimary.isBlank() ->
                            "DNS Primary is required when Custom DNS is enabled"
                        customDnsEnabled && dnsSecondary.isBlank() ->
                            "DNS Secondary is required when Custom DNS is enabled"
                        else -> null
                    }
                    if (error != null) {
                        saveError = error
                        saved = false
                    } else {
                        viewModel.updateSettings(
                            settings.copy(
                                autoConnect = autoConnect,
                                alwaysReconnect = alwaysReconnect,
                                socks5Port = newSocks!!,
                                customDnsEnabled = customDnsEnabled,
                                dnsPrimary = dnsPrimary.trim(),
                                dnsSecondary = dnsSecondary.trim(),
                                mtu = newMtu!!
                            )
                        )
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
                Text(text = "Settings saved", color = AccentGreen, fontSize = 12.sp)
            }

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

            Spacer(Modifier.height(14.dp))
            Text(
                text = "DarkTunnel ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                color = TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = "arm64-v8a custom DeemXray core; Xray-only profiles. Runtime unproven until device test.",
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
