package com.example.tunnel

import android.annotation.SuppressLint
import android.os.Build
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.example.util.DeviceProfile
import com.example.util.PayloadUtils
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.SocketFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Custom JSch Proxy for Edge SSH (CDN-tunneling bypass mode):
 * 1. Connects TCP to edgeAddress:edgePort (defaults: 443 for TLS, 80 for plain HTTP).
 * 2. If TLS enabled:
 *    - Uses separate SNI from the HTTP Host header so SNI-based filtering sees edgeSni while
 *      backend CDN routing uses edgeHost.
 *    - Bypass toggle ("CDN tunnel · Bypass"): disables strict TLS endpoint/SNI hostname matching
 *      so SNI and Host/address can diverge freely. Certificate chain verification stays enabled
 *      unless the user explicitly enables allowInsecureCert.
 *    - Fake SNI option (Android 9+ / API 28+): sends decoy edgeFakeSniHost in the TLS ClientHello
 *      SNI extension, then forwards the real target Host header inside the encrypted HTTP Upgrade.
 * 3. Sends HTTP/WebSocket Upgrade payload (custom edgePayload or auto-built GET Upgrade) using
 *    edgeHost as the Host header and edgePath as the request path, splitting parts 150ms apart.
 * 4. Reads and skips the HTTP response header (capped at 16 KB) before handing off to JSch SSH.
 */
class EdgeSshCustomProxy(
    private val profile: TunnelProfile,
    private val protectSocket: (Socket) -> Boolean,
    private val onLog: (String, LogLevel) -> Unit
) : Proxy {
    private var activeSocket: Socket? = null
    private var activeIn: InputStream? = null
    private var activeOut: OutputStream? = null

    override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {
        val edgeAddr = profile.edgeAddress.trim().ifBlank { profile.sshHost.trim() }
        val edgePort = profile.edgePort
        val realHostHeader = profile.edgeHost.trim().ifBlank {
            profile.sshHost.trim().ifBlank { edgeAddr }
        }
        val path = profile.edgePath.trim().ifBlank { "/" }.let {
            if (it.startsWith("/")) it else "/$it"
        }
        val useTls = profile.edgeUseTls
        val bypass = profile.edgeBypass

        val modeLabel = profile.effectiveModeLabel()
        onLog("[$modeLabel] Connecting TCP to edge $edgeAddr:$edgePort…", LogLevel.INFO)

        val rawSocket = Socket()
        protectSocket(rawSocket)
        rawSocket.tcpNoDelay = true
        rawSocket.keepAlive = true
        rawSocket.soTimeout = READ_TIMEOUT_MS
        rawSocket.connect(InetSocketAddress(edgeAddr, edgePort), CONNECT_TIMEOUT_MS)

        var currentSocket: Socket = rawSocket
        try {
            val effectiveSni = resolveEffectiveSni(edgeAddr, realHostHeader)

            if (useTls) {
                val sslFactory = buildSslSocketFactory(profile.allowInsecureCert)
                val sslSocket = sslFactory.createSocket(
                    rawSocket,
                    edgeAddr,
                    edgePort,
                    true
                ) as SSLSocket
                sslSocket.tcpNoDelay = true
                sslSocket.keepAlive = true
                sslSocket.soTimeout = READ_TIMEOUT_MS

                val params = sslSocket.sslParameters
                if (effectiveSni != null && !DeviceProfile.isRawIpAddress(effectiveSni)) {
                    params.serverNames = listOf(SNIHostName(effectiveSni))
                }
                if (bypass) {
                    // Relax strict TLS/SNI endpoint matching so SNI and Host may diverge freely
                    params.endpointIdentificationAlgorithm = ""
                    onLog("Bypass ON: relaxed TLS/SNI hostname matching rules", LogLevel.WARN)
                } else {
                    params.endpointIdentificationAlgorithm = "HTTPS"
                }
                sslSocket.sslParameters = params

                if (profile.allowInsecureCert) {
                    onLog("TLS certificate verification disabled by user", LogLevel.WARN)
                }

                if (profile.edgeFakeSniEnabled) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val decoy = effectiveSni ?: "none"
                        onLog("Fake SNI active (Android 9+): handshake SNI='$decoy' → Host='$realHostHeader'", LogLevel.INFO)
                    } else {
                        onLog("Fake SNI requires Android 9+; using standard SNI handshake", LogLevel.WARN)
                    }
                } else if (effectiveSni != null) {
                    onLog("TLS SNI='$effectiveSni' · HTTP Host='$realHostHeader'", LogLevel.INFO)
                }

                sslSocket.startHandshake()

                // Verify hostname explicitly only when Bypass is OFF and cert verification is ON
                if (!bypass && !profile.allowInsecureCert) {
                    val verifyTarget = effectiveSni ?: edgeAddr
                    val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                    if (!verifier.verify(verifyTarget, sslSocket.session)) {
                        throw SSLPeerUnverifiedException(
                            "Hostname mismatch for '$verifyTarget' (enable Bypass to diverge SNI and Host)"
                        )
                    }
                }

                currentSocket = sslSocket
                onLog("SSL handshake done", LogLevel.SUCCESS)
            } else {
                onLog("Plain HTTP edge tunnel · Host='$realHostHeader'", LogLevel.INFO)
            }

            val out = currentSocket.getOutputStream()
            val input = currentSocket.getInputStream()

            val payloadTemplate = profile.edgePayload.trim().ifBlank {
                buildDefaultEdgeUpgradePayload(path, realHostHeader, profile.edgeFakeSniEnabled)
            }
            val parts = PayloadUtils.resolvePayloadParts(
                rawPayload = payloadTemplate,
                sshHost = realHostHeader,
                sshPort = edgePort,
                edgeHost = realHostHeader,
                sni = effectiveSni.orEmpty(),
                path = path
            )
            onLog("Sending edge HTTP Upgrade (${parts.size} part${if (parts.size == 1) "" else "s"})…", LogLevel.INFO)
            for ((index, part) in parts.withIndex()) {
                out.write(part.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                if (index < parts.lastIndex) {
                    Thread.sleep(SPLIT_DELAY_MS)
                }
            }

            skipHttpResponseHeader(input, onLog)

            currentSocket.soTimeout = 0
            activeSocket = currentSocket
            activeIn = input
            activeOut = out
        } catch (e: Exception) {
            try {
                currentSocket.close()
            } catch (_: Exception) {
            }
            if (e is IOException) throw e
            throw IOException(e.message ?: "Edge SSH connection failed", e)
        }
    }

    private fun resolveEffectiveSni(edgeAddr: String, realHostHeader: String): String? {
        if (!profile.edgeUseTls) return null
        if (profile.edgeFakeSniEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val fake = profile.edgeFakeSniHost.trim()
            if (fake.isNotBlank() && !DeviceProfile.isRawIpAddress(fake)) return fake
        }
        val explicitSni = profile.edgeSni.trim()
        if (explicitSni.isNotBlank()) return explicitSni
        if (!DeviceProfile.isRawIpAddress(edgeAddr)) return edgeAddr
        if (!DeviceProfile.isRawIpAddress(realHostHeader)) return realHostHeader
        return null
    }

    private fun buildDefaultEdgeUpgradePayload(
        path: String,
        hostHeader: String,
        splitForFakeSni: Boolean
    ): String {
        return if (splitForFakeSni && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            "GET $path HTTP/1.1[crlf][split]Host: $hostHeader[crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]"
        } else {
            "GET $path HTTP/1.1[crlf]Host: $hostHeader[crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]"
        }
    }

    private fun skipHttpResponseHeader(input: InputStream, onLog: (String, LogLevel) -> Unit) {
        val headerBytes = ByteArrayOutputStream(512)
        var state = 0
        var count = 0
        var checkedPrefix = false
        while (count < MAX_HTTP_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) throw IOException("Edge server closed connection before SSH banner")
            headerBytes.write(b)
            count++

            if (count == 4 && !checkedPrefix) {
                checkedPrefix = true
                val prefix = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
                if (!prefix.startsWith("HTTP", ignoreCase = true)) {
                    throw IOException("Unexpected non-HTTP response from edge: $prefix")
                }
            }

            when (b) {
                '\r'.code -> state = if (state == 2) 3 else 1
                '\n'.code -> when (state) {
                    1 -> state = 2
                    3, 2 -> {
                        val headerText = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
                        val statusLine = headerText.lineSequence().firstOrNull()?.trim().orEmpty()
                        onLog("Edge response: ${statusLine.take(120)}", LogLevel.INFO)
                        return
                    }
                    else -> state = 2
                }
                else -> state = 0
            }
        }
        throw IOException("Edge HTTP response header exceeded $MAX_HTTP_HEADER_BYTES bytes")
    }

    override fun getInputStream(): InputStream? = activeIn
    override fun getOutputStream(): OutputStream? = activeOut
    override fun getSocket(): Socket? = activeSocket

    override fun close() {
        try {
            activeSocket?.close()
        } catch (_: Exception) {
        } finally {
            activeSocket = null
            activeIn = null
            activeOut = null
        }
    }

    private fun buildSslSocketFactory(allowInsecure: Boolean): SSLSocketFactory {
        if (!allowInsecure) {
            return SSLSocketFactory.getDefault() as SSLSocketFactory
        }
        val trustAll = arrayOf<TrustManager>(
            @SuppressLint("CustomX509TrustManager")
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        )
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustAll, SecureRandom())
        return ctx.socketFactory
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val SPLIT_DELAY_MS = 150L
        private const val MAX_HTTP_HEADER_BYTES = 16 * 1024
    }
}
