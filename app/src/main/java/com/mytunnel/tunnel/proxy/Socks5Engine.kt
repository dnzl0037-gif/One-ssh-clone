package com.mytunnel.tunnel.proxy

import com.example.model.LogLevel
import com.example.tunnel.TunnelRuntimeState
import com.mytunnel.tunnel.edge.TunneledByteStream
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

fun interface EdgeStreamOpener {
    fun openTcpStream(host: String, port: Int, timeoutMs: Int): TunneledByteStream
}

/**
 * Independent local SOCKS5 proxy forwarding each TCP CONNECT stream through
 * the provided [EdgeStreamOpener] (e.g. [com.mytunnel.tunnel.edge.EdgeEngine]).
 */
class Socks5Engine(
    private val bindAddress: String = "127.0.0.1",
    private val port: Int = 1080,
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
        onLog("Edge SOCKS5 proxy listening on $bindAddress:$boundPort", LogLevel.INFO)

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
        }, "edge-socks5-accept").apply {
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
                val dis = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val out = sock.getOutputStream()

                val ver = dis.readUnsignedByte()
                if (ver != 0x05) return
                val nMethods = dis.readUnsignedByte()
                val methods = ByteArray(nMethods)
                dis.readFully(methods)
                if (!methods.any { it.toInt() == 0x00 }) {
                    out.write(byteArrayOf(0x05, 0xFF.toByte()))
                    out.flush()
                    return
                }
                out.write(byteArrayOf(0x05, 0x00))
                out.flush()

                val rVer = dis.readUnsignedByte()
                if (rVer != 0x05) return
                val cmd = dis.readUnsignedByte()
                dis.readUnsignedByte() // RSV
                val target = readSocksAddress(dis) ?: run {
                    sendReply(out, 0x08)
                    return
                }

                when (cmd) {
                    CMD_CONNECT -> handleConnect(dis, out, target.host, target.port)
                    else -> sendReply(out, 0x07)
                }
            }
        } catch (_: Exception) {
            // Client closed or tunnel disconnected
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
            sendReply(clientOut, 0x00)
            relayBidirectional(clientIn, clientOut, stream.input, stream.output)
        } catch (_: Exception) {
            runCatching { sendReply(clientOut, 0x05) }
        } finally {
            runCatching { stream?.close() }
        }
    }

    private data class SocksTarget(val host: String, val port: Int)

    private fun readSocksAddress(dis: DataInputStream): SocksTarget? {
        val atyp = dis.readUnsignedByte()
        return when (atyp) {
            0x01 -> {
                val b = ByteArray(4)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(InetAddress.getByAddress(b).hostAddress.orEmpty(), port)
            }
            0x03 -> {
                val len = dis.readUnsignedByte()
                val b = ByteArray(len)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(String(b, StandardCharsets.US_ASCII), port)
            }
            0x04 -> {
                val b = ByteArray(16)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(InetAddress.getByAddress(b).hostAddress.orEmpty(), port)
            }
            else -> null
        }
    }

    private fun sendReply(out: OutputStream, rep: Int) {
        out.write(byteArrayOf(0x05, rep.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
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
        }, "edge-socks5-tx").apply {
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
        private const val CMD_CONNECT = 0x01
        private const val CONNECT_TIMEOUT_MS = 15_000
    }
}
