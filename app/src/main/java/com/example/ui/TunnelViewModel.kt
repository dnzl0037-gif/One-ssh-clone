package com.example.ui

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.MyTunnelApp
import com.example.data.ImportExportManager
import com.example.data.ProfileRepository
import com.example.data.V2RayParser
import com.example.model.AppSettings
import com.example.model.ConnectionState
import com.example.model.HostKeyWarning
import com.example.model.InstalledAppInfo
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.ProfileType
import com.example.model.TrafficSnapshot
import com.example.model.TunnelProfile
import com.example.tunnel.TunnelRuntimeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

enum class AppScreen {
    HOME,
    EDIT,
    SETTINGS,
    LOGS
}

data class PendingPasswordImport(
    val envelope: JSONObject,
    val note: String,
    val expiresAtMillis: Long?
)

class TunnelViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MyTunnelApp
    val repository: ProfileRepository = app.repository

    val profiles: StateFlow<List<TunnelProfile>> = repository.profiles
    val activeProfileId: StateFlow<String?> = repository.activeProfileId
    val settings: StateFlow<AppSettings> = repository.settings
    val connectionState: StateFlow<ConnectionState> = TunnelRuntimeState.connectionState
    val statusDetail: StateFlow<String> = TunnelRuntimeState.statusDetail
    val bannerMessage: StateFlow<String> = TunnelRuntimeState.bannerMessage
    val errorBanner: StateFlow<String?> = TunnelRuntimeState.errorBanner
    val hotspotAddress: StateFlow<String?> = TunnelRuntimeState.hotspotAddress
    val hostKeyWarning: StateFlow<HostKeyWarning?> = TunnelRuntimeState.hostKeyWarning
    val logs: StateFlow<List<LogEntry>> = TunnelRuntimeState.logs
    val traffic: StateFlow<TrafficSnapshot> = TunnelRuntimeState.traffic
    val totalRxBytes: StateFlow<Long> = repository.totalRxBytes
    val totalTxBytes: StateFlow<Long> = repository.totalTxBytes

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _selectedTab = MutableStateFlow(ProfileType.SSH)
    val selectedTab: StateFlow<ProfileType> = _selectedTab.asStateFlow()

    private val _editingProfile = MutableStateFlow<TunnelProfile?>(null)
    val editingProfile: StateFlow<TunnelProfile?> = _editingProfile.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _pendingPasswordImport = MutableStateFlow<PendingPasswordImport?>(null)
    val pendingPasswordImport: StateFlow<PendingPasswordImport?> = _pendingPasswordImport.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    init {
        repository.getActiveProfile()?.let {
            _selectedTab.value = it.type
        }
    }

    fun isConnectedOrBusy(): Boolean =
        connectionState.value != ConnectionState.DISCONNECTED

    fun navigateTo(screen: AppScreen) {
        _currentScreen.value = screen
    }

    fun goBack() {
        _currentScreen.value = AppScreen.HOME
        _editingProfile.value = null
    }

    fun selectProtocolTab(type: ProfileType) {
        _selectedTab.value = type
        // If not connected, auto-select the first profile matching this tab if active doesn't match
        if (!isConnectedOrBusy()) {
            val active = repository.getActiveProfile()
            if (active?.type != type) {
                profiles.value.firstOrNull { it.type == type }?.let {
                    repository.selectProfile(it.id)
                }
            }
        }
    }

    fun selectProfile(profile: TunnelProfile) {
        if (isConnectedOrBusy()) {
            showSnackbar("Disconnect first")
            return
        }
        repository.selectProfile(profile.id)
        _selectedTab.value = profile.type
    }

    fun startNewProfile(type: ProfileType = _selectedTab.value) {
        if (isConnectedOrBusy()) {
            showSnackbar("Disconnect first")
            return
        }
        val count = profiles.value.count { it.type == type } + 1
        _editingProfile.value = TunnelProfile(
            id = UUID.randomUUID().toString(),
            type = type,
            name = "${type.label} Profile $count"
        )
        _currentScreen.value = AppScreen.EDIT
    }

    fun startEditProfile(profile: TunnelProfile) {
        if (isConnectedOrBusy()) {
            showSnackbar("Disconnect first")
            return
        }
        _editingProfile.value = profile
        _currentScreen.value = AppScreen.EDIT
    }

    fun saveProfile(profile: TunnelProfile) {
        repository.upsertProfile(profile, setActive = true)
        _selectedTab.value = profile.type
        _editingProfile.value = null
        _currentScreen.value = AppScreen.HOME
        showSnackbar("Profile saved")
    }

    fun deleteProfile(profileId: String) {
        if (isConnectedOrBusy() && activeProfileId.value == profileId) {
            showSnackbar("Disconnect first")
            return
        }
        repository.deleteProfile(profileId)
        showSnackbar("Profile deleted")
    }

    fun resetActiveProfile() {
        if (isConnectedOrBusy()) {
            showSnackbar("Disconnect first")
            return
        }
        repository.resetActiveProfile()
        showSnackbar("Profile reset to defaults")
    }

    fun clearAllData() {
        if (isConnectedOrBusy()) {
            showSnackbar("Disconnect first")
            return
        }
        repository.clearAllData()
        TunnelRuntimeState.clearLogs()
        TunnelRuntimeState.setBannerMessage("")
        TunnelRuntimeState.setErrorBanner(null)
        TunnelRuntimeState.setHostKeyWarning(null)
        TunnelRuntimeState.resetSessionCounters(0L, 0L)
        showSnackbar("All data cleared")
    }

    fun resetTrafficCounters() {
        repository.resetTotalTraffic()
        TunnelRuntimeState.resetSessionCounters(0L, 0L)
        showSnackbar("Data usage reset")
    }

    fun updateSettings(newSettings: AppSettings) {
        repository.updateSettings(newSettings)
    }

    fun acceptChangedHostKey() {
        val warn = hostKeyWarning.value ?: return
        repository.saveKnownHostKey(warn.host, warn.port, warn.newFingerprint)
        TunnelRuntimeState.setHostKeyWarning(null)
        TunnelRuntimeState.log("Updated trusted host key for ${warn.host}:${warn.port}", LogLevel.INFO)
        showSnackbar("Updated trusted host key")
    }

    fun dismissHostKeyWarning() {
        TunnelRuntimeState.setHostKeyWarning(null)
    }

    fun dismissErrorBanner() {
        TunnelRuntimeState.setErrorBanner(null)
    }

    fun dismissBannerMessage() {
        TunnelRuntimeState.setBannerMessage("")
    }

    fun clearLogs() {
        TunnelRuntimeState.clearLogs()
    }

    fun copyLogs() {
        val text = logs.value.joinToString("\n") { "[${it.timestamp}] ${it.message}" }
        if (text.isBlank()) {
            showSnackbar("No logs to copy")
            return
        }
        ImportExportManager.copyToClipboard(app, "MyTunnel Logs", text)
        showSnackbar("Logs copied")
    }

    fun importFromText(raw: String, password: String? = null) {
        when (val result = ImportExportManager.parseImportText(raw, password)) {
            is ImportExportManager.ImportResult.Success -> {
                val info = result.info
                info.profiles.forEach { profile ->
                    repository.upsertProfile(profile, setActive = true)
                    _selectedTab.value = profile.type
                }
                _pendingPasswordImport.value = null
                val noteSuffix = if (info.note.isNotBlank()) " · ${info.note}" else ""
                TunnelRuntimeState.log(
                    "Imported ${info.profiles.size} profile(s)$noteSuffix",
                    LogLevel.SUCCESS
                )
                showSnackbar("Imported ${info.profiles.size} profile(s)")
            }
            is ImportExportManager.ImportResult.NeedsPassword -> {
                _pendingPasswordImport.value = PendingPasswordImport(
                    envelope = result.envelope,
                    note = result.note,
                    expiresAtMillis = result.expiresAtMillis
                )
            }
            is ImportExportManager.ImportResult.Error -> {
                showSnackbar(result.message)
            }
        }
    }

    fun submitPasswordForImport(password: String) {
        val pending = _pendingPasswordImport.value ?: return
        importFromText(pending.envelope.toString(), password)
    }

    fun cancelPasswordImport() {
        _pendingPasswordImport.value = null
    }

    fun importFromCloudUrl(url: String) {
        repository.updateSettings(settings.value.copy(cloudImportUrl = url.trim()))
        viewModelScope.launch {
            val result = ImportExportManager.fetchFromHttpsUrl(url)
            result.onSuccess { body ->
                importFromText(body)
            }.onFailure { err ->
                showSnackbar(err.message ?: "Cloud import failed")
            }
        }
    }

    fun exportCopyLink(profile: TunnelProfile, includeCredentials: Boolean) {
        val content = if (profile.type == ProfileType.V2RAY) {
            V2RayParser.exportLink(profile.name, profile.v2rayConfig, includeCredentials)
        } else {
            val json = ImportExportManager.exportProfileContent(profile, includeCredentials)
            val b64 = android.util.Base64.encodeToString(
                json.toByteArray(Charsets.UTF_8),
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
            )
            "mytunnel://$b64"
        }
        ImportExportManager.copyToClipboard(app, profile.name, content)
        showSnackbar("Link copied to clipboard")
    }

    fun exportSaveFile(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?
    ) {
        val content = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = includeCredentials,
            password = password,
            note = note,
            expiresAtMillis = expiresAtMillis
        )
        val status = ImportExportManager.saveMyTunnelFile(app, profile.name, content)
        showSnackbar(status)
    }

    fun exportShare(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?
    ) {
        val content = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = includeCredentials,
            password = password,
            note = note,
            expiresAtMillis = expiresAtMillis
        )
        ImportExportManager.shareText(app, "${profile.name}.mytunnel", content)
    }

    fun loadInstalledApps() {
        if (_installedApps.value.isNotEmpty()) return
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = app.packageManager
                val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                installed
                    .filter { it.packageName != app.packageName }
                    .map { info ->
                        InstalledAppInfo(
                            packageName = info.packageName,
                            label = pm.getApplicationLabel(info).toString()
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }
            _installedApps.value = apps
        }
    }

    fun showSnackbar(message: String) {
        _snackbarMessage.value = message
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}
