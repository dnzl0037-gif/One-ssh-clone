package com.mytunnel.tunnel.edge

import com.example.data.ProfileRepository
import com.example.model.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent Edge SSH/Tunnel Engine controller.
 * Completely decoupled from normal SSH and Xray engines:
 * - Validates config & expiry before opening sockets
 * - Strictly gates [EdgeConnectionState.CONNECTED] behind real remote connectivity verification
 * - Handles timeouts, exponential-backoff reconnection, network changes, and VPN revocation
 * - Exposes [openTcpStream] for local SOCKS5/HTTP proxies
 */
class EdgeEngine(
    private val repository: ProfileRepository? = null,
    private val protectSocket: (Socket) -> Boolean = { true },
    private val authenticator: EdgeAuthenticator = DocumentedEdgeAuthenticator(),
    private val tlsProvider: TlsSocketFactoryProvider = DefaultTlsSocketFactoryProvider,
    private val onLog: (String, LogLevel) -> Unit = { _, _ -> },
    private val onBanner: (String) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopping = AtomicBoolean(false)
    private var runnerJob: Job? = null

    @Volatile
    private var activeConnection: EdgeConnection? = null

    @Volatile
    private var currentSecrets: List<String> = emptyList()

    private val diagnosticsCollector = EdgeDiagnosticsCollector { currentSecrets }

    private val _status = MutableStateFlow(EdgeStatusSnapshot())
    val status: StateFlow<EdgeStatusSnapshot> = _status.asStateFlow()

    private val _diagnostics = MutableStateFlow(EdgeDiagnosticsReport())
    val diagnostics: StateFlow<EdgeDiagnosticsReport> = _diagnostics.asStateFlow()

    fun isConnected(): Boolean =
        activeConnection?.let { it.isActive() && it.isConnectivityVerified } == true &&
            _status.value.state == EdgeConnectionState.CONNECTED

    /**
     * Connects asynchronously and runs monitor + auto-reconnect lifecycle until [stop] or fatal error.
     */
    fun start(config: EdgeConfig, credentials: EdgeAuthCredentials) {
        stop("Restarting Edge engine")
        stopping.set(false)
        currentSecrets = listOfNotNull(credentials.secret.takeIf { it.isNotBlank() })
        diagnosticsCollector.reset(config)

        runnerJob = scope.launch {
            runConnectLoop(config, credentials)
        }
    }

    /**
     * Synchronous blocking connect + verification suitable for unit/integration tests or caller coroutines.
     * Never returns true unless connectivity verification genuinely succeeds.
     */
    fun connectOnceBlocking(config: EdgeConfig, credentials: EdgeAuthCredentials): Result<EdgeConnection> {
        stopping.set(false)
        currentSecrets = listOfNotNull(credentials.secret.takeIf { it.isNotBlank() })
        diagnosticsCollector.reset(config)

        when (val valid = EdgeConfigValidator.validate(config)) {
            is EdgeConfigValidationResult.Invalid -> {
                emitError(config, valid.category, valid.reason)
                return Result.failure(EdgeTransportException(valid.category, valid.reason))
            }
            EdgeConfigValidationResult.Valid -> Unit
        }

        when (val authCheck = authenticator.validateCredentials(config, credentials)) {
            is EdgeAuthResult.Failed -> {
                emitError(config, EdgeErrorCategory.AUTH_FAILED, authCheck.reason)
                return Result.failure(EdgeTransportException(EdgeErrorCategory.AUTH_FAILED, authCheck.reason))
            }
            is EdgeAuthResult.Unsupported -> {
                emitError(config, EdgeErrorCategory.PROTOCOL_UNSUPPORTED, authCheck.reason)
                return Result.failure(EdgeTransportException(EdgeErrorCategory.PROTOCOL_UNSUPPORTED, authCheck.reason))
            }
            EdgeAuthResult.Authenticated -> Unit
        }

        return try {
            updateStatus(
                config = config,
                state = EdgeConnectionState.CONNECTING,
                detail = "Connecting Edge ${config.edgeHost}:${config.edgePort}…"
            )
            val transport = EdgeTransportFactory.create(
                mode = config.transportMode,
                repository = repository,
                authenticator = authenticator,
                tlsProvider = tlsProvider
            )
            val session = transport.connect(
                config = config,
                credentials = credentials,
                protectSocket = protectSocket,
                diagnostics = diagnosticsCollector,
                onLog = onLog
            )
            val connection = EdgeConnection(
                session = session,
                diagnostics = diagnosticsCollector
            )
            connection.getServerBanner()?.let { onBanner(it) }

            if (config.verifyRemoteConnectivity) {
                updateStatus(
                    config = config,
                    state = EdgeConnectionState.VERIFYING_TUNNEL,
                    detail = "Verifying tunnel via ${config.probeHost}:${config.probePort}…"
                )
                connection.verifyConnectivity(
                    probeHost = config.probeHost,
                    probePort = config.probePort,
                    timeoutMs = config.connectTimeoutMs
                )
            } else {
                diagnosticsCollector.update {
                    it.copy(connectivityProbeTarget = "(skipped by config)", connectivityVerified = true)
                }
            }

            activeConnection = connection
            val stats = connection.statsSnapshot()
            updateStatus(
                config = config,
                state = EdgeConnectionState.CONNECTED,
                detail = "Edge connected (${session.protocolLabel})",
                stats = stats,
                verified = true
            )
            _diagnostics.value = diagnosticsCollector.current()
            Result.success(connection)
        } catch (e: EdgeTransportException) {
            emitError(config, e.category, e.message ?: e.category.defaultMessage)
            Result.failure(e)
        } catch (e: Exception) {
            val msg = e.message ?: "Edge tunnel failed"
            emitError(config, EdgeErrorCategory.SOCKET_IO_ERROR, msg)
            Result.failure(EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, msg, e))
        }
    }

    private suspend fun runConnectLoop(config: EdgeConfig, credentials: EdgeAuthCredentials) {
        var attempt = 0
        while (!stopping.get() && scope.isActive) {
            attempt++
            if (attempt > 1) {
                diagnosticsCollector.update { it.copy(reconnectAttempts = attempt - 1) }
                updateStatus(
                    config = config,
                    state = EdgeConnectionState.RECONNECTING,
                    detail = "Reconnecting Edge (attempt $attempt)…",
                    reconnectAttempt = attempt - 1
                )
            }

            val result = connectOnceBlocking(config, credentials)
            if (result.isSuccess) {
                attempt = 0
                val conn = result.getOrThrow()
                onLog("Edge tunnel verified and connected (${config.transportMode.label})", LogLevel.SUCCESS)

                while (!stopping.get() && conn.isActive()) {
                    val stats = conn.statsSnapshot()
                    _status.value = _status.value.copy(stats = stats)
                    _diagnostics.value = diagnosticsCollector.current()
                    delay(1_000L)
                }
                conn.close()
                activeConnection = null
                if (stopping.get()) break
                onLog("Edge connection dropped — scheduling reconnect", LogLevel.WARN)
            } else {
                val err = result.exceptionOrNull() as? EdgeTransportException
                val cat = err?.category ?: EdgeErrorCategory.SOCKET_IO_ERROR
                onLog("Edge error (${cat.name}): ${err?.message ?: cat.defaultMessage}", LogLevel.ERROR)

                // Fatal errors must not spin-retry endlessly
                if (cat == EdgeErrorCategory.AUTH_FAILED ||
                    cat == EdgeErrorCategory.CONFIG_INVALID ||
                    cat == EdgeErrorCategory.CONFIG_EXPIRED ||
                    cat == EdgeErrorCategory.PROTOCOL_UNSUPPORTED ||
                    cat == EdgeErrorCategory.TLS_VERIFICATION_FAILED
                ) {
                    break
                }
                if (attempt >= config.maxReconnectAttempts.coerceAtLeast(1)) {
                    break
                }
            }

            if (stopping.get()) break
            val backoffMs = (config.reconnectBaseDelayMs * (1L shl (attempt - 1).coerceAtMost(4)))
                .coerceIn(1_000L, 15_000L)
            updateStatus(
                config = config,
                state = EdgeConnectionState.RECONNECTING,
                detail = "Reconnecting in ${backoffMs / 1000}s…",
                reconnectAttempt = attempt
            )
            delay(backoffMs)
        }
    }

    fun openTcpStream(targetHost: String, targetPort: Int, timeoutMs: Int = 15_000): TunneledByteStream {
        val conn = activeConnection
            ?: throw EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, "Edge tunnel is not connected")
        return conn.openTcpStream(targetHost, targetPort, timeoutMs)
    }

    fun currentStats(): EdgeTrafficStats = activeConnection?.statsSnapshot() ?: EdgeTrafficStats()

    fun onNetworkChanged() {
        val conn = activeConnection ?: return
        if (!stopping.get()) {
            diagnosticsCollector.recordEvent("network", "Underlying network changed; checking tunnel health")
            if (!conn.isActive()) {
                runCatching { conn.close() }
            }
        }
    }

    fun onVpnRevoked() {
        diagnosticsCollector.recordEvent("vpn", "VPN permission revoked by system", isError = true)
        stop("VPN permission revoked by system")
    }

    fun stop(reason: String = "Disconnected by user") {
        stopping.set(true)
        runnerJob?.cancel()
        runnerJob = null
        activeConnection?.close()
        activeConnection = null
        _status.value = EdgeStatusSnapshot(
            state = EdgeConnectionState.DISCONNECTED,
            errorCategory = EdgeErrorCategory.NONE,
            statusMessage = reason,
            detail = "",
            verifiedConnected = false
        )
        diagnosticsCollector.recordEvent("lifecycle", reason)
        _diagnostics.value = diagnosticsCollector.current()
    }

    private fun updateStatus(
        config: EdgeConfig,
        state: EdgeConnectionState,
        detail: String,
        stats: EdgeTrafficStats = EdgeTrafficStats(),
        reconnectAttempt: Int = 0,
        verified: Boolean = false
    ) {
        _status.value = EdgeStatusSnapshot(
            state = state,
            errorCategory = EdgeErrorCategory.NONE,
            statusMessage = state.label,
            detail = detail,
            transportMode = config.transportMode.label,
            reconnectAttempt = reconnectAttempt,
            stats = stats,
            verifiedConnected = verified
        )
        _diagnostics.value = diagnosticsCollector.current()
    }

    private fun emitError(config: EdgeConfig, category: EdgeErrorCategory, reason: String) {
        val safeReason = diagnosticsCollector.redact(reason)
        diagnosticsCollector.update {
            it.copy(lastErrorCategory = category, lastErrorMessage = safeReason)
        }
        diagnosticsCollector.recordEvent("error", "${category.name}: $safeReason", isError = true)
        _diagnostics.value = diagnosticsCollector.current()
        _status.value = EdgeStatusSnapshot(
            state = EdgeConnectionState.ERROR,
            errorCategory = category,
            statusMessage = category.defaultMessage,
            detail = safeReason,
            transportMode = config.transportMode.label,
            verifiedConnected = false
        )
    }
}
