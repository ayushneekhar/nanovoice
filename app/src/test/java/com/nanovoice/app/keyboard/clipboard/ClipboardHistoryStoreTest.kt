package com.nanovoice.app.keyboard.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ClipboardHistoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `adds, deduplicates, pins, deletes, clears unpinned, and persists across reloads`() {
        val file = File(tempFolder.root, "clipboard_history.json")
        val store = ClipboardHistoryStore(storageFile = file, maxItems = 4)

        assertFalse(store.addClip("   "))
        assertTrue(store.addClip("first clip", nowMs = 1000L))
        assertTrue(store.addClip("second clip", nowMs = 2000L))
        assertTrue(store.addClip("third clip", nowMs = 3000L))

        // Most recent appears first
        assertEquals(listOf("third clip", "second clip", "first clip"), store.getAll().map { it.text })

        // Pin "first clip" -> moves to top
        val firstId = store.getAll().first { it.text == "first clip" }.id
        assertTrue(store.togglePin(firstId))
        assertEquals("first clip", store.getAll().first().text)
        assertTrue(store.getAll().first().pinned)

        // Deduplicate existing pinned clip -> preserves pin status & updates timestamp
        assertTrue(store.addClip("first clip", nowMs = 4000L))
        assertEquals(3, store.getAll().size)
        assertTrue(store.getAll().first { it.text == "first clip" }.pinned)

        // Add 2 more clips to exceed maxItems=4 -> oldest unpinned ("second clip") gets evicted, pinned stays!
        store.addClip("fourth clip", nowMs = 5000L)
        store.addClip("fifth clip", nowMs = 6000L)
        val afterEviction = store.getAll().map { it.text }
        assertEquals(4, afterEviction.size)
        assertTrue(afterEviction.contains("first clip"))
        assertFalse("Oldest unpinned clip should be evicted", afterEviction.contains("second clip"))

        // Reload from JSON file -> exact state persisted!
        val reloaded = ClipboardHistoryStore(storageFile = file, maxItems = 4)
        assertEquals(afterEviction, reloaded.getAll().map { it.text })
        assertTrue(reloaded.getAll().first().pinned)

        // Clear unpinned -> keeps ONLY pinned item!
        val removed = reloaded.clearUnpinned()
        assertEquals(3, removed)
        assertEquals(listOf("first clip"), reloaded.getAll().map { it.text })

        // Delete pinned item explicitly
        assertTrue(reloaded.delete(reloaded.getAll().first().id))
        assertTrue(reloaded.getAll().isEmpty())
    }
}
