package com.example.cloud

import android.content.Context
import com.example.model.ProfileLockFlags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Local Keystore AES-256-GCM encrypted repository for:
 * - Multi-server CloudServerProfile entries (with encrypted bearer tokens)
 * - Imported CloudConfigRecord metadata (cloud codes, expiry, device allowlists)
 * - App-generated installation device identifier (no IMEI / hardware serials)
 * - Latest redacted CloudDiagnosticReport
 */
class CloudConfigRepository(private val context: Context) {
    private val stateFile = File(context.filesDir, "cloud_state.enc")

    private val _servers = MutableStateFlow<List<CloudServerProfile>>(emptyList())
    val servers: StateFlow<List<CloudServerProfile>> = _servers.asStateFlow()

    private val _records = MutableStateFlow<List<CloudConfigRecord>>(emptyList())
    val records: StateFlow<List<CloudConfigRecord>> = _records.asStateFlow()

    private val _diagnostics = MutableStateFlow(CloudDiagnosticReport())
    val diagnostics: StateFlow<CloudDiagnosticReport> = _diagnostics.asStateFlow()

    private var _deviceId: String = ""
    val installationDeviceId: String
        get() = _deviceId

    init {
        loadState()
    }

    fun getActiveServer(): CloudServerProfile? =
        _servers.value.firstOrNull { it.isActive } ?: _servers.value.firstOrNull()

    @Synchronized
    fun upsertServer(server: CloudServerProfile, makeActive: Boolean = false) {
        val current = _servers.value.toMutableList()
        val idx = current.indexOfFirst { it.id == server.id }
        val updated = server.copy(isActive = makeActive || server.isActive || current.isEmpty())
        if (idx >= 0) current[idx] = updated else current.add(updated)

        val finalList = if (updated.isActive) {
            current.map { it.copy(isActive = it.id == updated.id) }
        } else current

        _servers.value = finalList
        persistState()
    }

    @Synchronized
    fun selectActiveServer(serverId: String) {
        if (_servers.value.none { it.id == serverId }) return
        _servers.value = _servers.value.map { it.copy(isActive = it.id == serverId) }
        persistState()
    }

    @Synchronized
    fun removeServer(serverId: String) {
        val filtered = _servers.value.filterNot { it.id == serverId }
        val finalList = if (filtered.isNotEmpty() && filtered.none { it.isActive }) {
            filtered.mapIndexed { idx, s -> s.copy(isActive = idx == 0) }
        } else filtered
        _servers.value = finalList
        persistState()
    }

    @Synchronized
    fun upsertRecord(record: CloudConfigRecord) {
        val next = _records.value.filterNot { it.cloudCode == record.cloudCode && record.cloudCode.isNotBlank() }
            .toMutableList()
        next.add(0, record)
        _records.value = next.take(100)
        persistState()
    }

    @Synchronized
    fun updateDiagnostics(report: CloudDiagnosticReport) {
        _diagnostics.value = report
        persistState()
    }

    @Synchronized
    fun clearAll() {
        _servers.value = emptyList()
        _records.value = emptyList()
        _diagnostics.value = CloudDiagnosticReport()
        if (stateFile.exists()) stateFile.delete()
    }

    @Synchronized
    private fun loadState() {
        if (!stateFile.exists()) {
            _deviceId = generateDeviceId()
            persistState()
            return
        }
        try {
            val decrypted = CloudCryptoManager.decryptLocalState(stateFile.readBytes())
            if (decrypted.isNullOrBlank()) {
                _deviceId = generateDeviceId()
                return
            }
            val root = JSONObject(decrypted)
            _deviceId = root.optString("deviceId", "").ifBlank { generateDeviceId() }

            val srvArr = root.optJSONArray("servers") ?: JSONArray()
            val loadedServers = mutableListOf<CloudServerProfile>()
            for (i in 0 until srvArr.length()) {
                val o = srvArr.optJSONObject(i) ?: continue
                loadedServers += CloudServerProfile(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", "MyTunnel Cloud"),
                    url = o.optString("url", ""),
                    providerType = CloudProviderType.fromId(o.optString("providerType", "mytunnel")),
                    bearerToken = o.optString("bearerToken", ""),
                    allowInsecureDevHttp = o.optBoolean("allowInsecureDevHttp", false),
                    isActive = o.optBoolean("isActive", false),
                    isLocked = o.optBoolean("isLocked", false),
                    specAuthorized = o.optBoolean("specAuthorized", false),
                    connectionStatus = ConnectionHealthStatus.entries.firstOrNull {
                        it.name == o.optString("connectionStatus")
                    } ?: ConnectionHealthStatus.UNKNOWN,
                    authStatus = AuthHealthStatus.entries.firstOrNull {
                        it.name == o.optString("authStatus")
                    } ?: AuthHealthStatus.UNKNOWN,
                    lastSuccessfulConnectionMillis = o.optLong("lastSuccess", 0L).takeIf { it > 0L },
                    lastSyncMillis = o.optLong("lastSync", 0L).takeIf { it > 0L },
                    configCount = o.optInt("configCount", 0),
                    importAvailable = o.optBoolean("importAvailable", false),
                    exportAvailable = o.optBoolean("exportAvailable", false),
                    reportedServerName = o.optString("reportedName", ""),
                    reportedServerVersion = o.optString("reportedVersion", "")
                )
            }
            _servers.value = loadedServers

            val recArr = root.optJSONArray("records") ?: JSONArray()
            val loadedRecords = mutableListOf<CloudConfigRecord>()
            for (i in 0 until recArr.length()) {
                val o = recArr.optJSONObject(i) ?: continue
                val lf = o.optJSONObject("lockFlags")
                val allowedArr = o.optJSONArray("allowedDeviceIds")
                loadedRecords += CloudConfigRecord(
                    id = o.optString("id", ""),
                    cloudCode = o.optString("cloudCode", ""),
                    serverId = o.optString("serverId", ""),
                    serverName = o.optString("serverName", ""),
                    profileId = o.optString("profileId", ""),
                    profileName = o.optString("profileName", ""),
                    note = o.optString("note", ""),
                    importedAtMillis = o.optLong("importedAtMillis", 0L),
                    expiresAtMillis = o.optLong("expiresAtMillis", 0L).takeIf { it > 0L },
                    allowedDeviceIds = buildList {
                        if (allowedArr != null) {
                            for (j in 0 until allowedArr.length()) {
                                allowedArr.optString(j).takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                        }
                    },
                    lockFlags = if (lf != null) {
                        ProfileLockFlags(
                            hideCredentials = lf.optBoolean("hideCredentials", false),
                            disableEditing = lf.optBoolean("disableEditing", false),
                            disableSharing = lf.optBoolean("disableSharing", false),
                            requireMobileData = lf.optBoolean("requireMobileData", false)
                        )
                    } else ProfileLockFlags(),
                    signatureVerified = o.optBoolean("signatureVerified", false),
                    encrypted = o.optBoolean("encrypted", false)
                )
            }
            _records.value = loadedRecords

            root.optJSONObject("diagnostics")?.let { d ->
                _diagnostics.value = CloudDiagnosticReport(
                    serverDomain = d.optString("serverDomain", "Not configured"),
                    dnsResult = d.optString("dnsResult", "Not run"),
                    tlsResult = d.optString("tlsResult", "Not run"),
                    httpStatusCode = d.optInt("httpStatusCode", -1).takeIf { it >= 0 },
                    endpointContacted = d.optString("endpointContacted", "—"),
                    durationMs = d.optLong("durationMs", -1L).takeIf { it >= 0L },
                    responseContentType = d.optString("responseContentType", "—"),
                    schemaValidationResult = d.optString("schemaValidationResult", "Not run"),
                    authResult = d.optString("authResult", "Not run"),
                    lastSuccessfulRequestMillis = d.optLong("lastSuccess", 0L).takeIf { it > 0L },
                    recordedAtMillis = d.optLong("recordedAtMillis", System.currentTimeMillis()),
                    errorSummary = d.optString("errorSummary", "")
                )
            }
        } catch (_: Exception) {
            _deviceId = generateDeviceId()
        }
    }

    @Synchronized
    private fun persistState() {
        val srvArr = JSONArray()
        _servers.value.forEach { s ->
            srvArr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
                put("providerType", s.providerType.id)
                put("bearerToken", s.bearerToken)
                put("allowInsecureDevHttp", s.allowInsecureDevHttp)
                put("isActive", s.isActive)
                put("isLocked", s.isLocked)
                put("specAuthorized", s.specAuthorized)
                put("connectionStatus", s.connectionStatus.name)
                put("authStatus", s.authStatus.name)
                put("lastSuccess", s.lastSuccessfulConnectionMillis ?: 0L)
                put("lastSync", s.lastSyncMillis ?: 0L)
                put("configCount", s.configCount)
                put("importAvailable", s.importAvailable)
                put("exportAvailable", s.exportAvailable)
                put("reportedName", s.reportedServerName)
                put("reportedVersion", s.reportedServerVersion)
            })
        }
        val recArr = JSONArray()
        _records.value.forEach { r ->
            recArr.put(JSONObject().apply {
                put("id", r.id)
                put("cloudCode", r.cloudCode)
                put("serverId", r.serverId)
                put("serverName", r.serverName)
                put("profileId", r.profileId)
                put("profileName", r.profileName)
                put("note", r.note)
                put("importedAtMillis", r.importedAtMillis)
                put("expiresAtMillis", r.expiresAtMillis ?: 0L)
                put("allowedDeviceIds", JSONArray(r.allowedDeviceIds))
                put("lockFlags", JSONObject().apply {
                    put("hideCredentials", r.lockFlags.hideCredentials)
                    put("disableEditing", r.lockFlags.disableEditing)
                    put("disableSharing", r.lockFlags.disableSharing)
                    put("requireMobileData", r.lockFlags.requireMobileData)
                })
                put("signatureVerified", r.signatureVerified)
                put("encrypted", r.encrypted)
            })
        }
        val diagObj = JSONObject().apply {
            val d = _diagnostics.value
            put("serverDomain", d.serverDomain)
            put("dnsResult", d.dnsResult)
            put("tlsResult", d.tlsResult)
            put("httpStatusCode", d.httpStatusCode ?: -1)
            put("endpointContacted", d.endpointContacted)
            put("durationMs", d.durationMs ?: -1L)
            put("responseContentType", d.responseContentType)
            put("schemaValidationResult", d.schemaValidationResult)
            put("authResult", d.authResult)
            put("lastSuccess", d.lastSuccessfulRequestMillis ?: 0L)
            put("recordedAtMillis", d.recordedAtMillis)
            put("errorSummary", d.errorSummary)
        }
        val root = JSONObject().apply {
            put("deviceId", _deviceId)
            put("servers", srvArr)
            put("records", recArr)
            put("diagnostics", diagObj)
        }.toString()

        val encrypted = CloudCryptoManager.encryptLocalState(root)
        val tmp = File(context.filesDir, "cloud_state.enc.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(stateFile)) {
            stateFile.writeBytes(encrypted)
            tmp.delete()
        }
    }

    private fun generateDeviceId(): String =
        "mt-" + UUID.randomUUID().toString().replace("-", "").take(20)
}
