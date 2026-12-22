package com.example.util

/**
 * Handles SSH payload token substitution, [split] chunking, and the Payload Generator builder.
 */
object PayloadUtils {
    const val CHROME_ANDROID_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    val METHODS = listOf(
        "GET", "POST", "PUT", "HEAD", "CONNECT",
        "OPTIONS", "PATCH", "DELETE", "TRACE", "PROPFIND"
    )

    enum class InjectionMode(val label: String) {
        NORMAL("Normal"),
        FRONT_INJECT("Front inject"),
        BACK_INJECT("Back inject")
    }

    enum class SplitMode(val label: String) {
        NORMAL("Normal"),
        SPLIT("Split"),
        DOUBLE_REQUEST("Double request")
    }

    data class GeneratorOptions(
        val host: String = "",
        val method: String = "GET",
        val injection: InjectionMode = InjectionMode.NORMAL,
        val split: SplitMode = SplitMode.NORMAL,
        val frontQuery: Boolean = false,
        val backQuery: Boolean = false,
        val onlineHost: Boolean = false,
        val reverseProxy: Boolean = false,
        val userAgent: Boolean = false,
        val webSocket: Boolean = true,
        val keepAlive: Boolean = false
    )

    /**
     * Replaces tokens and splits the payload by [split] so chunks can be sent 150ms apart.
     */
    fun resolvePayloadParts(
        rawPayload: String,
        sshHost: String,
        sshPort: Int,
        edgeHost: String = "",
        sni: String = "",
        path: String = "/"
    ): List<String> {
        val hostPort = "$sshHost:$sshPort"
        val resolvedHost = edgeHost.ifBlank { sshHost }
        val resolvedPath = path.ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
        val expanded = rawPayload
            .replace("\\r", "\r")
            .replace("\\n", "\n")
            .replace("[host_port]", hostPort, ignoreCase = true)
            .replace("[edge_host]", resolvedHost, ignoreCase = true)
            .replace("[sni]", sni.ifBlank { resolvedHost }, ignoreCase = true)
            .replace("[path]", resolvedPath, ignoreCase = true)
            .replace("[host]", sshHost, ignoreCase = true)
            .replace("[port]", sshPort.toString(), ignoreCase = true)
            .replace("[protocol]", "HTTP/1.1", ignoreCase = true)
            .replace("[ua]", CHROME_ANDROID_UA, ignoreCase = true)
            .replace("[crlf]", "\r\n", ignoreCase = true)
            .replace("[cr]", "\r", ignoreCase = true)
            .replace("[lf]", "\n", ignoreCase = true)

        return expanded.split(Regex("\\[split]", RegexOption.IGNORE_CASE))
            .filter { it.isNotEmpty() }
    }

    fun generatePayload(options: GeneratorOptions): String {
        val bugHost = options.host.trim().ifBlank { "example.com" }
        val target = buildString {
            if (options.frontQuery) append("$bugHost@")
            append("[host_port]")
            if (options.backQuery) append("@$bugHost")
        }

        val headers = buildString {
            append("Host: $bugHost[crlf]")
            if (options.onlineHost) {
                append("X-Online-Host: $bugHost[crlf]")
            }
            if (options.reverseProxy) {
                append("X-Forward-Host: $bugHost[crlf]")
                append("X-Forwarded-For: $bugHost[crlf]")
            }
            if (options.userAgent) {
                append("User-Agent: [ua][crlf]")
            }
            if (options.webSocket) {
                append("Upgrade: websocket[crlf]")
                append("Connection: Upgrade[crlf]")
            } else if (options.keepAlive) {
                append("Connection: Keep-Alive[crlf]")
            }
        }

        val mainReq = "${options.method} / [protocol][crlf]$headers[crlf]"
        val connectReq = "CONNECT $target [protocol][crlf]"

        val base = when (options.injection) {
            InjectionMode.NORMAL -> {
                if (options.method == "CONNECT") {
                    "CONNECT $target [protocol][crlf]$headers[crlf]"
                } else {
                    "${options.method} / [protocol][crlf]$headers[crlf]"
                }
            }
            InjectionMode.FRONT_INJECT -> "${mainReq}$connectReq[crlf]"
            InjectionMode.BACK_INJECT -> "$connectReq[crlf]${mainReq}"
        }

        return when (options.split) {
            SplitMode.NORMAL -> base
            SplitMode.SPLIT -> {
                if (options.injection == InjectionMode.FRONT_INJECT) {
                    "${mainReq}[split]$connectReq[crlf]"
                } else if (options.injection == InjectionMode.BACK_INJECT) {
                    "$connectReq[crlf][split]${mainReq}"
                } else {
                    "${options.method} / [protocol][crlf][split]$headers[crlf]"
                }
            }
            SplitMode.DOUBLE_REQUEST -> "$base[split]$base"
        }
    }
}
