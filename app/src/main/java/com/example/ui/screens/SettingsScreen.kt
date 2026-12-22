package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.cloud.CloudServerProfile
import com.example.model.AppSettings
import com.example.model.AppThemeMode
import com.example.model.InstalledAppInfo
import com.example.ui.components.ProfileMetaRow
import com.example.ui.components.TunnelCard
import com.example.ui.dialogs.ExcludedAppsDialog
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusReconnecting
import com.example.util.AppIntegrityCheck
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    installedApps: List<InstalledAppInfo>,
    activeCloudServer: CloudServerProfile?,
    deviceId: String,
    integrityStatus: AppIntegrityCheck.IntegrityStatus,
    onUpdateSettings: (AppSettings) -> Unit,
    onLoadInstalledApps: () -> Unit,
    onOpenCloudServices: () -> Unit,
    onOpenCloudDiagnostics: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenChangelog: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    var showExcludedAppsDialog by remember { mutableStateOf(false) }
    var showCloudDetailsDialog by remember { mutableStateOf(false) }
    var confirmUnlockServer by remember { mutableStateOf(false) }

    var socksPortText by remember(settings.socksPort) { mutableStateOf(settings.socksPort.toString()) }
    var httpPortText by remember(settings.httpPort) { mutableStateOf(settings.httpPort.toString()) }
    var udpgwPortText by remember(settings.udpgwPort) { mutableStateOf(settings.udpgwPort.toString()) }
    var pingSecText by remember(settings.pingSeconds) { mutableStateOf(settings.pingSeconds.toString()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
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
                TunnelCard {
                    Text(
                        text = "ROUTING",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SettingsSwitchRow(
                        title = "VPN mode",
                        subtitle = "Route device traffic through TUN (off = local proxies only)",
                        checked = settings.vpnMode,
                        onCheckedChange = { onUpdateSettings(settings.copy(vpnMode = it)) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onLoadInstalledApps()
                                showExcludedAppsDialog = true
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Apps,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Excluded apps", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${settings.excludedApps.size} app(s) bypass VPN",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                TunnelCard {
                    Text(
                        text = "LOCAL PROXIES",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = socksPortText,
                            onValueChange = { raw ->
                                val filtered = raw.filter(Char::isDigit).take(5)
                                socksPortText = filtered
                                filtered.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { p ->
                                    onUpdateSettings(settings.copy(socksPort = p))
                                }
                            },
                            label = { Text("SOCKS port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = httpPortText,
                            onValueChange = { raw ->
                                val filtered = raw.filter(Char::isDigit).take(5)
                                httpPortText = filtered
                                filtered.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { p ->
                                    onUpdateSettings(settings.copy(httpPort = p))
                                }
                            },
                            label = { Text("HTTP port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingsSwitchRow(
                        title = "Hotspot sharing",
                        subtitle = "Expose local proxies on your hotspot/LAN interface",
                        checked = settings.shareHotspot,
                        onCheckedChange = { onUpdateSettings(settings.copy(shareHotspot = it)) }
                    )
                    if (settings.shareHotspot) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Warning: Shared local proxy has no password.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusReconnecting
                        )
                    }
                }

                TunnelCard {
                    Text(
                        text = "UDP & KEEP-ALIVE PING",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SettingsSwitchRow(
                        title = "UDP forwarding",
                        subtitle = "Relay calls and games over badvpn-udpgw (SSH) or native UDP (V2Ray)",
                        checked = settings.udpEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(udpEnabled = it)) }
                    )
                    if (settings.udpEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = udpgwPortText,
                            onValueChange = { raw ->
                                val filtered = raw.filter(Char::isDigit).take(5)
                                udpgwPortText = filtered
                                filtered.toIntOrNull()?.takeIf { it in 1..65535 }?.let { p ->
                                    onUpdateSettings(settings.copy(udpgwPort = p))
                                }
                            },
                            label = { Text("udpgw port (default 7300)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingsSwitchRow(
                        title = "Keep-alive ping",
                        subtitle = "Request generate_204 through SOCKS every interval",
                        checked = settings.pingEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(pingEnabled = it)) }
                    )
                    if (settings.pingEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = pingSecText,
                            onValueChange = { raw ->
                                val filtered = raw.filter(Char::isDigit).take(3)
                                pingSecText = filtered
                                filtered.toIntOrNull()?.takeIf { it in 3..300 }?.let { s ->
                                    onUpdateSettings(settings.copy(pingSeconds = s))
                                }
                            },
                            label = { Text("Ping interval (3–300 s)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                TunnelCard {
                    Text(
                        text = "THEME",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        AppThemeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateSettings(settings.copy(themeMode = mode)) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = AppThemeMode.entries.size
                                )
                            ) {
                                Text(mode.label)
                            }
                        }
                    }
                }

                // Cloud Server & Cloud Services (Sections 15 & 19)
                TunnelCard {
                    Text(
                        text = "CLOUD SERVICES & SERVER",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ProfileMetaRow(
                        "Active server",
                        activeCloudServer?.name ?: "Not configured"
                    )
                    ProfileMetaRow(
                        "Status",
                        activeCloudServer?.connectionStatus?.label ?: "Offline"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = settings.cloudImportUrl,
                        onValueChange = { onUpdateSettings(settings.copy(cloudImportUrl = it)) },
                        enabled = !settings.cloudServerLocked,
                        label = { Text("Quick HTTPS cloud URL (optional)") },
                        placeholder = { Text("https://cloud.example.com") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SettingsSwitchRow(
                        title = "Lock cloud server URL",
                        subtitle = "Prevent accidental URL edits until cleared",
                        checked = settings.cloudServerLocked,
                        onCheckedChange = { locked ->
                            if (!locked && settings.cloudServerLocked) {
                                confirmUnlockServer = true
                            } else {
                                onUpdateSettings(settings.copy(cloudServerLocked = locked))
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenCloudServices,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_cloud_services_button")
                        ) {
                            Icon(Icons.Filled.Cloud, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cloud Services")
                        }
                        OutlinedButton(
                            onClick = { showCloudDetailsDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("View details")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenCloudDiagnostics,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.BugReport, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Cloud API Diagnostics")
                    }
                }

                // About, Version, Integrity & Updates (Sections 15, 17 & 18)
                TunnelCard {
                    Text(
                        text = "ABOUT & UPDATES",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ProfileMetaRow(
                        "Version",
                        "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})"
                    )
                    ProfileMetaRow(
                        "Integrity",
                        if (integrityStatus.isValid) {
                            if (BuildConfig.DEBUG) "Debug build (verified skipped)" else "Valid signature"
                        } else {
                            integrityStatus.message
                        }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = onCheckUpdates,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("check_updates_button")
                        ) {
                            Icon(Icons.Filled.SystemUpdate, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Check updates")
                        }
                        OutlinedButton(
                            onClick = onOpenChangelog,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("whats_new_button")
                        ) {
                            Icon(Icons.Filled.History, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("What's new")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showExcludedAppsDialog) {
        ExcludedAppsDialog(
            apps = installedApps,
            selectedPackages = settings.excludedApps,
            onDismiss = { showExcludedAppsDialog = false },
            onSave = { selected ->
                onUpdateSettings(settings.copy(excludedApps = selected))
                showExcludedAppsDialog = false
            }
        )
    }

    if (showCloudDetailsDialog) {
        AlertDialog(
            onDismissRequest = { showCloudDetailsDialog = false },
            title = { Text("Cloud server details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProfileMetaRow("Provider", activeCloudServer?.providerType?.label ?: "None")
                    ProfileMetaRow("Server", activeCloudServer?.url?.ifBlank { "Not set" } ?: "Not set")
                    ProfileMetaRow("Connection", activeCloudServer?.connectionStatus?.label ?: "Not tested")
                    ProfileMetaRow("Authentication", activeCloudServer?.authStatus?.label ?: "Unknown")
                    ProfileMetaRow("Cloud configs", activeCloudServer?.configCount?.toString() ?: "0")
                    val lastSync = activeCloudServer?.lastSyncMillis?.let {
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(it))
                    } ?: "Never"
                    ProfileMetaRow("Last sync", lastSync)
                    ProfileMetaRow("Device ID", deviceId)
                    Text(
                        text = "Bearer tokens and signing secrets are stored encrypted and hidden from details.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showCloudDetailsDialog = false }) { Text("Close") }
            }
        )
    }

    if (confirmUnlockServer) {
        AlertDialog(
            onDismissRequest = { confirmUnlockServer = false },
            title = { Text("Clear locked cloud URL?") },
            text = { Text("Unlocking removes the locked cloud URL setting so you can configure another server.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateSettings(settings.copy(cloudImportUrl = "", cloudServerLocked = false))
                        confirmUnlockServer = false
                    }
                ) {
                    Text("Clear & Unlock", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlockServer = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
