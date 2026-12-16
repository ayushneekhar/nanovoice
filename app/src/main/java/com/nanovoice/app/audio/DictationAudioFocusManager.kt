package com.nanovoice.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Platform abstraction over Android's [AudioManager] so [DictationAudioFocusManager]'s state
 * machine can be exhaustively tested in pure-Kotlin JVM unit tests.
 */
interface AudioFocusPlatform {
    fun isMusicActive(): Boolean
    fun audioMode(): Int
    fun requestTransientFocus(onFocusChange: (Int) -> Unit): Any?
    fun abandonFocus(handle: Any)
    fun dispatchMediaPlayKey()
}

/**
 * Scheduler abstraction for the guarded post-abandon media-resume check (~300 ms).
 */
interface FocusDelayScheduler {
    fun schedule(delayMs: Long, task: Runnable): Any
    fun cancel(token: Any)
}

/**
 * Thread-safe, idempotent audio focus manager for voice dictation.
 *
 * Behavior:
 * - On [onDictationStart] (called right BEFORE starting `AudioRecord`):
 *   - Snapshots `wasMusicActive = audioManager.isMusicActive`.
 *   - Requests transient audio focus (`AUDIOFOCUS_GAIN_TRANSIENT` with `USAGE_ASSISTANT` +
 *     `CONTENT_TYPE_SPEECH`, API 26+ with legacy fallback) so active music/video players pause cleanly.
 * - On [onDictationEnd] (called AFTER `AudioRecord` stops/releases on every exit path):
 *   1. Abandons the `AudioFocusRequest` so well-behaved players (Spotify, YouTube, YouTube Music,
 *      Jellyfin/Media3, Pocket Casts) automatically resume.
 *   2. Guarded fallback for stubborn players: if `wasMusicActive` was true before dictation,
 *      dictation ended normally (not interrupted by a phone call or external focus loss, and
 *      `audioMode == MODE_NORMAL`), and after ~300 ms `!isMusicActive`, dispatches a paired
 *      `KEYCODE_MEDIA_PLAY` down/up event. Never triggers playback if nothing was playing beforehand.
 */
class DictationAudioFocusManager internal constructor(
    private val platform: AudioFocusPlatform,
    private val scheduler: FocusDelayScheduler,
    private val resumeFallbackDelayMs: Long = DEFAULT_RESUME_FALLBACK_DELAY_MS
) {
    constructor(context: Context) : this(
        platform = AndroidAudioFocusPlatform(context.applicationContext),
        scheduler = MainHandlerFocusScheduler()
    )

    private val lock = Any()
    private var sessionActive = false
    private var wasMusicActiveBeforeDictation = false
    private var interruptedByExternalFocusLoss = false
    private var activeFocusHandle: Any? = null
    private var pendingFallbackToken: Any? = null
    private var sessionGeneration = 0L

    val isSessionActive: Boolean
        get() = synchronized(lock) { sessionActive }

    /**
     * Call immediately BEFORE starting [AudioRecorder].
     */
    fun onDictationStart(pauseMediaEnabled: Boolean) {
        synchronized(lock) {
            cancelPendingFallbackLocked()
            if (!pauseMediaEnabled) {
                return
            }
            if (sessionActive) {
                return
            }

            sessionGeneration++
            val currentGen = sessionGeneration
            val musicActive = runCatching { platform.isMusicActive() }.getOrDefault(false)
            wasMusicActiveBeforeDictation = musicActive
            interruptedByExternalFocusLoss = false

            val handle = runCatching {
                platform.requestTransientFocus { focusChange ->
                    onAudioFocusChanged(currentGen, focusChange)
                }
            }.getOrNull()

            activeFocusHandle = handle
            sessionActive = handle != null
        }
    }

    /**
     * Call immediately AFTER stopping/releasing [AudioRecorder] on every exit path
     * (normal stop, cancel, error, timeout, IME window hide). Strictly idempotent & thread-safe.
     */
    fun onDictationEnd(endedNormally: Boolean = true) {
        val handleToAbandon: Any?
        val shouldScheduleFallback: Boolean
        val fallbackGen: Long

        synchronized(lock) {
            if (!sessionActive && activeFocusHandle == null) {
                return
            }
            handleToAbandon = activeFocusHandle
            shouldScheduleFallback = endedNormally &&
                wasMusicActiveBeforeDictation &&
                !interruptedByExternalFocusLoss
            fallbackGen = sessionGeneration

            sessionActive = false
            activeFocusHandle = null
            wasMusicActiveBeforeDictation = false
            interruptedByExternalFocusLoss = false
            cancelPendingFallbackLocked()
        }

        if (handleToAbandon != null) {
            runCatching { platform.abandonFocus(handleToAbandon) }
        }

        if (shouldScheduleFallback) {
            synchronized(lock) {
                // Only schedule if another dictation hasn't started in the brief unlocked window
                if (sessionGeneration == fallbackGen && !sessionActive) {
                    val token = scheduler.schedule(resumeFallbackDelayMs) {
                        executeGuardedFallback(fallbackGen)
                    }
                    pendingFallbackToken = token
                }
            }
        }
    }

    /**
     * Releases any active focus and cancels pending fallback timers without resuming playback
     * (used in Service/ViewModel `onDestroy` / `onCleared`).
     */
    fun release() {
        val handleToAbandon: Any?
        synchronized(lock) {
            sessionGeneration++
            cancelPendingFallbackLocked()
            handleToAbandon = activeFocusHandle
            sessionActive = false
            activeFocusHandle = null
            wasMusicActiveBeforeDictation = false
            interruptedByExternalFocusLoss = false
        }
        if (handleToAbandon != null) {
            runCatching { platform.abandonFocus(handleToAbandon) }
        }
    }

    private fun onAudioFocusChanged(gen: Long, focusChange: Int) {
        synchronized(lock) {
            if (gen != sessionGeneration || !sessionActive) return
            if (focusChange == AUDIOFOCUS_LOSS || focusChange == AUDIOFOCUS_LOSS_TRANSIENT) {
                interruptedByExternalFocusLoss = true
            }
        }
    }

    private fun executeGuardedFallback(expectedGen: Long) {
        val shouldDispatch = synchronized(lock) {
            pendingFallbackToken = null
            if (sessionGeneration != expectedGen || sessionActive) {
                false
            } else {
                val mode = runCatching { platform.audioMode() }.getOrDefault(MODE_NORMAL)
                val playing = runCatching { platform.isMusicActive() }.getOrDefault(false)
                mode == MODE_NORMAL && !playing
            }
        }
        if (shouldDispatch) {
            runCatching { platform.dispatchMediaPlayKey() }
        }
    }

    private fun cancelPendingFallbackLocked() {
        val token = pendingFallbackToken ?: return
        pendingFallbackToken = null
        runCatching { scheduler.cancel(token) }
    }

    private class AndroidAudioFocusPlatform(context: Context) : AudioFocusPlatform {
        private val audioManager: AudioManager? =
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        override fun isMusicActive(): Boolean = audioManager?.isMusicActive == true

        override fun audioMode(): Int = audioManager?.mode ?: AudioManager.MODE_NORMAL

        override fun requestTransientFocus(onFocusChange: (Int) -> Unit): Any? {
            val am = audioManager ?: return null
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                onFocusChange(change)
            }
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                val res = am.requestAudioFocus(request)
                if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) request else null
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
                if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) listener else null
            }
        }

        override fun abandonFocus(handle: Any) {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && handle is AudioFocusRequest) {
                am.abandonAudioFocusRequest(handle)
            } else if (handle is AudioManager.OnAudioFocusChangeListener) {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(handle)
            }
        }

        override fun dispatchMediaPlayKey() {
            val am = audioManager ?: return
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        }
    }

    private class MainHandlerFocusScheduler : FocusDelayScheduler {
        private val handler = Handler(Looper.getMainLooper())

        override fun schedule(delayMs: Long, task: Runnable): Any {
            handler.postDelayed(task, delayMs)
            return task
        }

        override fun cancel(token: Any) {
            if (token is Runnable) {
                handler.removeCallbacks(token)
            }
        }
    }

    companion object {
        const val DEFAULT_RESUME_FALLBACK_DELAY_MS = 300L
        const val MODE_NORMAL = AudioManager.MODE_NORMAL
        const val AUDIOFOCUS_LOSS = AudioManager.AUDIOFOCUS_LOSS
        const val AUDIOFOCUS_LOSS_TRANSIENT = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
    }
}
