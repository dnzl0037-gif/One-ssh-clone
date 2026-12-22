package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ImportExportManager
import com.example.model.ConnectionState
import com.example.service.TunnelService
import com.example.ui.AppScreen
import com.example.ui.TunnelViewModel
import com.example.ui.dialogs.ExportConfigDialog
import com.example.ui.dialogs.ImportConfigDialog
import com.example.ui.dialogs.PasswordUnlockDialog
import com.example.ui.screens.EditProfileScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyTunnelTheme
import com.example.ui.theme.StatusError

class MainActivity : ComponentActivity() {
    private val viewModel: TunnelViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            MyTunnelTheme(themeMode = settings.themeMode) {
                MyTunnelRoot(
                    viewModel = viewModel,
                    onRequestBatteryOptimization = { offerBatteryOptimizationDialog() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val scheme = uri.scheme?.lowercase().orEmpty()
        when (scheme) {
            "mytunnel", "vless", "vmess", "trojan", "ss" -> {
                viewModel.importFromText(uri.toString())
            }
            "content", "file" -> {
                val text = ImportExportManager.readUriText(this, uri)
                if (!text.isNullOrBlank()) {
                    viewModel.importFromText(text)
                } else {
                    viewModel.showSnackbar("Could not read selected file")
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun offerBatteryOptimizationDialog() {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            // Device settings screen unavailable
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MyTunnelRoot(
    viewModel: TunnelViewModel,
    onRequestBatteryOptimization: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val statusDetail by viewModel.statusDetail.collectAsStateWithLifecycle()
    val bannerMessage by viewModel.bannerMessage.collectAsStateWithLifecycle()
    val errorBanner by viewModel.errorBanner.collectAsStateWithLifecycle()
    val hotspotAddress by viewModel.hotspotAddress.collectAsStateWithLifecycle()
    val hostKeyWarning by viewModel.hostKeyWarning.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val traffic by viewModel.traffic.collectAsStateWithLifecycle()
    val totalRxBytes by viewModel.totalRxBytes.collectAsStateWithLifecycle()
    val totalTxBytes by viewModel.totalTxBytes.collectAsStateWithLifecycle()
    val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val editingProfile by viewModel.editingProfile.collectAsStateWithLifecycle()
    val snackbarMsg by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val pendingPasswordImport by viewModel.pendingPasswordImport.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()

    val activeProfile = remember(profiles, activeProfileId) {
        profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()
    }

    val snackbarHostState = remember { SnackbarHostState() }
    var menuExpanded by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var confirmResetProfile by remember { mutableStateOf(false) }
    var showBatteryPrompt by remember { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Tunnel works even if notification permission is declined */ }

    val vpnPrepareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            TunnelService.start(context)
        } else {
            viewModel.showSnackbar("VPN permission denied")
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val content = ImportExportManager.readUriText(context, uri)
            if (!content.isNullOrBlank()) {
                viewModel.importFromText(content)
            } else {
                viewModel.showSnackbar("Could not read file")
            }
        }
    }

    LaunchedEffect(snackbarMsg) {
        val msg = snackbarMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    fun triggerConnectToggle() {
        if (connectionState != ConnectionState.DISCONNECTED) {
            TunnelService.stop(context)
            return
        }
        val profile = activeProfile
        if (profile == null) {
            viewModel.showSnackbar("Create or import a profile first")
            return
        }
        // First-connect battery optimization prompt (offered once)
        if (!viewModel.repository.hasOfferedBatteryOptimization()) {
            viewModel.repository.markBatteryOptimizationOffered()
            showBatteryPrompt = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (settings.vpnMode) {
            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                vpnPrepareLauncher.launch(prepareIntent)
                return
            }
        }
        TunnelService.start(context)
    }

    when (currentScreen) {
        AppScreen.EDIT -> {
            editingProfile?.let { profile ->
                EditProfileScreen(
                    initialProfile = profile,
                    onSave = { viewModel.saveProfile(it) },
                    onBack = { viewModel.goBack() }
                )
            } ?: LaunchedEffect(Unit) { viewModel.goBack() }
        }
        AppScreen.SETTINGS -> {
            SettingsScreen(
                settings = settings,
                installedApps = installedApps,
                onUpdateSettings = { viewModel.updateSettings(it) },
                onLoadInstalledApps = { viewModel.loadInstalledApps() },
                onBack = { viewModel.goBack() }
            )
        }
        AppScreen.LOGS -> {
            LogsScreen(
                logs = logs,
                onCopy = { viewModel.copyLogs() },
                onClear = { viewModel.clearLogs() },
                onBack = { viewModel.goBack() }
            )
        }
        AppScreen.HOME -> {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWide = maxWidth >= 600.dp
                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                    Text(
                                        text = activeProfile?.effectiveModeLabel() ?: selectedTab.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            actions = {
                                Box {
                                    IconButton(
                                        onClick = { menuExpanded = true },
                                        modifier = Modifier.testTag("top_menu_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.MoreVert,
                                            contentDescription = stringResource(R.string.cd_menu)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Import config") },
                                            leadingIcon = { Icon(Icons.Filled.FileUpload, null) },
                                            onClick = {
                                                menuExpanded = false
                                                showImportDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Export config") },
                                            leadingIcon = { Icon(Icons.Filled.FileDownload, null) },
                                            enabled = activeProfile != null,
                                            onClick = {
                                                menuExpanded = false
                                                showExportDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Logs") },
                                            leadingIcon = { Icon(Icons.Filled.Terminal, null) },
                                            onClick = {
                                                menuExpanded = false
                                                viewModel.navigateTo(AppScreen.LOGS)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Settings") },
                                            leadingIcon = { Icon(Icons.Filled.Settings, null) },
                                            onClick = {
                                                menuExpanded = false
                                                viewModel.navigateTo(AppScreen.SETTINGS)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Reset profile") },
                                            enabled = activeProfile != null,
                                            onClick = {
                                                menuExpanded = false
                                                confirmResetProfile = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Clear all data", color = StatusError) },
                                            onClick = {
                                                menuExpanded = false
                                                confirmClearAll = true
                                            }
                                        )
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background
                            )
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.background
                ) { padding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        if (isWide) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                            ) {
                                NavigationRailItem(
                                    selected = true,
                                    onClick = { },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = "Home") },
                                    label = { Text("Home") }
                                )
                                NavigationRailItem(
                                    selected = false,
                                    onClick = { viewModel.navigateTo(AppScreen.LOGS) },
                                    icon = { Icon(Icons.Filled.Terminal, contentDescription = "Logs") },
                                    label = { Text("Logs") }
                                )
                                NavigationRailItem(
                                    selected = false,
                                    onClick = { viewModel.navigateTo(AppScreen.SETTINGS) },
                                    icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                                    label = { Text("Settings") }
                                )
                            }
                        }

                        HomeScreen(
                            selectedTab = selectedTab,
                            profiles = profiles,
                            activeProfile = activeProfile,
                            settings = settings,
                            connectionState = connectionState,
                            statusDetail = statusDetail,
                            traffic = traffic,
                            totalRxBytes = totalRxBytes,
                            totalTxBytes = totalTxBytes,
                            bannerMessage = bannerMessage,
                            errorBanner = errorBanner,
                            hotspotAddress = hotspotAddress,
                            hostKeyWarning = hostKeyWarning,
                            onTabSelected = { viewModel.selectProtocolTab(it) },
                            onConnectToggle = { triggerConnectToggle() },
                            onSelectProfile = { viewModel.selectProfile(it) },
                            onNewProfile = { viewModel.startNewProfile(selectedTab) },
                            onEditProfile = { viewModel.startEditProfile(it) },
                            onDeleteProfile = { viewModel.deleteProfile(it) },
                            onOpenImport = { showImportDialog = true },
                            onOpenLogs = { viewModel.navigateTo(AppScreen.LOGS) },
                            onResetTraffic = { viewModel.resetTrafficCounters() },
                            onDismissError = { viewModel.dismissErrorBanner() },
                            onDismissBanner = { viewModel.dismissBannerMessage() },
                            onAcceptHostKey = { viewModel.acceptChangedHostKey() },
                            onDismissHostKey = { viewModel.dismissHostKeyWarning() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        ImportConfigDialog(
            initialCloudUrl = settings.cloudImportUrl,
            onDismiss = { showImportDialog = false },
            onImportFromClipboard = {
                val clip = ImportExportManager.readClipboard(context)
                if (clip != null) viewModel.importFromText(clip)
                else viewModel.showSnackbar("Clipboard is empty")
            },
            onPickFile = {
                filePickerLauncher.launch(arrayOf("application/octet-stream", "text/plain", "*/*"))
            },
            onImportText = { viewModel.importFromText(it) },
            onImportCloudUrl = { viewModel.importFromCloudUrl(it) }
        )
    }

    if (showExportDialog && activeProfile != null) {
        ExportConfigDialog(
            profile = activeProfile,
            onDismiss = { showExportDialog = false },
            onCopyLink = { includeCreds -> viewModel.exportCopyLink(activeProfile, includeCreds) },
            onSaveFile = { includeCreds, pass, note, exp ->
                viewModel.exportSaveFile(activeProfile, includeCreds, pass, note, exp)
            },
            onShare = { includeCreds, pass, note, exp ->
                viewModel.exportShare(activeProfile, includeCreds, pass, note, exp)
            }
        )
    }

    pendingPasswordImport?.let { pending ->
        PasswordUnlockDialog(
            pending = pending,
            onUnlock = { viewModel.submitPasswordForImport(it) },
            onDismiss = { viewModel.cancelPasswordImport() }
        )
    }

    if (confirmResetProfile) {
        AlertDialog(
            onDismissRequest = { confirmResetProfile = false },
            title = { Text("Reset profile?") },
            text = { Text("Reset the active profile fields back to defaults?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resetActiveProfile()
                        confirmResetProfile = false
                    }
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetProfile = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Clear all data?") },
            text = { Text("Delete all profiles, settings, saved host keys, and usage totals?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllData()
                        confirmClearAll = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = StatusError)
                ) { Text("Clear all") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") }
            }
        )
    }

    if (showBatteryPrompt) {
        AlertDialog(
            onDismissRequest = { showBatteryPrompt = false },
            title = { Text("Keep tunnel running") },
            text = { Text("Disable battery optimization for MyTunnel so Android won't interrupt active VPN connections in the background.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBatteryPrompt = false
                        onRequestBatteryOptimization()
                    }
                ) { Text("Disable optimization") }
            },
            dismissButton = {
                TextButton(onClick = { showBatteryPrompt = false }) { Text("Not now") }
            }
        )
    }
}
