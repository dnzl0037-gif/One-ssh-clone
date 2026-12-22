package com.example.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DeviceProfile {
    fun deviceSummaryLine(): String {
        val cores = Runtime.getRuntime().availableProcessors()
        val is64 = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val arch = if (is64) "64-bit" else "32-bit"
        return "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $cores cores · $arch"
    }

    fun recommendedWorkerThreads(context: Context): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val is32Bit = Build.SUPPORTED_64_BIT_ABIS.isEmpty()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice ?: false
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val isLowEnd = cores <= 4 || is32Bit || lowRam || totalRamMb < 3072L
        return if (isLowEnd) 8 else 24
    }

    fun isRawIpAddress(host: String): Boolean {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        val ipv4 = Regex("^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$")
        return ipv4.matches(clean) || ":" in clean
    }

    fun findHotspotOrLanIp(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (name.contains("ap") || name.contains("wlan") || name.contains("rndis") || name.contains("swlan")) {
                            if (ip.startsWith("192.168.") || ip.startsWith("172.") || ip.startsWith("10.")) {
                                if (name.contains("ap") || name.contains("rndis") || name.contains("swlan")) {
                                    return ip
                                }
                                fallback = ip
                            }
                        } else if (fallback == null) {
                            fallback = ip
                        }
                    }
                }
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            b >= 1024.0 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> "${bytes.coerceAtLeast(0L)} B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f MB/s", b / (1024.0 * 1024.0))
            b >= 1024.0 -> String.format(Locale.US, "%.1f KB/s", b / 1024.0)
            else -> "${bytesPerSec.coerceAtLeast(0L)} B/s"
        }
    }

    fun formatTimer(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
    }

    fun currentTimestamp(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
}
