package com.nanovoice.app.download

import com.nanovoice.app.data.ModelFileSpec
import com.nanovoice.app.data.ModelSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed interface DownloadState {
    data class NotDownloaded(val partialBytes: Long = 0L) : DownloadState
    data class Downloading(
        val currentFile: String,
        val fileIndex: Int,
        val totalFiles: Int,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long
    ) : DownloadState {
        val progress: Float
            get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }
    data class Verifying(
        val currentFile: String,
        val fileIndex: Int,
        val totalFiles: Int
    ) : DownloadState
    data object Ready : DownloadState
    data class Error(val message: String, val partialBytes: Long = 0L) : DownloadState
}

/**
 * Resumable Hugging Face model downloader with per-file SHA-256 verification against SHA256SUMS.
 * Downloads into `<modelDir>/<file>.part` using HTTP Range requests, verifies SHA-256,
 * and atomically renames to the final path.
 */
class ModelDownloader(
    private val modelDir: File,
    private val baseUrl: String = ModelSpec.HF_RESOLVE_BASE_URL,
    private val client: OkHttpClient = defaultClient()
) {
    private val filesMutex = Mutex()
    private val _state = MutableStateFlow<DownloadState>(computeInitialState())
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    fun refreshState() {
        val current = _state.value
        if (current is DownloadState.Downloading || current is DownloadState.Verifying || current is DownloadState.Error) return
        _state.value = computeInitialState()
    }

    private fun computeInitialState(): DownloadState {
        if (ModelSpec.isQuickReady(modelDir)) {
            return DownloadState.Ready
        }
        return DownloadState.NotDownloaded(computeExistingBytes())
    }

    fun computeExistingBytes(): Long {
        if (!modelDir.exists()) return 0L
        var total = 0L
        for (spec in ModelSpec.REQUIRED_FILES) {
            val target = File(modelDir, spec.relativePath)
            val part = File(modelDir, "${spec.relativePath}.part")
            total += when {
                target.isFile && target.length() == spec.expectedBytes -> target.length()
                part.isFile -> part.length().coerceAtMost(spec.expectedBytes)
                else -> 0L
            }
        }
        return total
    }

    fun reportServiceError(message: String) {
        _state.value = DownloadState.Error(message, computeExistingBytes())
    }

    private suspend fun <T> withFiles(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        filesMutex.withLock { block() }
    }

    suspend fun downloadAll(): Boolean = withFiles {
        try {
            if (!modelDir.exists() && !modelDir.mkdirs()) {
                throw IOException("Could not create model directory: ${modelDir.absolutePath}")
            }

            // Use the checksums bundled with the exact file sizes, just like offline verification.
            val files = ModelSpec.REQUIRED_FILES
            val totalBytes = ModelSpec.TOTAL_BYTES
            var completedFilesBytes = 0L

            // Pre-account for files already verified and present
            val alreadyDone = BooleanArray(files.size)
            for (i in files.indices) {
                val spec = files[i]
                val target = File(modelDir, spec.relativePath)
                if (target.isFile && target.length() == spec.expectedBytes) {
                    alreadyDone[i] = true
                    completedFilesBytes += spec.expectedBytes
                }
            }

            for (i in files.indices) {
                currentCoroutineContext().ensureActive()
                val spec = files[i]
                val target = File(modelDir, spec.relativePath)
                val part = File(modelDir, "${spec.relativePath}.part")
                val expectedSha = spec.sha256

                if (alreadyDone[i]) {
                    _state.value = DownloadState.Verifying(spec.relativePath, i + 1, files.size)
                    val actualSha = computeSha256(target)
                    if (actualSha.equals(expectedSha, ignoreCase = true)) {
                        continue
                    } else {
                        target.delete()
                        completedFilesBytes -= spec.expectedBytes
                    }
                }

                target.parentFile?.mkdirs()
                downloadSingleFile(
                    spec = spec,
                    partFile = part,
                    fileIndex = i + 1,
                    totalFiles = files.size,
                    baseBytesBeforeFile = completedFilesBytes,
                    totalBytes = totalBytes
                )

                currentCoroutineContext().ensureActive()
                _state.value = DownloadState.Verifying(spec.relativePath, i + 1, files.size)
                val actualSha = computeSha256(part)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    part.delete()
                    throw IOException(
                        "SHA-256 mismatch for ${spec.relativePath} (corrupted download). Tap Resume to retry."
                    )
                }

                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    throw IOException("Failed to finalize ${spec.relativePath}")
                }
                completedFilesBytes += spec.expectedBytes
            }

            _state.value = DownloadState.Ready
            true
        } catch (ce: CancellationException) {
            val previous = _state.value
            if (previous !is DownloadState.Error) _state.compareAndSet(previous, computeInitialState())
            throw ce
        } catch (e: Exception) {
            _state.value = DownloadState.Error(
                message = e.message ?: "Download failed",
                partialBytes = computeExistingBytes()
            )
            false
        }
    }

    suspend fun verifyExistingModel(): Boolean = withFiles {
        try {
            val files = ModelSpec.REQUIRED_FILES
            for (i in files.indices) {
                currentCoroutineContext().ensureActive()
                val spec = files[i]
                val target = File(modelDir, spec.relativePath)
                if (!target.isFile || target.length() != spec.expectedBytes) {
                    _state.value = DownloadState.NotDownloaded(computeExistingBytes())
                    return@withFiles false
                }
                _state.value = DownloadState.Verifying(spec.relativePath, i + 1, files.size)
                val sha = computeSha256(target)
                if (!sha.equals(spec.sha256, ignoreCase = true)) {
                    target.delete()
                    _state.value = DownloadState.Error(
                        "Checksum mismatch in ${spec.relativePath}. Please re-download.",
                        computeExistingBytes()
                    )
                    return@withFiles false
                }
            }
            _state.value = DownloadState.Ready
            true
        } catch (ce: CancellationException) {
            val previous = _state.value
            if (previous !is DownloadState.Error) _state.compareAndSet(previous, computeInitialState())
            throw ce
        } catch (e: Exception) {
            _state.value = DownloadState.Error(e.message ?: "Verification failed", computeExistingBytes())
            false
        }
    }

    suspend fun deleteModel() = withFiles {
        if (modelDir.exists()) {
            modelDir.deleteRecursively()
        }
        _state.value = DownloadState.NotDownloaded(0L)
    }

    // execute() and response reads block on IO. Cancel the socket immediately when
    // the user pauses, including while waiting for headers or the next body chunk.
    private suspend fun transfer(request: Request, consume: (Response) -> Unit) {
        val call = client.newCall(request)
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { call.execute().use(consume) })
        }
    }

    private class Retryable(message: String) : IOException(message)

    private suspend fun retryTransfer(block: suspend () -> Unit) {
        for (attempt in 0..2) {
            try {
                block()
                return
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                val transient = e is Retryable || e is SocketTimeoutException ||
                    e is SocketException || e is EOFException || e is UnknownHostException
                if (attempt == 2 || !transient) throw e
                delay(500L shl attempt)
            }
        }
    }

    private suspend fun downloadSingleFile(
        spec: ModelFileSpec,
        partFile: File,
        fileIndex: Int,
        totalFiles: Int,
        baseBytesBeforeFile: Long,
        totalBytes: Long
    ) = retryTransfer {
        var existing = if (partFile.isFile) partFile.length() else 0L
        if (existing > spec.expectedBytes) {
            partFile.delete()
            existing = 0L
        }
        if (existing == spec.expectedBytes) return@retryTransfer
        _state.value = DownloadState.Downloading(
            spec.relativePath, fileIndex, totalFiles, baseBytesBeforeFile + existing, totalBytes, 0L
        )

        val reqBuilder = Request.Builder()
            .url(spec.downloadUrl(baseUrl))
            .header("User-Agent", USER_AGENT)
        if (existing > 0L) {
            reqBuilder.header("Range", "bytes=$existing-")
        }

        val context = currentCoroutineContext()
        context.ensureActive()
        transfer(reqBuilder.build()) { response ->
            val code = response.code
            if (code == 416 && existing > 0L) {
                // Range not satisfiable -> restart this file cleanly
                partFile.delete()
                throw Retryable("Invalid resume offset for ${spec.relativePath}")
            }
            if (code in setOf(408, 500, 502, 503, 504)) {
                throw Retryable("HTTP $code downloading ${spec.relativePath}")
            }
            if (code == 206 && response.header("Content-Range") !=
                "bytes $existing-${spec.expectedBytes - 1}/${spec.expectedBytes}"
            ) {
                throw IOException("Unexpected byte range for ${spec.relativePath}")
            }
            if (code != 200 && code != 206) {
                throw IOException("HTTP $code downloading ${spec.relativePath}")
            }

            val append = (code == 206 && existing > 0L)
            var downloadedForFile = if (append) existing else 0L
            if (!append && partFile.exists()) {
                partFile.delete()
            }

            val body = response.body ?: throw IOException("Empty response body for ${spec.relativePath}")
            val buffer = ByteArray(64 * 1024)
            var lastReportTimeMs = System.nanoTime() / 1_000_000L
            var bytesSinceLastReport = 0L
            var currentSpeed = 0L

            _state.value = DownloadState.Downloading(
                currentFile = spec.relativePath,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                bytesDownloaded = baseBytesBeforeFile + downloadedForFile,
                totalBytes = totalBytes,
                speedBytesPerSec = 0L
            )

            FileOutputStream(partFile, append).use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        context.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (downloadedForFile + read > spec.expectedBytes) {
                            throw IOException("Unexpected file size for ${spec.relativePath}")
                        }
                        out.write(buffer, 0, read)
                        downloadedForFile += read
                        bytesSinceLastReport += read

                        val now = System.nanoTime() / 1_000_000L
                        val deltaMs = now - lastReportTimeMs
                        if (deltaMs >= 250L) {
                            currentSpeed = (bytesSinceLastReport * 1000L) / deltaMs
                            lastReportTimeMs = now
                            bytesSinceLastReport = 0L
                            _state.value = DownloadState.Downloading(
                                currentFile = spec.relativePath,
                                fileIndex = fileIndex,
                                totalFiles = totalFiles,
                                bytesDownloaded = baseBytesBeforeFile + downloadedForFile,
                                totalBytes = totalBytes,
                                speedBytesPerSec = currentSpeed
                            )
                        }
                    }
                }
                out.flush()
                if (downloadedForFile != spec.expectedBytes) {
                    throw Retryable("Incomplete download of ${spec.relativePath}")
                }
            }

            _state.value = DownloadState.Downloading(
                currentFile = spec.relativePath,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                bytesDownloaded = baseBytesBeforeFile + downloadedForFile,
                totalBytes = totalBytes,
                speedBytesPerSec = currentSpeed
            )
        }
    }

    companion object {
        private const val USER_AGENT = "NanoVoice-Android/1.0"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        suspend fun computeSha256(file: File): String {
            val context = currentCoroutineContext()
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    context.ensureActive()
                    val read = input.read(buf)
                    if (read == -1) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
