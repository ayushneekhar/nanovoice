package com.nanovoice.app.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationAudioFocusManagerTest {

    private class FakeAudioFocusPlatform : AudioFocusPlatform {
        var musicActive: Boolean = false
        var mode: Int = AudioManager.MODE_NORMAL
        var grantFocus: Boolean = true
        var autoResumeOnAbandon: Boolean = false

        var requestCount: Int = 0
        var abandonCount: Int = 0
        var mediaPlayDispatchCount: Int = 0
        var lastFocusChangeListener: ((Int) -> Unit)? = null

        override fun isMusicActive(): Boolean = musicActive
        override fun audioMode(): Int = mode

        override fun requestTransientFocus(onFocusChange: (Int) -> Unit): Any? {
            requestCount++
            lastFocusChangeListener = onFocusChange
            if (!grantFocus) return null
            // Simulate media player pausing when focus is granted
            musicActive = false
            return Any()
        }

        override fun abandonFocus(handle: Any) {
            abandonCount++
            if (autoResumeOnAbandon) {
                musicActive = true
            }
        }

        override fun dispatchMediaPlayKey() {
            mediaPlayDispatchCount++
            musicActive = true
        }
    }

    private class ManualDelayScheduler : FocusDelayScheduler {
        data class Scheduled(val delayMs: Long, val task: Runnable, var cancelled: Boolean = false)

        val tasks = ArrayList<Scheduled>()

        override fun schedule(delayMs: Long, task: Runnable): Any {
            val s = Scheduled(delayMs, task)
            tasks.add(s)
            return s
        }

        override fun cancel(token: Any) {
            (token as? Scheduled)?.cancelled = true
        }

        fun runAllPending() {
            val snapshot = tasks.filter { !it.cancelled }
            tasks.clear()
            for (s in snapshot) {
                if (!s.cancelled) s.task.run()
            }
        }
    }

    @Test
    fun `pauses active music and skips fallback play key when player auto-resumes`() {
        val platform = FakeAudioFocusPlatform().apply {
            musicActive = true
            autoResumeOnAbandon = true
        }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler, resumeFallbackDelayMs = 300L)

        manager.onDictationStart(pauseMediaEnabled = true)
        assertTrue(manager.isSessionActive)
        assertEquals(1, platform.requestCount)
        assertFalse(platform.musicActive)

        manager.onDictationEnd(endedNormally = true)
        assertFalse(manager.isSessionActive)
        assertEquals(1, platform.abandonCount)
        assertTrue(platform.musicActive)
        assertEquals(1, scheduler.tasks.size)
        assertEquals(300L, scheduler.tasks.first().delayMs)

        // When 300ms timer fires, player is already active -> must NOT dispatch KEYCODE_MEDIA_PLAY
        scheduler.runAllPending()
        assertEquals(0, platform.mediaPlayDispatchCount)
    }

    @Test
    fun `dispatches guarded fallback play key after 300ms for stubborn players`() {
        val platform = FakeAudioFocusPlatform().apply {
            musicActive = true
            autoResumeOnAbandon = false
        }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler, resumeFallbackDelayMs = 300L)

        manager.onDictationStart(pauseMediaEnabled = true)
        manager.onDictationEnd(endedNormally = true)
        assertEquals(1, platform.abandonCount)
        assertFalse(platform.musicActive)

        scheduler.runAllPending()
        assertEquals(1, platform.mediaPlayDispatchCount)
        assertTrue(platform.musicActive)
    }

    @Test
    fun `never triggers playback if nothing was playing before dictation`() {
        val platform = FakeAudioFocusPlatform().apply {
            musicActive = false
            autoResumeOnAbandon = false
        }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler)

        manager.onDictationStart(pauseMediaEnabled = true)
        manager.onDictationEnd(endedNormally = true)
        scheduler.runAllPending()

        assertEquals(1, platform.requestCount)
        assertEquals(1, platform.abandonCount)
        assertEquals(0, platform.mediaPlayDispatchCount)
    }

    @Test
    fun `does not resume media if interrupted by phone call or external focus loss`() {
        val platform = FakeAudioFocusPlatform().apply {
            musicActive = true
            autoResumeOnAbandon = false
        }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler)

        // Case 1: External transient focus loss (e.g. incoming call)
        manager.onDictationStart(pauseMediaEnabled = true)
        platform.lastFocusChangeListener?.invoke(DictationAudioFocusManager.AUDIOFOCUS_LOSS_TRANSIENT)
        manager.onDictationEnd(endedNormally = true)
        scheduler.runAllPending()
        assertEquals(0, platform.mediaPlayDispatchCount)

        // Case 2: Phone call mode active at 300ms fallback check
        platform.musicActive = true
        manager.onDictationStart(pauseMediaEnabled = true)
        manager.onDictationEnd(endedNormally = true)
        platform.mode = AudioManager.MODE_IN_CALL
        scheduler.runAllPending()
        assertEquals(0, platform.mediaPlayDispatchCount)
    }

    @Test
    fun `idempotent release on cancel error and rapid restart`() {
        val platform = FakeAudioFocusPlatform().apply {
            musicActive = true
            autoResumeOnAbandon = false
        }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler)

        // Cancel / error path: abandons once, skips fallback play, repeated calls are no-ops
        manager.onDictationStart(pauseMediaEnabled = true)
        manager.onDictationEnd(endedNormally = false)
        manager.onDictationEnd(endedNormally = false)
        manager.release()
        scheduler.runAllPending()

        assertEquals(1, platform.requestCount)
        assertEquals(1, platform.abandonCount)
        assertEquals(0, platform.mediaPlayDispatchCount)

        // Rapid stop -> start before 300ms cancels stale fallback timer
        platform.musicActive = true
        manager.onDictationStart(pauseMediaEnabled = true)
        manager.onDictationEnd(endedNormally = true)
        assertEquals(1, scheduler.tasks.size)
        manager.onDictationStart(pauseMediaEnabled = true)
        assertTrue(scheduler.tasks.first().cancelled)
        scheduler.runAllPending()
        assertEquals(0, platform.mediaPlayDispatchCount)
    }

    @Test
    fun `setting disabled performs zero focus requests or media key events`() {
        val platform = FakeAudioFocusPlatform().apply { musicActive = true }
        val scheduler = ManualDelayScheduler()
        val manager = DictationAudioFocusManager(platform, scheduler)

        manager.onDictationStart(pauseMediaEnabled = false)
        assertFalse(manager.isSessionActive)
        manager.onDictationEnd(endedNormally = true)
        scheduler.runAllPending()

        assertEquals(0, platform.requestCount)
        assertEquals(0, platform.abandonCount)
        assertEquals(0, platform.mediaPlayDispatchCount)
        assertTrue(platform.musicActive)
    }
}
