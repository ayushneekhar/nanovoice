package com.nanovoice.app.keyboard.clipboard

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

enum class ClipboardItemType {
    TEXT,
    IMAGE
}

data class ClipboardEntry(
    val id: String = UUID.randomUUID().toString(),
    val type: ClipboardItemType = ClipboardItemType.TEXT,
    val text: String = "",
    /** File name inside [ClipboardHistoryStore.imagesDir] for image entries. */
    val imageFileName: String? = null,
    val mimeType: String? = null,
    /** Deduplication key (e.g. "mediastore:12345" for auto-captured screenshots). */
    val sourceKey: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val pinned: Boolean = false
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
     * Deduplicates by [sourceKey] (if provided) or [imageFileName]. Returns the newly stored entry,
     * or null if [sourceKey] already exists.
     */
    fun addImageClip(
        imageFileName: String,
        mimeType: String = "image/jpeg",
        label: String = "Screenshot",
        sourceKey: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ClipboardEntry? {
        if (imageFileName.isBlank()) return null

        synchronized(lock) {
            if (sourceKey != null && entries.any { it.sourceKey == sourceKey }) {
                return null
            }
            val existingIdx = entries.indexOfFirst { it.isImage() && it.imageFileName == imageFileName }
            val wasPinned = if (existingIdx >= 0) entries.removeAt(existingIdx).pinned else false

            val entry = ClipboardEntry(
                type = ClipboardItemType.IMAGE,
                text = label,
                imageFileName = imageFileName,
                mimeType = mimeType,
                sourceKey = sourceKey,
                timestampMs = nowMs,
                pinned = wasPinned
            )
            entries.add(0, entry)
            sortAndTrimLocked()
            saveToDiskLocked()
            return entry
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
        val dir = imagesDir ?: return
        val name = entry.imageFileName ?: return
        // Only delete if no other entry references the same filename
        if (entries.any { it.imageFileName == name }) return
        runCatching { File(dir, name).delete() }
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
                    entries.clear()
                    for (e in loaded) {
                        // Gson can deserialize missing enum fields from v2.0 JSON as null -> normalize safely!
                        val safeType = e.type ?: ClipboardItemType.TEXT
                        val normalized = e.copy(type = safeType)
                        if (normalized.isImage()) {
                            val imgFile = imagesDir?.let { File(it, normalized.imageFileName!!) }
                            if (imgFile == null || imgFile.isFile) {
                                entries.add(normalized)
                            }
                        } else if (normalized.text.isNotBlank()) {
                            entries.add(normalized)
                        }
                    }
                    sortAndTrimLocked()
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
