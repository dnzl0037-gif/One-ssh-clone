package com.example.cloud

import com.example.model.ProfileLockFlags
import com.example.model.TunnelProfile

enum class CloudProviderType(val id: String, val label: String) {
    MYTUNNEL("mytunnel", "MyTunnel Cloud"),
    ONESSH_COMPAT("onessh_compat", "OneSSH Compatibility (Disabled)");

    companion object {
        fun fromId(id: String): CloudProviderType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MYTUNNEL
    }
}

enum class ConnectionHealthStatus(val label: String) {
    UNKNOWN("Not tested"),
    REACHABLE("Reachable"),
    UNREACHABLE("Unreachable"),
    DISABLED("Disabled")
}

enum class AuthHealthStatus(val label: String) {
    UNKNOWN("Unknown"),
    AUTHENTICATED("Authenticated"),
    TOKEN_NOT_SET("Token not set"),
    AUTH_FAILED("Authentication failed"),
    DISABLED("Disabled")
}

data class CloudServerProfile(
    val id: String,
    val name: String,
    val url: String,
    val providerType: CloudProviderType = CloudProviderType.MYTUNNEL,
    val bearerToken: String = "",
    val allowInsecureDevHttp: Boolean = false,
    val isActive: Boolean = false,
    val isLocked: Boolean = false,
    val specAuthorized: Boolean = false,
    val connectionStatus: ConnectionHealthStatus = ConnectionHealthStatus.UNKNOWN,
    val authStatus: AuthHealthStatus = AuthHealthStatus.UNKNOWN,
    val lastSuccessfulConnectionMillis: Long? = null,
    val lastSyncMillis: Long? = null,
    val configCount: Int = 0,
    val importAvailable: Boolean = false,
    val exportAvailable: Boolean = false,
    val reportedServerName: String = "",
    val reportedServerVersion: String = ""
)

data class CloudConfigRecord(
    val id: String,
    val cloudCode: String,
    val serverId: String,
    val serverName: String,
    val profileId: String,
    val profileName: String,
    val note: String = "",
    val importedAtMillis: Long,
    val expiresAtMillis: Long? = null,
    val allowedDeviceIds: List<String> = emptyList(),
    val lockFlags: ProfileLockFlags = ProfileLockFlags(),
    val signatureVerified: Boolean = false,
    val encrypted: Boolean = false
)

data class CloudExportOptions(
    val includeCredentials: Boolean = true,
    val password: String? = null,
    val note: String = "",
    val expiresAtMillis: Long? = null,
    val allowedDeviceIds: List<String> = emptyList(),
    val lockFlags: ProfileLockFlags = ProfileLockFlags()
)

data class CloudDiagnosticReport(
    val serverDomain: String = "Not configured",
    val dnsResult: String = "Not run",
    val tlsResult: String = "Not run",
    val httpStatusCode: Int? = null,
    val endpointContacted: String = "—",
    val durationMs: Long? = null,
    val responseContentType: String = "—",
    val schemaValidationResult: String = "Not run",
    val authResult: String = "Not run",
    val lastSuccessfulRequestMillis: Long? = null,
    val recordedAtMillis: Long = System.currentTimeMillis(),
    val errorSummary: String = ""
) {
    fun toRedactedReportText(): String = buildString {
        appendLine("MyTunnel Cloud Diagnostics Report")
        appendLine("Recorded: $recordedAtMillis")
        appendLine("Server domain: $serverDomain")
        appendLine("DNS resolution: $dnsResult")
        appendLine("TLS connection: $tlsResult")
        appendLine("Endpoint: $endpointContacted")
        appendLine("HTTP status: ${httpStatusCode ?: "—"}")
        appendLine("Duration: ${durationMs?.let { "${it} ms" } ?: "—"}")
        appendLine("Content-Type: $responseContentType")
        appendLine("Schema validation: $schemaValidationResult")
        appendLine("Authentication: $authResult")
        appendLine("Last successful request: ${lastSuccessfulRequestMillis ?: "Never"}")
        if (errorSummary.isNotBlank()) {
            appendLine("Summary: $errorSummary")
        }
        appendLine("Note: All tokens, passwords, private keys, and secrets are redacted.")
    }
}

enum class CloudErrorCode(val defaultMessage: String) {
    INVALID_CODE("Invalid cloud code."),
    NOT_FOUND("Configuration not found."),
    SERVER_UNAVAILABLE("Cloud server unavailable."),
    AUTH_FAILED("Authentication failed."),
    EXPIRED("Configuration expired."),
    INVALID_SIGNATURE("Invalid signature."),
    UNSUPPORTED_FORMAT("Unsupported configuration format."),
    DEVICE_NOT_AUTHORISED("Device not authorised."),
    DECRYPTION_FAILED("Configuration could not be decrypted."),
    INSECURE_TRANSPORT("Only HTTPS connections are allowed unless development HTTP mode is enabled."),
    PROVIDER_DISABLED("OneSSH compatibility adapter is disabled until an authorised API specification and credentials are supplied."),
    NEEDS_PASSWORD("Password required to decrypt configuration.")
}

sealed class CloudResult {
    data class ConnectionTested(
        val serverName: String,
        val serverVersion: String,
        val configCount: Int,
        val authRequired: Boolean,
        val serverTimeMillis: Long,
        val diagnostics: CloudDiagnosticReport
    ) : CloudResult()

    data class ConfigImported(
        val rawPayloadJson: String,
        val encrypted: Boolean,
        val cloudCode: String,
        val note: String,
        val expiresAtMillis: Long?,
        val allowedDeviceIds: List<String>,
        val lockFlags: ProfileLockFlags,
        val signatureVerified: Boolean,
        val serverTimeMillis: Long,
        val diagnostics: CloudDiagnosticReport
    ) : CloudResult()

    data class ConfigUploaded(
        val code: String,
        val id: String,
        val shareUrl: String,
        val expiresAtMillis: Long?,
        val signature: String,
        val diagnostics: CloudDiagnosticReport
    ) : CloudResult()

    data class ConfigStatus(
        val exists: Boolean,
        val code: String,
        val expired: Boolean,
        val expiresAtMillis: Long?,
        val deviceRestricted: Boolean,
        val signatureValid: Boolean,
        val serverTimeMillis: Long,
        val diagnostics: CloudDiagnosticReport
    ) : CloudResult()

    data class PasswordRequired(
        val encryptedEnvelopeJson: String,
        val cloudCode: String,
        val note: String,
        val expiresAtMillis: Long?,
        val allowedDeviceIds: List<String>,
        val lockFlags: ProfileLockFlags,
        val signatureVerified: Boolean
    ) : CloudResult()

    data class Error(
        val code: CloudErrorCode,
        val message: String = code.defaultMessage,
        val diagnostics: CloudDiagnosticReport? = null
    ) : CloudResult()
}

data class UploadedProfileReceipt(
    val code: String,
    val shareUrl: String,
    val expiresAtMillis: Long?
)

data class ImportedCloudProfileResult(
    val profiles: List<TunnelProfile>,
    val record: CloudConfigRecord
)
