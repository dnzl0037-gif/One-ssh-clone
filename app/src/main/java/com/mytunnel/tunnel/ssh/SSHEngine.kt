package com.mytunnel.tunnel.ssh

import com.example.data.ProfileRepository
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.example.tunnel.SshTunnelEngine
import com.jcraft.jsch.Session
import java.net.Socket

/**
 * Modular facade for conventional SSH tunneling (separate from the independent Edge engine).
 * Delegates cleanly to the existing verified [SshTunnelEngine] implementation.
 */
class SSHEngine(
    repository: ProfileRepository,
    protectSocket: (Socket) -> Boolean,
    onLog: (String, LogLevel) -> Unit,
    onBanner: (String) -> Unit
) {
    private val delegate = SshTunnelEngine(
        repository = repository,
        protectSocket = protectSocket,
        onLog = onLog,
        onBanner = onBanner
    )

    val session: Session?
        get() = delegate.session

    fun isConnected(): Boolean = delegate.isConnected()

    fun connect(profile: TunnelProfile) = delegate.connect(profile)

    fun disconnect() = delegate.disconnect()
}
