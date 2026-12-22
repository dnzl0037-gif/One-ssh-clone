package com.mytunnel.tunnel.edge

import com.example.model.ConnectionState

/**
 * Distinct connection lifecycle states for the independent Edge tunnelling engine.
 * [CONNECTED] is only entered after remote connectivity verification succeeds.
 */
enum class EdgeConnectionState(val label: String) {
    DISCONNECTED("Disconnected"),
    RESOLVING("Resolving Edge DNS…"),
    CONNECTING("Connecting Edge transport…"),
    AUTHENTICATING("Authenticating Edge tunnel…"),
    VERIFYING_TUNNEL("Verifying tunnel connectivity…"),
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting…"),
    ERROR("Connection failed");

    fun toUiConnectionState(): ConnectionState = when (this) {
        DISCONNECTED, ERROR -> ConnectionState.DISCONNECTED
        RESOLVING, CONNECTING, AUTHENTICATING, VERIFYING_TUNNEL -> ConnectionState.CONNECTING
        CONNECTED -> ConnectionState.CONNECTED
        RECONNECTING -> ConnectionState.RECONNECTING
    }
}

/**
 * Categorized failure reasons for Edge tunnel diagnostics and accurate UI reporting.
 */
enum class EdgeErrorCategory(val defaultMessage: String) {
    NONE(""),
    CONFIG_INVALID("Invalid Edge configuration"),
    CONFIG_EXPIRED("Edge configuration has expired"),
    DNS_FAILURE("Failed to resolve Edge host"),
    TCP_CONNECT_TIMEOUT("Timed out connecting to Edge server"),
    TLS_VERIFICATION_FAILED("TLS certificate or hostname verification failed"),
    HTTP_UPGRADE_FAILED("Edge HTTP/WebSocket upgrade rejected by server"),
    AUTH_FAILED("Edge tunnel authentication failed"),
    PROTOCOL_UNSUPPORTED("Proprietary OneSSH libedge.so protocol is undocumented and unsupported"),
    CONNECTIVITY_VERIFICATION_FAILED("Edge transport opened, but remote tunnel connectivity check failed"),
    SOCKET_IO_ERROR("Edge transport I/O error"),
    VPN_PERMISSION_DENIED("Android VPN permission was denied or revoked"),
    CANCELLED("Disconnected")
}

data class EdgeTrafficStats(
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val downBps: Long = 0L,
    val upBps: Long = 0L,
    val activeStreams: Int = 0,
    val totalStreamsOpened: Long = 0L,
    val connectedAtMillis: Long = 0L,
    val lastVerifiedLatencyMs: Long = -1L
)

data class EdgeStatusSnapshot(
    val state: EdgeConnectionState = EdgeConnectionState.DISCONNECTED,
    val errorCategory: EdgeErrorCategory = EdgeErrorCategory.NONE,
    val statusMessage: String = "",
    val detail: String = "",
    val transportMode: String = "",
    val reconnectAttempt: Int = 0,
    val stats: EdgeTrafficStats = EdgeTrafficStats(),
    val verifiedConnected: Boolean = false
)
