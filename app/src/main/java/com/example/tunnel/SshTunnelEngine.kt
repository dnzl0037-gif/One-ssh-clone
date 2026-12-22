package com.example.tunnel

import com.example.data.ProfileRepository
import com.example.model.HostKeyWarning
import com.example.model.LogLevel
import com.example.model.ProfileType
import com.example.model.TunnelProfile
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.net.Socket

/**
 * Manages a JSch SSH session with:
 * - TOFU host key fingerprint saving and change warning
 * - password + keyboard-interactive auth (never logging passwords)
 * - cipher preference order requested in spec
 * - compression none, ServerAliveInterval 20s, max 4 misses, connect timeout 45s
 * - SSH server banner emission
 */
class SshTunnelEngine(
    private val repository: ProfileRepository,
    private val protectSocket: (Socket) -> Boolean,
    private val onLog: (String, LogLevel) -> Unit,
    private val onBanner: (String) -> Unit
) {
    @Volatile
    var session: Session? = null
        private set

    fun isConnected(): Boolean = session?.isConnected == true

    @Throws(JSchException::class)
    fun connect(profile: TunnelProfile) {
        val jsch = JSch()
        val host = when (profile.type) {
            ProfileType.EDGE_SSH ->
                profile.edgeHost.trim().ifBlank { profile.edgeAddress.trim().ifBlank { profile.sshHost.trim() } }
            ProfileType.FRONTED_TLS ->
                profile.frontedBackendHost.trim().ifBlank { profile.frontedEdgeHost.trim() }
            else -> profile.sshHost.trim()
        }
        val port = when (profile.type) {
            ProfileType.EDGE_SSH -> profile.edgePort
            ProfileType.FRONTED_TLS -> profile.frontedPort
            else -> profile.sshPort
        }
        jsch.hostKeyRepository = TofuHostKeyRepository(repository, host, port, onLog)

        val newSession = jsch.getSession(profile.username.trim(), host, port)
        newSession.setPassword(profile.password)
        val proxy = when (profile.type) {
            ProfileType.EDGE_SSH -> EdgeSshCustomProxy(profile, protectSocket, onLog)
            ProfileType.FRONTED_TLS -> FrontedTlsSshProxy(profile, protectSocket, onLog)
            else -> SshCustomProxy(profile, protectSocket, onLog)
        }
        newSession.setProxy(proxy)

        val preferredCiphers = buildString {
            append("aes128-gcm@openssh.com,aes256-gcm@openssh.com,")
            append("aes128-ctr,aes256-ctr,chacha20-poly1305@openssh.com,")
            val defaults = JSch.getConfig("cipher.s2c").orEmpty()
            if (defaults.isNotBlank()) append(defaults)
        }
        newSession.setConfig("StrictHostKeyChecking", "yes")
        newSession.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        newSession.setConfig("cipher.s2c", preferredCiphers)
        newSession.setConfig("cipher.c2s", preferredCiphers)
        newSession.setConfig("compression.s2c", "none")
        newSession.setConfig("compression.c2s", "none")
        newSession.serverAliveInterval = 20_000
        newSession.serverAliveCountMax = 4

        newSession.userInfo = object : UserInfo, UIKeyboardInteractive {
            override fun getPassphrase(): String? = null
            override fun getPassword(): String = profile.password
            override fun promptPassword(message: String?): Boolean = true
            override fun promptPassphrase(message: String?): Boolean = false
            override fun promptYesNo(message: String?): Boolean = true
            override fun showMessage(message: String?) {
                if (!message.isNullOrBlank()) {
                    onBanner(message)
                }
            }

            override fun promptKeyboardInteractive(
                destination: String?,
                name: String?,
                instruction: String?,
                prompt: Array<out String>?,
                echo: BooleanArray?
            ): Array<String> {
                if (!instruction.isNullOrBlank()) {
                    onBanner(instruction)
                }
                val size = prompt?.size ?: 0
                return Array(size) { profile.password }
            }
        }

        onLog("Opening SSH session to $host:$port (${profile.effectiveModeLabel()})…", LogLevel.INFO)
        newSession.connect(45_000)
        session = newSession
        onLog("SSH authenticated as ${profile.username.trim()}", LogLevel.SUCCESS)
    }

    fun disconnect() {
        try {
            session?.disconnect()
        } catch (_: Exception) {
        } finally {
            session = null
        }
    }

    private class TofuHostKeyRepository(
        private val repository: ProfileRepository,
        private val targetHost: String,
        private val targetPort: Int,
        private val onLog: (String, LogLevel) -> Unit
    ) : HostKeyRepository {
        private val jschRef = JSch()

        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.NOT_INCLUDED
            val fp = try {
                HostKey(host ?: targetHost, key).getFingerPrint(jschRef)
            } catch (_: Exception) {
                return HostKeyRepository.OK
            }
            val saved = repository.getKnownHostKey(targetHost, targetPort)
            return when {
                saved == null -> {
                    repository.saveKnownHostKey(targetHost, targetPort, fp)
                    onLog("Saved SSH host key fingerprint: $fp", LogLevel.INFO)
                    HostKeyRepository.OK
                }
                saved == fp -> {
                    HostKeyRepository.OK
                }
                else -> {
                    onLog("WARNING: SSH host key changed for $targetHost:$targetPort!", LogLevel.WARN)
                    TunnelRuntimeState.setHostKeyWarning(
                        HostKeyWarning(targetHost, targetPort, saved, fp)
                    )
                    // Allow user to inspect warning while updating? Do not silently overwrite.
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
        override fun getKnownHostsRepositoryID(): String = "mytunnel-tofu"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }
}
