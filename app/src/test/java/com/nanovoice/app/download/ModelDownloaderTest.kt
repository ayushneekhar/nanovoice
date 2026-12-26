package com.nanovoice.app.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ModelDownloaderTest {
    @get:Rule val folder = TemporaryFolder()

    private fun downloader(interceptor: Interceptor) = ModelDownloader(
        folder.root, client = OkHttpClient.Builder().addInterceptor(interceptor).build()
    )

    private fun Interceptor.Chain.reply(code: Int, bytes: String = "") = Response.Builder()
        .request(request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
        .body(bytes.toResponseBody()).build()

    @Test
    fun `truncated response resumes at saved offset and permanent errors do not retry`() = runBlocking {
        val offsets = mutableListOf<String?>()
        val model = downloader { chain ->
            offsets.add(chain.request().header("Range"))
            if (offsets.size == 1) chain.reply(200, "abc") else chain.reply(404)
        }
        assertFalse(model.downloadAll())
        assertEquals(listOf(null, "bytes=3-"), offsets)
        assertEquals("abc", File(folder.root, "manifest.json.part").readText())
        assertTrue(model.state.value is DownloadState.Error)
    }

    @Test
    fun `mismatched partial response cannot corrupt existing bytes`() = runBlocking {
        val part = File(folder.root, "manifest.json.part").apply { writeText("abc") }
        val model = downloader { chain ->
            chain.reply(206, "bad").newBuilder().header("Content-Range", "bytes 0-2/19392").build()
        }
        assertFalse(model.downloadAll())
        assertEquals("abc", part.readText())
    }

    @Test
    fun `transient failures have bounded retries`() = runBlocking {
        val calls = AtomicInteger()
        val model = downloader { chain ->
            calls.incrementAndGet()
            chain.reply(503)
        }
        assertFalse(model.downloadAll())
        assertEquals(3, calls.get())
    }

    @Test
    fun `pause cancels a blocked call without waiting for network timeout`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val model = downloader { chain ->
            entered.complete(Unit)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            throw IOException("blocked")
        }
        val job = launch { model.downloadAll() }
        withTimeout(2500) {
            entered.await()
            job.cancelAndJoin()
        }
        assertTrue(model.state.value is DownloadState.NotDownloaded)
    }
}
