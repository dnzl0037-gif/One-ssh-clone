package com.mytunnel.tunnel.xray

import android.content.Context
import com.example.model.AppSettings
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.example.tunnel.XrayEngine as LegacyXrayEngine

/**
 * Modular facade for Xray-core (`libxray.so`) tunneling (separate from the independent Edge engine).
 * Delegates cleanly to the existing [com.example.tunnel.XrayEngine] child-process runner.
 */
class XrayEngine(
    context: Context,
    onLog: (String, LogLevel) -> Unit,
    onUnexpectedExit: (Int) -> Unit
) {
    private val delegate = LegacyXrayEngine(
        context = context,
        onLog = onLog,
        onUnexpectedExit = onUnexpectedExit
    )

    fun isBinaryAvailable(): Boolean = delegate.isBinaryAvailable()

    fun start(profile: TunnelProfile, settings: AppSettings): Boolean =
        delegate.start(profile, settings)

    fun stop() = delegate.stop()
}
