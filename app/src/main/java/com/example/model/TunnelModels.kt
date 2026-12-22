package com.example.model

import java.util.UUID

enum class ProfileType(val id: String, val label: String) {
    SSH("ssh", "SSH"),
    EDGE_SSH("edge_ssh", "Edge SSH"),
    V2RAY("v2ray", "V2Ray");

    companion object {
        fun fromId(id: String): ProfileType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SSH
    }
}

enum class SshMode(
    val id: String,
    val label: String,
    val usesProxy: Boolean,
    val usesPayload: Boolean,
    val usesTls: Boolean
) {
    DIRECT("ssh_direct", "SSH-Direct", false, false, false),
    PROXY("ssh_proxy", "SSH-Proxy", true, false, false),
    PAYLOAD("ssh_payload", "SSH-Payload", false, true, false),
    PROXY_PAYLOAD("ssh_proxy_payload", "SSH-Proxy-Payload", true, true, false),
    TLS("ssh_tls", "SSH-TLS", false, false, true),
    TLS_PROXY("ssh_tls_proxy", "SSH-TLS-Proxy", true, false, true),
    TLS_PAYLOAD("ssh_tls_payload", "SSH-TLS-Payload", false, true, true),
    TLS_PROXY_PAYLOAD("ssh_tls_proxy_payload", "SSH-TLS-Proxy-Payload", true, true, true);

    companion object {
        fun fromId(id: String): SshMode =
            entries.firstOrNull { it.id == id || it.label.equals(id, ignoreCase = true) } ?: DIRECT
    }
}

enum class AppThemeMode(val id: String, val label: String) {
    DARK("dark", "Dark"),
    WHITE("white", "White"),
    PIXEL("pixel", "Pixel");

    companion object {
        fun fromId(id: String): AppThemeMode =
            entries.firstOrNull { it.id == id } ?: DARK
    }
}

enum class V2RayProtocol(val id: String, val label: String, val defaultSecurity: String) {
    VMESS("vmess", "VMess", "none"),
    VLESS("vless", "VLESS", "none"),
    TROJAN("trojan", "Trojan", "tls"),
    SHADOWSOCKS("shadowsocks", "Shadowsocks", "none"),
    SOCKS("socks", "SOCKS", "none"),
    HTTP("http", "HTTP", "none"),
    CUSTOM("custom", "Custom (JSON)", "none");

    companion object {
        fun fromId(id: String): V2RayProtocol =
            entries.firstOrNull {
                it.id.equals(id, ignoreCase = true) ||
                    (id.equals("ss", ignoreCase = true) && it == SHADOWSOCKS)
            } ?: VLESS
    }
}

/**
 * Supported Xray-core transports.
 * Note: Native h2 transport was removed from Xray-core (v24.12.18+) and superseded by xhttp over HTTP/2,
 * so h2 is hidden here while still imported gracefully as xhttp if encountered in legacy links.
 */
enum class V2RayTransport(val id: String, val label: String) {
    TCP("tcp", "tcp"),
    WS("ws", "ws"),
    GRPC("grpc", "grpc"),
    HTTPUPGRADE("httpupgrade", "httpupgrade"),
    XHTTP("xhttp", "xhttp");

    companion object {
        val supported = entries
        fun fromId(id: String): V2RayTransport = when (id.lowercase()) {
            "raw", "tcp" -> TCP
            "ws", "websocket" -> WS
            "grpc", "gun" -> GRPC
            "httpupgrade" -> HTTPUPGRADE
            "xhttp", "splithttp", "h2", "http" -> XHTTP
            else -> TCP
        }
    }
}

object V2RayOptions {
    val securities = listOf("none", "tls", "reality")
    val vlessFlows = listOf("none", "xtls-rprx-vision")
    val vmessCiphers = listOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")
    val ssMethods = listOf(
        "aes-128-gcm",
        "aes-256-gcm",
        "chacha20-ietf-poly1305",
        "xchacha20-ietf-poly1305",
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    )
    val tcpHeaders = listOf("none", "http")
    val fingerprints = listOf(
        "chrome",
        "firefox",
        "safari",
        "ios",
        "android",
        "edge",
        "random",
        "randomized",
        "none"
    )
    val grpcModes = listOf("gun", "multi")
    val xhttpModes = listOf("auto", "packet-up", "stream-up", "stream-one")
}

data class V2RayConfig(
    val protocol: V2RayProtocol = V2RayProtocol.VLESS,
    val address: String = "",
    val port: Int = 443,
    val idOrPassword: String = "",
    val alterId: Int = 0,
    val encryption: String = "none",
    val flow: String = "none",
    val method: String = "aes-128-gcm",
    val user: String = "",
    val pass: String = "",
    val transport: V2RayTransport = V2RayTransport.TCP,
    val header: String = "none",
    val host: String = "",
    val path: String = "",
    val serviceName: String = "",
    val mode: String = "auto",
    val security: String = "none",
    val sni: String = "",
    val alpn: String = "",
    val fingerprint: String = "chrome",
    val allowInsecure: Boolean = false,
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val customJson: String = ""
)

data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val type: ProfileType = ProfileType.SSH,
    val name: String = "New Profile",
    // SSH fields
    val sshMode: SshMode = SshMode.DIRECT,
    val sshHost: String = "",
    val sshPort: Int = 22,
    val username: String = "",
    val password: String = "",
    val proxyHost: String = "",
    val proxyPort: Int = 80,
    val payload: String = "",
    val useTls: Boolean = false,
    val sni: String = "",
    val allowInsecureCert: Boolean = false,
    // Edge SSH (CDN-tunneling bypass) fields
    val edgeAddress: String = "",
    val edgePort: Int = 443,
    val edgeUseTls: Boolean = true,
    val edgeSni: String = "",
    val edgeHost: String = "",
    val edgePath: String = "/",
    val edgeBypass: Boolean = false,
    val edgeFakeSniEnabled: Boolean = false,
    val edgeFakeSniHost: String = "",
    val edgePayload: String = "",
    // V2Ray fields
    val v2rayLink: String = "",
    val v2rayConfig: V2RayConfig = V2RayConfig()
) {
    fun effectiveModeLabel(): String = when (type) {
        ProfileType.SSH -> sshMode.label
        ProfileType.EDGE_SSH -> buildString {
            append("CDN tunnel")
            if (edgeBypass) append(" · Bypass")
            else if (edgeFakeSniEnabled) append(" · Fake SNI")
            else if (edgeUseTls) append(" · TLS")
            else append(" · HTTP")
        }
        ProfileType.V2RAY -> {
            val proto = v2rayConfig.protocol.label
            if (v2rayConfig.protocol == V2RayProtocol.CUSTOM) proto
            else "$proto · ${v2rayConfig.transport.label.uppercase()}"
        }
    }

    fun effectiveServerLabel(): String = when (type) {
        ProfileType.SSH -> if (sshHost.isBlank()) "Not set" else "$sshHost:$sshPort"
        ProfileType.EDGE_SSH -> {
            val addr = edgeAddress.ifBlank { sshHost }
            if (addr.isBlank()) "Not set" else "$addr:$edgePort"
        }
        ProfileType.V2RAY -> when {
            v2rayConfig.protocol == V2RayProtocol.CUSTOM -> "Custom JSON"
            v2rayConfig.address.isBlank() -> "Not set"
            else -> "${v2rayConfig.address}:${v2rayConfig.port}"
        }
    }

    fun effectiveSniLabel(): String = when (type) {
        ProfileType.SSH -> if (sshMode.usesTls || useTls) sni.ifBlank { proxyHost.ifBlank { sshHost }.ifBlank { "Auto" } } else "—"
        ProfileType.EDGE_SSH -> when {
            !edgeUseTls -> "— (HTTP)"
            edgeFakeSniEnabled && edgeFakeSniHost.isNotBlank() -> "${edgeFakeSniHost} (fake)"
            edgeSni.isNotBlank() -> edgeSni
            else -> edgeAddress.ifBlank { "Auto" }
        }
        ProfileType.V2RAY -> if (v2rayConfig.security == "tls" || v2rayConfig.security == "reality") {
            v2rayConfig.sni.ifBlank { v2rayConfig.address.ifBlank { "Auto" } }
        } else "—"
    }

    fun effectiveAccountLabel(): String = when (type) {
        ProfileType.SSH -> username.ifBlank { "Not set" }
        ProfileType.EDGE_SSH -> {
            val hostTag = edgeHost.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            username.ifBlank { "Not set" } + hostTag
        }
        ProfileType.V2RAY -> when (v2rayConfig.protocol) {
            V2RayProtocol.CUSTOM -> "JSON config"
            V2RayProtocol.SOCKS, V2RayProtocol.HTTP -> v2rayConfig.user.ifBlank { "No auth" }
            V2RayProtocol.SHADOWSOCKS -> v2rayConfig.method
            else -> v2rayConfig.idOrPassword.take(8).let { if (it.isBlank()) "Not set" else "$it…" }
        }
    }
}

data class AppSettings(
    val vpnMode: Boolean = true,
    val excludedApps: Set<String> = emptySet(),
    val socksPort: Int = 1080,
    val httpPort: Int = 8080,
    val shareHotspot: Boolean = false,
    val udpEnabled: Boolean = true,
    val udpgwPort: Int = 7300,
    val pingEnabled: Boolean = false,
    val pingSeconds: Int = 10,
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val cloudImportUrl: String = ""
)

enum class ConnectionState(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting…"),
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting…")
}

enum class LogLevel {
    INFO,
    WARN,
    ERROR,
    SUCCESS,
    PING_GREEN,
    PING_YELLOW,
    PING_ORANGE,
    PING_RED
}

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val message: String,
    val level: LogLevel = LogLevel.INFO
)

data class TrafficSnapshot(
    val downSpeedBps: Long = 0L,
    val upSpeedBps: Long = 0L,
    val sessionRxBytes: Long = 0L,
    val sessionTxBytes: Long = 0L,
    val totalRxBytes: Long = 0L,
    val totalTxBytes: Long = 0L,
    val downHistory: List<Long> = List(24) { 0L },
    val upHistory: List<Long> = List(24) { 0L },
    val elapsedSeconds: Long = 0L
)

data class HostKeyWarning(
    val host: String,
    val port: Int,
    val oldFingerprint: String,
    val newFingerprint: String
)

data class ImportedConfigInfo(
    val profiles: List<TunnelProfile>,
    val note: String = "",
    val expiresAtMillis: Long? = null
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String
)
