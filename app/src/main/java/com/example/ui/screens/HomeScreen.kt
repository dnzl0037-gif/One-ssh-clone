package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.AppSettings
import com.example.model.ConnectionState
import com.example.model.HostKeyWarning
import com.example.model.ProfileType
import com.example.model.TrafficSnapshot
import com.example.model.TunnelProfile
import com.example.ui.components.ConnectPowerButton
import com.example.ui.components.ProfileMetaRow
import com.example.ui.components.SpeedGraphCard
import com.example.ui.components.TunnelCard
import com.example.ui.theme.DownloadAccent
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalTunnelColors
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusConnecting
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusReconnecting
import com.example.ui.theme.UploadAccent
import com.example.util.BannerSanitizer
import com.example.util.DeviceProfile

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    selectedTab: ProfileType,
    profiles: List<TunnelProfile>,
    activeProfile: TunnelProfile?,
    settings: AppSettings,
    connectionState: ConnectionState,
    statusDetail: String,
    traffic: TrafficSnapshot,
    totalRxBytes: Long,
    totalTxBytes: Long,
    bannerMessage: String,
    errorBanner: String?,
    hotspotAddress: String?,
    hostKeyWarning: HostKeyWarning?,
    onTabSelected: (ProfileType) -> Unit,
    onConnectToggle: () -> Unit,
    onSelectProfile: (TunnelProfile) -> Unit,
    onNewProfile: () -> Unit,
    onEditProfile: (TunnelProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onOpenImport: () -> Unit,
    onOpenLogs: () -> Unit,
    onResetTraffic: () -> Unit,
    onDismissError: () -> Unit,
    onDismissBanner: () -> Unit,
    onAcceptHostKey: () -> Unit,
    onDismissHostKey: () -> Unit,
    modifier: Modifier = Modifier
) {
    var profileToDelete by remember { mutableStateOf<TunnelProfile?>(null) }
    var confirmResetTraffic by remember { mutableStateOf(false) }
    val filteredProfiles = remember(profiles, selectedTab) {
        profiles.filter { it.type == selectedTab }
    }
    val statusColor = when (connectionState) {
        ConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
        ConnectionState.CONNECTING -> StatusConnecting
        ConnectionState.CONNECTED -> StatusConnected
        ConnectionState.RECONNECTING -> StatusReconnecting
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .testTag("home_lazy_column"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Protocol Tabs: SSH | Edge SSH | V2Ray | Fronted TLS
            item {
                val tabs = ProfileType.entries
                val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)
                val border = LocalTunnelColors.current.border
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, border)
                ) {
                    ScrollableTabRow(
                        selectedTabIndex = selectedIndex,
                        edgePadding = 8.dp,
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.primary,
                        indicator = { positions ->
                            if (selectedIndex < positions.size) {
                                TabRowDefaults.SecondaryIndicator(
                                    modifier = Modifier.tabIndicatorOffset(positions[selectedIndex]),
                                    color = MaterialTheme.colorScheme.primary,
                                    height = 3.dp
                                )
                            }
                        },
                        divider = {}
                    ) {
                        tabs.forEach { tab ->
                            Tab(
                                selected = selectedTab == tab,
                                onClick = { onTabSelected(tab) },
                                modifier = Modifier.testTag("tab_${tab.id}"),
                                text = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.6.sp
                                        ),
                                        color = if (selectedTab == tab) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // Host key changed warning card
            item {
                AnimatedVisibility(visible = hostKeyWarning != null) {
                    hostKeyWarning?.let { warn ->
                        TunnelCard(modifier = Modifier.testTag("host_key_warning_card")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_warning_amber),
                                    contentDescription = null,
                                    tint = StatusReconnecting
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "SSH Host Key Changed",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = StatusReconnecting
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "${warn.host}:${warn.port}\nOld: ${warn.oldFingerprint}\nNew: ${warn.newFingerprint}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onDismissHostKey) { Text("Dismiss") }
                                FilledTonalButton(onClick = onAcceptHostKey) { Text("Trust new key") }
                            }
                        }
                    }
                }
            }

            // Error Banner (e.g. Auth fail, Xray start failure)
            item {
                AnimatedVisibility(visible = !errorBanner.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = StatusError.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, StatusError.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_error_outline),
                                contentDescription = null,
                                tint = StatusError
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = errorBanner.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissError) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Dismiss error",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Main Hero Power Control, Status & Timer
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ConnectPowerButton(
                        state = connectionState,
                        onClick = onConnectToggle
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = connectionState.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = statusColor
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = DeviceProfile.formatTimer(traffic.elapsedSeconds),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 28.sp,
                            letterSpacing = 1.5.sp
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (statusDetail.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = statusDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Hotspot sharing warning badge
            if (!hotspotAddress.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = StatusReconnecting.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, StatusReconnecting.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_wifi_tethering),
                                contentDescription = null,
                                tint = StatusReconnecting
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Hotspot sharing: $hotspotAddress",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Warning: Local proxy has no password",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StatusReconnecting
                                )
                            }
                        }
                    }
                }
            }

            // Live Download & Upload Speed Cards with Throughput Graph
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SpeedGraphCard(
                        title = "Download",
                        speedBps = traffic.downSpeedBps,
                        history = traffic.downHistory,
                        accentColor = DownloadAccent,
                        modifier = Modifier.weight(1f)
                    )
                    SpeedGraphCard(
                        title = "Upload",
                        speedBps = traffic.upSpeedBps,
                        history = traffic.upHistory,
                        accentColor = UploadAccent,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Session & Total Data Usage Card (long-press to reset)
            item {
                TunnelCard(
                    modifier = Modifier
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { confirmResetTraffic = true }
                        )
                        .testTag("data_usage_card")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DATA USAGE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Long-press to reset",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Session",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "↓ ${DeviceProfile.formatBytes(traffic.sessionRxBytes)}  ↑ ${DeviceProfile.formatBytes(traffic.sessionTxBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End
                        ) {
                            Text(
                                text = "Total",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "↓ ${DeviceProfile.formatBytes(totalRxBytes)}  ↑ ${DeviceProfile.formatBytes(totalTxBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Server Banner "Message" Card (HTML sanitized)
            if (bannerMessage.isNotBlank()) {
                item {
                    val annotated = remember(bannerMessage) {
                        BannerSanitizer.toAnnotatedString(bannerMessage)
                    }
                    TunnelCard(modifier = Modifier.testTag("banner_message_card")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "MESSAGE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            IconButton(onClick = onDismissBanner) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close message",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Active Profile Summary Card
            if (activeProfile != null) {
                item {
                    val routingText = if (settings.vpnMode) {
                        if (settings.excludedApps.isEmpty()) "VPN all apps"
                        else "VPN (${settings.excludedApps.size} excluded)"
                    } else {
                        "Proxy 127.0.0.1:${settings.socksPort}"
                    }
                    TunnelCard(
                        onClick = { onEditProfile(activeProfile) },
                        modifier = Modifier.testTag("active_profile_card")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                if (activeProfile.isLocked) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = "Locked profile",
                                        tint = if (activeProfile.isExpired()) StatusError else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_security),
                                        contentDescription = null,
                                        tint = if (activeProfile.isExpired()) StatusError else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = activeProfile.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = activeProfile.type.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        ProfileMetaRow("Server", activeProfile.effectiveServerLabel())
                        ProfileMetaRow("Mode", activeProfile.effectiveModeLabel())
                        ProfileMetaRow("SNI", activeProfile.effectiveSniLabel())
                        if (activeProfile.type == ProfileType.EDGE_SSH && activeProfile.edgeHost.isNotBlank()) {
                            ProfileMetaRow("Host", activeProfile.edgeHost)
                        }
                        if (activeProfile.type == ProfileType.FRONTED_TLS && activeProfile.frontedBackendHost.isNotBlank()) {
                            ProfileMetaRow("Backend", activeProfile.frontedBackendHost)
                        }
                        ProfileMetaRow("Account", activeProfile.effectiveAccountLabel())
                        ProfileMetaRow("Routing", routingText)
                        if (activeProfile.cloudConfigCode.isNotBlank()) {
                            ProfileMetaRow("Cloud code", activeProfile.cloudConfigCode)
                        }
                        if (activeProfile.expiresAtMillis != null && activeProfile.expiresAtMillis > 0L) {
                            val expStr = if (activeProfile.isExpired()) {
                                "EXPIRED"
                            } else {
                                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                                    .format(java.util.Date(activeProfile.expiresAtMillis))
                            }
                            ProfileMetaRow("Expires", expStr)
                        }
                        if (activeProfile.profileNote.isNotBlank()) {
                            ProfileMetaRow("Note", activeProfile.profileNote)
                        }
                    }
                }
            }

            // Profiles Section Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PROFILES (${filteredProfiles.size})",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(
                            onClick = onOpenLogs,
                            modifier = Modifier.testTag("open_logs_quick_button")
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_terminal),
                                contentDescription = "Open logs",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onNewProfile,
                            modifier = Modifier.testTag("new_profile_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("New")
                        }
                    }
                }
            }

            // Empty State or Profiles List
            if (filteredProfiles.isEmpty()) {
                item {
                    TunnelCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_file_upload),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.msg_empty_profiles),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = onOpenImport) { Text("Import") }
                                FilledTonalButton(onClick = onNewProfile) { Text("+ New") }
                            }
                        }
                    }
                }
            } else {
                items(filteredProfiles, key = { it.id }) { profile ->
                    val isSelected = activeProfile?.id == profile.id
                    val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else LocalTunnelColors.current.border
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_item_${profile.id}"),
                        onClick = { onSelectProfile(profile) },
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelectProfile(profile) }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = profile.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (profile.isLocked) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = "Locked",
                                            modifier = Modifier.size(14.dp),
                                            tint = if (profile.isExpired()) StatusError else StatusReconnecting
                                        )
                                    }
                                }
                                val cloudTag = profile.cloudConfigCode.takeIf { it.isNotBlank() }?.let { " · #$it" }.orEmpty()
                                val expTag = if (profile.isExpired()) " · EXPIRED" else ""
                                Text(
                                    text = "${profile.effectiveModeLabel()} · ${profile.effectiveServerLabel()}$cloudTag$expTag",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily
                                    ),
                                    color = if (profile.isExpired()) StatusError else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { onEditProfile(profile) },
                                modifier = Modifier.testTag("edit_profile_${profile.id}")
                            ) {
                                Icon(
                                    imageVector = if (profile.lockFlags.disableEditing) Icons.Filled.Lock else Icons.Filled.Edit,
                                    contentDescription = if (profile.lockFlags.disableEditing) {
                                        "Locked profile (view only)"
                                    } else {
                                        stringResource(R.string.cd_edit_profile)
                                    },
                                    modifier = Modifier.size(20.dp),
                                    tint = if (profile.lockFlags.disableEditing) StatusReconnecting else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { profileToDelete = profile },
                                modifier = Modifier.testTag("delete_profile_${profile.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.cd_delete_profile),
                                    modifier = Modifier.size(20.dp),
                                    tint = StatusError
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    profileToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { profileToDelete = null },
            title = { Text("Delete config?") },
            text = {
                Text(
                    buildString {
                        append("Are you sure you want to delete \"${target.name}\"?")
                        if (target.isLocked) {
                            append("\n\nThis locked config cannot be recovered unless you re-import it.")
                        } else {
                            append(" This action cannot be undone.")
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfile(target.id)
                        profileToDelete = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = StatusError),
                    modifier = Modifier.testTag("confirm_delete_profile_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { profileToDelete = null },
                    modifier = Modifier.testTag("cancel_delete_profile_button")
                ) { Text("Cancel") }
            },
            modifier = Modifier.testTag("delete_profile_confirm_dialog")
        )
    }

    if (confirmResetTraffic) {
        AlertDialog(
            onDismissRequest = { confirmResetTraffic = false },
            title = { Text("Reset data usage?") },
            text = { Text("Clear session and total upload/download counters?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetTraffic()
                        confirmResetTraffic = false
                    }
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetTraffic = false }) { Text("Cancel") }
            }
        )
    }
}
