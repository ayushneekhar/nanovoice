package com.nanovoice.app.keyboard.clipboard

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.UUID

/**
 * Samsung-style automatic screenshot watcher + image clip copier:
 *
 * - Watches `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` via a lightweight [ContentObserver]
 *   and scans recent screenshots (last 2 minutes) on demand.
 * - Detects screenshots cleanly via `RELATIVE_PATH` ("Screenshots") or `DISPLAY_NAME` ("Screenshot*"),
 *   skips `IS_PENDING == 1` writes, deduplicates by MediaStore ID, and stores a crisp JPEG copy
 *   into `filesDir/clipboard_images/` for instant 1-tap `InputConnectionCompat.commitContent` pasting.
 */
class ScreenshotClipboardObserver(
    private val context: Context,
    private val store: ClipboardHistoryStore,
    private val imagesDir: File,
    private val scope: CoroutineScope,
    private val onNewImageCaptured: (ClipboardEntry) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlightSourceKeys = Collections.synchronizedSet(HashSet<String>())
    private var registered = false
    private var debounceJob: Job? = null

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            debounceJob?.cancel()
            debounceJob = scope.launch(Dispatchers.IO) {
                // Brief debounce so Android/Samsung finishes writing & clears IS_PENDING=1
                delay(500L)
                scanRecentScreenshotsInternal(maxAgeMs = QuickImagePaste.TTL_MS)
            }
        }
    }

    fun startObserving() {
        if (registered || !hasPhotosPermission(context)) return
        try {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                observer
            )
            registered = true
        } catch (_: Exception) {
        }
    }

    fun stopObserving() {
        debounceJob?.cancel()
        debounceJob = null
        if (!registered) return
        try {
            context.contentResolver.unregisterContentObserver(observer)
        } catch (_: Exception) {
        }
        registered = false
    }

    fun scanRecentScreenshotsAsync(maxAgeMs: Long = QuickImagePaste.TTL_MS) {
        if (!hasPhotosPermission(context)) return
        scope.launch(Dispatchers.IO) {
            scanRecentScreenshotsInternal(maxAgeMs)
        }
    }

    /**
     * Copies an image URI directly from system `ClipboardManager` into `clipboard_images/`
     * while the temporary clip permission is active.
     *
     * Deduplicates deterministically via [buildClipUriSourceKey] and [inFlightSourceKeys] BEFORE
     * decoding or writing any JPEG to disk, and attaches a SHA-256 `contentHash` so re-copied
     * identical images bump the existing history entry instead of creating duplicates.
     */
    fun captureImageFromUriAsync(
        uri: Uri,
        label: String = "Copied image",
        clipTimestampMs: Long = 0L,
        observedLiveChange: Boolean
    ) {
        val sourceKey = buildClipUriSourceKey(uri.toString(), clipTimestampMs)
        if (store.hasSourceKey(sourceKey)) return
        if (!inFlightSourceKeys.add(sourceKey)) return

        scope.launch(Dispatchers.IO) {
            try {
                if (store.hasSourceKey(sourceKey)) return@launch
                val saved = copyUriToJpegFile(uri) ?: return@launch
                val entryTimestampMs = if (clipTimestampMs > 0L) {
                    clipTimestampMs
                } else {
                    System.currentTimeMillis()
                }
                val entry = store.addImageClip(
                    imageFileName = saved.fileName,
                    mimeType = "image/jpeg",
                    label = label,
                    sourceKey = sourceKey,
                    nowMs = entryTimestampMs,
                    contentHash = saved.contentHash,
                    // A passive read of an undated system clip isn't evidence of a new copy.
                    quickPasteSuppression = if (clipTimestampMs <= 0L && !observedLiveChange) {
                        QuickPasteSuppression.UNDATED
                    } else null
                )
                if (entry == null) {
                    runCatching { File(imagesDir, saved.fileName).delete() }
                    return@launch
                }
                mainHandler.post { onNewImageCaptured(entry) }
            } finally {
                inFlightSourceKeys.remove(sourceKey)
            }
        }
    }

    private fun scanRecentScreenshotsInternal(maxAgeMs: Long) {
        if (!hasPhotosPermission(context)) return
        val cutoffSec = (System.currentTimeMillis() - maxAgeMs) / 1000L

        val projection = ArrayList<String>().apply {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
                add(MediaStore.Images.Media.IS_PENDING)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Images.Media.DATA)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Images.Media.DATE_ADDED} >= ?"
        val selectionArgs = arrayOf(cutoffSec.toString())
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else {
                    -1
                }
                val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                } else {
                    -1
                }
                val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                } else {
                    -1
                }

                var inspected = 0
                while (cursor.moveToNext() && inspected < 8) {
                    inspected++
                    if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue

                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol).orEmpty()
                    val relPath = if (relPathCol >= 0) cursor.getString(relPathCol).orEmpty() else ""
                    val legacyPath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""

                    if (!isScreenshotMetadata(displayName, relPath, legacyPath)) continue

                    val sourceKey = "mediastore:$id"
                    if (store.hasSourceKey(sourceKey)) continue
                    if (!inFlightSourceKeys.add(sourceKey)) continue

                    try {
                        if (store.hasSourceKey(sourceKey)) continue
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        val saved = copyUriToJpegFile(contentUri) ?: continue
                        val addedMs = cursor.getLong(dateCol) * 1000L
                        val entry = store.addImageClip(
                            imageFileName = saved.fileName,
                            mimeType = "image/jpeg",
                            label = "Screenshot",
                            sourceKey = sourceKey,
                            nowMs = if (addedMs > 0L) addedMs else System.currentTimeMillis(),
                            contentHash = saved.contentHash
                        )
                        if (entry != null) {
                            mainHandler.post { onNewImageCaptured(entry) }
                        } else {
                            runCatching { File(imagesDir, saved.fileName).delete() }
                        }
                    } finally {
                        inFlightSourceKeys.remove(sourceKey)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private data class SavedImage(
        val fileName: String,
        val contentHash: String?
    )

    private fun copyUriToJpegFile(uri: Uri): SavedImage? {
        return try {
            imagesDir.mkdirs()
            // 1. Decode bounds first to cap huge screenshots cleanly at <= 1920px while staying razor sharp
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > MAX_SAVED_IMAGE_DIM) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val fileName = "clip_${UUID.randomUUID()}.jpg"
            val outFile = File(imagesDir, fileName)
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                fos.flush()
            }
            bitmap.recycle()
            val contentHash = ClipboardHistoryStore.computeFileSha256(outFile)
            SavedImage(fileName = fileName, contentHash = contentHash)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val MAX_SAVED_IMAGE_DIM = 1920

        /**
         * Builds a deterministic source key from the clipboard image URI and `ClipDescription.timestamp`.
         * Never uses wall-clock time so repeated reads of the same clipboard item never duplicate.
         */
        fun buildClipUriSourceKey(uriString: String, clipTimestampMs: Long): String {
            val normalizedTs = if (clipTimestampMs > 0L) clipTimestampMs else 0L
            return "clipuri:$normalizedTs:$uriString"
        }

        fun hasPhotosPermission(context: Context): Boolean {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }

        fun requiredPhotosPermission(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

        internal fun isScreenshotMetadata(
            displayName: String,
            relativePath: String = "",
            legacyPath: String = ""
        ): Boolean {
            val nameLower = displayName.lowercase()
            val relLower = relativePath.lowercase()
            val pathLower = legacyPath.lowercase()
            return relLower.contains("screenshot") ||
                pathLower.contains("/screenshot") ||
                nameLower.startsWith("screenshot")
        }

        fun decodeThumbnail(file: File, targetPx: Int = 180): Bitmap? {
            if (!file.isFile) return null
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                val minSide = minOf(bounds.outWidth, bounds.outHeight)
                while (minSide / (sample * 2) >= targetPx) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: Exception) {
                null
            }
        }
    }
}
