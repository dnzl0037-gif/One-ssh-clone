package com.example.data

import com.example.model.FrontedTlsUnderlying
import com.example.model.ProfileLockFlags
import com.example.model.ProfileType
import com.example.model.SshMode
import com.example.model.TunnelProfile
import com.example.model.V2RayConfig
import com.example.model.V2RayProtocol
import com.example.model.V2RayTransport
import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes and deserializes profiles in the {active, list:[{id, cfg}]} format.
 */
object ProfileJsonCodec {
    fun encodeStore(activeId: String?, profiles: List<TunnelProfile>): String {
        val listArr = JSONArray()
        profiles.forEach { profile ->
            val item = JSONObject().apply {
                put("id", profile.id)
                put("cfg", encodeProfile(profile))
            }
            listArr.put(item)
        }
        return JSONObject().apply {
            put("active", activeId ?: "")
            put("list", listArr)
        }.toString()
    }

    fun decodeStore(jsonStr: String): Pair<String?, List<TunnelProfile>> {
        val root = JSONObject(jsonStr)
        val active = root.optString("active", "").ifBlank { null }
        val listArr = root.optJSONArray("list") ?: JSONArray()
        val profiles = mutableListOf<TunnelProfile>()
        for (i in 0 until listArr.length()) {
            val item = listArr.optJSONObject(i) ?: continue
            val id = item.optString("id", "")
            val cfgObj = item.optJSONObject("cfg") ?: continue
            profiles += decodeProfile(cfgObj, fallbackId = id.ifBlank { null })
        }
        return active to profiles
    }

    fun encodeProfile(profile: TunnelProfile, includeCredentials: Boolean = true): JSONObject {
        val v2 = profile.v2rayConfig
        val v2Obj = JSONObject().apply {
            put("protocol", v2.protocol.id)
            put("address", v2.address)
            put("port", v2.port)
            put("idOrPassword", if (includeCredentials) v2.idOrPassword else "")
            put("alterId", v2.alterId)
            put("encryption", v2.encryption)
            put("flow", v2.flow)
            put("method", v2.method)
            put("user", if (includeCredentials) v2.user else "")
            put("pass", if (includeCredentials) v2.pass else "")
            put("transport", v2.transport.id)
            put("header", v2.header)
            put("host", v2.host)
            put("path", v2.path)
            put("serviceName", v2.serviceName)
            put("mode", v2.mode)
            put("security", v2.security)
            put("sni", v2.sni)
            put("alpn", v2.alpn)
            put("fingerprint", v2.fingerprint)
            put("allowInsecure", v2.allowInsecure)
            put("publicKey", v2.publicKey)
            put("shortId", v2.shortId)
            put("spiderX", v2.spiderX)
            put("customJson", if (includeCredentials) v2.customJson else "")
        }
        val lockObj = JSONObject().apply {
            put("hideCredentials", profile.lockFlags.hideCredentials)
            put("disableEditing", profile.lockFlags.disableEditing)
            put("disableSharing", profile.lockFlags.disableSharing)
            put("requireMobileData", profile.lockFlags.requireMobileData)
        }
        return JSONObject().apply {
            put("id", profile.id)
            put("type", profile.type.id)
            put("name", profile.name)
            put("sshMode", profile.sshMode.id)
            put("sshHost", profile.sshHost)
            put("sshPort", profile.sshPort)
            put("username", if (includeCredentials) profile.username else "")
            put("password", if (includeCredentials) profile.password else "")
            put("proxyHost", profile.proxyHost)
            put("proxyPort", profile.proxyPort)
            put("payload", profile.payload)
            put("useTls", profile.useTls || profile.sshMode.usesTls)
            put("sni", profile.sni)
            put("allowInsecureCert", profile.allowInsecureCert)
            put("edgeAddress", profile.edgeAddress)
            put("edgePort", profile.edgePort)
            put("edgeUseTls", profile.edgeUseTls)
            put("edgeSni", profile.edgeSni)
            put("edgeHost", profile.edgeHost)
            put("edgePath", profile.edgePath)
            put("edgeBypass", profile.edgeBypass)
            put("edgeFakeSniEnabled", profile.edgeFakeSniEnabled)
            put("edgeFakeSniHost", profile.edgeFakeSniHost)
            put("edgePayload", profile.edgePayload)
            put("frontedEdgeHost", profile.frontedEdgeHost)
            put("frontedDecoySni", profile.frontedDecoySni)
            put("frontedBackendHost", profile.frontedBackendHost)
            put("frontedPort", profile.frontedPort)
            put("frontedPath", profile.frontedPath)
            put("frontedUnderlying", profile.frontedUnderlying.id)
            put("v2rayLink", if (includeCredentials) profile.v2rayLink else "")
            put("v2rayConfig", v2Obj)
            put("isLocked", profile.isLocked)
            put("lockFlags", lockObj)
            if (profile.expiresAtMillis != null && profile.expiresAtMillis > 0L) {
                put("expiresAtMillis", profile.expiresAtMillis)
            }
            put("profileNote", profile.profileNote)
            put("cloudConfigCode", profile.cloudConfigCode)
            put("cloudServerId", profile.cloudServerId)
        }
    }

    fun decodeProfile(obj: JSONObject, fallbackId: String? = null): TunnelProfile {
        val id = obj.optString("id", "").ifBlank { fallbackId ?: java.util.UUID.randomUUID().toString() }
        val type = ProfileType.fromId(obj.optString("type", "ssh"))
        val sshModeRaw = obj.optString("sshMode", "")
        val useTls = obj.optBoolean("useTls", false)
        val proxyHost = obj.optString("proxyHost", "")
        val payload = obj.optString("payload", "")
        val sshMode = if (sshModeRaw.isNotBlank()) {
            SshMode.fromId(sshModeRaw)
        } else {
            when {
                useTls && proxyHost.isNotBlank() && payload.isNotBlank() -> SshMode.TLS_PROXY_PAYLOAD
                useTls && payload.isNotBlank() -> SshMode.TLS_PAYLOAD
                useTls && proxyHost.isNotBlank() -> SshMode.TLS_PROXY
                useTls -> SshMode.TLS
                proxyHost.isNotBlank() && payload.isNotBlank() -> SshMode.PROXY_PAYLOAD
                payload.isNotBlank() -> SshMode.PAYLOAD
                proxyHost.isNotBlank() -> SshMode.PROXY
                else -> SshMode.DIRECT
            }
        }
        val v2Obj = obj.optJSONObject("v2rayConfig")
        val v2Link = obj.optString("v2rayLink", "")
        val v2Cfg = if (v2Obj != null) {
            V2RayConfig(
                protocol = V2RayProtocol.fromId(v2Obj.optString("protocol", "vless")),
                address = v2Obj.optString("address", ""),
                port = v2Obj.optInt("port", 443).coerceIn(1, 65535),
                idOrPassword = v2Obj.optString("idOrPassword", ""),
                alterId = v2Obj.optInt("alterId", 0).coerceAtLeast(0),
                encryption = v2Obj.optString("encryption", "none"),
                flow = v2Obj.optString("flow", "none"),
                method = v2Obj.optString("method", "aes-128-gcm"),
                user = v2Obj.optString("user", ""),
                pass = v2Obj.optString("pass", ""),
                transport = V2RayTransport.fromId(v2Obj.optString("transport", "tcp")),
                header = v2Obj.optString("header", "none"),
                host = v2Obj.optString("host", ""),
                path = v2Obj.optString("path", ""),
                serviceName = v2Obj.optString("serviceName", ""),
                mode = v2Obj.optString("mode", "auto"),
                security = v2Obj.optString("security", "none"),
                sni = v2Obj.optString("sni", ""),
                alpn = v2Obj.optString("alpn", ""),
                fingerprint = v2Obj.optString("fingerprint", "chrome"),
                allowInsecure = v2Obj.optBoolean("allowInsecure", false),
                publicKey = v2Obj.optString("publicKey", ""),
                shortId = v2Obj.optString("shortId", ""),
                spiderX = v2Obj.optString("spiderX", ""),
                customJson = v2Obj.optString("customJson", "")
            )
        } else if (v2Link.isNotBlank()) {
            V2RayParser.parseLink(v2Link)?.second ?: V2RayConfig()
        } else {
            V2RayConfig()
        }

        val lockObj = obj.optJSONObject("lockFlags")
        val lockFlags = if (lockObj != null) {
            ProfileLockFlags(
                hideCredentials = lockObj.optBoolean("hideCredentials", false),
                disableEditing = lockObj.optBoolean("disableEditing", false),
                disableSharing = lockObj.optBoolean("disableSharing", false),
                requireMobileData = lockObj.optBoolean("requireMobileData", false)
            )
        } else {
            ProfileLockFlags()
        }
        val exp = obj.optLong("expiresAtMillis", 0L).takeIf { it > 0L }

        return TunnelProfile(
            id = id,
            type = type,
            name = obj.optString("name", "Profile").ifBlank { "Profile" },
            sshMode = sshMode,
            sshHost = obj.optString("sshHost", ""),
            sshPort = obj.optInt("sshPort", 22).coerceIn(1, 65535),
            username = obj.optString("username", ""),
            password = obj.optString("password", ""),
            proxyHost = proxyHost,
            proxyPort = obj.optInt("proxyPort", 80).coerceIn(1, 65535),
            payload = payload,
            useTls = sshMode.usesTls || useTls,
            sni = obj.optString("sni", ""),
            allowInsecureCert = obj.optBoolean("allowInsecureCert", false),
            edgeAddress = obj.optString("edgeAddress", ""),
            edgePort = obj.optInt("edgePort", 443).coerceIn(1, 65535),
            edgeUseTls = obj.optBoolean("edgeUseTls", true),
            edgeSni = obj.optString("edgeSni", ""),
            edgeHost = obj.optString("edgeHost", ""),
            edgePath = obj.optString("edgePath", "/").ifBlank { "/" },
            edgeBypass = obj.optBoolean("edgeBypass", false),
            edgeFakeSniEnabled = obj.optBoolean("edgeFakeSniEnabled", false),
            edgeFakeSniHost = obj.optString("edgeFakeSniHost", ""),
            edgePayload = obj.optString("edgePayload", ""),
            frontedEdgeHost = obj.optString("frontedEdgeHost", ""),
            frontedDecoySni = obj.optString("frontedDecoySni", ""),
            frontedBackendHost = obj.optString("frontedBackendHost", ""),
            frontedPort = obj.optInt("frontedPort", 443).coerceIn(1, 65535),
            frontedPath = obj.optString("frontedPath", "/").ifBlank { "/" },
            frontedUnderlying = FrontedTlsUnderlying.fromId(obj.optString("frontedUnderlying", "ssh_ws")),
            v2rayLink = v2Link,
            v2rayConfig = v2Cfg,
            isLocked = obj.optBoolean("isLocked", false),
            lockFlags = lockFlags,
            expiresAtMillis = exp,
            profileNote = obj.optString("profileNote", ""),
            cloudConfigCode = obj.optString("cloudConfigCode", ""),
            cloudServerId = obj.optString("cloudServerId", "")
        )
    }
}
