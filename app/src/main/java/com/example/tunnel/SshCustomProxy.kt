package com.example.tunnel

import android.annotation.SuppressLint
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
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Custom JSch Proxy enforcing the exact connection sequence:
 * 1. TCP connect to proxyHost:proxyPort (if proxy mode) else sshHost:sshPort.
 *    TCP_NODELAY on, keepAlive on, 15s connect timeout.
 * 2. If TLS: wrap socket in SSLSocket with SNI (skipped for raw IPs), verify certs by default,
 *    or allow insecure only when user explicitly toggled it on. Log "SSL handshake done".
 * 3. If payload is set: substitute tokens, send as ISO-8859-1, flush, split parts 150ms apart.
 * 4. Read and skip HTTP response header (capped length) before SSH banner.
 */
class SshCustomProxy(
    private val profile: TunnelProfile,
    private val protectSocket: (Socket) -> Boolean,
    private val onLog: (String, LogLevel) -> Unit
) : Proxy {
    private var activeSocket: Socket? = null
    private var activeIn: InputStream? = null
    private var activeOut: OutputStream? = null

    override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {
        val useProxy = profile.sshMode.usesProxy && profile.proxyHost.isNotBlank()
        val useTls = profile.sshMode.usesTls || profile.useTls
        val usePayload = profile.sshMode.usesPayload && profile.payload.isNotBlank()

        val connectHost = if (useProxy) profile.proxyHost.trim() else profile.sshHost.trim()
        val connectPort = if (useProxy) profile.proxyPort else profile.sshPort

        onLog("Connecting TCP to $connectHost:$connectPort…", LogLevel.INFO)
        val rawSocket = Socket()
        protectSocket(rawSocket)
        rawSocket.tcpNoDelay = true
        rawSocket.keepAlive = true
        rawSocket.soTimeout = READ_TIMEOUT_MS
        rawSocket.connect(InetSocketAddress(connectHost, connectPort), CONNECT_TIMEOUT_MS)

        var currentSocket: Socket = rawSocket
        try {
            if (useTls) {
                val sniTarget = profile.sni.trim().ifBlank { connectHost }
                val sslFactory = buildSslSocketFactory(profile.allowInsecureCert)
                val sslSocket = sslFactory.createSocket(
                    rawSocket,
                    connectHost,
                    connectPort,
                    true
                ) as SSLSocket
                sslSocket.tcpNoDelay = true
                sslSocket.keepAlive = true
                sslSocket.soTimeout = READ_TIMEOUT_MS

                if (!DeviceProfile.isRawIpAddress(sniTarget)) {
                    val params = sslSocket.sslParameters
                    params.serverNames = listOf(SNIHostName(sniTarget))
                    sslSocket.sslParameters = params
                }
                if (profile.allowInsecureCert) {
                    onLog("TLS certificate verification disabled by user", LogLevel.WARN)
                }
                sslSocket.startHandshake()
                currentSocket = sslSocket
                onLog("SSL handshake done", LogLevel.SUCCESS)
            }

            val out = currentSocket.getOutputStream()
            val input = currentSocket.getInputStream()

            if (usePayload) {
                val parts = PayloadUtils.resolvePayloadParts(
                    profile.payload,
                    profile.sshHost.trim(),
                    profile.sshPort
                )
                onLog("Sending payload (${parts.size} part${if (parts.size == 1) "" else "s"})…", LogLevel.INFO)
                for ((index, part) in parts.withIndex()) {
                    out.write(part.toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()
                    if (index < parts.lastIndex) {
                        Thread.sleep(SPLIT_DELAY_MS)
                    }
                }
                skipHttpResponseHeader(input, onLog)
            } else if (useProxy) {
                // Plain proxy mode without custom payload: send standard CONNECT request
                val connectReq = "CONNECT ${profile.sshHost.trim()}:${profile.sshPort} HTTP/1.1\r\n" +
                    "Host: ${profile.sshHost.trim()}:${profile.sshPort}\r\n" +
                    "Connection: Keep-Alive\r\n\r\n"
                onLog("Sending HTTP CONNECT via proxy…", LogLevel.INFO)
                out.write(connectReq.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                skipHttpResponseHeader(input, onLog)
            }

            // Reset read timeout for long-lived SSH session (keepalive handles dead links)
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
            throw IOException(e.message ?: "Proxy connection failed", e)
        }
    }

    private fun skipHttpResponseHeader(input: InputStream, onLog: (String, LogLevel) -> Unit) {
        val headerBytes = ByteArrayOutputStream(512)
        var state = 0 // 0: start, 1: \r, 2: \r\n, 3: \r\n\r
        var count = 0
        var peekedFirstLine = true
        while (count < MAX_HTTP_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) throw IOException("Connection closed before SSH banner")
            headerBytes.write(b)
            count++

            // If server responds directly with SSH- banner (no HTTP response), stop?
            // Note: we can't unread easily, so check if the first 4 bytes are "HTTP"
            if (count == 4 && peekedFirstLine) {
                peekedFirstLine = false
                val prefix = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
                if (!prefix.startsWith("HTTP", ignoreCase = true)) {
                    throw IOException("Unexpected non-HTTP response before SSH banner: $prefix")
                }
            }

            when (b) {
                '\r'.code -> state = when (state) {
                    2 -> 3
                    else -> 1
                }
                '\n'.code -> when (state) {
                    1 -> state = 2
                    3 -> {
                        val headerText = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
                        val statusLine = headerText.lineSequence().firstOrNull()?.trim().orEmpty()
                        onLog("HTTP response: ${statusLine.take(120)}", LogLevel.INFO)
                        return
                    }
                    2 -> {
                        // Tolerate \n\n end of header
                        val headerText = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
                        val statusLine = headerText.lineSequence().firstOrNull()?.trim().orEmpty()
                        onLog("HTTP response: ${statusLine.take(120)}", LogLevel.INFO)
                        return
                    }
                    else -> state = 2
                }
                else -> state = 0
            }
        }
        throw IOException("HTTP response header exceeded $MAX_HTTP_HEADER_BYTES bytes")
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
