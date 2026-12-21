package com.darktunnel.hck.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darktunnel.hck.R
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.state.ConnectionStatus
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.theme.AccentBlue
import com.darktunnel.hck.ui.theme.AccentGreen
import com.darktunnel.hck.ui.theme.AccentRed
import com.darktunnel.hck.ui.theme.Background
import com.darktunnel.hck.ui.theme.SurfaceDark
import com.darktunnel.hck.ui.theme.TextPrimary
import com.darktunnel.hck.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(
    viewModel: TunnelViewModel,
    onAddProfile: () -> Unit,
    onEditProfile: (TunnelProfile) -> Unit,
    onConnectClick: (TunnelProfile) -> Unit
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()

    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<TunnelProfile?>(null) }
    var exportPreview by remember { mutableStateOf<String?>(null) }
    var exportCopied by remember { mutableStateOf(true) }
    var showExportChoice by remember { mutableStateOf(false) }

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val exportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val payload = viewModel.exportProfiles()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { output ->
                            output.write(payload.toByteArray(Charsets.UTF_8))
                        } ?: error("Unable to open output file")
                    }
                }
                exportCopied = false
                if (result.isSuccess) {
                    exportPreview = "Config exported to file\n${uri.lastPathSegment ?: "document"}"
                } else {
                    exportPreview = "Config export failed: ${result.exceptionOrNull()?.message ?: "unknown error"}"
                }
            }
        }
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val read = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: error("Unable to read file")
                    }
                }
                val text = read.getOrNull()
                if (text == null) {
                    importError = "Import failed: ${read.exceptionOrNull()?.message ?: "unable to read"}"
                } else {
                    val err = viewModel.importProfiles(text)
                    if (err == null) {
                        showImportDialog = false
                        importError = null
                    } else {
                        importError = err
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_profiles),
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Background),
            actions = {
                if (settings.showEditor) {
                    IconButton(onClick = { onAddProfile() }) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.action_add_profile), tint = AccentBlue)
                    }
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    importText = ""
                    importError = null
                    showImportDialog = true
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(stringResource(R.string.action_import), color = AccentBlue)
            }
            OutlinedButton(
                onClick = { showExportChoice = true },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(stringResource(R.string.action_export), color = AccentBlue)
            }
        }

        Spacer(Modifier.height(12.dp))

        if (profiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.empty_profiles),
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(profiles, key = { it.id }) { profile ->
                    ProfileCard(
                        profile = profile,
                        isActive = connection.profileId == profile.id,
                        isConnected = connection.status == ConnectionStatus.CONNECTED ||
                            connection.status == ConnectionStatus.CONNECTING ||
                            connection.status == ConnectionStatus.RECONNECTING,
                        canEdit = settings.showEditor,
                        onConnect = { onConnectClick(profile) },
                        onEdit = { onEditProfile(profile) },
                        onDelete = { pendingDelete = profile }
                    )
                }
            }
        }
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = SurfaceDark,
            title = { Text(stringResource(R.string.action_import), color = TextPrimary) },
            text = {
                Column {
                    Text(
                        "Paste a JSON profile array, one profile object, or lines of host:port.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            importFileLauncher.launch(
                                arrayOf("application/json", "text/plain", "*/*")
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Restore from file", color = AccentBlue)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = importText,
                        onValueChange = {
                            importText = it
                            importError = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        placeholder = { Text("[{\"name\":\"my server\",\"protocol\":\"SSH\",\"serverAddress\":\"example.com\",\"serverPort\":22}]", fontSize = 11.sp) },
                        isError = importError != null
                    )
                    if (importError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(importError ?: "", color = AccentRed, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val err = viewModel.importProfiles(importText)
                    if (err == null) {
                        showImportDialog = false
                    } else {
                        importError = err
                    }
                }) { Text(stringResource(R.string.action_import), color = AccentBlue) }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            }
        )
    }

    if (showExportChoice) {
        AlertDialog(
            onDismissRequest = { showExportChoice = false },
            containerColor = SurfaceDark,
            title = { Text("Export Config", color = TextPrimary) },
            text = {
                Text(
                    "Choose how to export ${profiles.size} configured tunnel(s).",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showExportChoice = false
                    exportCopied = true
                    val payload = viewModel.exportProfiles()
                    exportPreview = payload
                    clipboard.setText(AnnotatedString(payload))
                }) { Text("Clipboard", color = AccentBlue) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showExportChoice = false
                    val stamp = SimpleDateFormat("yyyy_MM_dd_HH_mm_ss", Locale.US)
                        .format(Date())
                    exportFileLauncher.launch("darktunnel_$stamp.dark.backup")
                }) { Text("File", color = AccentBlue) }
            }
        )
    }

    if (exportPreview != null) {
        AlertDialog(
            onDismissRequest = { exportPreview = null },
            containerColor = SurfaceDark,
            title = {
                Text(
                    if (exportCopied) "Config exported to clipboard" else "Config exported",
                    color = TextPrimary
                )
            },
            text = {
                Text(
                    text = exportPreview ?: "",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
            },
            confirmButton = {
                TextButton(onClick = { exportPreview = null }) {
                    Text("Close", color = AccentBlue)
                }
            }
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SurfaceDark,
            title = { Text(stringResource(R.string.action_delete), color = TextPrimary) },
            text = {
                Text(
                    "Delete profile '${target.name.ifBlank { "(unnamed)" }}'?",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteProfile(target.id)
                    pendingDelete = null
                }) { Text(stringResource(R.string.action_delete), color = AccentRed) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel), color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ProfileCard(
    profile: TunnelProfile,
    isActive: Boolean,
    isConnected: Boolean,
    canEdit: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = canEdit) { onEdit() }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            if (isActive) AccentGreen.copy(alpha = 0.18f) else AccentBlue.copy(alpha = 0.18f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = profile.protocol.label,
                        color = if (isActive) AccentGreen else AccentBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name.ifBlank { "(unnamed)" },
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "${profile.serverAddress.ifBlank { "—" }}:${profile.serverPort} · ${profile.mode.label}",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                IconButton(onClick = onConnect) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (isConnected && isActive) R.string.action_disconnect else R.string.action_connect
                        ),
                        tint = if (isConnected && isActive) AccentRed else AccentGreen
                    )
                }
                if (canEdit) {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit), tint = AccentBlue)
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete), tint = AccentRed)
                }
            }
            if (profile.username.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "user: ${profile.username}",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }
}
