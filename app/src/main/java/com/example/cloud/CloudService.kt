package com.example.cloud

import com.example.data.ImportExportManager
import com.example.model.CloudNoticeInfo
import com.example.model.TunnelProfile
import com.example.model.UpdateReleaseInfo
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Main interface for all MyTunnel Cloud operations (Section 19.1).
 * Coordinates CloudApiClient, CloudConfigRepository, CloudCryptoManager,
 * MyTunnelCloudProvider, and the isolated OneSSHCompatibilityProvider.
 */
class CloudService(
    val cloudRepo: CloudConfigRepository,
    private val apiClient: CloudApiClient = CloudApiClient()
) {
    val servers: StateFlow<List<CloudServerProfile>> = cloudRepo.servers
    val records: StateFlow<List<CloudConfigRecord>> = cloudRepo.records
    val diagnostics: StateFlow<CloudDiagnosticReport> = cloudRepo.diagnostics

    val deviceId: String
        get() = cloudRepo.installationDeviceId

    fun activeServer(): CloudServerProfile? = cloudRepo.getActiveServer()

    fun providerFor(server: CloudServerProfile): CloudProvider = when (server.providerType) {
        CloudProviderType.MYTUNNEL -> MyTunnelCloudProvider(server, deviceId, apiClient)
        CloudProviderType.ONESSH_COMPAT -> OneSSHCompatibilityProvider(server)
    }

    suspend fun testConnection(serverId: String? = null): CloudResult {
        val server = (if (serverId != null) servers.value.firstOrNull { it.id == serverId } else activeServer())
            ?: return CloudResult.Error(CloudErrorCode.SERVER_UNAVAILABLE, "No cloud server configured")

        val provider = providerFor(server)
        val result = provider.testConnection()
        val now = System.currentTimeMillis()

        when (result) {
            is CloudResult.ConnectionTested -> {
                val authStatus = when {
                    server.bearerToken.isNotBlank() -> AuthHealthStatus.AUTHENTICATED
                    result.authRequired -> AuthHealthStatus.TOKEN_NOT_SET
                    else -> AuthHealthStatus.AUTHENTICATED
                }
                cloudRepo.upsertServer(
                    server.copy(
                        connectionStatus = ConnectionHealthStatus.REACHABLE,
                        authStatus = authStatus,
                        lastSuccessfulConnectionMillis = now,
                        lastSyncMillis = now,
                        configCount = result.configCount,
                        importAvailable = true,
                        exportAvailable = !result.authRequired || server.bearerToken.isNotBlank(),
                        reportedServerName = result.serverName,
                        reportedServerVersion = result.serverVersion
                    ),
                    makeActive = server.isActive
                )
                cloudRepo.updateDiagnostics(result.diagnostics)
            }
            is CloudResult.Error -> {
                val nextConn = if (result.code == CloudErrorCode.PROVIDER_DISABLED) {
                    ConnectionHealthStatus.DISABLED
                } else {
                    ConnectionHealthStatus.UNREACHABLE
                }
                val nextAuth = when (result.code) {
                    CloudErrorCode.PROVIDER_DISABLED -> AuthHealthStatus.DISABLED
                    CloudErrorCode.AUTH_FAILED -> AuthHealthStatus.AUTH_FAILED
                    else -> server.authStatus
                }
                cloudRepo.upsertServer(
                    server.copy(
                        connectionStatus = nextConn,
                        authStatus = nextAuth,
                        importAvailable = false,
                        exportAvailable = false
                    ),
                    makeActive = server.isActive
                )
                result.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
            }
            else -> Unit
        }
        return result
    }

    suspend fun importByCode(
        code: String,
        serverId: String? = null,
        password: String? = null
    ): CloudResult {
        val server = (if (serverId != null) servers.value.firstOrNull { it.id == serverId } else activeServer())
            ?: return CloudResult.Error(CloudErrorCode.SERVER_UNAVAILABLE, "Configure a MyTunnel cloud server in Settings first")

        val provider = providerFor(server)
        val result = provider.importConfig(code)
        (result as? CloudResult.ConfigImported)?.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
        (result as? CloudResult.Error)?.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
        return result
    }

    suspend fun importFromUrl(url: String, allowInsecureDevHttp: Boolean = false): CloudResult {
        val active = activeServer()
        val tempServer = if (active != null) {
            active.copy(url = url.trim(), allowInsecureDevHttp = active.allowInsecureDevHttp || allowInsecureDevHttp)
        } else {
            CloudServerProfile(
                id = "adhoc",
                name = "Cloud URL",
                url = url.trim(),
                allowInsecureDevHttp = allowInsecureDevHttp
            )
        }
        val provider = providerFor(tempServer)
        val result = provider.importFromUrl(url.trim())
        (result as? CloudResult.ConfigImported)?.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
        (result as? CloudResult.Error)?.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
        return result
    }

    suspend fun exportProfile(
        profile: TunnelProfile,
        options: CloudExportOptions,
        serverId: String? = null
    ): CloudResult {
        val server = (if (serverId != null) servers.value.firstOrNull { it.id == serverId } else activeServer())
            ?: return CloudResult.Error(CloudErrorCode.SERVER_UNAVAILABLE, "Configure a MyTunnel cloud server in Settings first")

        val provider = providerFor(server)
        val result = if (provider is MyTunnelCloudProvider) {
            provider.exportConfigWithOptions(profile, options)
        } else {
            provider.exportConfig(profile)
        }
        when (result) {
            is CloudResult.ConfigUploaded -> {
                cloudRepo.updateDiagnostics(result.diagnostics)
                val now = System.currentTimeMillis()
                cloudRepo.upsertServer(
                    server.copy(
                        lastSuccessfulConnectionMillis = now,
                        lastSyncMillis = now,
                        configCount = server.configCount + 1,
                        authStatus = AuthHealthStatus.AUTHENTICATED
                    ),
                    makeActive = server.isActive
                )
            }
            is CloudResult.Error -> {
                if (result.code == CloudErrorCode.AUTH_FAILED) {
                    cloudRepo.upsertServer(
                        server.copy(authStatus = AuthHealthStatus.AUTH_FAILED),
                        makeActive = server.isActive
                    )
                }
                result.diagnostics?.let { cloudRepo.updateDiagnostics(it) }
            }
            else -> Unit
        }
        return result
    }

    fun decodeAndApplyEnvelope(
        imported: CloudResult.ConfigImported,
        server: CloudServerProfile?,
        password: String?
    ): Result<ImportedCloudProfileResult> {
        val rawText = if (imported.encrypted || isEncryptedJson(imported.rawPayloadJson)) {
            if (password.isNullOrBlank()) {
                return Result.failure(NeedsCloudPasswordException(imported))
            }
            try {
                CloudCryptoManager.decryptWithPasswordSigned(JSONObject(imported.rawPayloadJson), password)
            } catch (_: Exception) {
                return Result.failure(IllegalArgumentException(CloudErrorCode.DECRYPTION_FAILED.defaultMessage))
            }
        } else {
            imported.rawPayloadJson
        }

        val parsed = ImportExportManager.parseImportText(rawText, password)
        return when (parsed) {
            is ImportExportManager.ImportResult.Success -> {
                val baseList = parsed.info.profiles
                val applied = baseList.map { prof ->
                    prof.copy(
                        isLocked = imported.lockFlags.hideCredentials ||
                            imported.lockFlags.disableEditing ||
                            imported.lockFlags.disableSharing ||
                            imported.lockFlags.requireMobileData ||
                            imported.expiresAtMillis != null,
                        lockFlags = imported.lockFlags,
                        expiresAtMillis = imported.expiresAtMillis ?: prof.expiresAtMillis,
                        profileNote = imported.note.ifBlank { prof.profileNote },
                        cloudConfigCode = imported.cloudCode,
                        cloudServerId = server?.id.orEmpty()
                    )
                }
                val first = applied.firstOrNull()
                val rec = CloudConfigRecord(
                    id = first?.id.orEmpty(),
                    cloudCode = imported.cloudCode,
                    serverId = server?.id.orEmpty(),
                    serverName = server?.name ?: "Cloud",
                    profileId = first?.id.orEmpty(),
                    profileName = first?.name ?: "Cloud Profile",
                    note = imported.note,
                    importedAtMillis = System.currentTimeMillis(),
                    expiresAtMillis = imported.expiresAtMillis,
                    allowedDeviceIds = imported.allowedDeviceIds,
                    lockFlags = imported.lockFlags,
                    signatureVerified = imported.signatureVerified,
                    encrypted = imported.encrypted
                )
                if (imported.cloudCode.isNotBlank()) {
                    cloudRepo.upsertRecord(rec)
                }
                Result.success(ImportedCloudProfileResult(applied, rec))
            }
            is ImportExportManager.ImportResult.NeedsPassword ->
                Result.failure(NeedsCloudPasswordException(imported))
            is ImportExportManager.ImportResult.Error ->
                Result.failure(IllegalArgumentException(parsed.message))
        }
    }

    suspend fun fetchUpdates(): Result<UpdateReleaseInfo?> {
        val server = activeServer() ?: return Result.success(null)
        if (server.providerType != CloudProviderType.MYTUNNEL) return Result.success(null)
        return MyTunnelCloudProvider(server, deviceId, apiClient).fetchUpdateInfo()
    }

    suspend fun fetchNotice(): Result<CloudNoticeInfo?> {
        val server = activeServer() ?: return Result.success(null)
        if (server.providerType != CloudProviderType.MYTUNNEL) return Result.success(null)
        return MyTunnelCloudProvider(server, deviceId, apiClient).fetchNotice()
    }

    private fun isEncryptedJson(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return false
        return try {
            JSONObject(trimmed).optBoolean("enc", false)
        } catch (_: Exception) {
            false
        }
    }
}

class NeedsCloudPasswordException(
    val imported: CloudResult.ConfigImported
) : Exception(CloudErrorCode.NEEDS_PASSWORD.defaultMessage)
