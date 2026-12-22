package com.example.cloud

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.model.ProfileLockFlags
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic operations for MyTunnel Cloud & locked configs:
 * - Android Keystore AES-256-GCM encryption/decryption for local state & cloud records
 * - PBKDF2-SHA256 + AES-256-GCM with unique random 12-byte nonce per encryption
 * - HMAC-SHA256 integrity signing and constant-time signature verification
 */
object CloudCryptoManager {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val CLOUD_KEY_ALIAS = "mytunnel_cloud_aes_key"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128

    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_LENGTH = 16

    private val secureRandom = SecureRandom()

    @Volatile
    private var jvmFallbackKey: SecretKey? = null

    @Synchronized
    private fun getOrCreateKeystoreKey(): SecretKey {
        return try {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = keyStore.getKey(CLOUD_KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                CLOUD_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            generator.generateKey()
        } catch (_: Exception) {
            jvmFallbackKey ?: KeyGenerator.getInstance("AES").apply {
                init(256, secureRandom)
            }.generateKey().also { jvmFallbackKey = it }
        }
    }

    fun encryptLocalState(plaintext: String): ByteArray {
        val key = getOrCreateKeystoreKey()
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val out = ByteArray(1 + iv.size + ct.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
        return out
    }

    fun decryptLocalState(blob: ByteArray): String? {
        if (blob.size < 1 + GCM_IV_LENGTH + 16) return null
        return try {
            val ivLen = blob[0].toInt() and 0xFF
            if (ivLen !in 12..16 || blob.size <= 1 + ivLen) return null
            val iv = blob.copyOfRange(1, 1 + ivLen)
            val ct = blob.copyOfRange(1 + ivLen, blob.size)
            val key = getOrCreateKeystoreKey()
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encrypts a payload using PBKDF2-SHA256 + AES-256-GCM with an HMAC-SHA256
     * integrity tag over all metadata + ciphertext fields so tampering is rejected.
     */
    fun encryptWithPasswordSigned(
        plaintext: String,
        password: String,
        note: String = "",
        expiresAtMillis: Long? = null,
        lockFlags: ProfileLockFlags = ProfileLockFlags(),
        allowedDeviceIds: List<String> = emptyList()
    ): String {
        val salt = ByteArray(SALT_LENGTH).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_LENGTH).also { secureRandom.nextBytes(it) }
        val encKey = deriveKey(password, salt, PBKDF2_ITERATIONS, "enc")
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, encKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(ct, Base64.NO_WRAP)

        val macKey = deriveKey(password, salt, PBKDF2_ITERATIONS, "mac")
        val canonical = canonicalLockedString(
            saltB64 = saltB64,
            ivB64 = ivB64,
            dataB64 = dataB64,
            note = note.trim(),
            expiresAtMillis = expiresAtMillis,
            lockFlags = lockFlags,
            allowedDeviceIds = allowedDeviceIds
        )
        val hmac = computeHmacBase64(canonical, macKey.encoded)

        return JSONObject().apply {
            put("fmt", "mytunnel")
            put("v", 2)
            put("enc", true)
            put("kdf", "pbkdf2-sha256")
            put("iter", PBKDF2_ITERATIONS)
            put("salt", saltB64)
            put("iv", ivB64)
            put("data", dataB64)
            if (note.isNotBlank()) put("note", note.trim())
            if (expiresAtMillis != null && expiresAtMillis > 0L) put("exp", expiresAtMillis)
            put("hideCreds", lockFlags.hideCredentials)
            put("disableEdit", lockFlags.disableEditing)
            put("disableShare", lockFlags.disableSharing)
            put("requireMobile", lockFlags.requireMobileData)
            if (allowedDeviceIds.isNotEmpty()) {
                put("devices", org.json.JSONArray(allowedDeviceIds))
            }
            put("hmac", hmac)
        }.toString(2)
    }

    fun decryptWithPasswordSigned(envelopeJson: JSONObject, password: String): String {
        val version = envelopeJson.optInt("v", 1)
        val iter = envelopeJson.optInt("iter", PBKDF2_ITERATIONS).coerceIn(10_000, 500_000)
        val saltB64 = envelopeJson.getString("salt")
        val ivB64 = envelopeJson.getString("iv")
        val dataB64 = envelopeJson.getString("data")
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val ct = Base64.decode(dataB64, Base64.NO_WRAP)

        if (version >= 2 || envelopeJson.has("hmac")) {
            val expectedHmac = envelopeJson.optString("hmac", "")
            if (expectedHmac.isBlank()) throw SecurityException("Missing HMAC signature")
            val macKey = deriveKey(password, salt, iter, "mac")
            val flags = ProfileLockFlags(
                hideCredentials = envelopeJson.optBoolean("hideCreds", false),
                disableEditing = envelopeJson.optBoolean("disableEdit", false),
                disableSharing = envelopeJson.optBoolean("disableShare", false),
                requireMobileData = envelopeJson.optBoolean("requireMobile", false)
            )
            val devicesArr = envelopeJson.optJSONArray("devices")
            val devices = buildList {
                if (devicesArr != null) {
                    for (i in 0 until devicesArr.length()) {
                        devicesArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
            val exp = envelopeJson.optLong("exp", 0L).takeIf { it > 0L }
            val note = envelopeJson.optString("note", "")
            val canonical = canonicalLockedString(
                saltB64 = saltB64,
                ivB64 = ivB64,
                dataB64 = dataB64,
                note = note,
                expiresAtMillis = exp,
                lockFlags = flags,
                allowedDeviceIds = devices
            )
            if (!verifyHmacBase64(canonical, macKey.encoded, expectedHmac)) {
                throw SecurityException("Invalid HMAC signature or wrong password")
            }
        }

        val encKey = if (version >= 2) {
            deriveKey(password, salt, iter, "enc")
        } else {
            deriveKey(password, salt, iter, "")
        }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, encKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    }

    fun computePayloadDigestBase64(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    fun computeHmacBase64(input: String, keyBytes: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal(input.toByteArray(StandardCharsets.UTF_8)), Base64.NO_WRAP)
    }

    fun verifyHmacBase64(input: String, keyBytes: ByteArray, signatureBase64: String): Boolean {
        val expected = computeHmacBase64(input, keyBytes)
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            signatureBase64.trim().toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun randomNonceBytes(length: Int = GCM_IV_LENGTH): ByteArray =
        ByteArray(length).also { secureRandom.nextBytes(it) }

    private fun canonicalLockedString(
        saltB64: String,
        ivB64: String,
        dataB64: String,
        note: String,
        expiresAtMillis: Long?,
        lockFlags: ProfileLockFlags,
        allowedDeviceIds: List<String>
    ): String = listOf(
        saltB64,
        ivB64,
        dataB64,
        note,
        expiresAtMillis?.toString().orEmpty(),
        lockFlags.hideCredentials.toString(),
        lockFlags.disableEditing.toString(),
        lockFlags.disableSharing.toString(),
        lockFlags.requireMobileData.toString(),
        allowedDeviceIds.sorted().joinToString(",")
    ).joinToString("\n")

    private fun deriveKey(
        password: String,
        salt: ByteArray,
        iterations: Int,
        purposeSuffix: String
    ): SecretKeySpec {
        val effectiveSalt = if (purposeSuffix.isEmpty()) {
            salt
        } else {
            MessageDigest.getInstance("SHA-256").run {
                update(salt)
                update(purposeSuffix.toByteArray(StandardCharsets.UTF_8))
                digest()
            }
        }
        val spec = PBEKeySpec(password.toCharArray(), effectiveSalt, iterations, PBKDF2_KEY_BITS)
        val factory = SecretKeyFactory.getInstance(PBKDF2_ALGO)
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }
}
