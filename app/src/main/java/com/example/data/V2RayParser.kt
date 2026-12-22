package com.example.data

import android.util.Base64
import com.example.model.AppSettings
import com.example.model.V2RayConfig
import com.example.model.V2RayProtocol
import com.example.model.V2RayTransport
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Parses and exports V2Ray/Xray share links (vless, vmess, trojan, ss, socks, http)
 * and builds complete Xray-core JSON configs without geoip/geosite rules.
 */
object V2RayParser {

    fun parseLink(raw: String): Pair<String, V2RayConfig>? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return try {
            when {
                text.startsWith("{") -> {
                    // Validate JSON
                    val obj = JSONObject(text)
                    val name = obj.optString("remarks", "Custom Xray").ifBlank { "Custom Xray" }
                    name to V2RayConfig(
                        protocol = V2RayProtocol.CUSTOM,
                        customJson = obj.toString(2)
                    )
                }
                text.startsWith("vless://", ignoreCase = true) -> parseVless(text)
                text.startsWith("vmess://", ignoreCase = true) -> parseVmess(text)
                text.startsWith("trojan://", ignoreCase = true) -> parseTrojan(text)
                text.startsWith("ss://", ignoreCase = true) -> parseShadowsocks(text)
                text.startsWith("socks://", ignoreCase = true) ||
                    text.startsWith("socks5://", ignoreCase = true) -> parseProxyUri(text, V2RayProtocol.SOCKS)
                text.startsWith("http://", ignoreCase = true) ||
                    text.startsWith("https://", ignoreCase = true) -> parseProxyUri(text, V2RayProtocol.HTTP)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVless(link: String): Pair<String, V2RayConfig>? {
        val parts = splitUri(link.substringAfter("://")) ?: return null
        val (userInfo, host, port, query, fragment) = parts
        if (userInfo.isBlank() || host.isBlank()) return null
        val security = query["security"].orEmpty().ifBlank { "none" }.lowercase()
        val transport = V2RayTransport.fromId(query["type"].orEmpty().ifBlank { "tcp" })
        val cfg = V2RayConfig(
            protocol = V2RayProtocol.VLESS,
            address = host,
            port = port,
            idOrPassword = urlDecode(userInfo),
            encryption = query["encryption"].orEmpty().ifBlank { "none" },
            flow = query["flow"].orEmpty().ifBlank { "none" },
            transport = transport,
            header = query["headerType"].orEmpty().ifBlank { "none" },
            host = urlDecode(query["host"].orEmpty()),
            path = urlDecode(query["path"].orEmpty()),
            serviceName = urlDecode(query["serviceName"].orEmpty()),
            mode = query["mode"].orEmpty().ifBlank { if (transport == V2RayTransport.GRPC) "gun" else "auto" },
            security = security,
            sni = urlDecode(query["sni"].orEmpty()),
            alpn = urlDecode(query["alpn"].orEmpty()),
            fingerprint = query["fp"].orEmpty().ifBlank { "chrome" },
            allowInsecure = query["allowInsecure"] == "1" || query["allowInsecure"].equals("true", true),
            publicKey = urlDecode(query["pbk"].orEmpty()),
            shortId = urlDecode(query["sid"].orEmpty()),
            spiderX = urlDecode(query["spx"].orEmpty())
        )
        return urlDecode(fragment).ifBlank { "VLESS-$host" } to cfg
    }

    private fun parseVmess(link: String): Pair<String, V2RayConfig>? {
        val b64 = link.substringAfter("://").substringBefore("#").trim()
        val decoded = decodeBase64Flexible(b64) ?: return null
        val obj = JSONObject(decoded)
        val add = obj.optString("add", "").trim()
        if (add.isBlank()) return null
        val port = obj.opt("port").toString().toIntOrNull()?.coerceIn(1, 65535) ?: 443
        val net = V2RayTransport.fromId(obj.optString("net", "tcp"))
        val tlsRaw = obj.optString("tls", "").lowercase()
        val security = when {
            tlsRaw == "tls" -> "tls"
            tlsRaw == "reality" -> "reality"
            else -> "none"
        }
        val cfg = V2RayConfig(
            protocol = V2RayProtocol.VMESS,
            address = add,
            port = port,
            idOrPassword = obj.optString("id", ""),
            alterId = obj.opt("aid").toString().toIntOrNull()?.coerceAtLeast(0) ?: 0,
            encryption = obj.optString("scy", "auto").ifBlank { "auto" },
            transport = net,
            header = obj.optString("type", "none").ifBlank { "none" },
            host = obj.optString("host", ""),
            path = obj.optString("path", ""),
            serviceName = obj.optString("path", "").takeIf { net == V2RayTransport.GRPC }.orEmpty(),
            security = security,
            sni = obj.optString("sni", ""),
            alpn = obj.optString("alpn", ""),
            fingerprint = obj.optString("fp", "chrome").ifBlank { "chrome" }
        )
        val name = obj.optString("ps", "").ifBlank { "VMess-$add" }
        return name to cfg
    }

    private fun parseTrojan(link: String): Pair<String, V2RayConfig>? {
        val parts = splitUri(link.substringAfter("://")) ?: return null
        val (userInfo, host, port, query, fragment) = parts
        if (userInfo.isBlank() || host.isBlank()) return null
        val transport = V2RayTransport.fromId(query["type"].orEmpty().ifBlank { "tcp" })
        val cfg = V2RayConfig(
            protocol = V2RayProtocol.TROJAN,
            address = host,
            port = port,
            idOrPassword = urlDecode(userInfo),
            transport = transport,
            header = query["headerType"].orEmpty().ifBlank { "none" },
            host = urlDecode(query["host"].orEmpty()),
            path = urlDecode(query["path"].orEmpty()),
            serviceName = urlDecode(query["serviceName"].orEmpty()),
            mode = query["mode"].orEmpty().ifBlank { if (transport == V2RayTransport.GRPC) "gun" else "auto" },
            security = query["security"].orEmpty().ifBlank { "tls" }.lowercase(),
            sni = urlDecode(query["sni"].orEmpty()),
            alpn = urlDecode(query["alpn"].orEmpty()),
            fingerprint = query["fp"].orEmpty().ifBlank { "chrome" },
            allowInsecure = query["allowInsecure"] == "1" || query["allowInsecure"].equals("true", true),
            publicKey = urlDecode(query["pbk"].orEmpty()),
            shortId = urlDecode(query["sid"].orEmpty()),
            spiderX = urlDecode(query["spx"].orEmpty())
        )
        return urlDecode(fragment).ifBlank { "Trojan-$host" } to cfg
    }

    private fun parseShadowsocks(link: String): Pair<String, V2RayConfig>? {
        var rest = link.substringAfter("://")
        val fragment = if ("#" in rest) {
            val f = rest.substringAfter("#")
            rest = rest.substringBefore("#")
            urlDecode(f)
        } else ""
        if ("?" in rest) {
            rest = rest.substringBefore("?")
        }
        val method: String
        val password: String
        val host: String
        val port: Int
        if ("@" in rest) {
            val userPart = rest.substringBefore("@")
            val hostPart = rest.substringAfter("@")
            val creds = if (":" in userPart && !looksLikeBase64(userPart)) {
                urlDecode(userPart)
            } else {
                decodeBase64Flexible(userPart) ?: urlDecode(userPart)
            }
            if (":" !in creds) return null
            method = creds.substringBefore(":")
            password = creds.substringAfter(":")
            val hp = parseHostPort(hostPart) ?: return null
            host = hp.first
            port = hp.second
        } else {
            val decoded = decodeBase64Flexible(rest) ?: return null
            if ("@" !in decoded || ":" !in decoded.substringBefore("@")) return null
            val creds = decoded.substringBefore("@")
            val hostPart = decoded.substringAfter("@")
            method = creds.substringBefore(":")
            password = creds.substringAfter(":")
            val hp = parseHostPort(hostPart) ?: return null
            host = hp.first
            port = hp.second
        }
        if (host.isBlank() || method.isBlank()) return null
        val cfg = V2RayConfig(
            protocol = V2RayProtocol.SHADOWSOCKS,
            address = host,
            port = port,
            method = method,
            idOrPassword = password,
            security = "none"
        )
        return fragment.ifBlank { "SS-$host" } to cfg
    }

    private fun parseProxyUri(link: String, protocol: V2RayProtocol): Pair<String, V2RayConfig>? {
        val isHttps = link.startsWith("https://", ignoreCase = true)
        val parts = splitUri(link.substringAfter("://")) ?: return null
        val (userInfo, host, port, _, fragment) = parts
        if (host.isBlank()) return null
        var user = ""
        var pass = ""
        if (userInfo.isNotBlank()) {
            val decoded = if (":" in userInfo) userInfo else decodeBase64Flexible(userInfo) ?: userInfo
            if (":" in decoded) {
                user = urlDecode(decoded.substringBefore(":"))
                pass = urlDecode(decoded.substringAfter(":"))
            } else {
                user = urlDecode(decoded)
            }
        }
        val cfg = V2RayConfig(
            protocol = protocol,
            address = host,
            port = port,
            user = user,
            pass = pass,
            security = if (isHttps) "tls" else "none"
        )
        return urlDecode(fragment).ifBlank { "${protocol.label}-$host" } to cfg
    }

    fun exportLink(name: String, cfg: V2RayConfig, includeCredentials: Boolean = true): String {
        val safeHost = formatHostForUri(cfg.address.trim())
        val encName = urlEncode(name.ifBlank { cfg.protocol.label })
        return when (cfg.protocol) {
            V2RayProtocol.CUSTOM -> if (includeCredentials) cfg.customJson else "{}"
            V2RayProtocol.VLESS -> {
                val id = if (includeCredentials) urlEncode(cfg.idOrPassword) else ""
                val params = mutableListOf<String>()
                params += "encryption=${urlEncode(cfg.encryption.ifBlank { "none" })}"
                params += "security=${urlEncode(cfg.security.ifBlank { "none" })}"
                params += "type=${urlEncode(cfg.transport.id)}"
                if (cfg.flow.isNotBlank() && cfg.flow != "none") params += "flow=${urlEncode(cfg.flow)}"
                if (cfg.header.isNotBlank() && cfg.header != "none") params += "headerType=${urlEncode(cfg.header)}"
                if (cfg.host.isNotBlank()) params += "host=${urlEncode(cfg.host)}"
                if (cfg.path.isNotBlank()) params += "path=${urlEncode(cfg.path)}"
                if (cfg.serviceName.isNotBlank()) params += "serviceName=${urlEncode(cfg.serviceName)}"
                if (cfg.mode.isNotBlank()) params += "mode=${urlEncode(cfg.mode)}"
                if (cfg.sni.isNotBlank()) params += "sni=${urlEncode(cfg.sni)}"
                if (cfg.alpn.isNotBlank()) params += "alpn=${urlEncode(cfg.alpn)}"
                if (cfg.fingerprint.isNotBlank()) params += "fp=${urlEncode(cfg.fingerprint)}"
                if (cfg.allowInsecure) params += "allowInsecure=1"
                if (cfg.publicKey.isNotBlank()) params += "pbk=${urlEncode(cfg.publicKey)}"
                if (cfg.shortId.isNotBlank()) params += "sid=${urlEncode(cfg.shortId)}"
                if (cfg.spiderX.isNotBlank()) params += "spx=${urlEncode(cfg.spiderX)}"
                "vless://$id@$safeHost:${cfg.port}?${params.joinToString("&")}#$encName"
            }
            V2RayProtocol.VMESS -> {
                val obj = JSONObject().apply {
                    put("v", "2")
                    put("ps", name)
                    put("add", cfg.address.trim())
                    put("port", cfg.port.toString())
                    put("id", if (includeCredentials) cfg.idOrPassword else "")
                    put("aid", cfg.alterId.toString())
                    put("scy", cfg.encryption.ifBlank { "auto" })
                    put("net", cfg.transport.id)
                    put("type", cfg.header.ifBlank { "none" })
                    put("host", cfg.host)
                    put("path", if (cfg.transport == V2RayTransport.GRPC) cfg.serviceName else cfg.path)
                    put("tls", if (cfg.security == "tls") "tls" else "")
                    put("sni", cfg.sni)
                    put("alpn", cfg.alpn)
                    put("fp", cfg.fingerprint)
                }
                "vmess://" + Base64.encodeToString(
                    obj.toString().toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                )
            }
            V2RayProtocol.TROJAN -> {
                val pass = if (includeCredentials) urlEncode(cfg.idOrPassword) else ""
                val params = mutableListOf<String>()
                params += "security=${urlEncode(cfg.security.ifBlank { "tls" })}"
                params += "type=${urlEncode(cfg.transport.id)}"
                if (cfg.header.isNotBlank() && cfg.header != "none") params += "headerType=${urlEncode(cfg.header)}"
                if (cfg.host.isNotBlank()) params += "host=${urlEncode(cfg.host)}"
                if (cfg.path.isNotBlank()) params += "path=${urlEncode(cfg.path)}"
                if (cfg.serviceName.isNotBlank()) params += "serviceName=${urlEncode(cfg.serviceName)}"
                if (cfg.mode.isNotBlank()) params += "mode=${urlEncode(cfg.mode)}"
                if (cfg.sni.isNotBlank()) params += "sni=${urlEncode(cfg.sni)}"
                if (cfg.alpn.isNotBlank()) params += "alpn=${urlEncode(cfg.alpn)}"
                if (cfg.fingerprint.isNotBlank()) params += "fp=${urlEncode(cfg.fingerprint)}"
                if (cfg.allowInsecure) params += "allowInsecure=1"
                if (cfg.publicKey.isNotBlank()) params += "pbk=${urlEncode(cfg.publicKey)}"
                if (cfg.shortId.isNotBlank()) params += "sid=${urlEncode(cfg.shortId)}"
                if (cfg.spiderX.isNotBlank()) params += "spx=${urlEncode(cfg.spiderX)}"
                "trojan://$pass@$safeHost:${cfg.port}?${params.joinToString("&")}#$encName"
            }
            V2RayProtocol.SHADOWSOCKS -> {
                val creds = if (includeCredentials) "${cfg.method}:${cfg.idOrPassword}" else "${cfg.method}:"
                val encoded = Base64.encodeToString(
                    creds.toByteArray(StandardCharsets.UTF_8),
                    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
                )
                "ss://$encoded@$safeHost:${cfg.port}#$encName"
            }
            V2RayProtocol.SOCKS -> {
                val auth = if (includeCredentials && cfg.user.isNotBlank()) {
                    "${urlEncode(cfg.user)}:${urlEncode(cfg.pass)}@"
                } else ""
                "socks://$auth$safeHost:${cfg.port}#$encName"
            }
            V2RayProtocol.HTTP -> {
                val auth = if (includeCredentials && cfg.user.isNotBlank()) {
                    "${urlEncode(cfg.user)}:${urlEncode(cfg.pass)}@"
                } else ""
                val scheme = if (cfg.security == "tls") "https" else "http"
                "$scheme://$auth$safeHost:${cfg.port}#$encName"
            }
        }
    }

    /**
     * Generates xray.json with SOCKS (UDP enabled) and HTTP inbounds.
     * Binds to 0.0.0.0 only when hotspot sharing is enabled; otherwise 127.0.0.1.
     * Intentionally omits geoip/geosite routing rules so no external data files are required.
     */
    fun buildXrayJson(cfg: V2RayConfig, settings: AppSettings): String {
        val listenAddr = if (settings.shareHotspot) "0.0.0.0" else "127.0.0.1"
        val inbounds = JSONArray().apply {
            put(JSONObject().apply {
                put("tag", "socks")
                put("port", settings.socksPort)
                put("listen", listenAddr)
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray().put("http").put("tls"))
                })
            })
            put(JSONObject().apply {
                put("tag", "http")
                put("port", settings.httpPort)
                put("listen", listenAddr)
                put("protocol", "http")
                put("settings", JSONObject())
            })
        }

        if (cfg.protocol == V2RayProtocol.CUSTOM && cfg.customJson.isNotBlank()) {
            val custom = JSONObject(cfg.customJson)
            if (!custom.has("inbounds")) custom.put("inbounds", inbounds)
            if (!custom.has("log")) custom.put("log", JSONObject().put("loglevel", "warning"))
            return custom.toString(2)
        }

        val outbound = buildOutbound(cfg)
        val directOutbound = JSONObject().apply {
            put("tag", "direct")
            put("protocol", "freedom")
        }
        val blockOutbound = JSONObject().apply {
            put("tag", "block")
            put("protocol", "blackhole")
        }

        return JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", inbounds)
            put("outbounds", JSONArray().put(outbound).put(directOutbound).put(blockOutbound))
        }.toString(2)
    }

    private fun buildOutbound(cfg: V2RayConfig): JSONObject {
        val outbound = JSONObject().apply { put("tag", "proxy") }
        when (cfg.protocol) {
            V2RayProtocol.VLESS -> {
                outbound.put("protocol", "vless")
                val userObj = JSONObject().apply {
                    put("id", cfg.idOrPassword.trim())
                    put("encryption", cfg.encryption.ifBlank { "none" })
                    if (cfg.flow.isNotBlank() && cfg.flow != "none") put("flow", cfg.flow)
                }
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(
                    JSONObject().apply {
                        put("address", cfg.address.trim())
                        put("port", cfg.port)
                        put("users", JSONArray().put(userObj))
                    }
                )))
                outbound.put("streamSettings", buildStreamSettings(cfg))
            }
            V2RayProtocol.VMESS -> {
                outbound.put("protocol", "vmess")
                val userObj = JSONObject().apply {
                    put("id", cfg.idOrPassword.trim())
                    put("alterId", cfg.alterId)
                    put("security", cfg.encryption.ifBlank { "auto" })
                }
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(
                    JSONObject().apply {
                        put("address", cfg.address.trim())
                        put("port", cfg.port)
                        put("users", JSONArray().put(userObj))
                    }
                )))
                outbound.put("streamSettings", buildStreamSettings(cfg))
            }
            V2RayProtocol.TROJAN -> {
                outbound.put("protocol", "trojan")
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(
                    JSONObject().apply {
                        put("address", cfg.address.trim())
                        put("port", cfg.port)
                        put("password", cfg.idOrPassword)
                    }
                )))
                outbound.put("streamSettings", buildStreamSettings(cfg))
            }
            V2RayProtocol.SHADOWSOCKS -> {
                outbound.put("protocol", "shadowsocks")
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(
                    JSONObject().apply {
                        put("address", cfg.address.trim())
                        put("port", cfg.port)
                        put("method", cfg.method)
                        put("password", cfg.idOrPassword)
                    }
                )))
            }
            V2RayProtocol.SOCKS -> {
                outbound.put("protocol", "socks")
                val server = JSONObject().apply {
                    put("address", cfg.address.trim())
                    put("port", cfg.port)
                    if (cfg.user.isNotBlank()) {
                        put("users", JSONArray().put(JSONObject().apply {
                            put("user", cfg.user)
                            put("pass", cfg.pass)
                        }))
                    }
                }
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(server)))
            }
            V2RayProtocol.HTTP -> {
                outbound.put("protocol", "http")
                val server = JSONObject().apply {
                    put("address", cfg.address.trim())
                    put("port", cfg.port)
                    if (cfg.user.isNotBlank()) {
                        put("users", JSONArray().put(JSONObject().apply {
                            put("user", cfg.user)
                            put("pass", cfg.pass)
                        }))
                    }
                }
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(server)))
                if (cfg.security == "tls") {
                    outbound.put("streamSettings", buildStreamSettings(cfg))
                }
            }
            V2RayProtocol.CUSTOM -> Unit
        }
        return outbound
    }

    private fun buildStreamSettings(cfg: V2RayConfig): JSONObject {
        val stream = JSONObject()
        stream.put("network", cfg.transport.id)
        stream.put("security", cfg.security.ifBlank { "none" })

        when (cfg.security) {
            "tls" -> {
                val tlsObj = JSONObject().apply {
                    if (cfg.sni.isNotBlank()) put("serverName", cfg.sni.trim())
                    put("allowInsecure", cfg.allowInsecure)
                    if (cfg.fingerprint.isNotBlank() && cfg.fingerprint != "none") {
                        put("fingerprint", cfg.fingerprint)
                    }
                    if (cfg.alpn.isNotBlank()) {
                        val arr = JSONArray()
                        cfg.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
                        if (arr.length() > 0) put("alpn", arr)
                    }
                }
                stream.put("tlsSettings", tlsObj)
            }
            "reality" -> {
                val realityObj = JSONObject().apply {
                    put("show", false)
                    if (cfg.sni.isNotBlank()) put("serverName", cfg.sni.trim())
                    if (cfg.fingerprint.isNotBlank() && cfg.fingerprint != "none") {
                        put("fingerprint", cfg.fingerprint)
                    }
                    put("publicKey", cfg.publicKey.trim())
                    put("shortId", cfg.shortId.trim())
                    if (cfg.spiderX.isNotBlank()) put("spiderX", cfg.spiderX.trim())
                }
                stream.put("realitySettings", realityObj)
            }
        }

        when (cfg.transport) {
            V2RayTransport.TCP -> {
                if (cfg.header == "http") {
                    val headers = JSONObject()
                    if (cfg.host.isNotBlank()) {
                        val hosts = JSONArray()
                        cfg.host.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { hosts.put(it) }
                        headers.put("Host", hosts)
                    }
                    val req = JSONObject().apply {
                        put("version", "1.1")
                        put("method", "GET")
                        put("path", JSONArray().put(cfg.path.ifBlank { "/" }))
                        put("headers", headers)
                    }
                    stream.put("tcpSettings", JSONObject().put("header", JSONObject().apply {
                        put("type", "http")
                        put("request", req)
                    }))
                }
            }
            V2RayTransport.WS -> {
                val ws = JSONObject().apply {
                    put("path", cfg.path.ifBlank { "/" })
                    if (cfg.host.isNotBlank()) {
                        put("headers", JSONObject().put("Host", cfg.host.trim()))
                    }
                }
                stream.put("wsSettings", ws)
            }
            V2RayTransport.GRPC -> {
                val grpc = JSONObject().apply {
                    put("serviceName", cfg.serviceName.ifBlank { cfg.path })
                    put("multiMode", cfg.mode == "multi")
                }
                stream.put("grpcSettings", grpc)
            }
            V2RayTransport.HTTPUPGRADE -> {
                val hu = JSONObject().apply {
                    put("path", cfg.path.ifBlank { "/" })
                    if (cfg.host.isNotBlank()) put("host", cfg.host.trim())
                }
                stream.put("httpupgradeSettings", hu)
            }
            V2RayTransport.XHTTP -> {
                val xh = JSONObject().apply {
                    put("path", cfg.path.ifBlank { "/" })
                    if (cfg.host.isNotBlank()) put("host", cfg.host.trim())
                    if (cfg.mode.isNotBlank()) put("mode", cfg.mode)
                }
                stream.put("xhttpSettings", xh)
            }
        }
        return stream
    }

    private data class UriParts(
        val userInfo: String,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val fragment: String
    )

    private fun splitUri(body: String): UriParts? {
        var remaining = body
        val fragment = if ("#" in remaining) {
            val f = remaining.substringAfter("#")
            remaining = remaining.substringBefore("#")
            f
        } else ""
        val queryMap = linkedMapOf<String, String>()
        if ("?" in remaining) {
            val qs = remaining.substringAfter("?")
            remaining = remaining.substringBefore("?")
            qs.split("&").forEach { pair ->
                if (pair.isNotBlank()) {
                    val k = pair.substringBefore("=")
                    val v = if ("=" in pair) pair.substringAfter("=") else ""
                    queryMap[k] = v
                }
            }
        }
        val userInfo: String
        val hostPart: String
        if ("@" in remaining) {
            userInfo = remaining.substringBeforeLast("@")
            hostPart = remaining.substringAfterLast("@")
        } else {
            userInfo = ""
            hostPart = remaining
        }
        val hp = parseHostPort(hostPart.substringBefore("/")) ?: return null
        return UriParts(userInfo, hp.first, hp.second, queryMap, fragment)
    }

    private fun parseHostPort(hostPort: String): Pair<String, Int>? {
        val clean = hostPort.trim()
        if (clean.isEmpty()) return null
        return if (clean.startsWith("[")) {
            val closeIdx = clean.indexOf(']')
            if (closeIdx <= 1) return null
            val host = clean.substring(1, closeIdx)
            val after = clean.substring(closeIdx + 1)
            val port = if (after.startsWith(":")) after.substring(1).toIntOrNull() else 443
            host to (port ?: 443).coerceIn(1, 65535)
        } else {
            val colonIdx = clean.lastIndexOf(':')
            if (colonIdx > 0) {
                val host = clean.substring(0, colonIdx)
                val port = clean.substring(colonIdx + 1).toIntOrNull() ?: 443
                host to port.coerceIn(1, 65535)
            } else {
                clean to 443
            }
        }
    }

    private fun formatHostForUri(host: String): String =
        if (":" in host && !host.startsWith("[")) "[$host]" else host

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun urlDecode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun looksLikeBase64(s: String): Boolean =
        s.matches(Regex("^[A-Za-z0-9+/=_-]{8,}$")) && !s.contains(":")

    private fun decodeBase64Flexible(input: String): String? {
        val clean = input.trim().replace("\n", "").replace("\r", "").replace("-", "+").replace("_", "/")
        val padded = when (clean.length % 4) {
            2 -> "$clean=="
            3 -> "$clean="
            else -> clean
        }
        return try {
            String(Base64.decode(padded, Base64.DEFAULT), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
