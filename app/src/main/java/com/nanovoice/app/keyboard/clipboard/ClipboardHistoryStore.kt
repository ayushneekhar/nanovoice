package com.nanovoice.app.keyboard.clipboard

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest
import java.util.UUID

enum class ClipboardItemType {
    TEXT,
    IMAGE
}

enum class QuickPasteSuppression { UNDATED, DISMISSED }

data class ClipboardEntry(
    val id: String = UUID.randomUUID().toString(),
    val type: ClipboardItemType = ClipboardItemType.TEXT,
    val text: String = "",
    /** File name inside [ClipboardHistoryStore.imagesDir] for image entries. */
    val imageFileName: String? = null,
    val mimeType: String? = null,
    /** Deduplication key (e.g. "mediastore:12345" or "clipuri:<ts>:<uri>"). */
    val sourceKey: String? = null,
    /** Optional SHA-256 hex digest of stored image bytes for content-based deduplication. */
    val contentHash: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    val quickPasteSuppression: QuickPasteSuppression? = null
) {
    fun isImage(): Boolean = type == ClipboardItemType.IMAGE && !imageFileName.isNullOrBlank()
}

/**
 * Pure-Kotlin unified Text + Image clipboard history store with:
 * - Deduplication (by text or image sourceKey), preserving pinned status
 * - Pinning (pinned items stay at top & are protected from Clear and eviction)
 * - Automatic image file cap & orphan cleanup in [imagesDir] so disk usage stays tiny
 * - Backwards-compatible JSON persistence
 */
class ClipboardHistoryStore(
    private val storageFile: File? = null,
    private val imagesDir: File? = null,
    private val maxItems: Int = DEFAULT_MAX_ITEMS,
    private val maxImages: Int = DEFAULT_MAX_IMAGES
) {
    private val gson = Gson()
    private val lock = Any()
    private val entries = ArrayList<ClipboardEntry>()

    init {
        imagesDir?.mkdirs()
        loadFromDisk()
    }

    fun getAll(): List<ClipboardEntry> = synchronized(lock) {
        entries.toList()
    }

    fun resolveImageFile(entry: ClipboardEntry): File? {
        val dir = imagesDir ?: return null
        val name = entry.imageFileName ?: return null
        val file = File(dir, name)
        return if (file.isFile) file else null
    }

    fun hasSourceKey(sourceKey: String): Boolean = synchronized(lock) {
        entries.any { it.sourceKey == sourceKey }
    }

    /**
     * Returns true if [rawText] is already stored in history with a timestamp at least [minTimestampMs].
     * Used to distinguish already-captured clips across IME restarts from fresh copies/re-copies.
     */
    fun hasTextClip(rawText: String, minTimestampMs: Long = 0L): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        val clipped = if (text.length > MAX_CLIP_CHARS) text.substring(0, MAX_CLIP_CHARS) else text
        return synchronized(lock) {
            entries.any { !it.isImage() && it.text == clipped && it.timestampMs >= minTimestampMs }
        }
    }

    /**
     * Adds a newly copied text snippet. Deduplicates identical text (preserving pinned status),
     * keeps pinned items sorted at the top, and evicts oldest unpinned entries beyond [maxItems].
     */
    fun addClip(rawText: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        val clipped = if (text.length > MAX_CLIP_CHARS) text.substring(0, MAX_CLIP_CHARS) else text

        synchronized(lock) {
            val existingIdx = entries.indexOfFirst { !it.isImage() && it.text == clipped }
            val wasPinned = if (existingIdx >= 0) entries.removeAt(existingIdx).pinned else false
            entries.add(
                0,
                ClipboardEntry(
                    type = ClipboardItemType.TEXT,
                    text = clipped,
                    timestampMs = nowMs,
                    pinned = wasPinned
                )
            )
            sortAndTrimLocked()
            saveToDiskLocked()
        }
        return true
    }

    /**
     * Adds a copied image or auto-captured screenshot whose file is already stored inside [imagesDir].
     *
     * Deduplication rules:
     * - If [sourceKey] already exists: pure no-op returning `null` (and deletes [imageFileName] if it
     *   is an unreferenced temp file).
     * - If [contentHash] matches, ignore older or repeated captures. A newer capture bumps the entry
     *   to the top (updating `timestampMs` and `sourceKey`, preserving `pinned` and its single file
     *   on disk, and deleting the newly written temp duplicate file [imageFileName] if different).
     * - Otherwise inserts a new entry.
     */
    fun addImageClip(
        imageFileName: String,
        mimeType: String = "image/jpeg",
        label: String = "Screenshot",
        sourceKey: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        contentHash: String? = null,
        quickPasteSuppression: QuickPasteSuppression? = null
    ): ClipboardEntry? {
        if (imageFileName.isBlank()) return null

        synchronized(lock) {
            if (sourceKey != null && entries.any { it.sourceKey == sourceKey }) {
                deleteUnreferencedFileLocked(imageFileName)
                return null
            }

            if (!contentHash.isNullOrBlank()) {
                val existingHashIdx = entries.indexOfFirst {
                    it.isImage() && it.contentHash == contentHash
                }
                if (existingHashIdx >= 0) {
                    // A later callback can be an older screenshot from the same scan.
                    val existing = entries[existingHashIdx]
                    // An undated passive read has only an import time. Prefer a real capture
                    // timestamp in either arrival order, including when both sources race.
                    if (quickPasteSuppression == QuickPasteSuppression.UNDATED ||
                        (existing.quickPasteSuppression != QuickPasteSuppression.UNDATED && nowMs <= existing.timestampMs)
                    ) {
                        deleteUnreferencedFileLocked(imageFileName)
                        return null
                    }
                    entries.removeAt(existingHashIdx)
                    val existingFile = existing.imageFileName?.let { name ->
                        imagesDir?.let { File(it, name) }
                    }
                    val keepExistingFile = existing.imageFileName != null &&
                        (existingFile == null || existingFile.isFile)
                    val finalFileName = if (keepExistingFile) {
                        existing.imageFileName!!
                    } else {
                        imageFileName
                    }

                    val bumped = existing.copy(
                        text = label.ifBlank { existing.text },
                        imageFileName = finalFileName,
                        mimeType = mimeType,
                        sourceKey = sourceKey ?: existing.sourceKey,
                        contentHash = contentHash,
                        timestampMs = nowMs,
                        quickPasteSuppression = quickPasteSuppression
                    )
                    entries.add(0, bumped)
                    if (finalFileName != imageFileName) {
                        deleteUnreferencedFileLocked(imageFileName)
                    }
                    sortAndTrimLocked()
                    saveToDiskLocked()
                    return bumped
                }
            }

            val existingIdx = entries.indexOfFirst { it.isImage() && it.imageFileName == imageFileName }
            val wasPinned = if (existingIdx >= 0) entries.removeAt(existingIdx).pinned else false

            val entry = ClipboardEntry(
                type = ClipboardItemType.IMAGE,
                text = label,
                imageFileName = imageFileName,
                mimeType = mimeType,
                sourceKey = sourceKey,
                contentHash = contentHash,
                quickPasteSuppression = quickPasteSuppression,
                timestampMs = nowMs,
                pinned = wasPinned
            )
            entries.add(0, entry)
            sortAndTrimLocked()
            saveToDiskLocked()
            return entry
        }
    }

    fun dismissQuickImage(entry: ClipboardEntry) = synchronized(lock) {
        // A new capture of identical bytes can reuse the same history ID.
        val index = entries.indexOfFirst { it.id == entry.id && it.timestampMs == entry.timestampMs }
        if (index >= 0 && entries[index].quickPasteSuppression == null) {
            entries[index] = entries[index].copy(quickPasteSuppression = QuickPasteSuppression.DISMISSED)
            saveToDiskLocked()
        }
    }

    fun togglePin(id: String): Boolean {
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.id == id }
            if (idx < 0) return false
            val cur = entries[idx]
            entries[idx] = cur.copy(pinned = !cur.pinned)
            sortAndTrimLocked()
            saveToDiskLocked()
        }
        return true
    }

    fun delete(id: String): Boolean {
        synchronized(lock) {
            val target = entries.firstOrNull { it.id == id } ?: return false
            entries.remove(target)
            deleteImageFileLocked(target)
            saveToDiskLocked()
            return true
        }
    }

    /** Clears all unpinned items, keeping pinned clips (both text & image) intact. */
    fun clearUnpinned(): Int {
        synchronized(lock) {
            val toRemove = entries.filter { !it.pinned }
            if (toRemove.isEmpty()) return 0
            entries.removeAll { !it.pinned }
            for (item in toRemove) {
                deleteImageFileLocked(item)
            }
            saveToDiskLocked()
            return toRemove.size
        }
    }

    fun clearAll() {
        synchronized(lock) {
            for (item in entries) {
                deleteImageFileLocked(item)
            }
            entries.clear()
            saveToDiskLocked()
        }
    }

    private fun sortAndTrimLocked() {
        entries.sortWith(compareByDescending<ClipboardEntry> { it.pinned }.thenByDescending { it.timestampMs })

        // 1. Cap total image entries so disk cache stays compact (evict oldest unpinned images first)
        while (entries.count { it.isImage() } > maxImages) {
            val idx = entries.indexOfLast { it.isImage() && !it.pinned }
            val victimIdx = if (idx >= 0) idx else entries.indexOfLast { it.isImage() }
            if (victimIdx < 0) break
            val removed = entries.removeAt(victimIdx)
            deleteImageFileLocked(removed)
        }

        // 2. Cap total overall entries
        while (entries.size > maxItems) {
            val lastUnpinned = entries.indexOfLast { !it.pinned }
            val victimIdx = if (lastUnpinned >= 0) lastUnpinned else entries.lastIndex
            val removed = entries.removeAt(victimIdx)
            deleteImageFileLocked(removed)
        }
    }

    private fun deleteImageFileLocked(entry: ClipboardEntry) {
        val name = entry.imageFileName ?: return
        deleteUnreferencedFileLocked(name)
    }

    private fun deleteUnreferencedFileLocked(fileName: String) {
        val dir = imagesDir ?: return
        // Only delete if no entry references the same filename
        if (entries.any { it.imageFileName == fileName }) return
        runCatching { File(dir, fileName).delete() }
    }

    private fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.isFile) return
        try {
            val json = file.readText(Charsets.UTF_8)
            val type = object : TypeToken<List<ClipboardEntry>>() {}.type
            val loaded: List<ClipboardEntry>? = gson.fromJson(json, type)
            if (loaded != null) {
                synchronized(lock) {
                    val candidates = ArrayList<ClipboardEntry>(loaded.size)
                    var dirty = false
                    for (e in loaded) {
                        // Gson can deserialize missing enum fields from v2.0 JSON as null -> normalize safely!
                        val safeType = e.type ?: ClipboardItemType.TEXT
                        val normalized = e.copy(type = safeType)
                        if (normalized.isImage()) {
                            val imgFile = imagesDir?.let { File(it, normalized.imageFileName!!) }
                            if (imgFile == null || imgFile.isFile) {
                                candidates.add(normalized)
                            } else {
                                dirty = true
                            }
                        } else if (normalized.text.isNotBlank()) {
                            candidates.add(normalized)
                        } else {
                            dirty = true
                        }
                    }

                    // Sort first so pinned and newest entries win when deduplicating identical images
                    candidates.sortWith(
                        compareByDescending<ClipboardEntry> { it.pinned }
                            .thenByDescending { it.timestampMs }
                    )

                    entries.clear()
                    val seenImageHashes = HashSet<String>()
                    val redundantFileNames = ArrayList<String>()

                    for (entry in candidates) {
                        if (!entry.isImage()) {
                            entries.add(entry)
                            continue
                        }
                        val fileName = entry.imageFileName!!
                        val hash = entry.contentHash ?: imagesDir?.let { dir ->
                            computeFileSha256(File(dir, fileName))
                        }
                        if (hash != null) {
                            if (seenImageHashes.add(hash)) {
                                if (entry.contentHash != hash) {
                                    dirty = true
                                    entries.add(entry.copy(contentHash = hash))
                                } else {
                                    entries.add(entry)
                                }
                            } else {
                                dirty = true
                                redundantFileNames.add(fileName)
                            }
                        } else {
                            entries.add(entry)
                        }
                    }

                    sortAndTrimLocked()

                    // Delete redundant files from deduplicated entries
                    for (redundant in redundantFileNames) {
                        deleteUnreferencedFileLocked(redundant)
                    }

                    // Sweep any unreferenced orphan files left in imagesDir
                    val dir = imagesDir
                    if (dir != null && dir.isDirectory) {
                        val referenced = entries.mapNotNull { it.imageFileName }.toHashSet()
                        dir.listFiles()?.forEach { f ->
                            if (f.isFile && f.name !in referenced) {
                                runCatching { f.delete() }
                            }
                        }
                    }

                    if (dirty) {
                        saveToDiskLocked()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveToDiskLocked() {
        val file = storageFile ?: return
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(entries), Charsets.UTF_8)
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 40
        const val DEFAULT_MAX_IMAGES = 15
        const val MAX_CLIP_CHARS = 4000
        private const val MAX_CLOCK_SKEW_MS = 5_000L

        fun computeSha256(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        fun computeFileSha256(file: File): String? {
            if (!file.isFile) return null
            return runCatching {
                val md = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                val digest = md.digest()
                val sb = StringBuilder(digest.size * 2)
                for (b in digest) {
                    sb.append(String.format("%02x", b))
                }
                sb.toString()
            }.getOrNull()
        }

        /**
         * Determines whether a system clipboard item is fresh enough to surface in the quick-paste pill.
         * Uses [ClipDescription.getTimestamp] (API 26+) when present, falling back to [observedLiveChange].
         */
        fun isClipFresh(
            clipTimestampMs: Long,
            nowMs: Long,
            maxAgeMs: Long,
            observedLiveChange: Boolean
        ): Boolean {
            if (clipTimestampMs > 0L) {
                val ageMs = nowMs - clipTimestampMs
                return ageMs in -MAX_CLOCK_SKEW_MS..maxAgeMs
            }
            return observedLiveChange
        }

        /**
         * Builds a deduplication signature for a clipboard observation without retaining raw sensitive text.
         */
        fun buildClipSignature(
            clipTimestampMs: Long,
            text: String,
            isSensitive: Boolean
        ): String {
            val prefix = if (isSensitive) "s" else "t"
            val contentKey = if (isSensitive) {
                "${text.length}:${text.hashCode()}"
            } else {
                text
            }
            return "$prefix:$clipTimestampMs:$contentKey"
        }

        /**
         * Pure-Kotlin HTML-to-plain-text fallback for clips that populate `ClipData.Item.htmlText`
         * without plain `text`.
         */
        fun stripHtmlTags(html: String): String {
            if (html.isBlank()) return ""
            val withoutBlocks = html
                .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>"), "\n")
                .replace(Regex("<[^>]+>"), "")
            return withoutBlocks
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace(Regex("[ \\t\\x0B\\f]+"), " ")
                .replace(Regex(" *\\n *"), "\n")
                .trim()
        }
    }
}
