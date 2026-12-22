package com.example.ui

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.MyTunnelApp
import com.example.cloud.CloudConfigRecord
import com.example.cloud.CloudDiagnosticReport
import com.example.cloud.CloudErrorCode
import com.example.cloud.CloudExportOptions
import com.example.cloud.CloudResult
import com.example.cloud.CloudServerProfile
import com.example.cloud.CloudService
import com.example.cloud.NeedsCloudPasswordException
import com.example.cloud.UploadedProfileReceipt
import com.example.data.ImportExportManager
import com.example.data.ProfileRepository
import com.example.model.AppSettings
import com.example.model.ChangelogEntry
import com.example.model.CloudNoticeInfo
import com.example.model.ConnectionState
import com.example.model.HostKeyWarning
import com.example.model.InstalledAppInfo
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.ProfileLockFlags
import com.example.model.ProfileType
import com.example.model.TrafficSnapshot
import com.example.model.TunnelProfile
import com.example.model.UpdateReleaseInfo
import com.example.tunnel.TunnelRuntimeState
import com.example.util.AppIntegrityCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class AppScreen {
    HOME,
    EDIT,
    SETTINGS,
    LOGS,
    CLOUD_SERVICES,
    CLOUD_DIAGNOSTICS,
    CHANGELOG
}

data class PendingPasswordImport(
    val envelope: JSONObject? = null,
    val cloudImported: CloudResult.ConfigImported? = null,
    val cloudServer: CloudServerProfile? = null,
    val note: String = "",
    val expiresAtMillis: Long? = null
)

class TunnelViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MyTunnelApp
    val repository: ProfileRepository = app.repository
    val cloudService: CloudService = app.cloudService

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
    val changelog: StateFlow<List<ChangelogEntry>> = repository.changelog

    val cloudServers: StateFlow<List<CloudServerProfile>> = cloudService.servers
    val cloudRecords: StateFlow<List<CloudConfigRecord>> = cloudService.records
    val cloudDiagnostics: StateFlow<CloudDiagnosticReport> = cloudService.diagnostics
    val deviceId: String
        get() = cloudService.deviceId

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

    private val _cloudBusy = MutableStateFlow(false)
    val cloudBusy: StateFlow<Boolean> = _cloudBusy.asStateFlow()

    private val _uploadedReceipt = MutableStateFlow<UploadedProfileReceipt?>(null)
    val uploadedReceipt: StateFlow<UploadedProfileReceipt?> = _uploadedReceipt.asStateFlow()

    private val _updateDialogInfo = MutableStateFlow<UpdateReleaseInfo?>(null)
    val updateDialogInfo: StateFlow<UpdateReleaseInfo?> = _updateDialogInfo.asStateFlow()

    private val _activeNotice = MutableStateFlow<CloudNoticeInfo?>(null)
    val activeNotice: StateFlow<CloudNoticeInfo?> = _activeNotice.asStateFlow()

    private val _integrityStatus = MutableStateFlow(AppIntegrityCheck.verify(application))
    val integrityStatus: StateFlow<AppIntegrityCheck.IntegrityStatus> = _integrityStatus.asStateFlow()

    init {
        repository.getActiveProfile()?.let {
            _selectedTab.value = it.type
        }
    }

    fun isConnectedOrBusy(): Boolean =
        connectionState.value != ConnectionState.DISCONNECTED

    fun verifyIntegrityNow(): AppIntegrityCheck.IntegrityStatus {
        val status = AppIntegrityCheck.verify(app)
        _integrityStatus.value = status
        return status
    }

    fun navigateTo(screen: AppScreen) {
        _currentScreen.value = screen
    }

    fun goBack() {
        val next = when (_currentScreen.value) {
            AppScreen.CLOUD_DIAGNOSTICS -> AppScreen.CLOUD_SERVICES
            AppScreen.CLOUD_SERVICES, AppScreen.CHANGELOG -> AppScreen.SETTINGS
            else -> AppScreen.HOME
        }
        _currentScreen.value = next
        if (next == AppScreen.HOME) {
            _editingProfile.value = null
        }
    }

    fun selectProtocolTab(type: ProfileType) {
        _selectedTab.value = type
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
        if (_editingProfile.value?.lockFlags?.disableEditing == true) {
            showSnackbar("Editing is disabled on this locked profile")
            return
        }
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
        val active = repository.getActiveProfile()
        if (active?.lockFlags?.disableEditing == true) {
            showSnackbar("Locked profile cannot be reset")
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
        cloudService.cloudRepo.clearAll()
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
        when (val result = ImportExportManager.parseImportText(raw, password, currentDeviceId = deviceId)) {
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
        if (pending.envelope != null) {
            importFromText(pending.envelope.toString(), password)
            return
        }
        val imported = pending.cloudImported ?: return
        applyCloudImportedResult(imported, pending.cloudServer, password)
    }

    fun cancelPasswordImport() {
        _pendingPasswordImport.value = null
    }

    fun importFromCloudCode(code: String) {
        val trimmed = code.trim()
        if (trimmed.isBlank()) {
            showSnackbar(CloudErrorCode.INVALID_CODE.defaultMessage)
            return
        }
        if (cloudService.activeServer() == null) {
            showSnackbar("Configure a MyTunnel cloud server in Settings > Cloud Services first")
            return
        }
        viewModelScope.launch {
            _cloudBusy.value = true
            try {
                when (val res = cloudService.importByCode(trimmed)) {
                    is CloudResult.ConfigImported -> {
                        applyCloudImportedResult(res, cloudService.activeServer(), null)
                    }
                    is CloudResult.PasswordRequired -> {
                        val imported = CloudResult.ConfigImported(
                            rawPayloadJson = res.encryptedEnvelopeJson,
                            encrypted = true,
                            cloudCode = res.cloudCode,
                            note = res.note,
                            expiresAtMillis = res.expiresAtMillis,
                            allowedDeviceIds = res.allowedDeviceIds,
                            lockFlags = res.lockFlags,
                            signatureVerified = res.signatureVerified,
                            serverTimeMillis = System.currentTimeMillis(),
                            diagnostics = cloudDiagnostics.value
                        )
                        _pendingPasswordImport.value = PendingPasswordImport(
                            cloudImported = imported,
                            cloudServer = cloudService.activeServer(),
                            note = res.note,
                            expiresAtMillis = res.expiresAtMillis
                        )
                    }
                    is CloudResult.Error -> showSnackbar(res.message)
                    else -> Unit
                }
            } finally {
                _cloudBusy.value = false
            }
        }
    }

    fun importFromCloudUrl(url: String) {
        val trimmed = url.trim()
        repository.updateSettings(settings.value.copy(cloudImportUrl = trimmed))
        viewModelScope.launch {
            _cloudBusy.value = true
            try {
                when (val res = cloudService.importFromUrl(trimmed, cloudService.activeServer()?.allowInsecureDevHttp ?: false)) {
                    is CloudResult.ConfigImported -> {
                        applyCloudImportedResult(res, cloudService.activeServer(), null)
                    }
                    is CloudResult.Error -> {
                        // Fall back to plain HTTPS config fetch if direct file URL wasn't JSON cloud envelope
                        val direct = ImportExportManager.fetchFromHttpsUrl(trimmed)
                        direct.onSuccess { body ->
                            importFromText(body)
                        }.onFailure {
                            showSnackbar(res.message)
                        }
                    }
                    else -> Unit
                }
            } finally {
                _cloudBusy.value = false
            }
        }
    }

    private fun applyCloudImportedResult(
        res: CloudResult.ConfigImported,
        server: CloudServerProfile?,
        password: String?
    ) {
        val decoded = cloudService.decodeAndApplyEnvelope(res, server, password)
        decoded.onSuccess { applied ->
            applied.profiles.forEach { profile ->
                repository.upsertProfile(profile, setActive = true)
                _selectedTab.value = profile.type
            }
            _pendingPasswordImport.value = null
            val sigTag = if (res.signatureVerified) " (verified)" else ""
            TunnelRuntimeState.log(
                "Cloud import ${res.cloudCode.ifBlank { "URL" }}$sigTag: ${applied.profiles.size} profile(s)",
                LogLevel.SUCCESS
            )
            showSnackbar("Imported ${applied.profiles.size} profile(s) from cloud")
        }.onFailure { err ->
            if (err is NeedsCloudPasswordException) {
                _pendingPasswordImport.value = PendingPasswordImport(
                    cloudImported = err.imported,
                    cloudServer = server,
                    note = err.imported.note,
                    expiresAtMillis = err.imported.expiresAtMillis
                )
            } else {
                showSnackbar(err.message ?: CloudErrorCode.UNSUPPORTED_FORMAT.defaultMessage)
            }
        }
    }

    fun exportToCloud(profile: TunnelProfile, options: CloudExportOptions) {
        if (profile.lockFlags.disableSharing) {
            showSnackbar("Re-sharing is disabled on this locked profile")
            return
        }
        if (cloudService.activeServer() == null) {
            showSnackbar("Configure a MyTunnel cloud server in Settings > Cloud Services first")
            return
        }
        viewModelScope.launch {
            _cloudBusy.value = true
            try {
                when (val res = cloudService.exportProfile(profile, options)) {
                    is CloudResult.ConfigUploaded -> {
                        _uploadedReceipt.value = UploadedProfileReceipt(
                            code = res.code,
                            shareUrl = res.shareUrl,
                            expiresAtMillis = res.expiresAtMillis
                        )
                        TunnelRuntimeState.log(
                            "Uploaded profile \"${profile.name}\" · code=${res.code}",
                            LogLevel.SUCCESS
                        )
                        showSnackbar("Cloud code: ${res.code}")
                    }
                    is CloudResult.Error -> showSnackbar(res.message)
                    else -> Unit
                }
            } finally {
                _cloudBusy.value = false
            }
        }
    }

    fun clearUploadedReceipt() {
        _uploadedReceipt.value = null
    }

    fun exportCopyLink(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String? = null,
        note: String = "",
        expiresAtMillis: Long? = null,
        lockFlags: ProfileLockFlags = ProfileLockFlags()
    ) {
        if (profile.lockFlags.disableSharing) {
            showSnackbar("Re-sharing is disabled on this locked profile")
            return
        }
        val content = ImportExportManager.buildShareLink(
            profile = profile,
            includeCredentials = includeCredentials,
            password = password,
            note = note,
            expiresAtMillis = expiresAtMillis,
            lockFlags = lockFlags
        )
        ImportExportManager.copyToClipboard(app, profile.name, content)
        showSnackbar("Link copied to clipboard")
    }

    fun exportSaveFile(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags = ProfileLockFlags(),
        allowedDeviceIds: List<String> = emptyList()
    ) {
        if (profile.lockFlags.disableSharing) {
            showSnackbar("Re-sharing is disabled on this locked profile")
            return
        }
        val content = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = includeCredentials,
            password = password,
            note = note,
            expiresAtMillis = expiresAtMillis,
            lockFlags = lockFlags,
            allowedDeviceIds = allowedDeviceIds
        )
        val status = ImportExportManager.saveConfigFile(app, profile.name, content)
        showSnackbar(status)
    }

    fun exportShare(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String?,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags = ProfileLockFlags(),
        allowedDeviceIds: List<String> = emptyList()
    ) {
        if (profile.lockFlags.disableSharing) {
            showSnackbar("Re-sharing is disabled on this locked profile")
            return
        }
        val content = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = includeCredentials,
            password = password,
            note = note,
            expiresAtMillis = expiresAtMillis,
            lockFlags = lockFlags,
            allowedDeviceIds = allowedDeviceIds
        )
        ImportExportManager.shareText(app, "${profile.name}${ImportExportManager.CONFIG_EXTENSION}", content)
    }

    fun saveCloudServer(server: CloudServerProfile) {
        val url = server.url.trim()
        if (url.isBlank()) {
            showSnackbar("Enter the cloud server URL")
            return
        }
        if (!url.startsWith("https://", ignoreCase = true) && !server.allowInsecureDevHttp) {
            showSnackbar(CloudErrorCode.INSECURE_TRANSPORT.defaultMessage)
            return
        }
        cloudService.cloudRepo.upsertServer(server.copy(url = url), makeActive = true)
        repository.updateSettings(
            settings.value.copy(
                cloudImportUrl = url,
                cloudServerLocked = server.isLocked
            )
        )
        showSnackbar("Cloud server saved")
        testCloudConnection(server.id)
    }

    fun selectCloudServer(serverId: String) {
        cloudService.cloudRepo.selectActiveServer(serverId)
        cloudService.activeServer()?.let { active ->
            repository.updateSettings(
                settings.value.copy(
                    cloudImportUrl = active.url,
                    cloudServerLocked = active.isLocked
                )
            )
        }
    }

    fun removeCloudServer(serverId: String) {
        cloudService.cloudRepo.removeServer(serverId)
        val active = cloudService.activeServer()
        repository.updateSettings(
            settings.value.copy(
                cloudImportUrl = active?.url.orEmpty(),
                cloudServerLocked = active?.isLocked ?: false
            )
        )
        showSnackbar("Cloud server removed")
    }

    fun testCloudConnection(serverId: String? = null) {
        viewModelScope.launch {
            _cloudBusy.value = true
            try {
                when (val res = cloudService.testConnection(serverId)) {
                    is CloudResult.ConnectionTested -> {
                        showSnackbar("Connected: ${res.serverName} (${res.configCount} configs)")
                    }
                    is CloudResult.Error -> showSnackbar(res.message)
                    else -> Unit
                }
            } finally {
                _cloudBusy.value = false
            }
        }
    }

    fun refreshCloudServer(serverId: String? = null) {
        testCloudConnection(serverId)
        checkUpdatesAndNotices(manual = false)
    }

    fun checkUpdatesAndNotices(manual: Boolean) {
        val active = cloudService.activeServer()
        if (active == null) {
            if (manual) showSnackbar("Configure a MyTunnel cloud server in Settings > Cloud Services first")
            return
        }
        val now = System.currentTimeMillis()
        if (!manual) {
            val lastChecked = repository.getLastUpdateCheckMillis()
            if (lastChecked > 0L && now - lastChecked < TimeUnit.HOURS.toMillis(12)) {
                return
            }
        }
        viewModelScope.launch {
            val updRes = cloudService.fetchUpdates()
            repository.setLastUpdateCheckMillis(System.currentTimeMillis())
            updRes.onSuccess { info ->
                if (info != null) {
                    repository.recordChangelogFromUpdate(info)
                    val dismissed = repository.getDismissedUpdateVersionCode()
                    if (info.versionCode > BuildConfig.VERSION_CODE &&
                        (manual || info.versionCode > dismissed)
                    ) {
                        _updateDialogInfo.value = info
                    } else if (manual) {
                        showSnackbar("You are on the latest version (v${BuildConfig.VERSION_NAME})")
                    }
                } else if (manual) {
                    showSnackbar("No update info available from server")
                }
            }.onFailure { err ->
                if (manual) showSnackbar(err.message ?: "Update check failed")
            }

            cloudService.fetchNotice().onSuccess { notice ->
                if (notice != null && !repository.isNoticeShown(notice.id)) {
                    _activeNotice.value = notice
                }
            }
        }
    }

    fun dismissUpdateDialog(rememberForVersion: Boolean) {
        val current = _updateDialogInfo.value
        if (rememberForVersion && current != null) {
            repository.setDismissedUpdateVersionCode(current.versionCode)
        }
        _updateDialogInfo.value = null
    }

    fun dismissNotice() {
        val notice = _activeNotice.value ?: return
        repository.markNoticeShown(notice.id)
        _activeNotice.value = null
    }

    fun copyDeviceId() {
        ImportExportManager.copyToClipboard(app, "MyTunnel Device ID", deviceId)
        showSnackbar("Device ID copied")
    }

    fun copyText(label: String, value: String) {
        ImportExportManager.copyToClipboard(app, label, value)
        showSnackbar("$label copied")
    }

    fun copyDiagnosticsReport() {
        ImportExportManager.copyToClipboard(
            app,
            "MyTunnel Cloud Diagnostics",
            cloudDiagnostics.value.toRedactedReportText()
        )
        showSnackbar("Redacted diagnostics copied")
    }

    fun shareDiagnosticsReport() {
        ImportExportManager.shareText(
            app,
            "MyTunnel Diagnostics",
            cloudDiagnostics.value.toRedactedReportText()
        )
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
