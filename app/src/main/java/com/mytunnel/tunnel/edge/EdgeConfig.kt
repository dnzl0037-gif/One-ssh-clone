package com.mytunnel.tunnel.edge

import android.content.Context
import android.os.Build
import com.example.cloud.CloudCryptoManager
import com.example.model.TunnelProfile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Supported transport modes for the independent Edge tunnel module.
 * [ONESSH_PROPRIETARY_UNKNOWN] is deliberately non-functional until a verified specification exists.
 */
enum class EdgeTransportMode(val id: String, val label: String) {
    DOCUMENTED_EDGE_SSH_WS("edge_ssh_ws", "Documented Edge SSH-WS"),
    DOCUMENTED_EDGE_CONNECT_WS("edge_connect_ws", "Documented Edge HTTP/CONNECT Tunnel"),
    ONESSH_PROPRIETARY_UNKNOWN("onessh_proprietary", "OneSSH Proprietary (Undocumented)");

    companion object {
        fun fromId(id: String): EdgeTransportMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DOCUMENTED_EDGE_SSH_WS
    }
}

/**
 * Independent Edge configuration model cleanly separated from conventional SSH and Xray configs.
 * Defaults enforce strict TLS certificate verification ([verifyTlsCertificates] = true).
 */
data class EdgeConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Edge Tunnel",
    val description: String = "",
    val edgeHost: String = "",
    val edgePort: Int = 443,
    val useTls: Boolean = true,
    val sni: String = "",
    val httpHostHeader: String = "",
    val upgradePath: String = "/",
    val bypassSniHostMatching: Boolean = false,
    val fakeSniEnabled: Boolean = false,
    val fakeSniHost: String = "",
    val customUpgradePayload: String = "",
    val transportMode: EdgeTransportMode = EdgeTransportMode.DOCUMENTED_EDGE_SSH_WS,
    val authType: EdgeAuthType = EdgeAuthType.SSH_PASSWORD,
    val username: String = "",
    val credentialRefId: String = "",
    val verifyTlsCertificates: Boolean = true,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 20_000,
    val probeHost: String = "connectivitycheck.gstatic.com",
    val probePort: Int = 80,
    val verifyRemoteConnectivity: Boolean = true,
    val maxReconnectAttempts: Int = 5,
    val reconnectBaseDelayMs: Long = 1_500L,
    val expiresAtMillis: Long? = null,
    val isLocked: Boolean = false
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis != null && expiresAtMillis > 0L && nowMillis > expiresAtMillis

    fun normalizedPath(): String {
        val trimmed = upgradePath.trim().ifBlank { "/" }
        return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
    }

    fun effectiveHttpHost(): String =
        httpHostHeader.trim().ifBlank { edgeHost.trim() }

    fun effectiveSni(): String? {
        if (!useTls) return null
        if (fakeSniEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val fake = fakeSniHost.trim()
            if (fake.isNotBlank() && !isIpAddressLiteral(fake)) return fake
        }
        val explicit = sni.trim()
        if (explicit.isNotBlank()) return explicit
        val addr = edgeHost.trim()
        if (addr.isNotBlank() && !isIpAddressLiteral(addr)) return addr
        val hostHdr = httpHostHeader.trim()
        if (hostHdr.isNotBlank() && !isIpAddressLiteral(hostHdr)) return hostHdr
        return null
    }

    companion object {
        private val ipv4Regex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        fun isIpAddressLiteral(value: String): Boolean {
            val clean = value.trim()
            return ipv4Regex.matches(clean) || clean.contains(":")
        }
    }
}

sealed interface EdgeConfigValidationResult {
    data object Valid : EdgeConfigValidationResult
    data class Invalid(val category: EdgeErrorCategory, val reason: String) : EdgeConfigValidationResult
}

object EdgeConfigValidator {
    fun validate(config: EdgeConfig, nowMillis: Long = System.currentTimeMillis()): EdgeConfigValidationResult {
        if (config.transportMode == EdgeTransportMode.ONESSH_PROPRIETARY_UNKNOWN) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.PROTOCOL_UNSUPPORTED,
                EdgeErrorCategory.PROTOCOL_UNSUPPORTED.defaultMessage
            )
        }
        if (config.isExpired(nowMillis)) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.CONFIG_EXPIRED,
                EdgeErrorCategory.CONFIG_EXPIRED.defaultMessage
            )
        }
        if (config.edgeHost.trim().isEmpty()) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.CONFIG_INVALID,
                "Edge server host/address is required"
            )
        }
        if (config.edgePort !in 1..65535) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.CONFIG_INVALID,
                "Edge port must be between 1 and 65535"
            )
        }
        if (config.connectTimeoutMs !in 500..120_000) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.CONFIG_INVALID,
                "Connect timeout must be between 500ms and 120s"
            )
        }
        if (config.readTimeoutMs !in 500..120_000) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.CONFIG_INVALID,
                "Read timeout must be between 500ms and 120s"
            )
        }
        val combined = "${config.edgeHost}\n${config.httpHostHeader}\n${config.customUpgradePayload}"
        if (!OneSshRestrictionGuard.validateNoRestrictionBypass(combined)) {
            return EdgeConfigValidationResult.Invalid(
                EdgeErrorCategory.PROTOCOL_UNSUPPORTED,
                "OneSSH proprietary device/lock markers are not supported"
            )
        }
        return EdgeConfigValidationResult.Valid
    }
}

/**
 * JSON serialization codec for independent [EdgeConfig] import/export.
 * Never exports raw secret credentials in plain config envelopes.
 */
object EdgeConfigCodec {
    fun encode(config: EdgeConfig): JSONObject = JSONObject().apply {
        put("format", "mytunnel-edge-v1")
        put("id", config.id)
        put("name", config.name)
        put("description", config.description)
        put("edgeHost", config.edgeHost)
        put("edgePort", config.edgePort)
        put("useTls", config.useTls)
        put("sni", config.sni)
        put("httpHostHeader", config.httpHostHeader)
        put("upgradePath", config.upgradePath)
        put("bypassSniHostMatching", config.bypassSniHostMatching)
        put("fakeSniEnabled", config.fakeSniEnabled)
        put("fakeSniHost", config.fakeSniHost)
        put("customUpgradePayload", config.customUpgradePayload)
        put("transportMode", config.transportMode.id)
        put("authType", config.authType.id)
        put("username", config.username)
        put("credentialRefId", config.credentialRefId)
        put("verifyTlsCertificates", config.verifyTlsCertificates)
        put("connectTimeoutMs", config.connectTimeoutMs)
        put("readTimeoutMs", config.readTimeoutMs)
        put("probeHost", config.probeHost)
        put("probePort", config.probePort)
        put("verifyRemoteConnectivity", config.verifyRemoteConnectivity)
        if (config.expiresAtMillis != null && config.expiresAtMillis > 0L) {
            put("expiresAtMillis", config.expiresAtMillis)
        }
        put("isLocked", config.isLocked)
    }

    fun decode(jsonStr: String): EdgeConfig {
        val obj = JSONObject(jsonStr)
        val rawExp = obj.optLong("expiresAtMillis", 0L).takeIf { it > 0L }
        return EdgeConfig(
            id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() },
            name = obj.optString("name", "Edge Tunnel").ifBlank { "Edge Tunnel" },
            description = obj.optString("description", ""),
            edgeHost = obj.optString("edgeHost", ""),
            edgePort = obj.optInt("edgePort", 443).coerceIn(1, 65535),
            useTls = obj.optBoolean("useTls", true),
            sni = obj.optString("sni", ""),
            httpHostHeader = obj.optString("httpHostHeader", ""),
            upgradePath = obj.optString("upgradePath", "/").ifBlank { "/" },
            bypassSniHostMatching = obj.optBoolean("bypassSniHostMatching", false),
            fakeSniEnabled = obj.optBoolean("fakeSniEnabled", false),
            fakeSniHost = obj.optString("fakeSniHost", ""),
            customUpgradePayload = obj.optString("customUpgradePayload", ""),
            transportMode = EdgeTransportMode.fromId(obj.optString("transportMode", "edge_ssh_ws")),
            authType = EdgeAuthType.fromId(obj.optString("authType", "ssh_password")),
            username = obj.optString("username", ""),
            credentialRefId = obj.optString("credentialRefId", ""),
            verifyTlsCertificates = obj.optBoolean("verifyTlsCertificates", true),
            connectTimeoutMs = obj.optInt("connectTimeoutMs", 15_000).coerceIn(500, 120_000),
            readTimeoutMs = obj.optInt("readTimeoutMs", 20_000).coerceIn(500, 120_000),
            probeHost = obj.optString("probeHost", "connectivitycheck.gstatic.com"),
            probePort = obj.optInt("probePort", 80).coerceIn(1, 65535),
            verifyRemoteConnectivity = obj.optBoolean("verifyRemoteConnectivity", true),
            expiresAtMillis = rawExp,
            isLocked = obj.optBoolean("isLocked", false)
        )
    }
}

/**
 * Encrypted local credential storage for Edge secrets using Android Keystore AES-256-GCM
 * (via [CloudCryptoManager]), confined strictly inside `filesDir/edge_creds/`.
 */
class EdgeCredentialStore(private val context: Context) {
    private val baseDir: File by lazy {
        File(context.filesDir, "edge_creds").apply { mkdirs() }
    }

    private fun safeFile(refId: String): File {
        val sanitized = refId.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            .ifBlank { "default" }
        val resolved = File(baseDir, "$sanitized.enc").canonicalFile
        val rootPath = baseDir.canonicalPath + File.separator
        if (!resolved.path.startsWith(rootPath)) {
            throw SecurityException("Invalid credential reference path")
        }
        return resolved
    }

    fun saveCredentials(refId: String, credentials: EdgeAuthCredentials) {
        val payload = JSONObject().apply {
            put("username", credentials.username)
            put("secret", credentials.secret)
            put("authType", credentials.authType.id)
        }.toString()
        val encrypted = CloudCryptoManager.encryptLocalState(payload)
        safeFile(refId).writeBytes(encrypted)
    }

    fun loadCredentials(refId: String): EdgeAuthCredentials? {
        if (refId.isBlank()) return null
        val file = safeFile(refId)
        if (!file.exists()) return null
        val decrypted = CloudCryptoManager.decryptLocalState(file.readBytes()) ?: return null
        return try {
            val obj = JSONObject(decrypted)
            EdgeAuthCredentials(
                username = obj.optString("username", ""),
                secret = obj.optString("secret", ""),
                authType = EdgeAuthType.fromId(obj.optString("authType", "ssh_password"))
            )
        } catch (_: Exception) {
            null
        }
    }

    fun deleteCredentials(refId: String) {
        if (refId.isBlank()) return
        val file = safeFile(refId)
        if (file.exists()) file.delete()
    }
}

/**
 * Maps an existing UI [TunnelProfile] (`EDGE_SSH`) into the decoupled [EdgeConfig] + [EdgeAuthCredentials]
 * without polluting [EdgeConfig] with SSH-direct or Xray fields.
 */
object EdgeProfileAdapter {
    fun fromTunnelProfile(profile: TunnelProfile): Pair<EdgeConfig, EdgeAuthCredentials> {
        val edgeAddr = profile.edgeAddress.trim().ifBlank { profile.sshHost.trim() }
        val httpHost = profile.edgeHost.trim().ifBlank {
            profile.sshHost.trim().ifBlank { edgeAddr }
        }
        val config = EdgeConfig(
            id = profile.id,
            name = profile.name,
            description = profile.profileNote,
            edgeHost = edgeAddr,
            edgePort = profile.edgePort.coerceIn(1, 65535),
            useTls = profile.edgeUseTls,
            sni = profile.edgeSni.trim(),
            httpHostHeader = httpHost,
            upgradePath = profile.edgePath.trim().ifBlank { "/" },
            bypassSniHostMatching = profile.edgeBypass,
            fakeSniEnabled = profile.edgeFakeSniEnabled,
            fakeSniHost = profile.edgeFakeSniHost.trim(),
            customUpgradePayload = profile.edgePayload,
            transportMode = EdgeTransportMode.DOCUMENTED_EDGE_SSH_WS,
            authType = EdgeAuthType.SSH_PASSWORD,
            username = profile.username.trim(),
            credentialRefId = profile.id,
            verifyTlsCertificates = !profile.allowInsecureCert,
            expiresAtMillis = profile.expiresAtMillis,
            isLocked = profile.isLocked
        )
        val creds = EdgeAuthCredentials(
            username = profile.username.trim(),
            secret = profile.password,
            authType = EdgeAuthType.SSH_PASSWORD
        )
        return config to creds
    }
}
