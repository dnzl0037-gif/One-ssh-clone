package com.example.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.model.ImportedConfigInfo
import com.example.model.ProfileType
import com.example.model.TunnelProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Handles import/export via clipboard, .mytunnel files, share links,
 * optional password-protected AES-GCM envelopes, and HTTPS-only cloud URLs.
 */
object ImportExportManager {

    sealed class ImportResult {
        data class Success(val info: ImportedConfigInfo) : ImportResult()
        data class NeedsPassword(val envelope: JSONObject, val note: String, val expiresAtMillis: Long?) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun readClipboard(context: Context): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun exportProfileContent(
        profile: TunnelProfile,
        includeCredentials: Boolean,
        password: String? = null,
        note: String = "",
        expiresAtMillis: Long? = null
    ): String {
        val inner = JSONObject().apply {
            put("fmt", "mytunnel")
            put("v", 1)
            put("enc", false)
            if (note.isNotBlank()) put("note", note.trim())
            if (expiresAtMillis != null && expiresAtMillis > 0L) put("exp", expiresAtMillis)
            put("profiles", JSONArray().put(ProfileJsonCodec.encodeProfile(profile, includeCredentials)))
        }.toString(2)

        return if (!password.isNullOrBlank()) {
            CryptoStorage.encryptWithPassword(inner, password, note, expiresAtMillis)
        } else {
            inner
        }
    }

    fun parseImportText(rawText: String, password: String? = null): ImportResult {
        val text = rawText.trim()
        if (text.isEmpty()) return ImportResult.Error("Nothing to import")

        // Check if it's a JSON envelope or custom Xray JSON
        if (text.startsWith("{")) {
            return try {
                val obj = JSONObject(text)
                if (obj.optString("fmt") == "mytunnel") {
                    val exp = obj.optLong("exp", 0L).takeIf { it > 0L }
                    val note = obj.optString("note", "")
                    if (exp != null && System.currentTimeMillis() > exp) {
                        return ImportResult.Error("This config file has expired")
                    }
                    if (obj.optBoolean("enc", false)) {
                        if (password.isNullOrBlank()) {
                            return ImportResult.NeedsPassword(obj, note, exp)
                        }
                        val decrypted = try {
                            CryptoStorage.decryptWithPassword(obj, password)
                        } catch (_: Exception) {
                            return ImportResult.Error("Wrong config password")
                        }
                        return parseImportText(decrypted)
                    }
                    val profilesArr = obj.optJSONArray("profiles")
                    val list = mutableListOf<TunnelProfile>()
                    if (profilesArr != null) {
                        for (i in 0 until profilesArr.length()) {
                            profilesArr.optJSONObject(i)?.let {
                                list += ProfileJsonCodec.decodeProfile(it)
                            }
                        }
                    } else if (obj.has("type")) {
                        list += ProfileJsonCodec.decodeProfile(obj)
                    }
                    if (list.isEmpty()) {
                        ImportResult.Error("No valid profiles found in file")
                    } else {
                        ImportResult.Success(ImportedConfigInfo(list, note, exp))
                    }
                } else if (obj.has("outbounds") || obj.has("inbounds")) {
                    val parsed = V2RayParser.parseLink(text)
                        ?: return ImportResult.Error("Invalid Xray JSON configuration")
                    val profile = TunnelProfile(
                        type = ProfileType.V2RAY,
                        name = parsed.first,
                        v2rayLink = text,
                        v2rayConfig = parsed.second
                    )
                    ImportResult.Success(ImportedConfigInfo(listOf(profile)))
                } else if (obj.has("type") && (obj.has("sshHost") || obj.has("v2rayConfig"))) {
                    ImportResult.Success(ImportedConfigInfo(listOf(ProfileJsonCodec.decodeProfile(obj))))
                } else {
                    ImportResult.Error("Unrecognized JSON format")
                }
            } catch (e: Exception) {
                ImportResult.Error("Invalid config format: ${e.message ?: "parse error"}")
            }
        }

        // Check mytunnel:// deep link
        if (text.startsWith("mytunnel://", ignoreCase = true)) {
            val payload = text.substringAfter("://").trim()
            val decoded = try {
                val clean = payload.replace("-", "+").replace("_", "/")
                val pad = when (clean.length % 4) { 2 -> "$clean=="; 3 -> "$clean="; else -> clean }
                String(android.util.Base64.decode(pad, android.util.Base64.DEFAULT), StandardCharsets.UTF_8)
            } catch (_: Exception) {
                return ImportResult.Error("Invalid mytunnel:// link")
            }
            return parseImportText(decoded, password)
        }

        // Check V2Ray share links (supports multi-line lists)
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val imported = mutableListOf<TunnelProfile>()
        for (line in lines) {
            val parsed = V2RayParser.parseLink(line) ?: continue
            imported += TunnelProfile(
                type = ProfileType.V2RAY,
                name = parsed.first,
                v2rayLink = line,
                v2rayConfig = parsed.second
            )
        }
        return if (imported.isNotEmpty()) {
            ImportResult.Success(ImportedConfigInfo(imported))
        } else {
            ImportResult.Error("Paste a valid V2Ray link or .mytunnel config")
        }
    }

    fun readUriText(context: Context, uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val maxBytes = 1024 * 1024 // 1 MB safety cap
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buf, total, maxBytes - total)
                if (read <= 0) break
                total += read
            }
            String(buf, 0, total, StandardCharsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Saves to Download/MyTunnel/<name>.mytunnel using MediaStore on Android 10+.
     * Falls back to clipboard if storage write fails.
     */
    fun saveMyTunnelFile(context: Context, profileName: String, content: String): String {
        val safeName = profileName
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifBlank { "profile" }
            .take(48)
        val fileName = "$safeName.mytunnel"

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MyTunnel")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Cannot create download entry")
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(StandardCharsets.UTF_8))
                } ?: throw IllegalStateException("Cannot open output stream")
                "Saved to Download/MyTunnel/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "MyTunnel"
                )
                if (!dir.exists()) dir.mkdirs()
                File(dir, fileName).writeText(content, StandardCharsets.UTF_8)
                "Saved to Download/MyTunnel/$fileName"
            }
        } catch (_: Exception) {
            copyToClipboard(context, "MyTunnel Config", content)
            "Storage unavailable — copied config to clipboard"
        }
    }

    fun shareText(context: Context, title: String, content: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, content)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Share $title").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    /**
     * Fetches a config from a user-configured HTTPS URL only, rejecting private/loopback addresses.
     */
    suspend fun fetchFromHttpsUrl(urlStr: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val trimmed = urlStr.trim()
            val url = URL(trimmed)
            if (!url.protocol.equals("https", ignoreCase = true)) {
                return@withContext Result.failure(IllegalArgumentException("Only HTTPS URLs are allowed"))
            }
            val host = url.host
            if (host.isNullOrBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Invalid server URL"))
            }
            val addr = InetAddress.getByName(host)
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) {
                return@withContext Result.failure(IllegalArgumentException("Private or local addresses are blocked"))
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json, text/plain")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return@withContext Result.failure(IllegalStateException("Server returned HTTP $code"))
                }
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                    val maxChars = 512 * 1024
                    val sb = StringBuilder()
                    val buf = CharArray(4096)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1 && sb.length < maxChars) {
                        sb.append(buf, 0, n.coerceAtMost(maxChars - sb.length))
                    }
                    sb.toString()
                }
                Result.success(body)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
