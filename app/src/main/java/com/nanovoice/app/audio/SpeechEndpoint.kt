package com.nanovoice.app.audio

/** Sample-clock endpoint detector for 16 kHz recognition requests. Ignore isolated clicks. */
internal class SpeechEndpoint(silenceMs: Long, noSpeechMs: Long) {
    enum class Event { NONE, START, END, TIMEOUT }

    private val silenceSamples = silenceMs * 16
    private val timeoutSamples = noSpeechMs * 16
    private var total = 0
    private var onset = 0
    private var started = false
    private var quiet = 0

    fun accept(rms: Float, samples: Int): Event {
        total += samples
        if (rms >= SilenceTrimmer.DEFAULT_RMS_THRESHOLD) {
            quiet = 0
            onset += samples
            if (!started && onset >= 960) { // 60 ms
                started = true
                return Event.START
            }
        } else {
            onset = 0
            quiet += samples
            if (started && quiet >= silenceSamples) return Event.END
        }
        return if (!started && total >= timeoutSamples) Event.TIMEOUT else Event.NONE
    }
}
