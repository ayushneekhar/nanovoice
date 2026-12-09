package com.nanovoice.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import com.nanovoice.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
    val htmlUrl: String
)

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateState()
    data class UpdateAvailable(val currentVersion: String, val release: ReleaseInfo) : UpdateState()
    data class Downloading(
        val release: ReleaseInfo,
        val bytesDownloaded: Long,
        val totalBytes: Long
    ) : UpdateState() {
        val progress: Float
            get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }

    data class Verifying(val release: ReleaseInfo) : UpdateState()
    data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : UpdateState()
    data class Error(val message: String, val release: ReleaseInfo? = null) : UpdateState()
}

/**
 * In-app self-updater backed by GitHub Releases (`ayushneekhar/nanovoice`).
 *
 * Checks `releases/latest`, compares semver cleanly against `BuildConfig.VERSION_NAME`,
 * streams `nanovoice.apk` into `cacheDir/updates/` with live progress, verifies SHA-256
 * when `nanovoice.apk.sha256` is published, and launches Android's package installer via FileProvider.
 */
class AppUpdater(
    private val context: Context,
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val currentVersion: String = BuildConfig.VERSION_NAME

    suspend fun checkForUpdate(silent: Boolean = false) = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (cur is UpdateState.Downloading || cur is UpdateState.Verifying) return@withContext
        if (!silent || cur is UpdateState.Idle) {
            _state.value = UpdateState.Checking
        }

        try {
            val req = Request.Builder()
                .url(latestReleaseUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "NanoVoice-Android/$currentVersion")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (!silent) {
                        _state.value = UpdateState.Error("Update check failed (HTTP ${resp.code})")
                    } else if (_state.value is UpdateState.Checking) {
                        _state.value = UpdateState.Idle
                    }
                    return@withContext
                }
                val body = resp.body?.string().orEmpty()
                val release = parseLatestReleaseJson(body)
                if (release == null) {
                    if (!silent) {
                        _state.value = UpdateState.Error("No installable APK found in latest release.")
                    } else if (_state.value is UpdateState.Checking) {
                        _state.value = UpdateState.Idle
                    }
                    return@withContext
                }

                if (isNewerVersion(release.versionName, currentVersion)) {
                    val cached = apkFileForTag(release.tagName)
                    if (cached.isFile && (release.apkSizeBytes <= 0L || cached.length() == release.apkSizeBytes)) {
                        _state.value = UpdateState.ReadyToInstall(release, cached)
                    } else {
                        _state.value = UpdateState.UpdateAvailable(currentVersion, release)
                    }
                } else {
                    _state.value = UpdateState.UpToDate(currentVersion, release.versionName)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!silent) {
                _state.value = UpdateState.Error(e.message ?: "Could not reach GitHub Releases")
            } else if (_state.value is UpdateState.Checking) {
                _state.value = UpdateState.Idle
            }
        }
    }

    suspend fun downloadUpdate(release: ReleaseInfo): File? = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        // Clean older cached update files to avoid cache bloat
        updatesDir.listFiles()?.forEach { f ->
            if (f.name != apkFileNameForTag(release.tagName)) {
                runCatching { f.delete() }
            }
        }

        val targetFile = apkFileForTag(release.tagName)
        val partFile = File(updatesDir, "${targetFile.name}.part")
        if (partFile.exists()) partFile.delete()

        _state.value = UpdateState.Downloading(release, 0L, release.apkSizeBytes)

        try {
            val req = Request.Builder()
                .url(release.apkUrl)
                .header("User-Agent", "NanoVoice-Android/$currentVersion")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _state.value = UpdateState.Error("Download failed (HTTP ${resp.code})", release)
                    return@withContext null
                }
                val body = resp.body ?: run {
                    _state.value = UpdateState.Error("Empty APK download response", release)
                    return@withContext null
                }

                val total = if (body.contentLength() > 0L) body.contentLength() else release.apkSizeBytes
                var downloaded = 0L
                var lastEmitMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 100L || downloaded == total) {
                                lastEmitMs = now
                                _state.value = UpdateState.Downloading(release, downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
            }

            // Optional SHA-256 verification against published nanovoice.apk.sha256
            if (!release.sha256Url.isNullOrBlank()) {
                _state.value = UpdateState.Verifying(release)
                val expectedHash = fetchExpectedSha256(release.sha256Url)
                if (expectedHash != null) {
                    val actualHash = computeFileSha256(partFile)
                    if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                        partFile.delete()
                        _state.value = UpdateState.Error(
                            "APK SHA-256 checksum mismatch. Please retry download.",
                            release
                        )
                        return@withContext null
                    }
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            _state.value = UpdateState.ReadyToInstall(release, targetFile)
            return@withContext targetFile
        } catch (e: CancellationException) {
            partFile.delete()
            _state.value = UpdateState.UpdateAvailable(currentVersion, release)
            throw e
        } catch (e: Exception) {
            partFile.delete()
            _state.value = UpdateState.Error(e.message ?: "Update download failed", release)
            return@withContext null
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun fetchExpectedSha256(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "NanoVoice-Android/$currentVersion")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                parseSha256Text(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun apkFileForTag(tagName: String): File {
        val dir = File(context.cacheDir, UPDATES_SUBDIR)
        return File(dir, apkFileNameForTag(tagName))
    }

    private fun apkFileNameForTag(tagName: String): String {
        val safeTag = tagName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return "nanovoice-$safeTag.apk"
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_URL =
            "https://api.github.com/repos/ayushneekhar/nanovoice/releases/latest"
        private const val UPDATES_SUBDIR = "updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        data class SemVer(
            val major: Int,
            val minor: Int,
            val patch: Int,
            val preRelease: String? = null
        ) : Comparable<SemVer> {
            override fun compareTo(other: SemVer): Int {
                if (major != other.major) return major.compareTo(other.major)
                if (minor != other.minor) return minor.compareTo(other.minor)
                if (patch != other.patch) return patch.compareTo(other.patch)
                // Stable release > pre-release for the same major.minor.patch
                return when {
                    preRelease == null && other.preRelease == null -> 0
                    preRelease == null -> 1
                    other.preRelease == null -> -1
                    else -> preRelease.compareTo(other.preRelease, ignoreCase = true)
                }
            }
        }

        fun parseSemVer(raw: String): SemVer? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            if (cleaned.isEmpty()) return null
            val withoutBuild = cleaned.substringBefore('+')
            val preSplit = withoutBuild.split('-', limit = 2)
            val coreParts = preSplit[0].split('.')
            if (coreParts.isEmpty()) return null
            val major = coreParts.getOrNull(0)?.toIntOrNull() ?: return null
            val minor = coreParts.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = coreParts.getOrNull(2)?.toIntOrNull() ?: 0
            val pre = preSplit.getOrNull(1)?.takeIf { it.isNotBlank() }
            return SemVer(major, minor, patch, pre)
        }

        fun isNewerVersion(candidate: String, current: String): Boolean {
            val cand = parseSemVer(candidate) ?: return false
            val cur = parseSemVer(current) ?: return false
            return cand > cur
        }

        fun parseLatestReleaseJson(json: String): ReleaseInfo? {
            if (json.isBlank()) return null
            val root = try {
                JsonParser.parseString(json).asJsonObject
            } catch (_: Exception) {
                return null
            }

            val tagName = root.get("tag_name")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return null
            val versionName = tagName.removePrefix("v").removePrefix("V")
            val notes = root.get("body")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val htmlUrl = root.get("html_url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()

            val assets = root.getAsJsonArray("assets") ?: return null
            var bestApkUrl: String? = null
            var bestApkSize = 0L
            var exactApkFound = false
            var sha256Url: String? = null

            for (el in assets) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val dlUrl = obj.get("browser_download_url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val size = obj.get("size")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                if (dlUrl.isEmpty()) continue

                when {
                    name.equals("nanovoice.apk", ignoreCase = true) -> {
                        bestApkUrl = dlUrl
                        bestApkSize = size
                        exactApkFound = true
                    }
                    !exactApkFound && name.endsWith(".apk", ignoreCase = true) -> {
                        bestApkUrl = dlUrl
                        bestApkSize = size
                    }
                    name.equals("nanovoice.apk.sha256", ignoreCase = true) ||
                        (sha256Url == null && name.endsWith(".sha256", ignoreCase = true)) -> {
                        sha256Url = dlUrl
                    }
                }
            }

            val apkUrl = bestApkUrl ?: return null
            return ReleaseInfo(
                tagName = tagName,
                versionName = versionName,
                releaseNotes = notes,
                apkUrl = apkUrl,
                apkSizeBytes = bestApkSize,
                sha256Url = sha256Url,
                htmlUrl = htmlUrl
            )
        }

        fun parseSha256Text(text: String): String? {
            val token = text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return null
            return if (token.length == 64 && token.all { it in '0'..'9' || it in 'a'..'f' }) {
                token
            } else {
                null
            }
        }

        fun computeFileSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
