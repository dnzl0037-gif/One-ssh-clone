package com.mytunnel.tunnel.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.example.model.AppSettings
import com.example.model.LogLevel
import hev.htproxy.TProxyService
import java.io.File

/**
 * Reusable Android VPN TUN + `libhev-socks5-tunnel.so` controller.
 * Ensures self-exclusion to prevent routing loops and registers network-change callbacks.
 */
class HevVpnController(
    private val service: VpnService,
    private val onLog: (String, LogLevel) -> Unit = { _, _ -> }
) {
    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun isTunActive(): Boolean = vpnInterface != null

    fun startTun(
        sessionName: String,
        settings: AppSettings,
        udpOverTun: Boolean = false,
        onNetworkChanged: () -> Unit = {}
    ): Boolean {
        if (!TProxyService.isNativeLoaded) {
            onLog(
                "libhev-socks5-tunnel.so not bundled yet; running local proxy mode only.",
                LogLevel.WARN
            )
            return false
        }
        return try {
            val builder = service.Builder()
                .setSession(sessionName)
                .setMtu(8500)
                .addAddress("198.18.0.1", 32)
                .addAddress("fc00::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("198.18.0.2")

            runCatching { builder.addDisallowedApplication(service.packageName) }
            for (pkg in settings.excludedApps) {
                if (pkg == service.packageName) continue
                runCatching { builder.addDisallowedApplication(pkg) }
            }

            val pfd = builder.establish() ?: run {
                onLog("VPN permission not granted or TUN interface refused", LogLevel.ERROR)
                return false
            }
            vpnInterface = pfd

            val udpMode = if (udpOverTun) "udp" else "tcp"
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

            val configFile = File(service.filesDir, "hev_edge.yml")
            configFile.writeText(hevYaml)
            val ok = TProxyService.startSafely(configFile.absolutePath, pfd.fd)
            if (ok) {
                registerNetworkCallback(onNetworkChanged)
                onLog("VPN TUN started via hev-socks5-tunnel (127.0.0.1:${settings.socksPort})", LogLevel.SUCCESS)
            } else {
                stopTun()
                onLog("Failed to start hev-socks5-tunnel native service", LogLevel.ERROR)
            }
            ok
        } catch (e: Exception) {
            stopTun()
            onLog("VPN TUN setup failed: ${e.message ?: "unknown"}", LogLevel.ERROR)
            false
        }
    }

    fun getNativeStats(): LongArray = TProxyService.getStatsSafely()

    private fun registerNetworkCallback(onNetworkChanged: () -> Unit) {
        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        unregisterNetworkCallback()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onNetworkChanged()
            }

            override fun onLost(network: Network) {
                onNetworkChanged()
            }
        }
        networkCallback = cb
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    fun stopTun() {
        unregisterNetworkCallback()
        runCatching { TProxyService.stopSafely() }
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }
}

/**
 * Standalone [VpnService] facade in `com.mytunnel.tunnel.vpn` matching the modular package layout.
 * Note: [com.example.service.TunnelService] remains the registered manifest service for UI/intent continuity
 * and delegates Edge SSH profiles to [com.mytunnel.tunnel.edge.EdgeEngine] + [HevVpnController].
 */
class TunnelVpnService : VpnService() {
    private val vpnController by lazy { HevVpnController(this) }

    override fun onRevoke() {
        vpnController.stopTun()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        vpnController.stopTun()
        super.onDestroy()
    }
}
