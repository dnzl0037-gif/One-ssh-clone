package com.mytunnel.tunnel.edge

import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages the active [EdgeTunnelSession], stream lifecycle, byte counters,
 * and mandatory remote connectivity verification.
 */
class EdgeConnection(
    private val session: EdgeTunnelSession,
    private val diagnostics: EdgeDiagnosticsCollector,
    private val onTrafficChanged: ((rx: Long, tx: Long) -> Unit)? = null
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val rxBytes = AtomicLong(0L)
    private val txBytes = AtomicLong(0L)
    private val activeStreams = AtomicInteger(0)
    private val totalStreams = AtomicLong(0L)
    private val openStreams = Collections.synchronizedSet(mutableSetOf<TunneledByteStream>())

    @Volatile
    var lastVerifiedLatencyMs: Long = -1L
        private set

    @Volatile
    var isConnectivityVerified: Boolean = false
        private set

    val connectedAtMillis: Long = System.currentTimeMillis()

    fun isActive(): Boolean = !closed.get() && session.isConnected()

    fun getServerBanner(): String? = session.getServerBanner()

    /**
     * Performs genuine connectivity verification over the established Edge tunnel.
     * Throws [EdgeTransportException] if the remote tunnel cannot open/reach the target.
     */
    fun verifyConnectivity(probeHost: String, probePort: Int, timeoutMs: Int): Long {
        if (closed.get() || !session.isConnected()) {
            throw EdgeTransportException(
                EdgeErrorCategory.CONNECTIVITY_VERIFICATION_FAILED,
                "Edge session closed before connectivity verification"
            )
        }
        val latency = session.verifyRemoteConnectivity(probeHost, probePort, timeoutMs)
        lastVerifiedLatencyMs = latency
        isConnectivityVerified = true
        return latency
    }

    /**
     * Opens a metered TCP stream through the Edge tunnel for local SOCKS5/HTTP proxies.
     */
    fun openTcpStream(targetHost: String, targetPort: Int, timeoutMs: Int = 15_000): TunneledByteStream {
        if (!isActive()) {
            throw EdgeTransportException(EdgeErrorCategory.SOCKET_IO_ERROR, "Edge connection is not active")
        }
        val delegate = session.openTcpStream(targetHost, targetPort, timeoutMs)
        activeStreams.incrementAndGet()
        totalStreams.incrementAndGet()
        val metered = MeteredTunneledStream(delegate)
        openStreams.add(metered)
        return metered
    }

    fun statsSnapshot(): EdgeTrafficStats {
        val rx = rxBytes.get()
        val tx = txBytes.get()
        diagnostics.update { it.copy(rxBytes = rx, txBytes = tx) }
        return EdgeTrafficStats(
            rxBytes = rx,
            txBytes = tx,
            activeStreams = activeStreams.get().coerceAtLeast(0),
            totalStreamsOpened = totalStreams.get(),
            connectedAtMillis = connectedAtMillis,
            lastVerifiedLatencyMs = lastVerifiedLatencyMs
        )
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        val snapshot = synchronized(openStreams) { openStreams.toList() }
        snapshot.forEach { runCatching { it.close() } }
        openStreams.clear()
        runCatching { session.close() }
    }

    private inner class MeteredTunneledStream(
        private val delegate: TunneledByteStream
    ) : TunneledByteStream {
        private val streamClosed = AtomicBoolean(false)

        override val input: InputStream = object : FilterInputStream(delegate.input) {
            override fun read(): Int {
                val b = super.read()
                if (b >= 0) recordRx(1L)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) recordRx(n.toLong())
                return n
            }
        }

        override val output: OutputStream = object : FilterOutputStream(delegate.output) {
            override fun write(b: Int) {
                delegate.output.write(b)
                recordTx(1L)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                delegate.output.write(b, off, len)
                if (len > 0) recordTx(len.toLong())
            }

            override fun flush() {
                delegate.output.flush()
            }
        }

        override fun isOpen(): Boolean = !streamClosed.get() && delegate.isOpen() && isActive()

        override fun close() {
            if (streamClosed.getAndSet(true)) return
            openStreams.remove(this)
            activeStreams.decrementAndGet()
            runCatching { delegate.close() }
        }
    }

    private fun recordRx(bytes: Long) {
        val total = rxBytes.addAndGet(bytes)
        onTrafficChanged?.invoke(total, txBytes.get())
    }

    private fun recordTx(bytes: Long) {
        val total = txBytes.addAndGet(bytes)
        onTrafficChanged?.invoke(rxBytes.get(), total)
    }
}
