package com.nanovoice.app.keyboard.clipboard

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

data class ClipboardEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val pinned: Boolean = false
)

/**
 * Pure-Kotlin clipboard history manager with deduplication, pinning, deletion,
 * clear-unpinned, max-capacity eviction, and JSON persistence.
 */
class ClipboardHistoryStore(
    private val storageFile: File? = null,
    private val maxItems: Int = DEFAULT_MAX_ITEMS
) {
    private val gson = Gson()
    private val lock = Any()
    private val entries = ArrayList<ClipboardEntry>()

    init {
        loadFromDisk()
    }

    fun getAll(): List<ClipboardEntry> = synchronized(lock) {
        entries.toList()
    }

    /**
     * Adds a newly copied text snippet. Deduplicates identical text (preserving pinned status),
     * keeps pinned items sorted at the top, and evicts oldest unpinned entries beyond [maxItems].
     * Returns true if the list changed.
     */
    fun addClip(rawText: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        val clipped = if (text.length > MAX_CLIP_CHARS) text.substring(0, MAX_CLIP_CHARS) else text

        synchronized(lock) {
            val existingIdx = entries.indexOfFirst { it.text == clipped }
            val wasPinned = if (existingIdx >= 0) entries.removeAt(existingIdx).pinned else false
            entries.add(
                0,
                ClipboardEntry(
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
            val removed = entries.removeAll { it.id == id }
            if (removed) saveToDiskLocked()
            return removed
        }
    }

    /** Clears all unpinned items, keeping pinned clips intact. */
    fun clearUnpinned(): Int {
        synchronized(lock) {
            val before = entries.size
            entries.removeAll { !it.pinned }
            val removed = before - entries.size
            if (removed > 0) saveToDiskLocked()
            return removed
        }
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            saveToDiskLocked()
        }
    }

    private fun sortAndTrimLocked() {
        entries.sortWith(compareByDescending<ClipboardEntry> { it.pinned }.thenByDescending { it.timestampMs })
        while (entries.size > maxItems) {
            val lastUnpinned = entries.indexOfLast { !it.pinned }
            if (lastUnpinned >= 0) {
                entries.removeAt(lastUnpinned)
            } else {
                entries.removeAt(entries.lastIndex)
            }
        }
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
                    entries.addAll(loaded.filter { it.text.isNotBlank() })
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
        const val MAX_CLIP_CHARS = 4000
    }
}
