package com.example.tunnel

import com.example.model.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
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
 * Local HTTP proxy forwarding each request through an SSH direct-tcpip channel.
 * - CONNECT: replies "200 Connection established" or "502 Bad Gateway".
 * - Plain http:// requests: rewrites to relative path, strips Proxy-Connection,
 *   Connection, Keep-Alive headers, and appends "Connection: close".
 * - Caps request header length at 64 KB.
 */
class LocalHttpProxy(
    private val bindAddress: String,
    private val port: Int,
    private val workerThreads: Int,
    private val sessionProvider: () -> Session?,
    private val onLog: (String, LogLevel) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var pool: ExecutorService? = null
    private var acceptThread: Thread? = null

    fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(bindAddress, port))
        serverSocket = ss
        pool = Executors.newFixedThreadPool(workerThreads.coerceIn(4, 32))
        onLog("HTTP proxy listening on $bindAddress:$port", LogLevel.INFO)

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
        }, "http-proxy-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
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

                val requestLineParts = lines[0].split(" ")
                if (requestLineParts.size < 3) {
                    sendBadGateway(clientOut)
                    return
                }
                val method = requestLineParts[0].uppercase()
                val target = requestLineParts[1]
                val version = requestLineParts[2]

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

    private fun handleConnect(clientIn: InputStream, clientOut: OutputStream, host: String, port: Int) {
        val session = sessionProvider()
        if (session == null || !session.isConnected) {
            sendBadGateway(clientOut)
            return
        }
        var channel: ChannelDirectTCPIP? = null
        try {
            channel = (session.openChannel("direct-tcpip") as ChannelDirectTCPIP).apply {
                setHost(host)
                setPort(port)
            }
            val remoteIn = channel.inputStream
            val remoteOut = channel.outputStream
            channel.connect(15_000)
            clientOut.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            clientOut.flush()
            relayBidirectional(clientIn, clientOut, remoteIn, remoteOut)
        } catch (_: Exception) {
            try {
                sendBadGateway(clientOut)
            } catch (_: Exception) {
            }
        } finally {
            try {
                channel?.disconnect()
            } catch (_: Exception) {
            }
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
        val session = sessionProvider()
        if (session == null || !session.isConnected) {
            sendBadGateway(clientOut)
            return
        }
        val uri = try {
            URI(target)
        } catch (_: Exception) {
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
                ) {
                    continue
                }
                append(line).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }

        var channel: ChannelDirectTCPIP? = null
        try {
            channel = (session.openChannel("direct-tcpip") as ChannelDirectTCPIP).apply {
                setHost(host)
                setPort(port)
            }
            val remoteIn = channel.inputStream
            val remoteOut = channel.outputStream
            channel.connect(15_000)
            remoteOut.write(rewritten.toByteArray(StandardCharsets.ISO_8859_1))
            remoteOut.flush()
            relayBidirectional(clientIn, clientOut, remoteIn, remoteOut)
        } catch (_: Exception) {
            try {
                sendBadGateway(clientOut)
            } catch (_: Exception) {
            }
        } finally {
            try {
                channel?.disconnect()
            } catch (_: Exception) {
            }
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
                    3 -> return String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
                    2 -> return String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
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
            val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: 443 else 443
            host to port.coerceIn(1, 65535)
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
            try {
                copyWithCounter(clientIn, remoteOut, isTx = true)
            } catch (_: Exception) {
            }
        }, "http-proxy-tx").apply {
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
            if (isTx) TunnelRuntimeState.addTxBytes(n.toLong())
            else TunnelRuntimeState.addRxBytes(n.toLong())
        }
    }

    companion object {
        private const val MAX_HEADER_BYTES = 64 * 1024
    }
}
