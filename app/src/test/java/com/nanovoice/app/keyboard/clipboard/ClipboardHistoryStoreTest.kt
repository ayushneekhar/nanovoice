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

    @Test
    fun `handles image clips, screenshot deduplication, pinned protection, and orphan file cleanup`() {
        val file = File(tempFolder.root, "clipboard_mixed.json")
        val imgDir = File(tempFolder.root, "clipboard_images").apply { mkdirs() }
        val store = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir, maxItems = 10, maxImages = 2)

        fun createFakeImg(name: String): File = File(imgDir, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val f1 = createFakeImg("shot1.jpg")
        val f2 = createFakeImg("shot2.jpg")
        val f3 = createFakeImg("shot3.jpg")

        val e1 = store.addImageClip("shot1.jpg", "image/jpeg", "Screenshot", sourceKey = "mediastore:101", nowMs = 1000L)
        assertTrue(e1 != null && e1.isImage())
        // Duplicate MediaStore ID must be ignored
        assertEquals(null, store.addImageClip("shot1.jpg", "image/jpeg", "Screenshot", sourceKey = "mediastore:101", nowMs = 1500L))
        assertTrue(store.hasSourceKey("mediastore:101"))

        // Pin first screenshot
        store.togglePin(e1!!.id)

        val e2 = store.addImageClip("shot2.jpg", "image/jpeg", "Screenshot", sourceKey = "mediastore:102", nowMs = 2000L)
        assertTrue(e2 != null)

        // Adding 3rd image exceeds maxImages=2 -> oldest UNPINNED image (shot2.jpg) evicted & deleted from disk, pinned shot1 kept!
        val e3 = store.addImageClip("shot3.jpg", "image/jpeg", "Screenshot", sourceKey = "mediastore:103", nowMs = 3000L)
        assertTrue(e3 != null)

        assertTrue("Pinned shot1 file must remain", f1.exists())
        assertFalse("Evicted shot2 file should be cleaned up", f2.exists())
        assertTrue("Newest shot3 file must remain", f3.exists())
        assertEquals(2, store.getAll().size)

        // Clear unpinned removes shot3 + deletes its file, keeps pinned shot1
        assertEquals(1, store.clearUnpinned())
        assertFalse(f3.exists())
        assertTrue(f1.exists())
        assertEquals(1, store.getAll().size)

        // Verify screenshot metadata matcher
        assertTrue(ScreenshotClipboardObserver.isScreenshotMetadata("Screenshot_20261209_114500.png", "Pictures/Screenshots/"))
        assertTrue(ScreenshotClipboardObserver.isScreenshotMetadata("IMG_1234.jpg", "DCIM/Screenshots/"))
        assertFalse(ScreenshotClipboardObserver.isScreenshotMetadata("IMG_20261209_114500.jpg", "DCIM/Camera/"))
    }

    @Test
    fun `detects existing text clips by timestamp, clip freshness, sensitive signatures, and html fallback`() {
        val file = File(tempFolder.root, "clipboard_fresh.json")
        val store = ClipboardHistoryStore(storageFile = file, maxItems = 10)

        assertFalse(store.hasTextClip("173316"))
        assertTrue(store.addClip("173316", nowMs = 10_000L))

        // Existing clip with same or older timestamp is recognized as already captured
        assertTrue(store.hasTextClip("173316"))
        assertTrue(store.hasTextClip("  173316  ", minTimestampMs = 10_000L))
        assertTrue(store.hasTextClip("173316", minTimestampMs = 9_000L))
        // Re-copied clip with newer timestamp is treated as new
        assertFalse(store.hasTextClip("173316", minTimestampMs = 15_000L))

        // Freshness checks (2-minute window for hidden clips, 60s for sensitive clips)
        assertTrue(
            ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = 100_000L,
                nowMs = 190_000L,
                maxAgeMs = 120_000L,
                observedLiveChange = false
            )
        )
        assertFalse(
            ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = 100_000L,
                nowMs = 250_000L,
                maxAgeMs = 120_000L,
                observedLiveChange = false
            )
        )
        // Small positive clock skew still counts as fresh
        assertTrue(
            ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = 102_000L,
                nowMs = 100_000L,
                maxAgeMs = 60_000L,
                observedLiveChange = false
            )
        )
        // Unknown timestamp relies on live-change observation
        assertTrue(
            ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = 0L,
                nowMs = 100_000L,
                maxAgeMs = 120_000L,
                observedLiveChange = true
            )
        )
        assertFalse(
            ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = 0L,
                nowMs = 100_000L,
                maxAgeMs = 120_000L,
                observedLiveChange = false
            )
        )

        // Sensitive clip signature must NEVER contain the raw secret text
        val sensitiveSig1 = ClipboardHistoryStore.buildClipSignature(10_000L, "s3cr3t-OTP-9921", isSensitive = true)
        val sensitiveSig2 = ClipboardHistoryStore.buildClipSignature(20_000L, "s3cr3t-OTP-9921", isSensitive = true)
        assertFalse(sensitiveSig1.contains("s3cr3t-OTP-9921"))
        assertFalse(sensitiveSig1 == sensitiveSig2)

        // HTML fallback strips markup and decodes common entities cleanly
        assertEquals(
            "Code: 173316",
            ClipboardHistoryStore.stripHtmlTags("<div><span>Code:&nbsp;<b>173316</b></span></div>")
        )
        assertEquals(
            "A & B\nNext line",
            ClipboardHistoryStore.stripHtmlTags("<p>A &amp; B</p><p>Next line</p>")
        )
    }
}
