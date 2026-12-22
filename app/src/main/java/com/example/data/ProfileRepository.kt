package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.model.AppSettings
import com.example.model.AppThemeMode
import com.example.model.TunnelProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Persists encrypted profiles (AES/GCM via Android Keystore), app settings,
 * SSH host key fingerprints (TOFU), cumulative traffic counters, and one-time flags.
 */
class ProfileRepository(private val context: Context) {
    private val profilesFile = File(context.filesDir, "profiles.enc")
    private val prefs: SharedPreferences =
        context.getSharedPreferences("mytunnel_prefs", Context.MODE_PRIVATE)
    private val hostKeysPrefs: SharedPreferences =
        context.getSharedPreferences("mytunnel_host_keys", Context.MODE_PRIVATE)

    private val _profiles = MutableStateFlow<List<TunnelProfile>>(emptyList())
    val profiles: StateFlow<List<TunnelProfile>> = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow<String?>(null)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _totalRxBytes = MutableStateFlow(prefs.getLong(KEY_TOTAL_RX, 0L))
    val totalRxBytes: StateFlow<Long> = _totalRxBytes.asStateFlow()

    private val _totalTxBytes = MutableStateFlow(prefs.getLong(KEY_TOTAL_TX, 0L))
    val totalTxBytes: StateFlow<Long> = _totalTxBytes.asStateFlow()

    init {
        loadProfiles()
    }

    fun getActiveProfile(): TunnelProfile? {
        val id = _activeProfileId.value ?: return _profiles.value.firstOrNull()
        return _profiles.value.firstOrNull { it.id == id } ?: _profiles.value.firstOrNull()
    }

    @Synchronized
    private fun loadProfiles() {
        if (!profilesFile.exists()) {
            _profiles.value = emptyList()
            _activeProfileId.value = null
            return
        }
        try {
            val decrypted = CryptoStorage.decryptLocal(profilesFile.readBytes())
            if (decrypted.isNullOrBlank()) {
                _profiles.value = emptyList()
                _activeProfileId.value = null
                return
            }
            val (active, list) = ProfileJsonCodec.decodeStore(decrypted)
            _profiles.value = list
            _activeProfileId.value = active?.takeIf { id -> list.any { it.id == id } }
                ?: list.firstOrNull()?.id
        } catch (_: Exception) {
            _profiles.value = emptyList()
            _activeProfileId.value = null
        }
    }

    @Synchronized
    private fun persistProfiles(activeId: String?, list: List<TunnelProfile>) {
        val json = ProfileJsonCodec.encodeStore(activeId, list)
        val encrypted = CryptoStorage.encryptLocal(json)
        val tmp = File(context.filesDir, "profiles.enc.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(profilesFile)) {
            profilesFile.writeBytes(encrypted)
            tmp.delete()
        }
    }

    @Synchronized
    fun upsertProfile(profile: TunnelProfile, setActive: Boolean = true) {
        val current = _profiles.value.toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) {
            current[idx] = profile
        } else {
            current.add(profile)
        }
        val nextActive = if (setActive || _activeProfileId.value == null) profile.id else _activeProfileId.value
        _profiles.value = current
        _activeProfileId.value = nextActive
        persistProfiles(nextActive, current)
    }

    @Synchronized
    fun deleteProfile(profileId: String) {
        val next = _profiles.value.filterNot { it.id == profileId }
        val nextActive = when {
            _activeProfileId.value != profileId -> _activeProfileId.value
            else -> next.firstOrNull()?.id
        }
        _profiles.value = next
        _activeProfileId.value = nextActive
        persistProfiles(nextActive, next)
    }

    @Synchronized
    fun selectProfile(profileId: String) {
        if (_profiles.value.any { it.id == profileId }) {
            _activeProfileId.value = profileId
            persistProfiles(profileId, _profiles.value)
        }
    }

    @Synchronized
    fun resetActiveProfile() {
        val current = getActiveProfile() ?: return
        val reset = TunnelProfile(
            id = current.id,
            type = current.type,
            name = current.name
        )
        upsertProfile(reset, setActive = true)
    }

    @Synchronized
    fun clearAllData() {
        _profiles.value = emptyList()
        _activeProfileId.value = null
        if (profilesFile.exists()) profilesFile.delete()
        prefs.edit().clear().apply()
        hostKeysPrefs.edit().clear().apply()
        _settings.value = AppSettings()
        _totalRxBytes.value = 0L
        _totalTxBytes.value = 0L
    }

    private fun loadSettings(): AppSettings {
        val excluded = prefs.getStringSet(KEY_EXCLUDED_APPS, emptySet())?.toSet() ?: emptySet()
        return AppSettings(
            vpnMode = prefs.getBoolean(KEY_VPN_MODE, true),
            excludedApps = excluded,
            socksPort = prefs.getInt(KEY_SOCKS_PORT, 1080).coerceIn(1024, 65535),
            httpPort = prefs.getInt(KEY_HTTP_PORT, 8080).coerceIn(1024, 65535),
            shareHotspot = prefs.getBoolean(KEY_SHARE_HOTSPOT, false),
            udpEnabled = prefs.getBoolean(KEY_UDP_ENABLED, true),
            udpgwPort = prefs.getInt(KEY_UDPGW_PORT, 7300).coerceIn(1, 65535),
            pingEnabled = prefs.getBoolean(KEY_PING_ENABLED, false),
            pingSeconds = prefs.getInt(KEY_PING_SECONDS, 10).coerceIn(3, 300),
            themeMode = AppThemeMode.fromId(prefs.getString(KEY_THEME, AppThemeMode.DARK.id) ?: AppThemeMode.DARK.id),
            cloudImportUrl = prefs.getString(KEY_CLOUD_URL, "") ?: ""
        )
    }

    fun updateSettings(settings: AppSettings) {
        val clamped = settings.copy(
            socksPort = settings.socksPort.coerceIn(1024, 65535),
            httpPort = settings.httpPort.coerceIn(1024, 65535),
            udpgwPort = settings.udpgwPort.coerceIn(1, 65535),
            pingSeconds = settings.pingSeconds.coerceIn(3, 300)
        )
        _settings.value = clamped
        prefs.edit()
            .putBoolean(KEY_VPN_MODE, clamped.vpnMode)
            .putStringSet(KEY_EXCLUDED_APPS, clamped.excludedApps)
            .putInt(KEY_SOCKS_PORT, clamped.socksPort)
            .putInt(KEY_HTTP_PORT, clamped.httpPort)
            .putBoolean(KEY_SHARE_HOTSPOT, clamped.shareHotspot)
            .putBoolean(KEY_UDP_ENABLED, clamped.udpEnabled)
            .putInt(KEY_UDPGW_PORT, clamped.udpgwPort)
            .putBoolean(KEY_PING_ENABLED, clamped.pingEnabled)
            .putInt(KEY_PING_SECONDS, clamped.pingSeconds)
            .putString(KEY_THEME, clamped.themeMode.id)
            .putString(KEY_CLOUD_URL, clamped.cloudImportUrl)
            .apply()
    }

    fun addTotalTraffic(rxDelta: Long, txDelta: Long) {
        if (rxDelta <= 0L && txDelta <= 0L) return
        val newRx = _totalRxBytes.value + rxDelta.coerceAtLeast(0L)
        val newTx = _totalTxBytes.value + txDelta.coerceAtLeast(0L)
        _totalRxBytes.value = newRx
        _totalTxBytes.value = newTx
        prefs.edit()
            .putLong(KEY_TOTAL_RX, newRx)
            .putLong(KEY_TOTAL_TX, newTx)
            .apply()
    }

    fun resetTotalTraffic() {
        _totalRxBytes.value = 0L
        _totalTxBytes.value = 0L
        prefs.edit()
            .putLong(KEY_TOTAL_RX, 0L)
            .putLong(KEY_TOTAL_TX, 0L)
            .apply()
    }

    fun getKnownHostKey(host: String, port: Int): String? =
        hostKeysPrefs.getString("$host:$port", null)

    fun saveKnownHostKey(host: String, port: Int, fingerprint: String) {
        hostKeysPrefs.edit().putString("$host:$port", fingerprint).apply()
    }

    fun hasOfferedBatteryOptimization(): Boolean =
        prefs.getBoolean(KEY_BATTERY_OFFERED, false)

    fun markBatteryOptimizationOffered() {
        prefs.edit().putBoolean(KEY_BATTERY_OFFERED, true).apply()
    }

    companion object {
        private const val KEY_VPN_MODE = "vpn_mode"
        private const val KEY_EXCLUDED_APPS = "excluded_apps"
        private const val KEY_SOCKS_PORT = "socks_port"
        private const val KEY_HTTP_PORT = "http_port"
        private const val KEY_SHARE_HOTSPOT = "share_hotspot"
        private const val KEY_UDP_ENABLED = "udp_enabled"
        private const val KEY_UDPGW_PORT = "udpgw_port"
        private const val KEY_PING_ENABLED = "ping_enabled"
        private const val KEY_PING_SECONDS = "ping_seconds"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_CLOUD_URL = "cloud_import_url"
        private const val KEY_TOTAL_RX = "total_rx"
        private const val KEY_TOTAL_TX = "total_tx"
        private const val KEY_BATTERY_OFFERED = "battery_offered"
    }
}
