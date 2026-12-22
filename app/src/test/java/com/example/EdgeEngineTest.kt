package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mytunnel.tunnel.edge.DocumentedEdgeAuthenticator
import com.mytunnel.tunnel.edge.EdgeAuthCredentials
import com.mytunnel.tunnel.edge.EdgeAuthType
import com.mytunnel.tunnel.edge.EdgeConfig
import com.mytunnel.tunnel.edge.EdgeConfigCodec
import com.mytunnel.tunnel.edge.EdgeConfigValidationResult
import com.mytunnel.tunnel.edge.EdgeConfigValidator
import com.mytunnel.tunnel.edge.EdgeConnectionState
import com.mytunnel.tunnel.edge.EdgeCredentialStore
import com.mytunnel.tunnel.edge.EdgeEngine
import com.mytunnel.tunnel.edge.EdgeErrorCategory
import com.mytunnel.tunnel.edge.EdgeTransportMode
import com.mytunnel.tunnel.proxy.HttpProxyEngine
import com.mytunnel.tunnel.proxy.Socks5Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EdgeEngineTest {

    @Test
    fun `edge config validation enforces expiry, valid endpoints, and blocks OneSSH proprietary bypass`() {
        val valid = EdgeConfig(
            name = "My Edge",
            edgeHost = "edge.example.com",
            edgePort = 443,
            httpHostHeader = "backend.example.com",
            sni = "safe-sni.example.com",
            transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS
        )
        assertTrue(EdgeConfigValidator.validate(valid) is EdgeConfigValidationResult.Valid)

        val expired = valid.copy(expiresAtMillis = System.currentTimeMillis() - 10_000L)
        val expRes = EdgeConfigValidator.validate(expired) as EdgeConfigValidationResult.Invalid
        assertEquals(EdgeErrorCategory.CONFIG_EXPIRED, expRes.category)

        val oneSsh = valid.copy(transportMode = EdgeTransportMode.ONESSH_PROPRIETARY_UNKNOWN)
        val protoRes = EdgeConfigValidator.validate(oneSsh) as EdgeConfigValidationResult.Invalid
        assertEquals(EdgeErrorCategory.PROTOCOL_UNSUPPORTED, protoRes.category)

        val hwidMarker = valid.copy(customUpgradePayload = "GET / HTTP/1.1\r\nX-OneSSH-Device: fake\r\n\r\n")
        val markerRes = EdgeConfigValidator.validate(hwidMarker) as EdgeConfigValidationResult.Invalid
        assertEquals(EdgeErrorCategory.PROTOCOL_UNSUPPORTED, markerRes.category)
    }

    @Test
    fun `edge config codec roundtrips JSON and credential store encrypts secrets`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cfg = EdgeConfig(
            id = "edge-cfg-1",
            name = "CDN Edge",
            description = "Documented edge test",
            edgeHost = "cdn.example.com",
            edgePort = 443,
            useTls = true,
            sni = "decoy.example.com",
            httpHostHeader = "real.origin.example.com",
            upgradePath = "/ws-edge",
            bypassSniHostMatching = true,
            fakeSniEnabled = false,
            transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
            authType = EdgeAuthType.BEARER_TOKEN,
            username = "alice",
            credentialRefId = "edge-cfg-1"
        )
        val encoded = EdgeConfigCodec.encode(cfg).toString()
        assertFalse(encoded.contains("super-secret-edge-token"))
        val decoded = EdgeConfigCodec.decode(encoded)
        assertEquals(cfg.edgeHost, decoded.edgeHost)
        assertEquals(cfg.sni, decoded.sni)
        assertEquals(cfg.httpHostHeader, decoded.httpHostHeader)
        assertEquals(cfg.bypassSniHostMatching, decoded.bypassSniHostMatching)
        assertEquals(cfg.transportMode, decoded.transportMode)

        val store = EdgeCredentialStore(context)
        val creds = EdgeAuthCredentials(
            username = "alice",
            secret = "super-secret-edge-token",
            authType = EdgeAuthType.BEARER_TOKEN
        )
        store.saveCredentials("edge-cfg-1", creds)
        val loaded = store.loadCredentials("edge-cfg-1")
        assertNotNull(loaded)
        assertEquals(creds, loaded)
        assertFalse(loaded.toString().contains("super-secret-edge-token"))
        store.deleteCredentials("edge-cfg-1")
    }

    @Test
    fun `documented edge engine verifies tunnel, passes SOCKS5 and HTTP proxy traffic, tracks stats, and stops cleanly`() {
        val secretToken = "edge-loopback-secret-42"
        val echoServer = EchoLoopbackServer().also { it.start() }
        val edgeServer = DocumentedEdgeLoopbackServer(
            expectedToken = secretToken,
            allowConnect = true
        ).also { it.start() }

        val engine = EdgeEngine(authenticator = DocumentedEdgeAuthenticator())
        var socks: Socks5Engine? = null
        var httpProxy: HttpProxyEngine? = null

        try {
            val cfg = EdgeConfig(
                id = "edge-loopback",
                name = "Loopback Edge",
                edgeHost = "127.0.0.1",
                edgePort = edgeServer.port,
                useTls = false,
                httpHostHeader = "origin.internal.test",
                upgradePath = "/edge/health",
                transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
                authType = EdgeAuthType.BEARER_TOKEN,
                probeHost = "127.0.0.1",
                probePort = echoServer.port,
                verifyRemoteConnectivity = true,
                connectTimeoutMs = 3_000,
                readTimeoutMs = 5_000
            )
            val creds = EdgeAuthCredentials(
                username = "tester",
                secret = secretToken,
                authType = EdgeAuthType.BEARER_TOKEN
            )

            val res = engine.connectOnceBlocking(cfg, creds)
            assertTrue("Expected EdgeEngine connectOnceBlocking to succeed: ${res.exceptionOrNull()}", res.isSuccess)
            assertTrue(engine.isConnected())
            assertEquals(EdgeConnectionState.CONNECTED, engine.status.value.state)
            assertTrue(engine.status.value.verifiedConnected)

            // Start Socks5Engine & HttpProxyEngine backed by EdgeEngine
            socks = Socks5Engine(
                bindAddress = "127.0.0.1",
                port = 0,
                workerThreads = 4,
                streamOpener = { host, port, timeout -> engine.openTcpStream(host, port, timeout) }
            ).also { it.start() }

            httpProxy = HttpProxyEngine(
                bindAddress = "127.0.0.1",
                port = 0,
                workerThreads = 4,
                streamOpener = { host, port, timeout -> engine.openTcpStream(host, port, timeout) }
            ).also { it.start() }

            // 1. Send traffic through SOCKS5 -> EdgeEngine -> EdgeServer -> EchoServer
            val socksReply = sendViaSocks5(socks.boundPort, "127.0.0.1", echoServer.port, "hello-socks5")
            assertEquals("ECHO:hello-socks5", socksReply)

            // 2. Send traffic through HTTP CONNECT -> EdgeEngine -> EdgeServer -> EchoServer
            val httpReply = sendViaHttpConnect(httpProxy.boundPort, "127.0.0.1", echoServer.port, "hello-http")
            assertEquals("ECHO:hello-http", httpReply)

            // 3. Verify real traffic stats were recorded & diagnostics redacted secret token
            val stats = engine.currentStats()
            assertTrue("Expected non-zero TX bytes, got ${stats.txBytes}", stats.txBytes > 0L)
            assertTrue("Expected non-zero RX bytes, got ${stats.rxBytes}", stats.rxBytes > 0L)
            assertTrue("Expected at least 2 proxy streams, got ${stats.totalStreamsOpened}", stats.totalStreamsOpened >= 2L) // socks + http

            val report = engine.diagnostics.value.toRedactedReportText()
            assertTrue(report.contains("verified=true"))
            assertFalse("Secret token must never appear in diagnostics", report.contains(secretToken))
        } finally {
            socks?.stop()
            httpProxy?.stop()
            engine.stop("Test complete")
            edgeServer.close()
            echoServer.close()
        }

        assertFalse(engine.isConnected())
        assertEquals(EdgeConnectionState.DISCONNECTED, engine.status.value.state)
    }

    @Test
    fun `edge engine reports accurate failures and never reports CONNECTED on auth, probe, or unreachable errors`() {
        // 1. Auth failure (401)
        val authSecret = "wrong-token-abc123"
        val edgeAuthFailServer = DocumentedEdgeLoopbackServer(
            expectedToken = "actual-expected-token",
            allowConnect = true
        ).also { it.start() }
        try {
            val engine = EdgeEngine()
            val cfg = EdgeConfig(
                edgeHost = "127.0.0.1",
                edgePort = edgeAuthFailServer.port,
                useTls = false,
                transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
                authType = EdgeAuthType.BEARER_TOKEN,
                probeHost = "127.0.0.1",
                probePort = edgeAuthFailServer.port
            )
            val res = engine.connectOnceBlocking(cfg, EdgeAuthCredentials("u", authSecret, EdgeAuthType.BEARER_TOKEN))
            assertTrue(res.isFailure)
            assertFalse(engine.isConnected())
            assertEquals(EdgeConnectionState.ERROR, engine.status.value.state)
            assertEquals(EdgeErrorCategory.AUTH_FAILED, engine.status.value.errorCategory)
            assertFalse(engine.diagnostics.value.toRedactedReportText().contains(authSecret))
        } finally {
            edgeAuthFailServer.close()
        }

        // 2. Connectivity probe failure even though /edge/health returns 200 OK
        val edgeProbeFailServer = DocumentedEdgeLoopbackServer(
            expectedToken = "ok-token",
            allowConnect = false
        ).also { it.start() }
        try {
            val engine = EdgeEngine()
            val cfg = EdgeConfig(
                edgeHost = "127.0.0.1",
                edgePort = edgeProbeFailServer.port,
                useTls = false,
                transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
                authType = EdgeAuthType.BEARER_TOKEN,
                probeHost = "127.0.0.1",
                probePort = 9,
                verifyRemoteConnectivity = true
            )
            val res = engine.connectOnceBlocking(cfg, EdgeAuthCredentials("u", "ok-token", EdgeAuthType.BEARER_TOKEN))
            assertTrue(res.isFailure)
            assertFalse("Must never report connected if remote probe fails", engine.isConnected())
            assertEquals(EdgeConnectionState.ERROR, engine.status.value.state)
            assertEquals(EdgeErrorCategory.CONNECTIVITY_VERIFICATION_FAILED, engine.status.value.errorCategory)
        } finally {
            edgeProbeFailServer.close()
        }

        // 3. Connection refused / unreachable port
        val deadPort = ServerSocket(0).use { it.localPort }
        val engine3 = EdgeEngine()
        val res3 = engine3.connectOnceBlocking(
            EdgeConfig(
                edgeHost = "127.0.0.1",
                edgePort = deadPort,
                useTls = false,
                transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
                authType = EdgeAuthType.NONE
            ),
            EdgeAuthCredentials(authType = EdgeAuthType.NONE)
        )
        assertTrue(res3.isFailure)
        assertFalse(engine3.isConnected())
        assertEquals(EdgeErrorCategory.SOCKET_IO_ERROR, engine3.status.value.errorCategory)

        // 4. Plain TCP port masquerading as TLS fails strict TLS handshake (never silently bypassed)
        val plainSock = ServerSocket(0)
        val fakeTlsThread = Thread {
            runCatching {
                plainSock.accept().use { s ->
                    s.getOutputStream().write("NOT-TLS\r\n".toByteArray())
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            val tlsEngine = EdgeEngine()
            val tlsFail = tlsEngine.connectOnceBlocking(
                EdgeConfig(
                    edgeHost = "127.0.0.1",
                    edgePort = plainSock.localPort,
                    useTls = true,
                    verifyTlsCertificates = true,
                    transportMode = EdgeTransportMode.DOCUMENTED_EDGE_CONNECT_WS,
                    authType = EdgeAuthType.NONE,
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 2_000
                ),
                EdgeAuthCredentials(authType = EdgeAuthType.NONE)
            )
            assertTrue(tlsFail.isFailure)
            assertFalse(tlsEngine.isConnected())
            assertEquals(EdgeErrorCategory.TLS_VERIFICATION_FAILED, tlsEngine.status.value.errorCategory)
        } finally {
            runCatching { plainSock.close() }
            fakeTlsThread.interrupt()
        }
    }

    private fun sendViaSocks5(socksPort: Int, targetHost: String, targetPort: Int, message: String): String {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", socksPort), 3_000)
            s.soTimeout = 3_000
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            // Greeting: ver 5, 1 method (no-auth)
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val m = ByteArray(2)
            inp.readNBytesCompat(m)
            assertEquals(0x05, m[0].toInt() and 0xFF)
            assertEquals(0x00, m[1].toInt() and 0xFF)

            // CONNECT domain
            val hostBytes = targetHost.toByteArray(StandardCharsets.US_ASCII)
            val req = ByteArray(7 + hostBytes.size)
            req[0] = 0x05
            req[1] = 0x01
            req[2] = 0x00
            req[3] = 0x03
            req[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
            req[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
            req[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
            out.write(req)
            out.flush()

            val rep = ByteArray(10)
            inp.readNBytesCompat(rep)
            assertEquals("SOCKS5 CONNECT failed", 0x00, rep[1].toInt() and 0xFF)

            out.write("$message\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            val br = BufferedReader(InputStreamReader(inp, StandardCharsets.UTF_8))
            return br.readLine()
        }
    }

    private fun sendViaHttpConnect(httpPort: Int, targetHost: String, targetPort: Int, message: String): String {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", httpPort), 3_000)
            s.soTimeout = 3_000
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write("CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $targetHost:$targetPort\r\n\r\n".toByteArray())
            out.flush()
            val br = BufferedReader(InputStreamReader(inp, StandardCharsets.UTF_8))
            val status = br.readLine()
            assertTrue("Expected 200 Connection established, got $status", status.startsWith("HTTP/1.1 200"))
            while (br.readLine()?.isNotEmpty() == true) {
                // drain remaining header lines
            }
            out.write("$message\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            return br.readLine()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = read(buf, off, buf.size - off)
            if (n < 0) error("Unexpected EOF")
            off += n
        }
    }

    private class EchoLoopbackServer : AutoCloseable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0)
        private val pool = Executors.newCachedThreadPool()
        val port: Int = server.localPort

        fun start() {
            Thread({
                while (running.get()) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    pool.execute {
                        client.use { sock ->
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                            val out = sock.getOutputStream()
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                out.write("ECHO:$line\n".toByteArray(StandardCharsets.UTF_8))
                                out.flush()
                            }
                        }
                    }
                }
            }, "echo-loopback").apply { isDaemon = true; start() }
        }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            pool.shutdownNow()
        }
    }

    private class DocumentedEdgeLoopbackServer(
        private val expectedToken: String,
        private val allowConnect: Boolean
    ) : AutoCloseable {
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0)
        private val pool = Executors.newCachedThreadPool()
        val port: Int = server.localPort

        fun start() {
            Thread({
                while (running.get()) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    pool.execute { handle(client) }
                }
            }, "edge-loopback").apply { isDaemon = true; start() }
        }

        private fun handle(client: Socket) {
            try {
                val inp = client.getInputStream()
                val out = client.getOutputStream()
                val lines = mutableListOf<String>()
                val sb = StringBuilder()
                while (true) {
                    val b = inp.read()
                    if (b == -1) return
                    sb.append(b.toChar())
                    if (sb.endsWith("\r\n")) {
                        val line = sb.substring(0, sb.length - 2)
                        sb.clear()
                        if (line.isEmpty()) break
                        lines.add(line)
                    }
                }
                if (lines.isEmpty()) return
                val reqParts = lines[0].split(" ")
                val method = reqParts[0].uppercase()
                val target = reqParts.getOrNull(1).orEmpty()
                val auth = lines.firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }
                    ?.substringAfter(":")?.trim().orEmpty()
                if (auth != "Bearer $expectedToken") {
                    out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    client.close()
                    return
                }

                if (method == "GET" && target.startsWith("/edge/health")) {
                    val body = """{"status":"ok","protocol":"mytunnel-edge-connect-v1","banner":"Edge Loopback"}"""
                        .toByteArray(StandardCharsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray(StandardCharsets.ISO_8859_1)
                    out.write(hdr)
                    out.write(body)
                    out.flush()
                    client.close()
                    return
                }

                if (method == "CONNECT") {
                    if (!allowConnect) {
                        out.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        client.close()
                        return
                    }
                    val idx = target.lastIndexOf(':')
                    val tHost = target.substring(0, idx)
                    val tPort = target.substring(idx + 1).toInt()
                    val upstream = Socket()
                    upstream.connect(InetSocketAddress(tHost, tPort), 2_000)
                    out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    out.flush()

                    val upThread = Thread {
                        runCatching { inp.copyTo(upstream.getOutputStream()) }
                        runCatching { upstream.close() }
                    }.apply { isDaemon = true; start() }
                    runCatching { upstream.getInputStream().copyTo(out) }
                    upThread.interrupt()
                    runCatching { upstream.close() }
                    runCatching { client.close() }
                }
            } catch (_: Exception) {
                runCatching { client.close() }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            pool.shutdownNow()
        }
    }
}
