package com.mytunnel.tunnel.proxy

import com.example.model.LogLevel
import com.example.tunnel.TunnelRuntimeState
import com.mytunnel.tunnel.edge.TunneledByteStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent local HTTP proxy supporting CONNECT and plain HTTP forwarding
 * over [EdgeStreamOpener] (separate from normal SSH LocalHttpProxy).
 */
class HttpProxyEngine(
    private val bindAddress: String = "127.0.0.1",
    private val port: Int = 8080,
    private val workerThreads: Int = 8,
    private val streamOpener: EdgeStreamOpener,
    private val onBytesTransferred: (rx: Long, tx: Long) -> Unit = { rx, tx ->
        if (rx > 0L) TunnelRuntimeState.addRxBytes(rx)
        if (tx > 0L) TunnelRuntimeState.addTxBytes(tx)
    },
    private val onLog: (String, LogLevel) -> Unit = { _, _ -> }
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var pool: ExecutorService? = null
    private var acceptThread: Thread? = null

    @Volatile
    var boundPort: Int = port
        private set

    fun isRunning(): Boolean = running.get()

    fun start(): Int {
        if (running.getAndSet(true)) return boundPort
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(bindAddress, port))
        serverSocket = ss
        boundPort = ss.localPort
        pool = Executors.newFixedThreadPool(workerThreads.coerceIn(4, 32))
        onLog("Edge HTTP proxy listening on $bindAddress:$boundPort", LogLevel.INFO)

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    client.tcpNoDelay = true
                    pool?.execute { handleClient(client) }
                } catch (_: IOException) {
                    if (running.get()) break
                }
            }
        }, "edge-http-accept").apply {
            isDaemon = true
            start()
        }
        return boundPort
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        pool?.shutdownNow()
        pool = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { sock ->
                val clientIn = sock.getInputStream()
                val clientOut = sock.getOutputStream()
                val headerRaw = readHttpHeader(clientIn) ?: return
                val lines = headerRaw.split("\r\n").filter { it.isNotEmpty() }
                if (lines.isEmpty()) return

                val parts = lines[0].split(" ")
                if (parts.size < 3) {
                    sendBadGateway(clientOut)
                    return
                }
                val method = parts[0].uppercase()
                val target = parts[1]
                val version = parts[2]

                if (method == "CONNECT") {
                    val hp = parseAuthority(target)
                    if (hp == null) {
                        sendBadGateway(clientOut)
                        return
                    }
                    handleConnect(clientIn, clientOut, hp.first, hp.second)
                } else {
                    handlePlainHttp(clientIn, clientOut, method, target, version, lines.drop(1))
                }
            }
        } catch (_: Exception) {
            // Client closed or header limit exceeded
        }
    }

    private fun handleConnect(
        clientIn: InputStream,
        clientOut: OutputStream,
        host: String,
        port: Int
    ) {
        var stream: TunneledByteStream? = null
        try {
            stream = streamOpener.openTcpStream(host, port, CONNECT_TIMEOUT_MS)
            clientOut.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            clientOut.flush()
            relayBidirectional(clientIn, clientOut, stream.input, stream.output)
        } catch (_: Exception) {
            runCatching { sendBadGateway(clientOut) }
        } finally {
            runCatching { stream?.close() }
        }
    }

    private fun handlePlainHttp(
        clientIn: InputStream,
        clientOut: OutputStream,
        method: String,
        target: String,
        version: String,
        headerLines: List<String>
    ) {
        val uri = runCatching { URI(target) }.getOrNull() ?: run {
            sendBadGateway(clientOut)
            return
        }
        val host = uri.host ?: headerLines
            .firstOrNull { it.startsWith("Host:", ignoreCase = true) }
            ?.substringAfter(":")
            ?.trim()
            ?.substringBefore(":")
            ?: run {
                sendBadGateway(clientOut)
                return
            }
        val port = if (uri.port > 0) uri.port else 80
        val relativePath = buildString {
            val path = uri.rawPath.orEmpty().ifBlank { "/" }
            append(path)
            if (!uri.rawQuery.isNullOrBlank()) append("?").append(uri.rawQuery)
        }
        val rewritten = buildString {
            append("$method $relativePath $version\r\n")
            for (line in headerLines) {
                val lower = line.lowercase()
                if (lower.startsWith("proxy-connection:") ||
                    lower.startsWith("connection:") ||
                    lower.startsWith("keep-alive:")
                ) continue
                append(line).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }

        var stream: TunneledByteStream? = null
        try {
            stream = streamOpener.openTcpStream(host, port, CONNECT_TIMEOUT_MS)
            stream.output.write(rewritten.toByteArray(StandardCharsets.ISO_8859_1))
            stream.output.flush()
            relayBidirectional(clientIn, clientOut, stream.input, stream.output)
        } catch (_: Exception) {
            runCatching { sendBadGateway(clientOut) }
        } finally {
            runCatching { stream?.close() }
        }
    }

    private fun readHttpHeader(input: InputStream): String? {
        val baos = ByteArrayOutputStream(1024)
        var state = 0
        var total = 0
        while (total < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            total++
            when (b) {
                '\r'.code -> state = if (state == 2) 3 else 1
                '\n'.code -> when (state) {
                    1 -> state = 2
                    3, 2 -> return String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
                    else -> state = 2
                }
                else -> state = 0
            }
        }
        throw IOException("HTTP request headers exceeded 64 KB")
    }

    private fun parseAuthority(authority: String): Pair<String, Int>? {
        val clean = authority.trim()
        return if (clean.startsWith("[")) {
            val end = clean.indexOf(']')
            if (end <= 1) return null
            val host = clean.substring(1, end)
            val rest = clean.substring(end + 1)
            val p = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: 443 else 443
            host to p.coerceIn(1, 65535)
        } else {
            val idx = clean.lastIndexOf(':')
            if (idx > 0) {
                clean.substring(0, idx) to (clean.substring(idx + 1).toIntOrNull() ?: 443).coerceIn(1, 65535)
            } else {
                clean to 443
            }
        }
    }

    private fun sendBadGateway(out: OutputStream) {
        out.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
        out.flush()
    }

    private fun relayBidirectional(
        clientIn: InputStream,
        clientOut: OutputStream,
        remoteIn: InputStream,
        remoteOut: OutputStream
    ) {
        val txWorker = Thread({
            runCatching { copyWithCounter(clientIn, remoteOut, isTx = true) }
        }, "edge-http-tx").apply {
            isDaemon = true
            start()
        }
        try {
            copyWithCounter(remoteIn, clientOut, isTx = false)
        } catch (_: Exception) {
        } finally {
            txWorker.interrupt()
        }
    }

    private fun copyWithCounter(input: InputStream, output: OutputStream, isTx: Boolean) {
        val buf = ByteArray(16 * 1024)
        while (running.get()) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            output.flush()
            if (isTx) onBytesTransferred(0L, n.toLong()) else onBytesTransferred(n.toLong(), 0L)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_BYTES = 64 * 1024
    }
}
