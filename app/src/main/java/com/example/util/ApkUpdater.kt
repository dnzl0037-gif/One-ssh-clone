package com.example.util

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

/**
 * Handles in-place APK updates via DownloadManager and Android's package installer (Sections 15 & 18).
 * Keeps all saved profiles and settings intact as long as applicationId and signing key match.
 */
object ApkUpdater {

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openUrlInBrowser(context: Context, url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun downloadAndInstallApk(
        context: Context,
        apkUrl: String,
        versionName: String,
        onStatus: (String) -> Unit
    ) {
        val trimmed = apkUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            onStatus("Only HTTPS update APK URLs are supported")
            return
        }
        if (!canInstallPackages(context)) {
            onStatus("Allow 'Install unknown apps' for MyTunnel first")
            openUnknownAppSourcesSettings(context)
            return
        }

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (dm == null) {
            openUrlInBrowser(context, trimmed)
            return
        }

        val safeVer = versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val fileName = "MyTunnel-$safeVer.apk"
        val destFile = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
        if (destFile.exists()) destFile.delete()

        val request = DownloadManager.Request(Uri.parse(trimmed))
            .setTitle("MyTunnel v$versionName")
            .setDescription("Downloading app update…")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)

        val downloadId = dm.enqueue(request)
        onStatus("Downloading update v$versionName…")

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (id != downloadId) return
                try {
                    context.applicationContext.unregisterReceiver(this)
                } catch (_: Exception) {
                }
                if (destFile.exists()) {
                    launchPackageInstaller(context, destFile, onStatus)
                } else {
                    val uri = dm.getUriForDownloadedFile(downloadId)
                    if (uri != null) {
                        launchInstallerUri(context, uri, onStatus)
                    } else {
                        onStatus("Download failed — try opening the update link in your browser")
                    }
                }
            }
        }

        ContextCompat.registerReceiver(
            context.applicationContext,
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun launchPackageInstaller(context: Context, apkFile: File, onStatus: (String) -> Unit) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        launchInstallerUri(context, uri, onStatus)
    }

    private fun launchInstallerUri(context: Context, uri: Uri, onStatus: (String) -> Unit) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            onStatus("Could not start installer: ${e.message ?: "unknown error"}")
        }
    }
}
