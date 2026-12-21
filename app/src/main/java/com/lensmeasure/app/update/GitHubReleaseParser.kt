package com.lensmeasure.app.update

import org.json.JSONObject

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256DownloadUrl: String?
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo, val currentVersion: String) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Pure-Kotlin GitHub Releases JSON parser and SHA-256 checksum parser.
 */
object GitHubReleaseParser {

    fun parseLatestRelease(jsonText: String): ReleaseInfo? {
        return try {
            val root = JSONObject(jsonText)
            if (root.optBoolean("draft", false)) return null

            val tagName = root.optString("tag_name", "").trim()
            if (tagName.isBlank()) return null
            val parsedVer = SemVer.parse(tagName)
            val versionName = parsedVer?.toString() ?: tagName.removePrefix("v")

            val assets = root.optJSONArray("assets") ?: return null
            var apkName: String? = null
            var apkUrl: String? = null
            var apkSize = 0L
            var shaUrl: String? = null

            // Prefer release APK over debug APK if both exist in a release
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val dlUrl = asset.optString("browser_download_url", "")
                if (name.endsWith(".apk", ignoreCase = true) && dlUrl.isNotBlank()) {
                    val isReleaseApk = !name.contains("debug", ignoreCase = true)
                    if (apkUrl == null || isReleaseApk) {
                        apkName = name
                        apkUrl = dlUrl
                        apkSize = asset.optLong("size", 0L)
                    }
                }
            }

            val chosenApkName = apkName ?: return null
            val chosenApkUrl = apkUrl ?: return null

            // Match corresponding .sha256 asset if present
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val dlUrl = asset.optString("browser_download_url", "")
                if (name.equals("$chosenApkName.sha256", ignoreCase = true) ||
                    (shaUrl == null && name.endsWith(".sha256", ignoreCase = true))
                ) {
                    shaUrl = dlUrl
                }
            }

            ReleaseInfo(
                tagName = tagName,
                versionName = versionName,
                releaseName = root.optString("name", "").ifBlank { "LensMeasure $tagName" },
                releaseNotes = root.optString("body", "").trim().ifBlank { "Bug fixes and improvements." },
                htmlUrl = root.optString("html_url", ""),
                publishedAt = root.optString("published_at", ""),
                apkName = chosenApkName,
                apkDownloadUrl = chosenApkUrl,
                apkSizeBytes = apkSize,
                sha256DownloadUrl = shaUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses standard `sha256sum` output ("<64-hex-chars>  filename.apk") into lowercase hex.
     */
    fun parseExpectedSha256(checksumFileContent: String?): String? {
        if (checksumFileContent.isNullOrBlank()) return null
        val match = Regex("""\b([0-9a-fA-F]{64})\b""").find(checksumFileContent) ?: return null
        return match.groupValues[1].lowercase()
    }
}
