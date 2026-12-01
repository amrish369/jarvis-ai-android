package com.amrish.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

class AppUpdater(private val activity: Activity) {
    private val apiUrl =
        "https://api.github.com/repos/amrish369/jarvis-ai-android/releases/latest"

    private val updateDir = File(activity.filesDir, "updates")
    private val apkFile = File(updateDir, "app-release.apk")

    fun checkForUpdate(force: Boolean = false) {
        thread {
            try {
                updateDir.mkdirs()

                // A previously downloaded APK can be installed after permission is granted.
                if (apkFile.exists() && canInstallPackages()) {
                    activity.runOnUiThread { installApk() }
                    return@thread
                }

                val connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Amrish-Jarvis-Android")
                }

                val release = connection.inputStream.bufferedReader().use {
                    JSONObject(it.readText())
                }
                connection.disconnect()

                val body = release.optString("body")
                val match = Regex("""versionCode=(\d+)""").find(body)
                    ?: throw IllegalStateException("Release versionCode missing")

                val remoteVersion = match.groupValues[1].toLong()
                val localVersion = if (Build.VERSION.SDK_INT >= 28) {
                    activity.packageManager.getPackageInfo(
                        activity.packageName, 0
                    ).longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    activity.packageManager.getPackageInfo(
                        activity.packageName, 0
                    ).versionCode.toLong()
                }

                if (remoteVersion <= localVersion) {
                    if (force) showMessage("Jarvis is already up to date.")
                    return@thread
                }

                val assets = release.getJSONArray("assets")
                var apkUrl: String? = null
                var checksumUrl: String? = null

                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    when (asset.optString("name")) {
                        "app-release.apk" ->
                            apkUrl = asset.optString("browser_download_url")
                        "app-release.apk.sha256" ->
                            checksumUrl = asset.optString("browser_download_url")
                    }
                }

                if (apkUrl.isNullOrBlank() || checksumUrl.isNullOrBlank()) {
                    throw IllegalStateException("APK or checksum asset missing")
                }

                val checksumText = URL(checksumUrl).openStream()
                    .bufferedReader().use { it.readText() }
                val expectedHash = checksumText.trim().substringBefore(" ")
                    .lowercase()

                val tempFile = File(updateDir, "app-release.apk.tmp")
                URL(apkUrl).openStream().use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                val actualHash = sha256(tempFile)
                if (actualHash != expectedHash) {
                    tempFile.delete()
                    throw SecurityException("APK checksum verification failed")
                }

                if (apkFile.exists()) apkFile.delete()
                if (!tempFile.renameTo(apkFile)) {
                    tempFile.copyTo(apkFile, overwrite = true)
                    tempFile.delete()
                }

                activity.runOnUiThread {
                    AlertDialog.Builder(activity)
                        .setTitle("Jarvis update available")
                        .setMessage(
                            "A verified update (version $remoteVersion) is ready to install."
                        )
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Install") { _, _ ->
                            installApk()
                        }
                        .show()
                }
            } catch (e: Exception) {
                showMessage("Update check failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun resumePendingInstall() {
        if (apkFile.exists() && canInstallPackages()) {
            installApk()
        }
    }

    private fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < 26 ||
            activity.packageManager.canRequestPackageInstalls()
    }

    private fun installApk() {
        if (!apkFile.exists()) {
            showMessage("No downloaded update found.")
            return
        }

        if (!canInstallPackages()) {
            AlertDialog.Builder(activity)
                .setTitle("Allow Jarvis to install updates")
                .setMessage(
                    "Android requires permission to install APK updates from Jarvis. " +
                    "Enable 'Allow from this source', then return to Jarvis and tap Check Updates."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open Settings") { _, _ ->
                    if (Build.VERSION.SDK_INT >= 26) {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(intent)
                    }
                }
                .show()
            return
        }

        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            showMessage("Installer could not open: ${e.message}")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun showMessage(message: String) {
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity)
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }
}
