package com.example.tunnel

import com.example.model.LogLevel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * badvpn-udpgw client running over an SSH direct-tcpip channel to 127.0.0.1:udpgwPort.
 * Frame format:
 *   [2B LE length][1B flags (0x08 = IPv6, 0x01 = keepalive)][2B LE conid][4B/16B IP][2B BE port][data]
 */
class UdpGwRelay(
    private val sessionProvider: () -> Session?,
    private val udpgwPort: Int,
    private val onLog: (String, LogLevel) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val conIdGen = AtomicInteger(1)
    private val listeners = ConcurrentHashMap<Int, (ByteArray) -> Unit>()
    private val dnsCache = ConcurrentHashMap<String, CachedAddress>()

    @Volatile
    private var channel: ChannelDirectTCPIP? = null
    @Volatile
    private var outStream: OutputStream? = null
    private val writeLock = Any()
    private var keepAliveExec: ScheduledExecutorService? = null
    private var readerThread: Thread? = null

    @Volatile
    var isAvailable: Boolean = false
        private set

    private data class CachedAddress(val address: InetAddress, val expiresAtMs: Long)

    fun start(): Boolean {
        if (running.getAndSet(true)) return isAvailable
        val session = sessionProvider()
        if (session == null || !session.isConnected) {
            onLog("UDPGW skipped: SSH session not ready", LogLevel.WARN)
            running.set(false)
            return false
        }
        return try {
            val ch = (session.openChannel("direct-tcpip") as ChannelDirectTCPIP).apply {
                setHost("127.0.0.1")
                setPort(udpgwPort)
            }
            val input = ch.inputStream
            val out = ch.outputStream
            ch.connect(10_000)
            channel = ch
            outStream = out
            isAvailable = true
            onLog("UDPGW connected on 127.0.0.1:$udpgwPort", LogLevel.SUCCESS)

            readerThread = Thread({ readLoop(DataInputStream(input)) }, "udpgw-reader").apply {
                isDaemon = true
                start()
            }
            keepAliveExec = Executors.newSingleThreadScheduledExecutor().also { exec ->
                exec.scheduleAtFixedRate({ sendKeepAlive() }, 15L, 15L, TimeUnit.SECONDS)
            }
            true
        } catch (e: Exception) {
            isAvailable = false
            onLog("UDPGW unavailable on port $udpgwPort (${e.message ?: "connection refused"})", LogLevel.WARN)
            stop()
            false
        }
    }

    fun registerListener(conId: Int, callback: (ByteArray) -> Unit) {
        listeners[conId] = callback
    }

    fun unregisterListener(conId: Int) {
        listeners.remove(conId)
    }

    fun nextConnectionId(): Int = conIdGen.getAndIncrement() and 0xFFFF

    fun resolveCached(host: String): InetAddress? {
        val now = System.currentTimeMillis()
        val cached = dnsCache[host]
        if (cached != null && cached.expiresAtMs > now) {
            return cached.address
        }
        return try {
            val resolved = InetAddress.getByName(host)
            dnsCache[host] = CachedAddress(resolved, now + DNS_CACHE_TTL_MS)
            resolved
        } catch (_: Exception) {
            null
        }
    }

    fun sendDatagram(conId: Int, destAddr: InetAddress, destPort: Int, payload: ByteArray): Boolean {
        val out = outStream ?: return false
        if (!isAvailable || !running.get()) return false
        val isIpv6 = destAddr is Inet6Address
        val addrBytes = if (isIpv6) destAddr.address else (destAddr as? Inet4Address)?.address ?: return false
        val flags = (if (isIpv6) FLAG_IPV6 else 0)
        val innerLen = 1 + 2 + addrBytes.size + 2 + payload.size
        val frame = ByteBuffer.allocate(2 + innerLen).apply {
            order(ByteOrder.LITTLE_ENDIAN)
            putShort(innerLen.toShort())
            put(flags.toByte())
            putShort(conId.toShort())
            put(addrBytes)
            order(ByteOrder.BIG_ENDIAN)
            putShort(destPort.toShort())
            put(payload)
        }.array()

        return try {
            synchronized(writeLock) {
                out.write(frame)
                out.flush()
            }
            TunnelRuntimeState.addTxBytes(payload.size.toLong())
            true
        } catch (_: IOException) {
            isAvailable = false
            false
        }
    }

    private fun sendKeepAlive() {
        val out = outStream ?: return
        if (!running.get() || !isAvailable) return
        val frame = ByteBuffer.allocate(5).apply {
            order(ByteOrder.LITTLE_ENDIAN)
            putShort(3.toShort())
            put(FLAG_KEEPALIVE.toByte())
            putShort(0.toShort())
        }.array()
        try {
            synchronized(writeLock) {
                out.write(frame)
                out.flush()
            }
        } catch (_: IOException) {
            isAvailable = false
        }
    }

    private fun readLoop(dis: DataInputStream) {
        try {
            while (running.get()) {
                val lenBytes = ByteArray(2)
                dis.readFully(lenBytes)
                val bodyLen = (lenBytes[0].toInt() and 0xFF) or ((lenBytes[1].toInt() and 0xFF) shl 8)
                if (bodyLen <= 0 || bodyLen > MAX_FRAME_SIZE) {
                    if (bodyLen == 0) continue
                    break
                }
                val body = ByteArray(bodyLen)
                dis.readFully(body)
                if (bodyLen < 3) continue
                val flags = body[0].toInt() and 0xFF
                if ((flags and FLAG_KEEPALIVE) != 0) continue
                val conId = (body[1].toInt() and 0xFF) or ((body[2].toInt() and 0xFF) shl 8)
                val addrLen = if ((flags and FLAG_IPV6) != 0) 16 else 4
                val headerSize = 3 + addrLen + 2
                if (bodyLen < headerSize) continue
                val data = body.copyOfRange(headerSize, bodyLen)
                TunnelRuntimeState.addRxBytes(data.size.toLong())
                listeners[conId]?.invoke(data)
            }
        } catch (_: Exception) {
            // Stream closed on stop or drop
        } finally {
            isAvailable = false
        }
    }

    fun stop() {
        running.set(false)
        isAvailable = false
        listeners.clear()
        keepAliveExec?.shutdownNow()
        keepAliveExec = null
        try {
            channel?.disconnect()
        } catch (_: Exception) {
        }
        channel = null
        outStream = null
        readerThread?.interrupt()
        readerThread = null
    }

    companion object {
        private const val FLAG_KEEPALIVE = 0x01
        private const val FLAG_IPV6 = 0x08
        private const val MAX_FRAME_SIZE = 65_535
        private const val DNS_CACHE_TTL_MS = 5 * 60 * 1000L
    }
}
