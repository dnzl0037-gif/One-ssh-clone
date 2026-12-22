package com.example.tunnel

import com.example.model.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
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

/**
 * Local SOCKS5 proxy forwarding each connection over an SSH direct-tcpip channel.
 * Supports:
 * - No-auth handshake (0x05 0x00)
 * - IPv4 (0x01), domain (0x03), IPv6 (0x04)
 * - CONNECT (0x01)
 * - hev-socks5-tunnel UDP-over-TCP (0x05) relayed via badvpn-udpgw; drops UDP port 443
 */
class LocalSocks5Proxy(
    private val bindAddress: String,
    private val port: Int,
    private val workerThreads: Int,
    private val udpEnabled: Boolean,
    private val sessionProvider: () -> Session?,
    private val udpGwRelay: UdpGwRelay?,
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
        onLog("SOCKS5 listening on $bindAddress:$port", LogLevel.INFO)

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
        }, "socks5-accept").apply {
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
                val dis = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val out = sock.getOutputStream()

                // Greeting
                val ver = dis.readUnsignedByte()
                if (ver != 0x05) return
                val nMethods = dis.readUnsignedByte()
                val methods = ByteArray(nMethods)
                dis.readFully(methods)
                // Always select no-auth (0x00)
                if (!methods.any { it.toInt() == 0x00 }) {
                    out.write(byteArrayOf(0x05, 0xFF.toByte()))
                    out.flush()
                    return
                }
                out.write(byteArrayOf(0x05, 0x00))
                out.flush()

                // Request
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
                    CMD_HEV_FWD_UDP -> handleHevUdpOverTcp(dis, out)
                    else -> sendReply(out, 0x07) // Command not supported
                }
            }
        } catch (_: Exception) {
            // Client disconnected or tunnel closed
        }
    }

    private fun handleConnect(clientIn: InputStream, clientOut: OutputStream, host: String, port: Int) {
        val session = sessionProvider()
        if (session == null || !session.isConnected) {
            sendReply(clientOut, 0x05)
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
            sendReply(clientOut, 0x00)
            relayBidirectional(clientIn, clientOut, remoteIn, remoteOut)
        } catch (_: Exception) {
            try {
                sendReply(clientOut, 0x05)
            } catch (_: Exception) {
            }
        } finally {
            try {
                channel?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Handles hev-socks5-tunnel's UDP-over-TCP (FWD UDP, cmd 0x05) framing:
     *   [2B BE datlen][1B hdrlen][1B atyp][addr][2B BE port][data]
     * Drops UDP packets destined for port 443 (QUIC) so browsers fall back to TCP.
     */
    private fun handleHevUdpOverTcp(dis: DataInputStream, out: OutputStream) {
        if (!udpEnabled || udpGwRelay == null || !udpGwRelay.isAvailable) {
            sendReply(out, 0x05)
            return
        }
        sendReply(out, 0x00)
        val conId = udpGwRelay.nextConnectionId()
        val writeLock = Any()

        udpGwRelay.registerListener(conId) { payload ->
            try {
                // Reply frame back to hev-socks5-tunnel with IPv4 dummy src header + payload
                val header = byteArrayOf(
                    ((payload.size shr 8) and 0xFF).toByte(),
                    (payload.size and 0xFF).toByte(),
                    8.toByte(), // hdrlen = 1 (hdrlen) + 1 (atyp) + 4 (ipv4) + 2 (port)
                    0x01,       // ATYP IPv4
                    0, 0, 0, 0, // addr
                    0, 0        // port
                )
                synchronized(writeLock) {
                    out.write(header)
                    out.write(payload)
                    out.flush()
                }
            } catch (_: Exception) {
            }
        }

        try {
            while (running.get() && udpGwRelay.isAvailable) {
                val datLen = dis.readUnsignedShort()
                val hdrLen = dis.readUnsignedByte()
                val target = readSocksAddress(dis) ?: break
                val consumedAddrBytes = when (target.atyp) {
                    0x01 -> 1 + 4 + 2
                    0x04 -> 1 + 16 + 2
                    0x03 -> 1 + 1 + target.rawDomainLen + 2
                    else -> 0
                }
                val expectedHeader = hdrLen - 1 // hdrlen covers hdrlen+addr or atyp+addr
                val extraSkip = (expectedHeader - consumedAddrBytes).coerceAtLeast(0)
                if (extraSkip > 0) dis.skipBytes(extraSkip)

                val data = ByteArray(datLen)
                dis.readFully(data)

                // Drop UDP to port 443 so browsers fall back from QUIC to TCP
                if (target.port == 443) continue

                val resolved = udpGwRelay.resolveCached(target.host) ?: continue
                udpGwRelay.sendDatagram(conId, resolved, target.port, data)
            }
        } finally {
            udpGwRelay.unregisterListener(conId)
        }
    }

    private data class SocksTarget(
        val atyp: Int,
        val host: String,
        val port: Int,
        val rawDomainLen: Int = 0
    )

    private fun readSocksAddress(dis: DataInputStream): SocksTarget? {
        val atyp = dis.readUnsignedByte()
        return when (atyp) {
            0x01 -> {
                val b = ByteArray(4)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(atyp, InetAddress.getByAddress(b).hostAddress.orEmpty(), port)
            }
            0x03 -> {
                val len = dis.readUnsignedByte()
                val b = ByteArray(len)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(atyp, String(b, StandardCharsets.US_ASCII), port, len)
            }
            0x04 -> {
                val b = ByteArray(16)
                dis.readFully(b)
                val port = dis.readUnsignedShort()
                SocksTarget(atyp, InetAddress.getByAddress(b).hostAddress.orEmpty(), port)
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
            try {
                copyWithCounter(clientIn, remoteOut, isTx = true)
            } catch (_: Exception) {
            }
        }, "socks5-tx").apply {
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
        private const val CMD_CONNECT = 0x01
        private const val CMD_HEV_FWD_UDP = 0x05
    }
}
