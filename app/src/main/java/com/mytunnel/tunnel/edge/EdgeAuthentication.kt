package com.mytunnel.tunnel.edge

import android.util.Base64
import java.nio.charset.StandardCharsets

enum class EdgeAuthType(val id: String, val label: String) {
    SSH_PASSWORD("ssh_password", "SSH Username / Password"),
    BEARER_TOKEN("bearer_token", "Bearer Token"),
    BASIC_AUTH("basic_auth", "HTTP Basic Auth"),
    NONE("none", "No Auth");

    companion object {
        fun fromId(id: String): EdgeAuthType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SSH_PASSWORD
    }
}

/**
 * Holds Edge tunnel credentials with redacted [toString] so secrets never leak into logs.
 */
data class EdgeAuthCredentials(
    val username: String = "",
    val secret: String = "",
    val authType: EdgeAuthType = EdgeAuthType.SSH_PASSWORD
) {
    fun isEmpty(): Boolean = username.isBlank() && secret.isBlank()

    override fun toString(): String =
        "EdgeAuthCredentials(username='$username', authType=${authType.id}, secret=[REDACTED])"
}

sealed interface EdgeAuthResult {
    data object Authenticated : EdgeAuthResult
    data class Failed(val reason: String, val isFatalAuthError: Boolean = true) : EdgeAuthResult
    data class Unsupported(val reason: String) : EdgeAuthResult
}

interface EdgeAuthenticator {
    fun validateCredentials(config: EdgeConfig, credentials: EdgeAuthCredentials): EdgeAuthResult
    fun buildHttpAuthHeaders(credentials: EdgeAuthCredentials): Map<String, String>
}

/**
 * Standard HTTP/SSH credential handler for documented Edge servers.
 * Uses Authorization: Bearer/Basic and X-Edge-Token headers over verified TLS.
 */
class DocumentedEdgeAuthenticator : EdgeAuthenticator {
    override fun validateCredentials(config: EdgeConfig, credentials: EdgeAuthCredentials): EdgeAuthResult {
        return when (config.transportMode) {
            EdgeTransportMode.ONESSH_PROPRIETARY_UNKNOWN ->
                EdgeAuthResult.Unsupported(
                    "Proprietary OneSSH authentication/handshake is undocumented; refusing to spoof or guess."
                )
            EdgeTransportMode.DOCUMENTED_EDGE_SSH_WS -> {
                if (credentials.username.isBlank()) {
                    EdgeAuthResult.Failed("SSH username is required for Edge SSH-WS", isFatalAuthError = true)
                } else {
                    EdgeAuthResult.Authenticated
                }
            }
            EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS -> {
                when (credentials.authType) {
                    EdgeAuthType.NONE -> EdgeAuthResult.Authenticated
                    EdgeAuthType.BEARER_TOKEN -> {
                        if (credentials.secret.isBlank()) {
                            EdgeAuthResult.Failed("Bearer token is required", isFatalAuthError = true)
                        } else {
                            EdgeAuthResult.Authenticated
                        }
                    }
                    EdgeAuthType.BASIC_AUTH, EdgeAuthType.SSH_PASSWORD -> {
                        if (credentials.username.isBlank() && credentials.secret.isBlank()) {
                            EdgeAuthResult.Failed("Username or token is required", isFatalAuthError = true)
                        } else {
                            EdgeAuthResult.Authenticated
                        }
                    }
                }
            }
        }
    }

    override fun buildHttpAuthHeaders(credentials: EdgeAuthCredentials): Map<String, String> {
        return when (credentials.authType) {
            EdgeAuthType.BEARER_TOKEN -> {
                if (credentials.secret.isBlank()) emptyMap()
                else mapOf(
                    "Authorization" to "Bearer ${credentials.secret}",
                    "X-Edge-Token" to credentials.secret
                )
            }
            EdgeAuthType.BASIC_AUTH -> {
                val raw = "${credentials.username}:${credentials.secret}".toByteArray(StandardCharsets.UTF_8)
                val b64 = Base64.encodeToString(raw, Base64.NO_WRAP)
                mapOf("Proxy-Authorization" to "Basic $b64")
            }
            EdgeAuthType.SSH_PASSWORD, EdgeAuthType.NONE -> emptyMap()
        }
    }
}

/**
 * Guard ensuring MyTunnel never impersonates OneSSH client identities/HWIDs
 * or attempts to bypass hardware-ID restrictions and configuration locks.
 */
object OneSshRestrictionGuard {
    private val prohibitedMarkers = listOf(
        "onessh-hwid:",
        "onessh_device_v2",
        "x-onessh-device"
    )

    fun validateNoRestrictionBypass(rawInput: String): Boolean {
        val lower = rawInput.lowercase()
        return prohibitedMarkers.none { lower.contains(it) }
    }
}
