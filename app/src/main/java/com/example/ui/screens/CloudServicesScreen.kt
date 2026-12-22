package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.cloud.AuthHealthStatus
import com.example.cloud.CloudProviderType
import com.example.cloud.CloudServerProfile
import com.example.cloud.ConnectionHealthStatus
import com.example.cloud.OneSshCloudReference
import com.example.ui.components.ProfileMetaRow
import com.example.ui.components.TunnelCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalTunnelColors
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusReconnecting
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudServicesScreen(
    servers: List<CloudServerProfile>,
    deviceId: String,
    isBusy: Boolean,
    onSelectServer: (String) -> Unit,
    onSaveServer: (CloudServerProfile) -> Unit,
    onRemoveServer: (String) -> Unit,
    onTestConnection: (String?) -> Unit,
    onRefreshServer: (String?) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCopyDeviceId: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val active = servers.firstOrNull { it.isActive } ?: servers.firstOrNull()
    var editingId by remember(active?.id) { mutableStateOf(active?.id ?: UUID.randomUUID().toString()) }
    var nameInput by remember(active?.id) { mutableStateOf(active?.name ?: "MyTunnel Cloud") }
    var urlInput by remember(active?.id) { mutableStateOf(active?.url ?: "") }
    var providerType by remember(active?.id) { mutableStateOf(active?.providerType ?: CloudProviderType.MYTUNNEL) }
    var tokenInput by remember(active?.id) { mutableStateOf(active?.bearerToken ?: "") }
    var allowDevHttp by remember(active?.id) { mutableStateOf(active?.allowInsecureDevHttp ?: false) }
    var isLocked by remember(active?.id) { mutableStateOf(active?.isLocked ?: false) }
    var confirmClearLocked by remember { mutableStateOf<CloudServerProfile?>(null) }

    fun loadNewBlankDraft() {
        editingId = UUID.randomUUID().toString()
        nameInput = "MyTunnel Server ${servers.size + 1}"
        urlInput = ""
        providerType = CloudProviderType.MYTUNNEL
        tokenInput = ""
        allowDevHttp = false
        isLocked = false
    }

    fun populateDraft(srv: CloudServerProfile) {
        editingId = srv.id
        nameInput = srv.name
        urlInput = srv.url
        providerType = srv.providerType
        tokenInput = srv.bearerToken
        allowDevHttp = srv.allowInsecureDevHttp
        isLocked = srv.isLocked
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cloud Services") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("cloud_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenDiagnostics, modifier = Modifier.testTag("open_cloud_diag_button")) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = "Cloud diagnostics"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // App Installation Device Identifier (Section 19.6)
                TunnelCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "APP DEVICE ID",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = onCopyDeviceId) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Copy device ID",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = deviceId,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "App-generated installation ID used only for MyTunnel device restrictions. Hardware serials and third-party HWIDs are never collected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Multi-Server List & Active Status (Section 19.2)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CONFIGURED SERVERS (${servers.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilledTonalButton(onClick = { loadNewBlankDraft() }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add server")
                    }
                }

                if (servers.isEmpty()) {
                    TunnelCard {
                        Text(
                            text = "No cloud server configured yet. Add your own HTTPS MyTunnel backend URL below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    servers.forEach { srv ->
                        val statusColor = when (srv.connectionStatus) {
                            ConnectionHealthStatus.REACHABLE -> StatusConnected
                            ConnectionHealthStatus.UNREACHABLE -> StatusError
                            ConnectionHealthStatus.DISABLED -> StatusReconnecting
                            ConnectionHealthStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                if (srv.isActive) 1.5.dp else 1.dp,
                                if (srv.isActive) MaterialTheme.colorScheme.primary else LocalTunnelColors.current.border
                            ),
                            onClick = {
                                onSelectServer(srv.id)
                                populateDraft(srv)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = srv.isActive,
                                        onClick = {
                                            onSelectServer(srv.id)
                                            populateDraft(srv)
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = srv.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (srv.isLocked) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Icon(
                                                    imageVector = Icons.Filled.Lock,
                                                    contentDescription = "Locked",
                                                    modifier = Modifier.size(14.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        Text(
                                            text = srv.url.ifBlank { "URL not set" },
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { confirmClearLocked = srv },
                                        modifier = Modifier.testTag("delete_cloud_server_${srv.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = "Delete cloud server",
                                            tint = StatusError,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                ProfileMetaRow("Provider", srv.providerType.label)
                                ProfileMetaRow("Connection", srv.connectionStatus.label)
                                ProfileMetaRow(
                                    "Last connected",
                                    formatTs(srv.lastSuccessfulConnectionMillis)
                                )
                                ProfileMetaRow("Authentication", srv.authStatus.label)
                                ProfileMetaRow("Last sync", formatTs(srv.lastSyncMillis))
                                ProfileMetaRow("Cloud configs", srv.configCount.toString())
                                ProfileMetaRow(
                                    "Capabilities",
                                    "Import: ${if (srv.importAvailable) "Yes" else "No"} · Export: ${if (srv.exportAvailable) "Yes" else "No"}"
                                )
                                if (srv.authStatus == AuthHealthStatus.TOKEN_NOT_SET) {
                                    Text(
                                        text = "Server requires bearer token for uploads/device registration.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StatusReconnecting
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = { onTestConnection(srv.id) },
                                        enabled = !isBusy,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Test", color = statusColor)
                                    }
                                    OutlinedButton(
                                        onClick = { onRefreshServer(srv.id) },
                                        enabled = !isBusy,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Refresh")
                                    }
                                }
                            }
                        }
                    }
                }

                // Server Editor Form
                val existingLock = servers.firstOrNull { it.id == editingId }?.isLocked == true && isLocked
                TunnelCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "SERVER CONFIGURATION",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        CloudProviderType.entries.forEachIndexed { idx, type ->
                            SegmentedButton(
                                selected = providerType == type,
                                enabled = !existingLock,
                                onClick = { providerType = type },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = CloudProviderType.entries.size
                                )
                            ) {
                                Text(
                                    if (type == CloudProviderType.MYTUNNEL) "MyTunnel" else "OneSSH (Disabled)",
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    if (providerType == CloudProviderType.ONESSH_COMPAT) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "OneSSH compatibility adapter is isolated and disabled by default. Operations remain blocked unless an official authorised API specification and credentials are provided.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusReconnecting
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "APK reference (${OneSshCloudReference.HOSTNAME}): ${OneSshCloudReference.DISCOVERED_ENDPOINTS.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                val ref = OneSshCloudReference.createReferenceProfile()
                                nameInput = ref.name
                                urlInput = ref.url
                            },
                            enabled = !existingLock,
                            modifier = Modifier.testTag("load_onessh_ref_button")
                        ) {
                            Text("Load ${OneSshCloudReference.HOSTNAME} reference")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        enabled = !existingLock,
                        label = { Text("Server name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        enabled = !existingLock,
                        label = { Text("Cloud server URL (HTTPS)") },
                        placeholder = { Text("https://cloud.example.com") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_server_url_input")
                    )
                    if (existingLock) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Cloud server URL is locked. Remove or unlock to change.",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusReconnecting
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        enabled = !existingLock,
                        label = { Text("API bearer token (stored encrypted)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Lock cloud server", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Prevent accidental edits; changing requires clearing first",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isLocked,
                            onCheckedChange = { next ->
                                val existing = servers.firstOrNull { it.id == editingId }
                                if (!next && existing?.isLocked == true) {
                                    confirmClearLocked = existing
                                } else {
                                    isLocked = next
                                }
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow development HTTP", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Off by default — HTTPS is strictly enforced unless debugging locally",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = allowDevHttp,
                            enabled = !existingLock,
                            onCheckedChange = { allowDevHttp = it }
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val existing = servers.firstOrNull { it.id == editingId }
                                val profile = (existing ?: CloudServerProfile(
                                    id = editingId,
                                    name = nameInput.trim().ifBlank { "MyTunnel Cloud" },
                                    url = urlInput.trim()
                                )).copy(
                                    name = nameInput.trim().ifBlank { "MyTunnel Cloud" },
                                    url = urlInput.trim(),
                                    providerType = providerType,
                                    bearerToken = tokenInput.trim(),
                                    allowInsecureDevHttp = allowDevHttp,
                                    isLocked = isLocked,
                                    isActive = true
                                )
                                onSaveServer(profile)
                            },
                            enabled = !isBusy && !existingLock,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("save_cloud_server_button")
                        ) {
                            Text("Save server")
                        }
                        OutlinedButton(
                            onClick = onOpenDiagnostics,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Diagnostics")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    confirmClearLocked?.let { srv ->
        AlertDialog(
            onDismissRequest = { confirmClearLocked = null },
            title = {
                Text(if (srv.isLocked) "Remove locked cloud server?" else "Delete cloud server?")
            },
            text = {
                Text(
                    if (srv.isLocked) {
                        "Are you sure you want to delete locked server \"${srv.name}\"? Changing it requires clearing it first."
                    } else {
                        "Are you sure you want to delete cloud server \"${srv.name}\"? This action cannot be undone."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveServer(srv.id)
                        confirmClearLocked = null
                        loadNewBlankDraft()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = StatusError),
                    modifier = Modifier.testTag("confirm_delete_cloud_server_button")
                ) {
                    Text(if (srv.isLocked) "Clear & Delete" else "Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearLocked = null },
                    modifier = Modifier.testTag("cancel_delete_cloud_server_button")
                ) { Text("Cancel") }
            },
            modifier = Modifier.testTag("delete_cloud_server_confirm_dialog")
        )
    }
}

private fun formatTs(ts: Long?): String {
    if (ts == null || ts <= 0L) return "Never"
    return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
}
