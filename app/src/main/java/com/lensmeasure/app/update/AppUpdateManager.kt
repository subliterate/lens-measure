package com.lensmeasure.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.lensmeasure.app.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val phase: String
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

sealed class DownloadResult {
    data class Success(val apkFile: File, val sha256Verified: Boolean) : DownloadResult()
    data class Cancelled(val reason: String = "Download cancelled") : DownloadResult()
    data class Error(val message: String) : DownloadResult()
}

/**
 * Manages self-updates backed by GitHub Releases (check, download, SHA-256 verification, install).
 */
class AppUpdateManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("lens_measure_update_prefs", Context.MODE_PRIVATE)

    val currentVersionName: String
        get() = BuildConfig.VERSION_NAME

    val repoSlug: String
        get() = BuildConfig.UPDATE_REPO

    fun shouldAutoCheckNow(): Boolean {
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - lastCheck >= AUTO_CHECK_INTERVAL_MS
    }

    fun isVersionSkipped(tagName: String): Boolean {
        return prefs.getString(KEY_SKIPPED_TAG, null) == tagName
    }

    fun skipVersion(tagName: String) {
        prefs.edit().putString(KEY_SKIPPED_TAG, tagName).apply()
    }

    fun clearSkippedVersion() {
        prefs.edit().remove(KEY_SKIPPED_TAG).apply()
    }

    /**
     * Queries GitHub Releases `/latest` API synchronously (call on background thread).
     */
    fun checkForUpdate(): UpdateCheckResult {
        prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
        val apiUrl = "https://api.github.com/repos/$repoSlug/releases/latest"

        return try {
            val response = fetchText(apiUrl, acceptJson = true)
            val release = GitHubReleaseParser.parseLatestRelease(response)
                ?: return UpdateCheckResult.Error("No installable APK found in the latest GitHub release.")

            if (SemVer.isRemoteNewer(currentVersionName, release.tagName)) {
                UpdateCheckResult.UpdateAvailable(release, currentVersionName)
            } else {
                UpdateCheckResult.UpToDate(currentVersionName, release.versionName)
            }
        } catch (e: HttpStatusException) {
            when (e.code) {
                404 -> UpdateCheckResult.Error("No published releases found on GitHub yet.")
                403 -> UpdateCheckResult.Error("GitHub API rate limit reached. Try again later.")
                else -> UpdateCheckResult.Error("Server error (HTTP ${e.code}).")
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Could not check for updates: ${e.localizedMessage ?: "No internet connection"}")
        }
    }

    /**
     * Streams the APK from GitHub Releases into cache/updates/, verifies SHA-256 if available,
     * and reports live progress (call on background thread).
     */
    fun downloadAndVerifyApk(
        release: ReleaseInfo,
        cancelFlag: AtomicBoolean,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
        }
        // Clean up any stale cached APKs
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = release.apkName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        val tempFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)

        return try {
            onProgress(DownloadProgress(0L, release.apkSizeBytes, "Connecting to GitHub..."))

            // Fetch expected SHA-256 first (tiny ~90 byte file) if published alongside the APK
            val expectedSha = release.sha256DownloadUrl?.let { shaUrl ->
                runCatching { GitHubReleaseParser.parseExpectedSha256(fetchText(shaUrl, acceptJson = false)) }
                    .getOrNull()
            }

            if (cancelFlag.get()) return DownloadResult.Cancelled()

            val conn = openFollowingRedirects(release.apkDownloadUrl, acceptJson = false)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return DownloadResult.Error("Download failed (HTTP $code).")
                }

                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReportMs = 0L

                BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (cancelFlag.get()) {
                                runCatching { tempFile.delete() }
                                return DownloadResult.Cancelled()
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 100L || downloaded == totalBytes) {
                                lastReportMs = now
                                onProgress(DownloadProgress(downloaded, totalBytes, "Downloading ${release.tagName}..."))
                            }
                        }
                        output.flush()
                    }
                }

                if (cancelFlag.get()) {
                    runCatching { tempFile.delete() }
                    return DownloadResult.Cancelled()
                }

                // Cryptographic SHA-256 integrity verification
                var verified = false
                if (expectedSha != null) {
                    onProgress(DownloadProgress(downloaded, totalBytes, "Verifying SHA-256 checksum..."))
                    val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        runCatching { tempFile.delete() }
                        return DownloadResult.Error("APK integrity check failed (SHA-256 mismatch). Please retry.")
                    }
                    verified = true
                }

                if (finalFile.exists()) finalFile.delete()
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }

                DownloadResult.Success(finalFile, sha256Verified = verified)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            DownloadResult.Error("Download failed: ${e.localizedMessage ?: "Network error"}")
        }
    }

    /** Returns true if Android allows this app to request package installations. */
    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    /** Builds the system Settings intent to enable "Install unknown apps" for LensMeasure (API 26+). */
    fun createUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    /** Builds the FileProvider-backed system installer intent for [apkFile]. */
    fun createInstallApkIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun fetchText(urlString: String, acceptJson: Boolean): String {
        val conn = openFollowingRedirects(urlString, acceptJson)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw HttpStatusException(code)
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(startUrl: String, acceptJson: Boolean): HttpURLConnection {
        var currentUrl = startUrl
        repeat(5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 12_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LensMeasure/$currentVersionName (Android)")
                if (acceptJson) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw HttpStatusException(code)
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return conn
            }
        }
        throw HttpStatusException(310)
    }

    private class HttpStatusException(val code: Int) : Exception("HTTP $code")

    companion object {
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_SKIPPED_TAG = "skipped_tag"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours

        fun formatBytes(bytes: Long): String {
            return when {
                bytes <= 0L -> ""
                bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
                else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }
    }
}
