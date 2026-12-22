package com.example.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection

/**
 * Low-level HTTP/HTTPS networking client for MyTunnel Cloud & diagnostics.
 * - Enforces HTTPS by default and rejects insecure HTTP unless allowInsecureDevHttp is explicitly enabled.
 * - Blocks private/loopback IP literals unless allowInsecureDevHttp is explicitly enabled.
 * - Captures DNS, TLS, status code, duration, content type, and auth outcome without logging secrets.
 */
class CloudApiClient {

    data class ApiCallResponse(
        val httpCode: Int,
        val body: String,
        val contentType: String,
        val json: JSONObject?,
        val diagnostics: CloudDiagnosticReport
    )

    suspend fun request(
        server: CloudServerProfile,
        endpointPath: String,
        method: String = "GET",
        jsonBody: JSONObject? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000
    ): Result<ApiCallResponse> = withContext(Dispatchers.IO) {
        val baseUrl = server.url.trim().trimEnd('/')
        val fullUrlStr = if (endpointPath.startsWith("http://", true) || endpointPath.startsWith("https://", true)) {
            endpointPath
        } else {
            val cleanPath = if (endpointPath.startsWith("/")) endpointPath else "/$endpointPath"
            "$baseUrl$cleanPath"
        }

        val parsedUrl = try {
            URL(fullUrlStr)
        } catch (e: Exception) {
            return@withContext Result.failure(
                IllegalArgumentException("Invalid cloud server URL")
            )
        }

        val scheme = parsedUrl.protocol.lowercase()
        if (scheme != "https" && !(scheme == "http" && server.allowInsecureDevHttp)) {
            val diag = CloudDiagnosticReport(
                serverDomain = parsedUrl.host.orEmpty().ifBlank { server.url },
                dnsResult = "Skipped",
                tlsResult = "Blocked (non-HTTPS scheme)",
                endpointContacted = "$method ${parsedUrl.path}",
                schemaValidationResult = "Blocked",
                authResult = "Blocked",
                lastSuccessfulRequestMillis = server.lastSuccessfulConnectionMillis,
                errorSummary = CloudErrorCode.INSECURE_TRANSPORT.defaultMessage
            )
            return@withContext Result.failure(CloudRequestException(CloudErrorCode.INSECURE_TRANSPORT, diag))
        }
        val host = parsedUrl.host.orEmpty()
        if (host.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing server host"))
        }

        val startMs = System.currentTimeMillis()
        var dnsResult = "Not resolved"
        var tlsResult = if (scheme == "https") "Pending" else "HTTP (dev mode)"

        val resolvedAddrs = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            val diag = CloudDiagnosticReport(
                serverDomain = host,
                dnsResult = "Failed (${e.javaClass.simpleName})",
                tlsResult = "Skipped",
                endpointContacted = "$method ${parsedUrl.path}",
                durationMs = System.currentTimeMillis() - startMs,
                schemaValidationResult = "Skipped",
                authResult = "Not reached",
                lastSuccessfulRequestMillis = server.lastSuccessfulConnectionMillis,
                errorSummary = "DNS resolution failed"
            )
            return@withContext Result.failure(CloudRequestException(CloudErrorCode.SERVER_UNAVAILABLE, diag))
        }

        val anyPrivateOrLoopback = resolvedAddrs.any {
            it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress
        }
        if (anyPrivateOrLoopback && !server.allowInsecureDevHttp) {
            val diag = CloudDiagnosticReport(
                serverDomain = host,
                dnsResult = "Blocked private/loopback address (${resolvedAddrs.size} record(s))",
                tlsResult = "Skipped",
                endpointContacted = "$method ${parsedUrl.path}",
                durationMs = System.currentTimeMillis() - startMs,
                schemaValidationResult = "Blocked",
                authResult = "Blocked",
                lastSuccessfulRequestMillis = server.lastSuccessfulConnectionMillis,
                errorSummary = "Private or local addresses require explicit dev HTTP mode"
            )
            return@withContext Result.failure(CloudRequestException(CloudErrorCode.INSECURE_TRANSPORT, diag))
        }
        dnsResult = "Resolved (${resolvedAddrs.size} record(s))"

        var attempts = 0
        val maxAttempts = if (method == "GET") 2 else 1
        var lastError: Exception? = null

        while (attempts < maxAttempts) {
            attempts++
            var conn: HttpURLConnection? = null
            try {
                conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    instanceFollowRedirects = false
                    requestMethod = method
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                    if (server.bearerToken.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${server.bearerToken.trim()}")
                    }
                    extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                    if (jsonBody != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                }

                if (jsonBody != null) {
                    val bytes = jsonBody.toString().toByteArray(StandardCharsets.UTF_8)
                    conn.outputStream.use { it.write(bytes) }
                }

                val statusCode = conn.responseCode
                val contentType = conn.contentType ?: "unknown"
                if (conn is HttpsURLConnection) {
                    tlsResult = extractTlsSummary(conn)
                }

                val stream = if (statusCode in 200..399) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                    val maxChars = 512 * 1024
                    val sb = StringBuilder()
                    val buf = CharArray(4096)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1 && sb.length < maxChars) {
                        sb.append(buf, 0, n.coerceAtMost(maxChars - sb.length))
                    }
                    sb.toString()
                }.orEmpty()

                val parsedJson = try {
                    if (body.trim().startsWith("{")) JSONObject(body) else null
                } catch (_: Exception) {
                    null
                }

                val schemaStatus = when {
                    parsedJson != null -> "Valid JSON object"
                    body.isBlank() -> "Empty body"
                    else -> "Non-JSON response"
                }
                val authStatus = when {
                    statusCode == 401 || statusCode == 403 -> "Rejected (HTTP $statusCode)"
                    server.bearerToken.isNotBlank() -> "Bearer token sent"
                    else -> "Public / no token"
                }
                val successTs = if (statusCode in 200..299) {
                    System.currentTimeMillis()
                } else {
                    server.lastSuccessfulConnectionMillis
                }
                val diag = CloudDiagnosticReport(
                    serverDomain = host,
                    dnsResult = dnsResult,
                    tlsResult = tlsResult,
                    httpStatusCode = statusCode,
                    endpointContacted = "$method ${parsedUrl.path}",
                    durationMs = System.currentTimeMillis() - startMs,
                    responseContentType = contentType,
                    schemaValidationResult = schemaStatus,
                    authResult = authStatus,
                    lastSuccessfulRequestMillis = successTs
                )

                return@withContext Result.success(
                    ApiCallResponse(
                        httpCode = statusCode,
                        body = body,
                        contentType = contentType,
                        json = parsedJson,
                        diagnostics = diag
                    )
                )
            } catch (e: Exception) {
                lastError = e
                if (conn is HttpsURLConnection && e is javax.net.ssl.SSLException) {
                    tlsResult = "TLS failed (${e.javaClass.simpleName})"
                    break
                }
            } finally {
                conn?.disconnect()
            }
        }

        val failDiag = CloudDiagnosticReport(
            serverDomain = host,
            dnsResult = dnsResult,
            tlsResult = tlsResult,
            endpointContacted = "$method ${parsedUrl.path}",
            durationMs = System.currentTimeMillis() - startMs,
            schemaValidationResult = "No response",
            authResult = "Not verified",
            lastSuccessfulRequestMillis = server.lastSuccessfulConnectionMillis,
            errorSummary = lastError?.javaClass?.simpleName ?: "Network error"
        )
        Result.failure(CloudRequestException(CloudErrorCode.SERVER_UNAVAILABLE, failDiag))
    }

    private fun extractTlsSummary(conn: HttpsURLConnection): String {
        return try {
            val cipher = conn.cipherSuite ?: "unknown-cipher"
            val cert = conn.serverCertificates?.firstOrNull() as? X509Certificate
            val subject = cert?.subjectX500Principal?.name?.substringBefore(",") ?: "verified cert"
            "Verified ($cipher · $subject)"
        } catch (_: Exception) {
            "Verified HTTPS"
        }
    }
}

class CloudRequestException(
    val errorCode: CloudErrorCode,
    val diagnostics: CloudDiagnosticReport
) : Exception(errorCode.defaultMessage)
