package com.lensmeasure.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateEngineTest {

    @Test
    fun semVer_parsesAndComparesCorrectly() {
        val v100 = SemVer.parse("v1.0.0")!!
        val v110 = SemVer.parse("1.1.0")!!
        val v120Beta = SemVer.parse("v1.2.0-beta.1")!!
        val v120 = SemVer.parse("v1.2.0")!!
        val v200 = SemVer.parse("v2.0")!!

        assertEquals(SemVer(1, 0, 0), v100)
        assertTrue(v110.isNewerThan(v100))
        assertTrue(v120.isNewerThan(v120Beta))
        assertEquals(SemVer(2, 0, 0), v200)
        assertEquals(10200, SemVer.toVersionCode(v120))

        assertTrue(SemVer.isRemoteNewer("1.0.0", "v1.1.0"))
        assertTrue(SemVer.isRemoteNewer("1.1.0", "v1.2.0-beta.1"))
        assertTrue(SemVer.isRemoteNewer("1.2.0-beta.1", "v1.2.0"))
        assertTrue(SemVer.isRemoteNewer("1.2.0-build.4", "v1.2.0"))
        assertFalse(SemVer.isRemoteNewer("1.2.0", "v1.2.0"))
        assertFalse(SemVer.isRemoteNewer("1.2.0", "v1.1.9"))
        assertNull(SemVer.parse("not-a-version"))
    }

    @Test
    fun gitHubReleaseParser_extractsApkAndSha256FromLiveShapePayload() {
        val json = """
            {
              "tag_name": "v1.3.0",
              "name": "LensMeasure v1.3.0",
              "draft": false,
              "html_url": "https://github.com/subliterate/lens-measure/releases/tag/v1.3.0",
              "published_at": "2026-12-21T10:00:00Z",
              "body": "## What's Changed\n- In-app self-updater with SHA-256 verification",
              "assets": [
                {
                  "name": "LensMeasure-v1.3.0.apk",
                  "size": 58720256,
                  "browser_download_url": "https://github.com/subliterate/lens-measure/releases/download/v1.3.0/LensMeasure-v1.3.0.apk"
                },
                {
                  "name": "LensMeasure-v1.3.0.apk.sha256",
                  "size": 89,
                  "browser_download_url": "https://github.com/subliterate/lens-measure/releases/download/v1.3.0/LensMeasure-v1.3.0.apk.sha256"
                }
              ]
            }
        """.trimIndent()

        val release = GitHubReleaseParser.parseLatestRelease(json)
        assertNotNull(release)
        assertEquals("v1.3.0", release!!.tagName)
        assertEquals("1.3.0", release.versionName)
        assertEquals("LensMeasure-v1.3.0.apk", release.apkName)
        assertEquals(58720256L, release.apkSizeBytes)
        assertNotNull(release.sha256DownloadUrl)
        assertTrue(release.sha256DownloadUrl!!.endsWith(".sha256"))
    }

    @Test
    fun gitHubReleaseParser_ignoresDraftsAndMissingApk() {
        val draftJson = """
            {
              "tag_name": "v1.4.0",
              "draft": true,
              "assets": [
                { "name": "LensMeasure-v1.4.0.apk", "size": 1000, "browser_download_url": "https://example.com/a.apk" }
              ]
            }
        """.trimIndent()
        assertNull(GitHubReleaseParser.parseLatestRelease(draftJson))

        val noApkJson = """
            {
              "tag_name": "v1.4.0",
              "draft": false,
              "assets": [
                { "name": "notes.txt", "size": 120, "browser_download_url": "https://example.com/notes.txt" }
              ]
            }
        """.trimIndent()
        assertNull(GitHubReleaseParser.parseLatestRelease(noApkJson))
    }

    @Test
    fun parseExpectedSha256_extractsNormalizedDigest() {
        val line = "A1B2C3D4E5F60718293A4B5C6D7E8F90123456789ABCDEF0123456789ABCDEF0  LensMeasure-v1.3.0.apk\n"
        val parsed = GitHubReleaseParser.parseExpectedSha256(line)
        assertEquals("a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0", parsed)
        assertNull(GitHubReleaseParser.parseExpectedSha256("not a hash"))
    }
}
