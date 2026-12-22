package com.mytunnel.tunnel.edge

import android.annotation.SuppressLint
import android.os.Build
import com.example.data.ProfileRepository
import com.example.model.HostKeyWarning
import com.example.model.LogLevel
import com.example.tunnel.TunnelRuntimeState
import com.example.util.DeviceProfile
import com.example.util.PayloadUtils
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class EdgeTransportException(
    val category: EdgeErrorCategory,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

interface TunneledByteStream : Closeable {
    val input: InputStream
    val output: OutputStream
    fun isOpen(): Boolean
}

interface EdgeTunnelSession : Closeable {
    val protocolLabel: String
    fun isConnected(): Boolean
    fun openTcpStream(targetHost: String, targetPort: Int, timeoutMs: Int): TunneledByteStream
    fun verifyRemoteConnectivity(probeHost: String, probePort: Int, timeoutMs: Int): Long
    fun getServerBanner(): String? = null
}

fun interface TlsSocketFactoryProvider {
    fun getFactory(verifyCertificates: Boolean): SSLSocketFactory
}

object DefaultTlsSocketFactoryProvider : TlsSocketFactoryProvider {
    override fun getFactory(verifyCertificates: Boolean): SSLSocketFactory {
        if (verifyCertificates) {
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
        return SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }.socketFactory
    }
}

interface EdgeTransport {
    fun connect(
        config: EdgeConfig,
        credentials: EdgeAuthCredentials,
        protectSocket: (Socket) -> Boolean,
        diagnostics: EdgeDiagnosticsCollector,
        onLog: (String, LogLevel) -> Unit
    ): EdgeTunnelSession
}

object EdgeTransportFactory {
    fun create(
        mode: EdgeTransportMode,
        repository: ProfileRepository? = null,
        authenticator: EdgeAuthenticator = DocumentedEdgeAuthenticator(),
        tlsProvider: TlsSocketFactoryProvider = DefaultTlsSocketFactoryProvider
    ): EdgeTransport = when (mode) {
        EdgeTransportMode.DOCUMENTED_EDGE_SSH_WS ->
            DocumentedEdgeSshWsTransport(repository, tlsProvider)
        EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS ->
            DocumentedEdgeConnectTransport(authenticator, tlsProvider)
        EdgeTransportMode.ONESSH_PROPRIETARY_UNKNOWN ->
            UnsupportedOneSshTransport
    }
}

object UnsupportedOneSshTransport : EdgeTransport {
    override fun connect(
        config: EdgeConfig,
        credentials: EdgeAuthCredentials,
        protectSocket: (Socket) -> Boolean,
        diagnostics: EdgeDiagnosticsCollector,
        onLog: (String, LogLevel) -> Unit
    ): EdgeTunnelSession {
        val msg = EdgeErrorCategory.PROTOCOL_UNSUPPORTED.defaultMessage
        diagnostics.recordEvent("protocol", msg, isError = true)
        throw EdgeTransportException(EdgeErrorCategory.PROTOCOL_UNSUPPORTED, msg)
    }
}

internal object EdgeSocketConnector {
    fun openConfiguredSocket(
        config: EdgeConfig,
        protectSocket: (Socket) -> Boolean,
        tlsProvider: TlsSocketFactoryProvider,
        diagnostics: EdgeDiagnosticsCollector,
        onLog: (String, LogLevel) -> Unit
    ): Pair<Socket, String?> {
        val targetHost = config.edgeHost.trim()
        val dnsStart = System.nanoTime()
        val resolved: Array<InetAddress> = try {
            InetAddress.getAllByName(targetHost)
        } catch (e: UnknownHostException) {
            throw EdgeTransportException(
                EdgeErrorCategory.DNS_FAILURE,
                "DNS lookup failed for '$targetHost': ${e.message ?: "unknown host"}",
                e
            )
        }
        val dnsMs = (System.nanoTime() - dnsStart) / 1_000_000L
        val resolvedIps = resolved.mapNotNull { it.hostAddress }.distinct()
        diagnostics.update {
            it.copy(
                resolvedAddresses = resolvedIps,
                dnsDurationMs = dnsMs
            )
        }
        diagnostics.recordEvent("dns", "Resolved $targetHost -> ${resolvedIps.joinToString()} (${dnsMs}ms)")

        val rawSocket = Socket()
        protectSocket(rawSocket)
        rawSocket.tcpNoDelay = true
        rawSocket.keepAlive = true
        rawSocket.soTimeout = config.readTimeoutMs

        val tcpStart = System.nanoTime()
        try {
            val addr = resolved.firstOrNull()
                ?: throw UnknownHostException("No addresses returned for $targetHost")
            rawSocket.connect(InetSocketAddress(addr, config.edgePort), config.connectTimeoutMs)
        } catch (e: SocketTimeoutException) {
            runCatching { rawSocket.close() }
            throw EdgeTransportException(
                EdgeErrorCategory.TCP_CONNECT_TIMEOUT,
                "TCP connect timed out to $targetHost:${config.edgePort}",
                e
            )
        } catch (e: IOException) {
            runCatching { rawSocket.close() }
            throw EdgeTransportException(
                EdgeErrorCategory.SOCKET_IO_ERROR,
                "TCP connect failed to $targetHost:${config.edgePort}: ${e.message ?: "I/O error"}",
                e
            )
        }
        val tcpMs = (System.nanoTime() - tcpStart) / 1_000_000L
        diagnostics.update { it.copy(tcpConnectMs = tcpMs) }
        diagnostics.recordEvent("tcp", "Connected to $targetHost:${config.edgePort} (${tcpMs}ms)")

        val effectiveSni = config.effectiveSni()
        if (!config.useTls) {
            diagnostics.update { it.copy(tlsEnabled = false, sniUsed = "") }
            return rawSocket to null
        }

        return try {
            val factory = tlsProvider.getFactory(config.verifyTlsCertificates)
            val sslSocket = factory.createSocket(rawSocket, targetHost, config.edgePort, true) as SSLSocket
            sslSocket.tcpNoDelay = true
            sslSocket.keepAlive = true
            sslSocket.soTimeout = config.readTimeoutMs

            val params = sslSocket.sslParameters
            if (effectiveSni != null && !EdgeConfig.isIpAddressLiteral(effectiveSni)) {
                params.serverNames = listOf(SNIHostName(effectiveSni))
            }
            if (config.bypassSniHostMatching) {
                params.endpointIdentificationAlgorithm = ""
                onLog("Edge Bypass ON: SNI and HTTP Host allowed to diverge (cert chain still checked=${config.verifyTlsCertificates})", LogLevel.WARN)
            } else {
                params.endpointIdentificationAlgorithm = "HTTPS"
            }
            sslSocket.sslParameters = params

            if (!config.verifyTlsCertificates) {
                onLog("TLS certificate verification explicitly disabled by profile", LogLevel.WARN)
            }
            if (config.fakeSniEnabled && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                onLog("Fake SNI requires Android 9+ (API 28); falling back to standard SNI", LogLevel.WARN)
            }

            sslSocket.startHandshake()

            if (!config.bypassSniHostMatching && config.verifyTlsCertificates) {
                val verifyTarget = effectiveSni ?: targetHost
                val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                if (!verifier.verify(verifyTarget, sslSocket.session)) {
                    throw SSLPeerUnverifiedException(
                        "TLS hostname mismatch for '$verifyTarget' (enable Bypass to diverge SNI and Host)"
                    )
                }
            }

            val peerSubj = runCatching {
                sslSocket.session.peerPrincipal?.name.orEmpty()
            }.getOrDefault("")
            diagnostics.update {
                it.copy(
                    tlsEnabled = true,
                    tlsProtocol = sslSocket.session.protocol.orEmpty(),
                    tlsCipherSuite = sslSocket.session.cipherSuite.orEmpty(),
                    tlsPeerSubject = peerSubj,
                    tlsCertVerified = config.verifyTlsCertificates,
                    sniUsed = effectiveSni.orEmpty()
                )
            }
            diagnostics.recordEvent(
                "tls",
                "TLS ${sslSocket.session.protocol} established (SNI=${effectiveSni ?: "none"}, verified=${config.verifyTlsCertificates})"
            )
            sslSocket to effectiveSni
        } catch (e: SSLPeerUnverifiedException) {
            runCatching { rawSocket.close() }
            throw EdgeTransportException(
                EdgeErrorCategory.TLS_VERIFICATION_FAILED,
                e.message ?: "TLS peer verification failed",
                e
            )
        } catch (e: SSLException) {
            runCatching { rawSocket.close() }
            throw EdgeTransportException(
                EdgeErrorCategory.TLS_VERIFICATION_FAILED,
                "TLS handshake failed: ${e.message ?: "SSL error"}",
                e
            )
        } catch (e: Exception) {
            runCatching { rawSocket.close() }
            throw EdgeTransportException(
                EdgeErrorCategory.SOCKET_IO_ERROR,
                "Transport wrap failed: ${e.message ?: "unknown"}",
                e
            )
        }
    }

    fun readHttpResponseHeader(input: InputStream, maxBytes: Int = 16 * 1024): Pair<Int, String> {
        val baos = ByteArrayOutputStream(512)
        var state = 0
        var count = 0
        var checkedPrefix = false
        while (count < maxBytes) {
            val b = input.read()
            if (b == -1) {
                throw EdgeTransportException(
                    EdgeErrorCategory.HTTP_UPGRADE_FAILED,
                    "Edge server closed connection before sending HTTP response"
                )
            }
            baos.write(b)
            count++

            if (count == 4 && !checkedPrefix) {
                checkedPrefix = true
                val prefix = String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
                if (!prefix.startsWith("HTTP", ignoreCase = true)) {
                    throw EdgeTransportException(
                        EdgeErrorCategory.HTTP_UPGRADE_FAILED,
                        "Unexpected non-HTTP response from Edge endpoint: $prefix"
                    )
                }
            }

            when (b) {
                '\r'.code -> state = if (state == 2) 3 else 1
                '\n'.code -> when (state) {
                    1 -> state = 2
                    3, 2 -> {
                        val headerText = String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
                        val statusLine = headerText.lineSequence().firstOrNull()?.trim().orEmpty()
                        val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
                        return code to statusLine
                    }
                    else -> state = 2
                }
                else -> state = 0
            }
        }
        throw EdgeTransportException(
            EdgeErrorCategory.HTTP_UPGRADE_FAILED,
            "Edge HTTP response header exceeded $maxBytes bytes"
        )
    }
}

/**
 * Documented Edge SSH-over-HTTP/WebSocket-Upgrade transport.
 * Kept strictly separated from normal SSH ([com.example.tunnel.SshTunnelEngine]).
 */
class DocumentedEdgeSshWsTransport(
    private val repository: ProfileRepository?,
    private val tlsProvider: TlsSocketFactoryProvider = DefaultTlsSocketFactoryProvider
) : EdgeTransport {

    override fun connect(
        config: EdgeConfig,
        credentials: EdgeAuthCredentials,
        protectSocket: (Socket) -> Boolean,
        diagnostics: EdgeDiagnosticsCollector,
        onLog: (String, LogLevel) -> Unit
    ): EdgeTunnelSession {
        val bannerHolder = StringBuilder()
        val jsch = JSch()
        val logicalHost = config.effectiveHttpHost().ifBlank { config.edgeHost }
        if (repository != null) {
            jsch.hostKeyRepository = EdgeTofuHostKeyRepository(repository, logicalHost, config.edgePort, onLog)
        } else {
            jsch.hostKeyRepository = InMemoryTofuHostKeyRepository()
        }

        val proxy = EdgeUpgradeJschProxy(config, protectSocket, tlsProvider, diagnostics, onLog)
        val session = jsch.getSession(credentials.username.trim(), logicalHost, config.edgePort)
        session.setPassword(credentials.secret)
        session.setProxy(proxy)

        val preferredCiphers = buildString {
            append("aes128-gcm@openssh.com,aes256-gcm@openssh.com,")
            append("aes128-ctr,aes256-ctr,chacha20-poly1305@openssh.com,")
            val defaults = JSch.getConfig("cipher.s2c").orEmpty()
            if (defaults.isNotBlank()) append(defaults)
        }
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        session.setConfig("cipher.s2c", preferredCiphers)
        session.setConfig("cipher.c2s", preferredCiphers)
        session.setConfig("compression.s2c", "none")
        session.setConfig("compression.c2s", "none")
        session.serverAliveInterval = 20_000
        session.serverAliveCountMax = 4

        session.userInfo = object : UserInfo, UIKeyboardInteractive {
            override fun getPassphrase(): String? = null
            override fun getPassword(): String = credentials.secret
            override fun promptPassword(message: String?): Boolean = true
            override fun promptPassphrase(message: String?): Boolean = false
            override fun promptYesNo(message: String?): Boolean = true
            override fun showMessage(message: String?) {
                if (!message.isNullOrBlank()) bannerHolder.append(message)
            }

            override fun promptKeyboardInteractive(
                destination: String?,
                name: String?,
                instruction: String?,
                prompt: Array<out String>?,
                echo: BooleanArray?
            ): Array<String> {
                if (!instruction.isNullOrBlank()) bannerHolder.append(instruction)
                return Array(prompt?.size ?: 0) { credentials.secret }
            }
        }

        val authTimeout = (config.connectTimeoutMs + config.readTimeoutMs).coerceIn(10_000, 60_000)
        try {
            diagnostics.recordEvent("auth", "Authenticating SSH user '${credentials.username.trim()}' over Edge upgrade…")
            session.connect(authTimeout)
            diagnostics.update { it.copy(authOutcome = "SSH session authenticated") }
            diagnostics.recordEvent("auth", "Edge SSH session authenticated")
        } catch (e: JSchException) {
            val wrappedProxyCause = findTransportException(e)
            if (wrappedProxyCause != null) throw wrappedProxyCause
            val msg = e.message.orEmpty()
            val category = if (msg.contains("Auth fail", ignoreCase = true)) {
                EdgeErrorCategory.AUTH_FAILED
            } else {
                EdgeErrorCategory.SOCKET_IO_ERROR
            }
            diagnostics.update { it.copy(authOutcome = "Failed: ${category.name}") }
            throw EdgeTransportException(category, msg.ifBlank { category.defaultMessage }, e)
        }

        return SshEdgeTunnelSession(
            session = session,
            banner = bannerHolder.toString().ifBlank { null },
            diagnostics = diagnostics
        )
    }

    private fun findTransportException(t: Throwable?): EdgeTransportException? {
        var cur = t
        var guard = 0
        while (cur != null && guard++ < 10) {
            if (cur is EdgeTransportException) return cur
            cur = cur.cause
        }
        return null
    }

    private class EdgeUpgradeJschProxy(
        private val config: EdgeConfig,
        private val protectSocket: (Socket) -> Boolean,
        private val tlsProvider: TlsSocketFactoryProvider,
        private val diagnostics: EdgeDiagnosticsCollector,
        private val onLog: (String, LogLevel) -> Unit
    ) : Proxy {
        private var socket: Socket? = null
        private var input: InputStream? = null
        private var output: OutputStream? = null

        override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {
            val (sock, sni) = EdgeSocketConnector.openConfiguredSocket(
                config = config,
                protectSocket = protectSocket,
                tlsProvider = tlsProvider,
                diagnostics = diagnostics,
                onLog = onLog
            )
            try {
                val out = sock.getOutputStream()
                val inp = sock.getInputStream()
                val path = config.normalizedPath()
                val hostHdr = config.effectiveHttpHost()
                val template = config.customUpgradePayload.trim().ifBlank {
                    if (config.fakeSniEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        "GET $path HTTP/1.1[crlf][split]Host: $hostHdr[crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]"
                    } else {
                        "GET $path HTTP/1.1[crlf]Host: $hostHdr[crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]"
                    }
                }
                val parts = PayloadUtils.resolvePayloadParts(
                    rawPayload = template,
                    sshHost = hostHdr,
                    sshPort = config.edgePort,
                    edgeHost = hostHdr,
                    sni = sni.orEmpty(),
                    path = path
                )
                for ((idx, part) in parts.withIndex()) {
                    out.write(part.toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()
                    if (idx < parts.lastIndex) Thread.sleep(150L)
                }

                val (code, statusLine) = EdgeSocketConnector.readHttpResponseHeader(inp)
                diagnostics.update {
                    it.copy(httpUpgradeStatusCode = code, httpUpgradeStatusLine = statusLine)
                }
                diagnostics.recordEvent("upgrade", "Edge HTTP response: $statusLine")

                if (code == 401 || code == 403 || code == 407) {
                    throw EdgeTransportException(
                        EdgeErrorCategory.AUTH_FAILED,
                        "Edge proxy rejected credentials ($statusLine)"
                    )
                }
                if (code != 101 && code != 200) {
                    throw EdgeTransportException(
                        EdgeErrorCategory.HTTP_UPGRADE_FAILED,
                        "Edge upgrade rejected with HTTP $statusLine"
                    )
                }

                sock.soTimeout = 0
                socket = sock
                input = inp
                output = out
            } catch (e: EdgeTransportException) {
                runCatching { sock.close() }
                throw e
            } catch (e: Exception) {
                runCatching { sock.close() }
                throw EdgeTransportException(
                    EdgeErrorCategory.SOCKET_IO_ERROR,
                    e.message ?: "Edge upgrade I/O failure",
                    e
                )
            }
        }

        override fun getInputStream(): InputStream? = input
        override fun getOutputStream(): OutputStream? = output
        override fun getSocket(): Socket? = socket

        override fun close() {
            runCatching { socket?.close() }
            socket = null
            input = null
            output = null
        }
    }

    private class SshEdgeTunnelSession(
        private val session: Session,
        private val banner: String?,
        private val diagnostics: EdgeDiagnosticsCollector
    ) : EdgeTunnelSession {
        override val protocolLabel: String = "Documented Edge SSH-WS"

        override fun isConnected(): Boolean = session.isConnected

        override fun getServerBanner(): String? = banner

        override fun openTcpStream(targetHost: String, targetPort: Int, timeoutMs: Int): TunneledByteStream {
            if (!session.isConnected) {
                throw EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, "Edge SSH session is closed")
            }
            val ch = (session.openChannel("direct-tcpip") as ChannelDirectTCPIP).apply {
                setHost(targetHost)
                setPort(targetPort)
            }
            val inp = ch.inputStream
            val out = ch.outputStream
            ch.connect(timeoutMs.coerceIn(1_000, 30_000))
            return object : TunneledByteStream {
                override val input: InputStream = inp
                override val output: OutputStream = out
                override fun isOpen(): Boolean = ch.isConnected && !ch.isClosed && session.isConnected
                override fun close() {
                    runCatching { ch.disconnect() }
                }
            }
        }

        override fun verifyRemoteConnectivity(probeHost: String, probePort: Int, timeoutMs: Int): Long {
            val start = System.nanoTime()
            if (!session.isConnected) {
                throw EdgeTransportException(
                    EdgeErrorCategory.CONNECTIVITY_VERIFICATION_FAILED,
                    "SSH session disconnected before probe"
                )
            }
            val stream = try {
                openTcpStream(probeHost, probePort, timeoutMs)
            } catch (e: Exception) {
                throw EdgeTransportException(
                    EdgeErrorCategory.CONNECTIVITY_VERIFICATION_FAILED,
                    "Remote Edge tunnel failed to reach $probeHost:$probePort: ${e.message ?: "channel error"}",
                    e
                )
            }
            return try {
                val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                diagnostics.update {
                    it.copy(
                        connectivityProbeTarget = "$probeHost:$probePort",
                        connectivityProbeLatencyMs = ms,
                        connectivityVerified = true
                    )
                }
                diagnostics.recordEvent("probe", "Verified remote forwarding to $probeHost:$probePort (${ms}ms)")
                ms
            } finally {
                stream.close()
            }
        }

        override fun close() {
            runCatching { session.disconnect() }
        }
    }

    private class EdgeTofuHostKeyRepository(
        private val repository: ProfileRepository,
        private val targetHost: String,
        private val targetPort: Int,
        private val onLog: (String, LogLevel) -> Unit
    ) : HostKeyRepository {
        private val jschRef = JSch()

        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.NOT_INCLUDED
            val fp = runCatching { HostKey(host ?: targetHost, key).getFingerPrint(jschRef) }
                .getOrElse { return HostKeyRepository.OK }
            val saved = repository.getKnownHostKey(targetHost, targetPort)
            return when {
                saved == null -> {
                    repository.saveKnownHostKey(targetHost, targetPort, fp)
                    onLog("Saved Edge SSH host key fingerprint: $fp", LogLevel.INFO)
                    HostKeyRepository.OK
                }
                saved == fp -> HostKeyRepository.OK
                else -> {
                    onLog("WARNING: Edge SSH host key changed for $targetHost:$targetPort!", LogLevel.WARN)
                    TunnelRuntimeState.setHostKeyWarning(HostKeyWarning(targetHost, targetPort, saved, fp))
                    HostKeyRepository.OK
                }
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {
            if (hostkey != null) {
                repository.saveKnownHostKey(targetHost, targetPort, hostkey.getFingerPrint(jschRef))
            }
        }

        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "mytunnel-edge-tofu"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private class InMemoryTofuHostKeyRepository : HostKeyRepository {
        private var savedFp: String? = null
        private val jschRef = JSch()
        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.NOT_INCLUDED
            val fp = runCatching { HostKey(host ?: "", key).getFingerPrint(jschRef) }.getOrNull() ?: return HostKeyRepository.OK
            if (savedFp == null) {
                savedFp = fp
                return HostKeyRepository.OK
            }
            return if (savedFp == fp) HostKeyRepository.OK else HostKeyRepository.CHANGED
        }
        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "memory-tofu"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }
}

/**
 * Independent documented HTTP/TLS Edge-CONNECT tunnel transport (no SSH dependency required).
 * Compatible with the companion server in `/edge-server/server.js`.
 */
class DocumentedEdgeConnectTransport(
    private val authenticator: EdgeAuthenticator = DocumentedEdgeAuthenticator(),
    private val tlsProvider: TlsSocketFactoryProvider = DefaultTlsSocketFactoryProvider
) : EdgeTransport {

    override fun connect(
        config: EdgeConfig,
        credentials: EdgeAuthCredentials,
        protectSocket: (Socket) -> Boolean,
        diagnostics: EdgeDiagnosticsCollector,
        onLog: (String, LogLevel) -> Unit
    ): EdgeTunnelSession {
        val (probeSock, _) = EdgeSocketConnector.openConfiguredSocket(
            config = config,
            protectSocket = protectSocket,
            tlsProvider = tlsProvider,
            diagnostics = diagnostics,
            onLog = onLog
        )
        var serverBanner: String? = null
        try {
            val path = config.normalizedPath().let {
                if (it == "/") "/edge/health" else it
            }
            val authHeaders = authenticator.buildHttpAuthHeaders(credentials)
            val req = buildString {
                append("GET $path HTTP/1.1\r\n")
                append("Host: ${config.effectiveHttpHost()}\r\n")
                authHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
                append("Connection: close\r\n\r\n")
            }
            probeSock.getOutputStream().apply {
                write(req.toByteArray(StandardCharsets.ISO_8859_1))
                flush()
            }
            val (code, statusLine) = EdgeSocketConnector.readHttpResponseHeader(probeSock.getInputStream())
            diagnostics.update {
                it.copy(httpUpgradeStatusCode = code, httpUpgradeStatusLine = statusLine)
            }
            diagnostics.recordEvent("handshake", "Edge health handshake: $statusLine")
            if (code == 401 || code == 403 || code == 407) {
                diagnostics.update { it.copy(authOutcome = "Rejected ($statusLine)") }
                throw EdgeTransportException(
                    EdgeErrorCategory.AUTH_FAILED,
                    "Edge server rejected credentials ($statusLine)"
                )
            }
            if (code !in 200..299 && code != 101) {
                throw EdgeTransportException(
                    EdgeErrorCategory.HTTP_UPGRADE_FAILED,
                    "Edge endpoint returned unexpected HTTP $statusLine"
                )
            }
            val body = runCatching {
                probeSock.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
            }.getOrDefault("")
            if (body.isNotBlank()) {
                runCatching {
                    val obj = JSONObject(body)
                    serverBanner = obj.optString("banner", "").ifBlank { null }
                }
            }
            diagnostics.update { it.copy(authOutcome = "Authenticated ($statusLine)") }
        } finally {
            runCatching { probeSock.close() }
        }

        return ConnectEdgeTunnelSession(
            config = config,
            credentials = credentials,
            authenticator = authenticator,
            protectSocket = protectSocket,
            tlsProvider = tlsProvider,
            diagnostics = diagnostics,
            serverBanner = serverBanner,
            onLog = onLog
        )
    }

    private class ConnectEdgeTunnelSession(
        private val config: EdgeConfig,
        private val credentials: EdgeAuthCredentials,
        private val authenticator: EdgeAuthenticator,
        private val protectSocket: (Socket) -> Boolean,
        private val tlsProvider: TlsSocketFactoryProvider,
        private val diagnostics: EdgeDiagnosticsCollector,
        private val serverBanner: String?,
        private val onLog: (String, LogLevel) -> Unit
    ) : EdgeTunnelSession {
        private val openFlag = AtomicBoolean(true)
        private val activeSockets = java.util.Collections.synchronizedSet(mutableSetOf<Socket>())

        override val protocolLabel: String = "Documented Edge HTTP/CONNECT Tunnel"

        override fun isConnected(): Boolean = openFlag.get()

        override fun getServerBanner(): String? = serverBanner

        override fun openTcpStream(targetHost: String, targetPort: Int, timeoutMs: Int): TunneledByteStream {
            if (!openFlag.get()) {
                throw EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, "Edge session closed")
            }
            val (sock, _) = EdgeSocketConnector.openConfiguredSocket(
                config = config.copy(connectTimeoutMs = timeoutMs, readTimeoutMs = timeoutMs),
                protectSocket = protectSocket,
                tlsProvider = tlsProvider,
                diagnostics = diagnostics,
                onLog = onLog
            )
            try {
                val authHeaders = authenticator.buildHttpAuthHeaders(credentials)
                val connectReq = buildString {
                    append("CONNECT $targetHost:$targetPort HTTP/1.1\r\n")
                    append("Host: ${config.effectiveHttpHost()}\r\n")
                    append("X-Edge-Target: $targetHost:$targetPort\r\n")
                    authHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("\r\n")
                }
                val out = sock.getOutputStream()
                val inp = sock.getInputStream()
                out.write(connectReq.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()

                val (code, statusLine) = EdgeSocketConnector.readHttpResponseHeader(inp)
                if (code == 401 || code == 403 || code == 407) {
                    throw EdgeTransportException(EdgeErrorCategory.AUTH_FAILED, "Stream auth failed: $statusLine")
                }
                if (code !in 200..299) {
                    throw EdgeTransportException(
                        EdgeErrorCategory.CONNECTIVITY_VERIFICATION_FAILED,
                        "Edge CONNECT $targetHost:$targetPort failed: $statusLine"
                    )
                }
                sock.soTimeout = 0
                activeSockets.add(sock)
                return object : TunneledByteStream {
                    override val input: InputStream = inp
                    override val output: OutputStream = out
                    override fun isOpen(): Boolean = openFlag.get() && !sock.isClosed
                    override fun close() {
                        activeSockets.remove(sock)
                        runCatching { sock.close() }
                    }
                }
            } catch (e: Exception) {
                runCatching { sock.close() }
                if (e is EdgeTransportException) throw e
                throw EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, e.message ?: "CONNECT error", e)
            }
        }

        override fun verifyRemoteConnectivity(probeHost: String, probePort: Int, timeoutMs: Int): Long {
            val start = System.nanoTime()
            val stream = openTcpStream(probeHost, probePort, timeoutMs)
            return try {
                val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                diagnostics.update {
                    it.copy(
                        connectivityProbeTarget = "$probeHost:$probePort",
                        connectivityProbeLatencyMs = ms,
                        connectivityVerified = true
                    )
                }
                diagnostics.recordEvent("probe", "Verified remote CONNECT stream to $probeHost:$probePort (${ms}ms)")
                ms
            } finally {
                stream.close()
            }
        }

        override fun close() {
            if (!openFlag.getAndSet(false)) return
            val copy = synchronized(activeSockets) { activeSockets.toList() }
            copy.forEach { runCatching { it.close() } }
            activeSockets.clear()
        }
    }
}
