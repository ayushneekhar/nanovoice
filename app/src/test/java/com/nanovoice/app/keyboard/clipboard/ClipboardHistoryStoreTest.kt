package com.nanovoice.app.keyboard.clipboard

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun `repeated observation of same copied image URI and clipTimestampMs produces zero duplicates and zero extra files`() {
        val file = File(tempFolder.root, "clipboard_img_dedup.json")
        val imgDir = File(tempFolder.root, "clipboard_images_dedup").apply { mkdirs() }
        val store = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir, maxItems = 20, maxImages = 15)

        val uri = "content://com.sec.android.app.sbrowser/clipboard/image_42.jpg"
        val clipTs = 1_765_000_000_000L
        val sourceKey1 = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, clipTs)
        val sourceKeyMinutesLater = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, clipTs)
        assertEquals("clipuri:$clipTs:$uri", sourceKey1)
        assertEquals(sourceKey1, sourceKeyMinutesLater)

        val imageBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 10, 20, 30, 40, 50)
        val hash = ClipboardHistoryStore.computeSha256(imageBytes)
        val firstFile = File(imgDir, "clip_first.jpg").apply { writeBytes(imageBytes) }

        val firstEntry = store.addImageClip(
            imageFileName = firstFile.name,
            mimeType = "image/jpeg",
            label = "Copied image",
            sourceKey = sourceKey1,
            nowMs = clipTs,
            contentHash = hash
        )
        assertNotNull(firstEntry)
        assertTrue(store.hasSourceKey(sourceKey1))

        // Simulate repeated keyboard opens minutes later: even if a race wrote a second temp file,
        // exact sourceKey match is a pure no-op and cleans up the unreferenced temp file.
        val duplicateTemp = File(imgDir, "clip_race_dup.jpg").apply { writeBytes(imageBytes) }
        val secondResult = store.addImageClip(
            imageFileName = duplicateTemp.name,
            mimeType = "image/jpeg",
            label = "Copied image",
            sourceKey = sourceKeyMinutesLater,
            nowMs = clipTs + 300_000L,
            contentHash = hash
        )
        assertNull(secondResult)
        assertEquals(1, store.getAll().size)
        assertEquals(clipTs, store.getAll().first().timestampMs)
        assertTrue("Original image file must remain", firstFile.exists())
        assertFalse("Race duplicate temp file must be deleted", duplicateTemp.exists())
        assertEquals(1, imgDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `repeated observation with clipTimestampMs zero produces zero duplicates`() {
        val file = File(tempFolder.root, "clipboard_img_zero_ts.json")
        val imgDir = File(tempFolder.root, "clipboard_images_zero_ts").apply { mkdirs() }
        val store = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir)

        val uri = "content://com.whatsapp.provider.media/item/99"
        val key1 = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, 0L)
        val key2 = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, -5L)
        assertEquals("clipuri:0:$uri", key1)
        assertEquals(key1, key2)

        val imgBytes = byteArrayOf(7, 8, 9, 10)
        val f1 = File(imgDir, "clip_zero_1.jpg").apply { writeBytes(imgBytes) }
        val e1 = store.addImageClip(
            imageFileName = f1.name,
            label = "Copied image",
            sourceKey = key1,
            nowMs = 5_000L,
            contentHash = ClipboardHistoryStore.computeSha256(imgBytes)
        )
        assertNotNull(e1)
        assertTrue(store.hasSourceKey(key2))

        val f2 = File(imgDir, "clip_zero_2.jpg").apply { writeBytes(imgBytes) }
        val e2 = store.addImageClip(
            imageFileName = f2.name,
            label = "Copied image",
            sourceKey = key2,
            nowMs = 95_000L,
            contentHash = ClipboardHistoryStore.computeSha256(imgBytes)
        )
        assertNull(e2)
        assertEquals(1, store.getAll().size)
        assertTrue(f1.exists())
        assertFalse(f2.exists())
    }

    @Test
    fun `intentional re-copy of identical image bytes deduplicates via contentHash, preserves pinned, bumps timestamp, and keeps one file`() {
        val file = File(tempFolder.root, "clipboard_recopy.json")
        val imgDir = File(tempFolder.root, "clipboard_images_recopy").apply { mkdirs() }
        val store = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir)

        val uri = "content://media/external/images/media/777"
        val imgBytes = byteArrayOf(11, 22, 33, 44, 55, 66)
        val hash = ClipboardHistoryStore.computeSha256(imgBytes)

        val originalFile = File(imgDir, "clip_orig.jpg").apply { writeBytes(imgBytes) }
        val keyOld = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, 10_000L)
        val e1 = store.addImageClip(
            imageFileName = originalFile.name,
            label = "Copied image",
            sourceKey = keyOld,
            nowMs = 10_000L,
            contentHash = hash
        )
        assertNotNull(e1)
        assertTrue(store.togglePin(e1!!.id))

        // Add another newer text clip so we can verify ordering & pin preservation
        store.addClip("other text", nowMs = 20_000L)

        // User intentionally re-copies the exact same image later (newer clipTimestampMs, same bytes)
        val tempDupFile = File(imgDir, "clip_recopy_temp.jpg").apply { writeBytes(imgBytes) }
        val keyNew = ScreenshotClipboardObserver.buildClipUriSourceKey(uri, 50_000L)
        val bumped = store.addImageClip(
            imageFileName = tempDupFile.name,
            label = "Copied image",
            sourceKey = keyNew,
            nowMs = 50_000L,
            contentHash = hash
        )
        assertNotNull(bumped)
        assertEquals(2, store.getAll().size)

        val imageEntries = store.getAll().filter { it.isImage() }
        assertEquals(1, imageEntries.size)
        val kept = imageEntries.first()
        assertTrue("Pinned status must be preserved", kept.pinned)
        assertEquals(50_000L, kept.timestampMs)
        assertEquals(keyNew, kept.sourceKey)
        assertEquals(originalFile.name, kept.imageFileName)
        assertTrue("Original image file must be retained", originalFile.exists())
        assertFalse("Temp duplicate file must be deleted", tempDupFile.exists())
        assertEquals(1, imgDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `startup loadFromDisk cleans up pre-existing duplicate image entries and orphan files`() {
        val file = File(tempFolder.root, "clipboard_legacy_dups.json")
        val imgDir = File(tempFolder.root, "clipboard_images_legacy").apply { mkdirs() }

        val sameBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val otherBytes = byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2)

        val dupOld = File(imgDir, "clip_dup_old.jpg").apply { writeBytes(sameBytes) }
        val dupPinned = File(imgDir, "clip_dup_pinned.jpg").apply { writeBytes(sameBytes) }
        val dupNewest = File(imgDir, "clip_dup_newest.jpg").apply { writeBytes(sameBytes) }
        val uniqueFile = File(imgDir, "clip_unique.jpg").apply { writeBytes(otherBytes) }
        val orphanFile = File(imgDir, "clip_orphan_leaked.jpg").apply { writeBytes(byteArrayOf(42, 42)) }

        // Simulate pre-v2.7.1 JSON without contentHash and with multiple duplicate image entries
        val legacyEntries = listOf(
            ClipboardEntry(
                id = "id-old",
                type = ClipboardItemType.IMAGE,
                text = "Copied image",
                imageFileName = dupOld.name,
                mimeType = "image/jpeg",
                sourceKey = "clipuri:123:100",
                contentHash = null,
                timestampMs = 1_000L,
                pinned = false
            ),
            ClipboardEntry(
                id = "id-pinned",
                type = ClipboardItemType.IMAGE,
                text = "Copied image",
                imageFileName = dupPinned.name,
                mimeType = "image/jpeg",
                sourceKey = "clipuri:123:200",
                contentHash = null,
                timestampMs = 2_000L,
                pinned = true
            ),
            ClipboardEntry(
                id = "id-newest",
                type = ClipboardItemType.IMAGE,
                text = "Copied image",
                imageFileName = dupNewest.name,
                mimeType = "image/jpeg",
                sourceKey = "clipuri:123:300",
                contentHash = null,
                timestampMs = 3_000L,
                pinned = false
            ),
            ClipboardEntry(
                id = "id-unique",
                type = ClipboardItemType.IMAGE,
                text = "Screenshot",
                imageFileName = uniqueFile.name,
                mimeType = "image/jpeg",
                sourceKey = "mediastore:555",
                contentHash = null,
                timestampMs = 4_000L,
                pinned = false
            )
        )
        file.writeText(Gson().toJson(legacyEntries), Charsets.UTF_8)

        // Constructing store triggers loadFromDisk() cleanup
        val store = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir)
        val cleaned = store.getAll()

        assertEquals(2, cleaned.size)
        // Pinned duplicate should win over unpinned duplicates
        val keptPinned = cleaned.first { it.id == "id-pinned" }
        assertTrue(keptPinned.pinned)
        assertEquals(dupPinned.name, keptPinned.imageFileName)
        assertEquals(ClipboardHistoryStore.computeSha256(sameBytes), keptPinned.contentHash)

        val keptUnique = cleaned.first { it.id == "id-unique" }
        assertEquals(uniqueFile.name, keptUnique.imageFileName)
        assertEquals(ClipboardHistoryStore.computeSha256(otherBytes), keptUnique.contentHash)

        // Redundant duplicate files and leaked orphan file must be deleted from disk
        assertTrue(dupPinned.exists())
        assertTrue(uniqueFile.exists())
        assertFalse("Old duplicate file must be deleted", dupOld.exists())
        assertFalse("Unpinned duplicate file must be deleted", dupNewest.exists())
        assertFalse("Leaked orphan file must be deleted", orphanFile.exists())
        assertEquals(2, imgDir.listFiles()?.size ?: 0)

        // Reloading from disk confirms cleaned list + backfilled contentHash were persisted
        val reloaded = ClipboardHistoryStore(storageFile = file, imagesDir = imgDir)
        assertEquals(2, reloaded.getAll().size)
        assertTrue(reloaded.getAll().all { !it.contentHash.isNullOrBlank() })
    }
}
