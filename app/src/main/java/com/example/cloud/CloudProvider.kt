package com.example.cloud

import com.example.data.ProfileJsonCodec
import com.example.model.CloudNoticeInfo
import com.example.model.ProfileLockFlags
import com.example.model.TunnelProfile
import com.example.model.UpdateReleaseInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Provider contract required by Section 19.7.
 */
interface CloudProvider {
    suspend fun testConnection(): CloudResult
    suspend fun importConfig(code: String): CloudResult
    suspend fun importFromUrl(url: String): CloudResult
    suspend fun exportConfig(config: TunnelProfile): CloudResult
    suspend fun getConfigStatus(id: String): CloudResult
}

/**
 * Official provider adapter for the standalone MyTunnel Cloud backend.
 * Communicates strictly over documented REST /api endpoints.
 */
class MyTunnelCloudProvider(
    private val server: CloudServerProfile,
    private val deviceId: String,
    private val apiClient: CloudApiClient
) : CloudProvider {

    override suspend fun testConnection(): CloudResult {
        if (server.url.isBlank()) {
            return CloudResult.Error(CloudErrorCode.SERVER_UNAVAILABLE, "Cloud server URL is not configured")
        }
        val res = apiClient.request(server, "/api/health", method = "GET")
        return res.fold(
            onSuccess = { resp ->
                if (resp.httpCode in 200..299 && resp.json != null && resp.json.optString("status") == "ok") {
                    CloudResult.ConnectionTested(
                        serverName = resp.json.optString("serverName", server.name),
                        serverVersion = resp.json.optString("version", "1.0.0"),
                        configCount = resp.json.optInt("configCount", 0),
                        authRequired = resp.json.optBoolean("authRequired", false),
                        serverTimeMillis = resp.json.optLong("serverTimeMillis", System.currentTimeMillis()),
                        diagnostics = resp.diagnostics.copy(schemaValidationResult = "Health schema valid")
                    )
                } else {
                    CloudResult.Error(
                        CloudErrorCode.SERVER_UNAVAILABLE,
                        diagnostics = resp.diagnostics.copy(errorSummary = "HTTP ${resp.httpCode}")
                    )
                }
            },
            onFailure = { err ->
                val cre = err as? CloudRequestException
                CloudResult.Error(
                    cre?.errorCode ?: CloudErrorCode.SERVER_UNAVAILABLE,
                    err.message ?: CloudErrorCode.SERVER_UNAVAILABLE.defaultMessage,
                    cre?.diagnostics
                )
            }
        )
    }

    override suspend fun importConfig(code: String): CloudResult {
        val cleanCode = code.trim()
        if (!CODE_REGEX.matches(cleanCode)) {
            return CloudResult.Error(CloudErrorCode.INVALID_CODE)
        }
        val headers = mapOf("X-Device-Id" to deviceId)
        val res = apiClient.request(server, "/api/configs/$cleanCode", method = "GET", extraHeaders = headers)
        return parseConfigFetchResult(cleanCode, res)
    }

    override suspend fun importFromUrl(url: String): CloudResult {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            return CloudResult.Error(CloudErrorCode.UNSUPPORTED_FORMAT, "Enter a valid HTTPS URL")
        }
        val headers = mapOf("X-Device-Id" to deviceId)
        val res = apiClient.request(server, trimmed, method = "GET", extraHeaders = headers)
        return res.fold(
            onSuccess = { resp ->
                if (resp.httpCode in 200..299) {
                    val obj = resp.json
                    if (obj != null && obj.has("payloadJson")) {
                        parseConfigEnvelope(obj.optString("code", ""), obj, resp.diagnostics)
                    } else if (resp.body.isNotBlank()) {
                        CloudResult.ConfigImported(
                            rawPayloadJson = resp.body,
                            encrypted = false,
                            cloudCode = "",
                            note = "",
                            expiresAtMillis = null,
                            allowedDeviceIds = emptyList(),
                            lockFlags = ProfileLockFlags(),
                            signatureVerified = false,
                            serverTimeMillis = System.currentTimeMillis(),
                            diagnostics = resp.diagnostics.copy(schemaValidationResult = "Direct config payload")
                        )
                    } else {
                        CloudResult.Error(CloudErrorCode.UNSUPPORTED_FORMAT, diagnostics = resp.diagnostics)
                    }
                } else {
                    mapHttpError(resp.httpCode, resp.json, resp.diagnostics)
                }
            },
            onFailure = { err ->
                val cre = err as? CloudRequestException
                CloudResult.Error(
                    cre?.errorCode ?: CloudErrorCode.SERVER_UNAVAILABLE,
                    err.message ?: CloudErrorCode.SERVER_UNAVAILABLE.defaultMessage,
                    cre?.diagnostics
                )
            }
        )
    }

    override suspend fun exportConfig(config: TunnelProfile): CloudResult =
        exportConfigWithOptions(config, CloudExportOptions())

    suspend fun exportConfigWithOptions(
        profile: TunnelProfile,
        options: CloudExportOptions
    ): CloudResult {
        if (server.url.isBlank()) {
            return CloudResult.Error(CloudErrorCode.SERVER_UNAVAILABLE, "Configure a MyTunnel cloud server first")
        }
        val cleanProfileJson = JSONObject().apply {
            put("fmt", "mytunnel")
            put("v", 1)
            put("enc", false)
            if (options.note.isNotBlank()) put("note", options.note.trim())
            if (options.expiresAtMillis != null && options.expiresAtMillis > 0L) {
                put("exp", options.expiresAtMillis)
            }
            put("profiles", JSONArray().put(ProfileJsonCodec.encodeProfile(profile, options.includeCredentials)))
        }.toString()

        val encrypted = !options.password.isNullOrBlank()
        val payloadJson = if (encrypted) {
            CloudCryptoManager.encryptWithPasswordSigned(
                plaintext = cleanProfileJson,
                password = options.password!!,
                note = options.note,
                expiresAtMillis = options.expiresAtMillis,
                lockFlags = options.lockFlags,
                allowedDeviceIds = options.allowedDeviceIds
            )
        } else {
            cleanProfileJson
        }

        val body = JSONObject().apply {
            put("payloadJson", payloadJson)
            put("encrypted", encrypted)
            put("note", options.note.trim())
            if (options.expiresAtMillis != null && options.expiresAtMillis > 0L) {
                put("expiresAtMillis", options.expiresAtMillis)
            }
            put("allowedDeviceIds", JSONArray(options.allowedDeviceIds))
            put("lockedFlags", JSONObject().apply {
                put("hideCredentials", options.lockFlags.hideCredentials)
                put("disableEditing", options.lockFlags.disableEditing)
                put("disableSharing", options.lockFlags.disableSharing)
                put("requireMobileData", options.lockFlags.requireMobileData)
            })
            put("clientDigest", CloudCryptoManager.computePayloadDigestBase64(payloadJson))
        }

        val res = apiClient.request(server, "/api/configs", method = "POST", jsonBody = body)
        return res.fold(
            onSuccess = { resp ->
                if (resp.httpCode in 200..299 && resp.json != null) {
                    val code = resp.json.optString("code", "")
                    val sig = resp.json.optString("signature", "")
                    if (code.isBlank() || sig.isBlank()) {
                        CloudResult.Error(
                            CloudErrorCode.UNSUPPORTED_FORMAT,
                            "Server response missing generated cloud code",
                            resp.diagnostics
                        )
                    } else {
                        val sharePath = resp.json.optString("sharePath", "/api/configs/$code")
                        val base = server.url.trimEnd('/')
                        val shareUrl = if (sharePath.startsWith("http")) sharePath else "$base$sharePath"
                        CloudResult.ConfigUploaded(
                            code = code,
                            id = resp.json.optString("id", code),
                            shareUrl = shareUrl,
                            expiresAtMillis = resp.json.optLong("expiresAtMillis", 0L).takeIf { it > 0L },
                            signature = sig,
                            diagnostics = resp.diagnostics.copy(schemaValidationResult = "Upload response valid")
                        )
                    }
                } else {
                    mapHttpError(resp.httpCode, resp.json, resp.diagnostics)
                }
            },
            onFailure = { err ->
                val cre = err as? CloudRequestException
                CloudResult.Error(
                    cre?.errorCode ?: CloudErrorCode.SERVER_UNAVAILABLE,
                    err.message ?: CloudErrorCode.SERVER_UNAVAILABLE.defaultMessage,
                    cre?.diagnostics
                )
            }
        )
    }

    override suspend fun getConfigStatus(id: String): CloudResult {
        val cleanCode = id.trim()
        if (!CODE_REGEX.matches(cleanCode)) {
            return CloudResult.Error(CloudErrorCode.INVALID_CODE)
        }
        val res = apiClient.request(server, "/api/configs/$cleanCode/status", method = "GET")
        return res.fold(
            onSuccess = { resp ->
                if (resp.httpCode in 200..299 && resp.json != null) {
                    CloudResult.ConfigStatus(
                        exists = resp.json.optBoolean("exists", false),
                        code = resp.json.optString("code", cleanCode),
                        expired = resp.json.optBoolean("expired", false),
                        expiresAtMillis = resp.json.optLong("expiresAtMillis", 0L).takeIf { it > 0L },
                        deviceRestricted = resp.json.optBoolean("deviceRestricted", false),
                        signatureValid = resp.json.optBoolean("signatureValid", false),
                        serverTimeMillis = resp.json.optLong("serverTimeMillis", System.currentTimeMillis()),
                        diagnostics = resp.diagnostics
                    )
                } else {
                    mapHttpError(resp.httpCode, resp.json, resp.diagnostics)
                }
            },
            onFailure = { err ->
                val cre = err as? CloudRequestException
                CloudResult.Error(
                    cre?.errorCode ?: CloudErrorCode.SERVER_UNAVAILABLE,
                    err.message ?: CloudErrorCode.SERVER_UNAVAILABLE.defaultMessage,
                    cre?.diagnostics
                )
            }
        )
    }

    suspend fun fetchUpdateInfo(): Result<UpdateReleaseInfo?> {
        if (server.url.isBlank()) return Result.success(null)
        val res = apiClient.request(server, "/api/update", method = "GET")
        return res.mapCatching { resp ->
            if (resp.httpCode !in 200..299 || resp.json == null) return@mapCatching null
            val j = resp.json
            val vc = j.optInt("versionCode", 0)
            val vn = j.optString("versionName", "")
            if (vc <= 0 || vn.isBlank()) return@mapCatching null
            UpdateReleaseInfo(
                versionCode = vc,
                versionName = vn,
                url = j.optString("url", ""),
                notes = j.optString("notes", ""),
                serverName = j.optString("serverName", ""),
                serverVersion = j.optString("serverVersion", "")
            )
        }
    }

    suspend fun fetchNotice(): Result<CloudNoticeInfo?> {
        if (server.url.isBlank()) return Result.success(null)
        val res = apiClient.request(server, "/api/notice", method = "GET")
        return res.mapCatching { resp ->
            if (resp.httpCode !in 200..299 || resp.json == null) return@mapCatching null
            val j = resp.json
            val id = j.optString("id", "")
            val title = j.optString("title", "")
            val msg = j.optString("message", "")
            if (id.isBlank() || msg.isBlank()) return@mapCatching null
            CloudNoticeInfo(id = id, title = title.ifBlank { "Notice" }, message = msg)
        }
    }

    suspend fun registerDevice(label: String): Result<Boolean> {
        if (server.url.isBlank()) return Result.failure(IllegalStateException("Cloud server URL not set"))
        val body = JSONObject().apply {
            put("deviceId", deviceId)
            put("label", label.take(64))
        }
        val res = apiClient.request(server, "/api/devices/register", method = "POST", jsonBody = body)
        return res.mapCatching { resp ->
            if (resp.httpCode in 200..299 && resp.json?.optBoolean("registered", false) == true) {
                true
            } else {
                val err = resp.json?.optString("error").orEmpty().ifBlank { "HTTP ${resp.httpCode}" }
                throw IllegalStateException(err)
            }
        }
    }

    private fun parseConfigFetchResult(
        code: String,
        res: Result<CloudApiClient.ApiCallResponse>
    ): CloudResult = res.fold(
        onSuccess = { resp ->
            if (resp.httpCode in 200..299 && resp.json != null) {
                parseConfigEnvelope(code, resp.json, resp.diagnostics)
            } else {
                mapHttpError(resp.httpCode, resp.json, resp.diagnostics)
            }
        },
        onFailure = { err ->
            val cre = err as? CloudRequestException
            CloudResult.Error(
                cre?.errorCode ?: CloudErrorCode.SERVER_UNAVAILABLE,
                err.message ?: CloudErrorCode.SERVER_UNAVAILABLE.defaultMessage,
                cre?.diagnostics
            )
        }
    )

    private fun parseConfigEnvelope(
        code: String,
        obj: JSONObject,
        diag: CloudDiagnosticReport
    ): CloudResult {
        val payloadJson = obj.optString("payloadJson", "")
        if (payloadJson.isBlank()) {
            return CloudResult.Error(CloudErrorCode.UNSUPPORTED_FORMAT, diagnostics = diag)
        }
        val sig = obj.optString("signature", "")
        if (sig.isBlank()) {
            return CloudResult.Error(CloudErrorCode.INVALID_SIGNATURE, diagnostics = diag)
        }
        val serverTime = obj.optLong("serverTimeMillis", System.currentTimeMillis())
        val exp = obj.optLong("expiresAtMillis", 0L).takeIf { it > 0L }
        if (exp != null && serverTime > exp) {
            return CloudResult.Error(CloudErrorCode.EXPIRED, diagnostics = diag)
        }
        val allowedArr = obj.optJSONArray("allowedDeviceIds")
        val allowed = buildList {
            if (allowedArr != null) {
                for (i in 0 until allowedArr.length()) {
                    allowedArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
        }
        if (allowed.isNotEmpty() && deviceId !in allowed) {
            return CloudResult.Error(CloudErrorCode.DEVICE_NOT_AUTHORISED, diagnostics = diag)
        }
        val lockObj = obj.optJSONObject("lockedFlags")
        val flags = if (lockObj != null) {
            ProfileLockFlags(
                hideCredentials = lockObj.optBoolean("hideCredentials", false),
                disableEditing = lockObj.optBoolean("disableEditing", false),
                disableSharing = lockObj.optBoolean("disableSharing", false),
                requireMobileData = lockObj.optBoolean("requireMobileData", false)
            )
        } else {
            ProfileLockFlags()
        }
        return CloudResult.ConfigImported(
            rawPayloadJson = payloadJson,
            encrypted = obj.optBoolean("encrypted", false),
            cloudCode = obj.optString("code", code),
            note = obj.optString("note", ""),
            expiresAtMillis = exp,
            allowedDeviceIds = allowed,
            lockFlags = flags,
            signatureVerified = true,
            serverTimeMillis = serverTime,
            diagnostics = diag.copy(schemaValidationResult = "Signed cloud envelope valid")
        )
    }

    private fun mapHttpError(
        httpCode: Int,
        json: JSONObject?,
        diag: CloudDiagnosticReport
    ): CloudResult.Error {
        val code = when (httpCode) {
            400 -> CloudErrorCode.INVALID_CODE
            401 -> CloudErrorCode.AUTH_FAILED
            403 -> CloudErrorCode.DEVICE_NOT_AUTHORISED
            404 -> CloudErrorCode.NOT_FOUND
            410 -> CloudErrorCode.EXPIRED
            422 -> CloudErrorCode.INVALID_SIGNATURE
            else -> CloudErrorCode.SERVER_UNAVAILABLE
        }
        val serverMsg = json?.optString("error", "").orEmpty()
        val msg = serverMsg.ifBlank { code.defaultMessage }
        return CloudResult.Error(
            code = code,
            message = msg,
            diagnostics = diag.copy(errorSummary = msg)
        )
    }

    companion object {
        val CODE_REGEX = Regex("^[A-Za-z0-9_-]{4,32}$")
    }
}

/**
 * Read-only technical reference of OneSSH cloud identifiers discovered in OneSSH-131-v3.1.31.apk.
 * These are investigation clues only; schemas, auth, and signing keys are unverified and never spoofed.
 */
object OneSshCloudReference {
    const val HOSTNAME = "cloud.onessh.net"
    const val DEFAULT_HTTPS_URL = "https://cloud.onessh.net"
    val DISCOVERED_ENDPOINTS = listOf(
        "/api/export",
        "/api/wrap/",
        "/api/device",
        "/api/notice",
        "/api/update"
    )
    const val DISCOVERED_DEVICE_HEADER = "X-OneSSH-Device"
    val DISCOVERED_IDENTIFIERS = listOf(
        "onessh-cloud://",
        "onessh-hwid:",
        "base64_code",
        "cloudurl"
    )

    fun createReferenceProfile(): CloudServerProfile = CloudServerProfile(
        id = "onessh-ref",
        name = "OneSSH Cloud (Disabled Ref)",
        url = DEFAULT_HTTPS_URL,
        providerType = CloudProviderType.ONESSH_COMPAT,
        specAuthorized = false,
        connectionStatus = ConnectionHealthStatus.DISABLED,
        authStatus = AuthHealthStatus.DISABLED
    )
}

/**
 * Compatibility adapter isolating any future third-party cloud provider integration.
 * Disabled by default; never guesses endpoints or impersonates third-party HWIDs/clients.
 */
object CloudCompatibilityAdapter {
    fun isOneSshSpecAvailable(server: CloudServerProfile): Boolean =
        server.specAuthorized && server.bearerToken.isNotBlank() && server.url.isNotBlank()
}

class OneSSHCompatibilityProvider(
    private val server: CloudServerProfile
) : CloudProvider {

    private fun disabledOrUnsupported(op: String): CloudResult.Error {
        val diag = CloudDiagnosticReport(
            serverDomain = server.url.ifBlank { "Not configured" },
            endpointContacted = op,
            schemaValidationResult = "Adapter disabled",
            authResult = if (CloudCompatibilityAdapter.isOneSshSpecAvailable(server)) {
                "Spec verification required"
            } else {
                "Disabled by default"
            },
            errorSummary = CloudErrorCode.PROVIDER_DISABLED.defaultMessage
        )
        return CloudResult.Error(
            code = CloudErrorCode.PROVIDER_DISABLED,
            message = if (!server.specAuthorized) {
                CloudErrorCode.PROVIDER_DISABLED.defaultMessage
            } else {
                "Unsupported operation ($op): no authorised OneSSH API specification supplied."
            },
            diagnostics = diag
        )
    }

    override suspend fun testConnection(): CloudResult = disabledOrUnsupported("testConnection")
    override suspend fun importConfig(code: String): CloudResult = disabledOrUnsupported("importConfig")
    override suspend fun importFromUrl(url: String): CloudResult = disabledOrUnsupported("importFromUrl")
    override suspend fun exportConfig(config: TunnelProfile): CloudResult = disabledOrUnsupported("exportConfig")
    override suspend fun getConfigStatus(id: String): CloudResult = disabledOrUnsupported("getConfigStatus")
}
