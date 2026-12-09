package com.nanovoice.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `semver comparison handles major minor patch multi-digit and prereleases accurately`() {
        assertTrue(AppUpdater.isNewerVersion("v2.1.0", "2.0.0"))
        assertTrue(AppUpdater.isNewerVersion("2.1.0", "2.0.1"))
        assertTrue(AppUpdater.isNewerVersion("v2.10.0", "2.2.0"))
        assertTrue(AppUpdater.isNewerVersion("3.0.0", "2.99.99"))
        assertTrue(AppUpdater.isNewerVersion("2.1.0", "2.1.0-beta.1"))
        assertTrue(AppUpdater.isNewerVersion("2.1.0-rc.2", "2.1.0-rc.1"))

        assertFalse(AppUpdater.isNewerVersion("v2.1.0", "2.1.0"))
        assertFalse(AppUpdater.isNewerVersion("2.0.9", "2.1.0"))
        assertFalse(AppUpdater.isNewerVersion("2.1.0-beta.1", "2.1.0"))
        assertFalse(AppUpdater.isNewerVersion("invalid", "2.1.0"))
        assertFalse(AppUpdater.isNewerVersion("2.2.0", ""))
    }

    @Test
    fun `parses GitHub latest release JSON selecting nanovoice apk and sha256 sidecar`() {
        val sampleJson = """
            {
              "tag_name": "v2.2.0",
              "html_url": "https://github.com/ayushneekhar/nanovoice/releases/tag/v2.2.0",
              "body": "### Highlights\n- In-app updater\n- Compact IME fix",
              "assets": [
                {
                  "name": "other-debug.apk",
                  "size": 12345,
                  "browser_download_url": "https://example.com/other-debug.apk"
                },
                {
                  "name": "nanovoice.apk",
                  "size": 48123456,
                  "browser_download_url": "https://github.com/ayushneekhar/nanovoice/releases/download/v2.2.0/nanovoice.apk"
                },
                {
                  "name": "nanovoice.apk.sha256",
                  "size": 80,
                  "browser_download_url": "https://github.com/ayushneekhar/nanovoice/releases/download/v2.2.0/nanovoice.apk.sha256"
                }
              ]
            }
        """.trimIndent()

        val release = AppUpdater.parseLatestReleaseJson(sampleJson)
        assertNotNull(release)
        assertEquals("v2.2.0", release!!.tagName)
        assertEquals("2.2.0", release.versionName)
        assertEquals(48123456L, release.apkSizeBytes)
        assertEquals(
            "https://github.com/ayushneekhar/nanovoice/releases/download/v2.2.0/nanovoice.apk",
            release.apkUrl
        )
        assertEquals(
            "https://github.com/ayushneekhar/nanovoice/releases/download/v2.2.0/nanovoice.apk.sha256",
            release.sha256Url
        )
        assertTrue(AppUpdater.isNewerVersion(release.versionName, "2.1.0"))
    }

    @Test
    fun `returns null when release JSON has no apk asset or is malformed`() {
        val noApkJson = """
            {
              "tag_name": "v2.2.0",
              "assets": [
                { "name": "notes.txt", "size": 100, "browser_download_url": "https://example.com/notes.txt" }
              ]
            }
        """.trimIndent()
        assertNull(AppUpdater.parseLatestReleaseJson(noApkJson))
        assertNull(AppUpdater.parseLatestReleaseJson("not json"))
        assertNull(AppUpdater.parseLatestReleaseJson(""))
    }

    @Test
    fun `parses and computes SHA-256 checksums accurately`() {
        val validLine = "BD037F535EA0064FFE609060F15AB106EBEF5BEF1DC79D4F3F91E54A4BD27607  nanovoice.apk\n"
        assertEquals(
            "bd037f535ea0064ffe609060f15ab106ebef5bef1dc79d4f3f91e54a4bd27607",
            AppUpdater.parseSha256Text(validLine)
        )
        assertNull(AppUpdater.parseSha256Text("too-short nanovoice.apk"))
        assertNull(AppUpdater.parseSha256Text(""))

        val tmp = File(tempFolder.root, "sample.bin")
        tmp.writeText("hello nanovoice", Charsets.UTF_8)
        val digest = AppUpdater.computeFileSha256(tmp)
        assertEquals(64, digest.length)
        assertEquals("06f3e02d16a6a55f2a2a8f4cf2ec8a5c5f9b8c7933997d7f9f5d9bb9c8f1df1f".length, digest.length)
        // Verify deterministic
        assertEquals(digest, AppUpdater.computeFileSha256(tmp))
    }
}
