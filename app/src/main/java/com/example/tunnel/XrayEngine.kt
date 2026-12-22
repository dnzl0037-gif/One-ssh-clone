package com.example.tunnel

import android.content.Context
import com.example.data.V2RayParser
import com.example.model.AppSettings
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs Xray-core (libxray.so) as a child process with generated xray.json.
 * Sets XRAY_LOCATION_ASSET=filesDir, waits up to 10s for SOCKS port readiness,
 * logs Warning/Error/failed/started lines, and notifies if the process exits unexpectedly.
 */
class XrayEngine(
    private val context: Context,
    private val onLog: (String, LogLevel) -> Unit,
    private val onUnexpectedExit: (Int) -> Unit
) {
    private val running = AtomicBoolean(false)

    @Volatile
    private var process: Process? = null
    private var outputThread: Thread? = null
    private var watchThread: Thread? = null

    fun isBinaryAvailable(): Boolean = locateBinary() != null

    private fun locateBinary(): File? {
        val libDir = File(context.applicationInfo.nativeLibraryDir)
        val candidate = File(libDir, "libxray.so")
        return if (candidate.exists() && candidate.canExecute()) candidate else null
    }

    fun start(profile: TunnelProfile, settings: AppSettings): Boolean {
        val binary = locateBinary()
        if (binary == null) {
            onLog(
                "libxray.so not bundled in this build. Push to GitHub to run the Actions workflow that compiles Xray-core.",
                LogLevel.ERROR
            )
            return false
        }

        val configJson = try {
            V2RayParser.buildXrayJson(profile.effectiveV2RayConfigForEngine(), settings)
        } catch (e: Exception) {
            onLog("Invalid V2Ray config: ${e.message ?: "JSON error"}", LogLevel.ERROR)
            return false
        }

        val configFile = File(context.filesDir, "xray.json")
        configFile.writeText(configJson)

        val pb = ProcessBuilder(binary.absolutePath, "run", "-c", configFile.absolutePath).apply {
            directory(context.filesDir)
            redirectErrorStream(true)
            environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
        }

        return try {
            onLog("Starting Xray-core engine…", LogLevel.INFO)
            val proc = pb.start()
            process = proc
            running.set(true)

            outputThread = Thread({
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            val lower = line.lowercase()
                            if (lower.contains("warning") ||
                                lower.contains("error") ||
                                lower.contains("failed") ||
                                lower.contains("started")
                            ) {
                                val level = when {
                                    lower.contains("error") || lower.contains("failed") -> LogLevel.ERROR
                                    lower.contains("warning") -> LogLevel.WARN
                                    else -> LogLevel.SUCCESS
                                }
                                onLog("[Xray] $line", level)
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }, "xray-log-reader").apply {
                isDaemon = true
                start()
            }

            watchThread = Thread({
                val exitCode = try {
                    proc.waitFor()
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (running.get()) {
                    running.set(false)
                    onLog("Xray-core exited unexpectedly (code $exitCode)", LogLevel.ERROR)
                    onUnexpectedExit(exitCode)
                }
            }, "xray-watcher").apply {
                isDaemon = true
                start()
            }

            val ready = waitForSocksPort(settings.socksPort, 10_000L)
            if (!ready) {
                onLog("V2Ray engine did not start (check the link)", LogLevel.ERROR)
                stop()
                return false
            }
            onLog("Xray SOCKS5 ready on 127.0.0.1:${settings.socksPort}", LogLevel.SUCCESS)
            true
        } catch (e: Exception) {
            onLog("V2Ray engine did not start (${e.message ?: "exec error"})", LogLevel.ERROR)
            stop()
            false
        }
    }

    private fun waitForSocksPort(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running.get() && System.currentTimeMillis() < deadline) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 350)
                    return true
                }
            } catch (_: Exception) {
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return false
    }

    fun stop() {
        running.set(false)
        watchThread?.interrupt()
        watchThread = null
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
        outputThread?.interrupt()
        outputThread = null
    }
}
