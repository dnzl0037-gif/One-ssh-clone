package com.example.tunnel

import com.example.model.ConnectionState
import com.example.model.HostKeyWarning
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.TrafficSnapshot
import com.example.util.DeviceProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide state hub shared between TunnelService (foreground VPN/proxy service)
 * and the Compose UI layer.
 */
object TunnelRuntimeState {
    private const val MAX_LOG_ENTRIES = 500
    private val nextLogId = AtomicLong(1L)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _activeProtocolLabel = MutableStateFlow("SSH")
    val activeProtocolLabel: StateFlow<String> = _activeProtocolLabel.asStateFlow()

    private val _statusDetail = MutableStateFlow("")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    private val _bannerMessage = MutableStateFlow("")
    val bannerMessage: StateFlow<String> = _bannerMessage.asStateFlow()

    private val _errorBanner = MutableStateFlow<String?>(null)
    val errorBanner: StateFlow<String?> = _errorBanner.asStateFlow()

    private val _hotspotAddress = MutableStateFlow<String?>(null)
    val hotspotAddress: StateFlow<String?> = _hotspotAddress.asStateFlow()

    private val _hostKeyWarning = MutableStateFlow<HostKeyWarning?>(null)
    val hostKeyWarning: StateFlow<HostKeyWarning?> = _hostKeyWarning.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val sessionRx = AtomicLong(0L)
    private val sessionTx = AtomicLong(0L)

    fun setConnectionState(state: ConnectionState, detail: String = "") {
        _connectionState.value = state
        _statusDetail.value = detail
    }

    fun setActiveProtocolLabel(label: String) {
        _activeProtocolLabel.value = label
    }

    fun setBannerMessage(message: String) {
        _bannerMessage.value = message
    }

    fun setErrorBanner(message: String?) {
        _errorBanner.value = message
    }

    fun setHotspotAddress(address: String?) {
        _hotspotAddress.value = address
    }

    fun setHostKeyWarning(warning: HostKeyWarning?) {
        _hostKeyWarning.value = warning
    }

    fun log(message: String, level: LogLevel = LogLevel.INFO) {
        val entry = LogEntry(
            id = nextLogId.getAndIncrement(),
            timestamp = DeviceProfile.currentTimestamp(),
            message = message,
            level = level
        )
        synchronized(_logs) {
            val current = _logs.value
            val updated = if (current.size >= MAX_LOG_ENTRIES) {
                current.drop(current.size - MAX_LOG_ENTRIES + 1) + entry
            } else {
                current + entry
            }
            _logs.value = updated
        }
    }

    fun clearLogs() {
        synchronized(_logs) {
            _logs.value = emptyList()
        }
    }

    fun addRxBytes(bytes: Long) {
        if (bytes > 0L) sessionRx.addAndGet(bytes)
    }

    fun addTxBytes(bytes: Long) {
        if (bytes > 0L) sessionTx.addAndGet(bytes)
    }

    fun getSessionRx(): Long = sessionRx.get()
    fun getSessionTx(): Long = sessionTx.get()

    fun setSessionBytesFromNative(rx: Long, tx: Long) {
        if (rx >= 0L) sessionRx.set(rx)
        if (tx >= 0L) sessionTx.set(tx)
    }

    fun resetSessionCounters(totalRx: Long, totalTx: Long) {
        sessionRx.set(0L)
        sessionTx.set(0L)
        _traffic.value = TrafficSnapshot(
            totalRxBytes = totalRx,
            totalTxBytes = totalTx
        )
    }

    fun updateTrafficSnapshot(snapshot: TrafficSnapshot) {
        _traffic.value = snapshot
    }
}
