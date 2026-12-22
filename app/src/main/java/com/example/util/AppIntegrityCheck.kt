package com.example.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.BuildConfig
import java.security.MessageDigest

/**
 * Isolated signing-certificate integrity check (Section 17).
 * - Skipped automatically on BuildConfig.DEBUG builds.
 * - Replace EXPECTED_RELEASE_CERT_SHA256 with your own release keystore SHA-256
 *   hex fingerprint (without colons, lowercase or uppercase) after your first release build.
 * - Left blank by default so unconfigured builds remain usable until you supply your hash.
 */
object AppIntegrityCheck {
    // Example: "a1b2c3d4..." (64 hex chars from: keytool -list -v -keystore my-upload-key.jks)
    private const val EXPECTED_RELEASE_CERT_SHA256: String = ""

    data class IntegrityStatus(
        val isValid: Boolean,
        val message: String = "",
        val currentSha256: String = ""
    )

    fun verify(context: Context): IntegrityStatus {
        val currentHash = readSigningCertSha256(context)
        if (BuildConfig.DEBUG || EXPECTED_RELEASE_CERT_SHA256.isBlank()) {
            return IntegrityStatus(isValid = true, currentSha256 = currentHash)
        }
        val expected = EXPECTED_RELEASE_CERT_SHA256.replace(":", "").trim().lowercase()
        val matches = currentHash.isNotBlank() && currentHash.equals(expected, ignoreCase = true)
        return if (matches) {
            IntegrityStatus(isValid = true, currentSha256 = currentHash)
        } else {
            IntegrityStatus(
                isValid = false,
                message = "This copy was modified",
                currentSha256 = currentHash
            )
        }
    }

    @Suppress("DEPRECATION")
    fun readSigningCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo ?: return ""
                if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                else signingInfo.signingCertificateHistory
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            } ?: return ""
            val first = signatures.firstOrNull() ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(first.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }
}
