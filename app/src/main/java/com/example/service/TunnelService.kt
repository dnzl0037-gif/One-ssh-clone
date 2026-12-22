package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.MyTunnelApp
import com.example.R
import com.example.model.AppSettings
import com.example.model.ConnectionState
import com.example.model.LogLevel
import com.example.model.ProfileType
import com.example.model.TrafficSnapshot
import com.example.model.TunnelProfile
import com.example.tunnel.LocalHttpProxy
import com.example.tunnel.LocalSocks5Proxy
import com.example.tunnel.SshTunnelEngine
import com.example.tunnel.TunnelRuntimeState
import com.example.tunnel.UdpGwRelay
import com.example.tunnel.XrayEngine
import com.example.util.DeviceProfile
import com.jcraft.jsch.JSchException
import com.mytunnel.tunnel.edge.EdgeConnectionState
import com.mytunnel.tunnel.edge.EdgeCredentialStore
import com.mytunnel.tunnel.edge.EdgeEngine
import com.mytunnel.tunnel.edge.EdgeProfileAdapter
import com.mytunnel.tunnel.proxy.HttpProxyEngine
import com.mytunnel.tunnel.proxy.Socks5Engine
import com.mytunnel.tunnel.vpn.HevVpnController
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground VpnService managing SSH/V2Ray engines, independent Edge SSH engine,
 * local SOCKS5/HTTP proxies, hev-socks5-tunnel packet engine, wake/Wi-Fi locks, keep-alive pings, and auto-reconnect.
 */
class TunnelService : VpnService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isStopping = AtomicBoolean(false)

    private var mainJob: Job? = null
    private var statsJob: Job? = null
    private var pingJob: Job? = null

    private var vpnInterface: ParcelFileDescriptor? = null
    private var sshEngine: SshTunnelEngine? = null
    private var xrayEngine: XrayEngine? = null
    private var socksProxy: LocalSocks5Proxy? = null
    private var httpProxy: LocalHttpProxy? = null
    private var udpGwRelay: UdpGwRelay? = null

    private var edgeEngine: EdgeEngine? = null
    private var edgeSocksEngine: Socks5Engine? = null
    private var edgeHttpEngine: HttpProxyEngine? = null
    private var edgeVpnController: HevVpnController? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var lastTotalSavedRx = 0L
    private var lastTotalSavedTx = 0L

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel("Disconnected by user")
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (mainJob?.isActive == true) return START_STICKY
                isStopping.set(false)
                val app = application as MyTunnelApp
                val profile = app.repository.getActiveProfile()
                val settings = app.repository.settings.value
                if (profile == null) {
                    TunnelRuntimeState.log("No active profile selected", LogLevel.ERROR)
                    TunnelRuntimeState.setErrorBanner("Select or create a profile first")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (profile.isExpired()) {
                    val msg = "This profile has expired"
                    TunnelRuntimeState.log(msg, LogLevel.ERROR)
                    TunnelRuntimeState.setErrorBanner(msg)
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (profile.lockFlags.requireMobileData && !isMobileDataActive()) {
                    val msg = "Mobile data required for this locked profile"
                    TunnelRuntimeState.log(msg, LogLevel.ERROR)
                    TunnelRuntimeState.setErrorBanner(msg)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundSafe(buildNotification("${profile.type.label} · connecting…"))
                acquireLocks()
                TunnelRuntimeState.setActiveProtocolLabel(profile.effectiveModeLabel())
                TunnelRuntimeState.setErrorBanner(null)
                TunnelRuntimeState.setBannerMessage("")
                TunnelRuntimeState.setHostKeyWarning(null)
                TunnelRuntimeState.resetSessionCounters(
                    app.repository.totalRxBytes.value,
                    app.repository.totalTxBytes.value
                )
                lastTotalSavedRx = 0L
                lastTotalSavedTx = 0L
                TunnelRuntimeState.log(DeviceProfile.deviceSummaryLine(), LogLevel.INFO)
                mainJob = serviceScope.launch {
                    runTunnelLifecycle(profile, settings, app)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun runTunnelLifecycle(
        profile: TunnelProfile,
        settings: AppSettings,
        app: MyTunnelApp
    ) {
        val workers = DeviceProfile.recommendedWorkerThreads(this)
        TunnelRuntimeState.log("Worker pool: $workers threads", LogLevel.INFO)

        if (settings.shareHotspot) {
            val lanIp = DeviceProfile.findHotspotOrLanIp() ?: "0.0.0.0"
            TunnelRuntimeState.setHotspotAddress("$lanIp:${settings.socksPort} (HTTP :${settings.httpPort})")
            TunnelRuntimeState.log(
                "Hotspot sharing ON ($lanIp:${settings.socksPort}) — Warning: local proxy has NO password!",
                LogLevel.WARN
            )
        } else {
            TunnelRuntimeState.setHotspotAddress(null)
        }

        when {
            profile.usesV2RayEngine() -> runV2RayLoop(profile, settings, app)
            profile.type == ProfileType.EDGE_SSH -> runEdgeLoop(profile, settings, workers, app)
            else -> runSshLoop(profile, settings, workers, app)
        }
    }

    private suspend fun runEdgeLoop(
        profile: TunnelProfile,
        settings: AppSettings,
        workers: Int,
        app: MyTunnelApp
    ) {
        val bindAddr = if (settings.shareHotspot) "0.0.0.0" else "127.0.0.1"
        val (edgeConfig, edgeCreds) = EdgeProfileAdapter.fromTunnelProfile(profile)
        runCatching {
            EdgeCredentialStore(this).saveCredentials(edgeConfig.id, edgeCreds)
        }

        val engine = EdgeEngine(
            repository = app.repository,
            protectSocket = { sock: Socket -> if (settings.vpnMode) protect(sock) else true },
            onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) },
            onBanner = { banner -> TunnelRuntimeState.setBannerMessage(banner) }
        )
        edgeEngine = engine

        var proxiesAndVpnStarted = false
        var hevRunning = false

        engine.start(edgeConfig, edgeCreds)

        engine.status.collectLatest { snap ->
            if (isStopping.get()) return@collectLatest
            when (snap.state) {
                EdgeConnectionState.CONNECTED -> {
                    if (!proxiesAndVpnStarted && snap.verifiedConnected) {
                        val socks = Socks5Engine(
                            bindAddress = bindAddr,
                            port = settings.socksPort,
                            workerThreads = workers,
                            streamOpener = { host, port, timeout ->
                                engine.openTcpStream(host, port, timeout)
                            },
                            onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                        ).also { it.start() }
                        edgeSocksEngine = socks

                        val http = HttpProxyEngine(
                            bindAddress = bindAddr,
                            port = settings.httpPort,
                            workerThreads = workers,
                            streamOpener = { host, port, timeout ->
                                engine.openTcpStream(host, port, timeout)
                            },
                            onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                        ).also { it.start() }
                        edgeHttpEngine = http

                        if (settings.vpnMode) {
                            val vpnCtrl = HevVpnController(
                                service = this,
                                onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                            )
                            edgeVpnController = vpnCtrl
                            hevRunning = vpnCtrl.startTun(
                                sessionName = "MyTunnel · ${profile.name}",
                                settings = settings,
                                udpOverTun = false,
                                onNetworkChanged = { engine.onNetworkChanged() }
                            )
                        }
                        proxiesAndVpnStarted = true
                        startStatsLoop(app, usingNativeHev = hevRunning)
                        startKeepAlivePingLoop(settings)
                    }
                    val statusText = formatConnectedNotification(profile, settings, hevRunning)
                    updateNotification(statusText)
                    TunnelRuntimeState.setConnectionState(ConnectionState.CONNECTED, statusText)
                }
                EdgeConnectionState.ERROR -> {
                    val errText = snap.detail.ifBlank { snap.errorCategory.defaultMessage }
                    TunnelRuntimeState.log("Edge failure: $errText", LogLevel.ERROR)
                    TunnelRuntimeState.setErrorBanner(errText)
                    stopTunnel(errText)
                }
                EdgeConnectionState.DISCONNECTED -> Unit
                else -> {
                    val uiState = snap.state.toUiConnectionState()
                    val detail = snap.detail.ifBlank { snap.statusMessage }
                    updateNotification("${profile.type.label} · ${uiState.label.lowercase()}")
                    TunnelRuntimeState.setConnectionState(uiState, detail)
                }
            }
        }
    }

    private fun isMobileDataActive(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun runV2RayLoop(
        profile: TunnelProfile,
        settings: AppSettings,
        app: MyTunnelApp
    ) {
        TunnelRuntimeState.setConnectionState(ConnectionState.CONNECTING, "Starting Xray-core…")
        val engine = XrayEngine(
            context = this,
            onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) },
            onUnexpectedExit = {
                if (!isStopping.get()) {
                    stopTunnel("Xray-core stopped unexpectedly")
                }
            }
        )
        xrayEngine = engine
        val started = engine.start(profile, settings)
        if (!started || isStopping.get()) {
            if (!isStopping.get()) {
                TunnelRuntimeState.setErrorBanner(getString(R.string.msg_xray_failed))
                stopTunnel(getString(R.string.msg_xray_failed))
            }
            return
        }

        val tunStarted = startVpnOrProxyMode(profile, settings, isV2Ray = true)
        if (!tunStarted && settings.vpnMode) {
            TunnelRuntimeState.log(
                "Falling back to Proxy mode (SOCKS 127.0.0.1:${settings.socksPort})",
                LogLevel.WARN
            )
        }

        val statusText = formatConnectedNotification(profile, settings, tunStarted)
        updateNotification(statusText)
        TunnelRuntimeState.setConnectionState(ConnectionState.CONNECTED, statusText)
        startStatsLoop(app, usingNativeHev = tunStarted)
        startKeepAlivePingLoop(settings)
    }

    private suspend fun runSshLoop(
        profile: TunnelProfile,
        settings: AppSettings,
        workers: Int,
        app: MyTunnelApp
    ) {
        val bindAddr = if (settings.shareHotspot) "0.0.0.0" else "127.0.0.1"
        val engine = SshTunnelEngine(
            repository = app.repository,
            protectSocket = { sock: Socket -> if (settings.vpnMode) protect(sock) else true },
            onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) },
            onBanner = { banner -> TunnelRuntimeState.setBannerMessage(banner) }
        )
        sshEngine = engine

        var attempt = 0
        var proxiesStarted = false
        var hevRunning = false

        while (!isStopping.get() && serviceScope.isActive) {
            attempt++
            val state = if (attempt == 1) ConnectionState.CONNECTING else ConnectionState.RECONNECTING
            TunnelRuntimeState.setConnectionState(
                state,
                if (attempt == 1) "Connecting SSH…" else "Reconnecting (attempt $attempt)…"
            )
            updateNotification("${profile.type.label} · ${state.label.lowercase()}")

            try {
                engine.connect(profile)
                attempt = 0

                // Start UDPGW relay if enabled
                udpGwRelay?.stop()
                val relay = if (settings.udpEnabled) {
                    UdpGwRelay(
                        sessionProvider = { engine.session },
                        udpgwPort = settings.udpgwPort,
                        onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                    ).also { it.start() }
                } else null
                udpGwRelay = relay

                if (!proxiesStarted) {
                    socksProxy = LocalSocks5Proxy(
                        bindAddress = bindAddr,
                        port = settings.socksPort,
                        workerThreads = workers,
                        udpEnabled = settings.udpEnabled,
                        sessionProvider = { engine.session },
                        udpGwRelay = relay,
                        onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                    ).also { it.start() }

                    httpProxy = LocalHttpProxy(
                        bindAddress = bindAddr,
                        port = settings.httpPort,
                        workerThreads = workers,
                        sessionProvider = { engine.session },
                        onLog = { msg, lvl -> TunnelRuntimeState.log(msg, lvl) }
                    ).also { it.start() }

                    proxiesStarted = true
                    hevRunning = startVpnOrProxyMode(profile, settings, isV2Ray = false)
                    startStatsLoop(app, usingNativeHev = hevRunning)
                    startKeepAlivePingLoop(settings)
                }

                val statusText = formatConnectedNotification(profile, settings, hevRunning)
                updateNotification(statusText)
                TunnelRuntimeState.setConnectionState(ConnectionState.CONNECTED, statusText)
                TunnelRuntimeState.log(statusText, LogLevel.SUCCESS)

                // Monitor session until dropped
                while (!isStopping.get() && engine.isConnected()) {
                    delay(1_000L)
                }
                if (isStopping.get()) break
                TunnelRuntimeState.log("SSH session dropped — reconnecting…", LogLevel.WARN)
            } catch (e: JSchException) {
                val msg = e.message.orEmpty()
                if (msg.contains("Auth fail", ignoreCase = true)) {
                    val authErr = getString(R.string.msg_auth_failed)
                    TunnelRuntimeState.log(authErr, LogLevel.ERROR)
                    TunnelRuntimeState.setErrorBanner(authErr)
                    stopTunnel(authErr)
                    return
                }
                TunnelRuntimeState.log("SSH error: $msg", LogLevel.ERROR)
            } catch (e: Exception) {
                TunnelRuntimeState.log("Tunnel error: ${e.message ?: "unknown"}", LogLevel.ERROR)
            }

            if (isStopping.get()) break
            val waitSec = attempt.coerceIn(1, 15)
            TunnelRuntimeState.setConnectionState(
                ConnectionState.RECONNECTING,
                "Reconnecting in ${waitSec}s…"
            )
            TunnelRuntimeState.log("Reconnecting in ${waitSec}s…", LogLevel.WARN)
            delay(waitSec * 1_000L)
        }
    }

    private fun startVpnOrProxyMode(
        profile: TunnelProfile,
        settings: AppSettings,
        isV2Ray: Boolean
    ): Boolean {
        if (!settings.vpnMode) {
            TunnelRuntimeState.log(
                "Proxy mode active — SOCKS 127.0.0.1:${settings.socksPort}, HTTP 127.0.0.1:${settings.httpPort}",
                LogLevel.INFO
            )
            return false
        }

        if (!TProxyService.isNativeLoaded) {
            TunnelRuntimeState.log(
                "libhev-socks5-tunnel.so not bundled yet. Running local proxies only; push to GitHub Actions to compile the native VPN engine.",
                LogLevel.WARN
            )
            return false
        }

        return try {
            val builder = Builder()
                .setSession("MyTunnel · ${profile.name}")
                .setMtu(8500)
                .addAddress("198.18.0.1", 32)
                .addAddress("fc00::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("198.18.0.2")

            // Always exclude self to prevent routing loop
            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {
            }
            for (pkg in settings.excludedApps) {
                if (pkg == packageName) continue
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                }
            }

            val pfd = builder.establish() ?: run {
                TunnelRuntimeState.log("VPN permission not granted or interface refused", LogLevel.ERROR)
                return false
            }
            vpnInterface = pfd

            val udpMode = if (isV2Ray) "udp" else "tcp"
            val hevYaml = """
                tunnel:
                  mtu: 8500
                  ipv4: 198.18.0.1
                  ipv6: 'fc00::1'
                socks5:
                  port: ${settings.socksPort}
                  address: 127.0.0.1
                  udp: '$udpMode'
                mapdns:
                  address: 198.18.0.2
                  port: 53
                  network: 100.64.0.0
                  netmask: 255.192.0.0
                  cache-size: 10000
                misc:
                  task-stack-size: 81920
                  connect-timeout: 15000
                  log-level: warn
            """.trimIndent()

            val configFile = File(filesDir, "hev.yml")
            configFile.writeText(hevYaml)

            val ok = TProxyService.startSafely(configFile.absolutePath, pfd.fd)
            if (ok) {
                TunnelRuntimeState.log("VPN interface established (hev-socks5-tunnel, udp=$udpMode)", LogLevel.SUCCESS)
            } else {
                TunnelRuntimeState.log("Failed to start hev-socks5-tunnel native service", LogLevel.ERROR)
            }
            ok
        } catch (e: Exception) {
            TunnelRuntimeState.log("VPN setup error: ${e.message ?: "unknown"}", LogLevel.ERROR)
            false
        }
    }

    private fun startStatsLoop(app: MyTunnelApp, usingNativeHev: Boolean) {
        statsJob?.cancel()
        val startMs = System.currentTimeMillis()
        var prevRx = 0L
        var prevTx = 0L
        val downHist = ArrayDeque<Long>().apply { repeat(24) { add(0L) } }
        val upHist = ArrayDeque<Long>().apply { repeat(24) { add(0L) } }

        val startUidRx = TrafficStats.getUidRxBytes(android.os.Process.myUid()).coerceAtLeast(0L)
        val startUidTx = TrafficStats.getUidTxBytes(android.os.Process.myUid()).coerceAtLeast(0L)

        statsJob = serviceScope.launch {
            while (isActive && !isStopping.get()) {
                delay(1_000L)
                val (rx, tx) = if (usingNativeHev && TProxyService.isNativeLoaded) {
                    val s = TProxyService.getStatsSafely()
                    // hev stats: [tx_packets, tx_bytes, rx_packets, rx_bytes]
                    if (s.size >= 4) s[3] to s[1] else TunnelRuntimeState.getSessionRx() to TunnelRuntimeState.getSessionTx()
                } else {
                    val sRx = TunnelRuntimeState.getSessionRx()
                    val sTx = TunnelRuntimeState.getSessionTx()
                    if (sRx == 0L && sTx == 0L) {
                        val uRx = (TrafficStats.getUidRxBytes(android.os.Process.myUid()) - startUidRx).coerceAtLeast(0L)
                        val uTx = (TrafficStats.getUidTxBytes(android.os.Process.myUid()) - startUidTx).coerceAtLeast(0L)
                        uRx to uTx
                    } else sRx to sTx
                }

                val downSpeed = (rx - prevRx).coerceAtLeast(0L)
                val upSpeed = (tx - prevTx).coerceAtLeast(0L)
                prevRx = rx
                prevTx = tx

                val rxDelta = (rx - lastTotalSavedRx).coerceAtLeast(0L)
                val txDelta = (tx - lastTotalSavedTx).coerceAtLeast(0L)
                if (rxDelta > 0L || txDelta > 0L) {
                    app.repository.addTotalTraffic(rxDelta, txDelta)
                    lastTotalSavedRx = rx
                    lastTotalSavedTx = tx
                }

                downHist.removeFirst()
                downHist.addLast(downSpeed)
                upHist.removeFirst()
                upHist.addLast(upSpeed)

                TunnelRuntimeState.updateTrafficSnapshot(
                    TrafficSnapshot(
                        downSpeedBps = downSpeed,
                        upSpeedBps = upSpeed,
                        sessionRxBytes = rx,
                        sessionTxBytes = tx,
                        totalRxBytes = app.repository.totalRxBytes.value,
                        totalTxBytes = app.repository.totalTxBytes.value,
                        downHistory = downHist.toList(),
                        upHistory = upHist.toList(),
                        elapsedSeconds = (System.currentTimeMillis() - startMs) / 1_000L
                    )
                )
            }
        }
    }

    private fun startKeepAlivePingLoop(settings: AppSettings) {
        pingJob?.cancel()
        if (!settings.pingEnabled) return
        val intervalMs = settings.pingSeconds.coerceIn(3, 300) * 1_000L
        pingJob = serviceScope.launch {
            while (isActive && !isStopping.get()) {
                if (TunnelRuntimeState.connectionState.value == ConnectionState.CONNECTED) {
                    performSocksPing(settings.socksPort)
                }
                delay(intervalMs)
            }
        }
    }

    private fun performSocksPing(socksPort: Int) {
        val start = System.nanoTime()
        try {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
            val url = java.net.URL("http://connectivitycheck.gstatic.com/generate_204")
            val conn = (url.openConnection(proxy) as java.net.HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "GET"
                useCaches = false
            }
            try {
                val code = conn.responseCode
                val ms = (System.nanoTime() - start) / 1_000_000L
                val level = when {
                    ms < 150 -> LogLevel.PING_GREEN
                    ms < 400 -> LogLevel.PING_YELLOW
                    ms < 800 -> LogLevel.PING_ORANGE
                    else -> LogLevel.PING_RED
                }
                TunnelRuntimeState.log("Ping: ${ms} ms (HTTP $code)", level)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            TunnelRuntimeState.log("Ping failed: ${e.message ?: "timeout"}", LogLevel.PING_RED)
        }
    }

    private fun formatConnectedNotification(
        profile: TunnelProfile,
        settings: AppSettings,
        vpnActive: Boolean
    ): String {
        val proto = profile.type.label
        return if (vpnActive) {
            "$proto · connected · VPN on"
        } else {
            "$proto · connected · SOCKS 127.0.0.1:${settings.socksPort}"
        }
    }

    private fun stopTunnel(reason: String) {
        if (isStopping.getAndSet(true)) return
        statsJob?.cancel()
        pingJob?.cancel()
        mainJob?.cancel()

        serviceScope.launch(Dispatchers.IO) {
            runCatching { edgeVpnController?.stopTun() }
            edgeVpnController = null
            edgeSocksEngine?.stop()
            edgeSocksEngine = null
            edgeHttpEngine?.stop()
            edgeHttpEngine = null
            edgeEngine?.stop(reason)
            edgeEngine = null

            try {
                TProxyService.stopSafely()
            } catch (_: Exception) {
            }
            try {
                vpnInterface?.close()
            } catch (_: Exception) {
            }
            vpnInterface = null

            socksProxy?.stop()
            socksProxy = null
            httpProxy?.stop()
            httpProxy = null
            udpGwRelay?.stop()
            udpGwRelay = null
            sshEngine?.disconnect()
            sshEngine = null
            xrayEngine?.stop()
            xrayEngine = null

            releaseLocks()
            TunnelRuntimeState.setHotspotAddress(null)
            TunnelRuntimeState.setConnectionState(ConnectionState.DISCONNECTED, "")
            TunnelRuntimeState.log(reason, LogLevel.INFO)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onRevoke() {
        edgeEngine?.onVpnRevoked()
        stopTunnel("VPN permission revoked by system")
        super.onRevoke()
    }

    override fun onDestroy() {
        if (!isStopping.get()) {
            stopTunnel("Service destroyed")
        }
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyTunnel::TunnelWakeLock").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "MyTunnel::TunnelWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_connection),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_connection_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TunnelService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.action_disconnect), stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "connection_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.example.action.START_TUNNEL"
        const val ACTION_STOP = "com.example.action.STOP_TUNNEL"

        fun start(context: Context) {
            val intent = Intent(context, TunnelService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TunnelService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }
    }
}
