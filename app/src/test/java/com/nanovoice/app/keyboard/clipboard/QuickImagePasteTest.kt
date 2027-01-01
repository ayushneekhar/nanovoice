package com.nanovoice.app.keyboard.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickImagePasteTest {
    @get:Rule val temp = TemporaryFolder()
    private val capture = 1_000_000L
    private val images by lazy { temp.newFolder("images") }
    private fun history() = ClipboardHistoryStore(File(temp.root, "history.json"), images)
    private val store by lazy { history() }

    private fun save(
        id: Int,
        time: Long = capture,
        bytes: String = "shot-$id",
        source: String = "mediastore:$id",
        historyOnly: Boolean = false
    ): ClipboardEntry? {
        val file = File(images, "$id.jpg").apply { writeText(bytes) }
        return store.addImageClip(
            imageFileName = file.name,
            sourceKey = source,
            nowMs = time,
            contentHash = ClipboardHistoryStore.computeFileSha256(file),
            quickPasteSuppression = if (historyOnly) QuickPasteSuppression.UNDATED else null
        )
    }

    private fun select(
        from: ClipboardHistoryStore = store,
        now: Long = capture + 1000L,
        accepted: Array<String> = arrayOf("image/*"),
        password: Boolean = false,
        screenshots: Boolean = true,
        textTime: Long = Long.MIN_VALUE
    ) = QuickImagePaste.select(from.getAll(), now, accepted, password, screenshots, textTime)

    @Test
    fun `hidden capture survives IME recreation and a deduplicated scan in wildcard editors`() {
        val shot = save(1)!!
        assertNull(save(2, source = "mediastore:1"))
        val reopened = history()
        for (mime in listOf("*/*", "image/*", "image/jpeg")) {
            val pill = select(reopened, capture + 90_000L, arrayOf("text/plain", mime))
            assertEquals(shot, pill)
            assertNotNull(reopened.resolveImageFile(pill!!))
        }
        assertEquals(1, images.listFiles()!!.size)
    }

    @Test
    fun `open keyboard picks a live screenshot ahead of older text and ignores late scan results`() {
        assertNull(select())
        val shot = save(12)
        assertEquals(shot, select(textTime = capture - 1))
        val older = save(10, time = capture - 30_000L)!!
        store.togglePin(older.id)
        save(11) // Same DATE_ADDED second, lower MediaStore ID.
        assertEquals(shot, select())
        assertNull(select(textTime = capture + 1))
        assertNull(select(textTime = capture))
    }

    @Test
    fun `startup URI capture remains eligible after dedup but passive undated clips do not`() {
        val source = ScreenshotClipboardObserver.buildClipUriSourceKey("content://test/1", capture)
        val copied = save(1, source = source)
        assertNull(save(2, source = source))
        assertEquals(copied, select(history(), screenshots = false))
        save(3, time = capture + 1, source = "clipuri:0:content://test/2", historyOnly = true)
        assertEquals(copied, select(history()))
    }

    @Test
    fun `a screenshot and its undated system copy produce one eligible image in either order`() {
        save(1, time = capture + 1, source = "clipuri:0:content://test/1", historyOnly = true)
        assertNull(select())
        val shot = save(2, bytes = "shot-1")!!
        assertEquals(shot, select())
        assertNull(save(3, time = capture + 2, bytes = "shot-1",
            source = "clipuri:0:content://test/2", historyOnly = true))
        assertEquals(shot, select(history()))
        assertEquals(1, images.listFiles()!!.size)
    }

    @Test
    fun `dismissal survives reload and older identical bytes while a new capture reuses the file`() {
        save(1, time = capture - 1000L)
        val shot = save(2)!!
        store.dismissQuickImage(shot)
        assertNull(save(3, time = capture - 500L, bytes = "shot-2"))
        assertNull(select(history()))
        val again = save(4, time = capture + 500L, bytes = "shot-2")!!
        assertEquals(shot.id, again.id)
        assertEquals(shot.imageFileName, again.imageFileName)
        store.dismissQuickImage(shot) // Stale tap on the previous capture.
        assertEquals(again, select(history()))
    }

    @Test
    fun `TTL runs from capture and cannot be extended by reopening or rescanning`() {
        val shot = save(1)
        assertEquals(shot, select(now = capture + 120_000L))
        assertNull(save(2, time = capture + 120_001L, source = "mediastore:1"))
        assertNull(select(history(), now = capture + 120_001L))
    }

    @Test
    fun `password fields unsupported editors and disabled screenshot capture suppress the image`() {
        save(1)
        assertNull(select(password = true))
        assertNull(select(accepted = emptyArray()))
        assertNull(select(accepted = arrayOf("text/plain", "image/png")))
        assertNull(select(screenshots = false))
    }
}
