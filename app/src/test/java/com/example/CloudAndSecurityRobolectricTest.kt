package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.CloudApiClient
import com.example.cloud.CloudConfigRepository
import com.example.cloud.CloudCryptoManager
import com.example.cloud.CloudErrorCode
import com.example.cloud.CloudExportOptions
import com.example.cloud.CloudProviderType
import com.example.cloud.CloudResult
import com.example.cloud.CloudServerProfile
import com.example.cloud.CloudService
import com.example.cloud.OneSSHCompatibilityProvider
import com.example.data.ImportExportManager
import com.example.data.ProfileJsonCodec
import com.example.model.FrontedTlsUnderlying
import com.example.model.ProfileLockFlags
import com.example.model.ProfileType
import com.example.model.TunnelProfile
import com.example.model.V2RayConfig
import com.example.model.V2RayProtocol
import com.example.util.AppIntegrityCheck
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudAndSecurityRobolectricTest {

    @Test
    fun `crypto manager encrypts decrypts with unique nonces and rejects tampering`() {
        val plaintext = """{"hello":"mytunnel","secret":"top-secret"}"""
        val flags = ProfileLockFlags(
            hideCredentials = true,
            disableEditing = true,
            disableSharing = false,
            requireMobileData = true
        )
        val enc1 = JSONObject(
            CloudCryptoManager.encryptWithPasswordSigned(
                plaintext = plaintext,
                password = "strong-password-123",
                note = "team",
                expiresAtMillis = System.currentTimeMillis() + 60_000L,
                lockFlags = flags,
                allowedDeviceIds = listOf("mt-dev-1")
            )
        )
        val enc2 = JSONObject(
            CloudCryptoManager.encryptWithPasswordSigned(
                plaintext = plaintext,
                password = "strong-password-123",
                note = "team",
                expiresAtMillis = System.currentTimeMillis() + 60_000L,
                lockFlags = flags,
                allowedDeviceIds = listOf("mt-dev-1")
            )
        )

        assertTrue(enc1.getString("iv") != enc2.getString("iv"))
        assertEquals(plaintext, CloudCryptoManager.decryptWithPasswordSigned(enc1, "strong-password-123"))

        // Tamper lock flag -> HMAC verification must throw SecurityException
        val tampered = JSONObject(enc1.toString()).apply { put("disableEdit", false) }
        var threw = false
        try {
            CloudCryptoManager.decryptWithPasswordSigned(tampered, "strong-password-123")
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException on tampered envelope", threw)

        // Wrong password -> throws SecurityException
        var wrongPass = false
        try {
            CloudCryptoManager.decryptWithPasswordSigned(enc1, "wrong")
        } catch (_: SecurityException) {
            wrongPass = true
        }
        assertTrue("Expected SecurityException on wrong password", wrongPass)
    }

    @Test
    fun `locked export mytunnel-lock enforces flags expiry and device allowlist`() {
        val profile = TunnelProfile(
            type = ProfileType.FRONTED_TLS,
            name = "CDN Fronted",
            frontedEdgeHost = "104.16.0.1",
            frontedDecoySni = "cdn.allowed.example",
            frontedBackendHost = "origin.internal.example",
            frontedPort = 443,
            frontedPath = "/ws",
            frontedUnderlying = FrontedTlsUnderlying.SSH_WS,
            username = "alice",
            password = "secret-password"
        )
        val flags = ProfileLockFlags(
            hideCredentials = true,
            disableEditing = true,
            disableSharing = true,
            requireMobileData = true
        )

        val shareLink = ImportExportManager.buildShareLink(
            profile = profile,
            includeCredentials = true,
            password = "lock-pass",
            note = "valid-7d",
            expiresAtMillis = System.currentTimeMillis() + 3600_000L,
            lockFlags = flags
        )
        assertTrue(shareLink.startsWith("mytunnel-lock://"))

        val needsPw = ImportExportManager.parseImportText(shareLink, password = null)
        assertTrue(needsPw is ImportExportManager.ImportResult.NeedsPassword)

        val ok = ImportExportManager.parseImportText(shareLink, password = "lock-pass")
        assertTrue(ok is ImportExportManager.ImportResult.Success)
        val imported = (ok as ImportExportManager.ImportResult.Success).info.profiles.single()
        assertTrue(imported.isLocked)
        assertEquals(flags, imported.lockFlags)
        assertEquals("valid-7d", imported.profileNote)
        assertEquals(ProfileType.FRONTED_TLS, imported.type)

        // Expired check
        val expiredContent = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = true,
            password = null,
            expiresAtMillis = System.currentTimeMillis() - 10_000L
        )
        val expResult = ImportExportManager.parseImportText(expiredContent)
        assertEquals(
            ImportExportManager.ImportResult.Error("This profile has expired"),
            expResult
        )

        // Device allowlist check
        val devLocked = ImportExportManager.exportProfileContent(
            profile = profile,
            includeCredentials = true,
            allowedDeviceIds = listOf("mt-allowed-device")
        )
        val deniedResult = ImportExportManager.parseImportText(devLocked, currentDeviceId = "mt-other-device")
        assertEquals(
            ImportExportManager.ImportResult.Error("Device not authorised"),
            deniedResult
        )
    }

    @Test
    fun `fronted tls profile maps decoy sni backend host and preserves codec fields`() {
        val profile = TunnelProfile(
            type = ProfileType.FRONTED_TLS,
            name = "V2Ray Fronted",
            frontedEdgeHost = "104.16.10.20",
            frontedDecoySni = "decoy.cdn.example",
            frontedBackendHost = "ws.real-origin.example",
            frontedPort = 443,
            frontedPath = "edge-ws",
            frontedUnderlying = FrontedTlsUnderlying.V2RAY_WS,
            v2rayConfig = V2RayConfig(
                protocol = V2RayProtocol.VLESS,
                idOrPassword = "11111111-1111-1111-1111-111111111111"
            ),
            isLocked = true,
            lockFlags = ProfileLockFlags(hideCredentials = true),
            cloudConfigCode = "AbCd1234"
        )
        assertTrue(profile.usesV2RayEngine())
        val effective = profile.effectiveV2RayConfigForEngine()
        assertEquals("104.16.10.20", effective.address)
        assertEquals("decoy.cdn.example", effective.sni)
        assertEquals("ws.real-origin.example", effective.host)
        assertEquals("/edge-ws", effective.path)
        assertEquals("tls", effective.security)
        assertFalse(effective.allowInsecure)

        val decoded = ProfileJsonCodec.decodeProfile(ProfileJsonCodec.encodeProfile(profile))
        assertEquals(profile.frontedEdgeHost, decoded.frontedEdgeHost)
        assertEquals(profile.frontedDecoySni, decoded.frontedDecoySni)
        assertEquals(profile.frontedBackendHost, decoded.frontedBackendHost)
        assertEquals(profile.cloudConfigCode, decoded.cloudConfigCode)
        assertEquals(profile.lockFlags, decoded.lockFlags)
    }

    @Test
    fun `oneshh compatibility provider is strictly disabled by default`() = runTest {
        val server = CloudServerProfile(
            id = "oneshh",
            name = "OneSSH Compat",
            url = "",
            providerType = CloudProviderType.ONESSH_COMPAT,
            specAuthorized = false
        )
        val provider = OneSSHCompatibilityProvider(server)
        val testRes = provider.testConnection()
        val importRes = provider.importConfig("M6ytw37R")
        val exportRes = provider.exportConfig(TunnelProfile())
        val statusRes = provider.getConfigStatus("M6ytw37R")

        listOf(testRes, importRes, exportRes, statusRes).forEach { r ->
            assertTrue(r is CloudResult.Error)
            assertEquals(CloudErrorCode.PROVIDER_DISABLED, (r as CloudResult.Error).code)
        }
    }

    @Test
    fun `mytunnel cloud service integrates upload import error cases and redacts secrets in diagnostics`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = mutableMapOf<String, JSONObject>()
        val secretToken = "super-secret-bearer-token-999"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/health") { ex ->
            val resp = JSONObject().apply {
                put("status", "ok")
                put("serverName", "Local Test Cloud")
                put("version", "1.0.0")
                put("configCount", store.size)
                put("authRequired", true)
                put("serverTimeMillis", System.currentTimeMillis())
            }.toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/api/configs") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer $secretToken") {
                val err = """{"error":"Unauthorized"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(401, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            if (ex.requestMethod == "POST") {
                val req = JSONObject(ex.requestBody.bufferedReader().readText())
                val code = "TstCd123"
                store[code] = req
                val resp = JSONObject().apply {
                    put("code", code)
                    put("id", code)
                    put("sharePath", "/api/configs/$code")
                    put("signature", "signed-sig-b64")
                    put("expiresAtMillis", req.optLong("expiresAtMillis", 0L))
                }.toString().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(201, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
            }
        }
        server.createContext("/api/configs/") { ex ->
            val path = ex.requestURI.path.removePrefix("/api/configs/")
            when (path) {
                "TstCd123" -> {
                    val saved = store["TstCd123"]!!
                    val resp = JSONObject(saved.toString()).apply {
                        put("code", "TstCd123")
                        put("signature", "signed-sig-b64")
                        put("serverTimeMillis", System.currentTimeMillis())
                    }.toString().toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                "EXPIRED1" -> {
                    val err = """{"error":"Configuration expired"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(410, err.size.toLong())
                    ex.responseBody.use { it.write(err) }
                }
                "BADSIG01" -> {
                    val resp = JSONObject().apply {
                        put("code", "BADSIG01")
                        put("payloadJson", "{}")
                        put("signature", "")
                    }.toString().toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                "DEVLOCK1" -> {
                    val resp = JSONObject().apply {
                        put("code", "DEVLOCK1")
                        put("payloadJson", "{}")
                        put("signature", "sig")
                        put("allowedDeviceIds", JSONArray(listOf("mt-some-other-device")))
                    }.toString().toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                else -> {
                    val err = """{"error":"Not found"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(404, err.size.toLong())
                    ex.responseBody.use { it.write(err) }
                }
            }
        }
        server.start()
        try {
            val port = server.address.port
            val cloudRepo = CloudConfigRepository(context)
            cloudRepo.clearAll()
            val serverProfile = CloudServerProfile(
                id = "srv-1",
                name = "Local Loopback",
                url = "http://127.0.0.1:$port",
                providerType = CloudProviderType.MYTUNNEL,
                bearerToken = secretToken,
                allowInsecureDevHttp = true,
                isActive = true
            )
            cloudRepo.upsertServer(serverProfile, makeActive = true)
            val service = CloudService(cloudRepo, CloudApiClient())

            // 1. Test Connection
            val tested = service.testConnection("srv-1")
            assertTrue(tested is CloudResult.ConnectionTested)
            val diagText = service.diagnostics.value.toRedactedReportText()
            assertFalse("Bearer token must be redacted from diagnostics", diagText.contains(secretToken))

            // 2. Upload Encrypted Profile
            val prof = TunnelProfile(
                type = ProfileType.SSH,
                name = "Cloud SSH",
                sshHost = "vpn.example.com",
                username = "bob",
                password = "bob-secret-password"
            )
            val uploaded = service.exportProfile(
                prof,
                CloudExportOptions(
                    includeCredentials = true,
                    password = "export-pw",
                    note = "from-test",
                    expiresAtMillis = System.currentTimeMillis() + 60_000L,
                    lockFlags = ProfileLockFlags(disableEditing = true, hideCredentials = true)
                )
            )
            assertTrue(uploaded is CloudResult.ConfigUploaded)
            assertEquals("TstCd123", (uploaded as CloudResult.ConfigUploaded).code)

            // 3. Import by Code + Decrypt
            val fetched = service.importByCode("TstCd123")
            assertTrue(fetched is CloudResult.ConfigImported)
            val decoded = service.decodeAndApplyEnvelope(fetched as CloudResult.ConfigImported, serverProfile, "export-pw")
            assertTrue(decoded.isSuccess)
            val applied = decoded.getOrThrow().profiles.single()
            assertEquals("TstCd123", applied.cloudConfigCode)
            assertTrue(applied.lockFlags.disableEditing)
            assertTrue(applied.lockFlags.hideCredentials)

            // 4. Error modes: invalid format, 404, expired, missing signature, unauthorised device
            val invalid = service.importByCode("!")
            assertEquals(CloudErrorCode.INVALID_CODE, (invalid as CloudResult.Error).code)

            val notFound = service.importByCode("MISSING9")
            assertEquals(CloudErrorCode.NOT_FOUND, (notFound as CloudResult.Error).code)

            val expired = service.importByCode("EXPIRED1")
            assertEquals(CloudErrorCode.EXPIRED, (expired as CloudResult.Error).code)

            val badSig = service.importByCode("BADSIG01")
            assertEquals(CloudErrorCode.INVALID_SIGNATURE, (badSig as CloudResult.Error).code)

            val devDenied = service.importByCode("DEVLOCK1")
            assertEquals(CloudErrorCode.DEVICE_NOT_AUTHORISED, (devDenied as CloudResult.Error).code)

            // 5. HTTPS enforcement check when allowInsecureDevHttp = false
            val insecureProfile = serverProfile.copy(id = "srv-https", allowInsecureDevHttp = false)
            cloudRepo.upsertServer(insecureProfile, makeActive = true)
            val httpsBlocked = service.testConnection("srv-https")
            assertEquals(CloudErrorCode.INSECURE_TRANSPORT, (httpsBlocked as CloudResult.Error).code)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `app integrity check skips enforcement in debug builds`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val status = AppIntegrityCheck.verify(context)
        assertTrue(status.isValid)
    }
}
