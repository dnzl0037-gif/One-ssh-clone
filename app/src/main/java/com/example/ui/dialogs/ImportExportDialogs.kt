package com.example.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.cloud.CloudExportOptions
import com.example.cloud.CloudServerProfile
import com.example.cloud.UploadedProfileReceipt
import com.example.model.CloudNoticeInfo
import com.example.model.InstalledAppInfo
import com.example.model.ProfileLockFlags
import com.example.model.TunnelProfile
import com.example.model.UpdateReleaseInfo
import com.example.ui.PendingPasswordImport
import com.example.ui.components.TunnelCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StatusReconnecting
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

@Composable
fun ImportConfigDialog(
    initialCloudUrl: String,
    activeCloudServer: CloudServerProfile?,
    onDismiss: () -> Unit,
    onImportFromClipboard: () -> Unit,
    onPickFile: () -> Unit,
    onImportText: (String) -> Unit,
    onImportCloudCode: (String) -> Unit,
    onImportCloudUrl: (String) -> Unit,
    onOpenCloudServices: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var cloudCode by remember { mutableStateOf("") }
    var cloudUrl by remember { mutableStateOf(initialCloudUrl) }
    var pasteText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import config") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val tabs = listOf("Code", "URL", "File / Link")
                    tabs.forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            shape = SegmentedButtonDefaults.itemShape(idx, tabs.size)
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }

                when (selectedTab) {
                    0 -> {
                        Text(
                            text = activeCloudServer?.let {
                                "Server: ${it.name} (${it.connectionStatus.label})"
                            } ?: "No MyTunnel cloud server configured yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (activeCloudServer == null) StatusReconnecting else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = cloudCode,
                            onValueChange = { cloudCode = it },
                            label = { Text("Cloud config code") },
                            placeholder = { Text("e.g. M6ytw37R") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_cloud_code_input")
                        )
                        Button(
                            onClick = {
                                onImportCloudCode(cloudCode)
                                onDismiss()
                            },
                            enabled = cloudCode.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_cloud_code_submit")
                        ) {
                            Text("Import by cloud code")
                        }
                        if (activeCloudServer == null) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenCloudServices()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Configure Cloud Server")
                            }
                        }
                    }
                    1 -> {
                        Text(
                            text = "Fetch a .onessh / MyTunnel config from a user-supplied HTTPS URL.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = cloudUrl,
                            onValueChange = { cloudUrl = it },
                            label = { Text("Server or config URL (HTTPS)") },
                            placeholder = { Text("https://cloud.example.com/api/configs/CODE") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onImportCloudUrl(cloudUrl)
                                onDismiss()
                            },
                            enabled = cloudUrl.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Fetch from HTTPS URL")
                        }
                    }
                    else -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = {
                                    onImportFromClipboard()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Clipboard")
                            }
                            OutlinedButton(
                                onClick = {
                                    onPickFile()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(".onessh file")
                            }
                        }
                        OutlinedTextField(
                            value = pasteText,
                            onValueChange = { pasteText = it },
                            label = { Text("Paste share link (mytunnel-lock://, V2Ray) or JSON") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (pasteText.isNotBlank()) {
                            Button(
                                onClick = {
                                    onImportText(pasteText)
                                    onDismiss()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Import pasted text")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun ExportConfigDialog(
    profile: TunnelProfile,
    activeCloudServer: CloudServerProfile?,
    deviceId: String,
    cloudBusy: Boolean,
    uploadedReceipt: UploadedProfileReceipt?,
    onDismiss: () -> Unit,
    onCopyLink: (
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags
    ) -> Unit,
    onSaveFile: (
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags,
        allowedDeviceIds: List<String>
    ) -> Unit,
    onShare: (
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags,
        allowedDeviceIds: List<String>
    ) -> Unit,
    onPublishToCloud: (CloudExportOptions) -> Unit,
    onCopyUploadedCode: (String) -> Unit,
    onShareUploadedCode: (UploadedProfileReceipt) -> Unit,
    onOpenCloudServices: () -> Unit
) {
    var includeCredentials by remember { mutableStateOf(true) }
    var usePassword by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var expiryDaysText by remember { mutableStateOf("") }
    var allowedDevicesText by remember { mutableStateOf("") }
    var hideCreds by remember { mutableStateOf(false) }
    var disableEditing by remember { mutableStateOf(false) }
    var disableSharing by remember { mutableStateOf(false) }
    var requireMobileData by remember { mutableStateOf(false) }

    fun computeExpiry(): Long? {
        val days = expiryDaysText.toLongOrNull() ?: return null
        return if (days > 0L) System.currentTimeMillis() + TimeUnit.DAYS.toMillis(days) else null
    }

    fun lockFlags(): ProfileLockFlags = ProfileLockFlags(
        hideCredentials = hideCreds,
        disableEditing = disableEditing,
        disableSharing = disableSharing,
        requireMobileData = requireMobileData
    )

    fun parsedDevices(): List<String> = allowedDevicesText
        .split(",", "\n", " ")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export \"${profile.name}\"") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Include username and password?",
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { includeCredentials = true }
                    ) {
                        RadioButton(selected = includeCredentials, onClick = { includeCredentials = true })
                        Text("Include")
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { includeCredentials = false }
                    ) {
                        RadioButton(selected = !includeCredentials, onClick = { includeCredentials = false })
                        Text("Server only")
                    }
                }

                LockOptionSwitch(
                    title = "Password-protect (AES-GCM + HMAC)",
                    checked = usePassword,
                    onCheckedChange = { usePassword = it }
                )
                if (usePassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Encryption password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = expiryDaysText,
                    onValueChange = { expiryDaysText = it.filter(Char::isDigit).take(4) },
                    label = { Text("Expires in days (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "LOCK & DEVICE CONTROLS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                LockOptionSwitch("Hide credentials after import", hideCreds) { hideCreds = it }
                LockOptionSwitch("Disable editing", disableEditing) { disableEditing = it }
                LockOptionSwitch("Disable re-sharing", disableSharing) { disableSharing = it }
                LockOptionSwitch("Require mobile data only", requireMobileData) { requireMobileData = it }

                OutlinedTextField(
                    value = allowedDevicesText,
                    onValueChange = { allowedDevicesText = it },
                    label = { Text("Allowed device IDs (comma-separated, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = {
                        val existing = parsedDevices()
                        if (deviceId !in existing) {
                            allowedDevicesText = (existing + deviceId).joinToString(", ")
                        }
                    }
                ) {
                    Text("+ Add this device ($deviceId)")
                }

                // Local .onessh & link actions
                Button(
                    onClick = {
                        onSaveFile(
                            includeCredentials,
                            if (usePassword) password.ifBlank { null } else null,
                            note,
                            computeExpiry(),
                            lockFlags(),
                            parsedDevices()
                        )
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save .onessh file")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            onCopyLink(
                                includeCredentials,
                                if (usePassword) password.ifBlank { null } else null,
                                note,
                                computeExpiry(),
                                lockFlags()
                            )
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy link")
                    }
                    OutlinedButton(
                        onClick = {
                            onShare(
                                includeCredentials,
                                if (usePassword) password.ifBlank { null } else null,
                                note,
                                computeExpiry(),
                                lockFlags(),
                                parsedDevices()
                            )
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Share")
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "PUBLISH TO CLOUD SERVER",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (cloudBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (activeCloudServer == null) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenCloudServices()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Configure Cloud Server first")
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            onPublishToCloud(
                                CloudExportOptions(
                                    includeCredentials = includeCredentials,
                                    password = if (usePassword) password.ifBlank { null } else null,
                                    note = note,
                                    expiresAtMillis = computeExpiry(),
                                    allowedDeviceIds = parsedDevices(),
                                    lockFlags = lockFlags()
                                )
                            )
                        },
                        enabled = !cloudBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("publish_to_cloud_button")
                    ) {
                        Text("Publish to ${activeCloudServer.name}")
                    }
                }

                uploadedReceipt?.let { receipt ->
                    TunnelCard {
                        Text(
                            text = "CLOUD CODE GENERATED",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = receipt.code,
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                        if (receipt.shareUrl.isNotBlank()) {
                            Text(
                                text = receipt.shareUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = { onCopyUploadedCode(receipt.code) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copy code")
                            }
                            OutlinedButton(
                                onClick = { onShareUploadedCode(receipt) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Share")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun LockOptionSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun PasswordUnlockDialog(
    pending: PendingPasswordImport,
    onUnlock: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypted config") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pending.note.isNotBlank()) {
                    Text(pending.note, style = MaterialTheme.typography.bodySmall)
                }
                pending.expiresAtMillis?.takeIf { it > 0L }?.let { exp ->
                    val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(exp))
                    Text(
                        text = "Expires: $dateStr",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Enter password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onUnlock(password) }) { Text("Unlock") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun UpdateAvailableDialog(
    info: UpdateReleaseInfo,
    onUpdateNow: () -> Unit,
    onRetryOpenBrowser: () -> Unit,
    onDismissLater: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismissLater,
        title = { Text("Update available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "You have v${BuildConfig.VERSION_NAME} → v${info.versionName} available",
                    style = MaterialTheme.typography.titleSmall
                )
                if (info.notes.isNotBlank()) {
                    Text(info.notes, style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    text = "Updating in place preserves all your saved profiles and settings.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onUpdateNow) { Text("Update") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismissLater) { Text("Later") }
                if (info.url.isNotBlank()) {
                    TextButton(onClick = onRetryOpenBrowser) { Text("Open URL") }
                }
            }
        }
    )
}

@Composable
fun CloudNoticeDialog(
    notice: CloudNoticeInfo,
    onAcknowledge: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onAcknowledge,
        title = { Text(notice.title.ifBlank { "Notice" }) },
        text = {
            Text(notice.message, style = MaterialTheme.typography.bodyMedium)
        },
        confirmButton = {
            Button(onClick = onAcknowledge) { Text("OK") }
        }
    )
}

@Composable
fun ExcludedAppsDialog(
    apps: List<InstalledAppInfo>,
    selectedPackages: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var current by remember(selectedPackages) { mutableStateOf(selectedPackages) }
    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Excluded apps (${current.size})") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (apps.isEmpty()) {
                    Text(
                        "Loading installed apps…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            val checked = app.packageName in current
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        current = if (checked) current - app.packageName else current + app.packageName
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        current = if (isChecked) current + app.packageName else current - app.packageName
                                    }
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column {
                                    Text(app.label, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(current) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
