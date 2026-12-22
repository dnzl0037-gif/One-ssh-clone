package com.mytunnel.tunnel.edge

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class EdgeDiagnosticEvent(
    val timestampMs: Long,
    val stage: String,
    val message: String,
    val isError: Boolean = false
)

data class EdgeDiagnosticsReport(
    val transportMode: String = "",
    val edgeHost: String = "",
    val edgePort: Int = 0,
    val resolvedAddresses: List<String> = emptyList(),
    val dnsDurationMs: Long = -1L,
    val tcpConnectMs: Long = -1L,
    val tlsEnabled: Boolean = true,
    val tlsProtocol: String = "",
    val tlsCipherSuite: String = "",
    val tlsPeerSubject: String = "",
    val tlsCertVerified: Boolean = false,
    val sniUsed: String = "",
    val httpHostHeader: String = "",
    val httpUpgradeStatusCode: Int = -1,
    val httpUpgradeStatusLine: String = "",
    val authOutcome: String = "",
    val connectivityProbeTarget: String = "",
    val connectivityProbeLatencyMs: Long = -1L,
    val connectivityVerified: Boolean = false,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val reconnectAttempts: Int = 0,
    val lastErrorCategory: EdgeErrorCategory = EdgeErrorCategory.NONE,
    val lastErrorMessage: String = "",
    val events: List<EdgeDiagnosticEvent> = emptyList()
) {
    fun toRedactedReportText(): String = buildString {
        appendLine("MyTunnel Independent Edge Engine Diagnostics")
        appendLine("Transport Mode : ${transportMode.ifBlank { "N/A" }}")
        appendLine("Edge Endpoint  : $edgeHost:$edgePort (TLS=$tlsEnabled)")
        appendLine("DNS Resolved   : ${resolvedAddresses.joinToString(", ").ifBlank { "N/A" }} (${dnsDurationMs}ms)")
        appendLine("TCP Connect    : ${if (tcpConnectMs >= 0) "${tcpConnectMs}ms" else "N/A"}")
        if (tlsEnabled) {
            appendLine("TLS Session    : ${tlsProtocol.ifBlank { "N/A" }} · ${tlsCipherSuite.ifBlank { "N/A" }}")
            appendLine("TLS Cert Check : ${if (tlsCertVerified) "VERIFIED" else "NOT VERIFIED"}")
            appendLine("TLS Peer Subj  : ${tlsPeerSubject.ifBlank { "N/A" }}")
            appendLine("TLS SNI Sent   : ${sniUsed.ifBlank { "(none)" }}")
        }
        appendLine("HTTP Host Hdr  : ${httpHostHeader.ifBlank { "N/A" }}")
        appendLine("HTTP Upgrade   : ${if (httpUpgradeStatusCode > 0) "$httpUpgradeStatusCode ($httpUpgradeStatusLine)" else httpUpgradeStatusLine.ifBlank { "N/A" }}")
        appendLine("Auth Outcome   : ${authOutcome.ifBlank { "N/A" }}")
        appendLine("Tunnel Probe   : ${connectivityProbeTarget.ifBlank { "N/A" }} · verified=$connectivityVerified (${connectivityProbeLatencyMs}ms)")
        appendLine("Traffic        : rx=${rxBytes}B tx=${txBytes}B")
        appendLine("Reconnects     : $reconnectAttempts")
        if (lastErrorCategory != EdgeErrorCategory.NONE) {
            appendLine("Last Error     : ${lastErrorCategory.name} — $lastErrorMessage")
        }
        if (events.isNotEmpty()) {
            appendLine("--- Events ---")
            val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            events.takeLast(30).forEach { ev ->
                val tag = if (ev.isError) "ERR" else "INF"
                appendLine("[${fmt.format(Date(ev.timestampMs))}] [$tag/${ev.stage}] ${ev.message}")
            }
        }
    }
}

class EdgeDiagnosticsCollector(private val knownSecrets: () -> List<String> = { emptyList() }) {
    private val events = CopyOnWriteArrayList<EdgeDiagnosticEvent>()

    @Volatile
    private var snapshot = EdgeDiagnosticsReport()

    fun reset(config: EdgeConfig) {
        events.clear()
        snapshot = EdgeDiagnosticsReport(
            transportMode = config.transportMode.label,
            edgeHost = config.edgeHost,
            edgePort = config.edgePort,
            tlsEnabled = config.useTls,
            httpHostHeader = config.effectiveHttpHost()
        )
    }

    fun recordEvent(stage: String, message: String, isError: Boolean = false) {
        val clean = redact(message)
        events.add(EdgeDiagnosticEvent(System.currentTimeMillis(), stage, clean, isError))
        while (events.size > 100) {
            events.removeAt(0)
        }
        snapshot = snapshot.copy(events = events.toList())
    }

    fun update(transform: (EdgeDiagnosticsReport) -> EdgeDiagnosticsReport) {
        val updated = transform(snapshot)
        snapshot = updated.copy(
            lastErrorMessage = redact(updated.lastErrorMessage),
            authOutcome = redact(updated.authOutcome),
            httpUpgradeStatusLine = redact(updated.httpUpgradeStatusLine),
            events = events.toList()
        )
    }

    fun current(): EdgeDiagnosticsReport = snapshot.copy(events = events.toList())

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = text
            .replace(Regex("""(?i)(Bearer|Basic)\s+[A-Za-z0-9\-._~+/]+=*"""), "$1 [REDACTED]")
            .replace(Regex("""(?i)(password|token|secret|authorization)\s*[:=]\s*[^\s,;]+"""), "$1=[REDACTED]")
        for (secret in knownSecrets()) {
            if (secret.length >= 3) {
                out = out.replace(secret, "[REDACTED]")
            }
        }
        return out
    }
}
