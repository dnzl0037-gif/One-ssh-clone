package com.example.tunnel

import android.util.Base64
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.SocketFactory
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Domain-Fronted TLS proxy for JSch (SSH-over-WebSocket).
 * 1. Connects TCP directly to frontedEdgeHost:frontedPort (CDN/edge IP or host).
 * 2. Performs TLS handshake sending frontedDecoySni as SNI and strictly verifies the
 *    certificate against that decoy SNI hostname.
 * 3. Sends an HTTP WebSocket upgrade with Host: frontedBackendHost so the CDN routes
 *    the WebSocket stream to the real SSH-WS origin.
 * 4. Wraps the TLS stream in RFC 6455 binary WebSocket framing for JSch.
 */
class FrontedTlsSshProxy(
    private val profile: TunnelProfile,
    private val protectSocket: (Socket) -> Boolean,
    private val onLog: (String, LogLevel) -> Unit
) : Proxy {
    private var sslSocket: SSLSocket? = null
    private var wsIn: InputStream? = null
    private var wsOut: OutputStream? = null

    override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {
        val edgeHost = profile.frontedEdgeHost.trim().ifBlank { host.orEmpty() }
        val edgePort = profile.frontedPort.coerceIn(1, 65535)
        val decoySni = profile.frontedDecoySni.trim().ifBlank { edgeHost }
        val backendHost = profile.frontedBackendHost.trim().ifBlank { edgeHost }
        val path = profile.frontedPath.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
        val connectTimeout = if (timeout > 0) timeout.coerceAtMost(15_000) else 15_000

        onLog("Fronted TLS: connecting to edge $edgeHost:$edgePort…", LogLevel.INFO)
        val raw = Socket().apply {
            tcpNoDelay = true
            keepAlive = true
        }
        protectSocket(raw)
        raw.connect(InetSocketAddress(edgeHost, edgePort), connectTimeout)
        raw.soTimeout = 30_000

        val tlsFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val wrapped = (tlsFactory.createSocket(raw, decoySni, edgePort, true) as SSLSocket).apply {
            if (!isIpLiteral(decoySni)) {
                val params = sslParameters
                params.serverNames = listOf(SNIHostName(decoySni))
                sslParameters = params
            }
            useClientMode = true
        }
        wrapped.startHandshake()

        // Strictly verify the server certificate against the decoy SNI's certificate
        if (!isIpLiteral(decoySni)) {
            val verified = HttpsURLConnection.getDefaultHostnameVerifier()
                .verify(decoySni, wrapped.session)
            if (!verified) {
                try {
                    wrapped.close()
                } catch (_: Exception) {
                }
                throw IOException("Fronted TLS hostname verification failed for SNI $decoySni")
            }
        }
        onLog("Fronted TLS handshake verified (SNI=$decoySni)", LogLevel.INFO)

        // WebSocket HTTP Upgrade with real backend Host header
        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
        val upgradeReq = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(backendHost).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("\r\n")
        }

        val rawOut = wrapped.outputStream
        rawOut.write(upgradeReq.toByteArray(StandardCharsets.ISO_8859_1))
        rawOut.flush()

        val rawIn = wrapped.inputStream
        val headerResp = readHttpHeader(rawIn)
        val statusLine = headerResp.lineSequence().firstOrNull().orEmpty()
        if (!statusLine.contains(" 101 ")) {
            try {
                wrapped.close()
            } catch (_: Exception) {
            }
            throw IOException("Fronted WebSocket upgrade failed: ${statusLine.ifBlank { "no HTTP 101" }}")
        }
        onLog("Fronted WebSocket tunnel open (Host=$backendHost)", LogLevel.SUCCESS)

        wrapped.soTimeout = 0
        sslSocket = wrapped
        wsIn = WebSocketBinaryInputStream(rawIn, rawOut)
        wsOut = WebSocketBinaryOutputStream(rawOut)
    }

    override fun getInputStream(): InputStream =
        wsIn ?: throw IOException("Fronted TLS WebSocket stream is not connected")

    override fun getOutputStream(): OutputStream =
        wsOut ?: throw IOException("Fronted TLS WebSocket stream is not connected")

    override fun getSocket(): Socket? = sslSocket

    override fun close() {
        try {
            wsOut?.close()
        } catch (_: Exception) {
        }
        try {
            sslSocket?.close()
        } catch (_: Exception) {
        }
        wsIn = null
        wsOut = null
        sslSocket = null
    }

    private fun readHttpHeader(input: InputStream): String {
        val sb = StringBuilder()
        var matched = 0
        var count = 0
        while (count < 16_384) {
            val b = input.read()
            if (b == -1) break
            sb.append(b.toChar())
            count++
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        return sb.toString()
    }

    private fun isIpLiteral(host: String): Boolean {
        val clean = host.trim()
        val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        return ipv4.matches(clean) || clean.contains(':')
    }

    private class WebSocketBinaryInputStream(
        private val rawIn: InputStream,
        private val rawOut: OutputStream
    ) : InputStream() {
        private var currentFrame: ByteArray = ByteArray(0)
        private var offset = 0

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n == -1) -1 else (one[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (offset >= currentFrame.size) {
                if (!readNextDataFrame()) return -1
            }
            val avail = currentFrame.size - offset
            val toCopy = avail.coerceAtMost(len)
            System.arraycopy(currentFrame, offset, b, off, toCopy)
            offset += toCopy
            return toCopy
        }

        private fun readNextDataFrame(): Boolean {
            while (true) {
                val b0 = rawIn.read()
                if (b0 == -1) return false
                val b1 = rawIn.read()
                if (b1 == -1) throw EOFException("Unexpected EOF in WebSocket header")

                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    val hi = rawIn.read()
                    val lo = rawIn.read()
                    if (hi < 0 || lo < 0) throw EOFException("Truncated WebSocket length")
                    len = ((hi shl 8) or lo).toLong()
                } else if (len == 127L) {
                    len = 0L
                    for (i in 0 until 8) {
                        val next = rawIn.read()
                        if (next < 0) throw EOFException("Truncated WebSocket 64-bit length")
                        len = (len shl 8) or next.toLong()
                    }
                }
                if (len > 4 * 1024 * 1024) {
                    throw IOException("WebSocket frame too large: $len")
                }

                val maskKey = ByteArray(4)
                if (masked) readFully(maskKey)
                val payload = ByteArray(len.toInt())
                readFully(payload)
                if (masked) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                    }
                }

                when (opcode) {
                    0x01, 0x02, 0x00 -> {
                        if (payload.isEmpty()) continue
                        currentFrame = payload
                        offset = 0
                        return true
                    }
                    0x08 -> return false // Close frame
                    0x09 -> sendPong(payload) // Ping -> Pong
                    0x0A -> continue // Pong
                    else -> continue
                }
            }
        }

        private fun readFully(dest: ByteArray) {
            var pos = 0
            while (pos < dest.size) {
                val n = rawIn.read(dest, pos, dest.size - pos)
                if (n < 0) throw EOFException("Truncated WebSocket payload")
                pos += n
            }
        }

        private fun sendPong(payload: ByteArray) {
            try {
                writeClientFrame(rawOut, 0x0A, payload, 0, payload.size)
            } catch (_: Exception) {
            }
        }
    }

    private class WebSocketBinaryOutputStream(
        private val rawOut: OutputStream
    ) : OutputStream() {
        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            synchronized(rawOut) {
                writeClientFrame(rawOut, 0x02, b, off, len)
            }
        }

        override fun flush() {
            synchronized(rawOut) {
                rawOut.flush()
            }
        }

        override fun close() {
            try {
                synchronized(rawOut) {
                    writeClientFrame(rawOut, 0x08, ByteArray(0), 0, 0)
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private val random = SecureRandom()

        private fun writeClientFrame(
            out: OutputStream,
            opcode: Int,
            data: ByteArray,
            off: Int,
            len: Int
        ) {
            val header = ByteArrayOutputStream(14)
            header.write(0x80 or (opcode and 0x0F))
            when {
                len < 126 -> header.write(0x80 or len)
                len <= 65_535 -> {
                    header.write(0x80 or 126)
                    header.write((len shr 8) and 0xFF)
                    header.write(len and 0xFF)
                }
                else -> {
                    header.write(0x80 or 127)
                    val l = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        header.write(((l ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            val mask = ByteArray(4).also { random.nextBytes(it) }
            header.write(mask)
            out.write(header.toByteArray())

            val masked = ByteArray(len)
            for (i in 0 until len) {
                masked[i] = (data[off + i].toInt() xor mask[i % 4].toInt()).toByte()
            }
            out.write(masked)
            out.flush()
        }
    }
}
